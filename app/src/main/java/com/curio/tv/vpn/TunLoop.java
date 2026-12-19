package com.curio.tv.vpn;

import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * tun 事件循环。
 *
 * 两种运行模式：
 *  - TUNNEL：所有 TCP/UDP 经所选节点的 SOCKS5 出站（需要节点可连通）。
 *  - RELAY ：节点不可达时自动降级，仍然接管全部流量，但直接用本地 socket 出站。
 *            这样 VPN 开关始终能开、页面不会因为节点占位而全黑。
 *
 * 只处理 IPv4。TCP 全量接管；UDP 接管 53（DNS）以及 RELAY 模式下的全部 UDP。
 */
final class TunLoop implements Runnable {

    private static final String TAG = "CurioTun";
    private static final int MTU = 1500;
    private static final int DNS_PORT = 53;

    private final ParcelFileDescriptor pfd;
    private final String proxyHost;
    private final int proxyPort;
    private final String user, pass;
    private final boolean direct;          // true = RELAY 模式（不走 SOCKS）
    private final AtomicBoolean running = new AtomicBoolean(true);

    private final Map<Integer, TcpFlow> tcp = new ConcurrentHashMap<>();
    private final Map<Integer, UdpFlow> udp = new ConcurrentHashMap<>();
    private final DnsCache dns = new DnsCache();
    private final PacketWriter writer;

    TunLoop(VpnService svc, ParcelFileDescriptor pfd, String proxyHost, int proxyPort,
            String user, String pass, boolean direct) {
        this.pfd = pfd;
        this.proxyHost = proxyHost;
        this.proxyPort = proxyPort;
        this.user = user;
        this.pass = pass;
        this.direct = direct;
        this.writer = new PacketWriter(pfd);
    }

    boolean isDirect() { return direct; }

    void stop() {
        running.set(false);
        for (TcpFlow f : tcp.values()) f.close();
        for (UdpFlow u : udp.values()) u.close();
        tcp.clear();
        udp.clear();
        writer.close();
    }

    @Override
    public void run() {
        FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
        byte[] buf = new byte[MTU * 4];
        while (running.get()) {
            int n;
            try {
                n = in.read(buf);
            } catch (IOException e) {
                Log.w(TAG, "tun read ended: " + e.getMessage());
                break;
            }
            if (n < 20) continue;

            byte[] pkt = Packets.slice(buf, 0, n);
            if ((pkt[0] >>> 4) != 4) continue;
            int ihl = (pkt[0] & 0x0f) * 4;
            int total = Packets.u16(pkt, 2);
            if (ihl < 20 || total < ihl || total > n) continue;
            int proto = pkt[9] & 0xff;
            int srcIp = Packets.u32(pkt, 12);
            int dstIp = Packets.u32(pkt, 16);
            byte[] body = Packets.slice(pkt, ihl, total - ihl);

            if (proto == Packets.PROTO_TCP) onTcp(srcIp, dstIp, body);
            else if (proto == Packets.PROTO_UDP) onUdp(srcIp, dstIp, body);
        }
        try { in.close(); } catch (IOException ignored) { }
        stop();
    }

    // ---------------- TCP ----------------

