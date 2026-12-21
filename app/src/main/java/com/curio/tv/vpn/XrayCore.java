package com.curio.tv.vpn;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 内置 Xray 核心的托管器。
 *
 * APK 里装成 libxray.so（jniLibs 方式，安装时自动解出到 nativeLibraryDir，
 * 且天然带 executable 权限位），运行时用它拉起两个本地入口：
 * 127.0.0.1:10808 (SOCKS5，给 TunLoop 用) 和 127.0.0.1:10809 (HTTP，给 WebView 用)。
 * 节点切换 = 换配置重启进程。
 */
public final class XrayCore {

    private static final String TAG = "CurioXray";
    public static final int SOCKS_PORT = 10808;
    /** 给 WebView 用的本地 HTTP 代理入口（同一个核心的 http inbound）。 */
    public static final int HTTP_PORT = 10809;

    /** 国内直连分流时按域名放行的常用站点（不依赖 geosite.dat）。 */
    private static final String[] CN_DOMAINS = {
            "domain:baidu.com", "domain:bdstatic.com", "domain:bdimg.com",
            "domain:qq.com", "domain:gtimg.com", "domain:qpic.cn", "domain:qlogo.cn",
            "domain:tencent.com", "domain:tencent-cloud.com", "domain:myqcloud.com",
            "domain:weixin.qq.com", "domain:wechat.com", "domain:wx.qq.com",
            "domain:taobao.com", "domain:tmall.com", "domain:alicdn.com", "domain:alipay.com",
            "domain:aliyun.com", "domain:aliyuncs.com", "domain:alibaba.com", "domain:aliimg.com",
            "domain:jd.com", "domain:360buyimg.com", "domain:jdpay.com",
            "domain:pinduoduo.com", "domain:yangkeduo.com", "domain:pddpic.com",
            "domain:bilibili.com", "domain:hdslb.com", "domain:biliapi.net",
            "domain:bilivideo.com", "domain:biliapi.com", "domain:biligame.com",
            "domain:zhihu.com", "domain:zhimg.com",
            "domain:weibo.com", "domain:sina.com.cn", "domain:sinaimg.cn", "domain:sinajs.cn",
            "domain:douban.com", "domain:doubanio.com",
            "domain:163.com", "domain:126.net", "domain:netease.com", "domain:127.net",
            "domain:sohu.com", "domain:ifeng.com", "domain:iqiyi.com", "domain:qiyipic.com",
            "domain:youku.com", "domain:ykimg.com", "domain:qiyi.com",
            "domain:douyin.com", "domain:bytedance.com", "domain:byteimg.com",
            "domain:toutiao.com", "domain:snssdk.com", "domain:pstatp.com",
            "domain:xiaomi.com", "domain:mi.com", "domain:miui.com",
            "domain:huawei.com", "domain:hicloud.com", "domain:vmall.com",
            "domain:csdn.net", "domain:cnblogs.com", "domain:gitee.com", "domain:oschina.net",
            "domain:jianshu.com", "domain:segmentfault.com", "domain:51cto.com",
            "domain:aliyuncdn.com", "domain:kunlun.com", "domain:ksyun.com",
            "domain:ctrip.com", "domain:trip.com", "domain:qunar.com", "domain:meituan.com",
            "domain:dianping.com", "domain:ele.me", "domain:amap.com", "domain:autonavi.com",
            "domain:gov.cn", "domain:edu.cn", "domain:ac.cn", "domain:cn",
            "domain:12306.cn", "domain:chinamobile.com", "domain:10086.cn",
            "domain:cnnic.cn", "domain:miit.gov.cn",
    };

    private static Process proc;
    private static volatile boolean running;
    private static volatile String lastError = "";
    private static volatile String currentId = "";
    private static File confDir;
    private static String assetDir;

    private XrayCore() {}

    public static boolean isRunning() { return running; }

