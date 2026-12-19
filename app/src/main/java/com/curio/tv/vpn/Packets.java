package com.curio.tv.vpn;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.ByteBuffer;

/** IPv4 / TCP / UDP 头构造与解析。够用就行，不做分片与选项。 */
public final class Packets {

    public static final int PROTO_TCP = 6;
    public static final int PROTO_UDP = 17;

    private Packets() {}

    public static int u8(byte[] b, int i) { return b[i] & 0xff; }

    public static int u16(byte[] b, int i) { return ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff); }

    public static int u32(byte[] b, int i) {
        return ((b[i] & 0xff) << 24) | ((b[i + 1] & 0xff) << 16) | ((b[i + 2] & 0xff) << 8) | (b[i + 3] & 0xff);
    }

    public static String ipStr(int ip) {
        return (ip >>> 24) + "." + ((ip >>> 16) & 0xff) + "." + ((ip >>> 8) & 0xff) + "." + (ip & 0xff);
    }

    public static int ipInt(String s) {
        String[] p = s.split("\\.");
        return (Integer.parseInt(p[0]) << 24) | (Integer.parseInt(p[1]) << 16)
                | (Integer.parseInt(p[2]) << 8) | Integer.parseInt(p[3]);
    }

    /**
     * 把一个字节区间累加进 16 位反码和（不取反，方便分段累加）。
     * 想拿最终校验和：先把各段都 add() 进去，最后 addPseudo()，再 fold() 取 ~。
     */
    private static int add(int s, byte[] d, int off, int len) {
        int i = off;
        while (len > 1) {
            s += ((d[i] & 0xff) << 8) | (d[i + 1] & 0xff);
            i += 2;
            len -= 2;
        }
        if (len == 1) s += (d[i] & 0xff) << 8;
        return fold(s);
    }

    /** 反码累加的进位折叠。 */
    static int fold(int s) {
        while ((s >> 16) != 0) s = (s & 0xffff) + (s >> 16);
        return s;
    }

    /**
     * 伪首部：源地址、目的地址、零、协议号、上层长度。
     * 旧版本漏了「上层长度」这一项，并且把反码链式相加当成普通加法用，
     * 算出来的校验和是错的 —— 结果是 tun 里写出去的所有包都被内核静默丢掉，
     * 表现就是「VPN 显示已连接，但浏览器怎么都打不开」。
     */
    private static int addPseudo(int s, byte[] p, int proto, int upperLen) {
        s = add(s, p, 12, 8);
        s += proto;
        s += upperLen;
        return fold(s);
    }

    public static byte[] buildTcp(int srcIp, int srcPort, int dstIp, int dstPort,
                                  int seq, int ack, int flags, byte[] payload, int win, int mss) {
        int optLen = mss > 0 ? 4 : 0;
        int tcpLen = 20 + optLen;
        int pl = payload == null ? 0 : payload.length;
        int total = 20 + tcpLen + pl;
        byte[] p = new byte[total];

        p[0] = 0x45;
        p[1] = 0;
        put16(p, 2, total);
        put16(p, 4, 0);
        put16(p, 6, 0x4000);
        p[8] = 64;
        p[9] = (byte) PROTO_TCP;
        put16(p, 10, 0);
        put32(p, 12, srcIp);
        put32(p, 16, dstIp);
        put16(p, 10, ~fold(add(0, p, 0, 20)) & 0xffff);

        int t = 20;
        put16(p, t, srcPort);
        put16(p, t + 2, dstPort);
        put32(p, t + 4, seq);
        put32(p, t + 8, ack);
        // 数据偏移是「整个 TCP 头长度 / 4」，不是「选项长度 / 4」。
        // 旧代码写成 optLen/4：带 MSS 选项时头部实际 24 字节却宣称 4 字节，
        // 不带选项时宣称 0 字节，对端一律丢包 —— 表现为隧道里所有 TCP 都超时。
        p[t + 12] = (byte) (((20 + optLen) / 4) << 4);
        p[t + 13] = (byte) flags;
        put16(p, t + 14, win);
        put16(p, t + 16, 0);
        put16(p, t + 18, 0);
        if (optLen == 4) {
            p[t + 20] = 2;
            p[t + 21] = 4;
            put16(p, t + 22, mss);
        }
        if (pl > 0) System.arraycopy(payload, 0, p, 20 + tcpLen, pl);

        int ck = add(0, p, t, tcpLen + pl);
        ck = addPseudo(ck, p, PROTO_TCP, tcpLen + pl);
        put16(p, t + 16, ~ck & 0xffff);
        return p;
    }

    public static byte[] buildUdp(int srcIp, int srcPort, int dstIp, int dstPort, byte[] payload) {
        int pl = payload.length;
        int total = 20 + 8 + pl;
        byte[] p = new byte[total];
        p[0] = 0x45;
        put16(p, 2, total);
        put16(p, 6, 0x4000);
        p[8] = 64;
        p[9] = (byte) PROTO_UDP;
        put32(p, 12, srcIp);
        put32(p, 16, dstIp);
        put16(p, 10, ~fold(add(0, p, 0, 20)) & 0xffff);

        put16(p, 20, srcPort);
        put16(p, 22, dstPort);
        put16(p, 24, 8 + pl);
        put16(p, 26, 0);
        System.arraycopy(payload, 0, p, 28, pl);

        int ck = add(0, p, 20, 8 + pl);
        ck = addPseudo(ck, p, PROTO_UDP, 8 + pl);
        ck = ~ck & 0xffff;
        put16(p, 26, ck == 0 ? 0xffff : ck);
        return p;
    }

    static void put16(byte[] b, int i, int v) {
        b[i] = (byte) (v >> 8);
        b[i + 1] = (byte) v;
    }

    static void put32(byte[] b, int i, int v) {
        b[i] = (byte) (v >> 24);
        b[i + 1] = (byte) (v >> 16);
        b[i + 2] = (byte) (v >> 8);
        b[i + 3] = (byte) v;
    }

    /** DNS 查询名转成文本，仅用于日志；失败返回空串。 */
    public static String dnsName(byte[] dns, int off) {
        try {
            int qi = off + 12;
            StringBuilder sb = new StringBuilder();
            int guard = 0;
            while (guard++ < 64) {
                int len = dns[qi] & 0xff;
                if (len == 0) break;
                if ((len & 0xc0) != 0) return sb.toString();
                sb.append(new String(dns, qi + 1, len, "US-ASCII")).append('.');
                qi += len + 1;
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** DNS 查询里的 QTYPE（1=A，28=AAAA，5=CNAME…）；报文不完整返回 0。 */
    public static int dnsType(byte[] dns, int off) {
        try {
            int qi = off + 12;
            int guard = 0;
            while (guard++ < 64) {
                int len = dns[qi] & 0xff;
                if (len == 0) { qi += 1; break; }
                if ((len & 0xc0) != 0) { qi += 2; break; }
                qi += len + 1;
            }
            return ((dns[qi] & 0xff) << 8) | (dns[qi + 1] & 0xff);
        } catch (Exception e) {
            return 0;
        }
    }

    public static String toAddr(InetAddress a) {
        if (a instanceof Inet4Address) return a.getHostAddress();
        return a.getHostAddress();
    }

    public static byte[] slice(byte[] src, int from, int len) {
        byte[] out = new byte[len];
        System.arraycopy(src, from, out, 0, len);
        return out;
    }

    public static ByteBuffer wrap(byte[] b) { return ByteBuffer.wrap(b); }
}