    private void onTcp(int srcIp, int dstIp, byte[] seg) {
        if (seg.length < 20) return;
        int srcPort = Packets.u16(seg, 0);
        int dstPort = Packets.u16(seg, 2);
        int seq = Packets.u32(seg, 4);
        int ack = Packets.u32(seg, 8);
        int off = (Packets.u8(seg, 12) >> 4) * 4;
        int flags = Packets.u8(seg, 13);
        int win = Packets.u16(seg, 14);
        if (off < 20 || off > seg.length) return;
        int plLen = seg.length - off;
        byte[] payload = plLen > 0 ? Packets.slice(seg, off, plLen) : null;

        boolean syn = (flags & 0x02) != 0;
        boolean fin = (flags & 0x01) != 0;
        boolean rst = (flags & 0x04) != 0;
        boolean ackF = (flags & 0x10) != 0;

        int key = flowKey(srcIp, srcPort, dstIp, dstPort);
        TcpFlow f = tcp.get(key);

        if (syn && !ackF) {
            if (f != null) {
                // 客户端重传 SYN：用同一个 ISN 再回一次 SYN-ACK，
                // 绝不能像旧代码那样 close 掉已有流 —— 那会把已经拨通、正在等响应的
                // 那条连接直接掐死，表现为「SYN-ACK 回了、目标也连上了，但数据永远不来」。
                writer.write(Packets.buildTcp(dstIp, dstPort, srcIp, srcPort,
                        f.snd() - 1, seq + 1, 0x12, null, 65535, 1400));
                Log.d(TAG, "flow " + Packets.ipStr(dstIp) + ":" + dstPort + " syn retransmit, re-ack");
                return;
            }
            TcpFlow nf = new TcpFlow(this, writer, srcIp, srcPort, dstIp, dstPort, seq, win);
            tcp.put(key, nf);
            writer.write(Packets.buildTcp(dstIp, dstPort, srcIp, srcPort,
                    nf.snd(), seq + 1, 0x12, null, 65535, 1400));
            nf.synSent();            // SYN 吃掉 ISN，数据从 ISN+1 起（差一就会静默丢包）
            nf.open(proxyHost, proxyPort, user, pass, Packets.ipStr(dstIp), dstPort, direct);
            return;
        }

        if (f == null) {
            if (!rst && ackF) {
                writer.write(Packets.buildTcp(dstIp, dstPort, srcIp, srcPort, ack, seq + plLen,
                        0x14, null, 65535, 0));
            }
            return;
        }

        if (rst) { tcp.remove(key); f.close(); return; }

        if (plLen > 0) f.ackIn(seq, payload);

        if (fin) {
            f.ackIn(seq + plLen + 1, null);
            tcp.remove(key);
            writer.write(Packets.buildTcp(dstIp, dstPort, srcIp, srcPort, f.snd(),
                    f.rcvNxt(), 0x11, null, 65535, 0));
            f.close();
        }
    }

    static int flowKey(int sIp, int sPort, int dIp, int dPort) {
        return (sIp * 31 + sPort) ^ (dIp * 17 + dPort);
    }

    // ---------------- UDP ----------------

    private void onUdp(int srcIp, int dstIp, byte[] dgram) {
        if (dgram.length < 8) return;
        int srcPort = Packets.u16(dgram, 0);
        int dstPort = Packets.u16(dgram, 2);
        int len = Packets.u16(dgram, 4) - 8;
        if (len <= 0 || len > dgram.length - 8) return;
        final byte[] payload = Packets.slice(dgram, 8, len);

        if (dstPort == DNS_PORT) {
            final String qname = Packets.dnsName(payload, 0);
            CachedAnswer hit = dns.get(qname);
            if (hit != null) {
                byte[] ans = DnsCache.reply(payload, hit.ip, hit.ttl);
                if (ans != null) {
                    writer.write(Packets.buildUdp(dstIp, dstPort, srcIp, srcPort, ans));
                    return;
                }
            }
            final int rSrcIp = dstIp, rSrcPort = dstPort, rDstIp = srcIp, rDstPort = srcPort;
            new Thread(() -> {
                byte[] up = resolve(payload, Packets.ipStr(dstIp), dstPort);
                if (up == null) return;
                int ip = DnsCache.firstA(up);
                if (ip != 0 && !qname.isEmpty()) dns.put(qname, ip, 300);
                writer.write(Packets.buildUdp(rSrcIp, rSrcPort, rDstIp, rDstPort, up));
            }, "curio-dns").start();
            return;
        }

        // 非 53 的 UDP：RELAY 模式下逐流转发（QUIC / NTP / 游戏联机都能过）；
        // TUNNEL 模式下不做 UDP 中转，浏览器会自动回落到 TCP。
        if (!direct) return;

        int key = flowKey(srcIp, srcPort, dstIp, dstPort);
        UdpFlow u = udp.get(key);
        if (u == null) {
            u = new UdpFlow(this, writer, srcIp, srcPort, dstIp, dstPort);
            udp.put(key, u);
            u.open();
        }
        u.send(payload);
    }

