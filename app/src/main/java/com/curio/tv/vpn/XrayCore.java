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
        stop();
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
            writeConfig(conf, node, split, assetDir);

            String abi = android.os.Build.SUPPORTED_ABIS.length > 0
                    ? android.os.Build.SUPPORTED_ABIS[0] : "?";
            Log.i(TAG, "starting core, abi=" + abi + " node=" + node.id + " split=" + split);

            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(),
                    "run", "-c", conf.getAbsolutePath());
            pb.directory(confDir);
            pb.redirectErrorStream(true);
            if (assetDir != null) pb.environment().put("XRAY_LOCATION_ASSET", assetDir);
            proc = pb.start();

            Thread t = new Thread(() -> pump(proc), "curio-xray-log");
            t.setDaemon(true);
            t.start();

            long deadline = System.currentTimeMillis() + 2500;
            while (System.currentTimeMillis() < deadline) {
                if (!proc.isAlive()) {
                    running = false;
                    if (lastError.isEmpty()) lastError = "核心启动后立即退出";
                    return false;
                }
                if (socksReady()) {
                    running = true;
                    currentId = node.id;
                    lastError = "";
                    return true;
                }
                Thread.sleep(120);
            }
            running = proc.isAlive();
            currentId = node.id;
            return running;
        } catch (Exception e) {
            lastError = String.valueOf(e.getMessage());
            Log.e(TAG, "start failed: " + lastError);
            running = false;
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

    /** 通过本地 SOCKS 实连一次目标，验证节点真的可用。 */
    public static boolean verify(String testHost, int testPort, int timeoutMs) {
        if (!running) return false;
        try {
            java.net.Socket s = Socks5.connect("127.0.0.1", SOCKS_PORT, "", "",
                    testHost, testPort, timeoutMs);
            if (s == null) return false;
            s.close();
            return true;
        } catch (Exception e) {
            lastError = "节点不通：" + e.getMessage();
            return false;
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
        while (System.currentTimeMillis() < deadline && portBusy()) {
            try { Thread.sleep(100); } catch (InterruptedException e) { break; }
        }
    }

    private static boolean portBusy() {
        try {
            java.net.ServerSocket ss = new java.net.ServerSocket();
            ss.bind(new java.net.InetSocketAddress("127.0.0.1", SOCKS_PORT));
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
        if (split && !directNode) {
            // 直连（国内）出站自己做 DNS 解析，解析器必须给公网 DNS 且走 TCP：
            // 223.5.5.5 会把 www.baidu.com 解析成 111.45.11.5 / 183.240.99.224，
            // 这两个 IP 在这些网络里 443 不通，表现为「国内网站全超时」。
            // 用 tcp:// 前缀避免运营商劫持（UDP 53 常被投毒返回黑洞 IP）。
            ob.append("  \"dns\": {\"queryStrategy\": \"UseIPv4\", \"servers\": [\"tcp://8.8.8.8\", \"tcp://1.1.1.1\"]},\n");
        } else {
            ob.append("  \"dns\": {\"servers\": [\"tcp://1.1.1.1\", \"tcp://8.8.8.8\"]},\n");
        }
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
            ob.append("    {\"protocol\": \"freedom\", \"tag\": \"proxy\"}\n");
        } else {
            ob.append("    {\n");
            String proto = node.proto == null ? "vless" : node.proto;
            if ("trojan".equals(proto)) {
                ob.append("      \"protocol\": \"trojan\", \"tag\": \"proxy\",\n")
                  .append("      \"settings\": {\"servers\": [{\"address\": \"").append(node.host)
                  .append("\", \"port\": ").append(node.port)
                  .append(", \"password\": \"").append(esc(node.password)).append("\"}]},\n");
            } else if ("ss".equals(proto)) {
                ob.append("      \"protocol\": \"shadowsocks\", \"tag\": \"proxy\",\n")
                  .append("      \"settings\": {\"servers\": [{\"address\": \"").append(node.host)
                  .append("\", \"port\": ").append(node.port)
                  .append(", \"method\": \"").append(node.method)
                  .append("\", \"password\": \"").append(esc(node.password)).append("\"}]},\n");
            } else if ("socks".equals(proto)) {
                ob.append("      \"protocol\": \"socks\", \"tag\": \"proxy\",\n")
                  .append("      \"settings\": {\"servers\": [{\"address\": \"").append(node.host)
                  .append("\", \"port\": ").append(node.port);
                if (!node.uuid.isEmpty()) {
                    ob.append(", \"users\": [{\"user\": \"").append(esc(node.uuid))
                      .append("\", \"pass\": \"").append(esc(node.password)).append("\"}]");
                }
                ob.append("]},\n");
            } else {
                ob.append("      \"protocol\": \"vless\", \"tag\": \"proxy\",\n")
                  .append("      \"settings\": {\"vnext\": [{\"address\": \"").append(node.host)
                  .append("\", \"port\": ").append(node.port)
                  .append(", \"users\": [{\"id\": \"").append(node.uuid)
                  .append("\", \"encryption\": \"none\", \"flow\": \"").append(node.flow)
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

    /** JSON 字符串里把反斜杠和双引号转义掉（密码里出现这两种字符是常事）。 */
    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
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
         .append("        \"network\": \"").append(net).append("\",\n")
         .append("        \"security\": \"").append(sec).append("\"");

        String sni = node.sni == null || node.sni.isEmpty()
                ? (node.wsHost == null ? "" : node.wsHost) : node.sni;

        if ("reality".equals(sec)) {
            s.append(",\n        \"realitySettings\": {\"serverName\": \"").append(sni)
             .append("\", \"publicKey\": \"").append(node.pbk)
             .append("\", \"shortId\": \"").append(node.sid)
             .append("\", \"fingerprint\": \"chrome\", \"spx\": \"/\"}");
        } else if ("tls".equals(sec)) {
            s.append(",\n        \"tlsSettings\": {\"serverName\": \"").append(sni)
             .append("\", \"fingerprint\": \"chrome\", \"allowInsecure\": false}");
        }

        if ("ws".equals(net)) {
            String p = node.path == null || node.path.isEmpty() ? "/" : node.path;
            s.append(",\n        \"wsSettings\": {\"path\": \"").append(p).append("\"");
            if (node.wsHost != null && !node.wsHost.isEmpty()) {
                s.append(", \"headers\": {\"Host\": \"").append(node.wsHost).append("\"}");
            }
            s.append("}");
        } else if ("grpc".equals(net)) {
            String p = node.path == null || node.path.isEmpty() ? "gun" : node.path;
            s.append(",\n        \"grpcSettings\": {\"serviceName\": \"").append(p).append("\"}");
        }
        s.append("\n      }");
        return s.toString();
    }
}
