package com.curio.tv.vpn;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 最小 SOCKS5 客户端（CONNECT 命令，无认证 / 用户名密码）。
 * 所有 TCP 都由它出隧道，节点切换 = 换这个上游地址。
 */
public final class Socks5 {

    private Socks5() {}

    public static Socket connect(String proxyHost, int proxyPort, String user, String pass,
                                 String dstHost, int dstPort, int timeoutMs) throws IOException {
        Socket s = new Socket();
        s.setTcpNoDelay(true);
        s.connect(new InetSocketAddress(proxyHost, proxyPort), timeoutMs);
        s.setSoTimeout(timeoutMs);

        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();

        boolean auth = user != null && !user.isEmpty();
        // 握手只有 3 个字节：VER / NMETHODS / METHOD（多写一个字节会被上游当成请求头，报 unknown command）
        out.write(0x05);
        out.write(auth ? 0x02 : 0x01);
        out.write(auth ? 0x02 : 0x00);
        out.flush();

        byte[] sel = readN(in, 2);
        if (sel[0] != 0x05) throw new IOException("socks: bad version");
        if (sel[1] == 0x02) {
            if (!auth) throw new IOException("socks: auth required");
            byte[] u = user.getBytes("UTF-8");
            byte[] p = pass == null ? new byte[0] : pass.getBytes("UTF-8");
            out.write(0x01);
            out.write(u.length); out.write(u);
            out.write(p.length); out.write(p);
            out.flush();
            byte[] ar = readN(in, 2);
            if (ar[1] != 0x00) throw new IOException("socks: auth failed");
        } else if (sel[1] != 0x00) {
            throw new IOException("socks: no acceptable method");
        }

        out.write(new byte[]{0x05, 0x01, 0x00});
        // 目标本来是 IPv4 字面量就直接用 ATYP=IPv4 发（4 字节）。
        // 旧代码一律当域名（ATYP=3）发：Xray 的 routing.domainStrategy=AsIs 时
        // 拿不到 IP，geoip:cn / geoip:private 这些按 IP 匹配的分流规则对 tun 流量全失效。
        byte[] v4 = parseIpv4(dstHost);
        if (v4 != null) {
            out.write(0x01);
            out.write(v4);
        } else {
            byte[] host = dstHost.getBytes("UTF-8");
            if (host.length > 255) throw new IOException("socks: host too long");
            out.write(0x03);
            out.write(host.length);
            out.write(host);
        }
        out.write((dstPort >> 8) & 0xff);
        out.write(dstPort & 0xff);
        out.flush();

        byte[] rep = readN(in, 4);
        if (rep[1] != 0x00) throw new IOException("socks: connect failed code " + rep[1]);
        int addrType = rep[3] & 0xff;
        if (addrType == 0x01) {
            readN(in, 4 + 2);
        } else if (addrType == 0x03) {
            int len = readN(in, 1)[0] & 0xff;
            readN(in, len + 2);
        } else if (addrType == 0x04) {
            readN(in, 16 + 2);
        }
        s.setSoTimeout(0);
        return s;
    }

    /** 严格解析点分十进制 IPv4；不是合法的四段 0-255 就返回 null（不触发 DNS）。 */
    private static byte[] parseIpv4(String s) {
        if (s == null) return null;
        int n = s.length();
        if (n < 7 || n > 15) return null;
        byte[] out = new byte[4];
        int part = 0, val = 0, digits = 0;
        for (int i = 0; i <= n; i++) {
            char c = i < n ? s.charAt(i) : '.';
            if (c >= '0' && c <= '9') {
                val = val * 10 + (c - '0');
                digits++;
                if (digits > 3 || val > 255) return null;
            } else if (c == '.') {
                if (digits == 0 || part > 3) return null;
                out[part++] = (byte) val;
                val = 0;
                digits = 0;
            } else {
                return null;
            }
        }
        return part == 4 ? out : null;
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) throw new IOException("socks: eof");
            off += r;
        }
        return b;
    }
}