    /**
     * 解析一路 DNS 查询，按可靠性依次兜底。
     *
     * 旧逻辑在隧道模式下只走「经 SOCKS 到 1.1.1.1:53 的 TCP」，那条路在国内网络里
     * 基本是被重置的 —— 一次解析失败，整条链路上的域名就全废了，
     * 用户看到的就是「VPN 一开，网站全打不开」。
     * 现在：隧道优先（不泄露），失败依次退到本地直连 UDP 的国内公共 DNS。
     */
    private byte[] resolve(byte[] payload, String dstIp, int dstPort) {
        if (!direct) {
            byte[] up = DnsCache.forwardOverTcp(payload, proxyHost, proxyPort, user, pass);
            if (up != null) return up;
            Log.w(TAG, "dns via tunnel failed, falling back to local resolvers");
        }
        byte[] up = DnsCache.directUdp(payload, dstIp, dstPort);
        if (up != null) return up;
        String[] fallback = {"223.5.5.5", "119.29.29.29", "1.1.1.1"};
        for (String srv : fallback) {
            if (srv.equals(dstIp)) continue;
            up = DnsCache.directUdp(payload, srv, DNS_PORT);
            if (up != null) return up;
        }
        return null;
    }

    // ---------------- 写回 tun ----------------

    static final class PacketWriter {
        private final FileOutputStream out;
        private final Object lock = new Object();
        private volatile boolean closed;

        PacketWriter(ParcelFileDescriptor pfd) {
            out = new FileOutputStream(pfd.getFileDescriptor());
        }

        void write(byte[] pkt) {
            if (pkt == null || pkt.length == 0 || closed) return;
            synchronized (lock) {
                try { out.write(pkt); } catch (IOException e) {
                    Log.w(TAG, "tun write: " + e.getMessage());
                }
            }
        }

        void close() {
            if (closed) return;
            closed = true;
            try { out.close(); } catch (IOException ignored) { }
        }
    }

    // ---------------- 单条 TCP 流 ----------------

    static final class TcpFlow {
        private final TunLoop owner;
        private final PacketWriter writer;
        final int cIp, cPort, sIp, sPort;
        private volatile int sndVal;
        private volatile int rcvNxt;
        private volatile Socket sock;
        private final java.io.ByteArrayOutputStream pend =
                new java.io.ByteArrayOutputStream();
        private volatile boolean pending = true;
        private final AtomicBoolean dead = new AtomicBoolean(false);
        private final Object sndLock = new Object();

        TcpFlow(TunLoop owner, PacketWriter writer, int cIp, int cPort, int sIp, int sPort,
                int theirSeq, int win) {
            this.owner = owner;
            this.writer = writer;
            this.cIp = cIp; this.cPort = cPort; this.sIp = sIp; this.sPort = sPort;
            // ISN 本身要给 SYN-ACK 用；数据从 ISN+1 开始（SYN 占掉一个序号）。
            // 旧代码数据也从 ISN 开始，客户端当成重复段丢掉 ——
            // 表现就是握手成功、目标也连上了，但响应永远收不到。
            this.sndVal = (int) (System.nanoTime() & 0x7fffffff);
            this.rcvNxt = theirSeq + 1;
        }

        int snd() { return sndVal; }
        int rcvNxt() { return rcvNxt; }

        /**
         * SYN 占掉一个序号：SYN-ACK 发完必须把 sndVal 推进到 ISN+1，
         * 后面第一段数据才是 ISN+1。否则客户端把数据段当成 SYN 的重传直接丢掉 ——
         * 现象是 /proc/net/tcp 显示 ESTABLISHED、xray 也连上了目标，但响应永远回不来。
         * 调用点固定在 onTcp 里 SYN-ACK 写出之后、open() 之前，不存在并发。
         */
        void synSent() { sndVal = sndVal + 1; }

