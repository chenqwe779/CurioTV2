package com.curio.tv;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * 线上更新。
 *
 * 全部逻辑就三件事：拉一个 JSON 清单、比 versionCode、把新的 apk 下到
 * getExternalFilesDir("updates") 然后用 FileProvider 交给系统安装器。
 *
 * 清单格式（放在任何能公网访问的地方都行，静态文件即可）：
 * {
 *   "versionCode": 6,
 *   "versionName": "1.5",
 *   "notes": "1. 修了什么\n2. 加了什么",
 *   "arm32":     "https://.../CurioTV-arm32.apk",
 *   "arm64":     "https://.../CurioTV-arm64.apk",
 *   "x86":       "https://.../CurioTV-x86_64.apk",   // 可选，模拟器用
 *   "universal": "https://.../CurioTV-universal.apk",
 *
 *   // 下面四个可选：每个架构的包大小和哈希都不一样，分开写才不会下错包；
 *   // 不写就退回全局的 size / sha256。
 *   "sizeArm32": 16143145,  "sha256Arm32": "……",
 *   "sizeArm64": 15777865,  "sha256Arm64": "……",
 *   "sizeX86":   17076295,  "sha256X86":   "……",
 *   "sizeUniversal": 42623986, "sha256Universal": "……",
 *
 *   "size": 16134811,        // 兜底
 *   "sha256": "……"            // 可选，给了就校验
 * }
 *
 * 之所以不用 DownloadManager：它的进度回调要注册 ContentObserver，在电视上
 * 反而更绕；这里直接流式下载，进度回调直接打到面板上的文字里。
 */
public final class Updater {

    private static final String TAG = "CurioUpdate";

    /**
     * 默认清单地址。换成自己的：把这个常量改掉，或者用
     * SharedPreferences("curio") 里的 updateUrl 覆盖（调试时很方便，不用重编译）。
     */
    public static final String DEFAULT_URL =
            "https://raw.githubusercontent.com/chenqwe779/CurioTV2/main/update.json";

    public static final String UA =
            "Mozilla/5.0 (Linux; Android 11; CurioTV) CurioUpdater/1.0";

    private Updater() { }

    // =====================================================================
    //  清单
    // =====================================================================
    public static final class Info {
        public int versionCode = 0;
        public String versionName = "";
        public String notes = "";
        public String arm32 = "";
        public String arm64 = "";
        public String x86 = "";
        public String universal = "";
        public long size = 0;
        public String sha256 = "";

        // 每个架构的包大小/哈希都不一样，所以支持按架构单独给；
        // 没给就退回上面那份全局的。
        public long sizeArm32 = 0, sizeArm64 = 0, sizeX86 = 0, sizeUniversal = 0;
        public String sha256Arm32 = "", sha256Arm64 = "", sha256X86 = "", sha256Universal = "";

        /** 这次清单是从哪个地址成功拿到的（面板上会显示，方便判断走没走镜像）。 */
        public String fromUrl = "";

        public boolean isNewerThan(int cur) { return versionCode > cur; }

        /** 本机该下哪个架构的包("arm32"/"arm64"/"x86"/"universal")。 */
        public String abiKey(Context ctx) {
            String abi = primaryAbi(ctx);
            if (abi.contains("arm64")) return "arm64";
            if (abi.contains("v7")) return "arm32";
            if (abi.contains("x86")) return "x86";
            if (!arm32.isEmpty()) return "arm32";
            if (!arm64.isEmpty()) return "arm64";
            if (!x86.isEmpty()) return "x86";
            return "universal";
        }

        public long sizeFor(Context ctx) {
            String k = abiKey(ctx);
            long v = "arm64".equals(k) ? sizeArm64
                    : "arm32".equals(k) ? sizeArm32
                    : "x86".equals(k) ? sizeX86
                    : sizeUniversal;
            return v > 0 ? v : size;
        }

