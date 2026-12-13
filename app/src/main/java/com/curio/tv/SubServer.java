package com.curio.tv;

import android.util.Log;

import com.curio.tv.vpn.Node;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.Collections;
import java.util.List;

/**
 * 局域网填表：电视上打字太痛苦，所以开一个很小的网页，用手机把订阅链接贴进去。
 *
 * 两种用法：
 * 1) 键盘模式：点「订阅链接」时 start(cb)，键盘顶上显示地址，收起键盘就 stop()。
 * 2) 手机模式：VPN 面板点「手机添加」时 start(host)，页面会一直开着，
 *    手机上能看见当前节点列表、能加新节点、能删节点，直到再点一次关掉。
 *
 * 只监听一个表单页，不提供任何文件访问，也不做持久化。
 */
public final class SubServer {

    private static final String TAG = "CurioSubSrv";
    private static final int[] PORTS = {8899, 8900, 8901, 8902, 8903};

    public interface Cb {
        /** 手机那边提交上来的原文（可能是订阅地址，也可能是一堆 vless:// 链接）。 */
        void onLinks(String raw);
    }

    /** 手机模式用：除了收链接，还要能把当前节点列出来、能删。 */
    public interface Host extends Cb {
        List<Node> nodes();
        void onDelete(String uri);
    }

    private static ServerSocket server;
    private static Thread worker;
    private static volatile int port = 0;         /** 0 = 没开 */
    private static volatile boolean persistent;   /** true = 手机模式（收起键盘不关） */

    private SubServer() { }

    public static synchronized int start(Cb cb) {
        return start(cb, false);
    }

    /** 手机模式：一直开着，直到显式 stop()。 */
    public static synchronized int startPersistent(Host host) {
        return start(host, true);
    }

    private static synchronized int start(Cb cb, boolean keep) {
        stop();
        for (int p : PORTS) {
            try {
                ServerSocket s = new ServerSocket(p);
                s.setReuseAddress(true);
                server = s;
                port = p;
                break;
            } catch (Throwable e) {
                Log.w(TAG, "bind " + p + " failed: " + e.getMessage());
            }
        }
        if (server == null) {
            port = 0;
            return 0;
        }
        persistent = keep;
        final ServerSocket srv = server;
        worker = new Thread(() -> loop(srv, cb), "curio-sub-http");
        worker.setDaemon(true);
        worker.start();
        Log.i(TAG, "listening on " + port + " ip=" + lanIp() + " persistent=" + keep);
        return port;
    }

    public static synchronized void stop() {
        try { if (server != null) server.close(); } catch (Throwable ignored) { }
        server = null;
        port = 0;
        persistent = false;
    }

    /** 键盘收起时调用：手机模式开着的话不动它。 */
    public static void stopIfTransient() {
        if (!persistent) stop();
    }

    public static boolean isRunning() {
        return server != null && port > 0;
    }

    public static boolean isPersistent() {
        return persistent && isRunning();
    }

    public static int port() {
        return port;
    }

    /** 完整的手机访问地址，没开会返回空串。 */
    public static String url() {
        if (!isRunning()) return "";
        return "http://" + lanIp() + ":" + port();
    }

