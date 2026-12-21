package com.curio.tv.vpn;

import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 节点表。
 *
 * 这一版不再内置任何节点：装完就是空的，只有「本机中继」那条自检项。
 * 用户自己粘贴 vless:// / trojan:// / ss:// / socks5:// 链接，
 * 或者粘一个订阅地址（http(s)，返回 base64 或明文列表都行），解析后并入列表。
 *
 * 导入节点的 id 前缀是 "u-"，删掉重加也不会串。
 */
public final class Node {

    public final String id;
    public final String name;
    public final String region;
    public final String host;
    public final int port;
    public final String uuid;
    public final String pbk;     // Reality public key
    public final String sid;     // Reality short id
    public final String sni;     // serverName / TLS SNI
    public final String flow;    // xtls-rprx-vision
    public final String label;
    public final boolean gateway; // true = 本机中继（不走节点）

    /** vless / trojan / ss / socks */
    public final String proto;
    /** tcp / ws / grpc */
    public final String net;
    /** reality / tls / none */
    public final String sec;
    /** ws 路径 */
    public final String path;
    /** ws 的 Host 头 */
    public final String wsHost;
    /** ss 的加密方式 */
    public final String method;
    /** trojan / ss / socks 的密码 */
    public final String password;
    /** 原始链接，只有导入节点有 */
    public final String uri;
    /** true = 用户导入 */
    public final boolean custom;

    // 兼容旧字段：SOCKS 用户名口令（现在不用了，留空）
    public final String user = "";
    public final String pass = "";

    private static final int PORT = 443;

    private static final String TAG = "CurioNode";

    Node(String id, String name, String region, String host, int port,
         String uuid, String pbk, String sid, String sni, String flow,
         String label, boolean gateway,
         String proto, String net, String sec, String path, String wsHost,
         String method, String password, String uri, boolean custom) {
        this.id = id;
        this.name = name;
        this.region = region;
        this.host = host;
        this.port = port > 0 ? port : PORT;
        this.uuid = uuid == null ? "" : uuid;
        this.pbk = pbk == null ? "" : pbk;
        this.sid = sid == null ? "" : sid;
        this.sni = sni == null ? "" : sni;
        this.flow = flow == null ? "" : flow;
        this.label = label;
        this.gateway = gateway;
        this.proto = proto == null ? "vless" : proto;
        this.net = net == null || net.isEmpty() ? "tcp" : net;
        this.sec = sec == null || sec.isEmpty() ? "none" : sec;
        this.path = path == null ? "" : path;
        this.wsHost = wsHost == null ? "" : wsHost;
        this.method = method == null ? "" : method;
        this.password = password == null ? "" : password;
        this.uri = uri == null ? "" : uri;
        this.custom = custom;
    }

    private static volatile List<Node> BASE;   // null = 还没建；别初始化成空表，否则 base() 永远返回空列表

    private static volatile List<Node> CUSTOM = new ArrayList<>();

    /** 自带自检项 + 用户导入，按顺序拼在一起。 */
    public static List<Node> catalog() {
        List<Node> base = base();
        List<Node> mine = CUSTOM;
        if (mine.isEmpty()) return base;
        List<Node> list = new ArrayList<>(base.size() + mine.size());
        list.addAll(base);
        list.addAll(mine);
        return list;
    }

    /** 只含自带的「本机中继」那一条自检项。 */
    public static List<Node> base() {
        List<Node> c = BASE;
        if (c != null) return c;
        synchronized (Node.class) {
            if (BASE != null) return BASE;
            List<Node> list = new ArrayList<>();
            list.add(new Node("direct", "本机中继", "LOCAL", "127.0.0.1", 0,
                    "", "", "", "", "", "不出国 · 仅隧道自检", true,
                    "freedom", "tcp", "none", "", "", "", "", "", false));
            BASE = list;
            return BASE;
        }
    }

    /** 用户从订阅导入的节点。 */
    public static List<Node> custom() { return CUSTOM; }

    public static void setCustom(List<Node> list) {
        CUSTOM = list == null ? new ArrayList<>() : list;
    }

    /**
     * 把用户存下来的订阅原文重新解析一遍。
     * 启动时调一次即可（MainActivity 与 CurioVpnService 都要调，进程可能不同）。
     */
    public static synchronized void loadCustom(List<String> uris) {
        List<Node> out = new ArrayList<>();
        if (uris != null) {
            int n = 0;
            for (String u : uris) {
                Node node = parse(u, n == 0 ? "" : String.valueOf(n + 1));
                if (node != null) {
                    out.add(node);
                    n++;
                }
            }
        }
        CUSTOM = out;
        Log.i(TAG, "custom nodes loaded: " + out.size());
    }