        public String sha256For(Context ctx) {
            String k = abiKey(ctx);
            String v = "arm64".equals(k) ? sha256Arm64
                    : "arm32".equals(k) ? sha256Arm32
                    : "x86".equals(k) ? sha256X86
                    : sha256Universal;
            return (v == null || v.isEmpty()) ? sha256 : v;
        }

        /** 按本机实际解出来的 so 架构挑包，挑不到就退 universal。 */
        public String urlForCurrentDevice(Context ctx) {
            String abi = primaryAbi(ctx);
            String u = abi.contains("arm64") ? arm64
                    : abi.contains("v7") ? arm32
                    : abi.contains("x86") ? x86
                    : "";
            if (u == null || u.isEmpty()) u = arm32;
            if (u == null || u.isEmpty()) u = arm64;
            if (u == null || u.isEmpty()) u = x86;
            if (u == null || u.isEmpty()) u = universal;
            return u == null ? "" : u;
        }

        public String abiLabel(Context ctx) {
            String abi = primaryAbi(ctx);
            if (abi.contains("arm64")) return "64 位 ARM";
            if (abi.contains("v7")) return "32 位 ARM";
            if (abi.contains("x86")) return "x86 模拟器";
            return abi.isEmpty() ? "未知架构" : abi;
        }
    }

    /** 这次会给本机下哪个包，翻成人话（面板上直接显示）。 */
    public static String abiLabelFor(Context ctx, Info info) {
        if (info == null) return "待检测";
        String url = info.urlForCurrentDevice(ctx);
        if (url == null || url.isEmpty()) return "清单里没有匹配的包";
        String n = url.substring(url.lastIndexOf('/') + 1);
        String abi = primaryAbi(ctx);
        String kind = abi.contains("arm64") ? "64 位 ARM"
                : abi.contains("v7") ? "32 位 ARM"
                : abi.contains("x86") ? "x86 模拟器"
                : "通用";
        return kind + " · " + n;
    }

    /** 本机真正在用的 ABI（和 nativeLibraryDir 里存在的那个一致）。 */
    public static String primaryAbi(Context ctx) {
        try {
            String[] all = Build.SUPPORTED_ABIS;
            // 装了拆分包时，系统只解出首选那一个，取第一个最接近真相
            if (all != null && all.length > 0) return all[0];
        } catch (Throwable ignored) { }
        return "";
    }

    /**
     * 打开一个到 url 的连接。
     *
     * 关键：本应用自己是被 VPN 的 addDisallowedApplication 排除在 tun 之外的，
     * 也就是说 VPN 开着的时候，我们这些 HttpURLConnection 走的是设备本身的网络，
     * 而 github.com / raw.githubusercontent.com 在墙内是连不上的（实测 timeout / Connection reset）。
     * 所以只要本地 Xray 核心在跑，就借它的 http inbound（127.0.0.1:10809）出去；
     * 核心没跑就直连。
     */
    private static HttpURLConnection openConn(String url) throws Exception {
        return openConn(url, false);
    }

    private static HttpURLConnection openConn(String url, boolean forceDirect) throws Exception {
        java.net.URL u = new java.net.URL(url);
        // 本机中继（含降级）时 Xray 的 freedom 出站解析不了域名，不能借它的 HTTP 入口。
        if (!forceDirect && com.curio.tv.vpn.XrayCore.isRunning() && com.curio.tv.vpn.XrayCore.alive()
                && !com.curio.tv.vpn.CurioVpnService.isRelay()) {
            try {
                java.net.Proxy p = new java.net.Proxy(java.net.Proxy.Type.HTTP,
                        new java.net.InetSocketAddress("127.0.0.1", com.curio.tv.vpn.XrayCore.HTTP_PORT));
                return (HttpURLConnection) u.openConnection(p);
            } catch (Throwable ignored) { }
        }
        return (HttpURLConnection) u.openConnection();
    }

    public interface Cb {
        void onDone(Info info, String error);
    }

