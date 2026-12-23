package com.curio.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.net.VpnService;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.TextUtils;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import com.curio.tv.vpn.CurioVpnService;
import com.curio.tv.vpn.Node;
import com.curio.tv.vpn.XrayCore;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Curio TV 主界面。
 *
 * 设计要点：
 *  1. 极简暗色，页面之外只留一条可呼出的工具条。
 *  2. 遥控器 = 鼠标：方向键推光标、确定键在光标位置合成一次点击、长按确定键呼出菜单。
 *  3. 默认 Bing 搜索；地址栏与首页搜索框共用一套解析逻辑。
 *  4. 内置 VPN 面板，选节点即重连。
 *  5. 多标签、书签/历史、广告拦截、全屏视频、亮度护眼。
 */
public class MainActivity extends AppCompatActivity {

    // ---------- 搜索引擎 ----------
    private static final String[] ENGINE_NAME = {"Bing", "Google", "DuckDuckGo", "百度"};
    private static final String[] ENGINE_URL = {
            "https://cn.bing.com/search?q=",
            "https://www.google.com/search?q=",
            "https://duckduckgo.com/?q=",
            "https://www.baidu.com/s?wd="
    };

    private static final String UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 12; SmartTV) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36 CurioTV/1.0";
    private static final String UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final String UA_TV =
            "Mozilla/5.0 (Linux; Android 12; SmartTV; BRAVIA 4K GB ATV3) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36 CurioTV/1.0";
    /**
     * iCloud 的启动脚本（cw-bootstrap）会检查 MathMLElement —— Chromium 109 才有的接口：
     *  UA 里带 "Chrome/" 而 window.MathMLElement 不存在时，直接跳「Your browser is not supported」。
     * 电视上的 WebView 内核往往偏老，所以 Apple 域名强制走桌面形态；内核 < 109 时改报 Safari
     * （这条检查只管 Chrome 字样，Safari 不触发；实测 WebView 91 上 icloud.com 与登录框都能正常渲染）。
     */
    private static final String UA_SAFARI =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 "
                    + "(KHTML, like Gecko) Version/17.0 Safari/605.1.15";
    /**
     * 电视上的系统 WebView 内核很老（实测 TCL 电视系统 WebView 是 Chromium 83）。
     * iCloud 的启动脚本除了看 UA，还会无条件检查 String.prototype.replaceAll（Chrome 85 才有）
     * 和 Promise.any：缺任何一个，不管 UA 报什么都会跳「浏览器不受支持」。
     * 所以 Apple 域名文档一开始加载就先补上这两个接口。
     */
    private static final String APPLE_POLYFILL =
            "(function(){try{"
            + "if(!String.prototype.replaceAll){"
            + "String.prototype.replaceAll=function(search,repl){"
            + "var str=String(this);"
            + "if(search instanceof RegExp){"
            + "if(!search.global)throw new TypeError('replaceAll must be called with a global RegExp');"
            + "return str.replace(search,repl);}"
            + "var s=String(search);"
            + "if(s===''){var o='',i;"
            + "if(typeof repl==='function'){for(i=0;i<str.length;i++)o+=repl('',i,str)+str.charAt(i);return o+repl('',str.length,str);}"
            + "var r=String(repl);for(i=0;i<str.length;i++)o+=r+str.charAt(i);return o+r;}"
            + "var esc='';for(var k=0;k<s.length;k++){var c=s.charAt(k);esc+=('\\\\^$.|?*+()[]{}/'.indexOf(c)>=0?'\\\\'+c:c);}"
            + "return str.replace(new RegExp(esc,'g'),repl);};}"
            + "if(!Promise.any){Promise.any=function(it){return new Promise(function(res,rej){"
            + "var arr;try{arr=Array.from?Array.from(it):Array.prototype.slice.call(it);}catch(e){arr=[];}"
            + "var n=arr.length,errs=new Array(n);if(!n){var er=new Error('All promises were rejected');er.name='AggregateError';er.errors=[];rej(er);return;}"
            + "arr.forEach(function(p,i){Promise.resolve(p).then(res,function(e){errs[i]=e;if(--n===0){var e2=new Error('All promises were rejected');e2.name='AggregateError';e2.errors=errs;rej(e2);}});});});};}"
            + "window.__curioPoly=(String.prototype.replaceAll?1:0)+(Promise.any?2:0);"
            + "console.log('CurioPoly ready '+window.__curioPoly+' ua='+navigator.userAgent);"
            + "}catch(e){console.log('CurioPoly error '+e);}})();";

    private static final int REQ_VPN = 77;
    private static final int REQ_VOICE = 78;
    private static final int REQ_PICK_APK = 79;

    // ---------- 视图 ----------
    private FrameLayout root, webHost, fullHost;
    private ScrollView home;
    private View topbar, menuPanel, menuScroll, vpnPanel, sheetPanel, keyboard,
            tabStrip, suggStrip, nightFilter, updPanel;
    private LinearLayout kbGrid, nodeList, tabRow, sheetList, suggRow;
    private TextView kbHint, kbEcho;
    private GridLayout quickGrid;
    private PointerView pointer;
    private TextView toast, vpnState, vpnToggle, vpnSplit,
            btnBack, btnFwd, btnStar, btnDown, btnReload, btnHome, btnVpn, btnMenu,
            menuAddSite, menuVpn,
            menuEngine, menuUa, menuCursor, menuAdBlock, menuTheme, menuNight, menuBright,
            menuLibrary, menuDownloads, menuFullscreen, menuClear, menuAbout, menuUpdate,
            kbDone, kbClose, sheetTitle, sheetFoot, tabBookmark, tabHistory, tabDownload, homeHint,
            updState, updNotes, updAction, updClose, updAbi, updLocal,
            updUrlBtn, vpnSub, vpnPaste, vpnPhone, vpnCount, vpnPhoneUrl;
    private EditText updUrlEdit, vpnSubEdit;
    private EditText addr, homeInput;
    private View homeBody, homeSites;

    private Prefs prefs;
    /** 切主题要重建 Activity，当前页地址先存这儿，重建后原地回去。 */
    private static String pendingUrl;

    // ---------- 标签 ----------
    private final List<Tab> tabs = new ArrayList<>();
    private int tabIndex = 0;
    /** 当前活动 WebView；所有既有逻辑都通过它操作页面。 */
    private WebView web;

    private static final class Tab {
        WebView view;
        String title = "新标签";
        String url = "";
        Tab(WebView v) { view = v; }
    }

    // ---------- 状态 ----------
    private boolean pageVisible = false;     // false = 首页
    private boolean proxyApplied = false;     // WebView 代理是否已指向内置核心
    private int webMajor = -1;                // 系统 WebView 内核的 Chromium 主版本（懒探测）
    private boolean cursorOn = true;
    private boolean keyboardOpen = false;
    private boolean userMoved = false;       // 用户已经按过键，才允许弹键盘
    private boolean immersive = false;
    private EditText kbTarget;
    private float px = 540f, py = 320f;
    private boolean centerHeld = false;
    private boolean centerLongFired = false;
    /**
     * 一次「确定键」从按下到抬起之间只算一次操作。遥控器按住不放会连发 repeat，
     * 如果这期间点开了面板，后面的 repeat 会走系统焦点导航、把面板里的按钮
     * 当成新的一次确认再按一遍（表现为「点 VPN 却自己连上」）。抬起时清零。
     */
    private boolean swallowCenter = false;
    /**
     * 这次按下是从首页开始的。首页上的长按一律不呼出工具条 ——
     * 包括「按住格子 → 打开了网页」这种情况：按下那一刻还在首页，
     * 就不该因为 600ms 后页面已经打开而把地址栏怼出来。
     */
    private boolean pressStartedOnHome = false;
    /**
     * 按下那一刻的页面地址。电视遥控器按一下常常要 300~800ms 才抬起，
     * 如果这一下已经点开了一个链接（地址变了），就不该再当成「长按」把工具条呼出来。
     */
    private String pressUrl = null;
    private int sheetMode = 0;               // 0 书签 / 1 历史 / 2 下载
    private View fullView;
    private WebChromeClient.CustomViewCallback fullCallback;
    private final Runnable centerLongPress = () -> {
        centerHeld = false;      // 长按已触发，抬起时不再补一次点击
        // 三道防守，都是为了「点一下格子结果弹出网址框」这类误触发：
        // 1) 首页没有网址可输，长按不该把工具条和地址栏怼出来；
        // 2) 这次按下是从首页开始的（可能已经借此打开了网页），同样不呼出；
        // 3) 这次点按如果已经打开了面板（VPN / 菜单 / 书签 / 更新），就到此为止。
        // 电视遥控器一次按键经常超过 600ms，不加这三条就会误弹。
        if (!pageVisible || pressStartedOnHome || overlayOpen() || pageChangedSincePress()) return;
        // 工具条已经在了就没必要再「呼出」一遍 —— 在工具条上点某个按钮时按久一点，
        // 不该又被 addr.requestFocus() 抢走焦点弹键盘。
        if (topbar.getVisibility() == View.VISIBLE) return;
        centerLongFired = true;
        showCursorMenu();
    };

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable hideToast = () -> toast.setVisibility(View.GONE);

    // ---------- 手柄 ----------
    /** 摇杆死区：手柄放着不动也会漂 ±0.05，留 0.2 才不会自己慢慢爬。 */
    private static final float STICK_DEAD = 0.20f;
    /** 摇杆推到底时的速度（像素/秒）。1.2 秒能扫过 1080p 整屏，客厅里够用。 */
    private static final float STICK_SPEED = 1100f;
    private float stickX = 0f, stickY = 0f;     // 左摇杆：推光标
    private float hatX = 0f, hatY = 0f;         // 十字键（走 HAT 轴的那种手柄）
    private float wheelY = 0f;                  // 右摇杆：滚页面
    private float lastLt = 0f, lastRt = 0f;     // 扳机：翻页
    private boolean padTicking = false;
    private long lastPadTick = 0L;
    private int padTicks = 0;
    /** 工具条闲置后自动收起，保持页面干净。（在 onCreate 里赋值，避免字段自引用） */
    private Runnable autoHideBar;

    // =====================================================================
    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        // 主题要在 setContentView 之前定：它决定接下来加载 values/（黑）还是 values-notnight/（白）。
        AppCompatDelegate.setDefaultNightMode(prefs.darkTheme()
                ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);
        // 调试用：am start -n com.curio.tv/.MainActivity -e updateUrl http://10.0.2.2:8000/update.json
        try {
            String u = getIntent() == null ? null : getIntent().getStringExtra("updateUrl");
            if (u != null && !u.isEmpty()) prefs.updateUrl(u);
        } catch (Throwable ignored) { }

        bindViews();
        // 外部链接（桌面图标、别的 App 分享过来）要真的打开，别落到首页当没发生
        try {
            Intent it0 = getIntent();
            if (it0 != null && Intent.ACTION_VIEW.equals(it0.getAction()) && it0.getData() != null) {
                pendingUrl = it0.getData().toString();
            }
        } catch (Throwable ignored) { }
        // 切主题会 recreate()，把当时那页接回来，别一脚踹回首页。
        String restore = pendingUrl;
        pendingUrl = null;
        createTab(restore);
        // 把用户存下来的订阅链接先解析成节点，首页与 VPN 面板都要用
        try { Node.loadCustom(prefs.subLinkList()); } catch (Throwable ignored) { }
        buildQuickTiles();
        buildNodeList();
        wireTopbar();
        wireMenu();
        wireVpnPanel();
        wireSheet();
        wireUpdate();

        cursorOn = prefs.cursor();
        applyCursorVisible();
        applyBrightness();
        applyNight();

        getWindow().getDecorView().post(this::resetCursorHome);
        // 从主题重建回来时 restore 有值，那一页正在加载，别再拿首页盖上去。
        if (restore == null || restore.isEmpty()) setHomeVisible(true);
        updateTiles();

        autoHideBar = () -> {
            if (topbar.getVisibility() != View.VISIBLE) return;
            if (topbar.hasFocus()) { ui.postDelayed(autoHideBar, 3000); return; }
            hideBar();
        };

        // 启动两秒后静默看一眼有没有新版本，不打扰使用
        ui.postDelayed(this::autoCheckOnce, 2000);

        // 手柄：插上就能用，不用设置
        hookGamepad();

        // 调试用：am start -n com.curio.tv/.MainActivity -e pad "0.9,-0.4"
        // 没手柄的机器上用这个推一下摇杆，看光标有没有动。
        try {
            String pad = getIntent() == null ? null : getIntent().getStringExtra("pad");
            if (pad != null && pad.contains(",")) {
                String[] xy = pad.split(",");
                stickX = Float.parseFloat(xy[0].trim());
                stickY = Float.parseFloat(xy[1].trim());
                startPadTick();
                ui.postDelayed(() -> Log.d("CurioPad", "cursor after pad = " + px + "," + py), 700);
            }
        } catch (Throwable ignored) { }
    }

    // =====================================================================
    //  手柄（Android 标准输入设备，走 dispatchGenericMotionEvent）
    // =====================================================================
    /**
     * 左右摇杆 / 十字键 / 扳机 / A 键都接上。
     * 用 dispatchGenericMotionEvent 而不是自己轮询设备，是因为手柄插拔时
     * 系统会自动把事件送到当前窗口，不用管设备 id。
     */
    private void hookGamepad() {
        // 手柄的确定键走 KeyEvent（KEYCODE_BUTTON_A = 96），本来就会被 dispatchKeyEvent 收到，
        // 这里只要保证光标模式下它等价于 DPAD_CENTER，见 dispatchKeyEvent 里的映射。
        try {
            root.setFocusableInTouchMode(true);
            root.requestFocus();
        } catch (Throwable ignored) { }
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        boolean handled = readPad(e);
        return handled || super.dispatchGenericMotionEvent(e);
    }

    /** 把一次手柄摇杆事件记下来；真正移动光标交给 tickPad() 按帧推进。 */
    private boolean readPad(MotionEvent e) {
        int src = e.getSource();
        if ((src & android.view.InputDevice.SOURCE_JOYSTICK) == 0
                && (src & android.view.InputDevice.SOURCE_GAMEPAD) == 0) {
            return false;
        }
        float x = axis(e, MotionEvent.AXIS_X);
        float y = axis(e, MotionEvent.AXIS_Y);
        float hx = axis(e, MotionEvent.AXIS_HAT_X);
        float hy = axis(e, MotionEvent.AXIS_HAT_Y);
        float rx = axis(e, MotionEvent.AXIS_RX);
        float ry = axis(e, MotionEvent.AXIS_RY);
        // 有些手柄把右摇杆报成 Z / RZ
        if (rx == 0f && ry == 0f) { rx = axis(e, MotionEvent.AXIS_Z); ry = axis(e, MotionEvent.AXIS_RZ); }
        float lt = axis(e, MotionEvent.AXIS_LTRIGGER);
        float rt = axis(e, MotionEvent.AXIS_RTRIGGER);
        // 老手柄把扳机报成 BRAKE / GAS
        if (lt == 0f) lt = axis(e, MotionEvent.AXIS_BRAKE);
        if (rt == 0f) rt = axis(e, MotionEvent.AXIS_GAS);

        stickX = dead(x, STICK_DEAD);
        stickY = dead(y, STICK_DEAD);
        hatX = dead(hx, 0.5f);
        hatY = dead(hy, 0.5f);
        wheelY = dead(ry, STICK_DEAD);

        // 扳机越过 0.6 算一次翻页，然后要松回 0.3 以下才允许下一次
        if (lt > 0.6f && lastLt <= 0.6f) pageByPad(-1);
        if (rt > 0.6f && lastRt <= 0.6f) pageByPad(1);
        lastLt = lt;
        lastRt = rt;

        startPadTick();
        // 面板/键盘开着的时候摇杆和十字键要留给系统做焦点导航，别吃掉
        if (keyboardOpen || overlayOpen()) return wheelY != 0f;
        // 摇杆一直在动也要吃掉事件，否则焦点会自己乱跳
        return stickX != 0f || stickY != 0f || hatX != 0f || hatY != 0f
                || wheelY != 0f || lt > 0.3f || rt > 0.3f;
    }

    private float axis(MotionEvent e, int code) {
        if (e.getDevice() == null) return 0f;
        android.view.InputDevice.MotionRange r = e.getDevice().getMotionRange(code);
        return r == null ? 0f : e.getAxisValue(code);
    }

    private float dead(float v, float t) {
        if (Math.abs(v) < t) return 0f;
        // 出死区后重新归一化，避免「刚过死区就慢得像没动」
        float s = v < 0 ? -1f : 1f;
        return s * Math.min(1f, (Math.abs(v) - t) / (1f - t));
    }

    /** 摇杆是连续的，用 60fps 的 tick 推进；松手后自动停。 */
    private void startPadTick() {
        if (padTicking) return;
        padTicking = true;
        lastPadTick = android.os.SystemClock.uptimeMillis();
        ui.post(padTick);
    }

    private final Runnable padTick = new Runnable() {
        @Override
        public void run() {
            long now = android.os.SystemClock.uptimeMillis();
            float dt = Math.min(0.05f, (now - lastPadTick) / 1000f);   // 卡顿时别一下跳太远
            lastPadTick = now;
            boolean alive = false;

            float dx = (stickX + hatX) * STICK_SPEED * dt;
            float dy = (stickY + hatY) * STICK_SPEED * dt;
            if (dx != 0f || dy != 0f) {
                alive = true;
                if (keyboardOpen || overlayOpen()) {
                    // 面板/键盘开着时摇杆不推光标，改成焦点导航由系统处理
                } else {
                    int w = screenW(), h = screenH();
                    px = Math.max(2f, Math.min(w - 4f, px + dx));
                    py = Math.max(2f, Math.min(h - 4f, py + dy));
                    applyCursorVisible();
                    edgeScrollHome();
                }
            }

            if (wheelY != 0f) {
                alive = true;
                int step = Math.round(wheelY * 900f * dt);
                if (step != 0) {
                    if (pageVisible && web != null) {
                        if (step > 0) web.pageDown(false); else web.pageUp(false);
                    } else {
                        home.smoothScrollBy(0, step);
                    }
                }
            }

            if (alive) {
                if (++padTicks % 20 == 0) Log.d("CurioPad", "tick " + padTicks + " at " + px + "," + py);
                ui.postDelayed(this, 16);
            } else {
                padTicking = false;
            }
        }
    };

    private void pageByPad(int dir) {
        if (pageVisible && web != null) {
            if (dir < 0) web.pageUp(false); else web.pageDown(false);
        } else {
            home.smoothScrollBy(0, dir * dp(180));
        }
    }

    /** 光标推到首页上下边缘时顺手滚页面，跟方向键那套保持一致。 */
    private void edgeScrollHome() {
        if (pageVisible || home.getVisibility() != View.VISIBLE) return;
        int h = screenH();
        if (py < h * 0.22f) home.smoothScrollBy(0, -dp(28));
        else if (py > h * 0.80f) home.smoothScrollBy(0, dp(28));
    }

    private void cycleCursor() {
        cursorOn = !cursorOn;
        prefs.cursor(cursorOn);
        applyCursorVisible();
        updateTiles();
        showToast(cursorOn ? "光标已开启" : "光标已关闭，方向键滚动网页");
    }

    private void bindViews() {
        root = findViewById(R.id.root);
        webHost = findViewById(R.id.webHost);
        fullHost = findViewById(R.id.fullHost);
        home = findViewById(R.id.home);
        homeBody = findViewById(R.id.homeBody);
        topbar = findViewById(R.id.topbar);
        menuScroll = findViewById(R.id.menuScroll);
        menuPanel = findViewById(R.id.menuPanel);
        vpnPanel = findViewById(R.id.vpnPanel);
        sheetPanel = findViewById(R.id.sheetPanel);
        keyboard = findViewById(R.id.keyboard);
        tabStrip = findViewById(R.id.tabStrip);
        suggStrip = findViewById(R.id.suggStrip);
        kbHint = findViewById(R.id.kbHint);
        kbEcho = findViewById(R.id.kbEcho);
        nightFilter = findViewById(R.id.nightFilter);
        kbGrid = findViewById(R.id.kbGrid);
        nodeList = findViewById(R.id.nodeList);
        quickGrid = findViewById(R.id.quickGrid);
        tabRow = findViewById(R.id.tabRow);
        sheetList = findViewById(R.id.sheetList);
        suggRow = findViewById(R.id.suggRow);
        pointer = findViewById(R.id.pointer);
        toast = findViewById(R.id.toast);
        vpnState = findViewById(R.id.vpnState);
        vpnToggle = findViewById(R.id.vpnToggle);
        vpnSplit = findViewById(R.id.vpnSplit);
        updPanel = findViewById(R.id.updPanel);
        updState = findViewById(R.id.updState);
        updNotes = findViewById(R.id.updNotes);
        updAction = findViewById(R.id.updAction);
        updClose = findViewById(R.id.updClose);
        updAbi = findViewById(R.id.updAbi);
        updLocal = findViewById(R.id.updLocal);
        updUrlBtn = findViewById(R.id.updUrlBtn);
        updUrlEdit = findViewById(R.id.updUrlEdit);
        vpnSub = findViewById(R.id.vpnSub);
        vpnPaste = findViewById(R.id.vpnPaste);
        vpnPhone = findViewById(R.id.vpnPhone);
        vpnPhoneUrl = findViewById(R.id.vpnPhoneUrl);
        vpnCount = findViewById(R.id.vpnCount);
        vpnSubEdit = findViewById(R.id.vpnSubEdit);
        btnBack = findViewById(R.id.btnBack);
        btnFwd = findViewById(R.id.btnFwd);
        btnStar = findViewById(R.id.btnStar);
        btnDown = findViewById(R.id.btnDown);
        btnReload = findViewById(R.id.btnReload);
        btnHome = findViewById(R.id.btnHome);
        btnVpn = findViewById(R.id.btnVpn);
        btnMenu = findViewById(R.id.btnMenu);
        menuAddSite = findViewById(R.id.menuAddSite);
        menuVpn = findViewById(R.id.menuVpn);
        menuEngine = findViewById(R.id.menuEngine);
        menuUa = findViewById(R.id.menuUa);
        menuCursor = findViewById(R.id.menuCursor);
        menuAdBlock = findViewById(R.id.menuAdBlock);
        menuTheme = findViewById(R.id.menuTheme);
        menuNight = findViewById(R.id.menuNight);
        menuBright = findViewById(R.id.menuBright);
        menuLibrary = findViewById(R.id.menuLibrary);
        menuDownloads = findViewById(R.id.menuDownloads);
        menuFullscreen = findViewById(R.id.menuFullscreen);
        menuClear = findViewById(R.id.menuClear);
        menuAbout = findViewById(R.id.menuAbout);
        menuUpdate = findViewById(R.id.menuUpdate);
        kbDone = findViewById(R.id.kbDone);
        kbClose = findViewById(R.id.kbClose);
        sheetTitle = findViewById(R.id.sheetTitle);
        sheetFoot = findViewById(R.id.sheetFoot);
        tabBookmark = findViewById(R.id.tabBookmark);
        tabHistory = findViewById(R.id.tabHistory);
        tabDownload = findViewById(R.id.tabDownload);
        addr = findViewById(R.id.addr);
        homeInput = findViewById(R.id.homeInput);
        homeHint = findViewById(R.id.homeHint);
        homeSites = findViewById(R.id.homeSites);

        // 电视上没有软键盘，输入一律走自绘键盘；
        // 输入走系统自带输入法：手机、电视盒子上都有，比自绘那套顺手得多。
        // 自绘键盘只留给「清单地址」「订阅链接」这两个电视上没人给装输入法的角落。
        homeInput.setOnClickListener(v -> showIme(homeInput));
        addr.setOnClickListener(v -> showIme(addr));
        homeInput.setOnEditorActionListener((v, a, e) -> { go(); return true; });
        addr.setOnEditorActionListener((v, a, e) -> { go(); return true; });
        // 这两个隐形框挂系统输入法，回车/软键盘上的「完成」也要能提交。
        updUrlEdit.setOnEditorActionListener((v, a, e) -> { go(); return true; });
        vpnSubEdit.setOnEditorActionListener((v, a, e) -> { go(); return true; });

        findViewById(R.id.homeGo).setOnClickListener(v -> go());
    }

    // =====================================================================
    //  标签与 WebView
    // =====================================================================
    @SuppressLint("SetJavaScriptEnabled")
    private Tab createTab(String url) {
        WebView v = new WebView(this);
        webHost.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        configureWeb(v);
        Tab t = new Tab(v);
        t.url = url == null ? "" : url;
        tabs.add(t);
        switchTab(tabs.size() - 1);
        if (url != null && !url.isEmpty()) {
            applyUaForUrl(web, url);
            web.loadUrl(url);
            setHomeVisible(false);
        }
        return t;
    }

    private Tab current() {
        if (tabIndex < 0 || tabIndex >= tabs.size()) return tabs.get(0);
        return tabs.get(tabIndex);
    }

    private void switchTab(int idx) {
        if (idx < 0 || idx >= tabs.size()) return;
        tabIndex = idx;
        for (int i = 0; i < tabs.size(); i++) {
            WebView v = tabs.get(i).view;
            v.setVisibility(i == idx ? View.VISIBLE : View.GONE);
        }
        web = tabs.get(idx).view;
        String u = web.getUrl();
        if (u != null && !u.isEmpty()) {
            addr.setText(u);
            pageVisible = true;
            home.setVisibility(View.GONE);
        }
        updateStar();
        buildTabStrip();
        applyCursorVisible();
    }

    private void newTab() {
        createTab(null);
        setHomeVisible(true);
        hideBar();
        showToast("新标签 · 输入网址或搜索");
    }

    private void closeCurrentTab() {
        if (tabs.size() <= 1) { showToast("只剩一个标签了"); return; }
        Tab t = current();
        webHost.removeView(t.view);
        try { t.view.destroy(); } catch (Exception ignored) { }
        tabs.remove(tabIndex);
        tabIndex = Math.min(tabIndex, tabs.size() - 1);
        switchTab(tabIndex);
        if (tabs.get(tabIndex).url == null || tabs.get(tabIndex).url.isEmpty()) setHomeVisible(true);
        showToast("标签已关闭");
    }

    private void buildTabStrip() {
        // 单个标签时只在工具条可见时露出来（顺便给出 ＋ 入口），不平时不占地方。
        boolean show = tabs.size() >= 2 || (pageVisible && topbar.getVisibility() == View.VISIBLE);
        if (!show) {
            tabStrip.setVisibility(View.GONE);
            layoutTabStrip();
            return;
        }
        tabRow.removeAllViews();
        for (int i = 0; i < tabs.size(); i++) {
            final int idx = i;
            Tab t = tabs.get(i);
            TextView chip = new TextView(this);
            String title = t.title == null || t.title.isEmpty() ? "新标签" : t.title;
            if (title.length() > 12) title = title.substring(0, 12) + "…";
            chip.setText((i == tabIndex ? "● " : "") + title);
            chip.setTextColor(getResources().getColor(R.color.text));
            chip.setTextSize(12f);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(16), 0, dp(16), 0);
            chip.setBackgroundResource(i == tabIndex ? R.drawable.bg_field_focus : R.drawable.bg_btn);
            chip.setFocusable(true);
            chip.setClickable(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
            lp.setMargins(0, 0, dp(8), 0);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> { switchTab(idx); hideBarSoon(); });
            // 长按标签片 = 关掉这个标签（遥控器上最直接的手势）
            chip.setOnLongClickListener(v -> {
                tabIndex = idx;
                closeCurrentTab();
                return true;
            });
            tabRow.addView(chip);
        }
        // ＋ 新建
        TextView plus = new TextView(this);
        plus.setText("＋");
        plus.setTextColor(getResources().getColor(R.color.mark));
        plus.setTextSize(16f);
        plus.setGravity(Gravity.CENTER);
        plus.setBackgroundResource(R.drawable.bg_btn);
        plus.setFocusable(true);
        plus.setClickable(true);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(dp(48), dp(36));
        plus.setLayoutParams(lp2);
        plus.setOnClickListener(v -> newTab());
        tabRow.addView(plus);
        tabStrip.setVisibility(View.VISIBLE);
        layoutTabStrip();
    }

    /** 标签条跟着工具条上下让位，避免互相压住。 */
    private void layoutTabStrip() {
        ViewGroup.LayoutParams lp = tabStrip.getLayoutParams();
        if (lp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams f = (FrameLayout.LayoutParams) lp;
            f.topMargin = dp(topbar.getVisibility() == View.VISIBLE ? 78 : 10);
            tabStrip.setLayoutParams(f);
        }
        // 首页正文让出标签条的高度，否则第一行会被压住
        if (homeBody != null) {
            boolean strip = tabStrip.getVisibility() == View.VISIBLE;
            int pt = strip ? dp(52) : dp(44);
            int pb = strip ? dp(30) : dp(44);
            if (homeBody.getPaddingTop() != pt || homeBody.getPaddingBottom() != pb) {
                homeBody.setPadding(dp(180), pt, dp(180), pb);
            }
        }
    }

    private void hideBarSoon() {
        ui.removeCallbacks(autoHideBar);
        ui.postDelayed(() -> { if (!topbar.hasFocus()) hideBar(); }, 2500);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWeb(final WebView v) {
        WebSettings s = v.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUserAgentString(uaString());
        if (Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        }
        v.setBackgroundColor(getResources().getColor(R.color.web_bg));
        v.setVerticalScrollBarEnabled(false);
        v.setHorizontalScrollBarEnabled(false);
        v.setOverScrollMode(View.OVER_SCROLL_NEVER);
        v.setFocusable(true);
        v.setFocusableInTouchMode(false);
        CookieManager.getInstance().setAcceptCookie(true);
        // Apple 登录是 icloud.com 里嵌 idmsa.apple.com 的 iframe，会话 cookie 属于第三方，必须放行。
        CookieManager.getInstance().setAcceptThirdPartyCookies(v, true);

        v.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView w, String url) {
                return routeInApp(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r) {
                applyUaForUrl(w, r.getUrl().toString());
                return routeInApp(r.getUrl().toString());
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView w, WebResourceRequest r) {
                if (prefs.adBlock() && AdBlock.blocked(r.getUrl().toString())) {
                    return new WebResourceResponse("text/plain", "utf-8", 403, "Blocked", null,
                            new ByteArrayInputStream(new byte[0]));
                }
                WebResourceResponse pj = patchAppleJs(r.getUrl().toString());
                if (pj != null) return pj;
                return null;
            }

            @Override
            public void onPageStarted(WebView w, String url, Bitmap favicon) {
                applyUaForUrl(w, url);
                injectApplePolyfill(w, url);
            }

            @Override
            public void onPageFinished(WebView w, String url) {
                if (w == web) {
                    String cur = w.getUrl();
                    if (cur != null && !cur.isEmpty()) addr.setText(cur);
                    updateStar();
                }
                Tab owner = tabOf(w);
                if (owner != null && url != null && !url.startsWith("about:")
                        && !"about:blank".equals(owner.title)) {
                    owner.url = url;
                    prefs.addHistory(owner.title, url);
                }
                buildTabStrip();
            }

            @Override
            public void onReceivedError(WebView w, int code, String desc, String failingUrl) {
                if (w != web) { showToast("加载失败：" + desc); return; }
                showToast("加载失败：" + desc);
                // 系统错误页是黑字透明底，压在我们 #0B0F14 的背景上几乎看不见（实测一片黑）。
                // 换成自己的错误页：深底浅字 + 一句人话 + 重试按钮。
                w.loadDataWithBaseURL(failingUrl, errorPage(desc, failingUrl), "text/html", "utf-8", null);
            }

            /**
             * TLS 握手失败（证书过期、SNI 被 reset、中间设备插一脚）时，WebView 的默认行为是
             * 直接取消这次加载 —— 不调 onReceivedError，也不重绘，页面就静静停在上一页，
             * 而地址栏早被 loadUrl() 写成新地址了。实测「地址栏是 baidu.com、画面还是 B 站」就是这个。
             * 这里接管：走自家错误页，让用户至少知道没打开。
             */
            @Override
            public void onReceivedSslError(WebView w, android.webkit.SslErrorHandler handler,
                                           SslError err) {
                handler.cancel();
                if (w != web) { showToast("证书有问题，页面没打开"); return; }
                String u = err == null ? null : err.getUrl();
                int primary = err == null ? -1 : err.getPrimaryError();
                String desc = "SSL_ERROR " + primary
                        + (primary == SslError.SSL_EXPIRED ? " 证书过期"
                          : primary == SslError.SSL_IDMISMATCH ? " 证书域名不符"
                          : primary == SslError.SSL_UNTRUSTED ? " 证书不受信任"
                          : primary == SslError.SSL_DATE_INVALID ? " 证书日期无效"
                          : primary == SslError.SSL_NOTYETVALID ? " 证书还没生效"
                          : primary == SslError.SSL_INVALID ? " 证书无效" : "");
                showToast("证书有问题，页面没打开");
                w.loadDataWithBaseURL(u, errorPage(desc, u), "text/html", "utf-8", null);
            }
        });

        v.setWebChromeClient(new WebChromeClient() {            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
                if (m != null) Log.i("CurioConsole", m.message() + " @" + m.lineNumber() + " " + m.sourceId());
                return false;
            }

            @Override
            public void onReceivedTitle(WebView w, String title) {
                Tab owner = tabOf(w);
                if (owner != null && title != null && !title.isEmpty()) {
                    owner.title = title;
                    if (w == web) buildTabStrip();
                }
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (fullView != null) { callback.onCustomViewHidden(); return; }
                fullView = view;
                fullCallback = callback;
                fullHost.removeAllViews();
                fullHost.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                fullHost.setVisibility(View.VISIBLE);
                applyImmersive(true);
                hideBar();
            }

            @Override
            public void onHideCustomView() {
                if (fullView == null) return;
                fullHost.removeAllViews();
                fullHost.setVisibility(View.GONE);
                fullView = null;
                if (fullCallback != null) fullCallback.onCustomViewHidden();
                fullCallback = null;
                applyImmersive(false);
            }
        });

        v.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String ua, String cd, String mime, long len) {
                download(url, cd, mime);
            }
        });
    }

    private Tab tabOf(WebView w) {
        for (Tab t : tabs) if (t.view == w) return t;
        return null;
    }

    /** 自己的错误页。系统那句 "Webpage not available" 是深色字配透明底，在电视上等于黑屏。 */
    private String errorPage(String desc, String url) {
        String safeUrl = url == null ? "" : url.replace("&", "&amp;").replace("<", "&lt;");
        String safeDesc = desc == null ? "" : desc.replace("&", "&amp;").replace("<", "&lt;");
        String hint;
        if (safeDesc.contains("RESET") || safeDesc.contains("REFUSED")
                || safeDesc.contains("CLOSED") || safeDesc.contains("EMPTY_RESPONSE")) {
            hint = "连不上。要是这个站在墙外，先开 VPN 再试。";
        } else if (safeDesc.contains("NAME_NOT_RESOLVED") || safeDesc.contains("Unknown host")) {
            hint = "域名没解析出来。检查一下网址拼写，或者换个 DNS / 开 VPN。";
        } else if (safeDesc.contains("TIMED_OUT") || safeDesc.contains("Timeout")) {
            hint = "超时了。网络慢或者对方不回，过会儿再试。";
        } else if (safeDesc.contains("SSL_ERROR")) {
            hint = "证书没通过校验，浏览器主动掐了这次连接。换个地址试试，或者开 VPN。";
        } else if (safeDesc.contains("INTERNET_DISCONNECTED")) {
            hint = "这台电视现在没联网。";
        } else {
            hint = "页面没打开。可以返回上一页，或者等一下再试。";
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<style>"
                + "html,body{margin:0;height:100%;background:" + hex(R.color.web_bg) + ";"
                + "color:" + hex(R.color.text) + ";"
                + "font-family:-apple-system,'Noto Sans CJK SC','Microsoft YaHei',sans-serif;}"
                + "body{display:flex;flex-direction:column;justify-content:center;"
                + "padding:0 8vw;box-sizing:border-box;}"
                + ".k{font-size:15vw;line-height:1;color:" + hex(R.color.mark) + ";margin-bottom:4vh;}"
                + "h1{font-size:4.4vw;font-weight:600;margin:0 0 2.2vh;color:" + hex(R.color.text) + ";}"
                + "p{font-size:2.6vw;line-height:1.7;margin:0 0 1.6vh;color:" + hex(R.color.text_dim) + ";}"
                + ".u{font-size:2.1vw;color:" + hex(R.color.text_mute) + ";word-break:break-all;"
                + "margin-bottom:3.4vh;}"
                + ".b{display:inline-block;padding:1.6vh 3.4vw;border:1px solid " + hex(R.color.stroke) + ";"
                + "border-radius:10px;color:" + hex(R.color.mark) + ";font-size:2.6vw;"
                + "text-decoration:none;}"
                + "</style></head><body>"
                + "<div class=\"k\">:(</div>"
                + "<h1>这个页面没打开</h1>"
                + "<p>" + hint + "</p>"
                + "<p>技术原因：" + safeDesc + "</p>"
                + "<div class=\"u\">" + safeUrl + "</div>"
                + "<div><a class=\"b\" href=\"" + (url == null ? "about:blank" : safeUrl) + "\">重试</a></div>"
                + "</body></html>";
    }

    private String uaString() {
        switch (prefs.uaMode()) {
            case Prefs.UA_DESKTOP: return UA_DESKTOP;
            case Prefs.UA_TV:      return UA_TV;
            default:               return UA_MOBILE;
        }
    }

    /** 系统 WebView 内核的 Chromium 主版本号。读的是系统默认 UA，不受我们 setUserAgentString 影响。 */
    private int webviewMajor() {
        if (webMajor < 0) {
            int m = 0;
            try {
                String ua = WebSettings.getDefaultUserAgent(this);
                int i = ua.indexOf("Chrome/");
                if (i >= 0) {
                    int j = i + 7, k = j;
                    while (k < ua.length() && Character.isDigit(ua.charAt(k))) k++;
                    if (k > j) m = Integer.parseInt(ua.substring(j, k));
                }
            } catch (Exception ignored) { }
            webMajor = m;
        }
        return webMajor;
    }

    /** 是否为 iCloud / Apple 账户相关域名（登录 iframe 在 idmsa.apple.com / appleid.apple.com）。 */
    private static boolean isAppleWeb(String url) {
        if (url == null) return false;
        try {
            String h = Uri.parse(url).getHost();
            if (h == null) return false;
            h = h.toLowerCase(Locale.US);
            return h.equals("icloud.com") || h.endsWith(".icloud.com")
                    || h.equals("icloud.com.cn") || h.endsWith(".icloud.com.cn")
                    || h.equals("apple.com") || h.endsWith(".apple.com")
                    || h.equals("apple.com.cn") || h.endsWith(".apple.com.cn");
        } catch (Exception e) {
            return false;
        }
    }

    /** 该地址应使用的 UA：Apple 站点强制桌面形态（内核老则 Safari，新则桌面 Chrome），其余按用户选的模式。 */
    private String uaForUrl(String url) {
        if (isAppleWeb(url)) {
            return webviewMajor() >= 109 ? UA_DESKTOP : UA_SAFARI;
        }
        return uaString();
    }

    private void applyUaForUrl(WebView v, String url) {
        if (v == null) return;
        try {
            String want = uaForUrl(url);
            if (!want.equals(v.getSettings().getUserAgentString())) {
                v.getSettings().setUserAgentString(want);
                if (isAppleWeb(url)) {
                    Log.i("CurioUa", "host=" + Uri.parse(url).getHost() + " webviewMajor="
                            + webviewMajor() + " ua=" + (UA_SAFARI.equals(want) ? "Safari" : "ChromeDesktop"));
                }
            }
        } catch (Exception ignored) { }
    }

    /**
     * 老 WebView（< 85，实测电视是 83）跑不了 iCloud 的启动检查，文档一开始加载就补接口。
     * 同一页面内后续跳转/重定向会再次触发 onPageStarted，重复执行无害（已存在就跳过）。
     */
    private void injectApplePolyfill(WebView v, String url) {
        if (v == null || !isAppleWeb(url)) return;
        v.evaluateJavascript(APPLE_POLYFILL, new android.webkit.ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                Log.i("CurioPoly", "evaluated -> " + value);
            }
        });
    }

    private static final java.util.regex.Pattern POLY_ASSIGN = java.util.regex.Pattern.compile(
            "([A-Za-z_$][A-Za-z0-9_$]*(?:\\[[^\\]\\[]+\\])*)\\?\\?=(new Map)([;,])");

    /**
     * Apple 登录 iframe（idmsa/idmsa 的 module-assets）里用到了 ??= 逻辑赋值（Chrome 85 才有）。
     * 电视 WebView 83 解析到 "Unexpected token '='" 就整包拒执行，登录框只剩转圈。
     * 只对老内核的 appleauth 脚本做最小改写：a ??= new Map -> (a ?? (a = new Map))。
     * 改写失败或原样返回就交回 WebView 自己加载，不影响正常网络路径。
     */
    private WebResourceResponse patchAppleJs(String url) {
        if (url == null || webviewMajor() >= 85) return null;
        try {
            Uri u = Uri.parse(url);
            String h = u.getHost();
            String path = u.getPath();
            if (h == null || path == null) return null;
            h = h.toLowerCase(Locale.US);
            if (!(h.equals("apple.com") || h.endsWith(".apple.com")
                    || h.equals("cdn-apple.com") || h.endsWith(".cdn-apple.com"))) return null;
            if (!path.contains("/appleauth/") || !path.endsWith(".js")) return null;
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", UA_SAFARI);
            c.setRequestProperty("Accept", "*/*");
            c.setRequestProperty("Accept-Encoding", "identity");
            int code = c.getResponseCode();
            if (code != 200) { c.disconnect(); return null; }
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 8 * 1024 * 1024) { in.close(); c.disconnect(); return null; }
                bo.write(buf, 0, n);
            }
            in.close();
            c.disconnect();
            String orig = new String(bo.toByteArray(), "UTF-8");
            if (orig.indexOf("??=") < 0) return null;
            java.util.regex.Matcher m = POLY_ASSIGN.matcher(orig);
            if (!m.find()) { Log.i("CurioPatch", "unmatched ??= " + path); return null; }
            String fixed = m.replaceAll("($1??($1=$2))$3");
            if (fixed.indexOf("??=") >= 0) { Log.i("CurioPatch", "leftover ??= " + path); return null; }
            Log.i("CurioPatch", "rewrote " + path + " len=" + orig.length());
            return new WebResourceResponse("application/javascript", "utf-8", 200, "OK", null,
                    new ByteArrayInputStream(fixed.getBytes("UTF-8")));
        } catch (Throwable t) {
            Log.i("CurioPatch", "fail " + url + " " + t);
            return null;
        }
    }

    private boolean routeInApp(String url) {
        if (url == null) return false;
        if (url.startsWith("http://") || url.startsWith("https://")) {
            setHomeVisible(false);
            return false;
        }
        // 外部协议（market / mailto / intent）交给系统
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            showToast("无法打开该链接");
        }
        return true;
    }

    // =====================================================================
    //  首页
    // =====================================================================
    private void buildQuickTiles() {
        quickGrid.removeAllViews();
        quickGrid.setColumnCount(4);
        List<String[]> sites = prefs.quickSites();
        int avail = getResources().getDisplayMetrics().widthPixels - dp(152) - dp(16);
        int w = avail / 4;
        for (String[] site : sites) {
            TextView t = new TextView(this);
            t.setText(site[0]);
            t.setTextColor(getResources().getColorStateList(R.color.site_text));
            t.setTextSize(14f);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setBackgroundResource(R.drawable.bg_site);
            t.setFocusable(true);
            t.setFocusableInTouchMode(true);   // 触屏模式后方向键也要能落到站点格
            t.setClickable(true);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = w - dp(8);
            lp.height = dp(52);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1);
            t.setLayoutParams(lp);
            final String url = site[1];
            final String label = site[0];
            t.setOnClickListener(v -> loadUrl(url));
            t.setOnLongClickListener(v -> { removeQuickSite(label); return true; });
            quickGrid.addView(t);
        }
        homeSites.setVisibility(sites.isEmpty() ? View.GONE : View.VISIBLE);
        homeHint.setText(sites.isEmpty()
                ? "按 MENU 打开工具栏：添加站点、VPN、主题"
                : "长按站点可删，按 MENU 再加新的");
    }

    /**
     * 菜单里的「添加站点」。搜索框里有字就把它加进站点；
     * 没字就把键盘叫出来先输地址。默认一个站点都不预置。
     */
    private void addSite() {
        menuScroll.setVisibility(View.GONE);
        String q = homeInput.getText().toString().trim();
        if (q.isEmpty()) {
            homeInput.requestFocus();
            showKeyboard(homeInput, "输入网址，再按一次「添加站点」");
            showToast("先输网址，再按 MENU → 添加站点");
            return;
        }
        String url = normalize(q);
        String title = q;
        if (url.startsWith("http")) {
            try {
                String h = Uri.parse(url).getHost();
                if (h != null && !h.isEmpty()) title = h.startsWith("www.") ? h.substring(4) : h;
            } catch (Throwable ignored) { }
        }
        if (title.length() > 12) title = title.substring(0, 12);
        List<String[]> rows = new ArrayList<>(prefs.quickSites());
        for (String[] r : rows) {
            if (r[1].equals(url)) {
                homeInput.setText("");
                showToast("这个站已经在下面了");
                return;
            }
        }
        rows.add(new String[]{title, url});
        if (rows.size() > 16) rows.remove(0);
        prefs.quickSites(rows);
        homeInput.setText("");
        buildQuickTiles();
        showToast("已加入 " + title);
    }

    private void removeQuickSite(String label) {
        List<String[]> rows = new ArrayList<>(prefs.quickSites());
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i)[0].equals(label)) {
                rows.remove(i);
                prefs.quickSites(rows);
                buildQuickTiles();
                showToast("已移除 " + label);
                return;
            }
        }
    }

    private void setHomeVisible(boolean visible) {
        pageVisible = !visible;
        home.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) {
            hideKeyboard();
            buildTabStrip();
            applyCursorVisible();
        } else {
            buildTabStrip();
            applyCursorVisible();
        }
        updateTiles();
    }

    private void updateTiles() {
        applyProxy();
        menuEngine.setText("切换到 " + ENGINE_NAME[(prefs.engine() + 1) % ENGINE_NAME.length]);
        menuUa.setText("网页模式：" + uaName());
        menuCursor.setText("光标：" + (cursorOn ? "开" : "关"));
        menuAdBlock.setText("广告拦截：" + (prefs.adBlock() ? "开" : "关"));
        menuTheme.setText("主题：" + (prefs.darkTheme() ? "深色" : "浅色"));
        menuNight.setText("夜间护眼：" + (prefs.nightShift() ? "开" : "关"));
        menuBright.setText("亮度：" + prefs.brightness() + "%");
        if (CurioVpnService.isRunning() && CurioVpnService.fellBack()) {
            vpnState.setText("节点没连上，已切到本机直连 —— 国外站点仍可能打不开");
        } else if (CurioVpnService.isRunning()) {
            vpnState.setText("已连接 · " + CurioVpnService.nodeName());
        } else {
            vpnState.setText("未连接 · 点下方按钮建立隧道");
        }
        vpnToggle.setText(CurioVpnService.isRunning() ? "断开" : "连接");
        vpnToggle.setTextColor(getResources().getColor(
                CurioVpnService.isRunning() && CurioVpnService.fellBack()
                        ? R.color.warn : R.color.text));
        vpnSplit.setText("国内直连分流：" + (prefs.splitTunnel() ? "开" : "关"));
        boolean updNew = updInfo != null && updInfo.isNewerThan(curVersionCode());
        menuUpdate.setText(updNew ? "有新版本 " + updInfo.versionName : "检查更新");
        updateStar();
    }

    private String uaName() {
        switch (prefs.uaMode()) {
            case Prefs.UA_DESKTOP: return "桌面";
            case Prefs.UA_TV:      return "电视";
            default:               return "手机";
        }
    }

    /**
     * 隧道开着就把 WebView 的出站指向内置核心的本地 HTTP 代理，关了立刻清掉。
     * 用的是 androidx.webkit 的 ProxyController —— android.net.Proxy 那套隐藏 API
     * 在应用进程里改不了系统代理，只有 WebView 自己的代理覆盖才生效。
     */
    private void applyProxy() {
        try {
            // 光看 isRunning 不够：核心进程被系统杀掉后隧道还在，10809 却已经没人听，
            // 这时把 WebView 指过去就是「VPN 一开，什么网站都打不开」。
            // 本机中继（含节点不通后的降级）不经过 Xray 出站：继续保持代理覆盖会把
            // 浏览器送进一个解析不了任何域名的本地 HTTP 代理，表现就是全站超时/重置。
            // 这种模式清掉覆盖，让 WebView 走系统网络栈（与没开 VPN 时一样直连）。
            boolean on = CurioVpnService.isRunning() && XrayCore.alive()
                    && !CurioVpnService.isRelay();
            if (on == proxyApplied) return;
            proxyApplied = on;
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return;
            java.util.concurrent.Executor ex = new java.util.concurrent.Executor() {
                public void execute(Runnable r) { ui.post(r); }
            };
            Runnable done = new Runnable() { public void run() { } };
            if (!on) {
                ProxyController.getInstance().clearProxyOverride(ex, done);
                return;
            }
            ProxyConfig cfg = new ProxyConfig.Builder()
                    .addProxyRule("127.0.0.1:" + XrayCore.HTTP_PORT)
                    .addBypassRule("127.0.0.1")
                    .addBypassRule("localhost")
                    .build();
            ProxyController.getInstance().setProxyOverride(cfg, ex, done);
        } catch (Throwable ignored) { }
    }

    private void updateStar() {
        String u = web == null ? null : web.getUrl();
        boolean starred = prefs.isBookmarked(u);
        btnStar.setText(starred ? "★" : "☆");
        btnStar.setTextColor(getResources().getColor(starred ? R.color.mark : R.color.text));
    }

    // =====================================================================
    //  地址 / 搜索
    // =====================================================================
    private void go() {
        // 清单地址这一支：改完直接存进 Prefs 并按新地址重查，不跳网页
        if (kbTarget != null && kbTarget == updUrlEdit) {
            String u = updUrlEdit.getText().toString().trim();
            hideKeyboard();
            prefs.updateUrl(u);
            refreshUpdUrlLabel();
            updInfo = null;
            updApk = null;
            startCheck();
            showToast(u.isEmpty() ? "已恢复默认清单地址" : "清单地址已更新");
            return;
        }
        // 订阅框这一支：填的可能是订阅地址，也可能是直接粘进来的分享链接
        if (kbTarget != null && kbTarget == vpnSubEdit) {
            String raw = vpnSubEdit.getText().toString().trim();
            hideKeyboard();
            takeSubscription(raw);
            return;
        }
        EditText src = kbTarget != null ? kbTarget : (pageVisible ? addr : homeInput);
        String raw = src.getText().toString();
        String q = raw == null ? "" : raw.trim();
        if (q.isEmpty()) { showToast("先输入点东西"); return; }
        hideKeyboard();
        hideIme();
        loadUrl(normalize(q));
    }

    /** 清单地址就显示在面板上，点一下就能改。 */
    private void editUpdateUrl() {
        String cur = Updater.manifestUrl(this);
        updUrlEdit.setText(cur);
        updUrlEdit.setSelection(0, cur.length());
        showKeyboard(updUrlEdit);
        updNotes.setText("改清单地址\n\n"
                + "留空 = 恢复默认（GitHub 上的那份）。\n"
                + "也可以填自己的地址，静态 JSON 就行：\n"
                + "http://192.168.1.10:8000/update.json\n"
                + "https://gitee.com/you/curio/raw/master/update.json\n\n"
                + "打完字按「完成并前往」保存，会立刻按新地址重查。");
    }

    private void refreshUpdUrlLabel() {
        String u = Updater.manifestUrl(this);
        String shown = u.isEmpty() ? "（未设置）" : u;
        updUrlBtn.setText("清单地址：" + shown + "\n点这里可修改");
    }

    private String normalize(String q) {
        if (q.startsWith("http://") || q.startsWith("https://")) return q;
        if (q.startsWith("about:") || q.startsWith("file:")) return q;
        boolean looksHost = q.contains(".") && !q.contains(" ");
        if (looksHost) return "https://" + q;
        return ENGINE_URL[prefs.engine()] + Uri.encode(q);
    }

    private void loadUrl(String url) {
        setHomeVisible(false);
        applyUaForUrl(web, url);
        web.loadUrl(url);
        addr.setText(url);
        showBar();
        resetCursorHome();
        showToast("正在打开…");
    }

    // =====================================================================
    //  工具条
    // =====================================================================
    private void wireTopbar() {
        btnBack.setOnClickListener(v -> goBack());
        btnFwd.setOnClickListener(v -> { if (web.canGoForward()) web.goForward(); });
        btnReload.setOnClickListener(v -> web.reload());
        btnHome.setOnClickListener(v -> { setHomeVisible(true); hideBar(); });
        btnVpn.setOnClickListener(v -> openVpnPanel());
        btnMenu.setOnClickListener(v -> toggleMenu());
        btnStar.setOnClickListener(v -> {
            String u = web.getUrl();
            if (u == null || u.isEmpty()) { showToast("当前没有页面"); return; }
            if (prefs.isBookmarked(u)) {
                prefs.removeBookmark(u);
                showToast("已取消收藏");
            } else {
                Tab t = current();
                prefs.addBookmark(t.title, u);
                showToast("已收藏：" + t.title);
            }
            updateStar();
        });
        btnDown.setOnClickListener(v -> openSheet(2));
        addr.setOnClickListener(v -> showKeyboard(addr));
    }

    private void goBack() {
        if (keyboardOpen) { hideKeyboard(); hideIme(); return; }
        if (fullView != null) {
            if (fullCallback != null) fullCallback.onCustomViewHidden();
            fullHost.removeAllViews();
            fullHost.setVisibility(View.GONE);
            fullView = null; fullCallback = null; applyImmersive(false);
            return;
        }
        if (menuScroll.getVisibility() == View.VISIBLE) {
            menuScroll.setVisibility(View.GONE);
            applyCursorVisible();
            return;
        }
        if (sheetPanel.getVisibility() == View.VISIBLE) { closeSheet(); return; }
        if (updPanel.getVisibility() == View.VISIBLE) { closeUpdPanel(); return; }
        if (vpnPanel.getVisibility() == View.VISIBLE) { closeVpnPanel(); return; }
        if (topbar.getVisibility() == View.VISIBLE) { hideBar(); return; }
        if (pageVisible && web.canGoBack()) { web.goBack(); return; }
        if (pageVisible) { setHomeVisible(true); hideBar(); return; }
        closeAll();
        finish();
    }

    private void closeAll() {
        menuScroll.setVisibility(View.GONE);
        vpnPanel.setVisibility(View.GONE);
        sheetPanel.setVisibility(View.GONE);
        updPanel.setVisibility(View.GONE);
        SubServer.stop();
        hidePhoneUrl();
        hideBar();
    }

    private void showBar() {
        topbar.setVisibility(View.VISIBLE);
        menuScroll.setVisibility(View.GONE);
        vpnPanel.setVisibility(View.GONE);
        sheetPanel.setVisibility(View.GONE);
        buildTabStrip();
        ui.removeCallbacks(autoHideBar);
        ui.postDelayed(autoHideBar, 6000);
        updateStar();
    }

    private void hideBar() {
        ui.removeCallbacks(autoHideBar);
        topbar.setVisibility(View.GONE);
        buildTabStrip();
        applyCursorVisible();
    }
    private void toggleMenu() {
        if (menuScroll.getVisibility() == View.VISIBLE) {
            menuScroll.setVisibility(View.GONE);
        } else {
            hideKeyboard();
            menuScroll.setVisibility(View.VISIBLE);
            menuPanel.setVisibility(View.VISIBLE);
            vpnPanel.setVisibility(View.GONE);
            sheetPanel.setVisibility(View.GONE);
            updPanel.setVisibility(View.GONE);
            updateTiles();
            menuPanel.requestFocus();
        }
        applyCursorVisible();
    }

    private void wireMenu() {
        menuAddSite.setOnClickListener(v -> addSite());
        menuVpn.setOnClickListener(v -> {
            menuScroll.setVisibility(View.GONE);
            openVpnPanel();
        });
        menuEngine.setOnClickListener(v -> {
            prefs.engine((prefs.engine() + 1) % ENGINE_NAME.length);
            updateTiles();
            showToast("搜索默认 " + ENGINE_NAME[prefs.engine()]);
        });
        menuUa.setOnClickListener(v -> cycleUa());
        menuCursor.setOnClickListener(v -> cycleCursor());
        menuAdBlock.setOnClickListener(v -> {
            prefs.adBlock(!prefs.adBlock());
            updateTiles();
            web.reload();
            showToast(prefs.adBlock() ? "广告拦截已开启" : "广告拦截已关闭");
        });
        menuTheme.setOnClickListener(v -> toggleTheme());
        menuNight.setOnClickListener(v -> {
            prefs.nightShift(!prefs.nightShift());
            applyNight();
            updateTiles();
        });
        menuBright.setOnClickListener(v -> cycleBrightness());
        menuLibrary.setOnClickListener(v -> openSheet(0));
        menuDownloads.setOnClickListener(v -> openSheet(2));
        menuFullscreen.setOnClickListener(v -> {
            menuScroll.setVisibility(View.GONE);
            applyImmersive(!immersive);
            showToast(immersive ? "已进入全屏，返回键退出" : "已退出全屏");
        });
        menuClear.setOnClickListener(v -> {
            web.clearHistory();
            web.clearCache(true);
            web.clearFormData();
            prefs.clearHistory();
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
            showToast("浏览数据已清空");
        });
        menuAbout.setOnClickListener(v -> {
            menuScroll.setVisibility(View.GONE);
            showToast("方向键移光标 · 确定键点击 · 长按确定呼菜单 · 音量键翻页 · 菜单键显地址栏 · 长按标签片关闭标签");
        });

    }
    private void cycleUa() {
        int m = (prefs.uaMode() + 1) % 3;
        prefs.uaMode(m);
        applyUA();
        updateTiles();
        showToast("网页模式：" + uaName());
    }

    private void cycleBrightness() {
        int b = prefs.brightness();
        b = b <= 40 ? 100 : b - 20;
        prefs.brightness(b);
        applyBrightness();
        updateTiles();
    }

    /**
     * 深色 / 浅色切换。资源是 values/（黑）与 values-notnight/（白）两套，
     * AppCompatDelegate 改的是全局夜间模式；Activity 的 configChanges 带 uiMode，
     * 系统不会自己重建，所以这里手动 recreate()。当前页地址先记下来，重建后原地回去。
     */
    private void toggleTheme() {
        boolean dark = !prefs.darkTheme();
        prefs.darkTheme(dark);
        String keep = web == null ? null : web.getUrl();
        if (keep != null && !keep.startsWith("about:")) pendingUrl = keep;
        AppCompatDelegate.setDefaultNightMode(
                dark ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO);
        recreate();
    }

    private void applyBrightness() {        WindowManager.LayoutParams lp = getWindow().getAttributes();
        int b = prefs.brightness();
        lp.screenBrightness = b >= 100 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : b / 100f;
        getWindow().setAttributes(lp);
    }

    private void applyNight() {
        nightFilter.setVisibility(prefs.nightShift() ? View.VISIBLE : View.GONE);
    }

    private void applyImmersive(boolean on) {
        immersive = on;
        // 无论在不在全屏播放，系统栏一律隐藏：电视上多一条状态栏很脏，
        // 而且遥控器没有下拉手势，收起来也回不来。
        View d = getWindow().getDecorView();
        d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersive(immersive);
    }

    private void applyUA() {
        for (Tab t : tabs) {
            applyUaForUrl(t.view, t.view.getUrl());
            t.view.reload();
        }
    }

    // =====================================================================
    //  书签 / 历史 / 下载
    // =====================================================================
    private void wireSheet() {
        tabBookmark.setOnClickListener(v -> { sheetMode = 0; buildSheet(); });
        tabHistory.setOnClickListener(v -> { sheetMode = 1; buildSheet(); });
        tabDownload.setOnClickListener(v -> { sheetMode = 2; buildSheet(); });
        sheetFoot.setOnClickListener(v -> {
            if (sheetMode == 1) {
                prefs.clearHistory();
                buildSheet();
                showToast("历史已清空");
            } else if (sheetMode == 0) {
                for (String[] r : prefs.bookmarks()) prefs.removeBookmark(r[1]);
                buildSheet();
                showToast("书签已清空");
            } else {
                closeSheet();
            }
        });
    }

    private void openSheet(int mode) {
        sheetMode = mode;
        hideKeyboard();
        hideBar();
        menuScroll.setVisibility(View.GONE);
        vpnPanel.setVisibility(View.GONE);
        sheetPanel.setVisibility(View.VISIBLE);
        buildSheet();
        tabBookmark.requestFocus();
    }

    private void closeSheet() {
        sheetPanel.setVisibility(View.GONE);
        applyCursorVisible();
    }

    private void buildSheet() {
        sheetTitle.setText(sheetMode == 0 ? "书签" : sheetMode == 1 ? "历史" : "下载");
        tabBookmark.setBackgroundResource(sheetMode == 0 ? R.drawable.bg_field_focus : R.drawable.bg_btn);
        tabHistory.setBackgroundResource(sheetMode == 1 ? R.drawable.bg_field_focus : R.drawable.bg_btn);
        tabDownload.setBackgroundResource(sheetMode == 2 ? R.drawable.bg_field_focus : R.drawable.bg_btn);
        sheetFoot.setText(sheetMode == 0 ? "清空书签" : sheetMode == 1 ? "清空历史" : "关闭");
        sheetList.removeAllViews();

        if (sheetMode == 2) { buildDownloadList(); return; }

        List<String[]> rows = sheetMode == 0 ? prefs.bookmarks() : prefs.history();
        if (rows.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(sheetMode == 0
                    ? "还没有书签。工具条上的 ☆ 可以收藏当前页面。"
                    : "还没有历史记录。");
            empty.setTextColor(getResources().getColor(R.color.text_mute));
            empty.setTextSize(13f);
            empty.setPadding(dp(6), dp(18), dp(6), dp(18));
            sheetList.addView(empty);
            return;
        }
        for (String[] r : rows) {
            TextView row = new TextView(this);
            String title = r[0];
            if (title.length() > 40) title = title.substring(0, 40) + "…";
            String host = r[1];
            try {
                String h = Uri.parse(r[1]).getHost();
                if (h != null) host = h;
            } catch (Exception ignored) { }
            row.setText(title + "\n" + host);
            row.setTextColor(getResources().getColor(R.color.text));
            row.setTextSize(14f);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(8), dp(14), dp(8));
            row.setBackgroundResource(R.drawable.bg_btn);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(64));
            lp.setMargins(0, 0, 0, dp(8));
            row.setLayoutParams(lp);
            row.setFocusable(true);
            row.setClickable(true);
            final String url = r[1];
            row.setOnClickListener(v -> { closeSheet(); loadUrl(url); });
            row.setOnLongClickListener(v -> {
                if (sheetMode == 0) {
                    prefs.removeBookmark(url);
                    buildSheet();
                    showToast("已删除书签");
                } else {
                    homeInput.setText(url);
                    closeSheet();
                    showToast("已填入搜索框");
                }
                return true;
            });
            sheetList.addView(row);
        }
    }

    private void buildDownloadList() {
        DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) return;
        Cursor c = null;
        try {
            c = dm.query(new DownloadManager.Query().setFilterByStatus(
                    DownloadManager.STATUS_RUNNING | DownloadManager.STATUS_SUCCESSFUL
                            | DownloadManager.STATUS_PENDING | DownloadManager.STATUS_PAUSED
                            | DownloadManager.STATUS_FAILED));
            int n = 0;
            while (c != null && c.moveToNext() && n < 40) {
                String title = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE));
                int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                long done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                long total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                String label;
                if (status == DownloadManager.STATUS_SUCCESSFUL) label = "已完成";
                else if (status == DownloadManager.STATUS_FAILED) label = "失败";
                else if (status == DownloadManager.STATUS_PAUSED) label = "已暂停";
                else if (total > 0) label = (done * 100 / total) + "%";
                else label = "下载中";

                TextView row = new TextView(this);
                row.setText((title == null ? "文件" : title) + " · " + label);
                row.setTextColor(getResources().getColor(R.color.text));
                row.setTextSize(14f);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(8), dp(14), dp(8));
                row.setBackgroundResource(R.drawable.bg_btn);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
                lp.setMargins(0, 0, 0, dp(8));
                row.setLayoutParams(lp);
                sheetList.addView(row);
                n++;
            }
            if (n == 0) {
                TextView empty = new TextView(this);
                empty.setText("还没有下载。网页里的下载链接会自动交给系统下载器。");
                empty.setTextColor(getResources().getColor(R.color.text_mute));
                empty.setTextSize(13f);
                empty.setPadding(dp(6), dp(18), dp(6), dp(18));
                sheetList.addView(empty);
            }
        } catch (Exception e) {
            TextView err = new TextView(this);
            err.setText("读取下载列表失败：" + e.getMessage());
            err.setTextColor(getResources().getColor(R.color.warn));
            err.setTextSize(13f);
            sheetList.addView(err);
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) { }
        }
    }

    private void download(String url, String cd, String mime) {
        try {
            String name = "curio-" + System.currentTimeMillis();
            if (cd != null) {
                int i = cd.indexOf("filename=");
                if (i >= 0) {
                    name = cd.substring(i + 9).replace("\"", "").trim();
                    if (name.isEmpty()) name = "curio-" + System.currentTimeMillis();
                }
            }
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            r.setMimeType(mime);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) dm.enqueue(r);
            showToast("开始下载：" + name);
        } catch (Exception e) {
            showToast("下载失败：" + e.getMessage());
        }
    }

    // =====================================================================
    //  语音
    // =====================================================================
    private void startVoice() {
        try {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
            i.putExtra(RecognizerIntent.EXTRA_PROMPT, "说出要搜索的内容");
            startActivityForResult(i, REQ_VOICE);
        } catch (Exception e) {
            showToast("这台设备没有语音识别服务");
        }
    }

    // =====================================================================
    //  VPN
    // =====================================================================
    private void buildNodeList() {
        nodeList.removeAllViews();
        final List<Node> nodes = new ArrayList<>(Node.catalog());
        String selected = prefs.node();
        for (Node n : nodes) {
            TextView row = new TextView(this);
            row.setText(n.where() + "\n" + n.label);
            row.setTextColor(getResources().getColor(R.color.text));
            row.setTextSize(14f);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(10), dp(16), dp(10));
            row.setBackgroundResource(n.id.equals(selected)
                    ? R.drawable.bg_field_focus : R.drawable.bg_field);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(62));
            lp.setMargins(0, dp(4), 0, dp(4));
            row.setLayoutParams(lp);
            row.setFocusable(true);
            row.setClickable(true);
            row.setOnClickListener(v -> pickNode(n));
            if (n.custom) {
                // 自己加的节点：长按删掉
                row.setOnLongClickListener(v -> {
                    removeCustom(n);
                    return true;
                });
            }
            row.setTag(n.id);
            nodeList.addView(row);
        }
    }

    private void pickNode(Node n) {
        prefs.node(n.id);
        showToast("已选 " + n.where());
        buildNodeList();
        if (CurioVpnService.isRunning()) {
            startVpn(n.id);   // 换节点 = 重连
        }
        updateTiles();
    }

    private void openVpnPanel() {
        hideKeyboard();
        hideBar();
        vpnPanel.setVisibility(View.VISIBLE);
        menuScroll.setVisibility(View.GONE);
        sheetPanel.setVisibility(View.GONE);
        buildNodeList();
        refreshVpnCount();
        updateTiles();
        pointer.show(false);
        vpnToggle.requestFocus();
    }

    private void closeVpnPanel() {
        vpnPanel.setVisibility(View.GONE);
        SubServer.stop();
        hidePhoneUrl();
        applyCursorVisible();
        updateTiles();
    }

    private void wireVpnPanel() {
        vpnToggle.setOnClickListener(v -> {
            if (CurioVpnService.isRunning()) {
                stopVpn();
            } else {
                requestVpn();
            }
        });
        vpnSplit.setOnClickListener(v -> {
            prefs.splitTunnel(!prefs.splitTunnel());
            updateTiles();
            if (CurioVpnService.isRunning()) startVpn(prefs.nodeOrFirst());
            showToast(prefs.splitTunnel() ? "国内直连已开启" : "全部流量走节点");
        });
        vpnSub.setOnClickListener(v -> editSubscription());
        vpnPaste.setOnClickListener(v -> pasteFromClipboard());
        vpnPhone.setOnClickListener(v -> togglePhoneAdd());
    }

    // =====================================================================
    //  手机添加节点（常驻局域网页，直到再点一次关掉）
    // =====================================================================
    /**
     * 「手机添加」：在局域网开一个页面，手机上能看当前节点、能加、能删。
     * 跟「订阅链接」里那个一次性表单不同，这个一直开着，直到再点一次按钮。
     */
    private void togglePhoneAdd() {
        if (SubServer.isPersistent()) {
            SubServer.stop();
            hidePhoneUrl();
            vpnPhone.setText("手机添加");
            showToast("手机添加已关闭");
            return;
        }
        int p = SubServer.startPersistent(new SubServer.Host() {
            @Override
            public void onLinks(String raw) {
                // 这个回调在 HTTP 线程上。订阅要拉取，就在这里同步拉完再交给主线程，
                // 否则页面回执里的节点数永远显示旧值（拉取还没回来就回执了）。
                final String s = raw == null ? "" : raw.trim();
                if (s.isEmpty()) return;
                List<String> links;
                if (s.startsWith("http://") || s.startsWith("https://")) {
                    prefs.subUrl(s);
                    try {
                        links = Node.fetch(s, "CurioTV/1.0");
                    } catch (Throwable e) {
                        links = new ArrayList<>();
                        final String err = Updater.describe(e);
                        runOnUiBlocking(() -> showToast("订阅拉取失败：" + err));
                    }
                } else {
                    links = Node.splitLinks(s);
                    if (links.isEmpty()) links = Node.splitLinks(Node.b64(s));
                }
                final List<String> got = links;
                runOnUiBlocking(() -> {
                    if (got.isEmpty()) showToast("没认出可用节点");
                    else mergeLinksQuiet(got);
                });
            }

            @Override
            public List<Node> nodes() {
                return Node.custom();
            }

            @Override
            public void onDelete(String uri) {
                // 这个回调在 HTTP 线程上，等主线程删完再返回，好让页面上的数字是对的
                final java.util.concurrent.CountDownLatch done =
                        new java.util.concurrent.CountDownLatch(1);
                ui.post(() -> {
                    try { deleteByUri(uri); } finally { done.countDown(); }
                });
                try { done.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS); }
                catch (Throwable ignored) { }
            }
        });
        if (p <= 0) {
            showToast("端口都被占了，关掉别的应用再试");
            return;
        }
        String url = SubServer.url();
        vpnPhoneUrl.setText("手机打开 " + url + "  ·  加完按 BACK");
        vpnPhoneUrl.setVisibility(View.VISIBLE);
        vpnPhone.setText("关掉");
        showToast("手机浏览器打开 " + url);
        Log.i("CurioSub", "phone add on " + url);
    }

    /** 从 HTTP 线程发一个任务到主线程并等它跑完；页面回执里的数字才对得上。 */
    private void runOnUiBlocking(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) { r.run(); return; }
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        ui.post(() -> { try { r.run(); } finally { done.countDown(); } });
        try { done.await(3, java.util.concurrent.TimeUnit.SECONDS); }
        catch (Throwable ignored) { }
    }

    private void hidePhoneUrl() {
        if (vpnPhoneUrl != null) vpnPhoneUrl.setVisibility(View.GONE);
        if (vpnPhone != null) vpnPhone.setText("手机添加");
    }

    /** 手机上提交的链接：跟 takeSubscription 一样，但不弹 toast、不改键盘提示。 */
    private void takeSubscriptionQuiet(String raw) {
        final String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return;
        if (s.startsWith("http://") || s.startsWith("https://")) {
            prefs.subUrl(s);
            new Thread(() -> {
                List<String> links = null;
                String err = null;
                try {
                    links = Node.fetch(s, "CurioTV/1.0");
                } catch (Throwable e) {
                    err = Updater.describe(e);
                }
                final List<String> got = links;
                final String e2 = err;
                ui.post(() -> {
                    if (got == null) {
                        showToast("订阅拉取失败：" + e2);
                        return;
                    }
                    if (got.isEmpty()) {
                        showToast("订阅里没有可用节点");
                        return;
                    }
                    mergeLinksQuiet(got);
                });
            }, "curio-phone-fetch").start();
            return;
        }
        List<String> links = Node.splitLinks(s);
        if (links.isEmpty()) links = Node.splitLinks(Node.b64(s));
        if (links.isEmpty()) {
            showToast("没认出链接，要 vless:// 或 http(s) 订阅");
            return;
        }
        mergeLinksQuiet(links);
    }

    private void mergeLinksQuiet(List<String> links) {
        mergeLinks(links);
        refreshVpnCount();
        if (SubServer.isPersistent()) {
            vpnPhoneUrl.setText("手机打开 " + SubServer.url() + "  ·  加完按 BACK");
            vpnPhoneUrl.setVisibility(View.VISIBLE);
        }
    }

    /** 手机上点「删除」：按原始链接找到那个节点删掉。 */
    private void deleteByUri(String uri) {
        for (Node n : Node.custom()) {
            if (n.uri != null && n.uri.equals(uri)) {
                removeCustom(n);
                return;
            }
        }
    }

    // =====================================================================
    //  订阅 / 自加节点
    // =====================================================================
    /**
     * 「粘贴节点」：先去剪贴板找，找到直接导入；
     * 剪贴板空着（电视上很常见）就退回键盘手输。
     */
    private void pasteFromClipboard() {
        String text = null;
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                android.content.ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence cs = clip.getItemAt(0).coerceToText(this);
                    if (cs != null) text = cs.toString();
                }
            }
        } catch (Throwable e) {
            Log.w("CurioSub", "clipboard: " + e.getMessage());
        }
        if (text == null || text.trim().isEmpty()) {
            // 剪贴板是空的：退回键盘，让用户自己填
            editSubscription();
            showToast("剪贴板里没有内容，可以手动填");
            return;
        }
        takeSubscription(text);
    }

    /**
     * 打开键盘让用户填订阅地址，或者直接粘一条 vless:// 链接。
     * 同时在局域网开一个一次性表单页——电视上打字太痛苦，手机填才实际。
     */
    private void editSubscription() {
        String cur = prefs.subUrl();
        vpnSubEdit.setText(cur);
        vpnSubEdit.setSelection(0, cur.length());

        int mine = Node.custom().size();
        // 手机模式开着的话就别抢它的端口，复用同一个页面
        int p = SubServer.isRunning() ? SubServer.port()
                : SubServer.start(raw -> ui.post(() -> {
                    hideKeyboard();
                    takeSubscription(raw);
                }));

        // 键盘顶上的提示：这是用户真正看得到的那一行（面板说明被键盘挡住了）
        String hint = p > 0
                ? "手机填：浏览器打开 " + SubServer.lanIp() + ":" + p
                + " ｜ 或直接在这里打订阅地址 / 粘一条 vless:// 、trojan:// 、ss:// 链接"
                : "在这里打订阅地址 / 粘一条 vless:// 、trojan:// 、ss:// 链接";
        if (mine > 0) hint += " ｜ 已加 " + mine + " 个自己的节点";
        showKeyboard(vpnSubEdit, hint);

        vpnCount.setTextColor(getResources().getColor(R.color.mark));
        vpnCount.setText("在键盘上填，或用手机打开上面那个地址"
                + (mine > 0 ? "\n当前已加 " + mine + " 个自己的节点（列表里长按可删）" : ""));
    }

    /**
     * 收下用户填的东西：http(s) 当订阅去拉，其余当分享链接直接解析。
     * 拉订阅要联网，放后台线程，回来再刷列表。
     */
    private void takeSubscription(String raw) {
        final String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            showToast("没填东西");
            return;
        }
        if (s.startsWith("http://") || s.startsWith("https://")) {
            prefs.subUrl(s);
            vpnCount.setText("正在拉取订阅…");
            new Thread(() -> {
                List<String> links = null;
                String err = null;
                try {
                    links = Node.fetch(s, "CurioTV/1.16");
                } catch (Throwable e) {
                    err = Updater.describe(e);
                }
                final List<String> got = links;
                final String e2 = err;
                ui.post(() -> onSubFetched(s, got, e2));
            }, "curio-sub-fetch").start();
            return;
        }
        // 直接粘链接：一行一条也认
        List<String> links = Node.splitLinks(s);
        if (links.isEmpty()) {
            // 可能是一整包 base64 的节点列表
            links = Node.splitLinks(Node.b64(s));
        }
        if (links.isEmpty()) {
            showToast("没认出链接，要 vless:// 或 http(s) 订阅");
            return;
        }
        mergeLinks(links);
    }

    private void onSubFetched(String url, List<String> links, String err) {
        if (links == null) {
            vpnCount.setText("订阅拉取失败：" + err);
            showToast("订阅拉取失败：" + err);
            return;
        }
        if (links.isEmpty()) {
            vpnCount.setText("订阅里没有可用节点");
            showToast("订阅里没有可用节点");
            return;
        }
        mergeLinks(links);
        showToast("订阅导入 " + Node.custom().size() + " 个节点");
    }

    /** 把新链接并进已有列表（按链接去重），存盘、重解析、刷界面。 */
    private void mergeLinks(List<String> links) {
        List<String> all = prefs.subLinkList();
        int before = all.size();
        for (String l : links) {
            if (l != null && !l.trim().isEmpty() && !all.contains(l.trim())) all.add(l.trim());
        }
        StringBuilder sb = new StringBuilder();
        for (String l : all) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(l);
        }
        prefs.subLinks(sb.toString());
        Node.loadCustom(all);

        int added = all.size() - before;
        int total = Node.custom().size();
        vpnCount.setText("自己加了 " + total + " 个"
                + (added > 0 ? "（本次 +" + added + "）" : "（已在列表里）"));
        vpnCount.setTextColor(getResources().getColor(R.color.mark));
        buildNodeList();
        showToast(added > 0 ? "已加入 " + added + " 个节点" : "这些节点已经在列表里了");
    }

    private void refreshVpnCount() {
        int mine = Node.custom().size();
        if (mine > 0) {
            vpnCount.setText("自己的 " + mine + " 个节点（长按可删）");
            vpnCount.setTextColor(getResources().getColor(R.color.mark));
        } else {
            vpnCount.setText("还没有节点，点上面的「订阅链接」或「粘贴节点」加一个");
            vpnCount.setTextColor(getResources().getColor(R.color.text_mute));
        }
    }

    /** 长按自己的节点 = 删掉它。 */
    private void removeCustom(Node n) {
        List<String> all = prefs.subLinkList();
        all.remove(n.uri);
        StringBuilder sb = new StringBuilder();
        for (String l : all) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(l);
        }
        prefs.subLinks(sb.toString());
        Node.loadCustom(all);
        boolean wasCurrent = n.id.equals(prefs.node());
        if (wasCurrent) prefs.node(Node.base().get(0).id);        // 正连着的节点被删了：隧道里跑的已经是它，留着只会让人以为还在用新节点。
        if (wasCurrent && CurioVpnService.isRunning()) stopVpn();
        refreshVpnCount();
        buildNodeList();
        updateTiles();
        showToast("已删除 " + n.name);
    }


    private void requestVpn() {
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            startActivityForResult(prep, REQ_VPN);
        } else {
            startVpn(prefs.nodeOrFirst());
        }
    }

    /** 轮询代号：每次「连接 / 断开」都换代，旧的一串 postDelayed 看到代号变了就自己闭嘴。 */
    private int vpnWatchSeq = 0;

    private void startVpn(String nodeId) {
        Intent i = new Intent(this, CurioVpnService.class);
        i.setAction(CurioVpnService.ACTION_START);
        i.putExtra("node", nodeId);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
        showToast("正在自检节点…");
        // 自检要连外网，十几秒才出结果 —— 只 updateTiles 一次的话面板会一直停在
        // 「未连接」，等用户再点一下才发现连上了（或者降级了）。这里轮询到有结果为止。
        watchVpnStart(++vpnWatchSeq, 0, false);
    }

    /**
     * 轮询建隧道进度。
     *
     * @param seq          本次连接的代号，换代即作废
     * @param tick         第几次轮询
     * @param sawConnecting 之前是否真的见过「正在连接」—— 冷启动时服务还没收到 Intent，
     *                     状态停留在上一次的「已断开」，不能据此误判成「失败」
     */
    private void watchVpnStart(int seq, int tick, boolean sawConnecting) {
        ui.postDelayed(() -> {
            if (seq != vpnWatchSeq) return;
            updateTiles();
            boolean running = CurioVpnService.isRunning();
            boolean connecting = CurioVpnService.isConnecting();
            // 已连上；或者服务真的动过（见过「正在连接」/ 现在就是）并且已经出了结果；
            // 或者给了 3 次轮询（约 3.6 秒）还完全没有动静；或者总时长到了上限
            boolean settled = running
                    || (!connecting && (sawConnecting || tick >= 3))
                    || tick >= 40;
            if (!settled) {
                watchVpnStart(seq, tick + 1, sawConnecting || connecting);
                return;
            }
            if (running) {
                showToast(CurioVpnService.fellBack()
                        ? "节点没连上，已切到本机直连"
                        : "隧道已启动：" + CurioVpnService.nodeName());
            } else {
                showToast("没能建立隧道");
            }
        }, tick == 0 ? 600 : 1500);
    }

    private void stopVpn() {
        vpnWatchSeq++;          // 还在排队的轮询全部作废，免得断开后又弹「隧道已启动」
        Intent i = new Intent(this, CurioVpnService.class);
        i.setAction(CurioVpnService.ACTION_STOP);
        startService(i);
        ui.postDelayed(() -> {
            updateTiles();
            showToast("隧道已断开");
        }, 500);
    }

    // =====================================================================
    //  在线更新
    // =====================================================================
    /** 已查到的新版本；空 = 没有可更新的。 */
    private Updater.Info updInfo;
    /** 已经下到本地的安装包。 */
    private java.io.File updApk;
    private boolean updBusy = false;
    private boolean updAutoRan = false;

    private void wireUpdate() {
        menuUpdate.setOnClickListener(v -> {
            menuScroll.setVisibility(View.GONE);
            openUpdPanel();
        });
        updClose.setOnClickListener(v -> closeUpdPanel());
        updLocal.setOnClickListener(v -> pickLocalApk());
        updUrlBtn.setOnClickListener(v -> editUpdateUrl());
        updAction.setOnClickListener(v -> {
            if (updBusy) { showToast("正在忙，稍等"); return; }
            if (updApk != null && updApk.exists()) {
                // 已经下好了，直接进安装
                doInstall(updApk);
                return;
            }
            if (updInfo != null && updInfo.isNewerThan(curVersionCode())) {
                startDownload();
            } else {
                startCheck();
            }
        });
    }

    // ------------------------------------------------------------------
    //  本地安装：从 U 盘 / 下载目录挑一个 apk 装
    // ------------------------------------------------------------------
    private void pickLocalApk() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES,
                    new String[]{"application/vnd.android.package-archive", "application/octet-stream"});
            startActivityForResult(i, REQ_PICK_APK);
        } catch (Throwable e) {
            // 有的老电视没有 SAF 文档选择器，退回普通 GET_CONTENT
            try {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQ_PICK_APK);
            } catch (Throwable e2) {
                updState.setText("这台电视没有文件选择器，用 U 盘装吧");
                updNotes.setText("把 apk 拷到 U 盘根目录，在电视的文件管理 / 媒体中心里直接点开安装。");
            }
        }
    }

    /** 把外部挑中的 apk 复制到应用自己的 updates 目录，再交给系统安装器。 */
    private void installFromUri(Uri uri) {
        updState.setText("正在读取安装包…");
        updAction.setText("读取中…");
        ui.post(() -> new Thread(() -> {
            java.io.File dst = null;
            String err = null;
            try {
                String name = "local.apk";
                try (android.database.Cursor c = getContentResolver()
                        .query(uri, null, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                        if (idx >= 0) {
                            String s = c.getString(idx);
                            if (s != null && s.toLowerCase().endsWith(".apk")) name = s;
                        }
                    }
                }
                java.io.File dir = getExternalFilesDir("updates");
                if (dir == null) dir = getFilesDir();
                if (!dir.exists()) dir.mkdirs();
                dst = new java.io.File(dir, name);
                try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                     java.io.FileOutputStream out = new java.io.FileOutputStream(dst, false)) {
                    if (in == null) throw new java.io.IOException("读不到这个文件");
                    byte[] b = new byte[65536];
                    int n;
                    long total = 0;
                    while ((n = in.read(b)) > 0) {
                        out.write(b, 0, n);
                        total += n;
                        if (total > 200L * 1024 * 1024) throw new java.io.IOException("文件太大，不像安装包");
                    }
                    out.flush();
                }
                if (dst.length() < 1024 * 1024) throw new java.io.IOException("文件太小，不是安装包");
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            final java.io.File f = dst;
            final String e2 = err;
            ui.post(() -> {
                if (e2 != null) {
                    updState.setText("读取出错：" + e2);
                    updAction.setText("检查更新");
                    wireUpdate();
                    return;
                }
                updApk = f;
                updState.setText("已选用本地包（" + fmtSize(f.length()) + "）");
                updNotes.setText("来源：" + uri + "\n点下面交给系统安装器。");
                updAction.setText("立即安装");
                updateTiles();
                doInstall(f);
            });
        }, "curio-local-apk").start());
    }

    private int curVersionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Throwable e) {
            return 0;
        }
    }

    private String curVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable e) {
            return "?";
        }
    }

    private void openUpdPanel() {
        hideKeyboard();
        hideBar();
        updPanel.setVisibility(View.VISIBLE);
        vpnPanel.setVisibility(View.GONE);
        menuScroll.setVisibility(View.GONE);
        sheetPanel.setVisibility(View.GONE);
        pointer.show(false);
        updState.setText("当前版本 " + curVersionName() + "（" + curVersionCode() + "）");
        updAbi.setText("本机架构：" + Updater.primaryAbi(this)
                + " · 安装包：" + (updInfo != null ? Updater.abiLabelFor(this, updInfo) : "待检测"));
        updNotes.setText("");
        updAction.setText("检查更新");
        updApk = null;
        updInfo = null;
        refreshUpdUrlLabel();
        updAction.requestFocus();
        applyCursorVisible();
        startCheck();
    }

    private void closeUpdPanel() {
        updPanel.setVisibility(View.GONE);
        applyCursorVisible();
        updateTiles();
    }

    private void startCheck() {
        if (updBusy) return;
        updBusy = true;
        updAction.setText("检查中…");
        updState.setText("正在连接更新服务器…");
        updNotes.setText("清单地址：\n" + Updater.manifestUrl(this));
        Updater.check(this, (info, err) -> ui.post(() -> {
            updBusy = false;
            prefs.updateCheckedAt(System.currentTimeMillis());
            if (err != null) {
                updState.setText("检查失败：" + err);
                updNotes.setText("清单地址：\n" + Updater.manifestUrl(this)
                        + "\n\n网络通不通？可以在浏览器里先打开这个地址试试。"
                        + "\n（清单地址可在 Prefs 的 updateUrl 里改，不用重编译）");
                updAction.setText("重试");
                return;
            }
            updInfo = info;
            String via = "";
            if (info.fromUrl != null && !info.fromUrl.isEmpty()) {
                String mirror = Updater.jsdelivrMirror(Updater.manifestUrl(this));
                via = "\n（清单来自 " + (mirror != null && mirror.equals(info.fromUrl) ? "jsDelivr 镜像" : "主地址") + "）";
            }
            if (!info.isNewerThan(curVersionCode())) {
                updState.setText("已是最新版本（" + curVersionName() + "）");
                updNotes.setText((info.notes == null || info.notes.isEmpty()
                        ? "服务器上也是 " + info.versionName + "。"
                        : "服务器版本 " + info.versionName + "：\n" + info.notes) + via);
                updAction.setText("重新检查");
                updAbi.setText("本机架构：" + Updater.primaryAbi(this)
                        + " · 将下载：" + Updater.abiLabelFor(this, info));
                updateTiles();
                return;
            }
            updState.setText("发现新版本 " + info.versionName + "（" + info.versionCode + "）");
            long sz = info.sizeFor(this);
            String size = sz > 0 ? (" · " + fmtSize(sz)) : "";
            updAbi.setText("本机架构：" + Updater.primaryAbi(this)
                    + " · 将下载：" + Updater.abiLabelFor(this, info) + size);
            updNotes.setText((info.notes == null || info.notes.isEmpty() ? "（这次更新没写说明）" : info.notes) + via);
            updAction.setText("下载并安装");
            updateTiles();
        }));
    }

    private void startDownload() {
        if (updInfo == null) return;
        updBusy = true;
        updAction.setText("下载中 0%");
        updState.setText("正在下载 " + updInfo.versionName + "…");
        Updater.download(this, updInfo,
                (pct, done, total) -> ui.post(() -> {
                    if (!updBusy) return;
                    updAction.setText("下载中 " + pct + "%");
                    updState.setText("正在下载 " + updInfo.versionName
                            + " · " + fmtSize(done) + " / " + fmtSize(total));
                }),
                (file, err) -> ui.post(() -> {
                    updBusy = false;
                    if (err != null) {
                        updState.setText("下载失败：" + err);
                        updAction.setText("重试");
                        return;
                    }
                    updApk = file;
                    updState.setText("已下载完成（" + fmtSize(file.length()) + "），点下面安装");
                    updAction.setText("立即安装");
                    doInstall(file);
                }));
    }

    private void doInstall(java.io.File apk) {
        if (!Updater.canInstall(this)) {
            updState.setText("需要先允许本应用安装其他应用");
            updNotes.setText("系统会跳到「安装未知来源应用」设置页，"
                    + "找到 Curio TV 打开开关，然后返回这里再点一次「立即安装」。\n"
                    + "电视上如果找不到这个开关，有的机型在「设置 → 安全 → 未知来源」里。");
            updAction.setText("去开启权限");
            updAction.setOnClickListener(v -> {
                if (Updater.canInstall(this)) {
                    updAction.setText("立即安装");
                    wireUpdate();
                    doInstall(apk);
                } else {
                    Updater.openInstallPermission(this);
                    showToast("开好开关后按返回键回来");
                }
            });
            return;
        }
        String err = Updater.install(this, apk);
        if (err != null) {
            updState.setText("安装失败：" + err);
            updAction.setText("重试安装");
        } else {
            updState.setText("已交给系统安装器，按提示确认即可");
        }
    }

    private static String fmtSize(long b) {
        if (b <= 0) return "0 B";
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format("%.0f KB", b / 1024.0);
        return String.format("%.1f MB", b / 1048576.0);
    }

    /** 启动后自动静默检查一次，有新版本就在首页 tile 上标出来。 */
    private void autoCheckOnce() {
        if (updAutoRan) return;
        updAutoRan = true;
        Updater.check(this, (info, err) -> ui.post(() -> {
            if (err != null || info == null) return;
            prefs.updateCheckedAt(System.currentTimeMillis());
            if (info.isNewerThan(curVersionCode()) && info.versionCode != prefs.updateSkip()) {
                updInfo = info;
                updateTiles();
                showToast("有新版本 " + info.versionName + "，首页「软件更新」可升级");
            }
        }));
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_VPN) {
            if (res == Activity.RESULT_OK) startVpn(prefs.nodeOrFirst());
            else showToast("未授权，隧道无法建立");
            return;
        }
        if (req == REQ_PICK_APK) {
            if (res == Activity.RESULT_OK && data != null && data.getData() != null) {
                installFromUri(data.getData());
            } else {
                updState.setText("没选文件");
            }
            return;
        }
        if (req == REQ_VOICE && res == Activity.RESULT_OK && data != null) {
            ArrayList<String> words = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (words != null && !words.isEmpty()) {
                String q = words.get(0);
                homeInput.setText(q);
                loadUrl(normalize(q));
            }
        }
    }

    // =====================================================================
    //  屏幕键盘
    // =====================================================================
    private static final String[] KB_ROWS = {
            "1234567890",
            "qwertyuiop",
            "asdfghjkl",
            "zxcvbnm.-/:",
            "@_?=&%#"
    };

    private void buildKeyboard() {
        kbGrid.removeAllViews();
        for (String rowChars : KB_ROWS) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            for (int i = 0; i < rowChars.length(); i++) {
                final String ch = String.valueOf(rowChars.charAt(i));
                TextView k = new TextView(this);
                k.setText(ch);
                k.setTextColor(getResources().getColor(R.color.text));
                k.setTextSize(17f);
                k.setGravity(Gravity.CENTER);
                k.setBackgroundResource(R.drawable.bg_btn);
                k.setFocusable(true);
                k.setClickable(true);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1f);
                lp.setMargins(dp(3), dp(3), dp(3), dp(3));
                k.setLayoutParams(lp);
                k.setOnClickListener(v -> typeChar(ch));
                row.addView(k);
            }
            kbGrid.addView(row);
        }

        // 空格 / 退格 / 清空
        LinearLayout extra = new LinearLayout(this);
        extra.setOrientation(LinearLayout.HORIZONTAL);
        extra.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        String[] extras = {"空格", "退格", "清空"};
        for (String label : extras) {
            TextView k = new TextView(this);
            k.setText(label);
            k.setTextColor(getResources().getColor(R.color.text));
            k.setTextSize(15f);
            k.setGravity(Gravity.CENTER);
            k.setBackgroundResource(R.drawable.bg_btn);
            k.setFocusable(true);
            k.setClickable(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1f);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            k.setLayoutParams(lp);
            k.setOnClickListener(v -> {
                if ("空格".equals(label)) typeChar(" ");
                else if ("退格".equals(label)) backspace();
                else if (kbTarget != null) { kbTarget.setText(""); refreshEcho(); refreshSuggestions(); }
            });
            extra.addView(k);
        }
        kbGrid.addView(extra);

        kbDone.setOnClickListener(v -> go());
        kbClose.setOnClickListener(v -> hideKeyboard());
    }

    private void showKeyboard(EditText target) {
        showKeyboard(target, null);
    }

    /**
     * @param hint 非空时在键盘顶上显示一行提示（订阅框用来说「手机打开这个地址就能填」）。
     *             面板里的说明文字会被键盘挡住，所以提示得挪到键盘自己身上。
     */
    /** 统一入口：走系统输入法。hint 非空时用 toast 提示一句。 */
    private void showKeyboard(EditText target, String hint) {
        if (target == null) return;
        hideKeyboard();
        kbTarget = target;              // go() 靠它判断这次回车是「开网页」还是「存清单/存订阅」
        pointer.show(false);
        if (hint != null && !hint.isEmpty()) showToast(hint);
        showIme(target);
    }

    /**
     * 键盘顶上那行回显。键盘一弹出就把首页搜索框整个盖住（实测 keyboard 顶边 256、
     * homeInput 底边 411），自己打的字完全看不见，所以得在键盘自己身上再显示一遍。
     */
    private void refreshEcho() {
        if (kbEcho == null) return;
        String s = kbTarget == null ? "" : kbTarget.getText().toString();
        if (s.isEmpty()) {
            kbEcho.setText("…");
        } else {
            kbEcho.setText(s);
        }
    }

    /** 弹系统输入法。隐形输入位（订阅框/清单地址）在屏幕外 1dp，得先让它可聚焦再强弹一次。 */
    private void showIme(EditText t) {
        if (t == null) return;
        try {
            t.setFocusable(true);
            t.setFocusableInTouchMode(true);
            t.requestFocus();
            keyboardOpen = true;        // 光标让位给输入法
            int n = t.getText() == null ? 0 : t.getText().length();
            t.setSelection(n);
            InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (im == null) return;
            // 隐形框高度只有 1dp，SHOW_IMPLICIT 有时被系统判成「没必要弹」，补一次强制。
            im.showSoftInput(t, InputMethodManager.SHOW_FORCED);
            t.postDelayed(() -> {
                try { im.showSoftInput(t, InputMethodManager.SHOW_FORCED); } catch (Throwable ignored) { }
            }, 120);
        } catch (Throwable ignored) { }
    }

    /** 收系统输入法。 */
    private void hideIme() {
        try {
            InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            View f = getCurrentFocus();
            if (im != null && f != null) im.hideSoftInputFromWindow(f.getWindowToken(), 0);
        } catch (Throwable ignored) { }
        keyboardOpen = false;
        applyCursorVisible();
    }

    private void hideKeyboard() {
        keyboardOpen = false;
        if (keyboard != null) keyboard.setVisibility(View.GONE);
        kbTarget = null;
        if (suggStrip != null) suggStrip.setVisibility(View.GONE);
        SubServer.stopIfTransient();     // 键盘收起：一次性表单页失效，手机模式不动
        applyCursorVisible();
    }

    /** 键盘上方的候选条：从历史和书签里按前缀匹配。 */
    private void refreshSuggestions() {
        if (suggRow == null || suggStrip == null) return;
        suggRow.removeAllViews();
        String q = kbTarget == null ? "" : kbTarget.getText().toString().trim().toLowerCase();
        if (q.isEmpty()) { suggStrip.setVisibility(View.GONE); return; }
        List<String[]> pool = new ArrayList<>();
        pool.addAll(prefs.bookmarks());
        pool.addAll(prefs.history());
        int n = 0;
        for (String[] r : pool) {
            String t = r[0].toLowerCase();
            String u = r[1].toLowerCase();
            if (!t.contains(q) && !u.contains(q)) continue;
            TextView chip = new TextView(this);
            String label = r[0].length() > 16 ? r[0].substring(0, 16) + "…" : r[0];
            chip.setText(label);
            chip.setTextColor(getResources().getColor(R.color.text));
            chip.setTextSize(13f);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(14), 0, dp(14), 0);
            chip.setBackgroundResource(R.drawable.bg_btn);
            chip.setFocusable(true);
            chip.setClickable(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
            lp.setMargins(0, dp(2), dp(6), dp(2));
            chip.setLayoutParams(lp);
            final String url = r[1];
            chip.setOnClickListener(v -> {
                if (kbTarget != null) kbTarget.setText(url);
                refreshEcho();
                refreshSuggestions();
            });
            suggRow.addView(chip);
            if (++n >= 10) break;
        }
        suggStrip.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
    }

    private void typeChar(String ch) {
        EditText t = kbTarget;
        if (t == null) return;
        int s = Math.max(0, t.getSelectionStart());
        int e = Math.max(s, t.getSelectionEnd());
        String cur = t.getText().toString();
        StringBuilder sb = new StringBuilder(cur);
        sb.replace(s, e, ch);
        t.setText(sb.toString());
        t.setSelection(s + ch.length());
        refreshEcho();
        refreshSuggestions();
    }

    private void backspace() {
        EditText t = kbTarget;
        if (t == null) return;
        String cur = t.getText().toString();
        if (cur.isEmpty()) return;
        int s = Math.max(0, t.getSelectionStart());
        int e = Math.max(s, t.getSelectionEnd());
        if (s == e) {
            if (s == 0) return;
            t.setText(cur.substring(0, s - 1) + cur.substring(s));
            t.setSelection(s - 1);
        } else {
            t.setText(cur.substring(0, s) + cur.substring(e));
            t.setSelection(s);
        }
        refreshEcho();
        refreshSuggestions();
    }

    // =====================================================================
    //  光标
    // =====================================================================
    private void applyCursorVisible() {
        // 首页也要有光标：遥控器当鼠标是全局行为，不是只有网页里才给。
        boolean want = cursorOn && !keyboardOpen && !overlayOpen();
        pointer.show(want);
        if (want) {
            if (!cursorSane()) {
                cursorHome();          // 只改坐标，不再回调本方法（防递归爆栈）
            }
            pointer.moveTo(px, py);
        }
    }

    private int screenW() {
        int w = getWindow().getDecorView().getWidth();
        if (w <= 0) w = getResources().getDisplayMetrics().widthPixels;
        return w > 0 ? w : 1920;
    }

    private int screenH() {
        int h = getWindow().getDecorView().getHeight();
        if (h <= 0) h = getResources().getDisplayMetrics().heightPixels;
        return h > 0 ? h : 1080;
    }

    private boolean cursorSane() {
        int w = screenW(), h = screenH();
        return px >= 0 && px <= w && py >= 0 && py <= h;
    }

    /** 只把坐标挪到屏幕正中，不触发任何回调。 */
    private void cursorHome() {
        px = screenW() * 0.5f;
        py = screenH() * 0.5f;
    }

    private void resetCursorHome() {
        cursorHome();
        pointer.moveTo(px, py);
        pointer.show(cursorOn && !keyboardOpen && !overlayOpen());
    }

    private void moveCursor(int dx, int dy, int repeat) {
        int w = screenW();
        int h = screenH();
        // 步长按 dp 算，1080p 电视上大约 36px 一步，三米外也跟得上手；
        // 长按方向键会加速到 4 倍。
        float step = Math.max(30f, dp(24) + Math.min(repeat, 12) * dp(2));
        float nx = Math.max(2f, Math.min(w - 4f, px + dx * step));
        float ny = Math.max(2f, Math.min(h - 4f, py + dy * step));
        px = nx;
        py = ny;
        pointer.moveTo(px, py);
        // 首页是个长列表：光标顶到上下边缘时顺手把页面滚起来，
        // 不然遥控器得先挪半天才能看到下面的设置区。
        if (!pageVisible && home.getVisibility() == View.VISIBLE) {
            int edgeTop = (int) (h * 0.22f);
            int edgeBottom = (int) (h * 0.80f);
            if (py < edgeTop) home.smoothScrollBy(0, -Math.round(step * 2));
            else if (py > edgeBottom) home.smoothScrollBy(0, Math.round(step * 2));
        }
    }

    /** 在光标位置合成一次真实的点击，页面与 UI 控件都能收到。 */
    private void clickAtCursor() {
        long now = android.os.SystemClock.uptimeMillis();
        float x = px, y = py;
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(now, now + 30, MotionEvent.ACTION_UP, x, y, 0);
        down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        root.dispatchTouchEvent(down);
        root.dispatchTouchEvent(up);
        down.recycle();
        up.recycle();
    }

    // =====================================================================
    //  按键
    // =====================================================================
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int kc = e.getKeyCode();
        int action = e.getAction();
        int repeat = e.getRepeatCount();

        if (kc != KeyEvent.KEYCODE_BACK) userMoved = true;

        // 菜单键：呼出/收起工具条
        if (kc == KeyEvent.KEYCODE_MENU) {
            if (action == KeyEvent.ACTION_UP) toggleMenu();
            return true;
        }

        // 返回键
        if (kc == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_UP) goBack();
            return true;
        }

        // 手柄按键：A 当确定键、B 当返回、START 呼出工具条，L1/R1 翻页
        switch (kc) {
            case KeyEvent.KEYCODE_BUTTON_A:
                // 转成一次确定键走同一条路径（长按呼出工具条的逻辑也一致）
                if (action == KeyEvent.ACTION_DOWN) {
                    if (!centerHeld) {
                        centerHeld = true;
                        pressStartedOnHome = !pageVisible;
                        pressUrl = web == null ? null : web.getUrl();
                        clickAtCursor();
                        ui.postDelayed(centerLongPress, 600);
                    }
                } else {
                    ui.removeCallbacks(centerLongPress);
                    centerHeld = false;
                    centerLongFired = false;
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_B:
                if (action == KeyEvent.ACTION_UP) goBack();
                return true;
            case KeyEvent.KEYCODE_BUTTON_START:
                if (action == KeyEvent.ACTION_UP) {
                    if (pageVisible) {
                        if (topbar.getVisibility() == View.VISIBLE) hideBar();
                        else { showBar(); addr.requestFocus(); }
                    } else {
                        toggleMenu();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_L1:
                if (action == KeyEvent.ACTION_DOWN) { pageByPad(-1); return true; }
                return true;
            case KeyEvent.KEYCODE_BUTTON_R1:
                if (action == KeyEvent.ACTION_DOWN) { pageByPad(1); return true; }
                return true;
            case KeyEvent.KEYCODE_BUTTON_X:
                if (action == KeyEvent.ACTION_UP) { cycleCursor(); return true; }
                return true;
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (action == KeyEvent.ACTION_UP) { setHomeVisible(true); hideBar(); return true; }
                return true;
        }

        // 一次确定键只算一次操作：按住不放产生的后续 repeat 全部吞掉，
        // 免得面板刚被点开、下一个 repeat 又去按面板里的按钮。
        if (swallowCenter
                && (kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER)) {
            if (action == KeyEvent.ACTION_UP) {
                ui.removeCallbacks(centerLongPress);
                centerHeld = false;
                centerLongFired = false;
                swallowCenter = false;
            }
            return true;
        }

        // 键盘打开时，方向键走正常焦点导航，让格子里能选字
        if (keyboardOpen) {
            return super.dispatchKeyEvent(e);
        }

        // 面板展开时方向键交给系统做焦点导航
        if (overlayOpen()) {
            return super.dispatchKeyEvent(e);
        }

        // 音量键 / 频道键 = 翻页（遥控器上最顺手的两个键）
        if (action == KeyEvent.ACTION_DOWN) {
            switch (kc) {
                case KeyEvent.KEYCODE_VOLUME_DOWN:
                case KeyEvent.KEYCODE_CHANNEL_DOWN:
                    if (pageVisible) web.pageDown(repeat > 0);
                    else home.smoothScrollBy(0, dp(140));
                    return true;
                case KeyEvent.KEYCODE_VOLUME_UP:
                case KeyEvent.KEYCODE_CHANNEL_UP:
                    if (pageVisible) web.pageUp(repeat > 0);
                    else home.smoothScrollBy(0, -dp(140));
                    return true;
            }
        }

        // 光标模式：方向键推光标，确定键按下即点、按住 600ms 呼出工具条。
        // 首页同样生效 —— 遥控器当鼠标是全局能力，首页的快捷格也用光标点。
        if (cursorOn) {
            if (action == KeyEvent.ACTION_DOWN) {
                switch (kc) {
                    case KeyEvent.KEYCODE_DPAD_UP:    moveCursor(0, -1, repeat); return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:  moveCursor(0, 1, repeat);  return true;
                    case KeyEvent.KEYCODE_DPAD_LEFT:  moveCursor(-1, 0, repeat); return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT: moveCursor(1, 0, repeat);  return true;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                        // 两条长按路径：有的遥控器只发 repeat>=1（不发 repeat=0），
                        // 有的压根不发 repeat，只能靠 600ms 计时器。
                        if (repeat >= 1) {
                            // 首页与面板里没有「长按呼出地址栏」这回事，直接吞掉，
                            // 否则按得稍久一点就会莫名其妙弹出网址框。
                            if (centerLongFired || !pageVisible || pressStartedOnHome
                                    || overlayOpen()) {
                                swallowCenter = true;
                                return true;
                            }
                            centerLongFired = true;
                            swallowCenter = true;
                            ui.removeCallbacks(centerLongPress);
                            showCursorMenu();
                            return true;
                        }
                        if (!centerHeld) {
                            centerHeld = true;
                            // 这一按已经开始处理，按住的后续 repeat 一律吞掉，
                            // 免得刚打开的面板被同一次按键又按一下（点 VPN 自动连上的元凶）。
                            swallowCenter = true;
                            pressStartedOnHome = !pageVisible;
                            pressUrl = web == null ? null : web.getUrl();
                            clickAtCursor();
                            ui.postDelayed(centerLongPress, 600);
                        }
                        return true;
                    case KeyEvent.KEYCODE_PAGE_UP:
                        web.pageUp(false); return true;
                    case KeyEvent.KEYCODE_PAGE_DOWN:
                        web.pageDown(false); return true;
                }
            }
            if (action == KeyEvent.ACTION_UP
                    && (kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER)) {
                ui.removeCallbacks(centerLongPress);
                centerHeld = false;
                centerLongFired = false;
                return true;
            }
            // 其他键（数字/字母）交给网页，方便看视频时按数字跳转
            return super.dispatchKeyEvent(e);
        }

        // 光标关闭时：方向键滚动网页，确定键点页面中心
        if (pageVisible && !cursorOn) {
            if (action == KeyEvent.ACTION_DOWN) {
                switch (kc) {
                    case KeyEvent.KEYCODE_DPAD_UP:    web.pageUp(false); return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:  web.pageDown(false); return true;
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                        return true;
                }
            }
        }

        // 光标关掉时，首页靠焦点导航：先把焦点从 root 挪到搜索框，
        // 否则方向键永远停在 root 上，站点格选不中。
        if (!cursorOn && !pageVisible && action == KeyEvent.ACTION_DOWN
                && (kc == KeyEvent.KEYCODE_DPAD_DOWN || kc == KeyEvent.KEYCODE_DPAD_UP
                    || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            View f = getCurrentFocus();
            if (f == null || f == root) {
                homeInput.requestFocus();
                return true;
            }
        }

        return super.dispatchKeyEvent(e);
    }

    private void showCursorMenu() {
        showBar();
        addr.requestFocus();
        addr.selectAll();
        showToast("方向键选按钮 · 返回键收起");
    }

    /**
     * 这一按是否已经把页面换掉了。用来区分「长按呼出工具条」和「点了一下链接、
     * 只是电视响应慢所以按得久」——后者要是也弹工具条，就是最惹人的那个 bug。
     */
    private boolean pageChangedSincePress() {
        String now = web == null ? null : web.getUrl();
        String was = pressUrl;
        if (was == null && now == null) return false;
        if (was == null || now == null) return true;
        return !was.equals(now);
    }

    /** 面板展开时方向键要回到系统焦点导航；工具条不算，它靠光标点。 */
    private boolean overlayOpen() {
        return vpnPanel.getVisibility() == View.VISIBLE
                || menuScroll.getVisibility() == View.VISIBLE
                || sheetPanel.getVisibility() == View.VISIBLE
                || updPanel.getVisibility() == View.VISIBLE
                || keyboardOpen;
    }

    // =====================================================================
    //  杂项
    // =====================================================================
    private void showToast(String msg) {
        toast.setText(msg);
        toast.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideToast);
        ui.postDelayed(hideToast, 1800);
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    /** 资源色转 #RRGGBB，给内嵌 HTML 用（网页里吃不到 @color）。 */
    private String hex(int colorRes) {
        return String.format("#%06X", 0xFFFFFF & getResources().getColor(colorRes));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        try {
            if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                    && intent.getData() != null) {
                loadUrl(intent.getData().toString());
            }
        } catch (Throwable ignored) { }
    }

    @Override
    public void onBackPressed() {
        goBack();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateTiles();
        applyCursorVisible();
    }

    @Override
    protected void onDestroy() {
        for (Tab t : tabs) {
            try { t.view.destroy(); } catch (Exception ignored) { }
        }
        super.onDestroy();
    }
}