    /**
     * 以「强制 TLS」的副本重试纯明文 VLESS。
     * 少数面板导出的 vless:// 链接不写 security（按标准是明文），Xray 26 只允许私网地址
     * 走无加密的 vless，公网 IP 直接拒启动；这里给一次 TLS 重试，不破坏真正的明文节点。
     */
    private static Node withTls(Node n) {
        return new Node(n.id, n.name, n.region, n.host, n.port, n.uuid, n.pbk, n.sid, n.sni,
                n.flow, n.label, n.gateway, n.proto, n.net, "tls", n.path, n.wsHost, n.method,
                n.password, n.uri, n.custom);
    }

    /**
     * 节点地址是域名时，先用 Android 系统解析器解析成 IP 再写进配置。
     * <p>
     * 内置的 Go 核心在 Android 上不读 /etc/resolv.conf，系统解析器只会去问 [::1]:53，
     * 必然 connection refused —— 电视实测：freedom 出站解析域名失败，节点自己的域名地址
     * 也一样解析不了。App 进程被排除在 VPN 之外，这里的系统解析走底层 WiFi，
     * 与浏览器拿到的是同一组结果。TLS 的 SNI / ws 的 Host 仍用原来的域名（sni 为空时补成原域名）。
     */
    private static Node withResolvedHost(Node n) {
        if (n == null || n.isDirect() || n.host == null) return n;
        String h = n.host.trim();
        if (h.isEmpty() || isIpLiteral(h)) return n;
        try {
            java.net.InetAddress[] all = java.net.InetAddress.getAllByName(h);
            String v4 = null, v6 = null;
            for (java.net.InetAddress a : all) {
                if (a == null) continue;
                byte[] raw = a.getAddress();
                if (raw == null) continue;
                if (raw.length == 4 && v4 == null) v4 = a.getHostAddress();
                else if (raw.length == 16 && v6 == null) v6 = a.getHostAddress();
            }
            String ip = v4 != null ? v4 : v6;
            if (ip == null) return n;
            String sni = (n.sni == null || n.sni.isEmpty()) ? h : n.sni;
            Log.i(TAG, "resolved node host " + h + " -> " + ip);
            return new Node(n.id, n.name, n.region, ip, n.port, n.uuid, n.pbk, n.sid, sni,
                    n.flow, n.label, n.gateway, n.proto, n.net, n.sec, n.path, n.wsHost, n.method,
                    n.password, n.uri, n.custom);
        } catch (Exception e) {
            Log.w(TAG, "resolve node host failed " + h + ": " + e.getMessage());
            return n;
        }
    }

    private static boolean isIpLiteral(String h) {
        if (h.indexOf(':') >= 0) return true;
        String[] p = h.split("\\.", -1);
        if (p.length != 4) return false;
        for (String x : p) {
            if (x.isEmpty() || x.length() > 3) return false;
            for (int i = 0; i < x.length(); i++) if (!Character.isDigit(x.charAt(i))) return false;
            if (Integer.parseInt(x) > 255) return false;
        }
        return true;
    }

    /** 核心进程还活着没 —— 被杀 / 崩掉时 running 会撒谎，以这个为准。 */
    public static boolean alive() {
        Process p = proc;
        return p != null && p.isAlive();
    }
    public static int port() { return SOCKS_PORT; }
    public static String lastError() { return lastError; }
    public static String currentId() { return currentId; }

    /** 二进制在 nativeLibraryDir 里，名字是 libxray.so，但可以直接 exec。 */
    private static File binary(Context ctx) {
        File f = new File(ctx.getApplicationInfo().nativeLibraryDir, "libxray.so");
        if (!f.exists()) return null;
        return f;
    }

    /** geoip.dat 打进 assets，首次运行时解到 filesDir/xray，Xray 用 XRAY_LOCATION_ASSET 找它。 */
    private static void ensureAssets(Context ctx) {
        try {
            File dir = new File(ctx.getFilesDir(), "xray");
            if (!dir.exists()) dir.mkdirs();
            assetDir = dir.getAbsolutePath();
            File geoip = new File(dir, "geoip.dat");
            if (geoip.exists() && geoip.length() > 1024 * 512) return;
            InputStream in = ctx.getAssets().open("geoip.dat");
            try (OutputStream os = new FileOutputStream(geoip)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            } finally {
                try { in.close(); } catch (Exception ignored) { }
            }
            Log.i(TAG, "geoip.dat extracted " + geoip.length());
        } catch (Exception e) {
            Log.w(TAG, "asset extract failed: " + e.getMessage());
            assetDir = null;
        }
    }