    public static void check(final Context ctx, final Cb cb) {
        final String url = manifestUrl(ctx);
        new Thread(() -> {
            Info info = null;
            String err = null;

            // GitHub 的 raw 在国内（尤其电视的运营商网络里）经常直接超时，
            // 所以同一个清单再试一次 jsDelivr 镜像：它是 GitHub 的免费 CDN，
            // 地址规则固定，raw.githubusercontent.com/u/r/b/p 对应
            // cdn.jsdelivr.net/gh/u/r@b/p。两个都拿不到才算失败。
            java.util.List<String> candidates = new java.util.ArrayList<>();
            candidates.add(url);
            String mirror = jsdelivrMirror(url);
            if (mirror != null && !mirror.equals(url)) candidates.add(mirror);

            String lastErr = null;
            for (String cand : candidates) {
                HttpURLConnection c = null;
                try {
                    c = openConn(cand);
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(10000);
                    c.setRequestProperty("User-Agent", UA);
                    c.setRequestProperty("Cache-Control", "no-cache");
                    c.setInstanceFollowRedirects(true);
                    int code = c.getResponseCode();
                    if (code != 200) throw new RuntimeException("HTTP " + code);
                    String body = readAll(c.getInputStream());
                    JSONObject o = new JSONObject(body);
                    info = new Info();
                    info.versionCode = o.optInt("versionCode", 0);
                    info.versionName = o.optString("versionName", "");
                    info.notes = o.optString("notes", "");
                    info.arm32 = o.optString("arm32", "");
                    info.arm64 = o.optString("arm64", "");
                    info.x86 = o.optString("x86", "");
                    info.universal = o.optString("universal", "");
                    info.size = o.optLong("size", 0);
                    info.sha256 = o.optString("sha256", "").toLowerCase();
                    info.sizeArm32 = o.optLong("sizeArm32", 0);
                    info.sizeArm64 = o.optLong("sizeArm64", 0);
                    info.sizeX86 = o.optLong("sizeX86", 0);
                    info.sizeUniversal = o.optLong("sizeUniversal", 0);
                    info.sha256Arm32 = o.optString("sha256Arm32", "").toLowerCase();
                    info.sha256Arm64 = o.optString("sha256Arm64", "").toLowerCase();
                    info.sha256X86 = o.optString("sha256X86", "").toLowerCase();
                    info.sha256Universal = o.optString("sha256Universal", "").toLowerCase();
                    if (info.versionCode <= 0) throw new RuntimeException("清单里没有 versionCode");
                    info.fromUrl = cand;
                    err = null;
                    lastErr = null;
                    Log.i(TAG, "manifest ok from " + cand);
                    break;
                } catch (Throwable e) {
                    info = null;
                    lastErr = describe(e);
                    Log.w(TAG, "check failed at " + cand + ": " + lastErr);
                } finally {
                    if (c != null) c.disconnect();
                }
            }
            if (info == null) err = lastErr == null ? "拿不到更新清单" : lastErr;

            final Info fi = info;
            final String fe = err;
            if (cb != null) cb.onDone(fi, fe);
        }, "curio-update-check").start();
    }

