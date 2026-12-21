package com.curio.tv.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import com.curio.tv.Prefs;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Curio TV 的隧道服务。
 *
 * 组成：内置 Xray 核心（VLESS + Reality，本地 SOCKS5 入口 127.0.0.1:10808）
 *      + 自己的 TunLoop（把系统流量塞进那个 SOCKS5）。
 * 选节点 = 换 Xray 配置重启核心，隧道跟着重连。
 */
public class CurioVpnService extends VpnService {

    private static final String TAG = "CurioVpn";
    public static final String ACTION_START = "com.curio.tv.vpn.START";
    public static final String ACTION_STOP = "com.curio.tv.vpn.STOP";
    private static final String CH_ID = "curio_vpn";
    private static final int NOTIF_ID = 1001;

    private ParcelFileDescriptor pfd;
    private Thread loopThread;
    private volatile TunLoop loop;
    private volatile boolean started;

    // 供 MainActivity 查询的状态
    private static volatile String sStateText = "已断开";
    private static volatile String sNodeName = "未选择";
    /** 用户选的节点没连上、已经降级成本机中继。面板要靠它把话说清楚。 */
    private static volatile boolean sFellBack = false;
    /** 隧道（tun）已建立并开始转发。 */
    private static volatile boolean sTunnelUp = false;
    /**
     * 当前隧道是否为本机直连中继（没走代理节点，或节点不通已降级）。
     * 这种模式下流量本来就是本机直接出站，不能再把 WebView 塞给 Xray 的本地 HTTP 代理：
     * Go 核心在 Android 上的系统解析器只会去问 [::1]:53，电视实测任何域名都解析失败。
     */
    private static volatile boolean sRelay = false;

    /**
     * 连接代号。每次「连接 / 断开」都 +1；后台建隧道线程在每个阻塞步骤之后核对它，
     * 对不上就说明已被更新的请求或「断开」取代，立刻收手 —— 否则会出现
     * 「点了断开，几秒后隧道自己又连上」或者两条线程互相关掉对方的核心。
     */
    private static final AtomicLong GEN = new AtomicLong();
    /** startTunnel 串行化：同一时刻只允许一条建隧道流程在跑，后来的排队并按 GEN 判废。 */
    private static final Object START_LOCK = new Object();
    /** 只保护 started / sTunnelUp 这两个状态位的提交，里面不做任何阻塞操作。 */
    private static final Object STATE_LOCK = new Object();