        void open(String host, int port, String user, String pass,
                  String dst, int dstPort, boolean direct) {
            new Thread(() -> {
                try {
                    Socket s = direct
                            ? connectDirect(dst, dstPort)
                            : Socks5.connect(host, port, user, pass, dst, dstPort, 12000);
                    if (s == null) {
                        Log.w(TAG, "flow " + dst + ":" + dstPort + " dial failed (direct=" + direct + ")");
                        close(); return;
                    }
                    Log.i(TAG, "flow " + dst + ":" + dstPort + " dial ok, queued=" + pend.size());
                    s.setTcpNoDelay(true);
                    sock = s;
                    // SOCKS 握手 / 拨号要几百毫秒，这期间客户端早就把 HTTP 请求发过来了。
                    // 旧代码在 sock 还是 null 时直接丢了 payload —— 表现就是隧道通了、
                    // SYN-ACK 也回了，但服务端永远收不到请求，页面一直转圈。
                    byte[] queued;
                    synchronized (pend) {
                        queued = pend.size() == 0 ? null : pend.toByteArray();
                        pend.reset();
                        pending = false;
                    }
                    if (queued != null) {
                        s.getOutputStream().write(queued);
                        s.getOutputStream().flush();
                    }
                    byte[] buf = new byte[4096];
                    int n;
                    while (!dead.get() && (n = s.getInputStream().read(buf)) > 0) {
                        int off = 0;
                        while (off < n) {
                            int chunk = Math.min(1200, n - off);
                            byte[] data = Packets.slice(buf, off, chunk);
                            int seq;
                            synchronized (sndLock) {
                                seq = sndVal;
                                sndVal += chunk;
                            }
                            writer.write(Packets.buildTcp(sIp, sPort, cIp, cPort, seq, rcvNxt,
                                    0x18, data, 65535, 0));
                            Log.d(TAG, "flow " + Packets.ipStr(sIp) + ":" + sPort
                                    + " -> " + chunk + "B seq=" + seq);
                            off += chunk;
                        }
                    }
                } catch (Exception e) {
                    Log.d(TAG, "flow " + Packets.ipStr(sIp) + ":" + sPort + " end: " + e.getMessage());
                } finally {
                    close();
                }
            }, "curio-flow").start();
        }