    public static Node byId(String id) {
        if (id == null) return null;
        for (Node n : catalog()) if (n.id.equals(id)) return n;
        return null;
    }

    public static String flag(String region) {
        switch (region) {
            case "HK": return "🇭🇰";
            case "TW": return "🇹🇼";
            case "JP": return "🇯🇵";
            case "KR": return "🇰🇷";
            case "SG": return "🇸🇬";
            case "MY": return "🇲🇾";
            case "US": return "🇺🇸";
            case "NL": return "🇳🇱";
            case "UK": return "🇬🇧";
            case "DE": return "🇩🇪";
            case "LOCAL": return "⚡";
            default: return "🌐";
        }
    }

    public boolean isDirect() { return gateway; }

    public String where() { return (gateway ? "⚡" : flag(region)) + " " + name; }

    // =====================================================================
    //  解析：vless:// / trojan:// / ss:// / socks5://
    // =====================================================================

    private static final String ID_TAG = "u-";

    /**
     * 解析一条分享链接。认不出来返回 null。
     *
     * @param suffix 重名时用来区分，例如 "2"
     */
    public static Node parse(String raw, String suffix) {
        if (raw == null) return null;
        String u = raw.trim();
        if (u.isEmpty()) return null;
        int sp = u.indexOf("://");
        if (sp <= 0) return null;
        String scheme = u.substring(0, sp).toLowerCase(Locale.US);
        try {
            switch (scheme) {
                case "vless":  return parseVless(u, suffix);
                case "trojan": return parseTrojan(u, suffix);
                case "ss":     return parseSs(u, suffix);
                case "socks":
                case "socks5":
                case "socks5h": return parseSocks(u, scheme, suffix);
                default: return null;
            }
        } catch (Exception e) {
            Log.w(TAG, "parse failed: " + scheme + " (" + e.getMessage() + ")");
            return null;
        }
    }

    /** 一条链接拆成 主体 + query + fragment。 */
    private static final class Parts {
        String scheme, body, frag = "";
        Map<String, String> q = new LinkedHashMap<>();
    }

    private static Parts split(String u) {
        Parts p = new Parts();
        int sp = u.indexOf("://");
        p.scheme = u.substring(0, sp).toLowerCase(Locale.US);
        String rest = u.substring(sp + 3);
        int h = rest.indexOf('#');
        if (h >= 0) {
            p.frag = dec(rest.substring(h + 1));
            rest = rest.substring(0, h);
        }
        int q = rest.indexOf('?');
        if (q >= 0) {
            for (String kv : rest.substring(q + 1).split("&")) {
                if (kv.isEmpty()) continue;
                int eq = kv.indexOf('=');
                if (eq < 0) p.q.put(dec(kv), "");
                else p.q.put(dec(kv.substring(0, eq)), dec(kv.substring(eq + 1)));
            }
            rest = rest.substring(0, q);
        }
        p.body = rest;
        return p;
    }