    public static String stateText() { return sStateText; }
    public static String nodeName() { return sNodeName; }
    /** 隧道是否真的建起来了。不能靠状态文案判断 —— 降级时文案不以「已连接」开头。 */
    public static boolean isRunning() { return sTunnelUp; }
    public static boolean fellBack() { return sFellBack; }
    public static boolean isRelay() { return sRelay; }
    /** 还在自检 / 建隧道的过程中。 */
    public static boolean isConnecting() { return "正在连接".equals(sStateText); }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }
        final String nodeId = intent != null ? intent.getStringExtra("node") : null;
        final long my = GEN.incrementAndGet();
        // startForegroundService 要求 5 秒内必须 startForeground，否则系统直接崩掉进程。
        // 自检挪到了后台线程，可能十几秒才出结果，所以先挂一个「正在连接」的通知顶上。
        sStateText = "正在连接";
        sFellBack = false;
        postNotification("Curio VPN 正在连接", "正在自检节点…");
        // 建隧道要连外网自检（阻塞 socket），主线程干这个会被 Android 直接掐掉，
        // 表现就是每个节点都「不通」然后永远降级直连。
        new Thread(() -> {
            try {
                startTunnel(nodeId, my);
            } catch (Throwable t) {
                Log.e(TAG, "startTunnel failed", t);
                if (GEN.get() == my) {
                    sStateText = "建立失败";
                    sTunnelUp = false;
                    postNotification("隧道建立失败", String.valueOf(t.getMessage()));
                }
            }
        }, "curio-vpn-start").start();
        return START_STICKY;
    }

    @Override
    public void onRevoke() {
        shutdown();
        super.onRevoke();
    }

    /** 排队入口：同一时刻只有一条建隧道流程；轮到自己时已被取代就直接退出。 */
    private void startTunnel(String nodeId, long my) {
        synchronized (START_LOCK) {
            if (GEN.get() != my) return;
            startTunnelLocked(nodeId, my);
        }
    }

    private void startTunnelLocked(String nodeId, long my) {
        // 服务可能在独立进程里跑：先把自己存的订阅节点重新解析一遍。
        Node.loadCustom(new Prefs(this).subLinkList());
        // 内置节点是密文，独立进程里也要按存下来的口令再解一次，否则 byId 返回 null。

        Node node = Node.byId(nodeId);
        if (node == null) node = Node.byId(new Prefs(this).node());
        boolean wantedDirect = node != null && node.isDirect();
        if (node == null) {
            // 一个节点都没有时别让服务崩：降级到「本机中继」，隧道照建，面板会显示未连接。
            java.util.List<Node> all = Node.catalog();
            node = all.isEmpty() ? null : all.get(0);
        }
        if (node == null) {
            Log.w(TAG, "no node configured, refusing to start tunnel");
            sStateText = "没有可用节点";
            sNodeName = "";
            stopForeground(true);
            stopSelf();
            return;
        }

        shutdownQuiet();

        // 1) 先把协议核心拉起来（本地 SOCKS5 入口），并且真连一次外网确认节点能用。
        //    只判断「进程还活着」是不够的：节点域名解析不出来、密码错、SNI 被墙，
        //    核心进程照样活着，但每条出站都拨不通 —— 用户看到的就是「VPN 一开全站打不开」。
        boolean split = new Prefs(this).splitTunnel();
        sFellBack = false;
        boolean coreUp = XrayCore.start(this, node, split);
        if (GEN.get() != my) return;
        boolean usable = coreUp && (node.isDirect() || reachable());
        if (GEN.get() != my) return;
        if (!usable && !node.isDirect()) {
            // 节点不通时宁可降级成本机直连中继，也不能把用户的网络掐死
            Log.w(TAG, "node unreachable (" + XrayCore.lastError() + "), falling back to direct relay");
            Node d = Node.catalog().isEmpty() ? null : Node.catalog().get(0);
            if (d != null) {
                node = d;
                sFellBack = true;
                boolean ok = XrayCore.start(this, d, split);
                Log.w(TAG, "direct relay core: " + ok);
                if (GEN.get() != my) return;
            }
        }

        // 2) 建隧道
        Builder b = new Builder();
        b.setSession("Curio TV");
        b.addAddress("10.111.0.2", 32);
        b.addRoute("0.0.0.0", 0);
        boolean relay = node.isDirect() || !XrayCore.isRunning();
        sRelay = relay;
        if (relay) {
            // 直连中继：系统 DNS 走的是宿主的网络，填 1.1.1.1 / 8.8.8.8 在墙内经常不通，
            // 表现就是「连上了但什么域名都解析不出来」。
            b.addDnsServer("223.5.5.5");
            b.addDnsServer("119.29.29.29");
        } else {
            // 隧道模式：TunLoop 会把 53 端口的查询经节点转给 1.1.1.1，这里给国内两个兜底。
            b.addDnsServer("223.5.5.5");
            b.addDnsServer("119.29.29.29");
        }
        b.setMtu(1500);
        // 让本应用自己的出站连接绕过隧道，否则 Xray 的出站会绕回自己
        try { b.addDisallowedApplication(getPackageName()); } catch (Exception ignored) { }
        if (Build.VERSION.SDK_INT >= 29) {
            b.setMetered(false);
            try { b.setBlocking(true); } catch (Exception ignored) { }
        }
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                b.setConfigureIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, Class.forName("com.curio.tv.MainActivity")),
                        PendingIntent.FLAG_IMMUTABLE));
            } catch (Exception ignored) { }
        }

        ParcelFileDescriptor fd;
        try {
            fd = b.establish();
        } catch (Exception e) {
            Log.e(TAG, "establish failed: " + e.getMessage());
            if (GEN.get() == my) {
                sStateText = "建立失败";
                XrayCore.stop();
                postNotification("隧道建立失败", String.valueOf(e.getMessage()));
            }
            return;
        }
        // 建隧道的过程里用户点了断开 / 换了节点：这个 fd 不能留下，否则隧道会「复活」
        if (GEN.get() != my) {
            if (fd != null) try { fd.close(); } catch (Exception ignored) { }
            return;
        }
        if (fd == null) {
            if (GEN.get() == my) {
                sStateText = "未获授权";
                XrayCore.stop();
                postNotification("隧道未获授权", "请在系统弹窗中允许");
            }
            return;
        }
        pfd = fd;

        // 3) 状态文案
        sNodeName = node.where();
        if (sFellBack) {
            // 节点没连上、已经降级：文案必须说破，否则用户以为是「VPN 开着但网站打不开」。
            sStateText = "节点不通 · 已降级直连";
            sNodeName = "⚡ 本机中继";
        } else if (node.isDirect()) {
            sStateText = "已连接（本机中继）";
        } else if (XrayCore.isRunning() && node.id.equals(XrayCore.currentId())) {
            sStateText = "已连接";
        } else {
            sStateText = "已连接";
        }

        // 4) 自己的 TCP/UDP 栈，上游指向内置 SOCKS5
        TunLoop l = new TunLoop(this, pfd, "127.0.0.1", XrayCore.port(), "", "", node.isDirect()
                || !XrayCore.isRunning());
        Thread lt = new Thread(l, "curio-tun");
        boolean aborted;
        synchronized (STATE_LOCK) {
            aborted = GEN.get() != my;
            if (!aborted) {
                loop = l;
                loopThread = lt;
                started = true;
                sTunnelUp = true;
            }
        }
        if (aborted) {
            // 在提交前一刻被断开/替换：收拾掉刚建好的东西
            l.stop();
            if (pfd != null) {
                try { pfd.close(); } catch (Exception ignored) { }
                pfd = null;
            }
            XrayCore.stop();
            return;
        }
        lt.start();
        if (GEN.get() != my) return;
        postNotification("Curio VPN 已连接", sNodeName);
        // 只有真的用上了用户选的那个节点才写回偏好 —— 降级到本机中继时写回
        // 会把用户选的节点冲掉，下次开面板就找不到自己刚加的节点了。
        if (node.isDirect() == wantedDirect) Prefs.setNode(this, node.id);
        Log.i(TAG, "node " + node.id + " state=" + sStateText);
    }

    /**
     * 真连一次外网：节点能出站才算可用。每个目标独立判定，全部失败才判不可用 ——
     * 只试一个目标会把「能用但那个目标不走/被屏蔽」的节点误判成坏节点。
     */
    private static boolean reachable() {
        if (!XrayCore.isRunning()) return false;
        // 走 80：这里要真发一个 HTTP 请求并读到回包。目标挑一定要过节点的公网地址，
        // bilibili 这类国内域名在分流里直接走 direct 出站，拿来当探针等于没测。
        if (XrayCore.verify("www.gstatic.com", 80, 5000)) return true;
        if (XrayCore.verify("1.1.1.1", 80, 4000)) return true;
        if (XrayCore.verify("1.0.0.1", 80, 4000)) return true;
        if (XrayCore.verify("www.msftconnecttest.com", 80, 5000)) return true;
        Log.w(TAG, "verify failed: " + XrayCore.lastError());
        return false;
    }

    private void shutdown() {
        GEN.incrementAndGet();
        shutdownQuiet();
        sStateText = "已断开";
        sFellBack = false;
        stopForeground(true);
        stopSelf();
    }

    private void shutdownQuiet() {
        synchronized (STATE_LOCK) {
            started = false;
            sTunnelUp = false;
            sRelay = false;
        }
        if (loop != null) { loop.stop(); loop = null; }
        if (loopThread != null) { loopThread.interrupt(); loopThread = null; }
        if (pfd != null) {
            try { pfd.close(); } catch (Exception ignored) { }
            pfd = null;
        }
        XrayCore.stop();
    }

    @Override
    public void onDestroy() {
        // 系统回收服务也算一次「断开」：在途的建隧道线程必须作废
        GEN.incrementAndGet();
        shutdownQuiet();
        super.onDestroy();
    }

    private void postNotification(String title, String body) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH_ID, "VPN 状态",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        int icon = android.R.drawable.stat_sys_download_done;
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        nb.setContentTitle(title)
                .setContentText(body)
                .setSmallIcon(icon)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        try {
            startForeground(NOTIF_ID, nb.build());
        } catch (Exception e) {
            Log.w(TAG, "foreground failed: " + e.getMessage());
        }
    }
}