    /**
     * raw.githubusercontent.com/u/r/b/p → cdn.jsdelivr.net/gh/u/r@b/p
     * 不是 raw 地址就返回 null（自己架的服务器不需要镜像）。
     */
    public static String jsdelivrMirror(String url) {
        try {
            if (url == null) return null;
            String pre = "https://raw.githubusercontent.com/";
            if (!url.startsWith(pre)) return null;
            String rest = url.substring(pre.length());
            String[] p = rest.split("/", 4);
            if (p.length < 4) return null;
            return "https://cdn.jsdelivr.net/gh/" + p[0] + "/" + p[1] + "@" + p[2] + "/" + p[3];
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static String manifestUrl(Context ctx) {
        String u = new Prefs(ctx).updateUrl();
        return (u == null || u.isEmpty()) ? DEFAULT_URL : u;
    }

    // =====================================================================
    //  下载
    // =====================================================================
    public interface Prog {
        void onProgress(int pct, long done, long total);
    }

    public interface Dl {
        void onDone(File apk, String error);
    }

    /** 下载目标：应用自己的外部私有目录，不需要任何存储权限。 */
    public static File targetFile(Context ctx, Info info) {
        File dir = ctx.getExternalFilesDir("updates");
        if (dir == null) dir = new File(ctx.getFilesDir(), "updates");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, "CurioTV-" + info.versionName + ".apk");
    }

    /**
     * 这次该用哪个下载地址。第一次用清单里的原地址，之后轮着用镜像——
     * github.com 的 release 直链在国内电视的运营商网络里经常连不通，
     * gh-proxy.com 这类反向代理是同一个文件、同一条路径。
     * 断点续传的 Range 也照常工作。
     *
     * 注意 gh-proxy 的拼接方式：它要的是**完整原始 URL**接在域名后面，
     * 即 https://gh-proxy.com/https://github.com/...。曾经把 github.com/ 前缀
     * 剥掉拼成 https://gh-proxy.com/user/repo/...，直接 404 ——别那么写。
     */
    static String pickDownloadUrl(Context ctx, Info info, int attempt) {
        String base = info.urlForCurrentDevice(ctx);
        if (base == null || base.isEmpty()) return base;
        final String PREFIX = "https://github.com/";
        if (!base.startsWith(PREFIX)) return base;   // 自己架的服务器没有镜像
        int i = Math.max(0, (attempt - 1)) % 2;
        if (i == 0) return base;
        return "https://gh-proxy.com/" + base;
    }

    public static void download(final Context ctx, final Info info, final Prog prog, final Dl done) {
        new Thread(() -> {
            File out = targetFile(ctx, info);
            // 大包在电视/模拟器的 NAT 上经常被中途掐断（unexpected end of stream），
            // 所以带断点续传：连不上就从已经下到的字节往后接，最多试 6 次。
            final int MAX = 6;
            String err = null;
            long got = 0;
            String curUrl = null;

            for (int attempt = 1; attempt <= MAX; attempt++) {
                HttpURLConnection c = null;
                FileOutputStream fos = null;
                try {
                    String url = pickDownloadUrl(ctx, info, attempt);
                    if (url == null || url.isEmpty()) throw new RuntimeException("清单里没有这个架构的下载地址");
                    // 换了域名（镜像）就等于是另一个服务器上的同一份文件，
                    // 已下的字节还能接着用，但得重新协商一次 Range。
                    if (curUrl != null && !curUrl.equals(url)) {
                        Log.i(TAG, "switch mirror: " + url);
                    }
                    curUrl = url;
                    // 下载**不**走本地节点：经 xray 的 http inbound 传大文件时字节会出问题
                    // （实测 17MB 的包，经代理下到 17080759 字节就断，续传补齐后 sha256 对不上）。
                    // 直连 + 断点续传 + gh-proxy 镜像兜底已经足够：墙外的 github 直链在
                    // 国内连不上时，第 2 轮会自动换 gh-proxy 镜像，那个是能直连的。
                    c = openConn(url, true);
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(30000);
                    c.setUseCaches(false);
                    c.setRequestProperty("User-Agent", UA);
                    c.setRequestProperty("Accept-Encoding", "identity");
                    if (got > 0) c.setRequestProperty("Range", "bytes=" + got + "-");

                    int code = c.getResponseCode();
                    boolean resumed = (code == 206);
                    if (code != 200 && code != 206) throw new RuntimeException("HTTP " + code);
                    if (code == 200 && got > 0) {
                        // 服务器不支持续传，只好从头再来
                        got = 0;
                    }

                    long total = info.sizeFor(ctx);
                    long len = c.getContentLength();
                    if (len > 0) total = got + len;

                    fos = new FileOutputStream(out, got > 0);
                    InputStream in = c.getInputStream();
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    int lastPct = -1;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        got += n;
                        if (prog != null && total > 0) {
                            int pct = (int) (got * 100 / total);
                            if (pct != lastPct) { lastPct = pct; prog.onProgress(pct, got, total); }
                        }
                    }
                    fos.flush();
                    fos.close();
                    fos = null;
                    in.close();

                    if (total > 0 && got < total)
                        throw new RuntimeException("连接被中断（" + got + "/" + total + "）");

                    // 只有整包补齐后才校验
                    String want = info.sha256For(ctx);
                    if (want != null && want.length() == 64) {
                        String hex = hex(sha256(out));
                        if (!hex.equalsIgnoreCase(want)) {
                            Log.w(TAG, "sha mismatch: got len=" + out.length() + " sha=" + hex
                                    + " want len=" + info.sizeFor(ctx) + " sha=" + want);
                            //noinspection ResultOfMethodCallIgnored
                            out.delete();
                            got = 0;
                            throw new RuntimeException("校验失败（sha256 不符）");
                        }
                    }
                    if (out.length() < 1024 * 1024) {
                        //noinspection ResultOfMethodCallIgnored
                        out.delete();
                        throw new RuntimeException("下载到的文件不像 apk（" + out.length() + " 字节）");
                    }
                    Log.i(TAG, "downloaded " + out.getAbsolutePath() + " " + out.length()
                            + " bytes, attempts " + attempt + (resumed ? " (resumed)" : ""));
                    err = null;
                    break;
                } catch (Throwable e) {
                    err = describe(e);
                    Log.w(TAG, "download attempt " + attempt + " failed at " + got + "B: " + err);
                    if (got == 0 && out.exists()) {
                        // 还没下到任何字节，那个残file 只会让续传从错的位置接
                        //noinspection ResultOfMethodCallIgnored
                        out.delete();
                    }
                    // 校验不符说明包本身就是错的，重试多少次都一样，直接收手。
                    if (err != null && err.contains("校验失败")) break;
                    if (attempt < MAX) {
                        try { Thread.sleep(900L * attempt); } catch (InterruptedException ignored) { }
                    }
                } finally {
                    try { if (fos != null) fos.close(); } catch (Throwable ignored) { }
                    if (c != null) c.disconnect();
                }
            }
            if (err != null && out.exists()) {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
            }
            final String fe = err;
            final File ff = out;
            if (done != null) done.onDone(err == null ? ff : null, fe);
        }, "curio-update-download").start();
    }

