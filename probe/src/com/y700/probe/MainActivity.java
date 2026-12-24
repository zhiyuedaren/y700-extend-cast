package com.y700.probe;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Presentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Y700 16:9 扩展投送 —— 正式版主界面：
 *  - 主界面（HomeView）：外接状态 / 分辨率选择 / 开始 / 兼容镜像
 *  - 投送中：16:9 虚拟屏 GL 同帧输出到电视与平板预览 + 多指触控回传 + 控制条 + 应用面板；文字输入用虚拟屏上的系统输入法
 *  - 兼容镜像兜底（wm size）15 秒自动回滚
 */
public class MainActivity extends Activity implements Mirror.Listener, DisplayManager.DisplayListener {
    static final String TAG = "Y700Probe";
    static final String PREFS = "y700";
    static volatile MainActivity current;
    // 第二屏底座遥控归属：启动中 / VD桌面图标 / 宿主底栏 / 第三方App前台
    static final int OWNER_NONE = 0, OWNER_STARTING = 1, OWNER_TILE = 2, OWNER_CHROME = 3, OWNER_APP = 4, OWNER_RETURNING = 5;
    static final String[] OWNER_NAMES = {"none", "starting", "tile", "chrome", "app", "returning"};
    int remoteOwner = OWNER_NONE;
    boolean remoteTileOkHeld = false;
    boolean vdThirdPartyForeground = false; // 独立于 remoteOwner：触摸宿主底栏会改 owner，但前台仍是 TV App，Home 必须先回桌面
    int panelReturnHandler = 3;
    static final long CAST_EXIT_BACK_WINDOW_MS = 2000L;
    long castExitBackArmedUntil = 0L; // 底栏第一次Back提示后，仅2秒内第二次Back或断开按钮进入退出确认
    boolean exitCastPrepared = false; // 已确认退出，允许真正执行stopCasting
    // 遥控 MENU：短按留给前台 App 自己的菜单；按住达到阈值则呼出“运行中”任务栏并直接聚焦任务块。
    static final long MENU_LONG_MS = 560L;
    boolean menuHeld = false, menuLongFired = false;
    int menuMetaState = 0;

    Handler h = new Handler(Looper.getMainLooper());
    PointerController pointer;
    // 指针模式专用轻量提示：不进入系统Toast队列，快速操作时只覆盖同一个浮层并重排短计时。
    static final long POINTER_HINT_VISIBLE_MS = 850L;
    static final long POINTER_HINT_FADE_IN_MS = 70L;
    static final long POINTER_HINT_FADE_OUT_MS = 130L;
    TextView pointerHintView;
    int pointerHintSeq = 0;
    // 声音增强档位提示：独立单例浮层，连续切换直接覆盖文字并重置2秒寿命，不走系统Toast队列。
    static final long BOOST_HINT_TOTAL_MS = 2000L;
    static final long BOOST_HINT_FADE_OUT_MS = 150L;
    TextView boostHintView;
    int boostHintSeq = 0;
    DisplayManager dm;
    SharedPreferences prefs;

    FrameLayout root, castRoot;
    HomeView home;
    SurfaceView previewSv;
    PreviewParkedView parkedView;
    CursorView cursorView;
    CastChrome chrome;
    Bitmap tvOvlBmp;
    Canvas tvOvlCanvas;
    AppPanel panel;

    Mirror mirror;
    TvPresentation tvPres;
    static final String TVDOCK_TAG = "Y700TvDock";
    int tvOverlayMode = 0; // 电视宿主UI镜像：0隐藏，1纯桌面Dock，2退出投送确认，3应用抽屉/任务栏，4 App内长按主页浮出的半透明Dock
    // App 内长按遥控房子键浮出的电视 Dock：与桌面态共用 CastChrome 实例/焦点/遥测，3秒无操作或 Back 收起；仅预览无电视不浮出。
    static final long HOME_LONG_PRESS_MS = 600L;
    static final long TV_FLOAT_DOCK_IDLE_MS = 3000L;
    static final long HOME_PRESS_STALE_MS = 1600L;
    boolean tvFloatDockVisible = false;
    long tvFloatDockUntil = 0L;
    boolean homePressHeld = false, homeLongFired = false;
    long homePressDownUptime = 0L;
    int exitConfirmPrevOwner = OWNER_NONE;
    // 电视端左侧平板音量 OSD：只观察实体音量键+读取真实 Music 流，2秒无继续操作自动消失（含纯桌面Dock模式）。
    static final String TVVOLUME_TAG = "Y700TvVolume";
    static final long TV_VOLUME_OSD_MS = 2000L;
    AudioManager audioManager;
    boolean tvVolumeOsdActive = false, tvVolumeOsdShown = false, tvVolumeOsdMuted = false;
    int tvVolumeOsdPercent = 0, tvVolumeOsdLevel = -1, tvVolumeOsdMax = -1, tvVolumeOsdMin = -1;
    long tvVolumeOsdUntil = 0L;
    int tvDisplayId = -1; // 当前电视输出绑定的外接屏；拔线只摘电视输出，虚拟屏/preview 继续
    boolean casting = false;
    boolean previewReady = false;
    boolean tvReady = false;
    Surface tvSurface;
    int tvW = 0, tvH = 0;
    int vdId = -1;

    // ---- 显示器直出控制台（extMode）：不建 VD、不走 Mirror，casting 保持 false ----
    boolean extMode = false;
    SurfaceView extPreviewSv;
    ExtPreviewSession extPreview;
    ExtAppPanel extPanel;
    int extDispId = -1, extModeW = 2560, extModeH = 1440, extLogicalW = 2560, extLogicalH = 1440;
    float extHz = 60f;
    String extName = "外接显示器";
    String extCastPkg = null, extCastLabel = null; // null = S1 空闲；非空 = S2 投放中
    boolean extLaunching = false;
    long extLaunchToken = 0, extLaunchStartMs = 0, extLaunchDoneMs = 0, extLastTasksReqMs = 0;
    int extInputMode = 0; // 0 直接触控 / 1 触控板（仅本次会话，不改用户 y700.xml 的 input 偏好）
    float extTpCurEx = 0f, extTpCurEy = 0f, extTpPrevX = 0f, extTpPrevY = 0f, extTpDownX = 0f, extTpDownY = 0f;
    long extTpDownMs = 0;
    boolean extTpMoved = false;
    long lastSecureToastMs = 0L;

    int resolutionIdx = 0; // 0: 2560x1440@320, 1: 1920x1080@240, 2: 3840x2160@480
    int frameLimitHz = 60; // 首屏刷新率：30/60/120，仅作为虚拟屏创建时的原生刷新率，不做输出丢帧/软件门控
    int inputMode = 0;     // 0: 直接触控, 1: 触控板
    boolean keepAwake = false; // 默认关闭：投送约2分钟无触屏自动息屏但保持投送；开启=投送期间一直亮屏
    static final long CAST_IDLE_SLEEP_MS = 120_000L;
    PowerManager.WakeLock castWakeLock;
    boolean screenIsOff = false;
    boolean softScreenOff = false; // 本 App 黑屏挂机：全屏纯黑遮罩 + 窗口亮度0；系统保持 Awake，VD/电视/解码继续
    View blackoutView;
    float savedWindowBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
    boolean uiReversed = false; // 平板宿主界面横屏朝向：false=原方向(口子朝下)，true=翻转180°(口子朝上)；不影响电视/VD
    int hdmiBoostDb = 0; // HDMI 声音增强档位：0/3/6/9/12/15/18 dB，投送时发给 root 守护配置全局 LoudnessEnhancer 目标增益
    boolean bypassOn = false; // 旁路充电开关偏好：打开后投送时自动请求开启，系统开启失败会回退关闭
    boolean bypassPendingWant = false; // 最近一次切换目标（true=开启），等待 perf.txt 的旁路状态回传确认
    long bypassPendingUntil = 0L;      // 切换确认截止时间；超时仍未到位则回退并 Toast
    boolean onlyTvEnabled = false; // Dock「仅电视」开关：仅本次投送有效，默认关；开启后停止平板预览渲染，拔线强制恢复并置灰

    long touchDownTime = 0;

    // 触控板状态
    float curX = 0, curY = 0;
    boolean curInit = false;
    float tpLastAvgX = 0, tpLastAvgY = 0;
    float tpStartX = 0, tpStartY = 0;
    boolean tpMoved = false, tpMulti = false;
    long tpDownTime = 0, tpLastMouse = 0, tpLastScroll = 0;

