package com.curio.tv.vpn;

import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.DataInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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
    /**
     * 刚关掉的流（key → 过期时间戳）。
     * 我们回 FIN 之后客户端还会回一个纯 ACK；那时流已从 tcp 表里删掉，
     * 不记住的话会被当成「不存在的连接」挨一发 RST，浏览器可能把已经收到的响应丢掉。
     */
    private final Map<Integer, Long> zombies = new ConcurrentHashMap<>();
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
        zombies.clear();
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
                        f.iss, seq + 1, 0x12, null, 65535, 1400));
                Log.d(TAG, "flow " + Packets.ipStr(dstIp) + ":" + dstPort + " syn retransmit, re-ack");
                return;
            }
            TcpFlow nf = new TcpFlow(this, writer, srcIp, srcPort, dstIp, dstPort, seq, win);
            tcp.put(key, nf);
            zombies.remove(key);          // 同一四元组被复用：旧的墓碑作废
            writer.write(Packets.buildTcp(dstIp, dstPort, srcIp, srcPort,
                    nf.snd(), seq + 1, 0x12, null, 65535, 1400));
            nf.synSent();            // SYN 吃掉 ISN，数据从 ISN+1 起（差一就会静默丢包）
            nf.open(proxyHost, proxyPort, user, pass, Packets.ipStr(dstIp), dstPort, direct);
            return;
        }

        if (f == null) {
            Long z = zombies.get(key);
            if (z != null) {
                if (z < System.currentTimeMillis()) zombies.remove(key, z);
                else if (!syn) return;    // 已关闭连接的尾巴（给 FIN 的 ACK、重传的 FIN）：吞掉，不回 RST
            }
            if (!rst && ackF) {
                writer.write(Packets.buildTcp(dstIp, dstPort, srcIp, srcPort, ack, seq + plLen,
                        0x14, null, 65535, 0));
            }
            return;
        }

        if (rst) { tcp.remove(key); f.close(); return; }

        // 每个带 ACK 的段都用来推进发送窗口、清掉已确认的重传缓存。
        if (ackF) f.onAck(ack, win);

        if (plLen > 0) {
            f.ackIn(seq, payload);
            // 收到数据立刻单独回一个纯 ACK。以前 ACK 号只搭在上游回包上带出去，
            // 上传 / 服务端响应慢的时候客户端一直收不到确认，只能反复 RTO 重传。
            writer.write(Packets.buildTcp(dstIp, dstPort, srcIp, srcPort, f.snd(), f.rcvNxt(),
                    0x10, null, 65535, 0));
        }

        if (fin) {
            // 客户端 FIN：只推进收包序号并回 ACK，做半关闭。
            // 上游回来的数据可能还没发完，不能在这里 close —— 旧代码直接删流关 socket，
            // 客户端半关闭后响应会被整段截断；FIN 的序号也得真的 +1，否则 ACK 号是错的。
            f.finIn(seq + plLen);
            writer.write(Packets.buildTcp(dstIp, dstPort, srcIp, srcPort, f.snd(),
                    f.rcvNxt(), 0x10, null, 65535, 0));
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
            final int qtype = Packets.dnsType(payload, 0);
            // AAAA（IPv6）查询直接回「无此记录」：TUN 只跑 IPv4，把 AAAA 转给上游
            // 要么白等一轮超时，要么拿回 v6 地址让浏览器去连一条不存在的路。
            // 而且缓存里存的只有 A 记录，绝不能拿 A 去答 AAAA。
            if (qtype == 28) {
                byte[] none = DnsCache.emptyReply(payload);
                if (none != null) writer.write(Packets.buildUdp(dstIp, dstPort, srcIp, srcPort, none));
                return;
            }
            if (qtype == 1) {
                CachedAnswer hit = dns.get(qname);
                if (hit != null) {
                    byte[] ans = DnsCache.reply(payload, hit.ip, hit.ttl);
                    if (ans != null) {
                        writer.write(Packets.buildUdp(dstIp, dstPort, srcIp, srcPort, ans));
                        return;
                    }
                }
            }
            final int rSrcIp = dstIp, rSrcPort = dstPort, rDstIp = srcIp, rDstPort = srcPort;
            new Thread(() -> {
                Answer up = resolve(payload, Packets.ipStr(dstIp), dstPort);
                if (up == null || up.msg == null) return;
                int ip = DnsCache.firstA(up.msg);
                // 只有经隧道拿到的答案才进缓存：明文 UDP 的结果可能被投毒 / 劫持，
                // 缓存 300 秒等于把错的 IP 钉死；这次照样把答案还给客户端，但下次再问。
                if (up.viaTunnel && qtype == 1 && ip != 0 && !qname.isEmpty()) dns.put(qname, ip, 300);
                writer.write(Packets.buildUdp(rSrcIp, rSrcPort, rDstIp, rDstPort, up.msg));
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
    /** 一次 DNS 解析的结果：报文 + 它是不是经隧道拿到的（决定能不能进缓存）。 */
    static final class Answer {
        final byte[] msg;
        final boolean viaTunnel;
        Answer(byte[] msg, boolean viaTunnel) { this.msg = msg; this.viaTunnel = viaTunnel; }
    }

    private Answer resolve(byte[] payload, String dstIp, int dstPort) {
        // 本机中继：App 进程被排除在 VPN 之外，Android 自己的解析器可以直接问底层
        // WiFi/私有 DNS（实测电视上能拿到可达的 CDN 节点）。先把系统解析结果合成
        // DNS 应答返回；它在网络切换、CDN 就近调度上比写死的公共 UDP DNS 可靠。
        if (direct && Packets.dnsType(payload, 0) == 1) {
            byte[] sys = DnsCache.systemResolve(payload);
            if (sys != null) return new Answer(sys, true);
        }
        if (!direct) {
            byte[] up = DnsCache.forwardOverTcp(payload, proxyHost, proxyPort, user, pass);
            if (up != null) return new Answer(up, true);
            Log.w(TAG, "dns via tunnel failed, falling back to local resolvers");
            // 隧道 DNS 失败时也先用 Android 系统解析器（本进程被排除在 VPN 外，走底层网络），
            // 再落到写死的公共 UDP DNS：电视实测公共 DNS 给的百度边缘 IP 不可达，系统解析器给的才通。
            if (Packets.dnsType(payload, 0) == 1) {
                byte[] sys = DnsCache.systemResolve(payload);
                if (sys != null) return new Answer(sys, true);
            }
        }
        // 直连解析的顺序：国内公共 DNS 放最前面。
        // 之前先问 Builder 下发的 1.1.1.1 / 8.8.8.8 —— 国内网络里这两个 TCP/UDP 53 经常不通，
        // 每次缓存未命中的解析都要白等 5 秒超时才轮到下一个，页面就像半天打不开。
        // 隧道模式下隧道已经失败才走到这里，同样不必再先去撞一次 1.1.1.1。
        String[] order = {"223.5.5.5", "119.29.29.29", dstIp, "1.1.1.1"};
        for (int i = 0; i < order.length; i++) {
            String srv = order[i];
            boolean seen = false;
            for (int k = 0; k < i; k++) if (order[k].equals(srv)) { seen = true; break; }
            if (seen) continue;
            byte[] up = i < 2
                    ? DnsCache.directUdp(payload, srv, DNS_PORT, 3000)
                    : DnsCache.directUdp(payload, srv, DNS_PORT, 2500);
            if (up != null) return new Answer(up, false);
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
        /** 本端初始序号（SYN 用）。 */
        private final int iss;
        private volatile int sndVal;
        private volatile int rcvNxt;
        private volatile Socket sock;
        /** 还没拨通上游前收到的请求数据（上限 256KB）。 */
        private final ByteArrayOutputStream pend = new ByteArrayOutputStream();
        private volatile boolean pending = true;
        /** 拨通后待发送的数据：tun 读线程只入队，由独立发送线程写 socket。 */
        private final LinkedBlockingQueue<byte[]> outq = new LinkedBlockingQueue<>();
        private static final byte[] END = new byte[0];
        private static final int MAX_QUEUED = 256 * 1024;
        private final AtomicInteger queued = new AtomicInteger();
        private final AtomicBoolean dead = new AtomicBoolean(false);
        /** 客户端 FIN 过：上行数据写完后 shutdownOutput，下行继续读到 EOF。 */
        private volatile boolean clientFin;

        /** 下行（socket → tun）的可靠传输状态。 */
        private final Object fcLock = new Object();
        private static final class Seg {
            final int seq;
            final byte[] data;
            long lastSent;
            Seg(int seq, byte[] data) { this.seq = seq; this.data = data; this.lastSent = System.currentTimeMillis(); }
        }
        private final java.util.ArrayDeque<Seg> inflight = new java.util.ArrayDeque<>();
        private int sndUna;            // 客户端已确认到的位置（不含）
        private int sndWnd;            // 客户端最近通告的窗口（从它 ACK 的位置算起）
        private volatile boolean finSent;
        private volatile boolean finAcked;
        private volatile int finSeqSent;
        private volatile long lastFinSent;
        private volatile int rto = 800;

        TcpFlow(TunLoop owner, PacketWriter writer, int cIp, int cPort, int sIp, int sPort,
                int theirSeq, int win) {
            this.owner = owner;
            this.writer = writer;
            this.cIp = cIp; this.cPort = cPort; this.sIp = sIp; this.sPort = sPort;
            // ISN 本身要给 SYN-ACK 用；数据从 ISN+1 开始（SYN 占掉一个序号）。
            // 必须记下来：SYN 重传时不能拿 snd()-1 反推（那时可能早发过数据了）。
            this.iss = (int) (System.nanoTime() & 0x7fffffff);
            this.sndVal = this.iss;
            this.sndUna = this.iss;
            this.sndWnd = win & 0xffff;
            this.rcvNxt = theirSeq + 1;
        }

        int snd() { return sndVal; }
        int rcvNxt() { return rcvNxt; }

        /** SYN 占掉一个序号：SYN-ACK 发完把 sndVal 推进到 ISN+1，后面第一段数据才是 ISN+1。 */
        void synSent() { sndVal = sndVal + 1; sndUna = iss; }

        /** 客户端 ACK：推进发送窗口、释放已确认段、恢复 RTO。 */
        void onAck(int ack, int win) {
            synchronized (fcLock) {
                sndWnd = win & 0xffff;
                if ((ack - sndUna) > 0 && (sndVal - ack) >= 0) {
                    sndUna = ack;
                    rto = 800;
                    if (finSent && (sndUna - (finSeqSent + 1)) >= 0) finAcked = true;
                }
                while (!inflight.isEmpty()) {
                    Seg s = inflight.peekFirst();
                    if ((ack - (s.seq + s.data.length)) >= 0) inflight.pollFirst();
                    else break;
                }
                fcLock.notifyAll();
            }
        }

        /** 等对端窗口腾出 need 字节（必须在 fcLock 内调用；wait 会临时释放锁）。 */
        private void awaitWindowLocked(int need) {
            while (!dead.get() && (sndWnd - (sndVal - sndUna)) < need) {
                try { fcLock.wait(200); } catch (InterruptedException e) { return; }
            }
        }

        void open(String host, int port, String user, String pass,
                  String dst, int dstPort, boolean direct) {
            new Thread(() -> {
                try {
                    Socket s = direct
                            ? connectDirect(dst, dstPort)
                            : Socks5.connect(host, port, user, pass, dst, dstPort, 12000);
                    if (s == null) {
                        Log.w(TAG, "flow " + dst + ":" + dstPort + " dial failed (direct=" + direct + ")");
                        // 拨不通直接 RST，别让客户端对着一个永远没有响应的连接重试到超时。
                        writer.write(Packets.buildTcp(sIp, sPort, cIp, cPort, sndVal, rcvNxt, 0x14, null, 0, 0));
                        return;
                    }
                    s.setTcpNoDelay(true);
                    sock = s;
                    // 拨号期间客户端早就把 HTTP 请求发过来了：把攒下的先塞进发送队列。
                    // 入队、补 END、翻 pending 三步必须在同一把 pend 锁里：
                    // 否则并发的客户端 FIN 会把 END 插到攒下的数据前面，那批数据就永远发不出去。
                    byte[] first;
                    synchronized (pend) {
                        first = pend.size() == 0 ? null : pend.toByteArray();
                        pend.reset();
                        if (first != null && first.length > 0) {
                            queued.addAndGet(first.length);
                            outq.offer(first);
                        }
                        if (clientFin) outq.offer(END);
                        pending = false;
                    }
                    Log.i(TAG, "flow " + dst + ":" + dstPort + " dial ok, queued="
                            + (first == null ? 0 : first.length));
                    // 发送线程独立：ackIn 只入队，绝不在 tun 读线程里阻塞写 socket，
                    // 否则一条慢流（上传 / 服务端窗口满）会把整条隧道的收包全卡死。
                    final Socket fs = s;
                    new Thread(() -> txLoop(fs), "curio-flow-tx").start();
                    new Thread(this::retransmitLoop, "curio-flow-rx").start();

                    byte[] buf = new byte[4096];
                    int n;
                    while (!dead.get() && (n = s.getInputStream().read(buf)) > 0) {
                        int off = 0;
                        while (off < n) {
                            int chunk = Math.min(1200, n - off);
                            byte[] data = Packets.slice(buf, off, chunk);
                            int seq;
                            synchronized (fcLock) {
                                // 对端窗口满了就先别发：窗口外的段会被对端内核直接丢掉，
                                // 而旧代码既不控窗也不重传，丢一段整条 TLS 流就永远卡在那里。
                                awaitWindowLocked(chunk);
                                if (dead.get()) return;
                                seq = sndVal;
                                sndVal += chunk;
                                inflight.addLast(new Seg(seq, data));
                            }
                            writer.write(Packets.buildTcp(sIp, sPort, cIp, cPort, seq, rcvNxt,
                                    0x18, data, 65535, 0));
                            off += chunk;
                        }
                    }
                    if (!dead.get()) {
                        // 上游正常关闭（读到 EOF）：必须回 FIN 给客户端。
                        // 旧代码从不发 FIN，靠 Connection: close 结束的响应只能一直挂到超时。
                        int finSeq;
                        synchronized (fcLock) {
                            awaitWindowLocked(1);
                            if (dead.get()) return;
                            finSeq = sndVal;
                            sndVal += 1;                 // FIN 自己占一个序号
                            finSeqSent = finSeq;
                            lastFinSent = System.currentTimeMillis();
                            finSent = true;
                        }
                        writer.write(Packets.buildTcp(sIp, sPort, cIp, cPort, finSeq, rcvNxt,
                                0x11, null, 65535, 0));
                        // 等客户端把数据连同 FIN 一起确认了再关流。
                        // 以前写完 FIN 立刻 close() 把流从表里删掉：最后几段要是被窗口挤掉，
                        // 重传线程也没了，客户端只能拿到半截响应。
                        long deadline = System.currentTimeMillis() + 15000;
                        synchronized (fcLock) {
                            while (!dead.get() && !finAcked && System.currentTimeMillis() < deadline) {
                                try { fcLock.wait(200); } catch (InterruptedException ie) { break; }
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.d(TAG, "flow " + Packets.ipStr(sIp) + ":" + sPort + " end: " + e.getMessage());
                } finally {
                    close();
                }
            }, "curio-flow").start();
        }

        /** 发送线程：把 ackIn 入队的上行数据按顺序写给上游；队列空时阻塞在 take()。 */
        private void txLoop(Socket s) {
            try {
                OutputStream os = s.getOutputStream();
                while (!dead.get()) {
                    byte[] d = outq.take();
                    if (d == END) break;
                    queued.addAndGet(-d.length);
                    os.write(d);
                    os.flush();
                }
                if (!dead.get()) {
                    // 客户端 FIN 了：上行数据已经全部交给内核，半关闭写方向让服务端看到 EOF；
                    // 读方向继续，响应还能回来。
                    try { s.shutdownOutput(); } catch (Exception ignored) { }
                }
            } catch (Exception e) {
                close();
            }
        }

        /** 下行重传：超时没被确认的段原样重发（go-back-N），FIN 也重发。 */
        private void retransmitLoop() {
            while (!dead.get()) {
                try { Thread.sleep(150); } catch (InterruptedException e) { return; }
                long now = System.currentTimeMillis();
                java.util.List<byte[]> resend = null;
                boolean resendFin = false;
                synchronized (fcLock) {
                    if (!inflight.isEmpty()) {
                        Seg head = inflight.peekFirst();
                        if (now - head.lastSent >= rto) {
                            resend = new java.util.ArrayList<>(inflight.size());
                            for (Seg s : inflight) {
                                resend.add(Packets.buildTcp(sIp, sPort, cIp, cPort, s.seq, rcvNxt,
                                        0x18, s.data, 65535, 0));
                                s.lastSent = now;
                            }
                            rto = Math.min(rto * 2, 4000);
                            Log.d(TAG, "flow " + Packets.ipStr(sIp) + ":" + sPort
                                    + " retransmit " + resend.size() + " seg(s)");
                        }
                    } else if (finSent && !finAcked && now - lastFinSent >= rto) {
                        resendFin = true;
                        lastFinSent = now;
                        rto = Math.min(rto * 2, 4000);
                    }
                }
                if (resend != null) for (byte[] pkt : resend) writer.write(pkt);
                if (resendFin) {
                    writer.write(Packets.buildTcp(sIp, sPort, cIp, cPort, finSeqSent, rcvNxt,
                            0x11, null, 65535, 0));
                }
            }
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

        /**
         * 客户端发来的一段数据。
         * 先裁掉已经确认过的字节（重传 / 部分重叠），再把新字节交给上游 ——
         * 旧代码来者不拒，客户端每重传一次就把同一段再写一遍，TLS 流直接被写坏。
         */
        void ackIn(int seq, byte[] payload) {
            int len = payload == null ? 0 : payload.length;
            if (len == 0) return;
            if (seq < rcvNxt) {
                int overlap = rcvNxt - seq;
                if (overlap >= len) return;                 // 整段都是旧的
                payload = Packets.slice(payload, overlap, len - overlap);
                seq = rcvNxt;
                len = payload.length;
            }
            rcvNxt = seq + len;
            if (pending) {
                synchronized (pend) {
                    if (pending) {
                        // 还没拨通：先攒着，open() 成功后一次性补发
                        if (pend.size() + len <= MAX_QUEUED) pend.write(payload, 0, len);
                        return;
                    }
                }
            }
            if (dead.get()) return;
            if (queued.get() + len > MAX_QUEUED) {
                Log.w(TAG, "flow " + Packets.ipStr(sIp) + ":" + sPort + " tx queue full, drop " + len + "B");
                return;
            }
            queued.addAndGet(len);
            outq.offer(payload);
        }

        /** 客户端 FIN：FIN 占一个序号，推进 rcvNxt；并让发送线程做完上行后做半关闭。 */
        void finIn(int finSeq) {
            if (finSeq >= rcvNxt) rcvNxt = finSeq + 1;
            synchronized (pend) {
                if (clientFin) return;
                clientFin = true;
                if (!pending) outq.offer(END);
            }
        }

        void close() {
            if (!dead.compareAndSet(false, true)) return;
            outq.offer(END);
            synchronized (fcLock) { fcLock.notifyAll(); }
            try { if (sock != null) sock.close(); } catch (IOException ignored) { }
            int key = TunLoop.flowKey(cIp, cPort, sIp, sPort);
            owner.tcp.remove(key, this);
            owner.zombies.put(key, System.currentTimeMillis() + 8000);
            if (owner.zombies.size() > 2048) {
                long now = System.currentTimeMillis();
                for (Map.Entry<Integer, Long> e : owner.zombies.entrySet()) {
                    if (e.getValue() < now) owner.zombies.remove(e.getKey(), e.getValue());
                }
            }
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
            return replyMany(query, new int[]{ip}, ttl);
        }

        /** 用查询报文伪造一个带多条 A 记录的应答（客户端可以多 IP 重试）。 */
        static byte[] replyMany(byte[] query, int[] ips, int ttl) {
            try {
                int qEnd = 12;
                while (qEnd < query.length && query[qEnd] != 0) qEnd += (query[qEnd] & 0xff) + 1;
                qEnd += 5;
                if (qEnd > query.length) return null;
                int n = Math.min(ips.length, 8);
                byte[] out = new byte[qEnd + 16 * n];
                System.arraycopy(query, 0, out, 0, qEnd);
                out[2] = (byte) 0x81;    // QR=1, RD=1
                out[3] = (byte) 0x80;    // RA=1, RCODE=0
                Packets.put16(out, 6, n);   // ANCOUNT
                Packets.put16(out, 8, 0);
                Packets.put16(out, 10, 0);
                int o = qEnd;
                for (int i = 0; i < n; i++) {
                    out[o] = (byte) 0xc0; out[o + 1] = 12;      // name 指针
                    Packets.put16(out, o + 2, 1);               // TYPE A
                    Packets.put16(out, o + 4, 1);               // CLASS IN
                    Packets.put32(out, o + 6, ttl);
                    Packets.put16(out, o + 10, 4);
                    Packets.put32(out, o + 12, ips[i]);
                    o += 16;
                }
                return out;
            } catch (Exception e) {
                return null;
            }
        }

        /** 用 Android 系统解析器解析 A 记录并合成 DNS 应答；失败返回 null 走兜底。 */
        static byte[] systemResolve(byte[] query) {
            try {
                String name = Packets.dnsName(query, 0);
                if (name == null || name.isEmpty()) return null;
                InetAddress[] all = InetAddress.getAllByName(name);
                ArrayList<Integer> ips = new ArrayList<>();
                for (InetAddress a : all) {
                    byte[] raw = a == null ? null : a.getAddress();
                    if (raw != null && raw.length == 4 && !ips.contains(Packets.u32(raw, 0))) {
                        ips.add(Packets.u32(raw, 0));
                    }
                }
                if (ips.isEmpty()) return null;
                int[] v4 = new int[ips.size()];
                for (int i = 0; i < v4.length; i++) v4[i] = ips.get(i);
                return replyMany(query, v4, 60);
            } catch (Exception e) {
                return null;
            }
        }

        /**
         * 回一个「没有该类型的记录」的应答：NOERROR、0 条答案，只把问题原样带回。
         * 用于打发 AAAA 查询 —— 让客户端立刻改用 A，而不是干等一轮超时。
         */
        static byte[] emptyReply(byte[] query) {
            try {
                int qEnd = questionEnd(query);
                if (qEnd < 0) return null;
                byte[] out = new byte[qEnd];
                System.arraycopy(query, 0, out, 0, qEnd);
                out[2] = (byte) 0x81;    // QR=1, RD=1
                out[3] = (byte) 0x80;    // RA=1, RCODE=0
                Packets.put16(out, 6, 0);   // ANCOUNT
                Packets.put16(out, 8, 0);
                Packets.put16(out, 10, 0);
                return out;
            } catch (Exception e) {
                return null;
            }
        }

        /** 问题区（QNAME + QTYPE + QCLASS）结束位置；报文不完整返回 -1。 */
        private static int questionEnd(byte[] query) {
            int i = 12;
            while (i < query.length) {
                int len = query[i] & 0xff;
                if (len == 0) { i += 1; break; }
                if ((len & 0xc0) != 0) { i += 2; break; }
                i += len + 1;
            }
            if (i + 4 > query.length) return -1;
            return i + 4;
        }

        /** DNS over TCP/53 经 SOCKS5 出站。 */
        static byte[] forwardOverTcp(byte[] query, String host, int port, String user, String pass) {
            try (Socket s = Socks5.connect(host, port, user, pass, "1.1.1.1", DNS_PORT, 4000)) {
                if (s == null) return null;
                // 旧代码的分层超时已经设回 0（无限等）。节点接下连接却不回 DNS 时，
                // curio-dns 线程会永远挂在这里，客户端一条应答都拿不到。这里必须有超时。
                s.setSoTimeout(4500);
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

        /** 直接 UDP 查询。 */
        static byte[] directUdp(byte[] query, String server, int port, int timeoutMs) {
            try (DatagramSocket s = new DatagramSocket()) {
                s.setSoTimeout(timeoutMs);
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
