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

        byte[] host = dstHost.getBytes("UTF-8");
        out.write(new byte[]{0x05, 0x01, 0x00, 0x03, (byte) host.length});
        out.write(host);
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