        private static Socket connectDirect(String dst, int port) {
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(dst, port), 12000);
                return s;
            } catch (IOException e) {
                return null;
            }
        }

        void ackIn(int seq, byte[] payload) {
            if (seq >= rcvNxt) rcvNxt = seq + (payload == null ? 0 : payload.length);
            if (payload != null && payload.length > 0) {
                Socket s = sock;
                if (s == null) {
                    // 拨号还没完成：先攒着，open() 成功后一次性补发。
                    synchronized (pend) {
                        if (pending && pend.size() < 256 * 1024) pend.write(payload, 0, payload.length);
                    }
                    return;
                }
                try {
                    s.getOutputStream().write(payload);
                    s.getOutputStream().flush();
                } catch (IOException e) {
                    close();
                }
            }
        }

        void close() {
            if (!dead.compareAndSet(false, true)) return;
            try { if (sock != null) sock.close(); } catch (IOException ignored) { }
            owner.tcp.remove(TunLoop.flowKey(cIp, cPort, sIp, sPort));
        }
    }

    // ---------------- 单条 UDP 流（RELAY 模式） ----------------

    static final class UdpFlow {
        private final TunLoop owner;
        private final PacketWriter writer;
        final int cIp, cPort, sIp, sPort;
        private volatile DatagramSocket sock;
        private final AtomicBoolean dead = new AtomicBoolean(false);

        UdpFlow(TunLoop owner, PacketWriter writer, int cIp, int cPort, int sIp, int sPort) {
            this.owner = owner;
            this.writer = writer;
            this.cIp = cIp; this.cPort = cPort; this.sIp = sIp; this.sPort = sPort;
        }

        void open() {
            try {
                DatagramSocket s = new DatagramSocket();
                s.connect(InetAddress.getByName(Packets.ipStr(sIp)), sPort);
                s.setSoTimeout(60000);
                sock = s;
            } catch (Exception e) {
                close();
                return;
            }
            new Thread(() -> {
                byte[] buf = new byte[2048];
                while (!dead.get()) {
                    try {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        sock.receive(p);
                        byte[] data = Packets.slice(p.getData(), p.getOffset(), p.getLength());
                        writer.write(Packets.buildUdp(sIp, sPort, cIp, cPort, data));
                    } catch (Exception e) {
                        break;
                    }
                }
                close();
            }, "curio-udp").start();
        }

        void send(byte[] payload) {
            DatagramSocket s = sock;
            if (s == null || dead.get()) return;
            try {
                s.send(new DatagramPacket(payload, payload.length));
            } catch (IOException e) {
                close();
            }
        }

        void close() {
            if (!dead.compareAndSet(false, true)) return;
            try { if (sock != null) sock.close(); } catch (Exception ignored) { }
            owner.udp.remove(TunLoop.flowKey(cIp, cPort, sIp, sPort));
        }
    }

    // ---------------- DNS ----------------

    static final class CachedAnswer {
        final int ip; final int ttl;
        CachedAnswer(int ip, int ttl) { this.ip = ip; this.ttl = ttl; }
    }

    static final class DnsCache {
        private final Map<String, CachedAnswer> m = new ConcurrentHashMap<>();

        CachedAnswer get(String q) {
            if (q == null || q.isEmpty()) return null;
            return m.get(q.toLowerCase());
        }

        void put(String q, int ip, int ttl) {
            if (q == null || q.isEmpty()) return;
            if (m.size() > 512) m.clear();
            m.put(q.toLowerCase(), new CachedAnswer(ip, ttl));
        }

        /** 从应答里取第一条 A 记录。 */
        static int firstA(byte[] dns) {
            try {
                int qd = Packets.u16(dns, 4);
                int i = 12;
                for (int k = 0; k < qd; k++) {
                    while ((dns[i] & 0xff) != 0) {
                        int len = dns[i] & 0xff;
                        if ((len & 0xc0) != 0) { i += 2; break; }
                        i += len + 1;
                    }
                    if ((dns[i] & 0xff) == 0) i += 1;
                    i += 4;
                }
                int an = Packets.u16(dns, 6);
                for (int k = 0; k < an; k++) {
                    if ((dns[i] & 0xc0) == 0xc0) i += 2;
                    else {
                        while ((dns[i] & 0xff) != 0) i += (dns[i] & 0xff) + 1;
                        i += 1;
                    }
                    int type = Packets.u16(dns, i);
                    int rdlen = Packets.u16(dns, i + 8);
                    i += 10;
                    if (type == 1 && rdlen == 4) return Packets.u32(dns, i);
                    i += rdlen;
                }
            } catch (Exception ignored) { }
            return 0;
        }

        /** 用查询报文伪造一个带 A 记录的应答。 */
        static byte[] reply(byte[] query, int ip, int ttl) {
            try {
                int qEnd = 12;
                while (qEnd < query.length && query[qEnd] != 0) qEnd += (query[qEnd] & 0xff) + 1;
                qEnd += 5;
                if (qEnd > query.length) return null;
                byte[] out = new byte[qEnd + 16];
                System.arraycopy(query, 0, out, 0, qEnd);
                out[2] = (byte) 0x81;    // QR=1, RD=1
                out[3] = (byte) 0x80;    // RA=1, RCODE=0
                Packets.put16(out, 6, 1);   // ANCOUNT
                Packets.put16(out, 8, 0);
                Packets.put16(out, 10, 0);
                int o = qEnd;
                out[o] = (byte) 0xc0; out[o + 1] = 12;      // name 指针
                Packets.put16(out, o + 2, 1);               // TYPE A
                Packets.put16(out, o + 4, 1);               // CLASS IN
                Packets.put32(out, o + 6, ttl);
                Packets.put16(out, o + 10, 4);
                Packets.put32(out, o + 12, ip);
                return out;
            } catch (Exception e) {
                return null;
            }
        }

        /** DNS over TCP/53 经 SOCKS5 出站。 */
        static byte[] forwardOverTcp(byte[] query, String host, int port, String user, String pass) {
            try (Socket s = Socks5.connect(host, port, user, pass, "1.1.1.1", DNS_PORT, 8000)) {
                if (s == null) return null;
                byte[] lp = {(byte) (query.length >> 8), (byte) query.length};
                s.getOutputStream().write(lp);
                s.getOutputStream().write(query);
                s.getOutputStream().flush();
                DataInputStream din = new DataInputStream(s.getInputStream());
                int len = din.readUnsignedShort();
                if (len <= 0 || len > 4096) return null;
                byte[] resp = new byte[len];
                din.readFully(resp);
                return resp;
            } catch (Exception e) {
                return null;
            }
        }

        /** 直接 UDP 查询（RELAY 模式）。 */
        static byte[] directUdp(byte[] query, String server, int port) {
            try (DatagramSocket s = new DatagramSocket()) {
                s.setSoTimeout(5000);
                InetAddress addr = InetAddress.getByName(server);
                s.send(new DatagramPacket(query, query.length, addr, port));
                byte[] buf = new byte[2048];
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                return Packets.slice(buf, p.getOffset(), p.getLength());
            } catch (Exception e) {
                return null;
            }
        }
    }
}