    private static byte[] sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        byte[] b = new byte[64 * 1024];
        int n;
        while ((n = in.read(b)) > 0) md.update(b, 0, n);
        in.close();
        return md.digest();
    }

    // =====================================================================
    //  安装
    // =====================================================================
    /** 系统是否允许本应用「安装未知来源应用」。API 26 起是每个应用单独授权。 */
    public static boolean canInstall(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                return ctx.getPackageManager().canRequestPackageInstalls();
            }
        } catch (Throwable ignored) { }
        return true;
    }

    /** 跳到「安装未知来源应用」的设置页，让用户给我们开这个开关。 */
    public static void openInstallPermission(Context ctx) {
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= 26) {
                i = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.getPackageName()));
            } else {
                i = new Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable e) {
            Log.w(TAG, "openInstallPermission: " + describe(e));
        }
    }

    /** 把下载好的 apk 递给系统安装器。 */
    public static String install(Context ctx, File apk) {
        try {
            if (apk == null || !apk.exists()) return "安装包不见了";
            Uri u = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setDataAndType(u, "application/vnd.android.package-archive");
            ctx.startActivity(i);
            return null;
        } catch (Throwable e) {
            return describe(e);
        }
    }

    // =====================================================================
    //  工具
    // =====================================================================
    private static String readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte x : d) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** 把异常翻成能直接打在电视屏幕上的一句话。 */
    public static String describe(Throwable e) {
        if (e == null) return "未知错误";
        String m = e.getMessage();
        if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
        if (m.contains("Unable to resolve host") || m.contains("UnknownHost")) return "连不上更新服务器（域名解析失败）";
        if (m.contains("timed out") || m.contains("Timeout")) return "连接更新服务器超时";
        if (m.contains("Network is unreachable") || m.contains("connect failed")) return "网络不可用";
        return m;
    }
}