    public static synchronized boolean start(Context ctx, Node node) {
        return start(ctx, node, true);
    }

    public static synchronized boolean start(Context ctx, Node node, boolean split) {
        boolean ok = startOnce(ctx, node, split);
        if (!ok && node != null && !node.isDirect() && "vless".equals(node.proto)
                && "none".equals(node.sec)) {
            Log.w(TAG, "vless without TLS refused (" + lastError + "), retrying with TLS");
            ok = startOnce(ctx, withTls(node), split);
        }
        return ok;
    }

    private static synchronized boolean startOnce(Context ctx, Node node, boolean split) {
        stop();
        lastError = "";
        File bin = binary(ctx);
        if (bin == null) {
            lastError = "未找到内置核心（设备架构不支持）";
            Log.e(TAG, lastError);
            return false;
        }
        try {
            confDir = new File(ctx.getFilesDir(), "xray");
            if (!confDir.exists()) confDir.mkdirs();
            ensureAssets(ctx);
            File conf = new File(confDir, "config.json");
            Node cfgNode = withResolvedHost(node);
            writeConfig(conf, cfgNode, split, assetDir);

            String abi = android.os.Build.SUPPORTED_ABIS.length > 0
                    ? android.os.Build.SUPPORTED_ABIS[0] : "?";
            Log.i(TAG, "starting core, abi=" + abi + " node=" + node.id + " split=" + split);

            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(),
                    "run", "-c", conf.getAbsolutePath());
            pb.directory(confDir);
            pb.redirectErrorStream(true);
            if (assetDir != null) pb.environment().put("XRAY_LOCATION_ASSET", assetDir);
            final Process p = pb.start();
            proc = p;

            Thread t = new Thread(() -> pump(p), "curio-xray-log");
            t.setDaemon(true);
            t.start();

            long deadline = System.currentTimeMillis() + 4000;
            while (System.currentTimeMillis() < deadline) {
                if (!p.isAlive()) {
                    running = false;
                    currentId = "";
                    if (lastError.isEmpty()) lastError = "核心启动后立即退出";
                    return false;
                }
                if (socksReady()) {
                    running = true;
                    currentId = node.id;
                    return true;
                }
                Thread.sleep(120);
            }
            // 超时：进程还活着但本地入口没就绪，不能当成功 —— 否则后面的请求全部打空
            running = false;
            currentId = "";
            if (lastError.isEmpty()) lastError = "核心启动超时（本地入口没就绪）";
            // 残留进程还占着 10808/10809：不清理的话热切节点时下一次 bind 直接失败，
            // 而且 alive() 仍为 true，applyProxy 会把 WebView 指向一个不可用的本地代理。
            stop();
            return false;
        } catch (Exception e) {
            lastError = String.valueOf(e.getMessage());
            Log.e(TAG, "start failed: " + lastError);
            running = false;
            stop();
            return false;
        }
    }

    /** 探一次本地 SOCKS 入口：能连上就说明核心起来了。 */
    private static boolean socksReady() {
        try {
            java.net.Socket s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", SOCKS_PORT), 400);
            s.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 通过本地 SOCKS 实连一次目标，验证节点真的可用。
     *
     * 判定标准：SOCKS CONNECT 成功 <b>并且</b> 发出去的 HTTP 请求真读到至少一个字节。
     * <p>
     * 只做握手不算数 —— UUID 错、套餐到期、服务端限流时，Xray 仍会先回 0x00 再被对端断开，
     * 表现是 read() 立刻返回 -1；节点没有出口时会一直不回包，表现是读超时。
     * 旧实现把这两个结果都当成功，坏节点永远不会被降级，用户看到的就是「VPN 已连接但全站打不开」。
     * <p>
     * 每个目标只测一次；一个目标超时/被断开不代表节点坏（可能只是该目标被出口屏蔽），
     * 由调用方换下一个目标重试，全部失败才判节点不可用。
     */
    public static boolean verify(String testHost, int testPort, int timeoutMs) {
        if (!running) return false;
        java.net.Socket s = null;
        try {
            s = Socks5.connect("127.0.0.1", SOCKS_PORT, "", "",
                    testHost, testPort, timeoutMs);
            if (s == null) {
                lastError = "节点连不上 " + testHost + ":" + testPort;
                return false;
            }
            try {
                s.setSoTimeout(timeoutMs);
                java.io.OutputStream o = s.getOutputStream();
                o.write(("GET / HTTP/1.0\r\nHost: " + testHost
                        + "\r\nUser-Agent: CurioTV\r\nConnection: close\r\n\r\n")
                        .getBytes("UTF-8"));
                o.flush();
                int r = s.getInputStream().read();
                if (r < 0) {
                    lastError = "节点断开连接 " + testHost + ":" + testPort;
                    return false;
                }
                return true;
            } catch (java.net.SocketTimeoutException te) {
                lastError = "节点没有回包 " + testHost + ":" + testPort;
                return false;
            } catch (Exception e) {
                String m = e.getMessage();
                lastError = "节点读失败 " + testHost + ":" + testPort + "："
                        + (m == null || m.isEmpty() ? e.getClass().getSimpleName() : m);
                return false;
            }
        } catch (Exception e) {
            String m = e.getMessage();
            lastError = "节点不通：" + (m == null || m.isEmpty() ? e.getClass().getSimpleName() : m);
            return false;
        } finally {
            if (s != null) try { s.close(); } catch (Exception ignored) { }
        }
    }

    public static synchronized void stop() {
        running = false;
        currentId = "";
        if (proc != null) {
            try {
                proc.destroy();
                if (!proc.waitFor(1200, TimeUnit.MILLISECONDS)) proc.destroyForcibly();
                proc.waitFor(800, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) { }
            proc = null;
        }
        // 端口还没放干净就等一会儿，否则重启核心会 bind: address already in use
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline && (portBusy(SOCKS_PORT) || portBusy(HTTP_PORT))) {
            try { Thread.sleep(100); } catch (InterruptedException e) { break; }
        }
    }

    private static boolean portBusy(int port) {
        try {
            java.net.ServerSocket ss = new java.net.ServerSocket();
            ss.bind(new java.net.InetSocketAddress("127.0.0.1", port));
            ss.close();
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    private static void pump(Process p) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) {
                Log.i(TAG, line);
                if (line.contains("Failed to start") || line.contains("failed to")
                        || line.contains("invalid")) {
                    lastError = line.trim();
                }
            }
        } catch (Exception ignored) { }
    }

    private static void writeConfig(File out, Node node, boolean split, String assets)
            throws IOException {
        String json = buildJson(node, split, assets);
        try (OutputStream os = new FileOutputStream(out)) {
            os.write(json.getBytes("UTF-8"));
        }
    }

    public static String buildJson(Node node) {
        return buildJson(node, false, null);
    }

    /**
     * Xray 配置：socks + http 双入口，一个 VLESS Reality 出口。
     * split=true 时把私有地址与国内站点/国内 IP 走 direct，其余走节点。
     */
    public static String buildJson(Node node, boolean split, String assets) {
        boolean directNode = node == null || node.isDirect()
                || node.host == null || node.host.isEmpty();

        StringBuilder ob = new StringBuilder();
        ob.append("{\n")
          .append("  \"log\": {\"loglevel\": \"warning\"},\n");
        // 解析器一律走明文 UDP，国内国外各放两个。
        // 旧版写死 tcp://8.8.8.8 + tcp://1.1.1.1：国内网络里到这两个地址的 TCP 53
        // 基本都被重置，核心连 DNS 都出不去 —— 表现就是「VPN 一开，全站打不开」。
        ob.append("  \"dns\": {\"queryStrategy\": \"UseIPv4\", \"servers\": [")
          .append("\"223.5.5.5\", \"119.29.29.29\", \"1.1.1.1\", \"8.8.8.8\"]},\n");
        ob.append("  \"inbounds\": [\n")
          .append("    {\"tag\": \"socks\", \"port\": ").append(SOCKS_PORT)
          .append(", \"listen\": \"127.0.0.1\", \"protocol\": \"socks\",")
          .append(" \"settings\": {\"udp\": true, \"auth\": \"noauth\"}},\n")
          .append("    {\"tag\": \"http\", \"port\": ").append(HTTP_PORT)
          .append(", \"listen\": \"127.0.0.1\", \"protocol\": \"http\",")
          .append(" \"settings\": {\"timeout\": 600}}\n")
          .append("  ],\n")
          .append("  \"outbounds\": [\n");

        if (directNode) {
            // 本机中继也是 freedom 出站：必须显式 UseIP 走上面的内部 DNS。
            // 默认 AsIs 会把域名交给 Go 的系统解析器，在 Android 上它去问 [::1]:53
            // （connection refused），任何域名都解析失败 —— 电视上实测就是
            // 一开「本机中继」，浏览器所有网站 ERR_CONNECTION_RESET / 一直白屏。
            ob.append("    {\"protocol\": \"freedom\", \"tag\": \"proxy\", ")
              .append("\"settings\": {\"domainStrategy\": \"UseIP\"}}\n");
        } else {
            ob.append("    {\n");
            String proto = node.proto == null ? "vless" : node.proto;
            if ("trojan".equals(proto)) {
                ob.append("      \"protocol\": \"trojan\", \"tag\": \"proxy\",\n")
                  .append("      \"settings\": {\"servers\": [{\"address\": \"").append(esc(node.host))
                  .append("\", \"port\": ").append(node.port)
                  .append(", \"password\": \"").append(esc(node.password)).append("\"}]},\n");
            } else if ("ss".equals(proto)) {
                ob.append("      \"protocol\": \"shadowsocks\", \"tag\": \"proxy\",\n")
                  .append("      \"settings\": {\"servers\": [{\"address\": \"").append(esc(node.host))
                  .append("\", \"port\": ").append(node.port)
                  .append(", \"method\": \"").append(esc(node.method))
                  .append("\", \"password\": \"").append(esc(node.password)).append("\"}]},\n");
            } else if ("socks".equals(proto)) {
                ob.append("      \"protocol\": \"socks\", \"tag\": \"proxy\",\n")
                  .append("      \"settings\": {\"servers\": [{\"address\": \"").append(esc(node.host))
                  .append("\", \"port\": ").append(node.port);
                if (node.uuid != null && !node.uuid.isEmpty()) {
                    ob.append(", \"users\": [{\"user\": \"").append(esc(node.uuid))
                      .append("\", \"pass\": \"").append(esc(node.password)).append("\"}]");
                }
                // 服务器对象要闭合：以前这里少一个 }，生成的 config.json 是非法 JSON，
                // 结果是任何 socks5 节点都会让 Xray 起不来（"invalid character ']' after object key:value pair"）。
                ob.append("}]},\n");
            } else {
                ob.append("      \"protocol\": \"vless\", \"tag\": \"proxy\",\n")
                  .append("      \"settings\": {\"vnext\": [{\"address\": \"").append(esc(node.host))
                  .append("\", \"port\": ").append(node.port)
                  .append(", \"users\": [{\"id\": \"").append(esc(node.uuid))
                  .append("\", \"encryption\": \"none\", \"flow\": \"").append(esc(node.flow))
                  .append("\"}]}]},\n");
            }
            ob.append("      \"streamSettings\": ").append(stream(node)).append("\n")
              .append("    }");
            if (split) {
                // direct 出站必须自己解析（UseIP），否则 xray 会把域名原样交给系统解析器：
                // 系统解析器在这种网络里会把 www.baidu.com 解到 111.45.11.5（443 不通），
                // 表现为 freedom 出站 dial 成功但 TLS 永远超时。UseIP 才会走上面 tcp://8.8.8.8。
                ob.append(",\n    {\"protocol\": \"freedom\", \"tag\": \"direct\", ")
                  .append("\"settings\": {\"domainStrategy\": \"UseIP\"}}\n");
            } else {
                ob.append("\n");
            }
        }
        ob.append("  ]");

        if (split && !directNode) {
            // 路由用 AsIs：域名匹配 CN_DOMAINS 时就分到 direct，
            // 由 direct 出站的 UseIP 去做真实解析（走 tcp://8.8.8.8），
            // 这样既不会把国内域名错送到节点，也不会被本地 DNS 投毒坑到。
            ob.append(",\n  \"routing\": {\n")
              .append("    \"domainStrategy\": \"AsIs\",\n")
              .append("    \"rules\": [\n")
              .append("      {\"type\": \"field\", \"outboundTag\": \"direct\", \"ip\": [")
              .append("\"geoip:private\"]},\n")
              .append("      {\"type\": \"field\", \"outboundTag\": \"direct\", \"domain\": [");
            for (int i = 0; i < CN_DOMAINS.length; i++) {
                if (i > 0) ob.append(", ");
                ob.append("\"").append(CN_DOMAINS[i]).append("\"");
            }
            ob.append("]},\n");
            if (assets != null) {
                ob.append("      {\"type\": \"field\", \"outboundTag\": \"direct\", ")
                  .append("\"ip\": [\"geoip:cn\"]},\n");
            }
            ob.append("      {\"type\": \"field\", \"outboundTag\": \"proxy\", ")
              .append("\"network\": \"tcp,udp\"}\n")
              .append("    ]\n")
              .append("  }");
        }

        ob.append("\n}\n");
        return ob.toString();
    }

    /**
     * JSON 字符串转义：反斜杠、双引号，以及换行/回车/制表等控制字符。
     * 旧实现只处理了 \ 和 "，节点 URI 里只要夹一个换行或控制符，整份 config.json
     * 就不合法、核心静悄悄起不来。所有从节点来的字符串进 JSON 前都要过这里。
     */
    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': b.append("\\\\"); break;
                case '"': b.append("\\\""); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.toString();
    }

    /**
     * 传输层配置。内置节点全是 tcp + reality；用户导入的节点可能是
     * ws + tls / grpc + tls / 纯 tcp，这里按 proto 和字段拼。
     */
    private static String stream(Node node) {
        String net = node.net == null || node.net.isEmpty() ? "tcp" : node.net;
        String sec = node.sec == null || node.sec.isEmpty() ? "none" : node.sec;
        StringBuilder s = new StringBuilder();
        s.append("{\n")
         .append("        \"network\": \"").append(esc(net)).append("\",\n")
         .append("        \"security\": \"").append(esc(sec)).append("\"");

        String sni = node.sni == null || node.sni.isEmpty()
                ? (node.wsHost == null ? "" : node.wsHost) : node.sni;

        if ("reality".equals(sec)) {
            s.append(",\n        \"realitySettings\": {\"serverName\": \"").append(esc(sni))
             .append("\", \"publicKey\": \"").append(esc(node.pbk))
             .append("\", \"shortId\": \"").append(esc(node.sid))
             .append("\", \"fingerprint\": \"chrome\", \"spx\": \"/\"}");
        } else if ("tls".equals(sec)) {
            s.append(",\n        \"tlsSettings\": {\"serverName\": \"").append(esc(sni))
             .append("\", \"fingerprint\": \"chrome\", \"allowInsecure\": false}");
        }

        if ("ws".equals(net)) {
            String p = node.path == null || node.path.isEmpty() ? "/" : node.path;
            s.append(",\n        \"wsSettings\": {\"path\": \"").append(esc(p)).append("\"");
            if (node.wsHost != null && !node.wsHost.isEmpty()) {
                s.append(", \"headers\": {\"Host\": \"").append(esc(node.wsHost)).append("\"}");
            }
            s.append("}");
        } else if ("grpc".equals(net)) {
            String p = node.path == null || node.path.isEmpty() ? "gun" : node.path;
            s.append(",\n        \"grpcSettings\": {\"serviceName\": \"").append(esc(p)).append("\"}");
        }
        s.append("\n      }");
        return s.toString();
    }
}