    long lastHomeExecUptime = 0L;
    long lastHostReclaimUptime = 0L;
    // root 守护从蓝牙遥控器 /dev/input 原始事件识别房子键后广播；覆盖第三方 App 直接持有焦点、宿主收不到按键的状态。
    final BroadcastReceiver remoteHomeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || !"com.y700.probe.REMOTE_HOME".equals(intent.getAction())) return;
            if (!casting) return;
            boolean hasValue = intent.hasExtra("value");
            int value = intent.getIntExtra("value", 1);
            Log.i("Y700Nav", "raw remote HID house key broadcast value=" + value + (hasValue ? "" : " legacy")
                    + " casting=" + casting);
            if (!hasValue) { performHomeKey("remote HID house key (legacy)"); return; }
            onRemoteHomeEvent(value, "remote HID house key");
        }
    };

    // pointer 模式下守护独占抓取遥控器后回传的原始按键：只交给当前指针路由消费。
    final BroadcastReceiver remoteKeyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if ("com.y700.probe.REMOTE_POWER".equals(action)) {
                onRemotePowerKey();
                return;
            }
            if ("com.y700.probe.REMOTE_VOLUME".equals(action)) {
                onTvRemoteVolumeKey(intent.getIntExtra("code", -1), intent.getIntExtra("value", -1));
                return;
            }
            if ("com.y700.probe.REMOTE_MENU".equals(action)) {
                if (!casting || (pointer != null && pointer.active)) return;
                if (tvFloatDockVisible) return; // 浮出 Dock 期间不误开运行中任务栏，交给 Dock 自己的倒计时/按键
                int value = intent.getIntExtra("value", -1);
                handleRawRemoteMenu(value);
                return;
            }
            if (!"com.y700.probe.REMOTE_KEY".equals(action)) return;
            if (!casting) return;
            int code = intent.getIntExtra("code", -1);
            int value = intent.getIntExtra("value", -1);
            // 任务浮层/应用库覆盖层优先：此时实体键已被守护捕获，必须交给宿主面板，不能落到下层VD App。
            if (panel != null && panel.getVisibility() == View.VISIBLE) {
                handleRawOverlayKey(code, value);
                return;
            }
            // App 内长按主页浮出的电视 Dock 优先于指针/原生路由消费导航/确认/返回键。
            if (tvFloatDockVisible) {
                handleRawFloatDockKey(code, value);
                return;
            }
            AppInputRouter.Route r = AppInputRouter.active();
            if (r != null && r.mode == AppInputRouter.MODE_POINTER) {
                if (pointer == null) return;
                boolean used = pointer.handleRawKey(code, value);
                if (!used) Log.i(PointerController.TAG, "raw key not consumed code=" + code + " value=" + value + " active=" + pointer.active + " suspended=" + pointer.suspended);
                return;
            }
            // 默认软件假息屏期间遥控器被守护禁用进框架，原生/未配置路由的普通按键由这里还原成 Android KeyEvent 走同一套宿主路由。
            handleRawRemoteKeyForHost(code, value);
        }
    };

    // 守护路由的厂商挂机面板状态：灭屏时跳过预览提交（Mirror.hostScreenOn），亮屏恢复；电视输出不受影响。
    final BroadcastReceiver hangupPanelReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!"com.y700.probe.HANGUP_PANEL".equals(intent.getAction())) return;
            final boolean on = intent.getBooleanExtra("on", true);
            h.post(() -> {
                if (mirror != null) mirror.setHostScreenOn(on);
                log("hangup panel broadcast on=" + on + " -> mirror.hostScreenOn=" + on);
                // 挂机点亮内屏/拔线硬还原后，防止厂商副屏桌面占着主屏：稍后把宿主收回 display 0。
                if (on && casting) h.postDelayed(() -> reclaimHostFront("hangup panel on"), 250);
            });
        }
    };

    final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String a = intent == null ? null : intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                screenIsOff = true;
                h.removeCallbacks(castScreenIdle);
                if (mirror != null) mirror.setHostScreenOn(false);
                if (casting) {
                    // 息屏不再结束投送：持有 CPU 部分唤醒锁，让解码、虚拟屏与 GL 预览持续运行。
                    acquireCastWakeLock();
                    log("screen off -> keep casting (VD/preview continue, partial wakelock)");
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(a)) {
                screenIsOff = false;
                if (softScreenOff) {
                    softScreenOff = false;
                    Bridge.send("bl_on");
                    log("hardware screen on -> restore soft-blanked panel backlight");
                }
                if (mirror != null) mirror.setHostScreenOn(true);
                releaseCastWakeLock();
                if (casting) {
                    log("screen on -> casting still active; keepAwake=" + keepAwake);
                    resetCastIdleTimer();
                }
            }
        }
    };
    boolean receiverRegistered = false;

    // ---------------- 防垃圾帧心跳 ----------------
    // 外接屏接入且首页完全静止时，内屏会被 DPU 周期性打出一帧垃圾帧（右侧 1/3 闪矩阵），
    // 持续让 View 提交无效小区域即可避免。仅在「插着外接屏 && 未投送 && 首页可见」时运行。
    boolean beatOn = false;
    final Runnable beat = new Runnable() {
        @Override
        public void run() {
            home.invalidate(0, 0, 3, 3);
            h.postDelayed(this, 16);
        }
    };

    void setBeat(boolean on) {
        if (on == beatOn) return;
        beatOn = on;
        h.removeCallbacks(beat);
        if (on) h.post(beat);
        log("heartbeat " + on);
    }

    void refreshBeat() {
        setBeat(!casting && !isFinishing() && findExternal() != null);
    }

    // ---------------- 闪屏对照实验（adb 可远程切换） ----------------
    // am broadcast -a com.y700.probe.DEBUG --ei mode N
    // 0=基线 1=0.9 秒心跳 2=60fps 心跳 3=显示系统栏 4=窗口不透明
    int dbgMode = -1;
    final Runnable dbgBeat = new Runnable() {
        @Override
        public void run() {
            if (dbgMode == 1) {
                home.invalidate(0, 0, 3, 3);
                h.postDelayed(this, 900);
            } else if (dbgMode == 2) {
                home.invalidate(0, 0, 3, 3);
                h.postDelayed(this, 16);
            }
        }
    };
    final BroadcastReceiver dbgReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent.hasExtra("tprof")) {
                int tp = intent.getIntExtra("tprof", 0);
                Bridge.send("tprof " + tp);
                log("touch profile -> " + tp);
            }
            if (intent.hasExtra("coalesce")) {
                coalesceMove = intent.getIntExtra("coalesce", 1) != 0;
                log("coalesce -> " + coalesceMove);
            }
            if (intent.hasExtra("tv")) {
                int tv = intent.getIntExtra("tv", -1);
                if (tv == 0) { detachTvPresentation("debug"); log("dbg tv detach"); }
                else if (tv == 1) { attachTvPresentation(); log("dbg tv attach"); }
            }
            if (intent.hasExtra("pump")) {
                int pu = intent.getIntExtra("pump", -1);
                if (pu == 0) { ComposePump.stop(); log("dbg pump stop"); }
                else if (pu == 1 && vdId > 0) { ComposePump.start(getApplicationContext(), vdId); log("dbg pump start vd=" + vdId); }
            }
            int m = intent.getIntExtra("mode", -1);
            if (m >= 0) {
                log("dbg mode " + m);
                dbgSet(m);
            }
        }
    };

    void dbgSet(int m) {
        h.removeCallbacks(dbgBeat);
        dbgMode = m;
        if (m == 1 || m == 2) {
            setBeat(false);
            h.post(dbgBeat);
        } else {
            refreshBeat();
        }
        if (m == 3) {
            try {
                WindowInsetsController c = getWindow().getDecorView().getWindowInsetsController();
                if (c != null) c.show(WindowInsets.Type.systemBars());
            } catch (Throwable ignored) {
            }
        } else {
            hideSystemBars();
        }
        if (m == 4) {
            try {
                getWindow().setFormat(android.graphics.PixelFormat.OPAQUE);
            } catch (Throwable ignored) {
            }
        }
        toast("实验模式 " + m);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = this;
        Diag.init(getApplicationContext());
        pointer = new PointerController(this, new PointerController.Listener() {
            @Override public void onPointerShortMenu() {
                if (vdThirdPartyForeground || remoteOwner == OWNER_APP) Bridge.send("key " + KeyEvent.KEYCODE_MENU + " 0");
            }
            @Override public void onPointerMenuLong() {
                openTasksFromMenu();
            }
        });
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                getWindow().setDecorFitsSystemWindows(false);
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
            } catch (Throwable ignored) {
            }
        }
        dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            java.lang.reflect.Method g = sm.getDeclaredMethod("getService", String.class);
            g.setAccessible(true);
            Object ib = g.invoke(null, "y700vd");
            log("svc getService y700vd=" + ib);
        } catch (Throwable t) {
            log("svc getService err " + t);
        }
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        resolutionIdx = prefs.getInt("res", 0);
        frameLimitHz = prefs.getInt("frame_limit_hz", 60);
        if (frameLimitHz != 30 && frameLimitHz != 60 && frameLimitHz != 120) frameLimitHz = 60;
        // 触控板模式及入口已移除：恒定直接触控，并把旧的 input=1 偏好归零
        inputMode = 0;
        if (prefs.getInt("input", 0) != 0) prefs.edit().putInt("input", 0).apply();
        // 新默认：投送时屏幕常亮关闭（未设置过偏好即为 false）；只有用户主动打开才常亮。
        keepAwake = prefs.getBoolean("keep_awake", false);
        uiReversed = prefs.getBoolean("ui_reverse", false);
        hdmiBoostDb = prefs.getInt("hdmi_boost_db", 0);
        if (hdmiBoostDb != 0 && hdmiBoostDb != 3 && hdmiBoostDb != 6 && hdmiBoostDb != 9
                && hdmiBoostDb != 12 && hdmiBoostDb != 15 && hdmiBoostDb != 18) hdmiBoostDb = 0;
        bypassOn = prefs.getBoolean("bypass_on", false);
        applyUiOrientation();

        root = new FrameLayout(this);
        root.setBackgroundColor(U.PAGE);
        home = new HomeView(this);
        home.setListener(homeListener);
        root.addView(home, new FrameLayout.LayoutParams(-1, -1));

        buildCastView();
        root.addView(castRoot, new FrameLayout.LayoutParams(-1, -1));
        castRoot.setVisibility(View.GONE);
        // 应用层黑屏挂机遮罩：覆盖整个平板画面但不改变系统休眠/虚拟屏/电视输出；触摸由 dispatchTouchEvent 第一下唤醒。
        blackoutView = new View(this);
        blackoutView.setBackgroundColor(Color.BLACK);
        blackoutView.setVisibility(View.GONE);
        blackoutView.setClickable(false);
        blackoutView.setFocusable(false);
        root.addView(blackoutView, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
        try {
            float d = getResources().getDisplayMetrics().density;
            pointerHintView = new TextView(this);
            pointerHintView.setTextColor(0xFFF2FFF8);
            pointerHintView.setTextSize(16f);
            pointerHintView.setTypeface(Typeface.DEFAULT_BOLD);
            pointerHintView.setGravity(Gravity.CENTER);
            pointerHintView.setPadding(Math.round(22f * d), Math.round(10f * d), Math.round(22f * d), Math.round(10f * d));
            pointerHintView.setSingleLine(true);
            pointerHintView.setElevation(10f * d);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF2121F1A);
            bg.setCornerRadius(24f * d);
            bg.setStroke(Math.max(1, Math.round(d)), 0x994ADEA8);
            pointerHintView.setBackground(bg);
            pointerHintView.setClickable(false);
            pointerHintView.setFocusable(false);
            pointerHintView.setVisibility(View.GONE);
            pointerHintView.setAlpha(0f);
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            plp.bottomMargin = Math.round(112f * d);
            root.addView(pointerHintView, plp);
        } catch (Throwable t) {
            pointerHintView = null;
            log("pointerHintView init fail " + t);
        }
        try {
            float d = getResources().getDisplayMetrics().density;
            boostHintView = new TextView(this);
            boostHintView.setTextColor(0xFFF2FFF8);
            boostHintView.setTextSize(17f);
            boostHintView.setTypeface(Typeface.DEFAULT_BOLD);
            boostHintView.setGravity(Gravity.CENTER);
            boostHintView.setPadding(Math.round(26f * d), Math.round(12f * d), Math.round(26f * d), Math.round(12f * d));
            boostHintView.setSingleLine(true);
            boostHintView.setElevation(12f * d);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF2121F1A);
            bg.setCornerRadius(26f * d);
            bg.setStroke(Math.max(1, Math.round(1.2f * d)), 0xCC4ADEA8);
            boostHintView.setBackground(bg);
            boostHintView.setClickable(false);
            boostHintView.setFocusable(false);
            boostHintView.setVisibility(View.GONE);
            boostHintView.setAlpha(0f);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            blp.bottomMargin = Math.round(112f * d);
            root.addView(boostHintView, blp);
        } catch (Throwable t) {
            boostHintView = null;
            log("boostHintView init fail " + t);
        }
        applyKeepScreenOn();
        hideSystemBars();

        dm.registerDisplayListener(this, h);
        registerScreenReceiver();
        try {
            IntentFilter df = new IntentFilter("com.y700.probe.DEBUG");
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(dbgReceiver, df, Context.RECEIVER_EXPORTED);
            else registerReceiver(dbgReceiver, df);
        } catch (Throwable t) {
            log("dbg receiver fail " + t);
        }
        try {
            IntentFilter hf = new IntentFilter("com.y700.probe.REMOTE_HOME");
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(remoteHomeReceiver, hf, Context.RECEIVER_EXPORTED);
            else registerReceiver(remoteHomeReceiver, hf);
        } catch (Throwable t) {
            log("remote home receiver fail " + t);
        }
        try {
            IntentFilter kf = new IntentFilter("com.y700.probe.REMOTE_KEY");
            kf.addAction("com.y700.probe.REMOTE_MENU");
            kf.addAction("com.y700.probe.REMOTE_VOLUME");
            kf.addAction("com.y700.probe.REMOTE_POWER");
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(remoteKeyReceiver, kf, Context.RECEIVER_EXPORTED);
            else registerReceiver(remoteKeyReceiver, kf);
        } catch (Throwable t) {
            log("remote key receiver fail " + t);
        }
        try {
            IntentFilter hp = new IntentFilter("com.y700.probe.HANGUP_PANEL");
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(hangupPanelReceiver, hp, Context.RECEIVER_EXPORTED);
            else registerReceiver(hangupPanelReceiver, hp);
        } catch (Throwable t) {
            log("hangup panel receiver fail " + t);
        }
        Bridge.connect(getApplicationContext());
        refreshHome();
        log("MainActivity created");

        if (getIntent() != null && getIntent().getBooleanExtra("auto", false)) {
            h.postDelayed(this::startCasting, 500);
        }
    }

    void registerScreenReceiver() {
        try {
            IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOffReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(screenOffReceiver, f);
            receiverRegistered = true;
        } catch (Throwable t) {
            log("registerReceiver fail " + t);
        }
    }

    /**
     * v0.5：预览严格保持 16:9、顶部对齐。Y700 主屏 3040×1904（16:10），
     * 16:9 视频占顶部 3040×1710，下面多出的 194px 全部留给石墨底一体控制台
     * （状态指标 + 操作按钮）。视频区域零遮挡、零拉伸、零裁切；电视端仍是纯 16:9 满屏。
     */
    void fitPreview16x9() {
        if (castRoot == null || (previewSv == null && extPreviewSv == null)) return;
        int w = castRoot.getWidth(), h = castRoot.getHeight();
        if (w <= 0 || h <= 0) return;
        int pw = w, ph = Math.round(w * 9f / 16f);
        if (ph > h) {
            ph = h;
            pw = Math.round(h * 16f / 9f);
        }
        applyPreviewLp(previewSv, pw, ph);
        applyPreviewLp(extPreviewSv, pw, ph);
    }

    private void applyPreviewLp(SurfaceView v, int pw, int ph) {
        if (v == null) return;
        ViewGroup.LayoutParams raw = v.getLayoutParams();
        if (!(raw instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
        int g = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        if (lp.width == pw && lp.height == ph && lp.gravity == g && lp.topMargin == 0 && lp.bottomMargin == 0) return;
        lp.width = pw;
        lp.height = ph;
        lp.gravity = g;
        lp.topMargin = 0;
        lp.bottomMargin = 0;
        v.setLayoutParams(lp);
    }

    void buildCastView() {
        castRoot = new FrameLayout(this);
        castRoot.setBackgroundColor(U.PAGE);

        previewSv = new SurfaceView(this);
        DisplayMetrics rdm = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(rdm);
        int initW = rdm.widthPixels, initH = rdm.heightPixels;
        int initPh = Math.round(initW * 9f / 16f);
        if (initPh > initH) {
            initPh = initH;
            initW = Math.round(initH * 16f / 9f);
        }
        castRoot.addView(previewSv, new FrameLayout.LayoutParams(initW, initPh, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        castRoot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitPreview16x9());
        // 预览用精确 16:9 的低分辨率缓冲（1600×900），SurfaceView 也按 16:9 布局：
        // 合成器只做等比放大，不产生任何纵向拉伸；电视/平板共用同一帧 16:9 画面。
        try {
            previewSv.getHolder().setFixedSize(1600, 900);
        } catch (Throwable ignored) {
        }
        previewSv.setOnTouchListener(this::onPreviewTouch);
        previewSv.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                log("preview surface created " + holder.getSurfaceFrame().width() + "x" + holder.getSurfaceFrame().height());
                previewReady = true;
                maybeStartMirror();
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                if (mirror != null && casting)
                    mirror.setPreviewSurface(holder.getSurface(), width, height);
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                log("preview surface destroyed");
                previewReady = false;
                if (mirror != null) mirror.setPreviewSurface(null, 0, 0);
            }
        });

        // 直出预览专用独立 SurfaceView：与旧 previewSv 互不共用 Surface，避免两个生产者抢同一 Surface
        extPreviewSv = new SurfaceView(this);
        castRoot.addView(extPreviewSv, new FrameLayout.LayoutParams(initW, initPh, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        extPreviewSv.setVisibility(View.GONE);
        extPreview = new ExtPreviewSession(this, extPreviewSv);
        extPreviewSv.setOnTouchListener(this::onExtPreviewTouch);

        parkedView = new PreviewParkedView(this);
        parkedView.setVisibility(View.GONE);
        castRoot.addView(parkedView, new FrameLayout.LayoutParams(-1, -1));

        cursorView = new CursorView(this);
        cursorView.setVisibility(View.GONE);
        castRoot.addView(cursorView, new FrameLayout.LayoutParams(-1, -1));
        cursorView.setClickable(false);
        cursorView.setFocusable(false);

        chrome = new CastChrome(this);
        chrome.setListener(chromeListener);
        chrome.setTvInvalidator(() -> invalidateTvOverlayNow());
        castRoot.addView(chrome, new FrameLayout.LayoutParams(-1, -1));
        chrome.setHdmiBoostDb(hdmiBoostDb);
        // v0.5：视频 16:9 顶部对齐（y=0..1710），底部 194px 是独立石墨控制台，完全在视频之外、不遮挡任何画面

        panel = new AppPanel(this);
        panel.setListener(panelListener);
        panel.setTvInvalidator(() -> invalidateTvOverlayNow());
        panel.setVisibility(View.GONE);
        castRoot.addView(panel, new FrameLayout.LayoutParams(-1, -1));

        extPanel = new ExtAppPanel(this);
        extPanel.setListener(extPanelListener);
        extPanel.setVisibility(View.GONE);
        castRoot.addView(extPanel, new FrameLayout.LayoutParams(-1, -1));
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (extMode) return super.dispatchKeyEvent(event); // 直出模式不走 VD 的 HOME/MENU/遥控捕获路由
        // 第二屏：HOME 房子键无论何页面/何模态/何 owner，都只执行一次“回主页普通模式”。
        if (casting && handleHomeKey(event)) return true;
        // 第二屏：MENU 先进入缓冲判定（短按给 App 菜单，长按全局呼出运行中），不直接透传给第三方。
        if (casting && handleMenuKey(event)) return true;
        // 首屏遥控器/手柄数字键：只接管四向与确认/Back；Home/Menu/音量/电源等保持系统语义。
        if (!casting && home != null && home.getVisibility() == View.VISIBLE && home.handleRemoteKey(event)) {
            return true;
        }
        if (casting && handleSecondScreenKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    /**
     * 房子键 down/up 状态机（守护原始监听 + 宿主 KeyEvent 共用，按 homePressHeld 去重）：
     * 短按（<600ms）抬手才回桌面；按住 >=600ms 若正在 App 内则呼出电视悬浮 Dock（App 画面保持原样）。
     */
    void onRemoteHomeEvent(int value, String source) {
        if (!casting) return;
        long now = SystemClock.uptimeMillis();
        if (value == 1) {
            if (homePressHeld) {
                if (now - homePressDownUptime < HOME_PRESS_STALE_MS) return; // 同一按下的重复来源/重复节点
                Log.i("Y700Nav", "HOME stale held state dropped before new press");
                h.removeCallbacks(homeLongTask);
                homePressHeld = false;
                homeLongFired = false;
            }
            homePressHeld = true;
            homeLongFired = false;
            homePressDownUptime = now;
            h.removeCallbacks(homeLongTask);
            h.postDelayed(homeLongTask, HOME_LONG_PRESS_MS);
            Log.i("Y700Nav", "HOME down source=" + source + " owner=" + OWNER_NAMES[remoteOwner]
                    + " vdApp=" + vdThirdPartyForeground + " floatDock=" + tvFloatDockVisible
                    + " softOff=" + softScreenOff);
        } else if (value == 0) {
            if (!homePressHeld) return;
            homePressHeld = false;
            h.removeCallbacks(homeLongTask);
            if (homeLongFired) {
                homeLongFired = false;
                Log.i("Y700Nav", "HOME up after long press consumed source=" + source);
                return;
            }
            Log.i("Y700Nav", "HOME short press source=" + source + " owner=" + OWNER_NAMES[remoteOwner]
                    + " vdApp=" + vdThirdPartyForeground + " floatDock=" + tvFloatDockVisible);
            if (tvFloatDockVisible) hideTvFloatDock("HOME short");
            performHomeKey(source);
        }
    }

    final Runnable homeLongTask = new Runnable() {
        @Override public void run() {
            if (!casting || !homePressHeld || homeLongFired) return;
            homeLongFired = true;
            boolean inApp = vdThirdPartyForeground || remoteOwner == OWNER_APP;
            Log.i("Y700Nav", "HOME long press >= " + HOME_LONG_PRESS_MS + "ms source=long inApp=" + inApp
                    + " owner=" + OWNER_NAMES[remoteOwner] + " vdApp=" + vdThirdPartyForeground
                    + " tvReady=" + hasTvOutputNow());
            if (softScreenOff) {
                wakeFromSoftScreenOff("HOME long");
                return;
            }
            if (!inApp) return; // 桌面/宿主底栏：长按不动作（短按抬手才回桌面）
            if (!canShowTvFloatDock()) {
                Log.i(TVDOCK_TAG, "float dock not shown: tv output unavailable or overlay busy");
                return;
            }
            showTvFloatDock("HOME long");
        }
    };

    /** 房子键：按下启动 600ms 长按计时，抬手按短按/长按结果处理；长按重复不重复触发。 */
    boolean handleHomeKey(KeyEvent ev) {
        int kc = ev.getKeyCode();
        // 实测小米蓝牙遥控器房子键经 Generic.kl 映射为 KEYCODE_MOVE_HOME(122, scanCode=102)，不是 KEYCODE_HOME(3)。
        if (kc != KeyEvent.KEYCODE_HOME && kc != KeyEvent.KEYCODE_MOVE_HOME) return false;
        int action = ev.getAction();
        if (action == KeyEvent.ACTION_DOWN) {
            if (ev.getRepeatCount() == 0) onRemoteHomeEvent(1, "HOME key");
            return true;
        }
        if (action == KeyEvent.ACTION_UP) {
            onRemoteHomeEvent(0, "HOME key");
            return true;
        }
        return true;
    }

    /** 与底栏主页按钮同一条回收路径：关闭抽屉/任务栏/确认模态，退整理与遥控态，必要时经VD把桌面带回前台。 */
    void performHomeKey(String source) {
        if (!casting) return;
        if (tvFloatDockVisible) hideTvFloatDock("performHomeKey " + source);
        long nowHome = SystemClock.uptimeMillis();
        if (nowHome - lastHomeExecUptime < 350L) {
            Log.i("Y700Nav", "home mode duplicate within 350ms ignored source=" + source);
            return;
        }
        lastHomeExecUptime = nowHome;
        boolean fromApp = vdThirdPartyForeground || remoteOwner == OWNER_APP;
        if (softScreenOff) wakeFromSoftScreenOff();
        if (chrome.isExitConfirmVisible()) chrome.closeExitConfirm();
        DeskActivity dd = DeskActivity.current;
        if (dd != null && dd.desk != null) dd.desk.remoteHomeNormalize();
        if (panel != null && panel.getVisibility() == View.VISIBLE) {
            panel.hideOverlay();
            updatePreviewPaused();
        }
        castExitBackArmedUntil = 0L;
        remoteTileOkHeld = false;
        chrome.hideRemoteFocus();
        if (dd != null && dd.desk != null) dd.desk.remoteHide();
        Bridge.send("am -n com.y700.probe/.DeskActivity");
        if (fromApp) {
            setRemoteOwner(OWNER_RETURNING, source + " from app -> desk");
            h.postDelayed(() -> {
                if (casting && remoteOwner == OWNER_RETURNING) {
                    vdThirdPartyForeground = false;
                    enterBaseRemote(DeskActivity.current, source + " fallback");
                }
            }, 450);
        } else {
            enterBaseRemote(DeskActivity.current, source + " -> desktop home");
        }
        Log.i("Y700Nav", "home mode executed source=" + source + " fromApp=" + fromApp + " owner=" + OWNER_NAMES[remoteOwner]);
    }

    final Runnable menuLongTask = new Runnable() {
        @Override public void run() {
            if (!casting || !menuHeld || menuLongFired) return;
            menuLongFired = true;
            Log.i("Y700Nav", "MENU long press >= " + MENU_LONG_MS + "ms -> open 运行中 direct task focus");
            openTasksFromMenu();
        }
    };

    /** 原生/未配置模式下，root守护旁路监听的实体菜单键（KEY_COMPOSE127/KEY_MENU139）走同一套短按/长按判定。 */
    void handleRawRemoteMenu(int value) {
        if (!casting) return;
        if (value == 1) {
            if (!menuHeld) {
                menuHeld = true; menuLongFired = false; menuMetaState = 0;
                h.removeCallbacks(menuLongTask);
                h.postDelayed(menuLongTask, MENU_LONG_MS);
                Log.i("Y700Nav", "raw MENU down buffered owner=" + OWNER_NAMES[remoteOwner] + " vdApp=" + vdThirdPartyForeground);
            }
        } else if (value == 0) {
            if (!menuHeld) return;
            h.removeCallbacks(menuLongTask);
            menuHeld = false;
            if (menuLongFired) {
                menuLongFired = false;
                Log.i("Y700Nav", "raw MENU up consumed after long press (no app menu)");
                return;
            }
            Log.i("Y700Nav", "raw MENU short press -> app own menu owner=" + OWNER_NAMES[remoteOwner] + " vdApp=" + vdThirdPartyForeground);
            if (vdThirdPartyForeground || remoteOwner == OWNER_APP) Bridge.send("key " + KeyEvent.KEYCODE_MENU + " " + menuMetaState);
        }
    }

    /** 覆盖层（任务/应用抽屉）期间把守护回传的Linux原始键翻译成Android KeyEvent，交给宿主面板状态机。 */
    void handleRawOverlayKey(int raw, int value) {
        if (!casting || panel == null || panel.getVisibility() != View.VISIBLE) return;
        if (value != 0 && value != 1) return;
        if (raw == 102 || raw == 172) return; // HOME 由 remoteHomeReceiver 全局处理
        int code;
        switch (raw) {
            case 103: code = KeyEvent.KEYCODE_DPAD_UP; break;
            case 108: code = KeyEvent.KEYCODE_DPAD_DOWN; break;
            case 105: code = KeyEvent.KEYCODE_DPAD_LEFT; break;
            case 106: code = KeyEvent.KEYCODE_DPAD_RIGHT; break;
            case 28: code = KeyEvent.KEYCODE_DPAD_CENTER; break;
            case 158: code = KeyEvent.KEYCODE_BACK; break;
            default:
                Log.i("Y700Nav", "raw overlay key ignored raw=" + raw + " value=" + value);
                return;
        }
        long now = SystemClock.uptimeMillis();
        KeyEvent ev = new KeyEvent(now, now, value == 1 ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP,
                code, 0, 0, -1, 0, 0, InputDevice.SOURCE_DPAD);
        boolean used = panel.handleRemoteKey(ev);
        Log.i("Y700Nav", "raw overlay key raw=" + raw + " value=" + value + " -> keycode=" + code + " used=" + used + " owner=" + OWNER_NAMES[remoteOwner]);
    }

    /**
     * 原生/未配置路由下把守护回传的 Linux 原始遥控键还原为 Android KeyEvent，交给与硬件键相同的
     * dispatchKeyEvent → handleSecondScreenKey 路由；HOME/MENU/VOLUME 已有独立旁路广播，这里不重复处理。
     */
    void handleRawRemoteKeyForHost(int raw, int value) {
        if (!casting) return;
        if (raw == 102 || raw == 172 || raw == 127 || raw == 139 || raw == 116) return;
        int code;
        switch (raw) {
            case 103: code = KeyEvent.KEYCODE_DPAD_UP; break;
            case 108: code = KeyEvent.KEYCODE_DPAD_DOWN; break;
            case 105: code = KeyEvent.KEYCODE_DPAD_LEFT; break;
            case 106: code = KeyEvent.KEYCODE_DPAD_RIGHT; break;
            case 28: code = KeyEvent.KEYCODE_DPAD_CENTER; break;
            case 158: code = KeyEvent.KEYCODE_BACK; break;
            case 63: code = KeyEvent.KEYCODE_F5; break; // 遥控器语音键原始 KEY_F5，原生模式沿用系统键值
            case 113: code = KeyEvent.KEYCODE_VOLUME_MUTE; break;
            case 114: code = KeyEvent.KEYCODE_VOLUME_DOWN; break;
            case 115: code = KeyEvent.KEYCODE_VOLUME_UP; break;
            case 164: code = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE; break;
            case 166: code = KeyEvent.KEYCODE_MEDIA_STOP; break;
            case 163: code = KeyEvent.KEYCODE_MEDIA_NEXT; break;
            case 165: code = KeyEvent.KEYCODE_MEDIA_PREVIOUS; break;
            case 168: code = KeyEvent.KEYCODE_MEDIA_REWIND; break;
            case 208: code = KeyEvent.KEYCODE_MEDIA_FAST_FORWARD; break;
            default:
                Log.i("Y700Nav", "raw native key ignored raw=" + raw + " value=" + value);
                return;
        }
        if (raw == 113 || raw == 114 || raw == 115) {
            // 遥控器已被禁用，系统不会自己调音量；与指针模式一致，按下沿经守护注入 Android 音量键。
            if (value == 1) Bridge.send("key " + code + " 0");
            return;
        }
        if (value != 0 && value != 1 && value != 2) return;
        if (value == 1) Diag.event("REMOTE", "raw=" + raw + " -> keycode=" + code + " owner=" + OWNER_NAMES[remoteOwner]);
        int action = value == 0 ? KeyEvent.ACTION_UP : KeyEvent.ACTION_DOWN;
        int repeat = value == 2 ? 1 : 0;
        long now = SystemClock.uptimeMillis();
        KeyEvent ev = new KeyEvent(now, now, action, code, repeat, 0, -1, 0, 0, InputDevice.SOURCE_DPAD);
        boolean used = dispatchKeyEvent(ev);
        if (value != 2) Log.i("Y700Nav", "raw native key raw=" + raw + " value=" + value + " -> keycode=" + code
                + " used=" + used + " owner=" + OWNER_NAMES[remoteOwner]);
    }

    /** 接管第二屏全部 MENU 键：先本地缓冲，短按只给前台 App 自己的菜单，长按只打开运行中。 */
    boolean handleMenuKey(KeyEvent ev) {
        if (ev.getKeyCode() != KeyEvent.KEYCODE_MENU) return false;
        int action = ev.getAction();
        if (action == KeyEvent.ACTION_DOWN) {
            if (ev.getRepeatCount() == 0 && !menuHeld) {
                menuHeld = true; menuLongFired = false; menuMetaState = ev.getMetaState();
                h.removeCallbacks(menuLongTask);
                h.postDelayed(menuLongTask, MENU_LONG_MS);
                Log.i("Y700Nav", "MENU down buffered owner=" + OWNER_NAMES[remoteOwner]);
            }
            return true;
        }
        if (action == KeyEvent.ACTION_UP) {
            if (!menuHeld) return true;
            h.removeCallbacks(menuLongTask);
            menuHeld = false;
            if (menuLongFired) {
                menuLongFired = false;
                Log.i("Y700Nav", "MENU up consumed after long press (no app menu)");
                return true;
            }
            Log.i("Y700Nav", "MENU short press -> app own menu owner=" + OWNER_NAMES[remoteOwner] + " vdApp=" + vdThirdPartyForeground);
            if (vdThirdPartyForeground || remoteOwner == OWNER_APP) {
                Bridge.send("key " + KeyEvent.KEYCODE_MENU + " " + menuMetaState);
            }
            return true;
        }
        return true;
    }

    void openTasksFromMenu() {
        if (!casting || panel == null) return;
        if (softScreenOff) wakeFromSoftScreenOff();
        if (chrome.isExitConfirmVisible()) chrome.closeExitConfirm();
        DeskActivity dd = DeskActivity.current;
        if (dd != null && dd.desk != null && dd.desk.dialogOpen) dd.desk.cancelRemoveDialogForTasks();
        castExitBackArmedUntil = 0L;
        remoteTileOkHeld = false;
        // 不论当前是pointer还是原生App，任务浮层打开期间由守护继续/临时接管实体遥控器，原始键回传宿主面板。
        Bridge.send("overlay_capture on");
        if (pointer != null) pointer.suspendForOverlay("long MENU tasks");
        chrome.hideRemoteFocus();
        if (DeskActivity.current != null && DeskActivity.current.desk != null) DeskActivity.current.desk.remoteHide();
        setRemoteOwner(OWNER_CHROME, "long MENU -> tasks");
        panel.openTasksDirect();
        updatePreviewPaused();
        Log.i("Y700Nav", "tasks opened by long MENU direct, vd=" + vdId);
    }

    // ---------------- 第二屏：底座桌面 / 宿主底栏 / App 前台 遥控归属 ----------------
    void setRemoteOwner(int owner, String why) {
        if (remoteOwner == owner) { syncTvOverlay(false); return; }
        remoteOwner = owner;
        Log.i("Y700Nav", "owner " + OWNER_NAMES[owner] + " (" + why + ")");
        Diag.event("OWNER", OWNER_NAMES[owner] + " (" + why + ")");
        syncTvOverlay(false);
    }

    // ---------------- 电视端宿主 UI 镜像：纯桌面常显 Dock + App 内长按主页浮出半透明 Dock ----------------
    /** 0=不画；1=纯桌面常显只读Dock；2=退出确认模态；3=应用抽屉/运行中任务栏只读镜像；4=App内长按主页浮出Dock。 */
    int computeTvOverlayMode() {
        if (!casting || chrome == null || softScreenOff) return 0;
        if (chrome.isExitConfirmVisible()) return 2;
        if (panel != null && panel.getVisibility() == View.VISIBLE) return 3;
        if (tvFloatDockVisible && canShowTvFloatDock()) return 4;
        if (vdThirdPartyForeground) return 0;
        if (remoteOwner == OWNER_TILE || remoteOwner == OWNER_CHROME) return 1;
        return 0;
    }

    static String tvOverlayModeName(int m) {
        return m == 4 ? "dock_float" : (m == 3 ? "app_panel" : (m == 1 ? "dock_desktop" : (m == 2 ? "exit_confirm" : "hidden")));
    }

    /** App 内悬浮 Dock 的显示条件：正在投送、非黑屏、无面板/确认框、有真实电视输出（仅预览 v1 不浮出）、前台是 VD App。 */
    boolean canShowTvFloatDock() {
        return casting && !softScreenOff && chrome != null
                && !chrome.isExitConfirmVisible()
                && (panel == null || panel.getVisibility() != View.VISIBLE)
                && (vdThirdPartyForeground || remoteOwner == OWNER_APP)
                && hasTvOutputNow();
    }

    void showTvFloatDock(String source) {
        if (!canShowTvFloatDock()) {
            Log.i(TVDOCK_TAG, "float dock SHOW ignored source=" + source + " tvReady=" + hasTvOutputNow()
                    + " owner=" + OWNER_NAMES[remoteOwner] + " vdApp=" + vdThirdPartyForeground);
            return;
        }
        boolean first = !tvFloatDockVisible;
        tvFloatDockVisible = true;
        tvFloatDockUntil = SystemClock.uptimeMillis() + TV_FLOAT_DOCK_IDLE_MS;
        if (first) {
            // 指针模式下浮层期间先挂起指针，并确保遥控器原始键继续回传宿主而不是落到下层 App。
            if (pointer != null && pointer.active && !pointer.suspended) pointer.suspendForOverlay("float dock");
            Bridge.send("overlay_capture on");
        }
        chrome.showRemoteFocus(3); // 默认焦点：应用
        h.removeCallbacks(tvFloatDockTick);
        h.post(tvFloatDockTick);
        syncTvOverlay(true);
        Log.i(TVDOCK_TAG, "float dock SHOW source=" + source + " focus=apps idle_ms=" + TV_FLOAT_DOCK_IDLE_MS
                + " owner=" + OWNER_NAMES[remoteOwner] + " vdApp=" + vdThirdPartyForeground
                + " pointer=" + (pointer != null && pointer.active) + " suspended=" + (pointer != null && pointer.suspended));
        Diag.event("TV_DOCK", "show " + source);
    }

    void resetTvFloatDockTimer() {
        if (!tvFloatDockVisible) return;
        tvFloatDockUntil = SystemClock.uptimeMillis() + TV_FLOAT_DOCK_IDLE_MS;
    }

    void clearTvFloatDockState(String why) {
        if (!tvFloatDockVisible) return;
        tvFloatDockVisible = false;
        tvFloatDockUntil = 0L;
        h.removeCallbacks(tvFloatDockTick);
        if (chrome != null) chrome.hideRemoteFocus();
        if (pointer != null && pointer.active) {
            if (pointer.suspended) pointer.resumeAfterOverlay("float dock hide");
        } else {
            Bridge.send("overlay_capture off");
        }
        Log.i(TVDOCK_TAG, "float dock HIDE reason=" + why + " owner=" + OWNER_NAMES[remoteOwner]
                + " vdApp=" + vdThirdPartyForeground);
        Diag.event("TV_DOCK", "hide " + why);
    }

    void hideTvFloatDock(String why) {
        if (!tvFloatDockVisible) return;
        clearTvFloatDockState(why);
        syncTvOverlay(false);
    }

    final Runnable tvFloatDockTick = new Runnable() {
        @Override public void run() {
            if (!tvFloatDockVisible) return;
            long now = SystemClock.uptimeMillis();
            if (now >= tvFloatDockUntil) {
                hideTvFloatDock("idle " + TV_FLOAT_DOCK_IDLE_MS + "ms");
                return;
            }
            if (!canShowTvFloatDock()) {
                hideTvFloatDock("no longer valid");
                return;
            }
            invalidateTvOverlayNow();
            h.postDelayed(this, 40L);
        }
    };

    void syncTvOverlay(boolean force) {
        if (tvFloatDockVisible && !canShowTvFloatDock()) clearTvFloatDockState("sync invalid");
        int nm = computeTvOverlayMode();
        boolean changed = nm != tvOverlayMode;
        if (!changed && !force) return;
        if (changed) Log.i(TVDOCK_TAG, "tv overlay " + tvOverlayModeName(tvOverlayMode) + " -> " + tvOverlayModeName(nm) + " owner=" + OWNER_NAMES[remoteOwner] + " vdApp=" + vdThirdPartyForeground + " panel=" + (panel != null && panel.getVisibility() == View.VISIBLE));
        tvOverlayMode = nm;
        invalidateTvOverlayNow();
    }

    /**
     * 电视端覆盖层（Dock/面板/音量条/退出确认）改为离屏位图 + Mirror GL 叠加进电视帧：
     * 不额外挂系统窗口/图层，HDMI 端永远只有 SurfaceView 一层视频，SurfaceFlinger 合成开销减半。
     */
    final Runnable tvOverlayRenderTask = new Runnable() {
        @Override public void run() {
            renderTvOverlay();
        }
    };

    void renderTvOverlay() {
        Mirror m = mirror;
        if (m == null) return;
        boolean exitConf = chrome != null && chrome.isExitConfirmVisible();
        int mode = computeTvOverlayMode();
        boolean vol = tvVolumeOsdActive && tvVolumeOsdShown;
        boolean full = exitConf || mode == 2 || mode == 3;
        boolean dock = !full && (mode == 1 || mode == 4);
        boolean want = casting && tvPres != null && tvReady && tvSurface != null && !softScreenOff && chrome != null
                && (full || dock || vol);
        if (!want) {
            synchronized (m.ovlLock) { m.setTvOverlayLocked(null, 0, 0); }
            return;
        }
        int tw = tvW > 0 ? tvW : 1920, th = tvH > 0 ? tvH : 1080;
        float k = Math.min(tw / 1920f, th / 1080f);
        if (k <= 0f) return;
        int l, t, r, b;
        if (full) {
            l = 0; t = 0; r = 1920; b = 1080;
        } else {
            l = 1920; t = 1080; r = 0; b = 0;
            if (dock) { l = 0; if (t > 800) t = 800; r = 1920; b = 1080; }
            if (vol) { if (l > 30) l = 30; if (t > 295) t = 295; if (r < 215) r = 215; if (b < 785) b = 785; }
        }
        int x = Math.round(l * k), y = Math.round(t * k);
        int wpx = Math.max(1, Math.round((r - l) * k)), hpx = Math.max(1, Math.round((b - t) * k));
        int fw = Math.round(1920f * k), fh = Math.round(1080f * k);
        Bitmap bmp = tvOvlBmp;
        if (bmp == null || bmp.getWidth() != wpx || bmp.getHeight() != hpx) {
            if (bmp != null) bmp.recycle();
            bmp = Bitmap.createBitmap(wpx, hpx, Bitmap.Config.ARGB_8888);
            tvOvlBmp = bmp;
            tvOvlCanvas = new Canvas(bmp);
        }
        Canvas c = tvOvlCanvas;
        synchronized (m.ovlLock) {
            c.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR);
            c.save();
            c.translate(-l * k, -t * k);
            if (exitConf) {
                chrome.drawTvExitConfirm(c, fw, fh);
            } else if (mode == 3 && panel != null) {
                panel.drawTvOverlay(c, fw, fh);
            } else if (mode == 4) {
                float remain = 0f;
                if (tvFloatDockUntil > 0L) {
                    remain = Math.max(0f, Math.min(1f,
                            (tvFloatDockUntil - SystemClock.uptimeMillis()) / (float) TV_FLOAT_DOCK_IDLE_MS));
                }
                chrome.drawTvFloatDock(c, fw, fh, remain);
            } else if (mode == 1) {
                chrome.drawTvDock(c, fw, fh);
            }
            if (vol) chrome.drawTvVolume(c, fw, fh, tvVolumeOsdPercent, tvVolumeOsdMuted);
            c.restore();
            m.setTvOverlayLocked(bmp, x, y);
        }
    }

    final Runnable tvOverlayWatch = new Runnable() {
        @Override public void run() {
            if (!casting) return;
            syncTvOverlay(false);
            h.postDelayed(this, 100);
        }
    };

    // ---------------- 电视端左侧平板音量 OSD ----------------
    boolean hasTvOutputNow() {
        TvPresentation p = tvPres;
        if (!casting || p == null || !tvReady || tvSurface == null) return false;
        try { return tvSurface.isValid(); } catch (Throwable ignored) { return false; }
    }

    /** 只要投送中电视输出就显示：纯桌面Dock、指针App、原生App、任务栏/抽屉均适用；黑屏、仅预览无电视不显示。 */
    boolean isTvVolumeOsdAllowed() {
        return hasTvOutputNow() && !softScreenOff;
    }

    void invalidateTvOverlayNow() {
        h.removeCallbacks(tvOverlayRenderTask);
        h.post(tvOverlayRenderTask);
    }

    final Runnable tvVolumeHideTask = new Runnable() {
        @Override public void run() {
            if (!tvVolumeOsdActive) return;
            tvVolumeOsdActive = false;
            tvVolumeOsdShown = false;
            h.removeCallbacks(tvVolumeRefreshTask);
            Log.i(TVVOLUME_TAG, "volume OSD hide idle_ms=" + (SystemClock.uptimeMillis() - (tvVolumeOsdUntil - TV_VOLUME_OSD_MS)) + " timeout_ms=" + TV_VOLUME_OSD_MS);
            invalidateTvOverlayNow();
        }
    };

    final Runnable tvVolumeRefreshTask = new Runnable() {
        @Override public void run() {
            if (!tvVolumeOsdActive) return;
            refreshTvVolumeOsd();
            if (SystemClock.uptimeMillis() < tvVolumeOsdUntil - 90L) h.postDelayed(this, 80L);
        }
    };

    void cancelTvVolumeOsd(String why) {
        h.removeCallbacks(tvVolumeHideTask);
        h.removeCallbacks(tvVolumeRefreshTask);
        if (tvVolumeOsdActive) Log.i(TVVOLUME_TAG, "volume OSD cancel reason=" + why);
        tvVolumeOsdActive = false;
        tvVolumeOsdShown = false;
    }

    /** 实体遥控音量键按下/长按重复：只负责显示与续期，不修改系统音量；原有系统/指针注入调整路径保持原样。 */
    void onTvRemoteVolumeKey(int rawCode, int value) {
        if (rawCode != 114 && rawCode != 115 && rawCode != 113) return;
        if (value != 1 && value != 2) return;
        if (!casting || softScreenOff) return;
        if (!isTvVolumeOsdAllowed()) {
            Log.i(TVVOLUME_TAG, "volume key raw=" + rawCode + " ignored reason=no_tv_output casting=" + casting + " tvReady=" + tvReady);
            return;
        }
        long now = SystemClock.uptimeMillis();
        boolean refresh = tvVolumeOsdActive;
        tvVolumeOsdActive = true;
        tvVolumeOsdUntil = now + TV_VOLUME_OSD_MS;
        h.removeCallbacks(tvVolumeHideTask);
        h.postDelayed(tvVolumeHideTask, TV_VOLUME_OSD_MS);
        h.removeCallbacks(tvVolumeRefreshTask);
        // 系统音量条/VD注入是异步的：稍等真实 AudioManager 值落盘再绘制，之后每80ms校准到本次操作结束。
        h.postDelayed(tvVolumeRefreshTask, refresh ? 35L : 65L);
        Log.i(TVVOLUME_TAG, "volume key raw=" + rawCode + " value=" + value + " action=" + (refresh ? "extend" : "show") + " timeout_ms=" + TV_VOLUME_OSD_MS + " owner=" + OWNER_NAMES[remoteOwner] + " vdApp=" + vdThirdPartyForeground);
    }

    void refreshTvVolumeOsd() {
        if (!tvVolumeOsdActive) return;
        try {
            if (audioManager == null) audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            int stream = AudioManager.STREAM_MUSIC;
            int cur = audioManager.getStreamVolume(stream);
            int max = audioManager.getStreamMaxVolume(stream);
            int min = Build.VERSION.SDK_INT >= 28 ? audioManager.getStreamMinVolume(stream) : 0;
            boolean muted = audioManager.isStreamMute(stream);
            int pct = max <= min ? 0 : Math.round((cur - min) * 100f / (max - min));
            boolean changed = !tvVolumeOsdShown || pct != tvVolumeOsdPercent || muted != tvVolumeOsdMuted || cur != tvVolumeOsdLevel;
            tvVolumeOsdLevel = cur;
            tvVolumeOsdMax = max;
            tvVolumeOsdMin = min;
            tvVolumeOsdMuted = muted;
            tvVolumeOsdPercent = pct;
            tvVolumeOsdShown = true;
            if (changed) {
                Log.i(TVVOLUME_TAG, "volume OSD " + (muted ? "muted" : pct + "%") + " level=" + cur + " range=[" + min + ".." + max + "]");
                invalidateTvOverlayNow();
            }
        } catch (Throwable t) {
            Log.i(TVVOLUME_TAG, "volume OSD refresh err " + t);
        }
    }

    boolean shouldDrawTvVolumeOsd() {
        return tvVolumeOsdActive && tvVolumeOsdShown && isTvVolumeOsdAllowed();
    }

    /** 由 MainActivity.dispatchKeyEvent 或 VD 的 DeskActivity.dispatchKeyEvent 调用，保证无论系统焦点在哪个屏都按同一归属处理。 */
    boolean handleSecondScreenKey(KeyEvent ev) {
        if (!casting) return false;
        int code = ev.getKeyCode(), action = ev.getAction();
        boolean ok = HomeView.isOkKey(code);
        boolean nav = ok || HomeView.directionOf(code) >= 0 || code == KeyEvent.KEYCODE_BACK;
        // 抽屉/最近任务浮层：内部遥控导航后续再做；此处只允许 Back 关闭，其他导航键吞掉防止穿透底层。
        if (panel != null && panel.getVisibility() == View.VISIBLE) {
            // 应用抽屉遥控：App 网格 ↔ 左侧栏目 ↔ 再 Back 关闭回桌面，全部由 AppPanel 同一套焦点状态机处理。
            return panel.handleRemoteKey(ev);
        }
        // 挂机黑屏中：任意遥控导航/确认键先唤醒平板并消费，不盲操作隐藏界面。
        if (softScreenOff) {
            if (nav) {
                if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) wakeFromSoftScreenOff();
                return true;
            }
            return false;
        }
        // 退出投屏确认框：无论之前 owner 是图标、底栏还是 App 前台，都先交给宿主模态框。
        if (chrome.isExitConfirmVisible()) return chrome.handleExitConfirmKey(ev);
        // VD 桌面的“移除快捷方式”二次确认：遥控打开或手指长按打开，都走同一个模态框。
        DeskActivity dd = DeskActivity.current;
        if (dd != null && dd.desk != null && dd.desk.dialogOpen) return dd.desk.handleRemoveDialogKey(ev);
        if (tvFloatDockVisible) return handleTvFloatDockKey(ev);
        if (remoteOwner == OWNER_APP) return forwardKeyToVd(ev);
        if (remoteOwner == OWNER_TILE) return handleTileRemoteKey(ev);
        if (remoteOwner == OWNER_CHROME) return handleChromeRemoteKey(ev);
        // NONE / STARTING / RETURNING：启动或回桌面过渡，吞掉导航/确认，避免误触第三方或重复启动。
        return nav;
    }

    /** App 内浮出 Dock 的宿主键路由：沿用 CastChrome 同一套遥控焦点/OK 状态机；Back 只收起 Dock，返回按钮才转发给 App。 */
    boolean handleTvFloatDockKey(KeyEvent ev) {
        int code = ev.getKeyCode(), action = ev.getAction();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER) return false;
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return true;
        if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) resetTvFloatDockTimer();
        if (code == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) hideTvFloatDock("back key");
            return true;
        }
        boolean ok = HomeView.isOkKey(code);
        boolean dir = HomeView.directionOf(code) >= 0;
        if (ok) return chrome.handleRemoteKey(ev);
        if (dir) {
            // 单行 Dock：只左右移动焦点；上下不跨出 Dock，仅续期 3 秒倒计时。
            if (action == KeyEvent.ACTION_DOWN) chrome.handleRemoteKey(ev);
            return true;
        }
        return true;
    }

    /** 守护回传的 Linux 原始按键 → Android KeyEvent → 同一套 handleSecondScreenKey（Dock 可见时进入 handleTvFloatDockKey）。 */
    void handleRawFloatDockKey(int raw, int value) {
        if (value != 0 && value != 1 && value != 2) return;
        if (raw == 102 || raw == 172) return; // HOME 由 remoteHomeReceiver 全局状态机处理
        int code;
        switch (raw) {
            case 103: code = KeyEvent.KEYCODE_DPAD_UP; break;
            case 108: code = KeyEvent.KEYCODE_DPAD_DOWN; break;
            case 105: code = KeyEvent.KEYCODE_DPAD_LEFT; break;
            case 106: code = KeyEvent.KEYCODE_DPAD_RIGHT; break;
            case 28: code = KeyEvent.KEYCODE_DPAD_CENTER; break;
            case 158: code = KeyEvent.KEYCODE_BACK; break;
            default:
                Log.i("Y700Nav", "raw float dock key ignored raw=" + raw + " value=" + value);
                return;
        }
        long now = SystemClock.uptimeMillis();
        KeyEvent ev = new KeyEvent(now, now, value == 0 ? KeyEvent.ACTION_UP : KeyEvent.ACTION_DOWN,
                code, value == 2 ? 1 : 0, 0, -1, 0, 0, InputDevice.SOURCE_DPAD);
        boolean used = handleSecondScreenKey(ev);
        Log.i("Y700Nav", "raw float dock key raw=" + raw + " value=" + value + " -> keycode=" + code
                + " used=" + used + " owner=" + OWNER_NAMES[remoteOwner]);
    }

    boolean handleTileRemoteKey(KeyEvent ev) {
        DeskActivity d = DeskActivity.current;
        if (d == null || d.desk == null || !d.desk.remoteTileLoaded()) return true;
        int code = ev.getKeyCode(), action = ev.getAction();
        if (action == KeyEvent.ACTION_DOWN) castExitBackArmedUntil = 0L;
        int dir = HomeView.directionOf(code);
        if (dir >= 0) {
            if (action == KeyEvent.ACTION_DOWN && !remoteTileOkHeld) {
                if (d.desk.remoteManage) {
                    // 整理首页按钮：左右/上不动；下有图标回上次图标，空桌面回底栏应用。
                    if (dir == HomeView.DIR_DOWN) {
                        d.desk.remoteFocusManage(false);
                        if (d.desk.remoteTileCount() > 0) {
                            d.desk.remoteSetFocus(d.desk.remoteTile, true);
                            Log.i("Y700Nav", "manage down -> tile " + d.desk.remoteTile);
                        } else {
                            d.desk.remoteHide();
                            setRemoteOwner(OWNER_CHROME, "manage down empty");
                            chrome.showRemoteFocus(3);
                        }
                    }
                } else if (d.desk.editMode) {
                    // 整理模式：只在一排图标间循环移动并自动滚动；点击任意图标由 OK 走移除确认。
                    if (dir == HomeView.DIR_LEFT) d.desk.remoteMove(-1);
                    else if (dir == HomeView.DIR_RIGHT) d.desk.remoteMove(1);
                } else if (dir == HomeView.DIR_LEFT) {
                    d.desk.remoteMove(-1);
                } else if (dir == HomeView.DIR_RIGHT) {
                    d.desk.remoteMove(1);
                } else if (dir == HomeView.DIR_UP) {
                    d.desk.remoteFocusManage(true);
                    Log.i("Y700Nav", "tile up -> manage button");
                } else if (dir == HomeView.DIR_DOWN) {
                    if (d.desk.remoteTileCount() > 0) {
                        remoteTileOkHeld = false;
                        d.desk.remoteHide();
                        setRemoteOwner(OWNER_CHROME, "tile down");
                        chrome.showRemoteFocus(3); // 应用 = 跨屏导航锚点
                    }
                }
            }
            return true;
        }
        if (HomeView.isOkKey(code)) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (ev.getRepeatCount() == 0 && !remoteTileOkHeld) {
                    remoteTileOkHeld = true;
                    d.desk.remoteSetOkPressed(true);
                    Log.i("Y700Nav", "OK down -> " + (d.desk.remoteManage ? "manage" : (d.desk.editMode ? "edit tile " : "tile ") + d.desk.remoteTile));
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                if (remoteTileOkHeld) {
                    remoteTileOkHeld = false;
                    d.desk.remoteSetOkPressed(false);
                    d.desk.remoteActivateCurrent();
                }
                return true;
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                if (d.desk.editMode) {
                    // 整理模式 Back：退出整理，回正常桌面图标焦点；不提示退出投屏。
                    remoteTileOkHeld = false;
                    d.desk.remoteExitEditMode();
                    Log.i("Y700Nav", "Back in edit mode -> normal desktop");
                } else if (d.desk.remoteManage) {
                    d.desk.remoteFocusManage(false);
                    if (d.desk.remoteTileCount() > 0) {
                        d.desk.remoteSetFocus(d.desk.remoteTile, true);
                        Log.i("Y700Nav", "Back on manage -> tile " + d.desk.remoteTile);
                    } else {
                        d.desk.remoteHide();
                        setRemoteOwner(OWNER_CHROME, "back on manage empty");
                        chrome.showRemoteFocus(3);
                    }
                } else {
                    // 第二屏正常图标：Back 把遥控焦点交给宿主底栏（锚点“应用”）。
                    d.desk.remoteHide();
                    chrome.showRemoteFocus(3);
                    setRemoteOwner(OWNER_CHROME, "back from tile -> apps");
                }
            }
            return action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP;
        }
        return false;
    }

    boolean handleChromeRemoteKey(KeyEvent ev) {
        int code = ev.getKeyCode(), action = ev.getAction();
        DeskActivity d = DeskActivity.current;
        boolean hasTiles = d != null && d.desk != null && d.desk.remoteTileLoaded() && d.desk.remoteTileCount() > 0;
        if (code == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                handleDesktopBackExit("back key", true);
            }
            return action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP;
        }
        if (action == KeyEvent.ACTION_DOWN) {
            // 底栏“返回”按钮可用遥控 OK 连续点两次；第二次 OK-DOWN 不能清掉第一次留下的2秒窗口。
            boolean dockBackAgain = HomeView.isOkKey(code) && chrome.remoteFocusHandler() == 0;
            if (!dockBackAgain) castExitBackArmedUntil = 0L;
        }
        if (code == KeyEvent.KEYCODE_DPAD_UP) {
            if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                if (hasTiles) {
                    chrome.hideRemoteFocus();
                    setRemoteOwner(OWNER_TILE, "chrome up");
                    d.desk.remoteSetFocus(d.desk.remoteTile, true);
                } else if (d != null && d.desk != null && d.desk.remoteTileLoaded()) {
                    // 空桌面：底座底栏 Up → VD 顶部“整理首页”；按 OK 只提示没有图标，不进入整理。
                    chrome.hideRemoteFocus();
                    d.desk.remoteFocusManage(true);
                    setRemoteOwner(OWNER_TILE, "chrome up -> manage empty");
                } else {
                    chrome.showRemoteFocus(chrome.remoteFocusHandler());
                }
            }
            return action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (action == KeyEvent.ACTION_DOWN) chrome.showRemoteFocus(chrome.remoteFocusHandler());
            return action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP;
        }
        return chrome.handleRemoteKey(ev);
    }

    /** 桌面模式的返回统一走这里：第一次仅提示并启动2秒窗口，窗口内第二次才打开退出投屏二次确认。 */
    void handleDesktopBackExit(String source, boolean revealRing) {
        long now = SystemClock.uptimeMillis();
        if (revealRing) chrome.showRemoteFocus(chrome.remoteFocusHandler());
        if (castExitBackArmedUntil > 0L && now <= castExitBackArmedUntil) {
            Log.i("Y700Nav", "desktop back second press within 2s source=" + source);
            openCastExitConfirm(source + " twice within 2s");
        } else {
            castExitBackArmedUntil = now + CAST_EXIT_BACK_WINDOW_MS;
            toast("再次按返回键可退出投屏");
            Log.i("Y700Nav", "back armed source=" + source + ": press/click again within 2000ms (until=" + castExitBackArmedUntil + ")");
        }
    }

    void openCastExitConfirm(String why) {
        castExitBackArmedUntil = 0L;
        remoteTileOkHeld = false;
        if (tvFloatDockVisible) hideTvFloatDock("exit confirm");
        exitConfirmPrevOwner = remoteOwner;
        chrome.openExitConfirm();
        Log.i("Y700Nav", "cast exit confirm requested reason=" + why + "; default=focus_continue prevOwner=" + OWNER_NAMES[exitConfirmPrevOwner]);
    }

    /** 真正确认退出投屏后才允许执行原来的断开逻辑；并清理虚拟屏任务。 */
    void onCastExitConfirmed() {
        Log.i("Y700Nav", "cast exit CONFIRMED by user");
        exitCastPrepared = true;
        try {
            stopCasting("已断开扩展投送");
        } finally {
            exitCastPrepared = false;
        }
    }

    void onCastExitCanceled() {
        if (!casting) return;
        castExitBackArmedUntil = 0L;
        // 从 App 内悬浮 Dock 打开确认框后取消：回到原 App 路由（不留在 chrome），并收起焦点白环。
        if (exitConfirmPrevOwner == OWNER_APP) {
            exitConfirmPrevOwner = OWNER_NONE;
            chrome.hideRemoteFocus();
            setRemoteOwner(OWNER_APP, "exit cast canceled -> app");
        } else {
            exitConfirmPrevOwner = OWNER_NONE;
            setRemoteOwner(OWNER_CHROME, "exit cast canceled");
        }
        Log.i("Y700Nav", "cast exit canceled; continue casting owner=" + OWNER_NAMES[remoteOwner]);
    }

    /** 统一 App 路由入口：判定模式并同步切换指针控制器；TV_NATIVE/UNCONFIGURED 不启动指针。 */
    AppInputRouter.Route enterAppRoute(String pkg, String cls, String label, String source) {
        AppInputRouter.Route r = AppInputRouter.enterApp(this, pkg, cls, label, source);
        if (pointer != null) {
            if (r.mode == AppInputRouter.MODE_POINTER) pointer.activate(r.label);
            else pointer.deactivate("route=" + r.modeName());
        }
        return r;
    }

    void leaveAppRoute(String why) {
        if (pointer != null) pointer.deactivate(why);
        AppInputRouter.clear(this, why);
    }

    /** 所有进入 owner=APP 的按键统一先问 AppInputRouter：原生透传 / 未配置兜底 / 未来指针与语义引擎。 */
    boolean forwardKeyToVd(KeyEvent ev) {
        int code = ev.getKeyCode(), action = ev.getAction();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER) return false;
        AppInputRouter.Route route = AppInputRouter.active();
        int mode = route == null ? AppInputRouter.MODE_UNCONFIGURED : route.mode;
        if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
            Log.i(AppInputRouter.TAG, "routeKey app=" + (route == null ? "?" : route.label)
                    + " pkg=" + (route == null ? "?" : route.pkg) + " mode=" + AppInputRouter.MODE_NAMES[mode]
                    + " handler=" + (route == null ? "legacy_no_active_route" : route.handlerName())
                    + " keycode=" + code);
        }
        if (mode == AppInputRouter.MODE_TV_NATIVE || mode == AppInputRouter.MODE_UNCONFIGURED) {
            // TV_NATIVE 正常原生透传；UNCONFIGURED 尚未由用户选模式，暂沿用旧透传作为兼容兜底，不宣称已适配。
            if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                Bridge.send("key " + code + " " + ev.getMetaState());
                Log.i("Y700Nav", "forward keycode=" + code + " -> VD app (route=" + AppInputRouter.MODE_NAMES[mode] + ")");
            }
            return action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP;
        }
        // POINTER / SEMANTIC 的路由分支已固定；对应引擎尚未接入前只消费，绝不把未翻译的原始键伪装成原生支持。
        if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
            Log.i(AppInputRouter.TAG, "routeKey pending engine mode=" + AppInputRouter.MODE_NAMES[mode]
                    + " keycode=" + code + " consumed without native fallback");
        }
        return action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP;
    }

    void enterBaseRemote(DeskActivity d, String why) {
        if (!casting || d == null || d.desk == null || !d.desk.remoteTileLoaded()) return;
        remoteTileOkHeld = false;
        if (d.desk.remoteTileCount() > 0) {
            d.desk.remoteSetFocus(d.desk.remoteTile, true);
            chrome.hideRemoteFocus();
            setRemoteOwner(OWNER_TILE, why);
        } else {
            d.desk.remoteHide();
            chrome.showRemoteFocus(3);
            setRemoteOwner(OWNER_CHROME, why + " empty->apps");
        }
    }

    void onDeskReady(DeskActivity d) {
        if (!casting || d == null || d.desk == null || !d.desk.remoteTileLoaded()) return;
        vdThirdPartyForeground = false;
        leaveAppRoute("desk_ready");
        Bridge.send("overlay_capture off");
        if (remoteOwner == OWNER_STARTING || remoteOwner == OWNER_RETURNING || remoteOwner == OWNER_APP) {
            enterBaseRemote(d, "desk ready");
        } else if (remoteOwner == OWNER_TILE) {
            if (d.desk.remoteTileCount() > 0) {
                d.desk.remoteSetFocus(d.desk.remoteTile, true);
                chrome.hideRemoteFocus();
            } else {
                // 整理模式移除最后一个图标：自动退出整理，正常空桌面回到底栏“应用”。
                enterBaseRemote(d, "desk ready no tiles after change");
            }
        }
    }

    void onDeskTileLaunched(DeskActivity d, Object tile) {
        if (!casting) return;
        castExitBackArmedUntil = 0L;
        vdThirdPartyForeground = true;
        remoteTileOkHeld = false;
        if (tile instanceof DeskActivity.Tile) {
            DeskActivity.Tile t = (DeskActivity.Tile) tile;
            enterAppRoute(t.pkg, t.cls, t.label, "desk_tile");
        }
        if (d != null && d.desk != null) d.desk.remoteHide();
        chrome.hideRemoteFocus();
        setRemoteOwner(OWNER_APP, "third-party TV app launched");
    }

    void onDeskFingerDown(DeskActivity d, int tileIndex) {
        if (!casting || d == null || d.desk == null) return;
        castExitBackArmedUntil = 0L;
        if (tileIndex >= 0 && d.desk.remoteTileCount() > 0) d.desk.remoteTile = tileIndex;
        if (d.desk.remoteTileCount() > 0) {
            remoteTileOkHeld = false;
            chrome.hideRemoteFocus();
            setRemoteOwner(OWNER_TILE, "finger on VD desktop");
        }
    }

    void onChromeFingerDown(int h) {
        if (!casting) return;
        if (chrome != null) chrome.onChromeFingerDown(h); // 同步手指落点到 CastChrome.remoteFocus，并隐藏遥控白环
        // 连续点底栏“返回”按钮（handler=0）要保留第一次的2秒确认窗口；触摸其他底栏按钮才清除。
        if (h != 0) castExitBackArmedUntil = 0L;
        remoteTileOkHeld = false;
        if (DeskActivity.current != null && DeskActivity.current.desk != null) DeskActivity.current.desk.remoteHide();
        setRemoteOwner(OWNER_CHROME, "finger on host chrome");
    }

    // ---------------- 主界面 ----------------
    final HomeView.Listener homeListener = new HomeView.Listener() {
        @Override
        public void onStart() {
            startCasting();
        }

        @Override
        public void onExtConsole() {
            startExtConsole();
        }

        @Override
        public void onResolution(int idx) {
            resolutionIdx = idx;
            prefs.edit().putInt("res", idx).apply();
            refreshHome();
        }

        @Override
        public void onFrameLimit(int hz) {
            int v = hz == 30 || hz == 120 ? hz : 60;
            if (frameLimitHz == v) return;
            frameLimitHz = v;
            prefs.edit().putInt("frame_limit_hz", v).apply();
            log("frame limit -> " + v + "Hz (native VD refresh; next cast)");
            refreshHome();
        }

        @Override
        public void onKeepAwake() {
            keepAwake = !keepAwake;
            prefs.edit().putBoolean("keep_awake", keepAwake).apply();
            applyKeepScreenOn();
            resetCastIdleTimer();
            refreshHome();
        }

        @Override
        public void onRotateUi() {
            toggleUiOrientation();
        }

        @Override
        public void onExitConfirmed() {
            exitAppCompletely();
        }
    };

    /** 首页二次确认“是”：守护先结束虚拟屏全部任务并释放虚拟屏，宿主移除任务后结束自身进程。 */
    void exitAppCompletely() {
        log("exit confirmed: cleanup VD tasks + release VD + terminate host");
        h.removeCallbacks(castTick);
        h.removeCallbacks(homeTick);
        h.removeCallbacks(castScreenIdle);
        h.removeCallbacks(dbgBeat);
        Bridge.connect(getApplicationContext());
        Bridge.send("exit_cleanup");
        Mirror m = mirror;
        mirror = null;
        if (m != null) m.stop();
        try {
            finishAndRemoveTask();
        } catch (Throwable t) {
            finish();
        }
        h.postDelayed(() -> {
            Log.i(TAG, "exit confirmed: kill host pid=" + android.os.Process.myPid());
            android.os.Process.killProcess(android.os.Process.myPid());
        }, 450);
    }

    // ---------------- 平板宿主 UI 手动翻转（仅两个横屏方向互换，不改电视/VD） ----------------
    void applyUiOrientation() {
        try {
            setRequestedOrientation(uiReversed
                    ? ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
                    : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        } catch (Throwable t) {
            Log.e(TAG, "set orientation fail", t);
        }
    }

    void toggleUiOrientation() {
        uiReversed = !uiReversed;
        prefs.edit().putBoolean("ui_reverse", uiReversed).apply();
        applyUiOrientation();
        log("UI rotate -> " + (uiReversed ? "reverse landscape(180)" : "normal landscape(0)") + "; TV/VD unchanged");
        h.postDelayed(() -> {
            if (!casting) refreshHome();
            updateChrome();
        }, 220);
    }

    void applyKeepScreenOn() {
        // 投送期间始终先由本 App 管理亮屏窗口：常亮开=不自动休眠；常亮关=2分钟空闲计时到点后主动 host_sleep。
        // 非投送状态不持有亮屏标志，首页遵循系统息屏策略。
        if (casting) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    void acquireCastWakeLock() {
        try {
            if (castWakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                castWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "y700:cast-screen-off");
                castWakeLock.setReferenceCounted(false);
            }
            if (!castWakeLock.isHeld()) castWakeLock.acquire();
        } catch (Throwable t) {
            log("acquireCastWakeLock fail " + t);
        }
    }

    void releaseCastWakeLock() {
        try {
            if (castWakeLock != null && castWakeLock.isHeld()) castWakeLock.release();
        } catch (Throwable ignored) {
        }
    }

    final Runnable castScreenIdle = new Runnable() {
        @Override
        public void run() {
            if (!casting || keepAwake || screenIsOff) return;
            log("cast idle " + (CAST_IDLE_SLEEP_MS / 1000) + "s -> sleep host screen; virtual display/playback keep running");
            sleepHostNow(false);
        }
    };

    void resetCastIdleTimer() {
        h.removeCallbacks(castScreenIdle);
        if (casting && !keepAwake && !screenIsOff) h.postDelayed(castScreenIdle, CAST_IDLE_SLEEP_MS);
    }

    /** 遥控器电源键：只切换软件假息屏，与 Dock「立即息屏」共用 sleepHostNow / wakeFromSoftScreenOff。 */
    void onRemotePowerKey() {
        if (!casting) {
            log("remote power ignored: not casting");
            return;
        }
        if (softScreenOff) {
            log("remote power -> leave app blackout (toggle OFF)");
            wakeFromSoftScreenOff("remote power key");
        } else if (!screenIsOff) {
            log("remote power -> enter app blackout (toggle ON)");
            sleepHostNow("remote power key");
        } else {
            log("remote power ignored: system screen off but softScreenOff=false");
        }
    }

    void sleepHostNow(boolean manual) {
        sleepHostNow(manual ? "button" : "idle timeout");
    }

    void sleepHostNow(String source) {
        if (!casting || screenIsOff) return;
        if (tvFloatDockVisible) hideTvFloatDock("sleep " + source);
        h.removeCallbacks(castScreenIdle);
        // 纯应用层：全屏纯黑遮罩 + 仅本窗口 brightness=0；系统 Awake，VD/解码/GL 预览/电视输出/触控硬件全部正常。
        // 遥控器电源键、Dock「立即息屏」、2 分钟空闲超时都走这一条路径。
        screenIsOff = true;
        softScreenOff = true;
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            savedWindowBrightness = lp.screenBrightness;
            lp.screenBrightness = 0f;
            getWindow().setAttributes(lp);
        } catch (Throwable t) {
            log("blackout set brightness fail " + t);
        }
        if (blackoutView != null) blackoutView.setVisibility(View.VISIBLE);
        // Preview SurfaceView 是独立合成层，会穿透普通 View 遮罩；黑屏时同时隐藏它（也隐藏仅电视占位），电视输出仍持续。
        refreshOnlyTvUi("blackout " + source);
        log("app blackout ON (" + source + "); system/VD/TV/decoder untouched");
    }

    void restoreWindowBrightness() {
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = savedWindowBrightness;
            getWindow().setAttributes(lp);
        } catch (Throwable t) {
            log("blackout restore brightness fail " + t);
        }
        savedWindowBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
    }

    void wakeFromSoftScreenOff() {
        wakeFromSoftScreenOff("touch");
    }

    void wakeFromSoftScreenOff(String source) {
        if (!softScreenOff) return;
        softScreenOff = false;
        screenIsOff = false;
        if (blackoutView != null) blackoutView.setVisibility(View.GONE);
        restoreWindowBrightness();
        refreshOnlyTvUi("wake " + source);
        log(source + " on blackout -> hide overlay + restore preview/window brightness; casting unchanged");
        resetCastIdleTimer();
        updateChrome();
    }

    void restorePanelIfSoftOff(String why) {
        if (!softScreenOff) return;
        softScreenOff = false;
        screenIsOff = false;
        if (blackoutView != null) blackoutView.setVisibility(View.GONE);
        restoreWindowBrightness();
        refreshOnlyTvUi("restore panel " + why);
        log("restore from app blackout (" + why + ")");
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev != null && ev.getActionMasked() == MotionEvent.ACTION_DOWN && casting) {
            if (softScreenOff) {
                // 黑屏状态下第一下触摸只负责点亮屏幕，不穿透成点击；亮后重新开始2分钟计时。
                wakeFromSoftScreenOff();
                return true;
            }
            if (!screenIsOff && !keepAwake) {
                // 任何触屏操作（预览触控、控制栏、应用中心）都重置2分钟空闲计时。
                resetCastIdleTimer();
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    void refreshHome() {
        Display ext = findExternal();
        Display d0 = getWindowManager().getDefaultDisplay();
        DisplayMetrics m0 = new DisplayMetrics();
        d0.getRealMetrics(m0);
        String mainRes = m0.widthPixels + " × " + m0.heightPixels;
        String mainDpi = m0.densityDpi + " dpi";
        String extTitle = "外接显示器", extId = "", extLine1 = "";
        if (ext != null) {
            DisplayMetrics me = new DisplayMetrics();
            ext.getRealMetrics(me);
            float hz = 60f;
            try {
                if (ext.getMode() != null) hz = ext.getMode().getRefreshRate();
            } catch (Throwable ignored) {
            }
            extTitle = ext.getName() + " · 16:9";
            extId = "Display " + ext.getDisplayId();
            extLine1 = me.widthPixels + " × " + me.heightPixels + " · " + Math.round(hz) + "Hz · 已就绪";
        }
        home.update(resolutionIdx, frameLimitHz, keepAwake, ext != null, Bridge.isConnected(),
                mainRes, mainDpi, extTitle, extId, extLine1);
    }

    final Runnable homeTick = new Runnable() {
        @Override
        public void run() {
            if (!casting) refreshHome();
            h.postDelayed(this, 1500);
        }
    };

    // ---------------- 电视输出热插拔 ----------------
    // 只负责外接屏 Presentation 的挂载/摘除；虚拟屏由 Mirror 独立持有，绝不因电视端断开而停止。
    void attachTvPresentation() {
        Display ext = findExternal();
        if (!casting || ext == null) return;
        int did = ext.getDisplayId();
        if (tvPres != null && tvDisplayId == did) return;
        if (tvPres != null) detachTvPresentation("switch display " + tvDisplayId + "->" + did);
        tvReady = false;
        tvSurface = null;
        tvDisplayId = did;
        try {
            Context ctx = createDisplayContext(ext);
            TvPresentation p = new TvPresentation(ctx, ext);
            tvPres = p;
            p.show();
            syncTvOverlay(true);
            log("Presentation.show ok display=" + did + " (virtual display untouched)");
        } catch (Throwable t) {
            Log.e(TAG, "Presentation fail", t);
            log("Presentation attach fail display=" + did + " " + t + " -> keep casting");
            tvPres = null;
            tvDisplayId = -1;
            tvReady = false;
            tvSurface = null;
            if (mirror != null) mirror.setTvSurface(null, 0, 0);
            refreshOnlyTvUi("presentation attach fail");
        }
    }

    void detachTvPresentation(String why) {
        if (tvFloatDockVisible) clearTvFloatDockState("tv detached " + why);
        TvPresentation old = tvPres;
        tvPres = null;
        tvDisplayId = -1;
        tvReady = false;
        tvSurface = null;
        if (mirror != null) mirror.setTvSurface(null, 0, 0);
        if (old != null) {
            try { old.dismiss(); } catch (Throwable ignored) { }
        }
        // 拔线/电视输出失效：无论开关之前是否打开，立即恢复平板预览并置灰开关。
        refreshOnlyTvUi("tv detached " + why);
        if (casting) log("TV output detached (" + why + "); casting/VD continues on preview");
    }

    // ---------------- 投送 ----------------
    void startCasting() {
        if (casting) return;
        Display ext = findExternal(); // 不再强制要求外接屏：无线缆时进入"仅预览"模式
        Bridge.connect(getApplicationContext());
        // 请守护进程把它的 Binder 交过来（用于创建受信任虚拟屏）
        Bridge.send("need_binder");
        // 沿用上次保存的 HDMI 增强档位；守护仅在检测到 HDMI 音频输出时实际启用，拔出自动旁路。
        if (hdmiBoostDb > 0) Bridge.send("hdmi_boost " + hdmiBoostDb);
        // 旁路充电开关已打开时，每次投送自动请求开启；有充电时即默认旁路。
        if (bypassOn) Bridge.send("bypass 1");
        casting = true;
        onlyTvEnabled = false; // 每次投送默认关闭“仅电视”
        leaveAppRoute("start_casting");
        castExitBackArmedUntil = 0L;
        exitCastPrepared = false;
        h.removeCallbacks(menuLongTask);
        menuHeld = false; menuLongFired = false;
        h.removeCallbacks(homeLongTask);
        h.removeCallbacks(tvFloatDockTick);
        homePressHeld = false; homeLongFired = false;
        tvFloatDockVisible = false; tvFloatDockUntil = 0L;
        exitConfirmPrevOwner = OWNER_NONE;
        remoteTileOkHeld = false;
        vdThirdPartyForeground = false;
        remoteOwner = OWNER_NONE;
        chrome.hideRemoteFocus();
        if (DeskActivity.current != null && DeskActivity.current.desk != null) DeskActivity.current.desk.remoteHide();
        setRemoteOwner(OWNER_STARTING, "start casting");
        screenIsOff = false;
        softScreenOff = false;
        applyKeepScreenOn();
        resetCastIdleTimer();
        previewReady = false;
        tvReady = false;
        tvSurface = null;
        tvDisplayId = -1;
        vdId = -1;
        panel.setVisibility(View.GONE);
        cursorView.clear();
        updateChrome();
        home.setVisibility(View.GONE);
        castRoot.setVisibility(View.VISIBLE);
        hideSystemBars();
        setBeat(false); // 投送中本来就持续渲染
        panel.prepare(); // 预热应用列表，第一次点"应用"立刻出
        log("startCasting ext=" + (ext == null ? "none(preview-only)" : String.valueOf(ext.getDisplayId())) + " res=" + resolutionIdx + " vdHz=" + frameLimitHz + " input=" + inputMode);
        if (ext != null) {
            attachTvPresentation();
        } else {
            log("startCasting: no external display -> preview-only mode (virtual display + tablet preview + touch inject)");
        }
        h.removeCallbacks(castTick);
        h.postDelayed(castTick, 1000);
        h.removeCallbacks(tvOverlayWatch);
        h.postDelayed(tvOverlayWatch, 100);
        if (parkedView != null) parkedView.setVisibility(View.GONE); // 起播先正常建预览/VD；仅电视默认关
        if (previewSv != null && previewSv.getVisibility() != View.VISIBLE) previewSv.setVisibility(View.VISIBLE);
        if (previewSv.getHolder().getSurface() != null && previewSv.getHolder().getSurface().isValid()) {
            previewReady = true;
            maybeStartMirror();
        }
        refreshOnlyTvUi("startCasting");
    }

    void maybeStartMirror() {
        if (!casting || mirror != null || !previewReady) return;
        int w = resolutionIdx == 2 ? 3840 : (resolutionIdx == 1 ? 1920 : 2560);
        int h = resolutionIdx == 2 ? 2160 : (resolutionIdx == 1 ? 1080 : 1440);
        int dpi = resolutionIdx == 2 ? 480 : (resolutionIdx == 1 ? 240 : 320);
        mirror = new Mirror(dm, this, w, h, dpi, frameLimitHz);
        mirror.start();
        if (tvSurface != null && tvReady) mirror.setTvSurface(tvSurface, tvW, tvH);
        SurfaceHolder ph = previewSv.getHolder();
        int pw = ph.getSurfaceFrame().width(), phh = ph.getSurfaceFrame().height();
        if (pw <= 0) {
            pw = previewSv.getWidth();
            phh = previewSv.getHeight();
        }
        mirror.setPreviewSurface(ph.getSurface(), pw, phh);
    }

    void stopCasting(String msg) {
        if (!casting) return;
        log("stopCasting " + (msg == null ? "" : msg));
        ComposePump.stop();
        if (tvFloatDockVisible) clearTvFloatDockState("stop casting");
        h.removeCallbacks(tvFloatDockTick);
        h.removeCallbacks(homeLongTask);
        homePressHeld = false; homeLongFired = false;
        exitConfirmPrevOwner = OWNER_NONE;
        casting = false;
        onlyTvEnabled = false;
        leaveAppRoute("stop_casting");
        castExitBackArmedUntil = 0L;
        h.removeCallbacks(menuLongTask);
        menuHeld = false; menuLongFired = false;
        remoteTileOkHeld = false;
        vdThirdPartyForeground = false;
        setRemoteOwner(OWNER_NONE, "stop casting");
        chrome.hideRemoteFocus();
        if (DeskActivity.current != null && DeskActivity.current.desk != null) DeskActivity.current.desk.remoteHide();
        h.removeCallbacks(castTick);
        h.removeCallbacks(castScreenIdle);
        h.removeCallbacks(tvOverlayWatch);
        tvOverlayMode = 0;
        cancelTvVolumeOsd("stopCasting");
        hideBoostHint("stopCasting");
        restorePanelIfSoftOff("stopCasting");
        releaseCastWakeLock();
        panel.setVisibility(View.GONE);
        cursorView.clear();
        cursorView.setVisibility(View.GONE);
        final int oldVd = vdId;
        if (oldVd > 0) Bridge.send("vd_clean " + oldVd);
        Bridge.send("hdmi_boost 0");
        Bridge.send("id -1");
        Mirror m = mirror;
        mirror = null;
        if (m != null) {
            // 给守护进程留出清理虚拟屏任务的时间，再销毁虚拟屏
            if (oldVd > 0) h.postDelayed(m::stop, 350);
            else m.stop();
        }
        // 显式断开：清理电视输出（镜像即将 stop）
        TvPresentation oldPres = tvPres;
        tvPres = null;
        tvDisplayId = -1;
        if (oldPres != null) {
            try { oldPres.dismiss(); } catch (Throwable ignored) { }
        }
        previewReady = false;
        tvReady = false;
        tvSurface = null;
        vdId = -1;
        castRoot.setVisibility(View.GONE);
        home.setVisibility(View.VISIBLE);
        home.onHomeShown();
        applyKeepScreenOn();
        refreshHome();
        refreshBeat();
        if (msg != null) toast(msg);
    }

    // ---------------- 直出控制台（extMode）具体实现 ----------------
    final ExtAppPanel.Listener extPanelListener = new ExtAppPanel.Listener() {
        @Override public void onPick(String pkg, String cls, String label) {
            onExtLaunchPick(pkg, cls, label);
        }
        @Override public void onClose() {
            closeExtPicker();
        }
    };

    void startExtConsole() {
        if (extMode) return;
        Display ext = findExternal();
        if (ext == null) {
            toast("请先插上 HDMI 显示器");
            return;
        }
        if (casting) {
            // 正在旧虚拟屏投送：先停旧投送再进直出（延时 450ms 等旧清理走完）
            stopCasting("switch to ext direct");
            h.postDelayed(this::startExtConsole, 450);
            return;
        }
        extMode = true;
        refreshExtDisplayInfo();
        Bridge.connect(getApplicationContext());
        Bridge.send("need_binder");
        Bridge.send("inj_disp " + extDispId);

        extCastPkg = null;
        extCastLabel = null;
        extLaunching = false;
        extInputMode = 0;
        screenIsOff = false;
        softScreenOff = false;

        home.setVisibility(View.GONE);
        castRoot.setVisibility(View.VISIBLE);
        previewSv.setVisibility(View.VISIBLE);
        extPreviewSv.setVisibility(View.VISIBLE);
        fitPreview16x9();
        panel.setVisibility(View.GONE);
        chrome.hideRemoteFocus();
        chrome.setExtMode(true, false);
        setBeat(false);
        hideSystemBars();

        // 让显示器空闲时停在 ZUI 原生扩展桌面（画中画抑制在守护 extHome 内处理）
        Bridge.send("ext_home " + extDispId);
        extPreview.setSource(extDispId, 0, 0, 15);
        extPreview.setPaused(false);
        extPreview.start();

        openExtPicker(); // 进控制台先给出可选应用列表，用户关掉即可只看桌面预览
        h.removeCallbacks(extTick);
        h.postDelayed(extTick, 400);
        log("enter ext console displayId=" + extDispId + " mode=" + extModeW + "x" + extModeH + "@" + Math.round(extHz));
    }

    void refreshExtDisplayInfo() {
        if (dm == null) dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        ExtScreen.Info info = ExtScreen.read(dm);
        if (info == null) return;
        boolean dispChanged = extDispId != info.displayId;
        extDispId = info.displayId;
        extName = info.name;
        extModeW = info.modeW;
        extModeH = info.modeH;
        extLogicalW = info.logicalW;
        extLogicalH = info.logicalH;
        extHz = info.hz;
        if (dispChanged && extMode) {
            Bridge.send("inj_disp " + extDispId);
            if (extPreview != null) extPreview.setSource(extDispId, 0, 0, extCastPkg != null ? 60 : 15);
            log("ext display rebind d=" + extDispId + " " + extModeW + "x" + extModeH);
        }
        if (extPanel != null && extPanel.getVisibility() == View.VISIBLE) {
            extPanel.setSubtitle(extName + " · " + extModeW + "×" + extModeH);
        }
    }

    void openExtPicker() {
        if (!extMode || extPanel == null) return;
        extPanel.setSubtitle(extName + " · " + extModeW + "×" + extModeH);
        extPanel.open();
        if (extPreview != null) extPreview.setFps(10);
    }

    void closeExtPicker() {
        if (extPanel != null) extPanel.setVisibility(View.GONE);
        if (extPreview != null) extPreview.setFps(extCastPkg != null ? 60 : 15);
    }

    void onExtLaunchPick(String pkg, String cls, String label) {
        if (!extMode || extDispId <= 0) return;
        String prevPkg = extCastPkg;
        closeExtPicker();
        extLaunching = true;
        extLaunchStartMs = SystemClock.uptimeMillis();
        extLaunchToken = System.currentTimeMillis();
        extCastPkg = pkg;
        extCastLabel = label;
        Bridge.connect(getApplicationContext());
        Bridge.send("inj_disp " + extDispId);
        Bridge.send("ext_cast " + extLaunchToken + " " + extDispId + " " + pkg + " " + cls
                + " " + (prevPkg == null ? "-" : prevPkg));
        if (extPreview != null) extPreview.setFps(60);
        log("ext pick cast pkg=" + pkg + " cls=" + cls + " prev=" + prevPkg + " token=" + extLaunchToken);
        toast("正在投放到显示器：" + label);
    }

    void extGoHome(String why) {
        if (!extMode) return;
        extLaunching = false;
        extCastPkg = null;
        extCastLabel = null;
        Bridge.send("ext_home " + extDispId);
        if (extPreview != null) extPreview.setFps(15);
        log("extGoHome " + why);
    }

    void onExtChromeBack() {
        if (extPanel != null && extPanel.getVisibility() == View.VISIBLE) closeExtPicker();
        else Bridge.send("key 4"); // 注入目标已被 inj_disp 设为 extDispId
    }

    void onExtBackPressed() {
        if (extPanel != null && extPanel.getVisibility() == View.VISIBLE) {
            closeExtPicker();
            return;
        }
        if (extCastPkg != null || extLaunching) {
            // S2 时系统 Back = 结束本次投放回 S1（不把平板 App 直接退掉）
            if (extCastPkg != null) Bridge.send("vd_close " + extDispId + " " + extCastPkg);
            h.postDelayed(() -> { if (extMode) Bridge.send("ext_home " + extDispId); }, 300);
            extLaunching = false;
            extCastPkg = null;
            extCastLabel = null;
            if (extPreview != null) extPreview.setFps(15);
            log("ext back from S2 -> S1");
            return;
        }
        exitExtConsole("back in S1");
    }

    void exitExtConsole(String why) {
        if (!extMode) return;
        log("exitExtConsole " + why);
        h.removeCallbacks(extTick);
        if (extPreview != null) extPreview.setPaused(true);
        if (extPreviewSv != null) extPreviewSv.setVisibility(View.GONE);
        if (extPanel != null) extPanel.setVisibility(View.GONE);
        if (extDispId > 0) {
            Bridge.send("ext_clean " + extDispId);
            Bridge.send("ext_home " + extDispId);
        }
        Bridge.send("inj_disp -1"); // 恢复注入目标默认（不残留打到外接屏）
        extMode = false;
        extCastPkg = null;
        extCastLabel = null;
        extLaunching = false;
        chrome.setExtMode(false, false);
        chrome.hideRemoteFocus();
        castRoot.setVisibility(View.GONE);
        home.setVisibility(View.VISIBLE);
        home.onHomeShown();
        refreshHome();
        refreshBeat();
        hideSystemBars();
    }

    void toggleExtInputMode() {
        if (!extMode) return;
        extInputMode = extInputMode == 0 ? 1 : 0;
        chrome.setExtMode(true, extInputMode == 1);
        if (extInputMode == 1) {
            // 进入触控板模式：先让鼠标悬停在外接屏中心，系统光标跟随 mm 显示在显示器上
            extTpCurEx = extLogicalW * 0.5f;
            extTpCurEy = extLogicalH * 0.5f;
            Bridge.sendQuiet(String.format(Locale.US, "mm %.1f %.1f", extTpCurEx, extTpCurEy));
            toast("触控板模式：滑动移光标，单指点按，双指滑动滚轮");
        } else {
            toast("直接触控模式：点按预览画面即点显示器");
        }
    }

    boolean onExtPreviewTouch(View v, MotionEvent ev) {
        if (!extMode || extDispId <= 0) return true;
        int action = ev.getActionMasked();
        int vw = Math.max(1, v.getWidth()), vh = Math.max(1, v.getHeight());
        if (extInputMode == 0) {
            // 多指直接触控：mt <action> <idx> <dt> <et> <n> <x0> <y0> <pid0> ...
            if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE
                    && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL
                    && action != MotionEvent.ACTION_POINTER_DOWN && action != MotionEvent.ACTION_POINTER_UP) return true;
            int n = ev.getPointerCount();
            if (n <= 0 || n > 10) return true;
            StringBuilder sb = new StringBuilder();
            sb.append("mt ").append(action).append(' ').append(ev.getActionIndex()).append(' ')
                    .append(ev.getDownTime()).append(' ').append(ev.getEventTime()).append(' ').append(n);
            for (int i = 0; i < n; i++) {
                float[] xy = ExtPreviewSession.mapToExt(ev.getX(i), ev.getY(i), vw, vh, extLogicalW, extLogicalH);
                sb.append(' ').append(String.format(Locale.US, "%.1f %.1f %d", xy[0], xy[1], ev.getPointerId(i)));
            }
            Bridge.sendQuiet(sb.toString());
            return true;
        }

        // 触控板模式：单指相对移动 mm、短点按 mc、双指上下 ms
        if (action == MotionEvent.ACTION_DOWN) {
            float[] p = ExtPreviewSession.mapToExt(ev.getX(), ev.getY(), vw, vh, extLogicalW, extLogicalH);
            extTpPrevX = p[0]; extTpPrevY = p[1];
            extTpDownX = p[0]; extTpDownY = p[1];
            extTpDownMs = ev.getEventTime();
            extTpMoved = false;
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (ev.getPointerCount() >= 2) {
                float[] a = ExtPreviewSession.mapToExt(ev.getX(0), ev.getY(0), vw, vh, extLogicalW, extLogicalH);
                float[] b = ExtPreviewSession.mapToExt(ev.getX(1), ev.getY(1), vw, vh, extLogicalW, extLogicalH);
                float avgY = (a[1] + b[1]) * 0.5f;
                float dy = avgY - extTpPrevY;
                extTpPrevY = avgY;
                if (Math.abs(dy) > 2f) {
                    Bridge.sendQuiet(String.format(Locale.US, "ms %.1f %.1f %.3f 0", extTpCurEx, extTpCurEy, dy * 0.008f));
                }
                return true;
            }
            float[] p = ExtPreviewSession.mapToExt(ev.getX(), ev.getY(), vw, vh, extLogicalW, extLogicalH);
            float dx = p[0] - extTpPrevX, dy = p[1] - extTpPrevY;
            extTpPrevX = p[0]; extTpPrevY = p[1];
            if (Math.hypot(p[0] - extTpDownX, p[1] - extTpDownY) > extLogicalW * 0.006f) extTpMoved = true;
            extTpCurEx = Math.max(0f, Math.min(extLogicalW - 1f, extTpCurEx + dx * 1.3f));
            extTpCurEy = Math.max(0f, Math.min(extLogicalH - 1f, extTpCurEy + dy * 1.3f));
            Bridge.sendQuiet(String.format(Locale.US, "mm %.1f %.1f", extTpCurEx, extTpCurEy));
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            if (!extTpMoved && ev.getEventTime() - extTpDownMs < 350) {
                Bridge.sendQuiet(String.format(Locale.US, "mc %.1f %.1f", extTpCurEx, extTpCurEy));
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) return true;
        return true;
    }

    private String readFileFirstLine(String name) {
        java.io.File f = new java.io.File(getFilesDir(), name);
        if (!f.exists()) return null;
        try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f))) {
            return br.readLine();
        } catch (Throwable t) { return null; }
    }

    private String readFirstExtTaskPkg() {
        java.io.File f = new java.io.File(getFilesDir(), "tasks.txt");
        if (!f.exists()) return null;
        try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f))) {
            String line = br.readLine(); // ok <ts> <displayId>
            if (line == null) return null;
            String[] hp = line.trim().split("\\s+");
            if (hp.length < 3 || !String.valueOf(extDispId).equals(hp[2])) return null;
            String ts = hp[1];
            try { if (Long.parseLong(ts) < extLaunchDoneMs) return null; } catch (Throwable t) { return null; }
            while ((line = br.readLine()) != null) {
                if (line.startsWith("task ")) {
                    String[] p = line.trim().split("\\s+");
                    return p.length >= 3 ? p[2] : null;
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    final Runnable extTick = new Runnable() {
        @Override public void run() {
            if (!extMode) return;
            Perf.sample(getApplicationContext());
            int wantFps = extCastPkg != null ? 60 : (extPanel.getVisibility() == View.VISIBLE ? 10 : 15);
            if (extPreview != null) extPreview.setFps(wantFps);
            float fps = extPreview != null ? extPreview.fps : 0f;
            float workMs = extPreview != null ? (extPreview.avgCapMs + extPreview.avgDrawMs) : 0f;
            chrome.setState(extModeW + "×" + extModeH, Math.round(extHz) + "Hz", fps, workMs,
                    Perf.gpu, Perf.cpu, Perf.bypass, chrome.memUsed, chrome.memTotal, extCastPkg != null ? 60 : 30);

            long nowUp = SystemClock.uptimeMillis();
            if (extPreview != null && extPreview.secure && nowUp - lastSecureToastMs > 12000) {
                lastSecureToastMs = nowUp;
                toast("该内容受版权保护，平板不显示预览（显示器画面正常）");
            }

            // 1) 投放启动结果轮询
            if (extLaunching) {
                String line = readFileFirstLine("ext_launch.txt");
                if (line != null) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length >= 9) {
                        long tok = Long.parseLong(p[1]);
                        if (tok == extLaunchToken) {
                            int ok = Integer.parseInt(p[3]);
                            if (ok == 1) {
                                extLaunching = false;
                                extLaunchDoneMs = System.currentTimeMillis();
                                log("ext launch OK pkg=" + extCastPkg + " bounds=" + p[5] + "," + p[6] + " " + p[7] + "x" + p[8]);
                            } else if (ok == 0) {
                                extLaunching = false;
                                extCastPkg = null;
                                extCastLabel = null;
                                if (extPreview != null) extPreview.setFps(15);
                                toast("该应用未能全屏投到显示器（已回桌面，可换其它应用）");
                                Bridge.send("ext_home " + extDispId);
                            }
                        }
                    }
                }
                if (extLaunching && nowUp - extLaunchStartMs > 7000) {
                    extLaunching = false;
                    extCastPkg = null;
                    extCastLabel = null;
                    if (extPreview != null) extPreview.setFps(15);
                    toast("投放超时，已回显示器桌面");
                    Bridge.send("ext_home " + extDispId);
                }
            }

            // 2) App 自退出检测（每 1.5s 拉一次 ext 任务快照，top 变回 ZUI launcher 则回 S1）
            if (!extLaunching && extCastPkg != null) {
                if (nowUp - extLastTasksReqMs > 1500) {
                    extLastTasksReqMs = nowUp;
                    Bridge.sendQuiet("vd_tasks " + extDispId);
                }
                String topPkg = readFirstExtTaskPkg();
                if ("com.zui.launcher".equals(topPkg) && System.currentTimeMillis() - extLaunchDoneMs > 3500) {
                    log("ext top became zui launcher -> S1 (self-exit)");
                    extCastPkg = null;
                    extCastLabel = null;
                    if (extPreview != null) extPreview.setFps(15);
                }
            }

            h.postDelayed(this, 800);
        }
    };

    final Runnable castTick = new Runnable() {
        @Override
        public void run() {
            if (!casting) return;
            updateChrome();
            Diag.event("PERF", "gpu=" + Perf.gpu + " cpu=" + Perf.cpu + " bypass=" + Perf.bypass
                    + " fps=" + (mirror != null ? mirror.getFps() : -1f)
                    + " renderMs=" + (mirror != null ? mirror.getRenderMs() : -1f));
            h.postDelayed(this, 1000);
        }
    };

    void updateChrome() {
        if (chrome == null) return;
        Perf.sample(getApplicationContext());
        int bypassShown = Perf.bypass;
        long bypassNow = SystemClock.uptimeMillis();
        if (bypassPendingUntil > 0L) {
            int want = bypassPendingWant ? 1 : 0;
            if (bypassShown == want) {
                bypassPendingUntil = 0L;
                bypassOn = bypassPendingWant;
                log("bypass applied on=" + bypassOn);
            } else if (bypassNow < bypassPendingUntil) {
                bypassShown = want; // 乐观显示目标态，等待守护/系统状态回传
            } else {
                bypassPendingUntil = 0L;
                bypassOn = !bypassPendingWant;
                prefs.edit().putBoolean("bypass_on", bypassOn).apply();
                bypassShown = Perf.bypass;
                log("bypass FAILED want=" + bypassPendingWant + " actual=" + Perf.bypass + " -> revert on=" + bypassOn);
                Toast.makeText(getApplicationContext(),
                        bypassPendingWant ? "旁路充电开启失败，已回退关闭" : "旁路充电关闭失败，已恢复开启",
                        Toast.LENGTH_SHORT).show();
            }
        }
        int vw = mirror != null ? mirror.W : (resolutionIdx == 2 ? 3840 : (resolutionIdx == 1 ? 1920 : 2560));
        int vh = mirror != null ? mirror.H : (resolutionIdx == 2 ? 2160 : (resolutionIdx == 1 ? 1080 : 1440));
        String out = vw + "×" + vh;
        // 输出文案跟随首屏选择的虚拟屏帧率（30/60/120），而不是电视物理刷新率
        int vdHz = mirror != null ? mirror.requestedHz : (frameLimitHz == 30 || frameLimitHz == 120 ? frameLimitHz : 60);
        String outUnit = vdHz + "Hz";
        float fps = mirror != null ? mirror.getFps() : 0f;
        float renderMs = mirror != null ? mirror.getRenderMs() : 0f;
        long memTotal = 0, memUsed = 0;
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            memTotal = mi.totalMem;
            memUsed = Math.max(0, mi.totalMem - mi.availMem);
        } catch (Throwable ignored) {
        }
        chrome.setState(out, outUnit, fps, renderMs, Perf.gpu, Perf.cpu,
                bypassShown, memUsed, memTotal, vdHz);
        chrome.setOnlyTvState(isOnlyTvAvailable(), onlyTvEnabled);
    }

    // ---------------- Mirror.Listener ----------------
    @Override
    public void onVdReady(final int id) {
        h.post(() -> {
            vdId = id;
            VdGuard.setVdId(id);
            log("VD_READY id=" + id);
            Bridge.send("id " + id);
            // 合成泵：在虚拟屏上挂 1x1 透明重绘层，逼 SF 每个 vsync 都合成，避免纯视频（如 25fps）时漏拍
            ComposePump.start(getApplicationContext(), id);
            // 不改系统默认输入法：虚拟屏的输入框会直接弹出用户当前的输入法（微信 / ZUI 自带等）
            updateChrome();
            h.postDelayed(() -> {
                if (casting) Bridge.send("am -n com.y700.probe/.DeskActivity");
            }, 450);
        });
    }

    @Override
    public void onLog(String msg) {
        Log.i(TAG, msg);
        Diag.event("MIRROR", msg);
        // Mirror.log 可能来自 glmirror 线程；View.invalidate 必须在主线程，否则 ViewRootImpl 拒绝刷新导致底栏不绘制。
        if (msg != null && msg.startsWith("VD ready")) h.post(this::updateChrome);
    }

    // ---------------- 控制条 ----------------
    final CastChrome.Listener chromeListener = new CastChrome.Listener() {
        @Override
        public void onBack() {
            if (extMode) { onExtChromeBack(); return; }
            boolean desktopMode = !vdThirdPartyForeground && remoteOwner != OWNER_APP;
            if (desktopMode && casting) {
                // 桌面模式下左下角返回不再向VD空发Back：与底座物理Back/断开相同，两次点击后进入退出投屏二次确认。
                Log.i("Y700Nav", "dock Back button in desktop mode -> arm/confirm exit");
                handleDesktopBackExit("dock back button", false);
            } else {
                castExitBackArmedUntil = 0L;
                Log.i("Y700Nav", "dock Back forwarded to foreground VD app" + (tvFloatDockVisible ? " (float dock)" : ""));
                Bridge.send("key 4");
                if (tvFloatDockVisible) hideTvFloatDock("dock back -> app");
            }
        }

        @Override
        public void onHome() {
            if (extMode) { extGoHome("chrome home"); return; }
            if (tvFloatDockVisible) hideTvFloatDock("dock home");
            performHomeKey("chrome home");
        }

        @Override
        public void onRecents() {
            if (extMode) { Bridge.send("key 187"); return; } // APP_SWITCH 发给外接屏
            if (tvFloatDockVisible) hideTvFloatDock("dock recents");
            panelReturnHandler = 2;
            chrome.hideRemoteFocus();
            setRemoteOwner(OWNER_CHROME, "open recents panel");
            panel.open(1);
            updatePreviewPaused();
        }

        @Override
        public void onApps() {
            if (extMode) { openExtPicker(); return; }
            if (tvFloatDockVisible) hideTvFloatDock("dock apps");
            panelReturnHandler = 3;
            chrome.hideRemoteFocus();
            setRemoteOwner(OWNER_CHROME, "open apps panel");
            panel.open(0);
            updatePreviewPaused();
        }

        @Override
        public void onRotateUi() {
            if (tvFloatDockVisible) resetTvFloatDockTimer();
            else setRemoteOwner(OWNER_CHROME, "chrome rotate");
            toggleUiOrientation();
        }

        @Override
        public void onSleepNow() {
            if (!tvFloatDockVisible) setRemoteOwner(OWNER_CHROME, "chrome sleep");
            sleepHostNow(true);
        }

        @Override
        public void onHdmiBoost() {
            // 声音增强档位：点按/遥控 OK 循环 关→+3→+6→+9→+12→+15→+18→关；发给 root 守护实际配置全局 LoudnessEnhancer 目标增益。
            if (tvFloatDockVisible) resetTvFloatDockTimer();
            else setRemoteOwner(OWNER_CHROME, "chrome hdmi boost");
            int prev = hdmiBoostDb;
            int next = hdmiBoostDb == 0 ? 3 : (hdmiBoostDb == 3 ? 6 : (hdmiBoostDb == 6 ? 9 : (hdmiBoostDb == 9 ? 12 : (hdmiBoostDb == 12 ? 15 : (hdmiBoostDb == 15 ? 18 : 0)))));
            hdmiBoostDb = next;
            prefs.edit().putInt("hdmi_boost_db", next).apply();
            chrome.setHdmiBoostDb(next);
            Bridge.send("hdmi_boost " + next);
            boolean hdmi = findExternal() != null;
            Log.i("Y700Boost", "HDMI boost select db=" + next + " ext=" + hdmi);
            Diag.event("BOOST", "select db=" + next + " prevPref=" + prev + " ext=" + hdmi);
            boostHint(next == 0 ? "HDMI 声音增强已关闭"
                    : ("HDMI 声音增强 +" + next + " dB" + (hdmi ? "" : "（接 HDMI 后生效）")));
        }

        @Override
        public void onBypassToggle() {
            if (tvFloatDockVisible) resetTvFloatDockTimer();
            else setRemoteOwner(OWNER_CHROME, "chrome bypass");
            long now = SystemClock.uptimeMillis();
            if (now < bypassPendingUntil) {
                log("bypass toggle ignored: pending");
                return;
            }
            int cur = chrome != null ? chrome.bypass : Perf.bypass;
            boolean target = cur != 1;
            bypassOn = target;
            bypassPendingWant = target;
            bypassPendingUntil = now + 3000L;
            prefs.edit().putBoolean("bypass_on", target).apply();
            log("bypass toggle -> " + (target ? "ON" : "OFF"));
            Diag.event("APP", "bypass toggle -> " + target);
            Bridge.send("bypass " + (target ? 1 : 0));
            updateChrome();
        }

        @Override
        public void onOnlyTv() {
            if (extMode) { toggleExtInputMode(); return; }
            if (!isOnlyTvAvailable()) {
                log("onlyTv ignored: hdmi output unavailable");
                refreshOnlyTvUi("ignored");
                return;
            }
            if (tvFloatDockVisible) resetTvFloatDockTimer();
            else setRemoteOwner(OWNER_CHROME, "chrome only tv");
            onlyTvEnabled = !onlyTvEnabled;
            log("onlyTv -> " + (onlyTvEnabled ? "ON (pause tablet preview)" : "OFF (resume tablet preview)"));
            refreshOnlyTvUi("button");
            Diag.event("APP", "onlyTv=" + onlyTvEnabled + " hdmi=true");
        }

        @Override
        public void onDisconnect() {
            if (extMode) { exitExtConsole("control bar disconnect"); return; }
            // 触摸或遥控 OK 点击“断开”都只打开二次确认，默认继续投屏；不能直接退出。
            openCastExitConfirm("disconnect button");
        }

        @Override
        public void onCastExitConfirmed() {
            if (extMode) { exitExtConsole("confirmed"); return; }
            MainActivity.this.onCastExitConfirmed();
        }

        @Override
        public void onCastExitCanceled() {
            MainActivity.this.onCastExitCanceled();
        }
    };

    /** 仅外接 HDMI 输出真正可用时才允许“仅电视”开关操作。 */
    boolean isOnlyTvAvailable() {
        return casting && tvPres != null && tvReady && findExternal() != null;
    }

    /**
     * 统一应用“仅电视”策略：active=开关开且有可用 HDMI。
     * active 时真正停止预览路 GL/缓冲；拔线或关闭后恢复预览（若当前是应用黑屏则保持黑屏）。
     */
    void refreshOnlyTvUi(String why) {
        boolean hdmi = isOnlyTvAvailable();
        boolean had = onlyTvEnabled;
        if (!hdmi && onlyTvEnabled) onlyTvEnabled = false;
        boolean active = hdmi && onlyTvEnabled;
        if (had != onlyTvEnabled) log("onlyTv switch forced OFF why=" + why + " hdmi=" + hdmi);
        if (mirror != null) mirror.setPreviewSuppressed(active);
        if (chrome != null) chrome.setOnlyTvState(hdmi, onlyTvEnabled);
        boolean showParked = active && !softScreenOff && casting;
        if (parkedView != null) parkedView.setVisibility(showParked ? View.VISIBLE : View.GONE);
        if (previewSv != null) {
            int want = (active || softScreenOff || !casting) ? View.INVISIBLE : View.VISIBLE;
            if (previewSv.getVisibility() != want) previewSv.setVisibility(want);
        }
        invalidateTvOverlayNow();
    }

    /** 我们自己的浮层（应用面板）打开时，平板预览降到低帧率，把 GPU 让给 UI。 */
    void updatePreviewPaused() {
        boolean overlay = panel.getVisibility() == View.VISIBLE;
        if (mirror != null) mirror.setPreviewInterval(overlay ? 6 : 1);
        syncTvOverlay(false);
    }

    final AppPanel.Listener panelListener = new AppPanel.Listener() {
        @Override
        public void onLaunch(AppPanel.AppItem item) {
            panel.setVisibility(View.GONE);
            // 若从原生App的任务浮层临时接管中直接切到目标任务：先归还临时接管；若目标是pointer路由，下方enterAppRoute会重新取得pointer所有权。
            Bridge.send("overlay_capture off");
            remoteTileOkHeld = false;
            vdThirdPartyForeground = true; // 必须先置前台标记，下面更新预览/电视镜像时 Dock 才能立即隐藏，不能闪回桌面态
            updatePreviewPaused();
            if (DeskActivity.current != null && DeskActivity.current.desk != null) DeskActivity.current.desk.remoteHide();
            chrome.hideRemoteFocus();
            enterAppRoute(item.pkg, item.cls, item.label, "drawer_or_task_switch");
            setRemoteOwner(OWNER_APP, "drawer launch");
            Recents.add(MainActivity.this, item.pkg, item.cls, item.label);
            Bridge.send("am -n " + item.pkg + "/" + item.cls);
            log("launch on vd " + item.pkg + "/" + item.cls);
        }

        @Override
        public void onClose() {
            panel.setVisibility(View.GONE);
            updatePreviewPaused();
            remoteTileOkHeld = false;
            if (!casting) return;
            if (vdThirdPartyForeground && panel != null && !panel.tasksEmptiedByPanel) {
                if (pointer != null && pointer.active) {
                    pointer.resumeAfterOverlay("tasks closed -> pointer app foreground");
                } else {
                    Bridge.send("overlay_capture off");
                }
                chrome.hideRemoteFocus();
                setRemoteOwner(OWNER_APP, "drawer closed -> vd app still foreground");
                return;
            }
            // 任务栏里确认关闭了最后的虚拟屏任务：底层已无该App，回底座桌面并清掉旧的前台标记。
            Bridge.send("overlay_capture off");
            vdThirdPartyForeground = false;
            DeskActivity d = DeskActivity.current;
            if (d != null && d.desk != null && d.desk.remoteTileLoaded()) {
                enterBaseRemote(d, "drawer closed");
            } else {
                setRemoteOwner(OWNER_CHROME, "drawer closed no desk");
                chrome.showRemoteFocus(3);
            }
        }

        @Override
        public int getVdId() {
            return casting ? vdId : -1;
        }
    };

    // ---------------- 预览触摸（多指 / 触控板） ----------------
    boolean coalesceMove = true;   // MOVE 合并：每个 vsync 最多注入一次，避免注入洪峰把队列压死
    boolean pendingTap = false; // 单指按下先暂存，未超过 touchSlop 就抬手 = 合成一次干净的短点击；超过才作为拖动起点下发
    float rawDownX, rawDownY;
    int rawDownId = 0;
    // 真实长按：手指停留 180ms 仍按住，就补发 DOWN，之后由应用自己的长按计时器正常触发（不破坏爆米花短点击）。
    final Runnable pendingHoldTask = new Runnable() {
        @Override public void run() {
            if (!pendingTap || mirror == null) return;
            int w = previewSv.getWidth(), ht = previewSv.getHeight();
            if (w <= 0 || ht <= 0) return;
            long now = SystemClock.uptimeMillis();
            touchDownTime = now;
            emitSyntheticDown(rawDownX, rawDownY, rawDownId, now, now, mirror, w, ht);
            pendingTap = false;
        }
    };
    final float[] mvX = new float[10], mvY = new float[10];
    final int[] mvId = new int[10];
    int mvN = 0, mvAction = 0, mvIdx = 0;
    long mvDown = 0, mvEt = 0;
    boolean mvDirty = false, mvPosted = false;

    final Runnable mvFlushTask = new Runnable() {
        @Override
        public void run() {
            mvPosted = false;
            flushMove();
        }
    };

    void flushMove() {
        if (!mvDirty) return;
        mvDirty = false;
        StringBuilder sb = new StringBuilder();
        sb.append("mt ").append(mvAction).append(' ').append(mvIdx).append(' ')
                .append(mvDown).append(' ').append(mvEt).append(' ').append(mvN);
        for (int i = 0; i < mvN; i++) {
            sb.append(' ').append(String.format(Locale.US, "%.1f", mvX[i]))
                    .append(' ').append(String.format(Locale.US, "%.1f", mvY[i]))
                    .append(' ').append(mvId[i]);
        }
        Bridge.send(sb.toString());
    }

    boolean onPreviewTouch(View v, MotionEvent ev) {
        if (!casting || mirror == null) return true;
        if (inputMode == 0) forwardTouch(ev);
        else handleTrackpad(ev);
        return true;
    }

    void forwardTouch(MotionEvent ev) {
        Mirror m = mirror;
        if (m == null) return;
        int w = previewSv.getWidth(), ht = previewSv.getHeight();
        if (w <= 0 || ht <= 0) return;
        int masked = ev.getActionMasked();
        long et = ev.getEventTime();
        int n = ev.getPointerCount();
        if (masked == MotionEvent.ACTION_DOWN && n == 1) {
            // 真实手指点击是 DOWN→若干原地/微动 MOVE→UP；部分应用（网易爆米花）收到 MOVE 就判定不是点击。
            // 单指按下先只在本地暂存：未超过 touchSlop 不上报 MOVE，抬手时合成一次干净的短 DOWN→UP；
            // 一旦移动超过阈值，才补发起点 DOWN 并转入正常拖动/滚动；多指点击/双指手势首指直接放行。
            pendingTap = true;
            rawDownX = ev.getX(0);
            rawDownY = ev.getY(0);
            rawDownId = ev.getPointerId(0);
            h.removeCallbacks(pendingHoldTask);
            h.postDelayed(pendingHoldTask, 180);
            return;
        }
        if (pendingTap) {
            if (masked == MotionEvent.ACTION_MOVE && n == 1) {
                float sdx = Math.abs(ev.getX(0) - rawDownX), sdy = Math.abs(ev.getY(0) - rawDownY);
                float slop = android.view.ViewConfiguration.get(getApplicationContext()).getScaledTouchSlop();
                if (Math.max(sdx, sdy) <= slop) return;
                long now = SystemClock.uptimeMillis();
                touchDownTime = Math.max(ev.getDownTime(), now - 40);
                emitSyntheticDown(rawDownX, rawDownY, rawDownId, touchDownTime, now, m, w, ht);
                pendingTap = false;
            } else if (masked == MotionEvent.ACTION_UP) {
                h.removeCallbacks(pendingHoldTask);
                long now = SystemClock.uptimeMillis();
                touchDownTime = now;
                emitSyntheticDown(rawDownX, rawDownY, rawDownId, now, now, m, w, ht);
                et = now;
                pendingTap = false;
            } else {
                // 多指：补发首指起点后按原流程转发后续事件
                long now = SystemClock.uptimeMillis();
                touchDownTime = ev.getDownTime();
                emitSyntheticDown(rawDownX, rawDownY, rawDownId, touchDownTime, et, m, w, ht);
                pendingTap = false;
            }
        }
        // 用硬件时间戳而不是"收到事件的时间"，才能量出从手指按下到注入的真实全链路延迟
        if (touchDownTime == 0) touchDownTime = ev.getDownTime();
        int idx = (masked == MotionEvent.ACTION_POINTER_DOWN || masked == MotionEvent.ACTION_POINTER_UP)
                ? ev.getActionIndex() : 0;

        if (masked == MotionEvent.ACTION_MOVE && coalesceMove) {
            mvN = Math.min(n, 10);
            for (int i = 0; i < mvN; i++) {
                double[] p = mapPreviewToVd(ev.getX(i), ev.getY(i), w, ht, m);
                mvX[i] = (float) p[0];
                mvY[i] = (float) p[1];
                mvId[i] = ev.getPointerId(i);
            }
            mvAction = masked;
            mvIdx = idx;
            mvDown = touchDownTime;
            mvEt = et;
            mvDirty = true;
            if (!mvPosted) {
                mvPosted = true;
                h.post(mvFlushTask);
            }
            return;
        }
        flushMove();
        StringBuilder sb = new StringBuilder();
        sb.append("mt ").append(masked).append(' ').append(idx).append(' ')
                .append(touchDownTime).append(' ').append(et).append(' ').append(n);
        for (int i = 0; i < n; i++) {
            double[] p = mapPreviewToVd(ev.getX(i), ev.getY(i), w, ht, m);
            sb.append(' ').append(String.format(Locale.US, "%.1f", p[0]))
                    .append(' ').append(String.format(Locale.US, "%.1f", p[1]))
                    .append(' ').append(ev.getPointerId(i));
        }
        Bridge.send(sb.toString());
    }

    void emitSyntheticDown(float x, float y, int id, long downTime, long eventTime, Mirror m, int w, int ht) {
        double[] p = mapPreviewToVd(x, y, w, ht, m);
        Bridge.send(String.format(Locale.US, "mt 0 0 %d %d 1 %.1f %.1f %d", downTime, eventTime, p[0], p[1], id));
    }

    double[] mapPreviewToVd(float x, float y, int w, int ht, Mirror m) {
        double vw = w, vh = (double) w * m.H / m.W;
        if (vh > ht) {
            vh = ht;
            vw = (double) ht * m.W / m.H;
        }
        double vx = (w - vw) / 2, vy = (ht - vh) / 2;
        double dx = (x - vx) * m.W / vw;
        double dy = (y - vy) * m.H / vh;
        dx = Math.max(0, Math.min(m.W - 1, dx));
        dy = Math.max(0, Math.min(m.H - 1, dy));
        return new double[]{dx, dy};
    }

    float[] pxFromVd(float vx0) {
        // 用当前视图尺寸把 VD 坐标反算为预览像素（x 与 y 共用一个适配公式）
        Mirror m = mirror;
        int w = previewSv.getWidth(), ht = previewSv.getHeight();
        float[] out = new float[2];
        if (m == null || w <= 0 || ht <= 0) return out;
        double vw = w, vh = (double) w * m.H / m.W;
        if (vh > ht) {
            vh = ht;
            vw = (double) ht * m.W / m.H;
        }
        double ox = (w - vw) / 2, oy = (ht - vh) / 2;
        out[0] = (float) (ox + curX * vw / m.W);
        out[1] = (float) (oy + curY * vh / m.H);
        return out;
    }

    void initCursor() {
        Mirror m = mirror;
        if (m == null) return;
        curX = m.W / 2f;
        curY = m.H / 2f;
        curInit = true;
    }

    void handleTrackpad(MotionEvent ev) {
        Mirror m = mirror;
        if (m == null) return;
        int mask = ev.getActionMasked();
        int pc = ev.getPointerCount();
        float avgX = 0, avgY = 0;
        for (int i = 0; i < pc; i++) {
            avgX += ev.getX(i);
            avgY += ev.getY(i);
        }
        avgX /= pc;
        avgY /= pc;
        int w = previewSv.getWidth(), ht = previewSv.getHeight();
        long now = SystemClock.uptimeMillis();
        if (mask == MotionEvent.ACTION_DOWN) {
            if (!curInit) initCursor();
            tpLastAvgX = avgX;
            tpLastAvgY = avgY;
            tpStartX = avgX;
            tpStartY = avgY;
            tpMoved = false;
            tpMulti = false;
            tpDownTime = now;
            return;
        }
        if (mask == MotionEvent.ACTION_POINTER_DOWN) {
            tpMulti = true;
            tpMoved = true;
            tpLastAvgX = avgX;
            tpLastAvgY = avgY;
            return;
        }
        if (mask == MotionEvent.ACTION_POINTER_UP) {
            tpMulti = true;
            tpMoved = true;
            tpLastAvgX = avgX;
            tpLastAvgY = avgY;
            return;
        }
        if (mask == MotionEvent.ACTION_MOVE) {
            if (pc >= 2) {
                float dy = avgY - tpLastAvgY;
                tpLastAvgX = avgX;
                tpLastAvgY = avgY;
                if (Math.abs(dy) > 2 * getResources().getDisplayMetrics().density && now - tpLastScroll > 45) {
                    tpLastScroll = now;
                    float v = -dy * 0.04f;
                    if (v > 6) v = 6;
                    if (v < -6) v = -6;
                    Bridge.send(String.format(Locale.US, "ms %.1f %.1f %.3f 0", curX, curY, v));
                }
            } else {
                float dx = avgX - tpLastAvgX, dy = avgY - tpLastAvgY;
                tpLastAvgX = avgX;
                tpLastAvgY = avgY;
                if (Math.hypot(avgX - tpStartX, avgY - tpStartY) > 6 * getResources().getDisplayMetrics().density) tpMoved = true;
                double vw = w, vh = (double) w * m.H / m.W;
                if (vh > ht) {
                    vh = ht;
                    vw = (double) ht * m.W / m.H;
                }
                float scale = (float) (m.W / vw) * 1.15f;
                curX = Math.max(0, Math.min(m.W - 2, curX + dx * scale));
                curY = Math.max(0, Math.min(m.H - 2, curY + dy * scale));
                if (now - tpLastMouse >= 12) {
                    tpLastMouse = now;
                    Bridge.send(String.format(Locale.US, "mm %.1f %.1f", curX, curY));
                }
                float[] p = pxFromVd(curX);
                cursorView.setPos(p[0], p[1]);
            }
            return;
        }
        if (mask == MotionEvent.ACTION_UP) {
            if (!tpMoved && !tpMulti && now - tpDownTime < 450) {
                Bridge.send(String.format(Locale.US, "mc %.1f %.1f", curX, curY));
                float[] p = pxFromVd(curX);
                cursorView.setPos(p[0], p[1]);
            }
        }
    }

    // ---------------- Display / 生命周期 ----------------
    Display findExternal() {
        Display best = null;
        for (Display d : dm.getDisplays()) {
            if (d.getDisplayId() == Display.DEFAULT_DISPLAY) continue;
            if ((d.getFlags() & Display.FLAG_PRESENTATION) != 0) return d;
            String n = d.getName();
            if (best == null && n != null && (n.contains("HDMI") || n.contains("DP") || n.contains("外接")))
                best = d;
        }
        return best;
    }

    @Override
    public void onDisplayAdded(int displayId) {
        log("display added " + displayId + " casting=" + casting + " tvPres=" + (tvPres != null) + " tvDisp=" + tvDisplayId);
        if (casting) {
            Display ext = findExternal();
            if (ext != null && (tvPres == null || tvDisplayId != ext.getDisplayId())) attachTvPresentation();
        }
        refreshHome();
        refreshBeat();
        if (extMode) h.postDelayed(this::refreshExtDisplayInfo, 300);
    }

    @Override
    public void onDisplayRemoved(int displayId) {
        log("display removed " + displayId + " casting=" + casting + " tvDisp=" + tvDisplayId + " extMode=" + extMode);
        if (extMode) {
            h.postDelayed(() -> {
                if (!extMode) return;
                if (findExternal() == null) exitExtConsole("外接显示器已拔出");
                else refreshExtDisplayInfo();
            }, 350);
        }
        // 热拔线：只摘电视输出；虚拟屏、播放任务、平板预览与触控全部继续。重新插线由 onDisplayAdded 自动接回。
        if (casting && tvPres != null && (tvDisplayId == displayId || findExternal() == null)) {
            detachTvPresentation("display removed " + displayId);
        }
        if (casting) {
            Display ext = findExternal();
            if (ext != null && tvPres == null) attachTvPresentation();
            // 拔线后副屏桌面可能被厂商系统迁到主屏抢占焦点：立即及稍后再把宿主收回 display 0。
            h.postDelayed(() -> reclaimHostFront("display removed " + displayId), 250);
            h.postDelayed(() -> reclaimHostFront("display removed followup " + displayId), 1200);
        }
        refreshHome();
        refreshBeat();
    }

    @Override
    public void onDisplayChanged(int displayId) {
        if (casting && displayId == tvDisplayId && tvPres != null) {
            log("external display changed " + displayId);
        }
        refreshOnlyTvUi("display changed " + displayId);
        refreshHome();
        if (extMode) refreshExtDisplayInfo();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        int rot = 0;
        try { rot = getWindowManager().getDefaultDisplay().getRotation(); } catch (Throwable ignored) { }
        log("configuration changed orientation=" + newConfig.orientation + " rotation=" + rot + " uiReversed=" + uiReversed);
        h.postDelayed(() -> {
            fitPreview16x9();
            if (!casting) refreshHome();
            if (chrome != null) chrome.invalidate();
            if (panel != null) panel.invalidate();
        }, 80);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("auto", false) && !casting && !extMode) {
            h.postDelayed(this::startCasting, 300);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        Bridge.connect(getApplicationContext());
        refreshHome();
        refreshBeat();
        h.removeCallbacks(homeTick);
        h.post(homeTick);
        if (extMode) {
            if (extPreview != null) extPreview.setPaused(false);
            Bridge.send("inj_disp " + extDispId);
            h.removeCallbacks(extTick);
            h.postDelayed(extTick, 200);
        }
    }

    /** 投送期间宿主必须留在平板主屏最前：把 MainActivity 任务拉回 display 0（am0 固定 --display 0，不会落到 VD）。 */
    void reclaimHostFront(String reason) {
        if (!casting) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastHostReclaimUptime < 600L) return; // 合并拔线回调/面板亮/首页的多路触发，避免重复 startActivity
        lastHostReclaimUptime = now;
        Log.i("Y700Nav", "reclaim host to display0 reason=" + reason);
        try {
            Intent back = new Intent(this, MainActivity.class);
            back.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            startActivity(back);
        } catch (Throwable t) {
            Log.i("Y700Nav", "reclaim host startActivity failed: " + t);
        }
        h.postDelayed(() -> {
            if (casting) Bridge.send("am0 -n com.y700.probe/.MainActivity");
        }, 120);
    }

    /**
     * 系统 HOME 在框架层被截走，普通 Activity 的 dispatchKeyEvent 收不到。
     * 投送期间宿主被 HOME 带到平板桌面前会回调 onUserLeaveHint：立刻执行一次“主页模式”并把宿主拉回前台。
     * 首屏未投送（casting=false）完全不干预，系统 HOME 保持原语义。
     */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (!casting) return;
        Log.i("Y700Nav", "system HOME/leave hint while casting -> reclaim host and perform home mode");
        performHomeKey("system HOME");
        reclaimHostFront("user leave hint");
    }

    @Override
    protected void onPause() {
        super.onPause();
        setBeat(false);
        h.removeCallbacks(homeTick);
        h.removeCallbacks(extTick);
        if (extMode && extPreview != null) extPreview.setPaused(true); // 先停拉帧，守护不持有 Surface 更无隐患
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // 外接屏接入时，系统弹窗（侧边栏 / 外接提示等）会周期性抢走窗口焦点，
        // 焦点一丢系统栏就滑出来，焦点回来我们又压回去 —— 这就是首页闪屏。
        // 所以得失焦点都压一次，尽量让系统栏根本没机会露出来。
        hideSystemBars();
        log("windowFocus=" + hasFocus + " barsVisible=" + barsVisible());
    }

    boolean barsVisible() {
        if (Build.VERSION.SDK_INT < 30) return false;
        try {
            WindowInsets ins = getWindow().getDecorView().getRootWindowInsets();
            if (ins == null) return false;
            return ins.isVisible(WindowInsets.Type.statusBars())
                    || ins.isVisible(WindowInsets.Type.navigationBars());
        } catch (Throwable t) {
            return false;
        }
    }

    void hideSystemBars() {
        Window w = getWindow();
        View decor = w.getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                // 内容始终铺满整屏：系统栏出现或消失都不再改变窗口尺寸，
                // 避免首页整页缩放跳动。
                w.setDecorFitsSystemWindows(false);
                WindowInsetsController c = decor.getWindowInsetsController();
                if (c != null) {
                    c.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    c.hide(WindowInsets.Type.systemBars());
                }
                return;
            } catch (Throwable t) {
                log("insets controller fail " + t);
            }
        }
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    public void onBackPressed() {
        if (extMode) { onExtBackPressed(); return; }
        if (!casting && home != null && home.getVisibility() == View.VISIBLE) {
            home.handleHomeBack();
            return;
        }
        if (panel.getVisibility() == View.VISIBLE) {
            panel.setVisibility(View.GONE);
            updatePreviewPaused();
            return;
        }
        if (casting) {
            stopCasting("已断开扩展投送");
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        ComposePump.stop();
        if (tvFloatDockVisible) clearTvFloatDockState("onDestroy");
        h.removeCallbacks(tvFloatDockTick);
        h.removeCallbacks(homeLongTask);
        h.removeCallbacks(castTick);
        h.removeCallbacks(homeTick);
        h.removeCallbacks(castScreenIdle);
        h.removeCallbacks(tvOverlayWatch);
        cancelTvVolumeOsd("onDestroy");
        hideBoostHint("onDestroy");
        restorePanelIfSoftOff("onDestroy");
        releaseCastWakeLock();
        try {
            dm.unregisterDisplayListener(this);
        } catch (Throwable ignored) {
        }
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenOffReceiver);
            } catch (Throwable ignored) {
            }
        }
        try {
            unregisterReceiver(dbgReceiver);
        } catch (Throwable ignored) {
        }
        try {
            unregisterReceiver(remoteHomeReceiver);
        } catch (Throwable ignored) {
        }
        try {
            unregisterReceiver(remoteKeyReceiver);
        } catch (Throwable ignored) {
        }
        try {
            unregisterReceiver(hangupPanelReceiver);
        } catch (Throwable ignored) {
        }
        h.removeCallbacks(dbgBeat);
        setBeat(false);
        if (mirror != null) {
            mirror.stop();
            mirror = null;
        }
        TvPresentation oldOnDestroy = tvPres;
        tvPres = null;
        tvDisplayId = -1;
        if (oldOnDestroy != null) {
            try { oldOnDestroy.dismiss(); } catch (Throwable ignored) { }
        }
        casting = false;
        h.removeCallbacks(extTick);
        if (extPreview != null) { extPreview.release(); extPreview = null; }
        if (extMode) Bridge.send("inj_disp -1");
        extMode = false;
        if (current == this) current = null;
        super.onDestroy();
    }

    final Runnable pointerHintHide = new Runnable() {
        @Override public void run() {
            final int seq = ++pointerHintSeq;
            if (pointerHintView == null) return;
            Log.i("Y700Hint", "pointer hint fade seq=" + seq + " visible_ms=" + POINTER_HINT_VISIBLE_MS);
            pointerHintView.animate().cancel();
            pointerHintView.animate().alpha(0f).setDuration(POINTER_HINT_FADE_OUT_MS).withEndAction(new Runnable() {
                @Override public void run() {
                    if (seq == pointerHintSeq && pointerHintView != null) {
                        pointerHintView.setVisibility(View.GONE);
                        Log.i("Y700Hint", "pointer hint hidden seq=" + seq + " total_ms=" + (POINTER_HINT_VISIBLE_MS + POINTER_HINT_FADE_IN_MS + POINTER_HINT_FADE_OUT_MS));
                    }
                }
            }).start();
        }
    };

    final Runnable boostHintHide = new Runnable() {
        @Override public void run() {
            final int seq = ++boostHintSeq;
            TextView v = boostHintView;
            if (v == null) return;
            v.animate().cancel();
            Log.i("Y700Hint", "boost hint fade seq=" + seq + " hold_ms=" + (BOOST_HINT_TOTAL_MS - BOOST_HINT_FADE_OUT_MS) + " fade_out_ms=" + BOOST_HINT_FADE_OUT_MS);
            v.animate().alpha(0f).setDuration(BOOST_HINT_FADE_OUT_MS).withEndAction(new Runnable() {
                @Override public void run() {
                    if (seq == boostHintSeq && boostHintView != null) {
                        boostHintView.setVisibility(View.GONE);
                        boostHintView.setAlpha(0f);
                        Log.i("Y700Hint", "boost hint hidden seq=" + seq + " total_ms=" + BOOST_HINT_TOTAL_MS);
                    }
                }
            }).start();
        }
    };

    /** 声音增强档位提示：单例浮层直接覆盖文字、立即显示并重置计时；保持1.85秒后150ms淡出，总寿命2秒。 */
    void boostHint(String s) {
        TextView v = boostHintView;
        if (v == null) {
            toast(s);
            return;
        }
        int seq = ++boostHintSeq;
        boolean wasVisible = v.getVisibility() == View.VISIBLE;
        h.removeCallbacks(boostHintHide);
        v.animate().cancel();
        v.setText(s);
        v.setVisibility(View.VISIBLE);
        v.setAlpha(1f);
        h.postDelayed(boostHintHide, BOOST_HINT_TOTAL_MS - BOOST_HINT_FADE_OUT_MS);
        Log.i("Y700Hint", "boost hint show seq=" + seq + " replaced=" + wasVisible + " total_ms=" + BOOST_HINT_TOTAL_MS + " text=" + s);
    }

    void hideBoostHint(String why) {
        if (boostHintView == null) return;
        ++boostHintSeq;
        h.removeCallbacks(boostHintHide);
        boostHintView.animate().cancel();
        boostHintView.setAlpha(0f);
        boostHintView.setVisibility(View.GONE);
        Log.i("Y700Hint", "boost hint hidden immediately why=" + why);
    }

    /** 指针模式短提示：约0.85秒开始淡出，总寿命约1.05秒；新提示直接覆盖同一浮层，不排队。 */
    void pointerHint(String s) {
        if (pointerHintView == null) {
            toast(s);
            return;
        }
        int seq = ++pointerHintSeq;
        boolean wasVisible = pointerHintView.getVisibility() == View.VISIBLE;
        h.removeCallbacks(pointerHintHide);
        pointerHintView.animate().cancel();
        pointerHintView.setText(s);
        if (!wasVisible) {
            pointerHintView.setVisibility(View.VISIBLE);
            pointerHintView.setAlpha(0f);
            pointerHintView.animate().alpha(1f).setDuration(POINTER_HINT_FADE_IN_MS).start();
        } else {
            pointerHintView.setAlpha(1f);
        }
        h.postDelayed(pointerHintHide, POINTER_HINT_VISIBLE_MS);
        Log.i("Y700Hint", "pointer hint show seq=" + seq + " replaced=" + wasVisible + " visible_ms=" + POINTER_HINT_VISIBLE_MS + " text=" + s);
    }

    void toast(String s) {
        try {
            Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    void log(String s) {
        Log.i(TAG, s);
        Diag.event("APP", s);
    }

    // ---------------- 电视端 Presentation ----------------
    /**
     * 电视输出专用只读覆盖层：画在 Mirror 的 SurfaceView 之上，只调用 CastChrome 的纯绘制方法。
     * 不接收触摸/焦点，不复制任何业务状态；纯桌面画常驻 Dock，App 内长按主页浮出半透明 Dock（带3秒倒计时线），
     * 抽屉/任务栏与退出确认模态单独可见。不进入 VD/Mirror、不改 App 布局或暂停预览。
     */
    class TvPresentation extends Presentation {
        SurfaceView sv;

        TvPresentation(Context outer, Display d) {
            super(outer, d);
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            FrameLayout r = new FrameLayout(getContext());
            // 不画不透明底色：窗口层保持透明（仅 Dock/音量条等覆盖层绘制时才有内容），
            // HDMI 端 SurfaceFlinger 可以裁掉该层，只合成 SurfaceView 一层，显著降低 4K 客户端合成开销。
            sv = new SurfaceView(getContext());
            sv.getHolder().setFixedSize(1920, 1080);
            // SurfaceView 置顶且不透明：窗口层被它全覆盖，SF 直接裁掉不合成，HDMI 端只剩视频一层；
            // Dock/面板/音量等覆盖层改由独立系统浮层窗口显示（空闲时不挂载），详见 ensureTvOverlayWindow()。
            sv.setZOrderOnTop(true);
            r.addView(sv, new FrameLayout.LayoutParams(-1, -1));
            setContentView(r);
            Window w = getWindow();
            w.setFormat(android.graphics.PixelFormat.TRANSLUCENT);
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            w.setLayout(-1, -1);
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

            sv.getHolder().addCallback(new SurfaceHolder.Callback() {
                @Override
                public void surfaceCreated(SurfaceHolder holder) {
                    if (tvPres != TvPresentation.this || !casting) return; // 忽略已卸载旧 Presentation 的迟到回调
                    log("tv surface created " + holder.getSurfaceFrame().width() + "x" + holder.getSurfaceFrame().height());
                    tvSurface = holder.getSurface();
                    tvW = holder.getSurfaceFrame().width();
                    tvH = holder.getSurfaceFrame().height();
                    tvReady = true;
                    if (mirror != null && casting) mirror.setTvSurface(tvSurface, tvW, tvH);
                    refreshOnlyTvUi("tv surface created");
                }

                @Override
                public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                    if (tvPres != TvPresentation.this || !casting) return;
                    tvSurface = holder.getSurface();
                    tvW = width;
                    tvH = height;
                    if (mirror != null && casting) {
                        mirror.setTvSurface(tvSurface, tvW, tvH);
                    }
                }

                @Override
                public void surfaceDestroyed(SurfaceHolder holder) {
                    if (tvPres != TvPresentation.this) return;
                    log("tv surface destroyed casting=" + casting);
                    tvReady = false;
                    tvSurface = null;
                    if (mirror != null) mirror.setTvSurface(null, 0, 0);
                    refreshOnlyTvUi("tv surface destroyed");
                }
            });
        }
    }
}
