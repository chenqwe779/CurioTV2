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

    public static String stateText() { return sStateText; }
    public static String nodeName() { return sNodeName; }
    public static boolean isRunning() { return sStateText.startsWith("已连接"); }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown();
            return START_NOT_STICKY;
        }
        String nodeId = intent != null ? intent.getStringExtra("node") : null;
        startTunnel(nodeId);
        return START_STICKY;
    }

    @Override
    public void onRevoke() {
        shutdown();
        super.onRevoke();
    }

    private void startTunnel(String nodeId) {
        // 服务可能在独立进程里跑：先把自己存的订阅节点重新解析一遍。
        Node.loadCustom(new Prefs(this).subLinkList());
        // 内置节点是密文，独立进程里也要按存下来的口令再解一次，否则 byId 返回 null。

        Node node = Node.byId(nodeId);
        if (node == null) node = Node.byId(new Prefs(this).node());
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

        // 1) 先把协议核心拉起来（本地 SOCKS5 入口）
        boolean split = new Prefs(this).splitTunnel();
        boolean coreUp = XrayCore.start(this, node, split);
        if (!coreUp && !node.isDirect()) {
            // 核心起不来也照样建隧道，只是改走直连中继，不让用户断网
            Log.w(TAG, "core failed (" + XrayCore.lastError() + "), falling back to direct relay");
            boolean ok = XrayCore.start(this, Node.catalog().get(0));
            Log.w(TAG, "direct relay core: " + ok);
        }

        // 2) 建隧道
        Builder b = new Builder();
        b.setSession("Curio TV");
        b.addAddress("10.111.0.2", 32);
        b.addRoute("0.0.0.0", 0);
        b.addDnsServer("1.1.1.1");
        b.addDnsServer("8.8.8.8");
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

        try {
            pfd = b.establish();
        } catch (Exception e) {
            Log.e(TAG, "establish failed: " + e.getMessage());
            sStateText = "建立失败";
            XrayCore.stop();
            postNotification("隧道建立失败", String.valueOf(e.getMessage()));
            return;
        }
        if (pfd == null) {
            sStateText = "未获授权";
            XrayCore.stop();
            postNotification("隧道未获授权", "请在系统弹窗中允许");
            return;
        }

        // 3) 状态文案
        sNodeName = node.where();
        if (node.isDirect()) {
            sStateText = "已连接（本机中继）";
        } else if (XrayCore.isRunning() && node.id.equals(XrayCore.currentId())) {
            sStateText = "已连接";
        } else {
            sStateText = "已连接（直连中继）";
            sNodeName = "⚡ 本机中继";
        }

        // 4) 自己的 TCP/UDP 栈，上游指向内置 SOCKS5
        loop = new TunLoop(this, pfd, "127.0.0.1", XrayCore.port(), "", "", node.isDirect()
                || !XrayCore.isRunning());
        loopThread = new Thread(loop, "curio-tun");
        started = true;
        loopThread.start();
        postNotification("Curio VPN 已连接", sNodeName);
        Prefs.setNode(this, node.id);
        Log.i(TAG, "node " + node.id + " state=" + sStateText);
    }

    private void shutdown() {
        shutdownQuiet();
        sStateText = "已断开";
        stopForeground(true);
        stopSelf();
    }

    private void shutdownQuiet() {
        started = false;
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