    private static String dec(String s) {
        try {
            return java.net.URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** body 里的 userinfo@host:port，拆成三段。 */
    private static String[] splitHost(String body) {
        String userinfo = "";
        int at = body.lastIndexOf('@');
        if (at >= 0) {
            userinfo = body.substring(0, at);
            body = body.substring(at + 1);
        }
        String host;
        int port = 443;
        if (body.startsWith("[")) {                  // [ipv6]:443
            int rb = body.indexOf(']');
            host = body.substring(1, rb);
            int c = body.indexOf(':', rb);
            if (c > 0) port = num(body.substring(c + 1), 443);
        } else {
            int c = body.lastIndexOf(':');
            if (c > 0) {
                host = body.substring(0, c);
                port = num(body.substring(c + 1), 443);
            } else {
                host = body;
            }
        }
        return new String[]{userinfo, host, String.valueOf(port)};
    }

    private static int num(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static String pick(Map<String, String> q, String... keys) {
        for (String k : keys) {
            String v = q.get(k);
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
    }

    private static Node parseVless(String u, String suffix) {
        Parts p = split(u);
        String[] hp = splitHost(p.body);
        String uuid = dec(hp[0]);
        String host = hp[1];
        int port = num(hp[2], 443);
        if (uuid.isEmpty() || host.isEmpty()) return null;

        String sec = pick(p.q, "security", "tls").toLowerCase(Locale.US);
        // 链接里不写 security 按标准就是明文（和 v2rayN 等客户端一致），Node 只负责如实解析。
        // Xray 26 拒收公网地址的无加密 vless，由 XrayCore.start() 自动加 TLS 重试一次。
        if (sec.isEmpty()) sec = "none";
        String net = pick(p.q, "type", "network").toLowerCase(Locale.US);
        if (net.isEmpty()) net = "tcp";
        if ("tcp".equals(net) && "reality".equals(sec) && pick(p.q, "pbk", "publicKey").isEmpty()) {
            // 没有 pbk 的 reality 是坏配置，退回 none 也连不上，直接当无效
            return null;
        }
        String sni = pick(p.q, "sni", "peer", "host");
        String pbk = pick(p.q, "pbk", "publicKey");
        String sid = pick(p.q, "sid", "shortId");
        String flow = pick(p.q, "flow");
        String path = pick(p.q, "path");
        String wsHost = pick(p.q, "host");
        String name = p.frag;

        String label = customLabel("VLESS", net, sec, host, port);
        return new Node(ID_TAG + "vless" + (suffix.isEmpty() ? "" : suffix) + "-" + host,
                name.isEmpty() ? host : name, "CUSTOM", host, port,
                uuid, pbk, sid, sni, flow, label, false,
                "vless", net, sec, path, wsHost, "", "", u, true);
    }

    private static Node parseTrojan(String u, String suffix) {
        Parts p = split(u);
        String[] hp = splitHost(p.body);
        String pw = dec(hp[0]);
        String host = hp[1];
        int port = num(hp[2], 443);
        if (pw.isEmpty() || host.isEmpty()) return null;
        String sec = pick(p.q, "security").toLowerCase(Locale.US);
        if (sec.isEmpty()) sec = "tls";
        String net = pick(p.q, "type", "network").toLowerCase(Locale.US);
        if (net.isEmpty()) net = "tcp";
        String sni = pick(p.q, "sni", "peer", "host");
        String path = pick(p.q, "path");
        String wsHost = pick(p.q, "host");
        String name = p.frag;
        String label = customLabel("Trojan", net, sec, host, port);
        return new Node(ID_TAG + "trojan" + (suffix.isEmpty() ? "" : suffix) + "-" + host,
                name.isEmpty() ? host : name, "CUSTOM", host, port,
                "", "", "", sni, "", label, false,
                "trojan", net, sec, path, wsHost, "", pw, u, true);
    }

    /** ss://base64(method:password)@host:port#name 或 ss://base64(method:password@host:port)#name */
    private static Node parseSs(String u, String suffix) {
        Parts p = split(u);
        String body = p.body;
        String at = p.frag;
        String host = null;
        int port = 8388;
        String method = "";
        String pw = "";

        if (body.indexOf('@') >= 0) {
            String[] hp = splitHost(body);
            String cred = b64(hp[0]);
            int c = cred.indexOf(':');
            if (c > 0) {
                method = cred.substring(0, c);
                pw = cred.substring(c + 1);
            }
            host = hp[1];
            port = num(hp[2], 8388);
        } else {
            String all = b64(body);
            int at2 = all.lastIndexOf('@');
            if (at2 < 0) return null;
            String[] hp = splitHost(all.substring(at2 + 1));
            String cred = all.substring(0, at2);
            int c = cred.indexOf(':');
            if (c > 0) {
                method = cred.substring(0, c);
                pw = cred.substring(c + 1);
            }
            host = hp[1];
            port = num(hp[2], 8388);
        }
        if (host == null || host.isEmpty() || method.isEmpty()) return null;

        String name = at;
        String label = customLabel("SS", "tcp", method, host, port);
        return new Node(ID_TAG + "ss" + (suffix.isEmpty() ? "" : suffix) + "-" + host,
                name.isEmpty() ? host : name, "CUSTOM", host, port,
                "", "", "", "", "", label, false,
                "ss", "tcp", "none", "", "", method, pw, u, true);
    }

    private static Node parseSocks(String u, String scheme, String suffix) {
        Parts p = split(u);
        String[] hp = splitHost(p.body);
        String cred = dec(hp[0]);
        String host = hp[1];
        int port = num(hp[2], 1080);
        if (host.isEmpty()) return null;
        String usr = "", pw = "";
        int c = cred.indexOf(':');
        if (c > 0) {
            usr = cred.substring(0, c);
            pw = cred.substring(c + 1);
        }
        String name = p.frag;
        String label = customLabel("SOCKS5", "tcp", "none", host, port);
        Node n = new Node(ID_TAG + "socks" + (suffix.isEmpty() ? "" : suffix) + "-" + host,
                name.isEmpty() ? host : name, "CUSTOM", host, port,
                "", "", "", "", "", label, false,
                "socks", "tcp", "none", "", "", "", pw, u, true);
        // SOCKS 的用户名复用 uuid 字段，省得再加一个
        return new Node(n.id, n.name, n.region, n.host, n.port, usr, "", "", "", "",
                n.label, false, n.proto, n.net, n.sec, "", "", "", pw, u, true);
    }

    private static String protoLabel(String proto, String net) {
        if ("ws".equals(net)) return "WS";
        if ("grpc".equals(net)) return "gRPC";
        return "TCP";
    }

    /**
     * 自己加的节点，第二行只写技术事实，不再重复节点名（上面那行已经是名字了）。
     * 例：🌐 VLESS · Reality · TCP · us1.example.com:443
     */
    private static String customLabel(String proto, String net, String sec, String host, int port) {
        StringBuilder sb = new StringBuilder("🌐 ").append(proto);
        if (sec != null && !sec.isEmpty() && !"none".equals(sec)) {
            sb.append(" · ").append("reality".equals(sec) ? "Reality" : sec.toUpperCase(Locale.US));
        }
        sb.append(" · ").append(protoLabel(proto, net));
        if (host != null && !host.isEmpty()) {
            sb.append(" · ").append(host).append(':').append(port);
        }
        return sb.toString();
    }

    /** 宽松 base64（补 '='、容忍 URL-safe）。 */
    public static String b64(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.isEmpty()) return "";
        t = t.replace('-', '+').replace('_', '/');
        while (t.length() % 4 != 0) t = t + "=";
        try {
            byte[] b = Base64.decode(t, Base64.DEFAULT);
            return new String(b, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    // =====================================================================
    //  订阅拉取
    // =====================================================================

    /**
     * 拉一个订阅地址，返回里面所有能解析的链接（去重、保序）。
     * 支持明文列表和 base64 整包两种；也顺手认 Windows 换行和 BOM。
     */
    public static List<String> fetch(String url, String ua) throws Exception {
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            // 只有流量真的经代理节点出站时才走本地 HTTP 入口；本机中继（含节点不通
            // 降级）下 Xray 的 freedom 出站解析不了域名，订阅拉取必须直连系统网络栈。
            if (XrayCore.isRunning() && XrayCore.alive() && !CurioVpnService.isRelay()) {
                try {
                    Proxy proxy = new Proxy(Proxy.Type.HTTP,
                            new InetSocketAddress("127.0.0.1", XrayCore.HTTP_PORT));
                    c = (HttpURLConnection) u.openConnection(proxy);
                } catch (Throwable ignored) {
                    c = (HttpURLConnection) u.openConnection();
                }
            } else {
                c = (HttpURLConnection) u.openConnection();
            }
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", ua == null ? "CurioTV/1.0" : ua);
            c.setRequestProperty("Accept", "*/*");
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Cache-Control", "no-cache");

            int code = c.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            InputStream in = c.getInputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 2 * 1024 * 1024) break;     // 订阅不该超过 2MB
                bos.write(buf, 0, n);
            }
            in.close();
            String text = new String(bos.toByteArray(), "UTF-8");
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            text = text.trim();
            if (!text.contains("://")) text = b64(text);   // 整包 base64
            return splitLinks(text);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 从一大段文本里挑出所有分享链接。 */
    public static List<String> splitLinks(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        String t = text.replace("\r\n", "\n").replace('\r', '\n');
        for (String line : t.split("\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#") || s.startsWith("//")) continue;
            String low = s.toLowerCase(Locale.US);
            if (low.startsWith("vless://") || low.startsWith("trojan://")
                    || low.startsWith("ss://") || low.startsWith("socks://")
                    || low.startsWith("socks5://") || low.startsWith("socks5h://")) {
                if (!out.contains(s)) out.add(s);
            }
        }
        return out;
    }
}