    /** 电视在局域网里的 IPv4，找不到就回 127.0.0.1。 */
    public static String lanIp() {
        try {
            List<NetworkInterface> all = Collections.list(NetworkInterface.getNetworkInterfaces());
            String fallback = null;
            for (NetworkInterface ni : all) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip == null || ip.startsWith("127.")) continue;
                    // wlan0 / eth0 优先
                    String n = ni.getName() == null ? "" : ni.getName();
                    if (n.startsWith("wlan") || n.startsWith("eth")) return ip;
                    if (fallback == null) fallback = ip;
                }
            }
            if (fallback != null) return fallback;
        } catch (Throwable e) {
            Log.w(TAG, "lanIp: " + e.getMessage());
        }
        return "127.0.0.1";
    }

    private static void loop(ServerSocket srv, Cb cb) {
        while (true) {
            Socket c = null;
            try {
                c = srv.accept();
            } catch (Throwable e) {
                Log.i(TAG, "accept end: " + e.getMessage());
                return;                       // stop() 关掉 socket 就会走到这里
            }
            try {
                handle(c, cb);
            } catch (Throwable e) {
                Log.w(TAG, "handle: " + e.getMessage());
            } finally {
                try { c.close(); } catch (Throwable ignored) { }
            }
        }
    }

    private static void handle(Socket c, Cb cb) throws Exception {
        c.setSoTimeout(15000);
        InputStream in = c.getInputStream();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        String first = r.readLine();
        if (first == null) return;
        String[] parts = first.split(" ");
        String method = parts.length > 0 ? parts[0] : "GET";

        int len = 0;
        String line;
        while ((line = r.readLine()) != null && !line.isEmpty()) {
            int i = line.indexOf(':');
            if (i > 0 && line.substring(0, i).trim().equalsIgnoreCase("Content-Length")) {
                try { len = Integer.parseInt(line.substring(i + 1).trim()); } catch (Throwable ignored) { }
            }
        }

        String body = "";
        if (len > 0 && len < 512 * 1024) {
            char[] buf = new char[len];
            int off = 0;
            while (off < len) {
                int n = r.read(buf, off, len - off);
                if (n <= 0) break;
                off += n;
            }
            body = new String(buf, 0, off);
        }

        OutputStream out = c.getOutputStream();
        Host host = cb instanceof Host ? (Host) cb : null;

        if ("POST".equalsIgnoreCase(method) && !body.isEmpty()) {
            String del = formValue(body, "del");
            if (del != null && !del.trim().isEmpty()) {
                String uri = del.trim();
                if (host != null) host.onDelete(uri);
                write(out, donePage("已删掉 1 个节点", host));
                return;
            }
            String links = formValue(body, "links");
            if (links == null) links = body;
            links = links.trim();
            if (!links.isEmpty() && cb != null) {
                final String go = links;
                if (host != null) {
                    // 手机模式：就地处理完再回页面，这样页面上的节点数是新的
                    cb.onLinks(go);
                } else {
                    new Thread(() -> cb.onLinks(go), "curio-sub-got").start();
                }
            }
            write(out, donePage(links.isEmpty() ? "什么都没收到" : "已收到", host));
        } else {
            write(out, formPage(host));
        }
    }

    private static void write(OutputStream out, String html) throws Exception {
        byte[] b = html.getBytes("UTF-8");
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(b);
        out.flush();
    }

    private static String formValue(String body, String key) {
        for (String kv : body.split("&")) {
            int i = kv.indexOf('=');
            if (i <= 0) continue;
            if (!kv.substring(0, i).equals(key)) continue;
            try {
                return URLDecoder.decode(kv.substring(i + 1), "UTF-8");
            } catch (Throwable e) {
                return kv.substring(i + 1);
            }
        }
        return null;
    }

    private static final String CSS =
            "body{margin:0;background:#0B0F14;color:#E9F0F7;font:16px/1.6 -apple-system,"
                    + "\"PingFang SC\",\"Microsoft YaHei\",sans-serif;padding:20px 18px 40px}"
                    + "h1{font-size:20px;margin:0 0 6px}"
                    + "h2{font-size:13px;color:#8A97A6;font-weight:600;letter-spacing:.06em;"
                    + "text-transform:uppercase;margin:26px 0 10px}"
                    + "p{color:#8A97A6;font-size:13px;margin:0 0 16px}"
                    + "textarea{width:100%;box-sizing:border-box;height:150px;background:#131A23;"
                    + "color:#E9F0F7;border:1px solid #24303D;border-radius:12px;padding:12px;"
                    + "font:13px/1.5 ui-monospace,monospace;resize:vertical}"
                    + "button{width:100%;margin-top:12px;height:52px;border:0;border-radius:12px;"
                    + "background:#5EE1C4;color:#06231C;font-size:17px;font-weight:600}"
                    + ".card{display:flex;align-items:center;gap:10px;background:#101720;"
                    + "border:1px solid #1E2A38;border-radius:12px;padding:12px 14px;margin-bottom:8px}"
                    + ".card .t{flex:1;min-width:0}"
                    + ".card .n{font-size:15px;color:#E9F0F7;overflow:hidden;text-overflow:ellipsis;"
                    + "white-space:nowrap}"
                    + ".card .s{font-size:12px;color:#7C8A99;margin-top:2px;overflow:hidden;"
                    + "text-overflow:ellipsis;white-space:nowrap}"
                    + ".del{margin:0;width:auto;height:34px;padding:0 14px;border-radius:9px;"
                    + "background:#1E2A38;color:#F2B36B;font-size:13px;font-weight:500}"
                    + ".empty{color:#5C6875;font-size:13px;padding:6px 2px}"
                    + ".tip{margin-top:18px;font-size:12px;color:#5C6875}"
                    + ".ok{color:#5EE1C4}";

    private static String formPage(Host host) {
        List<Node> ns = host == null ? null : host.nodes();
        int n = ns == null ? 0 : ns.size();

        StringBuilder cards = new StringBuilder();
        if (n == 0) {
            cards.append("<div class=\"empty\">还没有节点。贴一个订阅地址，或者贴单条链接试试。</div>");
        } else {
            for (Node x : ns) {
                String sub = x.label == null || x.label.isEmpty() ? (x.host + ":" + x.port) : x.label;
                cards.append("<div class=\"card\"><div class=\"t\">")
                        .append("<div class=\"n\">").append(esc(x.name)).append("</div>")
                        .append("<div class=\"s\">").append(esc(sub)).append("</div>")
                        .append("</div><form method=\"post\" action=\"/\" style=\"margin:0\">")
                        .append("<input type=\"hidden\" name=\"del\" value=\"").append(esc(x.uri)).append("\">")
                        .append("<button class=\"del\" type=\"submit\">删除</button></form></div>");
            }
        }

        return "<!doctype html><html lang=\"zh\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"theme-color\" content=\"#0B0F14\">"
                + "<title>CurioTV 节点</title><style>" + CSS + "</style></head><body>"
                + "<h1>给电视加节点</h1>"
                + "<p>手机和电视连同一个 WiFi，这个页面直接生效。</p>"
                + "<h2>已有 " + n + " 个</h2>" + cards
                + "<h2>加新的</h2>"
                + "<form method=\"post\" action=\"/\">"
                + "<textarea name=\"links\" autofocus "
                + "placeholder=\"https://.../sub&#10;或&#10;vless://...&#10;trojan://...&#10;ss://...\"></textarea>"
                + "<button type=\"submit\">发给电视</button>"
                + "</form>"
                + "<div class=\"tip\">订阅地址会由电视自己拉取；单条链接一行一条，"
                + "<code>vless://</code> <code>trojan://</code> <code>ss://</code> <code>socks5://</code> 都认。</div>"
                + "</body></html>";
    }

    private static String donePage(String msg, Host host) {
        List<Node> ns = host == null ? null : host.nodes();
        int n = ns == null ? 0 : ns.size();
        return "<!doctype html><html lang=\"zh\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"theme-color\" content=\"#0B0F14\">"
                + "<title>已处理</title><style>" + CSS + "</style></head><body>"
                + "<h1 class=\"ok\">" + esc(msg) + " ✓</h1>"
                + "<p>电视上现在有 " + n + " 个节点。</p>"
                + "<form method=\"get\" action=\"/\">"
                + "<button type=\"submit\">返回继续加</button></form>"
                + "</body></html>";
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
