package com.y700.probe;

import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Y700 扩展投送 root 守护进程（由 KernelSU 模块 service.sh 开机启动）。
 *
 * 读取 App 私有目录 FIFO（/data/user/0/com.y700.probe/files/inj.fifo），文本行协议：
 *   id <vdId>                     设置当前虚拟屏 displayId（<=0 清除）
 *   mt <action> <idx> <dt> <et> <n> <x> <y> <pid> ...   多指触控（坐标即虚拟屏坐标）
 *   key <keycode> [meta]          向虚拟屏注入按键
 *   txt <base64>                  向虚拟屏注入文本（KeyCharacterMap，英文/数字/符号）
 *   am <args>                     异步执行 am start --display <vd> --windowingMode 1 <args>
 *   am0 <args>                    异步执行 am start --display 0 <args>
 *   tprof <n>                     触控注入时延画像（0 同步 / 1 异步 / 2 异步+新时间戳）
 *   id <vdId> (>0)                投送开始自动 arm 电源键息屏挂机路由；<=0 自动 disarm
 *   hangup_arm / hangup_disarm    系统息屏挂机手动 arm / 硬还原（调试）
 *   hangup_toggle / hangup_press  挂机切换（守护直切 / 模拟一次电源键路由）
 *   hangup_state                  打印挂机路由状态
 *   hangup_wm <0|1> <0|1>         调试：直调厂商 enableShortPress...(enable, screenBeginningOff)
 *   q / 未知指令                   忽略（守护进程常驻，不退出）
 */
public class Injector {
    static final String TAG = "Y700Injector";
    static final String DEFAULT_FIFO = "/data/user/0/com.y700.probe/files/inj.fifo";

    static Object im;
    static Method inject;
    static Method setDisplayId;
    static volatile int displayId = -1;
    /** 注入目标屏覆盖（新架构：外接 HDMI 屏）；<=0 时沿用 displayId（虚拟屏）。 */
    static volatile int injDisp = -1;

    static int injDisplay() { return injDisp > 0 ? injDisp : displayId; }

    // 以下 ime_on/ime_off 仅为旧调试命令保留：App 已改为投送期间不改系统默认输入法。
    // 原因：ZUI/微信输入法会吞掉守护进程合成的 txt/key 按键注入，但虚拟屏上的系统输入法本身
    // 可以直接用触摸操作；原备份/恢复逻辑保留，用于清理旧版本遗留的 LatinIME 切换状态。
    static final Object IME_LOCK = new Object();
    static final String IME_BACKUP = "/data/local/tmp/y700_ime_backup";
    static final String SAFE_IME = "com.android.inputmethod.latin/.LatinIME";
    static volatile boolean imeSwitched = false;

    static void log(String s) {
        Log.i(TAG, s);
        System.out.println(s);
    }

    // ---------------- 平板背光软息屏（保持系统 Awake，投送/解码/预览不停） ----------------
    static final String PANEL_BL = "/sys/class/backlight/panel0-backlight/brightness";
    static volatile int savedPanelBacklight = -1;
    static volatile boolean blWatchStarted = false;

    // ---------------- HDMI 声音增强：全局响度增强（AOSP LoudnessEnhancer 目标增益） ----------------
    // App 只发目标档位 hdmi_boost <dB>（0/3/6/9/12/15/18）；守护在检测到 HDMI 音频输出时把 LoudnessEnhancer 挂到全局输出混音(session 0)。
    // 仅影响 HDMI 输出路径，退出投送 / FIFO 断开 / HDMI 拔出时销毁效果器还原。
    static final Object AUDIO_BOOST_LOCK = new Object();
    static final String AUDIO_BOOST_TAG = "Y700Boost";
    static volatile int audioBoostDb = 0;
    static android.media.audiofx.LoudnessEnhancer audioBoostFx;
    static int audioBoostAppliedDb = -1;
    static boolean audioBoostRouteHdmi = false;
    static boolean audioBoostWatchStarted = false;

    static void boostLog(String s) {
        Log.i(AUDIO_BOOST_TAG, s);
        System.out.println("audio_boost " + s);
    }

    static boolean hasHdmiAudioOutput() {
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    ctx().getSystemService(android.content.Context.AUDIO_SERVICE);
            if (am == null) return false;
            for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                if (t == android.media.AudioDeviceInfo.TYPE_HDMI
                        || t == android.media.AudioDeviceInfo.TYPE_HDMI_ARC
                        || t == android.media.AudioDeviceInfo.TYPE_HDMI_EARC) return true;
            }
        } catch (Throwable t) {
            boostLog("route err " + t);
        }
        return false;
    }

    /** 创建 AOSP LoudnessEnhancer：目标增益 mB（+3 dB = 300 mB）；实测对稳态正弦为线性增益，高增益遇大峰值可能削波。 */
    static android.media.audiofx.LoudnessEnhancer createAudioBoostFx(int db) throws Exception {
        android.media.audiofx.LoudnessEnhancer fx =
                new android.media.audiofx.LoudnessEnhancer(0);
        fx.setTargetGain(db * 100);
        int en = fx.setEnabled(true);
        boostLog("fx created LoudnessEnhancer db=" + db + " targetGainMb=" + fx.getTargetGain()
                + " setEnabled=" + en);
        return fx;
    }

    /** 设置目标增强档位（0=关，3/6/9/12/15/18 dB）；立即尝试应用，之后由 1 秒巡检根据 HDMI 路由变化自动启停。 */
    static void setAudioBoostDb(int db) {
        if (db != 0 && db != 3 && db != 6 && db != 9 && db != 12 && db != 15 && db != 18) db = 0;
        synchronized (AUDIO_BOOST_LOCK) {
            audioBoostDb = db;
        }
        boostLog("requested db=" + db);
        applyAudioBoost("cmd");
        startAudioBoostWatch();
    }

    // 12-23：只在守护退出/HDMI 路由消失时销毁；停投送/档位0只把目标增益归零，保持同一个效果器实例常驻。
    // 实测播放中反复 release/重建全局 LoudnessEnhancer 时新实例偶尔不作用于当前活动音轨（控制API仍返回成功），
    // 表现为档位有效但不灵；常驻实例在音频开始前就挂好，切档只改 targetGain，避免反复重挂。
    static void resetAudioBoost(String why) {
        synchronized (AUDIO_BOOST_LOCK) {
            audioBoostDb = 0;
            if ("exit_cleanup".equals(why)) {
                releaseAudioBoostLocked(why);
                return;
            }
        }
        applyAudioBoost("reset:" + why);
    }

    static void releaseAudioBoostLocked(String why) {
        android.media.audiofx.LoudnessEnhancer fx = audioBoostFx;
        audioBoostFx = null;
        audioBoostAppliedDb = -1;
        audioBoostRouteHdmi = false;
        if (fx != null) {
            try { fx.setEnabled(false); } catch (Throwable ignored) { }
            try { fx.release(); } catch (Throwable ignored) { }
            boostLog("fx released why=" + why);
        }
    }

    static void applyAudioBoost(String why) {
        synchronized (AUDIO_BOOST_LOCK) {
            int db = audioBoostDb;
            boolean hdmi = hasHdmiAudioOutput();
            if (!hdmi) {
                if (audioBoostFx != null || audioBoostRouteHdmi) {
                    boostLog("bypass why=" + why + " requestedDb=" + db + " hdmi=false -> release dormant/fx");
                }
                releaseAudioBoostLocked(why + "_no_hdmi");
                return;
            }
            try {
                if (audioBoostFx == null) {
                    // 即使 db=0 也预先挂好透明目标(0mB)，让后续活动音轨从一开始就经过该输出效果链；不要等点开才创建。
                    audioBoostFx = createAudioBoostFx(db);
                    audioBoostAppliedDb = db;
                    audioBoostRouteHdmi = true;
                    boostLog("ATTACHED db=" + db + " hdmi=true why=" + why + " targetGainMb=" + audioBoostFx.getTargetGain());
                } else if (audioBoostAppliedDb != db) {
                    audioBoostFx.setTargetGain(db * 100);
                    int erc = audioBoostFx.setEnabled(true);
                    audioBoostAppliedDb = db;
                    boostLog("UPDATED db=" + db + " hdmi=true why=" + why
                            + " targetGainMb=" + audioBoostFx.getTargetGain() + " enableRc=" + erc);
                }
            } catch (Throwable t) {
                boostLog("apply FAILED db=" + db + " why=" + why + " err=" + t);
                releaseAudioBoostLocked("apply_failed");
            }
        }
    }

    static void startAudioBoostWatch() {
        if (audioBoostWatchStarted) return;
        audioBoostWatchStarted = true;
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(1000);
                    // 始终巡检：HDMI 路由存在时提前创建常驻目标0效果器；路由消失时释放，回插后自动重建。
                    applyAudioBoost("watch");
                } catch (Throwable ignored) {
                }
            }
        }, "y700-audio-boost");
        t.setDaemon(true);
        t.start();
    }

    static boolean probeProcessAlive() {
        Process pr = null;
        try {
            pr = new ProcessBuilder("/system/bin/sh", "-c", "pidof com.y700.probe").redirectErrorStream(true).start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(pr.getInputStream()))) {
                String s = br.readLine();
                return s != null && s.trim().length() > 0;
            }
        } catch (Throwable t) {
            return true; // 无法判断时宁可保留用户设置的熄屏，不误亮屏
        } finally {
            if (pr != null) try { pr.destroy(); } catch (Throwable ignored) { }
        }
    }

    static void startBacklightWatchdog() {
        if (blWatchStarted) return;
        blWatchStarted = true;
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(2000);
                    if (savedPanelBacklight > 0 && !probeProcessAlive()) {
                        log("backlight watchdog: App process gone, restoring panel brightness");
                        setPanelBacklight(true);
                    }
                    if (hangupArmed && !probeProcessAlive()) {
                        log("hangup watchdog: App process gone, restoring panel/policy");
                        hangupHardReset();
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "y700-backlight-watchdog");
        t.setDaemon(true);
        t.start();
    }

    /** on=false: 保存原亮度并写0；on=true: 恢复原亮度（默认4095）。只写面板背光节点，不改系统休眠状态。 */
    static synchronized void setPanelBacklight(boolean on) {
        try {
            File f = new File(PANEL_BL);
            if (!on) {
                if (savedPanelBacklight <= 0) {
                    int cur = 0;
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f)))) {
                        cur = Integer.parseInt(br.readLine().trim());
                    } catch (Throwable ignored) {
                    }
                    savedPanelBacklight = cur > 0 ? cur : 4095;
                }
                try (FileOutputStream fo = new FileOutputStream(f)) {
                    fo.write("0\n".getBytes("UTF-8"));
                }
                log("panel backlight OFF (saved=" + savedPanelBacklight + "); system stays Awake, casting continues");
                startBacklightWatchdog();
            } else {
                if (savedPanelBacklight <= 0) {
                    log("panel backlight restore skipped (not turned off by us)");
                    return;
                }
                int restore = savedPanelBacklight;
                try (FileOutputStream fo = new FileOutputStream(f)) {
                    fo.write((restore + "\n").getBytes("UTF-8"));
                }
                savedPanelBacklight = -1;
                log("panel backlight ON restored=" + restore);
            }
        } catch (Throwable t) {
            log("panel backlight err on=" + on + " " + t);
        }
    }

    // ---------------- 系统息屏挂机（厂商 HAL 层灭内屏；投送/虚拟屏/解码/遥控/电视输出不断） ----------------
    // 路由：投送期间（id>0）arm 厂商短按电源行为 108（电源短按=面板切换而非睡眠）；
    // 守护只读监听遥控器(event10)和平板电源键(event0 pmic_pwrkey)原始按下：
    //  - 未插外接屏且遥控未被独占抓取：厂商 108 处理器自己切换面板（实测有效），守护只镜像状态；
    //  - 插外接屏（实测厂商 108 被吞只刷亮度）或 pointer 抓取（系统收不到该键）：守护直接
    //    SurfaceControl.setDisplayPowerMode 补偿切换。对用户都是「点一次电源键切换一次」。
    static final String DP_STATUS_PATH = "/sys/class/drm/card0-DP-1/status";
    // 厂商 108 灭屏方向实测失败时改 true：无线下也由守护直切（厂商只亮不灭时不会重复翻转）
    static final boolean HANGUP_DIRECT_ALWAYS = false;
    /**
     * 系统 HAL 息屏挂机（厂商 WMS 108 + HDMI 睡眠/唤醒复亮兜底）总开关。
     * 当前产品策略固定为 false：遥控器电源键与 Dock「立即息屏」统一走 App 软件假息屏（黑遮罩+窗口亮度0），
     * 遥控器电源键点一次进入假息屏、再点一次退出。上面的系统挂机实现已真机验证可用，完整保留作为备用；
     * 需要启用时把此常量改为 true 后重新构建部署（守护会在投送开始时自动接管系统电源键）。
     */
    static final boolean SYSTEM_HANGUP_ENABLED = false;
    static volatile boolean hangupArmed = false;  // 厂商短按电源策略 108 已接管
    static volatile boolean hangupPanelOn = true; // 面板状态镜像（true=亮）
    static volatile boolean hangupActive = false; // 挂机中（面板熄灭）
    static volatile boolean hangupRelighting = false; // 正在用真实睡眠→唤醒兜底点亮内屏
    static volatile long lastPowerRawUptime = 0L;
    static Object huWmProxy;
    static Method huWmEnable;

    /** 反射厂商 hidden API：IWindowManager.enableShortPressOnPowerBehaviorToToggleScreenOnOff(boolean, boolean)。 */
    static boolean hangupResolve() {
        if (huWmEnable != null) return true;
        try {
            Class<?> smCls = Class.forName("android.os.ServiceManager");
            android.os.IBinder wb = (android.os.IBinder) smCls.getDeclaredMethod("getService", String.class)
                    .invoke(null, "window");
            Class<?> stub = Class.forName("android.view.IWindowManager$Stub");
            huWmProxy = stub.getDeclaredMethod("asInterface", android.os.IBinder.class).invoke(null, wb);
            huWmEnable = huWmProxy.getClass().getMethod(
                    "enableShortPressOnPowerBehaviorToToggleScreenOnOff", boolean.class, boolean.class);
            log("hangup api resolved: wm=" + huWmProxy.getClass().getName()
                    + " enable=" + huWmEnable.toGenericString());
        } catch (Throwable t) {
            log("hangup api resolve err " + t);
        }
        return huWmEnable != null;
    }

    /**
     * 厂商入口（一次 binder 调用同时管策略与面板方向）：
     * enable=true 接管短按电源策略 108（面板切换而非睡眠）；
     * screenBeginningOff=true 灭内屏 / false 调 setPowerNormalAndLight（插 HDMI 灭屏后实测无法复亮，需睡眠→唤醒兜底）；
     * enable=false 在当前行为==108 时还原原策略（行为已被系统还原时会直接返回）。
     */
    static boolean hangupWm(boolean enable, boolean screenBeginningOff) {
        if (!hangupResolve()) { log("hangup wm skip: api unresolved"); return false; }
        try {
            huWmEnable.invoke(huWmProxy, enable, screenBeginningOff);
            log("hangup wm enable=" + enable + " screenBeginningOff=" + screenBeginningOff + " called");
            return true;
        } catch (Throwable t) {
            log("hangup wm err " + t);
            return false;
        }
    }

    static boolean extDisplayConnected() {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(DP_STATUS_PATH)))) {
            String s = br.readLine();
            return s != null && s.trim().equalsIgnoreCase("connected");
        } catch (Throwable t) {
            return false;
        }
    }

    static void hangupArm() {
        if (hangupArmed) return;
        hangupArmInternal("armed");
    }

    /** HDMI 重插/策略被系统还原时强制重新接管：厂商 (true,false) 会重设行为=108 并把内屏置亮。 */
    static void hangupRearm() {
        hangupArmInternal("re-armed");
    }

    static void hangupArmInternal(String why) {
        if (!SYSTEM_HANGUP_ENABLED) {
            log("hangup " + why + " skipped: SYSTEM_HANGUP_ENABLED=false (remote power = app software blackout)");
            return;
        }
        // (true,false)：厂商入口显式点亮内屏并接管短按策略=108（框架电源键处理器短按=内部面板 toggle，不真实睡眠）。
        boolean ok = hangupWm(true, false);
        hangupArmed = ok;
        hangupPanelOn = true;
        hangupActive = false;
        log("hangup " + why + ": short power press = panel toggle (no sleep), ok=" + ok
                + " ext=" + extDisplayConnected() + " grabbed=" + remoteGrabWanted);
    }

    /**
     * 点亮内屏兜底：实测插 HDMI 时厂商 setPowerNormalAndLight/disable 都不能把已灭内屏重新点亮，
     * 只有框架真实睡眠→唤醒会让 SDM 把内屏恢复 mode=2。流程：等本次用户按键的 108 处理结束 →
     * 还原正常策略 → 注入一次电源键进入真实睡眠 → 再注入一次唤醒 → 仍在投送则重新 arm 108。
     * 电视会在唤醒阶段短暂随显示组熄灭后自动恢复；只用于「从挂机灭屏恢复点亮」。
     */
    static void hangupRelightByPowerCycle(String src, boolean rearm) {
        hangupRelighting = true;
        try {
            log("hangup relight via sleep/wake cycle src=" + src + " rearm=" + rearm);
            try { Thread.sleep(450); } catch (InterruptedException ignored) { }
            hangupWm(false, false); // 还原正常电源键语义；此时用户按键的 108 分支已处理完
            try { Thread.sleep(150); } catch (InterruptedException ignored) { }
            shOut("/system/bin/input keyevent 26"); // Awake + 正常策略：真实睡眠（整组，含电视）
            try { Thread.sleep(900); } catch (InterruptedException ignored) { }
            shOut("/system/bin/input keyevent 26"); // 唤醒电源键：SDM 内屏 mode=2
            try { Thread.sleep(1300); } catch (InterruptedException ignored) { }
            if (rearm && hangupArmed && displayId > 0) {
                hangupRearm(); // 重新接管 108 并把内屏置亮
            }
            log("hangup relight cycle done src=" + src + " armed=" + hangupArmed + " panelOn=" + hangupPanelOn);
        } catch (Throwable t) {
            log("hangup relight cycle err " + t);
        } finally {
            hangupRelighting = false;
        }
    }

    /** 读取系统当前真实的短按电源行为，确认是否仍为厂商 108（dumpsys 显示枚举名=策略已被还原）。 */
    static boolean hangupPolicyIs108() {
        Process pr = null;
        try {
            pr = new ProcessBuilder("/system/bin/sh", "-c",
                    "/system/bin/dumpsys window | /system/bin/grep -m1 mShortPressOnPowerBehavior").start();
            BufferedReader br = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            String line = br.readLine();
            pr.destroy();
            if (line == null) return true; // 查询失败不误判，避免无谓重臂
            return line.contains("=108");
        } catch (Throwable t) {
            return true;
        } finally {
            if (pr != null) try { pr.destroy(); } catch (Throwable ignored) { }
        }
    }

    static void hangupDisarm() {
        if (!hangupArmed) return;
        hangupHardReset();
    }

    /**
     * 无条件还原策略为正常并把内屏恢复为亮。
     * 插 HDMI 时厂商 disable / setPowerNormalAndLight 都不能把已灭内屏重新点亮，因此若仍处于挂机灭屏
     * 且外接屏在线，先用睡眠→唤醒兜底恢复内屏；随后 (true,false) 确保行为=108（disable 的恢复路径要求），
     * 最后 (false,false) 还原正常电源策略。守护启动/FIFO 关闭/彻底退出/手动 disarm 都走这里。
     */
    static void hangupHardReset() {
        if (!hangupPanelOn && !hangupRelighting && extDisplayConnected()) {
            log("hangup hard reset while hung off under HDMI: relight via sleep/wake cycle");
            hangupRelightByPowerCycle("hard_reset", false);
        }
        if (!hangupPanelOn) {
            hangupWm(true, false); // 恢复行为=108 并置 Normal；下一步 disable 才能通过 108 守卫恢复原策略
        }
        hangupWm(false, false);
        hangupArmed = false;
        hangupPanelOn = true;
        hangupActive = false;
        hangupBroadcastPanel(true);
        log("hangup hard reset: panel ON, power policy normal");
    }

    /** 守护直接切换面板方向（插线补偿 / pointer 抓取 / 调试）：保持策略接管 + 强制方向。on=true 点亮。 */
    static void hangupApplyDirect(boolean panelOn) {
        hangupWm(true, !panelOn);
    }

    /**
     * 真实电源键按下（遥控器 KEY_POWER=116 / 平板 pmic_pwrkey）：arm 后切换挂机。
     * 镜像面板状态；厂商 108 处理器只在「框架确实收到该电源键」时动作：
     * 平板电源键始终到框架；遥控电源键在 pointer 独占抓取（设备被 disable）时到不了框架。
     * 厂商处理器实测：未插外接屏时亲自切换面板；插外接屏时被吞（只刷亮度）。
     * 其余情况（插线被吞 / 遥控被抓取）由守护直接调厂商 WMS 方法补偿切换（同一 binder 入口，不经过电源键路径）。
     */
    static void onPowerRawPress(String src) {
        if (!SYSTEM_HANGUP_ENABLED || !hangupArmed) return; // 备用系统挂机未启用/未 arm：不干预面板电源
        if (hangupRelighting) { log("hangup press ignored while relighting src=" + src); return; }
        long now = SystemClock.uptimeMillis();
        if (now - lastPowerRawUptime < 250L) return;
        lastPowerRawUptime = now;
        hangupPanelOn = !hangupPanelOn;
        hangupActive = !hangupPanelOn;
        boolean ext = extDisplayConnected();
        boolean fromTablet = !"remote".equals(src);
        // 反编译厂商 PhoneWindowManager：短按电源行为=108 时，框架自己的 powerPress 负责切内部屏 OFF；
        // 守护只在 pointer 独占抓取（框架收不到遥控电源键）时直调厂商 API 补偿灭屏。
        boolean daemonActs = HANGUP_DIRECT_ALWAYS || (!fromTablet && remoteGrabWanted);
        if (ext && hangupPanelOn) {
            // 插 HDMI 时厂商 108 / setPowerNormalAndLight / 直调 SurfaceControl 都不能把已灭内屏重新点亮，
            // 只有真实睡眠→唤醒可恢复内屏 mode=2；电视会在唤醒阶段短暂熄灭后自动恢复。
            log("hangup press src=" + src + " ext=true grabbed=" + remoteGrabWanted
                    + " -> internal panel ON requested: fallback sleep/wake relight");
            hangupRelightByPowerCycle(src, true);
        } else if (!daemonActs) {
            log("hangup press src=" + src + " ext=" + ext + " grabbed=" + remoteGrabWanted
                    + " -> framework 108 toggles internal panel " + (hangupPanelOn ? "ON" : "OFF") + " (mirror only)");
        } else {
            boolean ok = hangupWm(true, !hangupPanelOn);
            if (!ok) {
                // 调用失败不翻转镜像，等待下一次按键重试，避免状态越走越偏。
                hangupPanelOn = !hangupPanelOn;
                hangupActive = !hangupPanelOn;
                log("hangup press src=" + src + " -> wm direct FAILED, mirror restored");
                return;
            }
            log("hangup press src=" + src + " ext=" + ext + " grabbed=" + remoteGrabWanted
                    + " -> wm direct " + (hangupPanelOn ? "ON" : "OFF"));
        }
        if (hangupArmed) hangupBroadcastPanel(hangupPanelOn);
    }

    /** 面板状态变化通知 App：灭屏时跳过预览提交（预览 SurfaceView 无人消费会阻塞 GL 线程连电视一起拖垮），电视输出不受影响。 */
    static void hangupBroadcastPanel(boolean on) {
        android.content.Intent it = new android.content.Intent("com.y700.probe.HANGUP_PANEL");
        it.putExtra("on", on);
        broadcastRemote(it);
    }

    /**
     * HDMI 拔插/策略守护：挂机灭屏中拔线时先把内屏点亮（必要时同样走睡眠→唤醒兜底）再硬还原策略，
     * 避免拔线后还停留在挂机态导致平板黑屏/电源键语义错乱；插回且仍在投送则强制重新 arm。
     * 另外持续校验 mShortPressOnPowerBehavior：ZUI 会在插 HDMI 等时机把它偷偷还原成正常睡眠，
     * 发现后立即按当前镜像状态重新设回 108，防止下一次按键变成真实整组睡眠。
     */
    static void startHangupWatchdog() {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                boolean lastExt = extDisplayConnected();
                while (true) {
                    try {
                        Thread.sleep(1000);
                        if (hangupRelighting) continue;
                        boolean nowExt = extDisplayConnected();
                        if (nowExt != lastExt) {
                            boolean wasExt = lastExt;
                            lastExt = nowExt;
                            log("hdmi status changed connected=" + wasExt + " -> " + nowExt
                                    + " armed=" + hangupArmed + " panelOn=" + hangupPanelOn + " vd=" + displayId);
                            if (!nowExt && hangupArmed) {
                                boolean wasOff = !hangupPanelOn;
                                if (wasOff) {
                                    log("hdmi unplugged while hung: relight internal panel via sleep/wake cycle");
                                    hangupRelightByPowerCycle("hdmi_unplug", false);
                                }
                                hangupHardReset();
                                log("hdmi unplugged while hung: panel restored ON, power policy normal");
                            } else if (nowExt && displayId > 0) {
                                // 插 HDMI 时 ZUI 会把短按电源行为还原成正常睡眠，即便我们仍记得 armed=true 也必须重设 108。
                                log("hdmi connected while casting -> force re-arm hangup route");
                                hangupRearm();
                            }
                            continue;
                        }
                        if (hangupArmed && !hangupPolicyIs108()) {
                            log("hangup policy lost (system restored normal power behavior) -> re-assert behavior=108 panelOn="
                                    + hangupPanelOn);
                            hangupWm(true, !hangupPanelOn);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "y700-hangup-watchdog");
        t.setDaemon(true);
        t.start();
    }

    // ---------------- 平板实体电源键（pmic_pwrkey，独立节点只含 KEY_POWER）原始监听 ----------------
    static final java.util.concurrent.ConcurrentHashMap<String, Boolean> powerKeyNodes = new java.util.concurrent.ConcurrentHashMap<>();

    static void monitorPowerNode(final File node, final String label) {
        final byte[] b = new byte[24];
        try (FileInputStream in = new FileInputStream(node)) {
            while (true) {
                int off = 0;
                while (off < 24) {
                    int n = in.read(b, off, 24 - off);
                    if (n < 0) throw new java.io.IOException("eof");
                    off += n;
                }
                // struct input_event (64-bit): timeval 16 bytes + type u16 + code u16 + value s32, little-endian.
                int type = (b[16] & 0xFF) | ((b[17] & 0xFF) << 8);
                int code = (b[18] & 0xFF) | ((b[19] & 0xFF) << 8);
                int value = (b[20] & 0xFF) | ((b[21] & 0xFF) << 8) | ((b[22] & 0xFF) << 16) | (b[23] << 24);
                if (type == 1 && code == 116 && value == 1) { // KEY_POWER down
                    log("power key raw down node=" + label);
                    onPowerRawPress(label);
                }
            }
        } catch (Throwable t) {
            log("power key monitor exit " + label + " " + t);
        } finally {
            powerKeyNodes.remove(label);
        }
    }

    static void startPowerKeyMonitor() {
        Thread scan = new Thread(new Runnable() {
            @Override public void run() {
                log("power key monitor scanning");
                while (true) {
                    try {
                        File[] fs = new File("/dev/input").listFiles();
                        if (fs != null) for (File f : fs) {
                            if (!f.getName().startsWith("event")) continue;
                            String name = readInputNodeName(f);
                            String low = name.toLowerCase(Locale.ROOT);
                            if (!(name.contains("pwrkey") || low.contains("powerkey"))) continue;
                            final String path = f.getAbsolutePath();
                            if (powerKeyNodes.putIfAbsent(path, Boolean.TRUE) != null) continue;
                            log("power key monitor attach " + path + " name=" + name);
                            final File node = f;
                            final String label = f.getName();
                            Thread r = new Thread(new Runnable() {
                                @Override public void run() { monitorPowerNode(node, label); }
                            }, "powerKey-" + f.getName());
                            r.setDaemon(true);
                            r.start();
                        }
                    } catch (Throwable t) {
                        log("power key scan err " + t);
                    }
                    try {
                        Thread.sleep(2500);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "powerKeyScan");
        scan.setDaemon(true);
        scan.start();
    }

    // ---------------- 整机负载采样（root 才能读 /proc/stat 与 kgsl sysfs） ----------------
    // App 无权读这些节点，守护每秒采样后原子写入应用私有目录 files/perf.txt 供 HUD 显示。
    static volatile File sharedDir;

    static void startPerf(final File dir) {
        if (dir == null) return;
        sharedDir = dir;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                perfLoop(dir);
            }
        }, "y700-perf");
        t.setDaemon(true);
        t.start();
    }

    static long[] readCpuTimes() {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/stat")))) {
            String line = br.readLine();
            if (line == null) return null;
            String[] p = line.trim().split("\\s+");
            long total = 0, idle = 0;
            for (int i = 1; i <= 8 && i < p.length; i++) {
                long v = Long.parseLong(p[i]);
                total += v;
                if (i == 4 || i == 5) idle += v; // idle + iowait
            }
            return new long[]{total, idle};
        } catch (Throwable t) {
            return null;
        }
    }

    static int readGpuBusy() {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage")))) {
            String s = br.readLine();
            if (s == null) return -1;
            StringBuilder num = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (ch >= '0' && ch <= '9') num.append(ch);
            }
            if (num.length() == 0) return -1;
            int v = Integer.parseInt(num.toString());
            return (v >= 0 && v <= 100) ? v : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 读取联想电池服务的权威旁路状态：true=旁路已开启，false=未开启，-1=本次读取失败。 */
    static int readBypassCharging() {
        Process pr = null;
        try {
            pr = new ProcessBuilder("/system/bin/sh", "-c", "/system/bin/dumpsys zuibattery").redirectErrorStream(true).start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(pr.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    int p = line.indexOf("Battery bypass status:");
                    if (p >= 0) {
                        String v = line.substring(p + "Battery bypass status:".length()).trim().toLowerCase(Locale.US);
                        return v.startsWith("true") ? 1 : (v.startsWith("false") ? 0 : -1);
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (pr != null) try { pr.destroy(); } catch (Throwable ignored) { }
        }
        return -1;
    }

    /** 通过联想 ZuiBatteryManager 开关旁路充电（与游戏助手同接口）；root 守护调用。 */
    static boolean setBypassCharging(boolean on) {
        try {
            Class<?> c = Class.forName("android.hardware.battery.ZuiBatteryManager");
            Object svc = c.getMethod("getService").invoke(null);
            if (svc == null) {
                log("bypass set on=" + on + " service=null");
                return false;
            }
            Object r = c.getMethod("setBypassChargingStatus", boolean.class).invoke(svc, on);
            boolean ok = Boolean.TRUE.equals(r);
            log("bypass set on=" + on + " ok=" + ok);
            return ok;
        } catch (Throwable t) {
            log("bypass set on=" + on + " err=" + t);
            return false;
        }
    }

    static void perfLoop(File dir) {
        long[] prev = readCpuTimes();
        double gpuSmooth = -1;
        while (true) {
            try {
                Thread.sleep(1000);
                long[] cur = readCpuTimes();
                int cpu = -1;
                if (prev != null && cur != null) {
                    long dt = cur[0] - prev[0], di = cur[1] - prev[1];
                    if (dt > 0) {
                        long pct = Math.round((dt - di) * 100.0 / dt);
                        cpu = (int) Math.max(0, Math.min(100, pct));
                    }
                }
                prev = cur;
                int gpu = readGpuBusy();
                if (gpu >= 0) gpuSmooth = gpuSmooth < 0 ? gpu : (gpuSmooth * 0.55 + gpu * 0.45);
                int gpuOut = gpuSmooth < 0 ? -1 : (int) Math.round(gpuSmooth);
                int bypass = readBypassCharging();
                String line = "gpu=" + gpuOut + " cpu=" + cpu + " bypass=" + bypass + " t=" + System.currentTimeMillis() + "\n";
                File tmp = new File(dir, "perf.tmp");
                File out = new File(dir, "perf.txt");
                try (FileOutputStream fo = new FileOutputStream(tmp)) {
                    fo.write(line.getBytes("UTF-8"));
                }
                tmp.setReadable(true, false);
                if (!tmp.renameTo(out)) {
                    try (FileOutputStream fo = new FileOutputStream(out)) {
                        fo.write(line.getBytes("UTF-8"));
                    }
                    out.setReadable(true, false);
                    tmp.delete();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // 小米蓝牙遥控器房子键实测在 Android 层映射为 KEYCODE_MOVE_HOME(122)，而第三方 App 前台时按键只送焦点 App，宿主收不到。
    // root 守护旁路只读 /dev/input 原始事件（不 grab、不拦截正常分发），识别遥控器 KEY_HOME(102)/KEY_HOMEPAGE(172) 后广播给 App。
    static final java.util.concurrent.ConcurrentHashMap<String, Boolean> remoteHomeNodes = new java.util.concurrent.ConcurrentHashMap<>();
    static volatile long lastRemoteHomeRawUptime = 0L;

    static String readInputNodeName(File node) {
        try (FileInputStream in = new FileInputStream("/sys/class/input/" + node.getName() + "/device/name")) {
            byte[] b = new byte[256];
            int n = in.read(b);
            return n <= 0 ? "" : new String(b, 0, n, "UTF-8").trim();
        } catch (Throwable t) {
            return "";
        }
    }

    static void broadcastRemote(android.content.Intent it) {
        try {
            it.setPackage("com.y700.probe");
            it.addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            ctx().sendBroadcast(it);
        } catch (Throwable t) {
            log("remote HID broadcast err " + t);
        }
    }

    /** 原始 EV_KEY 的统一处理：非抓取时只观察 HOME；指针模式独占抓取时把所有按键广播给 App 路由。 */
    static void handleRawRemoteEvent(int type, int code, int value, String path, String label, boolean grabbed) {
        if (type != 1) return;
        // 遥控器 KEY_POWER=116：默认只广播给 App 切换软件假息屏；备用系统挂机开启时才走 HAL 挂机路由。
        if (code == 116) {
            if (SYSTEM_HANGUP_ENABLED) {
                if (value == 1) onPowerRawPress("remote");
                return;
            }
            if (value == 1) {
                // 投送期间软件电源保护已让系统收不到遥控器任何按键（含 KEY_POWER），守护原始 fd 仍能读到；
                // 这里只负责把电源键按下沿交给 App，切换与 Dock 同一套软件假息屏。系统真实睡眠不会发生。
                log("remote raw power down node=" + path + " -> REMOTE_POWER (toggle app software blackout)");
                broadcastRemote(new android.content.Intent("com.y700.probe.REMOTE_POWER"));
            }
            return;
        }
        if (grabbed) {
            android.content.Intent k = new android.content.Intent("com.y700.probe.REMOTE_KEY");
            k.putExtra("code", code);
            k.putExtra("value", value);
            broadcastRemote(k);
            if (value == 1) log("remote raw KEY code=" + code + " down node=" + path + " -> REMOTE_KEY");
        }
        // 实体音量键：无论当前是否 pointer 抓取，都把每次按下/长按重复旁路广播给宿主，用于电视端只读音量 OSD。
        // 115=KEY_VOLUMEUP,114=KEY_VOLUMEDOWN,113=KEY_MUTE；系统原有的音量调整路径不变。
        if ((code == 114 || code == 115 || code == 113) && (value == 1 || value == 2)) {
            android.content.Intent v = new android.content.Intent("com.y700.probe.REMOTE_VOLUME");
            v.putExtra("code", code);
            v.putExtra("value", value);
            broadcastRemote(v);
            if (value == 1) log("remote raw volume code=" + code + " down node=" + path + " -> REMOTE_VOLUME");
        }
        // 实体菜单键在这把遥控器上实际是 KEY_COMPOSE(127) scan0x65；部分遥控器也可能是 KEY_MENU(139)。
        // pointer 模式由 REMOTE_KEY 交给 PointerController 统一计时；原生/未配置模式在此旁路广播给宿主做全局长按判定。
        // 软件电源保护期间遥控器被 disable（owner=2、grabbed=true），原生模式仍要旁路广播菜单键；pointer owner=1 由 App 指针引擎处理。
        if ((!grabbed || remoteCaptureOwner == 2) && (code == 127 || code == 139) && (value == 0 || value == 1 || value == 2)) {
            android.content.Intent m = new android.content.Intent("com.y700.probe.REMOTE_MENU");
            m.putExtra("code", code);
            m.putExtra("value", value);
            broadcastRemote(m);
            if (value == 1) log("remote HID menu raw code=" + code + " node=" + path + " -> broadcast REMOTE_MENU");
        }
        if ((code == 102 || code == 172) && (value == 0 || value == 1)) {
            if (value == 1) {
                long now = SystemClock.uptimeMillis();
                if (now - lastRemoteHomeRawUptime < 250L) return;
                lastRemoteHomeRawUptime = now;
            }
            log("remote HID house raw code=" + code + " value=" + value + " node=" + path + " name=" + label + " -> broadcast REMOTE_HOME");
            // 同时广播按下(1)/抬手(0)：App 侧据此区分短按回桌面与长按>=600ms 呼出电视悬浮 Dock。
            android.content.Intent hi = new android.content.Intent("com.y700.probe.REMOTE_HOME");
            hi.putExtra("value", value);
            broadcastRemote(hi);
        }
    }

    static void monitorRemoteHomeNode(final File node, final String label) {
        final String path = node.getAbsolutePath();
        final byte[] b = new byte[24];
        try (FileInputStream in = new FileInputStream(node)) {
            while (true) {
                int off = 0;
                while (off < 24) {
                    int n = in.read(b, off, 24 - off);
                    if (n < 0) throw new java.io.IOException("eof");
                    off += n;
                }
                // struct input_event (64-bit): timeval 16 bytes + type u16 + code u16 + value s32, little-endian.
                int type = (b[16] & 0xFF) | ((b[17] & 0xFF) << 8);
                int code = (b[18] & 0xFF) | ((b[19] & 0xFF) << 8);
                int value = (b[20] & 0xFF) | ((b[21] & 0xFF) << 8) | ((b[22] & 0xFF) << 16) | (b[23] << 24);
                handleRawRemoteEvent(type, code, value, path, label, remoteGrabWanted);
            }
        } catch (Throwable t) {
            log("remote HID monitor exit " + path + " " + t);
        } finally {
            remoteHomeNodes.remove(path);
        }
    }

    // ---------------- 指针模式：root 独占抓取遥控器（EVIOCGRAB），把普通方向/OK 交给 App 指针引擎 ----------------
    static final int EVIOCGRAB = 0x40044590;
    static final Object remoteGrabLock = new Object();
    static volatile boolean remoteGrabWanted = false;
    // 默认软件假息屏模式：投送期间也禁用遥控器设备，防止物理 KEY_POWER 触发系统真实睡眠；raw fd 继续广播给 App。
    static volatile boolean softwareCaptureWanted = false;
    static final java.util.ArrayList<RemoteGrab> remoteGrabs = new java.util.ArrayList<>();
    static Method osIoctlInt;
    static boolean osIoctlResolved = false;

    static final class RemoteGrab {
        java.io.FileDescriptor fd;
        String path;
        Thread reader;
        volatile boolean released;
    }

    static synchronized int evdevIoctlInt(java.io.FileDescriptor fd, int request, int arg) throws Exception {
        if (!osIoctlResolved) {
            osIoctlResolved = true;
            try {
                Class<?> os = Class.forName("android.system.Os");
                StringBuilder sigs = new StringBuilder();
                for (Method m : os.getDeclaredMethods()) {
                    if (!m.getName().toLowerCase(Locale.ROOT).contains("ioctl")) continue;
                    sigs.append(m.getName()).append('(');
                    for (Class<?> c : m.getParameterTypes()) sigs.append(c.getName()).append(',');
                    sigs.append(") ");
                    Class<?>[] pt = m.getParameterTypes();
                    if ("ioctlInt".equals(m.getName()) && pt.length == 3 && pt[0] == java.io.FileDescriptor.class && pt[1] == int.class && (pt[2] == int.class || pt[2].getName().equals("android.util.MutableInt"))) {
                        m.setAccessible(true);
                        osIoctlInt = m;
                    }
                }
                log("remote grab ioctl candidates=[" + sigs + "] chosen=" + (osIoctlInt == null ? "null" : osIoctlInt));
                for (String cn : new String[]{"libcore.io.Linux", "libcore.io.Libcore", "libcore.io.ForwardingOs", "dalvik.system.VMRuntime", "android.hardware.input.InputManagerGlobal"}) {
                    try {
                        Class<?> cc = Class.forName(cn);
                        StringBuilder ss = new StringBuilder();
                        for (Method m : cc.getDeclaredMethods()) {
                            String ln = m.getName().toLowerCase(Locale.ROOT);
                            if (ln.contains("ioctl") || ln.contains("inputdevice") || ln.contains("hiddenapi") || ln.contains("setenabled")) {
                                ss.append(m.getName()).append('(');
                                for (Class<?> c : m.getParameterTypes()) ss.append(c.getName()).append(',');
                                ss.append(") ");
                            }
                        }
                        log("remote grab probe " + cn + " => " + ss);
                    } catch (Throwable tt) {
                        log("remote grab probe " + cn + " err " + tt);
                    }
                }
            } catch (Throwable t) {
                log("remote grab ioctl resolve err " + t);
            }
        }
        if (osIoctlInt == null) throw new IllegalStateException("Os.ioctlInt unavailable");
        Object r;
        if (osIoctlInt.getParameterTypes()[2] == int.class) {
            r = osIoctlInt.invoke(null, fd, request, arg);
        } else {
            Class<?> mc = Class.forName("android.util.MutableInt");
            java.lang.reflect.Constructor<?> ctor = mc.getConstructor(int.class);
            Object mi = ctor.newInstance(arg);
            r = osIoctlInt.invoke(null, fd, request, mi);
            log("remote grab ioctl MutableInt result value=" + mc.getField("value").get(mi));
        }
        return r instanceof Integer ? (Integer) r : 0;
    }

    static java.util.ArrayList<File> remoteInputNodes() {
        java.util.ArrayList<File> out = new java.util.ArrayList<>();
        try {
            File[] fs = new File("/dev/input").listFiles();
            if (fs != null) for (File f : fs) {
                if (!f.getName().startsWith("event")) continue;
                String name = readInputNodeName(f);
                String low = name.toLowerCase(Locale.ROOT);
                if (name.contains("遥控") || low.contains("remote")) out.add(f);
            }
        } catch (Throwable t) {
            log("remote grab scan err " + t);
        }
        return out;
    }

    static final java.util.ArrayList<Integer> remoteDisabledIds = new java.util.ArrayList<>();
    static Method imGetIds, imGetDevice, imDisableDevice, imEnableDevice;

    static void resolveInputDeviceMethods() throws Exception {
        if (imDisableDevice != null) return;
        if (im == null) throw new IllegalStateException("InputManagerGlobal instance null");
        Class<?> cls = im.getClass();
        imGetIds = cls.getDeclaredMethod("getInputDeviceIds"); imGetIds.setAccessible(true);
        imGetDevice = cls.getDeclaredMethod("getInputDevice", int.class); imGetDevice.setAccessible(true);
        imDisableDevice = cls.getDeclaredMethod("disableInputDevice", int.class); imDisableDevice.setAccessible(true);
        imEnableDevice = cls.getDeclaredMethod("enableInputDevice", int.class); imEnableDevice.setAccessible(true);
    }

    static volatile int remoteCaptureOwner = 0; // 0=未抓取, 1=pointer模式, 2=宿主任务浮层临时接管

    static void releaseRemoteGrabLocked(String why) {
        remoteGrabWanted = false; // 先停回传，再恢复系统分发
        remoteCaptureOwner = 0;
        for (Integer id : remoteDisabledIds) {
            try {
                resolveInputDeviceMethods();
                imEnableDevice.invoke(im, id);
                log("remote suppress released deviceId=" + id + " reason=" + why);
            } catch (Throwable t) {
                log("remote suppress enable FAIL id=" + id + " err=" + t);
            }
        }
        remoteDisabledIds.clear();
    }

    /**
     * input_mode pointer：通过 InputManagerGlobal.disableInputDevice 让系统停止把该遥控器按键送给焦点 App；
     * 守护已有的原始 evdev 监视 fd 继续读取并广播给指针引擎。原生模式再 enableInputDevice 恢复。
     * 当前设备 ART 不暴露三参数 Os.ioctlInt，故不用 EVIOCGRAB；此路径需真机验证禁用后原始 fd 是否仍持续收到事件。
     */
    static void setRemoteGrab(boolean want) {
        setRemoteCapture(want ? 1 : 0);
    }

    /** 默认软件假息屏：投送开始/停止时启用/释放“系统收不到遥控器按键、原始 fd 仍交给 App”的保护。 */
    static void setSoftwareRemoteCapture(boolean want) {
        synchronized (remoteGrabLock) {
            softwareCaptureWanted = want && !SYSTEM_HANGUP_ENABLED;
            if (softwareCaptureWanted) {
                if (!remoteGrabWanted || remoteDisabledIds.isEmpty()) {
                    setRemoteCapture(2);
                    log("software power guard requested grabbed=" + remoteGrabWanted + " owner=" + remoteCaptureOwner);
                } else {
                    log("software power guard keep existing capture owner=" + remoteCaptureOwner);
                }
            } else {
                softwareCaptureWanted = false;
                if (remoteGrabWanted && !remoteDisabledIds.isEmpty() && remoteCaptureOwner == 2) {
                    releaseRemoteGrabLocked("software_power_off");
                }
            }
        }
    }

    /** mode: 0释放, 1 pointer模式接管, 2 原生App浮层临时接管 / 默认软件电源保护接管。 */
    static void setRemoteCapture(int mode) {
        synchronized (remoteGrabLock) {
            if (mode == 0) {
                // pointer 模式退出时若投送仍在进行，软件电源保护需要继续保持遥控器被禁用（由 owner=2 接管）。
                if (softwareCaptureWanted && !SYSTEM_HANGUP_ENABLED && displayId > 0
                        && remoteGrabWanted && !remoteDisabledIds.isEmpty()) {
                    remoteCaptureOwner = 2;
                    log("remote capture kept for software power guard owner=2");
                    return;
                }
                if (remoteGrabWanted || !remoteDisabledIds.isEmpty()) releaseRemoteGrabLocked("mode_native");
                return;
            }
            if (remoteGrabWanted && !remoteDisabledIds.isEmpty()) {
                if (mode == 1) remoteCaptureOwner = 1;
                else if (remoteCaptureOwner == 0) remoteCaptureOwner = 2;
                log("remote capture keep owner=" + remoteCaptureOwner + " request=" + mode);
                return;
            }
            remoteGrabWanted = true;
            remoteCaptureOwner = mode;
            try {
                resolveInputDeviceMethods();
                int[] ids = (int[]) imGetIds.invoke(im);
                if (ids != null) for (int id : ids) {
                    try {
                        android.view.InputDevice d = (android.view.InputDevice) imGetDevice.invoke(im, id);
                        if (d == null) continue;
                        String name = d.getName() == null ? "" : d.getName();
                        String low = name.toLowerCase(Locale.ROOT);
                        if (!(name.contains("遥控") || low.contains("remote"))) continue;
                        imDisableDevice.invoke(im, id);
                        remoteDisabledIds.add(id);
                        log("remote suppress OK deviceId=" + id + " name=" + name + " mode=" + (mode == 1 ? "pointer" : "overlay"));
                    } catch (Throwable t) {
                        log("remote suppress device id=" + id + " err=" + t);
                    }
                }
            } catch (Throwable t) {
                log("remote suppress FAIL err=" + t);
            }
            if (remoteDisabledIds.isEmpty()) {
                remoteGrabWanted = false;
                remoteCaptureOwner = 0;
                log("remote suppress requested but no remote input device disabled");
            }
        }
    }

    static void setOverlayCapture(boolean on) {
        synchronized (remoteGrabLock) {
            if (on) {
                setRemoteCapture(2);
            } else if (remoteCaptureOwner == 2) {
                if (softwareCaptureWanted && !SYSTEM_HANGUP_ENABLED && displayId > 0) {
                    log("overlay_capture off keep remote capture for software power guard");
                } else {
                    releaseRemoteGrabLocked("overlay_off");
                }
            } else {
                log("overlay_capture off ignored owner=" + remoteCaptureOwner + " keepGrab=" + remoteGrabWanted);
            }
        }
    }

    static void startRemoteHomeMonitor() {
        Thread scan = new Thread(new Runnable() {
            @Override public void run() {
                log("remote HID home monitor scanning");
                while (true) {
                    try {
                        File[] fs = new File("/dev/input").listFiles();
                        if (fs != null) for (File f : fs) {
                            final String eventName = f.getName();
                            if (!eventName.startsWith("event")) continue;
                            final String name = readInputNodeName(f);
                            String low = name.toLowerCase(Locale.ROOT);
                            if (!(name.contains("遥控") || low.contains("remote"))) continue;
                            final String path = f.getAbsolutePath();
                            if (remoteHomeNodes.putIfAbsent(path, Boolean.TRUE) != null) continue;
                            log("remote HID home monitor attach " + path + " name=" + name);
                            final File node = f;
                            Thread r = new Thread(new Runnable() {
                                @Override public void run() { monitorRemoteHomeNode(node, name); }
                            }, "remoteHome-" + eventName);
                            r.setDaemon(true);
                            r.start();
                        }
                    } catch (Throwable t) {
                        log("remote HID scan err " + t);
                    }
                    try {
                        Thread.sleep(2500);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "remoteHomeScan");
        scan.setDaemon(true);
        scan.start();
    }

    public static void main(String[] args) throws Exception {
        String fifoPath = args.length > 0 ? args[0] : DEFAULT_FIFO;
        try {
            Class<?> imCls = Class.forName("android.hardware.input.InputManagerGlobal");
            Method getInst = imCls.getDeclaredMethod("getInstance");
            getInst.setAccessible(true);
            im = getInst.invoke(null);
            inject = imCls.getDeclaredMethod("injectInputEvent", InputEvent.class, int.class);
            inject.setAccessible(true);
            setDisplayId = InputEvent.class.getDeclaredMethod("setDisplayId", int.class);
            setDisplayId.setAccessible(true);
        } catch (Throwable t) {
            log("init reflect fail: " + t);
        }

        log("daemon started pid=" + android.os.Process.myPid() + " waiting fifo " + fifoPath);
        imeRecoverLeftover();
        hangupHardReset(); // 防御：还原上次守护生命周期残留的电源策略/面板状态
        svcRegister();
        File f = new File(fifoPath);
        startPerf(f.getParentFile());
        startRemoteHomeMonitor();
        startPowerKeyMonitor();
        startAudioBoostWatch();
        if (SYSTEM_HANGUP_ENABLED) {
            startHangupWatchdog();
            log("power policy: SYSTEM HANGUP ENABLED (backup HAL route)");
        } else {
            log("power policy: APP SOFTWARE BLACKOUT (remote power toggles dock-style fake sleep); system hangup backup disabled");
        }
        while (true) {
            if (!f.exists()) {
                Thread.sleep(500);
                continue;
            }
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f)))) {
                log("fifo opened");
                String line;
                while ((line = br.readLine()) != null) {
                    try {
                        handle(line.trim());
                    } catch (Throwable t) {
                        log("cmd err: " + t + " line=" + line);
                    }
                }
                log("fifo closed");
                injDisp = -1; // 安全兜底：App 断开/崩溃时注入目标自动复位，绝不残留打到外接屏
                resetAudioBoost("fifo_closed");
                setSoftwareRemoteCapture(false);
                setRemoteGrab(false);
                imeOff();
                hangupHardReset();
            } catch (Throwable t) {
                log("fifo err: " + t);
            }
            Thread.sleep(150);
        }
    }

    static boolean inj(InputEvent ev) throws Exception {
        return injMode(ev, 0);
    }

    static boolean injMode(InputEvent ev, int mode) throws Exception {
        if (inject == null) return false;
        int d = injDisplay();
        setDisplayId.invoke(ev, d);
        Object r = inject.invoke(im, ev, mode);
        return Boolean.TRUE.equals(r);
    }

    /** 上一次同步注入耗时过长（目标窗口暂无输入焦点，dispatcher 会等 5s 超时）的截止时间。 */
    static volatile long slowUntil = 0;

    /**
     * 键盘类事件注入：正常走同步（保证顺序与送达）；
     * 一旦发现同步注入耗时 >400ms，说明虚拟屏窗口还没拿到输入焦点，
     * 接下来 2 秒改用异步注入，避免每个按键卡 5 秒。
     */
    static boolean injSmart(InputEvent ev) throws Exception {
        long now = SystemClock.uptimeMillis();
        if (now < slowUntil) {
            return injMode(ev, 0);
        }
        long t0 = SystemClock.uptimeMillis();
        boolean r = injMode(ev, 1);
        long cost = SystemClock.uptimeMillis() - t0;
        if (cost > 400) {
            slowUntil = SystemClock.uptimeMillis() + 2000;
            log("inj slow " + cost + "ms (no input focus?) -> async for 2s");
        }
        return r;
    }

    static void handle(String line) throws Exception {
        if (line.isEmpty()) return;
        String[] p = line.split("\\s+");
        String cmd = p[0];
        if (cmd.equals("q")) {
            return;
        } else if (cmd.equals("id") && p.length >= 2) {
            displayId = Integer.parseInt(p[1]);
            log("display=" + displayId);
            if (displayId > 0) {
                if (SYSTEM_HANGUP_ENABLED) hangupArm();
                else setSoftwareRemoteCapture(true); // 默认：投送期间禁用遥控器进框架，原始键交给 App 做软件假息屏/原生路由
            } else {
                resetAudioBoost("id_le0");
                setSoftwareRemoteCapture(false);
                if (SYSTEM_HANGUP_ENABLED) hangupDisarm();
            }
        } else if (cmd.equals("inj_disp") && p.length >= 2) {
            injDisp = Integer.parseInt(p[1]);
            log("injDisp=" + injDisp);
        } else if (cmd.equals("ext_launch") && p.length >= 6) {
            extLaunch(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]),
                    p[4], line.substring(line.indexOf(p[4]) + p[4].length()).trim());
        } else if (cmd.equals("ext_home") && p.length >= 2) {
            extHome(Integer.parseInt(p[1]));
        } else if (cmd.equals("ext_cast") && p.length >= 6) {
            // ext_cast <tokenMs> <displayId> <pkg> <cls> <prevPkgOrDash>
            extCastLaunch(Long.parseLong(p[1]), Integer.parseInt(p[2]), p[3], p[4], p[5]);
        } else if (cmd.equals("ext_clean") && p.length >= 2) {
            extCleanTasks(Integer.parseInt(p[1]));
        } else if (cmd.equals("hdmi_boost") && p.length >= 2) {
            setAudioBoostDb(Integer.parseInt(p[1]));
        } else if (cmd.equals("bypass") && p.length >= 2) {
            setBypassCharging("1".equals(p[1]) || "on".equals(p[1]));
        } else if (cmd.equals("input_mode") && p.length >= 2) {
            boolean pointer = "pointer".equals(p[1]);
            log("input_mode=" + p[1] + " remoteGrab=" + pointer);
            setRemoteGrab(pointer);
        } else if (cmd.equals("overlay_capture") && p.length >= 2) {
            boolean on = "on".equals(p[1]);
            log("overlay_capture=" + p[1] + " ownerBefore=" + remoteCaptureOwner);
            setOverlayCapture(on);
        } else if (cmd.equals("mm") && p.length >= 3) {
            mouseHover(Float.parseFloat(p[1]), Float.parseFloat(p[2]));
        } else if (cmd.equals("mc") && p.length >= 3) {
            mouseClick(Float.parseFloat(p[1]), Float.parseFloat(p[2]));
        } else if (cmd.equals("ms") && p.length >= 4) {
            mouseScroll(Float.parseFloat(p[1]), Float.parseFloat(p[2]),
                    Float.parseFloat(p[3]), p.length >= 5 ? Float.parseFloat(p[4]) : 0f);
        } else if (cmd.equals("mt")) {
            handleTouch(p);
        } else if (cmd.equals("tprof") && p.length >= 2) {
            touchProfile = Integer.parseInt(p[1]);
            log("touchProfile=" + touchProfile);
        } else if (cmd.equals("tstat")) {
            log("touchProfile=" + touchProfile + " moves=" + moveCount);
            moveCount = 0;
        } else if (cmd.equals("key") && p.length >= 2) {
            int code = Integer.parseInt(p[1]);
            int meta = p.length >= 3 ? Integer.parseInt(p[2]) : 0;
            long now = SystemClock.uptimeMillis();
            KeyEvent d = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta,
                    0, 0, 0, InputDevice.SOURCE_KEYBOARD);
            KeyEvent u = new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta,
                    0, 0, 0, InputDevice.SOURCE_KEYBOARD);
            boolean r1 = injSmart(d);
            boolean r2 = injSmart(u);
            log("key " + code + " disp=" + injDisplay() + " r=" + r1 + "/" + r2);
        } else if (cmd.equals("txt") && p.length >= 2) {
            String text = new String(android.util.Base64.decode(p[1], android.util.Base64.NO_WRAP), "UTF-8");
            KeyCharacterMap kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
            int sent = 0, okc = 0;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                KeyEvent[] evs = kcm.getEvents(new char[]{c});
                if (evs == null) {
                    log("txt no key for U+" + Integer.toHexString(c));
                    continue;
                }
                for (KeyEvent k : evs) {
                    long now = SystemClock.uptimeMillis();
                    KeyEvent ev = new KeyEvent(now, now, k.getAction(), k.getKeyCode(), 0,
                            k.getMetaState(), 0, 0, 0, InputDevice.SOURCE_KEYBOARD);
                    boolean ok = injSmart(ev);
                    if (ok) okc++;
                    sent++;
                    log("txt ev action=" + k.getAction() + " code=" + k.getKeyCode() + " meta="
                            + k.getMetaState() + " r=" + ok);
                }
            }
            log("txt len=" + text.length() + " sent=" + sent + " ok=" + okc);
        } else if (cmd.equals("am") && line.length() > 3) {
            final String rest = line.substring(3).trim();
            final int d = displayId;
            if (d <= 0) {
                log("am ignored (no vd id)");
                return;
            }
            launchOnVd(d, rest);
        } else if (cmd.equals("am0") && line.length() > 4) {
            final String rest = line.substring(4).trim();
            runAmAsync("/system/bin/am start --display 0 " + rest);
        } else if (cmd.equals("bl_off")) {
            // 只把平板面板背光写到0，保持系统 Awake/虚拟屏/解码/GL 预览继续；真正的 KEYCODE_SLEEP 会让系统暂停出帧。
            setPanelBacklight(false);
        } else if (cmd.equals("bl_on")) {
            setPanelBacklight(true);
        } else if (cmd.equals("vd_clean") && p.length >= 2) {
            vdClean(Integer.parseInt(p[1]));
        } else if (cmd.equals("exit_cleanup")) {
            exitCleanup();
        } else if (cmd.equals("vd_tasks") && p.length >= 2) {
            queryVdTasks(Integer.parseInt(p[1]));
        } else if (cmd.equals("vd_close") && p.length >= 3) {
            closeVdApp(Integer.parseInt(p[1]), p[2]);
        } else if (cmd.equals("vd_fs") && p.length >= 3) {
            forceStopVdApp(Integer.parseInt(p[1]), p[2]);
        } else if (cmd.equals("tlist")) {
            taskList();
        } else if (cmd.equals("tmove") && p.length >= 3) {
            taskMove(Integer.parseInt(p[1]), Integer.parseInt(p[2]));
        } else if (cmd.equals("vdtest") && p.length >= 4) {
            vdTestCreate(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
        } else if (cmd.equals("vdtest_off")) {
            vdTestRelease();
        } else if (cmd.equals("svc_test")) {
            svcTest();
        } else if (cmd.equals("need_binder")) {
            handover();
        } else if (cmd.equals("ime_on")) {
            imeOn();
        } else if (cmd.equals("ime_off")) {
            imeOff();
        } else if (cmd.equals("hangup_arm")) {
            hangupArm();
        } else if (cmd.equals("hangup_disarm")) {
            hangupHardReset();
        } else if (cmd.equals("hangup_toggle")) {
            if (!SYSTEM_HANGUP_ENABLED) {
                log("hangup toggle skipped: SYSTEM_HANGUP_ENABLED=false");
            } else {
                // 调试：守护直接切换（不经过电源键路由），插线/无线通用
                hangupPanelOn = !hangupPanelOn;
                hangupActive = !hangupPanelOn;
                hangupApplyDirect(hangupPanelOn);
                hangupBroadcastPanel(hangupPanelOn);
                log("hangup toggle(direct) panelOn=" + hangupPanelOn + " active=" + hangupActive);
            }
        } else if (cmd.equals("hangup_press")) {
            // 调试：模拟一次真实电源键按下（走完整路由：厂商108或插线补偿）
            onPowerRawPress("fifo");
        } else if (cmd.equals("hangup_state")) {
            log("hangup state armed=" + hangupArmed + " active=" + hangupActive
                    + " panelOn=" + hangupPanelOn + " ext=" + extDisplayConnected()
                    + " grabbed=" + remoteGrabWanted);
        } else if (cmd.equals("hangup_wm") && p.length >= 3) {
            // 调试：直接调厂商 IWindowManager.enableShortPressOnPowerBehaviorToToggleScreenOnOff(enable, screenBeginningOff)
            boolean en = "1".equals(p[1]) || "true".equals(p[1]);
            boolean off = "1".equals(p[2]) || "true".equals(p[2]);
            try {
                if (hangupResolve()) {
                    huWmEnable.invoke(huWmProxy, en, off);
                    log("hangup wm enable=" + en + " screenBeginningOff=" + off + " called");
                }
            } catch (Throwable t) {
                log("hangup wm err " + t);
            }
        } else {
            log("unknown cmd: " + line);
        }
    }

    static String shOut(String cmd) {
        try {
            Process pr = new ProcessBuilder("/system/bin/sh", "-c", cmd)
                    .redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader out = new BufferedReader(
                    new InputStreamReader(pr.getInputStream()))) {
                String o;
                while ((o = out.readLine()) != null) sb.append(o).append('\n');
            }
            pr.waitFor();
            return sb.toString().trim();
        } catch (Throwable t) {
            return "";
        }
    }

    static String readImeBackup() {
        try (FileInputStream in = new FileInputStream(IME_BACKUP)) {
            byte[] buf = new byte[256];
            int n = in.read(buf);
            return n <= 0 ? "" : new String(buf, 0, n, "UTF-8").trim();
        } catch (Throwable t) {
            return "";
        }
    }

    static void imeOn() {
        synchronized (IME_LOCK) {
            if (imeSwitched) return;
            try {
                String cur = shOut("/system/bin/settings get secure default_input_method");
                if (cur == null) cur = "";
                if (cur.equals(SAFE_IME)) {
                    log("ime already safe");
                    return;
                }
                String list = shOut("/system/bin/ime list -s");
                if (!list.contains(SAFE_IME)) {
                    log("ime safe unavailable list=" + list.replace('\n', ','));
                    return;
                }
                try (java.io.FileOutputStream fo = new java.io.FileOutputStream(IME_BACKUP)) {
                    fo.write(cur.getBytes("UTF-8"));
                }
                String r = shOut("/system/bin/ime set " + SAFE_IME);
                imeSwitched = true;
                log("ime on from='" + cur + "' -> " + SAFE_IME + " " + r);
            } catch (Throwable t) {
                log("ime on err " + t);
            }
        }
    }

    static void imeOff() {
        synchronized (IME_LOCK) {
            if (!imeSwitched) return;
            imeSwitched = false;
            try {
                String orig = readImeBackup();
                new File(IME_BACKUP).delete();
                if (!orig.isEmpty() && !orig.equals("null")) {
                    String r = shOut("/system/bin/ime set " + orig);
                    log("ime off -> " + orig + " " + r);
                } else {
                    log("ime off no backup");
                }
            } catch (Throwable t) {
                log("ime off err " + t);
            }
        }
    }

    /** 守护进程重启时若发现上次崩溃遗留的 IME 备份，恢复用户原输入法。 */
    static void imeRecoverLeftover() {
        File f = new File(IME_BACKUP);
        if (!f.exists()) return;
        String orig = readImeBackup();
        f.delete();
        if (!orig.isEmpty() && !orig.equals("null")) {
            String r = shOut("/system/bin/ime set " + orig);
            log("ime recovered -> " + orig + " " + r);
        } else {
            log("ime leftover empty");
        }
    }

    static void handleTouch(String[] p) throws Exception {        if (injDisplay() <= 0) return;
        // mt <action> <idx> <dt> <et> <n> <x> <y> <pid> ...
        int masked = Integer.parseInt(p[1]);
        int idx = Integer.parseInt(p[2]);
        long downTime = Long.parseLong(p[3]);
        long eventTime = Long.parseLong(p[4]);
        int n = Integer.parseInt(p[5]);
        if (n <= 0 || n > 10 || p.length < 6 + n * 3) return;
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[n];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[n];
        for (int i = 0; i < n; i++) {
            int o = 6 + i * 3;
            MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
            pp.id = Integer.parseInt(p[o + 2]);
            pp.toolType = MotionEvent.TOOL_TYPE_FINGER;
            props[i] = pp;
            MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
            pc.x = Float.parseFloat(p[o]);
            pc.y = Float.parseFloat(p[o + 1]);
            pc.pressure = 1f;
            pc.size = 1f;
            coords[i] = pc;
        }
        int action = masked | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        // 时延画像：
        // 0 = 同步注入 + 原始事件时间（现状）
        // 1 = 异步注入 + 原始事件时间
        // 2 = 异步注入 + 事件时间改为注入时刻（去掉管线积压造成的"事件很旧"的错觉）
        // 3 = DOWN/UP 同步、MOVE 异步 + 事件时间改为注入时刻
        long now = SystemClock.uptimeMillis();
        long age = now - eventTime;
        int imode;
        boolean freshTime = false;
        switch (touchProfile) {
            case 1: imode = 1; break;
            case 2: imode = 1; freshTime = true; break;
            case 3: imode = (masked == MotionEvent.ACTION_MOVE) ? 1 : 0; freshTime = true; break;
            default: imode = 0; break;
        }
        long et = freshTime ? now : eventTime;
        // deviceId 必须是 -1：这是真实输入/系统 input 注入使用的合法虚拟设备 id。
        // 之前传 0 时普通原生控件能收到点击，但部分 Chromium WebView（如 Via）会忽略拖拽 MOVE，表现为页面滑不动。
        MotionEvent ev = MotionEvent.obtain(downTime, et, action, n, props, coords,
                0, 0, 1f, 1f, -1, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        long t0 = SystemClock.uptimeMillis();
        boolean r = injMode(ev, imode);
        long cost = SystemClock.uptimeMillis() - t0;
        ev.recycle();
        if (masked == MotionEvent.ACTION_DOWN) moveCount = 0;
        if (masked == MotionEvent.ACTION_MOVE) moveCount++;
        if (masked == MotionEvent.ACTION_DOWN || masked == MotionEvent.ACTION_UP
                || masked == MotionEvent.ACTION_POINTER_DOWN || masked == MotionEvent.ACTION_POINTER_UP) {
            log("mt act=" + masked + " idx=" + idx + " n=" + n + " x0=" + p[6] + " y0=" + p[7]
                    + " disp=" + injDisplay() + " r=" + r
                    + " age=" + age + "ms inj=" + cost + "ms mode=" + imode + " prof=" + touchProfile);
        }
    }

    /** 触控注入时延画像（可用 tprof 命令热切换）。默认 2 = 异步注入 + 事件时间取注入时刻。 */
    static volatile int touchProfile = 2;
    static volatile int moveCount = 0;

    static MotionEvent mouseEvent(long downTime, long eventTime, int action, int buttonState,
                                  float x, float y, float vScroll, float hScroll) {
        MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
        pp.id = 0;
        pp.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
        pc.x = x;
        pc.y = y;
        pc.pressure = 1f;
        pc.size = 1f;
        if (action == MotionEvent.ACTION_SCROLL) {
            pc.setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll);
            pc.setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll);
        }
        return MotionEvent.obtain(downTime, eventTime, action, 1,
                new MotionEvent.PointerProperties[]{pp}, new MotionEvent.PointerCoords[]{pc},
                0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
    }

    static void mouseHover(float x, float y) {
        if (injDisplay() <= 0) return;
        long now = SystemClock.uptimeMillis();
        MotionEvent ev = mouseEvent(now, now, MotionEvent.ACTION_HOVER_MOVE, 0, x, y, 0, 0);
        try {
            inj(ev);
        } catch (Throwable t) {
            log("mm err " + t);
        }
        ev.recycle();
    }

    static void mouseClick(float x, float y) {
        if (injDisplay() <= 0) return;
        long now = SystemClock.uptimeMillis();
        MotionEvent h = mouseEvent(now, now, MotionEvent.ACTION_HOVER_MOVE, 0, x, y, 0, 0);
        MotionEvent d = mouseEvent(now, now, MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, x, y, 0, 0);
        try {
            inj(h);
            boolean r1 = inj(d);
            SystemClock.sleep(18);
            long t2 = SystemClock.uptimeMillis();
            MotionEvent u = mouseEvent(now, t2, MotionEvent.ACTION_UP, 0, x, y, 0, 0);
            boolean r2 = inj(u);
            u.recycle();
            log("mouse click " + x + "," + y + " disp=" + injDisplay() + " r=" + r1 + "/" + r2);
        } catch (Throwable t) {
            log("mc err " + t);
        }
        h.recycle();
        d.recycle();
    }

    static volatile long scrollLogAt = 0L;
    static volatile int scrollLogCount = 0;

    static void mouseScroll(float x, float y, float v, float hscroll) {
        if (injDisplay() <= 0) return;
        long now = SystemClock.uptimeMillis();
        MotionEvent ev = mouseEvent(now, now, MotionEvent.ACTION_SCROLL, 0, x, y, v, hscroll);
        try {
            boolean r = inj(ev);
            scrollLogCount++;
            if (!r || now - scrollLogAt >= 1000L) {
                log("mouse scroll v=" + v + " h=" + hscroll + " r=" + r + " events=" + scrollLogCount + "/s");
                scrollLogAt = now;
                scrollLogCount = 0;
            }
        } catch (Throwable t) {
            log("ms err " + t);
        }
        ev.recycle();
    }

    /**
     * 清理指定 display 上的全部 Task（虚拟屏销毁前调用）。
     * 反射 IActivityTaskManager.getTasks / removeTask，只动 displayId == vd 的任务。
     */
    static void vdClean(final int vd) {
        new Thread(() -> vdCleanNow(vd), "vd-clean").start();
    }

    /** 退出投送时只强制停止虚拟屏任务里的用户包；守护自身和系统核心包不动。 */
    static boolean vdExitStopAllowed(String pkg) {
        if (pkg == null || !pkg.matches("[A-Za-z0-9_.]+")) return false;
        if ("com.y700.probe".equals(pkg) || "android".equals(pkg)) return false;
        if (pkg.startsWith("com.android.systemui") || pkg.startsWith("com.android.providers.")
                || pkg.startsWith("com.android.server.")) return false;
        return true;
    }

    /** 该包当前存活的进程 PID（主进程 + 冒号子进程）。 */
    static String pidsOfPackage(String pkg) {
        StringBuilder sb = new StringBuilder();
        for (String line : shOut("/system/bin/ps -A -o PID,NAME").split("\n")) {
            String[] q = line.trim().split("\\s+");
            if (q.length < 2) continue;
            if (!q[1].equals(pkg) && !q[1].startsWith(pkg + ":")) continue;
            if (!q[0].matches("[0-9]+")) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(q[0]);
        }
        return sb.toString();
    }

    /** 同步 force-stop 一个包；若仍有残留进程，再由 root kill -9 兜底。 */
    static void forceStopPackageNow(String pkg, String why) {
        if (!vdExitStopAllowed(pkg)) {
            log("vd_exit skip protected pkg=" + pkg + " why=" + why);
            return;
        }
        String out = "";
        int rc = -1;
        try {
            Process pr = new ProcessBuilder("/system/bin/sh", "-c",
                    "/system/bin/am force-stop --user 0 " + pkg).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(pr.getInputStream()))) {
                String o;
                while ((o = br.readLine()) != null) sb.append(o).append(' ');
            }
            rc = pr.waitFor();
            out = sb.toString().trim();
        } catch (Throwable t) {
            out = String.valueOf(t);
        }
        String afterFs = pidsOfPackage(pkg);
        log("vd_exit force-stop pkg=" + pkg + " rc=" + rc + (out.isEmpty() ? "" : " out=" + out)
                + " why=" + why + " pidsAfterForceStop=" + (afterFs.isEmpty() ? "none" : afterFs));
        try { Thread.sleep(150); } catch (InterruptedException ignored) { }
        String left = pidsOfPackage(pkg);
        if (!left.isEmpty()) {
            log("vd_exit residual pkg=" + pkg + " pids=" + left + " -> kill -9");
            shOut("/system/bin/kill -9 " + left);
            try { Thread.sleep(100); } catch (InterruptedException ignored) { }
            String after = pidsOfPackage(pkg);
            log("vd_exit residual-after pkg=" + pkg + " pids=" + (after.isEmpty() ? "none" : after));
        } else {
            log("vd_exit pkg gone " + pkg);
        }
    }

    /** 收集虚拟屏任务所属包并逐个强制停止：removeTask 只清任务栈，不会杀进程/后台服务。 */
    static void forceStopVdTaskPackages(int vd, java.util.List<?> res, String why) {
        if (res == null) return;
        java.util.LinkedHashSet<String> pkgs = new java.util.LinkedHashSet<>();
        for (Object t : res) {
            android.content.ComponentName cn = componentOfTask(t);
            if (cn != null && cn.getPackageName() != null) pkgs.add(cn.getPackageName());
        }
        log("vd_exit packages vd=" + vd + " why=" + why + " list=" + pkgs);
        for (String pkg : pkgs) forceStopPackageNow(pkg, why);
    }

    /** 同步移除指定虚拟屏上的所有任务并强制停止对应应用；由 vdClean/exitCleanup 在后台线程调用。 */
    static void vdCleanNow(final int vd) {
            try {
                Class<?> atmCls = Class.forName("android.app.ActivityTaskManager");
                java.lang.reflect.Method gs = atmCls.getDeclaredMethod("getService");
                gs.setAccessible(true);
                Object svc = gs.invoke(null);
                if (svc == null) {
                    log("vd_clean no service");
                    return;
                }
                java.lang.reflect.Method gt = null;
                java.util.List<?> res = null;
                for (java.lang.reflect.Method m : svc.getClass().getMethods()) {
                    if ("getAllRootTaskInfosOnDisplay".equals(m.getName())
                            && m.getParameterTypes().length == 1) {
                        gt = m;
                        break;
                    }
                }
                if (gt != null) {
                    Object r = gt.invoke(svc, vd);
                    if (r instanceof java.util.List) res = (java.util.List<?>) r;
                }
                if (res == null) {
                    for (java.lang.reflect.Method m : svc.getClass().getMethods()) {
                        if ("getTasks".equals(m.getName()) && m.getParameterTypes().length == 4) {
                            gt = m;
                            break;
                        }
                    }
                    if (gt == null) {
                        StringBuilder sb = new StringBuilder("vd_clean no getTasks svc="
                                + svc.getClass().getName() + " methods=");
                        for (java.lang.reflect.Method m : svc.getClass().getMethods()) {
                            if (m.getName().toLowerCase().contains("task")) sb.append(m.getName())
                                    .append('/').append(m.getParameterTypes().length).append(' ');
                        }
                        log(sb.toString());
                        return;
                    }
                    Object r = gt.invoke(svc, 200, false, false, vd);
                    if (r instanceof java.util.List) res = (java.util.List<?>) r;
                }
                if (res == null) {
                    log("vd_clean bad result");
                    return;
                }
                java.lang.reflect.Method rm = null;
                for (java.lang.reflect.Method m : svc.getClass().getMethods()) {
                    if ("removeTask".equals(m.getName()) && m.getParameterTypes().length == 1) {
                        rm = m;
                        break;
                    }
                }
                if (rm == null) {
                    log("vd_clean no removeTask");
                    forceStopVdTaskPackages(vd, res, "vd_clean_no_remove");
                    return;
                }
                int n = 0;
                for (Object t : res) {
                    int tid = taskIdOf(t);
                    if (tid <= 0) continue;
                    try {
                        rm.invoke(svc, tid);
                        n++;
                        log("vd_clean removed task=" + tid);
                    } catch (Throwable e) {
                        log("vd_clean remove err task=" + tid + " " + e);
                    }
                }
                log("vd_clean done vd=" + vd + " removed=" + n);
                // 退出投送：移除任务只相当于划掉最近任务，进程/播放服务仍可能存活；按本次任务包逐个 force-stop。
                forceStopVdTaskPackages(vd, res, "vd_clean");
            } catch (Throwable t) {
                log("vd_clean err " + t);
            }
    }

    /** 首页确认彻底退出：先结束当前虚拟屏上打开的全部应用任务，再释放虚拟屏；宿主进程由 App 结束。 */
    static void exitCleanup() {
        new Thread(() -> {
            resetAudioBoost("exit_cleanup");
            setSoftwareRemoteCapture(false);
            hangupHardReset(); // 彻底退出：先还原电源策略与面板，再清理虚拟屏
            int id = activeVdId;
            if (vd != null && id > 0) {
                log("exit_cleanup start vd=" + id);
                vdCleanNow(id);
            } else {
                log("exit_cleanup no active vd");
            }
            releaseVd();
            log("exit_cleanup done");
        }, "exit-cleanup").start();
    }

    // ---------------- v0.6 虚拟屏真实任务：查询 / 按应用关闭 / 强制停止 ----------------
    // 系统最近任务只列默认显示屏，VD 内的任务必须由 root 守护反射 ATMS 获取；结果原子写入 App 私有目录 files/tasks.txt。
    static java.util.List<?> tasksOnDisplay(Object svc, int vd) throws Exception {
        java.lang.reflect.Method gt = null;
        java.util.List<?> res = null;
        for (java.lang.reflect.Method m : svc.getClass().getMethods()) {
            if ("getAllRootTaskInfosOnDisplay".equals(m.getName()) && m.getParameterTypes().length == 1) {
                gt = m;
                break;
            }
        }
        if (gt != null) {
            try {
                Object r = gt.invoke(svc, vd);
                if (r instanceof java.util.List) res = (java.util.List<?>) r;
            } catch (Throwable ignored) {
            }
        }
        if (res == null) {
            gt = findMethod(svc, "getTasks", 4);
            if (gt != null) {
                Object r = gt.invoke(svc, 200, false, false, vd);
                if (r instanceof java.util.List) res = (java.util.List<?>) r;
            }
        }
        return res == null ? new java.util.ArrayList<>() : res;
    }

    static android.content.ComponentName componentOfTask(Object t) {
        String[] taskFields = {"topActivity", "baseActivity", "origActivity", "realActivity"};
        for (String n : taskFields) {
            Object v = fieldOf(t, n);
            if (v instanceof android.content.ComponentName) return (android.content.ComponentName) v;
        }
        Object bi = fieldOf(t, "baseIntent");
        if (bi instanceof android.content.Intent) {
            android.content.ComponentName cn = ((android.content.Intent) bi).getComponent();
            if (cn != null) return cn;
        }
        return null;
    }

    static void writeTasksSnapshot(int vd, java.util.List<?> res) {
        File dir = sharedDir;
        if (dir == null) dir = new File("/data/user/0/com.y700.probe/files");
        StringBuilder sb = new StringBuilder();
        sb.append("ok ").append(System.currentTimeMillis()).append(' ').append(vd).append('\n');
        int n = 0;
        if (res != null) {
            for (Object t : res) {
                int tid = taskIdOf(t);
                android.content.ComponentName cn = componentOfTask(t);
                if (tid <= 0 || cn == null) continue;
                String pkg = cn.getPackageName();
                String cls = cn.getClassName();
                if (pkg == null || cls == null) continue;
                if ("com.y700.probe".equals(pkg)) continue; // 自己的虚拟屏桌面不是可关闭的用户任务
                sb.append("task ").append(tid).append(' ').append(pkg).append(' ').append(cls).append('\n');
                n++;
            }
        }
        sb.append("end ").append(n).append('\n');
        File tmp = new File(dir, "tasks.tmp");
        File out = new File(dir, "tasks.txt");
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            fo.write(sb.toString().getBytes("UTF-8"));
            if (n == 0 && res != null && sb.indexOf("task ")<0) {
                // keep header/end only
            }
        } catch (Throwable e) {
            log("vd_tasks write tmp err " + e);
            return;
        }
        tmp.setReadable(true, false);
        if (!tmp.renameTo(out)) {
            try (FileOutputStream fo = new FileOutputStream(out)) {
                fo.write(sb.toString().getBytes("UTF-8"));
            } catch (Throwable e) {
                log("vd_tasks write err " + e);
                return;
            }
            out.setReadable(true, false);
            tmp.delete();
        }
        log("vd_tasks vd=" + vd + " count=" + n);
    }

    static void queryVdTasks(final int vd) {
        if (vd <= 0) return;
        new Thread(() -> {
            try {
                Object svc = atmService();
                java.util.List<?> res = tasksOnDisplay(svc, vd);
                writeTasksSnapshot(vd, res);
            } catch (Throwable t) {
                log("vd_tasks err " + t);
                writeTasksSnapshot(vd, new java.util.ArrayList<>());
            }
        }, "vd-tasks").start();
    }

    /** 只移除该应用在指定虚拟屏上的任务（语义等同最近任务划走它），不 force-stop、不影响平板主屏同一应用。 */
    static void closeVdApp(final int vd, final String pkg) {
        if (vd <= 0 || pkg == null) return;
        new Thread(() -> {
            int removed = 0;
            try {
                Object svc = atmService();
                java.util.List<?> res = tasksOnDisplay(svc, vd);
                java.lang.reflect.Method rm = findMethod(svc, "removeTask", 1);
                if (rm == null) {
                    log("vd_close no removeTask");
                    return;
                }
                for (Object t : res) {
                    android.content.ComponentName cn = componentOfTask(t);
                    if (cn == null || !pkg.equals(cn.getPackageName())) continue;
                    int tid = taskIdOf(t);
                    if (tid <= 0) continue;
                    try {
                        rm.invoke(svc, tid);
                        removed++;
                        log("vd_close removed task=" + tid + " pkg=" + pkg);
                    } catch (Throwable e) {
                        log("vd_close remove err task=" + tid + " " + e);
                    }
                }
                Thread.sleep(700);
                writeTasksSnapshot(vd, tasksOnDisplay(svc, vd));
            } catch (Throwable t) {
                log("vd_close err " + t);
            }
            log("vd_close done vd=" + vd + " pkg=" + pkg + " removed=" + removed);
        }, "vd-close").start();
    }

    /** 仅用于应用卡死的兜底：会停止整个包（所有显示、后台服务），不是日常关闭按钮。 */
    static void forceStopVdApp(final int vd, final String pkg) {
        if (pkg == null || !pkg.matches("[A-Za-z0-9_.]+")) return;
        log("vd_fs force-stop " + pkg + " vd=" + vd);
        runAmAsync("/system/bin/am force-stop " + pkg);
        new Thread(() -> {
            try {
                Thread.sleep(650);
                Object svc = atmService();
                writeTasksSnapshot(vd, tasksOnDisplay(svc, vd));
            } catch (Throwable t) {
                log("vd_fs snapshot err " + t);
            }
        }, "vd-fs-sync").start();
    }

    static int taskIdOf(Object t) {
        Class<?> c = t.getClass();
        while (c != null) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField("taskId");
                f.setAccessible(true);
                return f.getInt(t);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable e) {
                return -1;
            }
        }
        return -1;
    }

    static Object atmService() throws Exception {
        Class<?> atmCls = Class.forName("android.app.ActivityTaskManager");
        java.lang.reflect.Method gs = atmCls.getDeclaredMethod("getService");
        gs.setAccessible(true);
        return gs.invoke(null);
    }

    static java.lang.reflect.Method findMethod(Object svc, String name, int argc) {
        for (java.lang.reflect.Method m : svc.getClass().getMethods()) {
            if (name.equals(m.getName()) && m.getParameterTypes().length == argc) return m;
        }
        return null;
    }

    static Object fieldOf(Object t, String name) {
        Class<?> c = t.getClass();
        while (c != null) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(t);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable e) {
                return null;
            }
        }
        return null;
    }

    static android.hardware.display.VirtualDisplay vdTest;
    static android.media.ImageReader vdTestReader;

    /** VIRTUAL_DISPLAY_FLAG_TRUSTED（@hide，值为 0x400）：只有 root/system 能用。 */
    static final int VIRTUAL_DISPLAY_FLAG_TRUSTED = 0x400;

    static android.content.Context systemContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        java.lang.reflect.Method sm = at.getDeclaredMethod("systemMain");
        sm.setAccessible(true);
        Object th = sm.invoke(null);
        java.lang.reflect.Method gc = at.getDeclaredMethod("getSystemContext");
        gc.setAccessible(true);
        return (android.content.Context) gc.invoke(th);
    }

    static String rootCause(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null) c = c.getCause();
        return c.toString();
    }

    /**
     * 验证用：由 root 进程创建「受信任」虚拟屏（TRUSTED），内容画到 ImageReader。
     * 受信任屏允许第三方 App 内部 startActivity 留在本屏（实测不受信任屏会被丢回 display 0）。
     */
    static void vdTestCreate(int w, int h, int dpi) {
        try {
            if (android.os.Looper.myLooper() == null) {
                android.os.Looper.prepare();
            }
            android.content.Context ctx = null;
            try {
                ctx = systemContext();
            } catch (Throwable t) {
                log("vdtest systemContext err " + rootCause(t));
            }
            if (ctx == null) {
                // 退路：直接走 IDisplayManager binder
                Class<?> smCls = Class.forName("android.os.ServiceManager");
                android.os.IBinder b = (android.os.IBinder) smCls
                        .getMethod("getService", String.class).invoke(null, "display");
                Class<?> stub = Class.forName("android.hardware.display.IDisplayManager$Stub");
                Object idm = stub.getMethod("asInterface", android.os.IBinder.class).invoke(null, b);
                StringBuilder sb = new StringBuilder("vdtest idm=" + idm.getClass().getName() + " ");
                for (java.lang.reflect.Method m : idm.getClass().getMethods()) {
                    if (m.getName().toLowerCase().contains("virtualdisplay")) {
                        sb.append(m.getName()).append('(');
                        for (Class<?> p : m.getParameterTypes()) sb.append(p.getSimpleName()).append(',');
                        sb.append(") ");
                    }
                }
                log(sb.toString());
                return;
            }
            android.hardware.display.DisplayManager dm =
                    ctx.getSystemService(android.hardware.display.DisplayManager.class);
            vdTestReader = android.media.ImageReader.newInstance(w, h,
                    android.graphics.PixelFormat.RGBA_8888, 2);
            int flags = android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                    | VIRTUAL_DISPLAY_FLAG_TRUSTED;
            vdTest = dm.createVirtualDisplay("y700-trusted", w, h, dpi,
                    vdTestReader.getSurface(), flags);
            if (vdTest == null) {
                log("vdtest create null");
                return;
            }
            log("vdtest created id=" + vdTest.getDisplay().getDisplayId() + " " + w + "x" + h
                    + " dpi=" + dpi + " flags=" + flags);
        } catch (Throwable t) {
            log("vdtest err " + rootCause(t));
        }
    }

    static void vdTestRelease() {
        try {
            if (vdTest != null) vdTest.release();
            if (vdTestReader != null) vdTestReader.close();
        } catch (Throwable t) {
            log("vdtest off err " + t);
        }
        vdTest = null;
        vdTestReader = null;
        log("vdtest released");
    }

    /** 验证：守护进程能否用 ServiceManager.addService 注册自己的 Binder（SELinux 是否放行）。 */
    static void svcTest() {
        svcRegister();
    }

    static android.hardware.display.VirtualDisplay vd;
    static volatile int activeVdId = -1;
    static android.content.Context sysCtx;

    static android.content.Context ctx() throws Exception {
        if (sysCtx == null) {
            if (android.os.Looper.myLooper() == null) android.os.Looper.prepare();
            sysCtx = systemContext();
        }
        return sysCtx;
    }

    /**
     * 由 root 守护进程创建「受信任」虚拟屏。
     * 调用方（App）通过 Binder 把渲染用 Surface 传进来；这里 clearCallingIdentity 后
     * 以 root 身份创建，从而拿到 VIRTUAL_DISPLAY_FLAG_TRUSTED 权限。
     */
    static int createTrustedVd(android.view.Surface s, int w, int h, int dpi, float requestedHz) throws Exception {
        android.hardware.display.DisplayManager dm =
                ctx().getSystemService(android.hardware.display.DisplayManager.class);
        releaseVd();
        if (requestedHz != 30f && requestedHz != 60f && requestedHz != 120f) requestedHz = 60f;
        // 仅通过原生 VD 配置指定刷新率，让系统按该节奏给虚拟屏派发 vsync；App 自己按目标帧率运行，Mirror 不做跳帧/限速。
        // OWN_CONTENT_ONLY：受信任屏默认会镜像主屏（DisplayDevice mDisplayIdToMirror=0），
        // 投送瞬间主屏内容（含预览 chrome）被镜像回 VD → 鬼影递归重叠。必须只呈现自身内容。
        int flags = android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                | android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                | VIRTUAL_DISPLAY_FLAG_TRUSTED;
        try {
            android.hardware.display.VirtualDisplayConfig cfg =
                    new android.hardware.display.VirtualDisplayConfig.Builder("y700-vd", w, h, dpi)
                            .setFlags(flags).setSurface(s).setRequestedRefreshRate(requestedHz).build();
            vd = dm.createVirtualDisplay(cfg);
        } catch (Throwable t) {
            log("vd native refresh create fail hz=" + requestedHz + " err=" + rootCause(t) + " -> legacy");
            vd = null;
        }
        if (vd == null) vd = dm.createVirtualDisplay("y700-vd", w, h, dpi, s, flags);
        if (vd == null) return -1;
        int id = vd.getDisplay().getDisplayId();
        activeVdId = id;
        String actual = "?";
        try {
            if (vd.getDisplay() != null && vd.getDisplay().getMode() != null)
                actual = String.format(java.util.Locale.US, "%.2f", vd.getDisplay().getMode().getRefreshRate());
        } catch (Throwable ignored) { }
        log("vd created id=" + id + " " + w + "x" + h + " dpi=" + dpi + " requestedHz=" + requestedHz + " actualHz=" + actual + " flags=" + flags);
        return id;
    }

    static void releaseVd() {
        if (vd != null) {
            try {
                vd.release();
            } catch (Throwable ignored) {
            }
            vd = null;
            activeVdId = -1;
            log("vd released");
        }
    }

    /** 注册 Binder 服务 y700vd：code 1 = 创建受信任虚拟屏，code 2 = 释放。 */
    static void svcRegister() {
        try {
            android.os.IBinder b = new android.os.Binder() {                @Override
                protected boolean onTransact(int code, android.os.Parcel data,
                        android.os.Parcel reply, int flags) {
                    try {
                        switch (code) {
                            case 1: {
                                data.enforceInterface("y700vd");
                                android.view.Surface s = data.readParcelable(
                                        android.view.Surface.class.getClassLoader());
                                int w = data.readInt();
                                int h = data.readInt();
                                int dpi = data.readInt();
                                float requestedHz = data.dataAvail() >= 4 ? data.readFloat() : 60f;
                                long token = android.os.Binder.clearCallingIdentity();
                                int id = -1;
                                String err = null;
                                try {
                                    id = createTrustedVd(s, w, h, dpi, requestedHz);
                                } catch (Throwable t) {
                                    err = rootCause(t);
                                    log("vd create err " + err);
                                }
                                android.os.Binder.restoreCallingIdentity(token);
                                reply.writeNoException();
                                reply.writeInt(id);
                                reply.writeString(err);
                                return true;
                            }
                            case 2: {
                                data.enforceInterface("y700vd");
                                long token = android.os.Binder.clearCallingIdentity();
                                releaseVd();
                                android.os.Binder.restoreCallingIdentity(token);
                                reply.writeNoException();
                                reply.writeInt(1);
                                return true;
                            }
                            case 10: { // 拉取式抓一帧外接屏：入参 (int displayId, int capW, int capH)
                                data.enforceInterface("y700vd");
                                int dispId = data.readInt();
                                int capW = data.readInt();
                                int capH = data.readInt();
                                long token = android.os.Binder.clearCallingIdentity();
                                ScreenCaptureSource.Frame fr = null;
                                String err = null;
                                try {
                                    fr = ScreenCaptureSource.captureOnce(dispId, capW, capH);
                                    err = fr.err;
                                } catch (Throwable t) {
                                    err = String.valueOf(t);
                                } finally {
                                    android.os.Binder.restoreCallingIdentity(token);
                                }
                                reply.writeNoException();
                                reply.writeString(err);
                                reply.writeString(fr != null && fr.cs != null ? fr.cs.getName() : null);
                                reply.writeInt(fr != null && fr.secure ? 1 : 0);
                                reply.writeLong(fr != null ? fr.capMs : 0L);
                                if (fr != null && fr.hb != null) {
                                    try {
                                        reply.writeInt(1);
                                        fr.hb.writeToParcel(reply, 0);
                                    } finally {
                                        fr.hb.close(); // 守护侧副本立即关闭，句柄已随 Parcel 复制给 App
                                    }
                                } else {
                                    reply.writeInt(0);
                                }
                                return true;
                            }
                            case 11: { // 兼容空操作：拉取式无守护常驻抓帧线程，App 停止调用即停
                                data.enforceInterface("y700vd");
                                reply.writeNoException();
                                reply.writeInt(1);
                                return true;
                            }
                            default:
                                try {
                                    return super.onTransact(code, data, reply, flags);
                                } catch (android.os.RemoteException e) {
                                    return false;
                                }
                        }
                    } catch (Throwable t) {
                        log("vd binder err " + rootCause(t));
                        return false;
                    }
                }
            };
            Class<?> smCls = Class.forName("android.os.ServiceManager");
            java.lang.reflect.Method add = smCls.getDeclaredMethod("addService",
                    String.class, android.os.IBinder.class);
            add.setAccessible(true);
            add.invoke(null, "y700vd", b);
            svcBinder = b;
            log("svc registered y700vd");
        } catch (Throwable t) {
            log("svc register err " + rootCause(t));
        }
    }

    static android.os.IBinder svcBinder;

    /** 把自己的 Binder 通过 App 的 ContentProvider 交给 App 进程（App 不能直接 getService）。 */
    static void handover() {
        try {
            if (svcBinder == null) {
                svcRegister();
            }
            if (svcBinder == null) {
                log("handover no binder");
                return;
            }
            android.os.Bundle extras = new android.os.Bundle();
            extras.putBinder("binder", svcBinder);
            android.content.Intent it = new android.content.Intent("com.y700.probe.HANDOVER");
            it.setPackage("com.y700.probe");
            it.putExtra("b", extras);
            ctx().sendBroadcast(it);
            log("handover sent");
        } catch (Throwable t) {
            log("handover err " + rootCause(t));
        }
    }

    /** 诊断：打印所有 root task（taskId / displayId / 顶层 Activity）。 */    static void taskList() {
        new Thread(() -> {
            try {
                Object svc = atmService();
                java.lang.reflect.Method m = findMethod(svc, "getAllRootTaskInfos", 0);
                if (m == null) {
                    log("tlist no getAllRootTaskInfos");
                    return;
                }
                Object r = m.invoke(svc);
                if (!(r instanceof java.util.List)) {
                    log("tlist bad result " + r);
                    return;
                }
                for (Object t : (java.util.List<?>) r) {
                    log("tlist task=" + taskIdOf(t) + " disp=" + fieldOf(t, "displayId")
                            + " top=" + fieldOf(t, "topActivity") + " base=" + fieldOf(t, "baseIntent"));
                }
            } catch (Throwable t) {
                log("tlist err " + t);
            }
        }, "tlist").start();
    }

    /** 把 root task 搬到指定 display（root 强搬，验证能否绕开 untrusted 限制）。 */
    static void taskMove(final int tid, final int disp) {
        new Thread(() -> {
            try {
                Object svc = atmService();
                java.lang.reflect.Method m = findMethod(svc, "moveRootTaskToDisplay", 2);
                if (m == null) {
                    log("tmove no moveRootTaskToDisplay");
                    return;
                }
                m.invoke(svc, tid, disp);
                log("tmove ok task=" + tid + " -> disp=" + disp);
            } catch (Throwable t) {
                log("tmove err task=" + tid + " disp=" + disp + " " + t);
            }
        }, "tmove").start();
    }

    static String launchPkgOf(String rest) {
        String[] a = rest.trim().split("\\s+");
        for (int i = 0; i + 1 < a.length; i++) {
            if ("-n".equals(a[i]) || "--component".equals(a[i])) {
                String comp = a[i + 1];
                int slash = comp.indexOf('/');
                if (slash > 0) return comp.substring(0, slash);
                int brace = comp.indexOf('{');
                if (brace >= 0) {
                    int slash2 = comp.indexOf('/', slash + 1);
                    if (slash2 > 0) return comp.substring(brace + 1, slash2);
                }
            }
        }
        return null;
    }

    /**
     * 在 VD 上启动应用前，先处理“该应用已在平板普通界面打开”的竞态：
     * 同包名任务若在 display 0，直接用 root 的 moveRootTaskToDisplay 迁到目标 VD，再执行启动。
     * 这样保留已有任务状态，又不会被系统把普通界面的任务带到前台；已在 VD 的任务不重复搬移。
     */
    /**
     * “主页”按钮不是系统 HOME，而是启动我们自己的 DeskActivity；正在播放且允许自动画中画的视频应用
     * （如视界 MPV）会把它当成离开应用，被系统缩成右下角 PiP。回桌面前临时把当前可见第三方任务的
     * PICTURE_IN_PICTURE 设为 ignore，桌面稳定后恢复原 appop，这样主页只把播放应用留在后台全屏任务里。
     */
    static java.util.Map<String, String> suppressPipForHome(int vd) {
        java.util.LinkedHashMap<String, String> saved = new java.util.LinkedHashMap<>();
        try {
            Object svc = atmService();
            for (Object t : tasksOnDisplay(svc, vd)) {
                Object vis = fieldOf(t, "visible");
                if (!Boolean.TRUE.equals(vis)) continue;
                android.content.ComponentName cn = componentOfTask(t);
                if (cn == null) continue;
                String pkg = cn.getPackageName();
                if (pkg == null || "com.y700.probe".equals(pkg)) continue;
                String cur = shOut("/system/bin/cmd appops get " + pkg + " PICTURE_IN_PICTURE").trim();
                int colon = cur.lastIndexOf(':');
                if (colon < 0) { log("pip home skip pkg=" + pkg + " op=" + cur); continue; }
                String mode = cur.substring(colon + 1).trim();
                int semi = mode.indexOf(';');
                if (semi >= 0) mode = mode.substring(0, semi).trim();
                if (mode.isEmpty() || "ignore".equals(mode) || "errored".equals(mode)) continue;
                shOut("/system/bin/cmd appops set " + pkg + " PICTURE_IN_PICTURE ignore");
                String chk = shOut("/system/bin/cmd appops get " + pkg + " PICTURE_IN_PICTURE").trim();
                if (chk.contains("ignore")) {
                    saved.put(pkg, mode);
                    log("pip home suppress pkg=" + pkg + " was=" + mode);
                } else {
                    log("pip home suppress failed pkg=" + pkg + " op=" + chk);
                }
            }
        } catch (Throwable t) {
            log("pip home suppress err " + t);
        }
        return saved;
    }

    static void restorePipAfterHome(java.util.Map<String, String> saved) {
        if (saved == null) return;
        for (java.util.Map.Entry<String, String> e : saved.entrySet()) {
            String out = shOut("/system/bin/cmd appops set " + e.getKey() + " PICTURE_IN_PICTURE " + e.getValue()).trim();
            String chk = shOut("/system/bin/cmd appops get " + e.getKey() + " PICTURE_IN_PICTURE").trim();
            log("pip home restore pkg=" + e.getKey() + " to=" + e.getValue() + " result=" + chk + (out.isEmpty() ? "" : " " + out));
        }
    }

    /**
     * 新架构（外接屏直出）：把第三方 App 直接启动到外接 HDMI 屏并保证铺满。
     * 命令格式：ext_launch <displayId> <w> <h> <pkg> <rest...>，rest 形如 "-n pkg/.Act"。
     * ZUI PC 模式常把新 Activity 开成 freeform 小窗，这里在落点确认后自动 am task resize 铺满。
     */
    static void extLaunch(final int d, final int dw, final int dh, final String pkg, final String rest) {
        new Thread(() -> {
            try {
                if (d <= 0 || pkg == null || pkg.isEmpty()) { log("ext_launch bad args d=" + d + " pkg=" + pkg); return; }
                String cmd = "/system/bin/am start --display " + d + " --windowingMode 1 " + rest;
                log("ext_launch exec " + cmd);
                String out = shOut(cmd);
                if (!out.isEmpty()) log("ext_launch out> " + out.replace('\n', ' '));
                Object svc = atmService();
                long end = SystemClock.uptimeMillis() + 2200;
                int tid = -1;
                int tries = 0;
                while (SystemClock.uptimeMillis() < end) {
                    tries++;
                    for (Object t : tasksOnDisplay(svc, d)) {
                        android.content.ComponentName cn = componentOfTask(t);
                        if (cn != null && pkg.equals(cn.getPackageName())) { tid = taskIdOf(t); break; }
                    }
                    if (tid > 0) break;
                    // 落点不在 ext：把该包在主屏的任务迁到 ext（热插拔/复用已有任务时会发生）
                    if (tries % 4 == 0) {
                        java.lang.reflect.Method mv = findMethod(svc, "moveRootTaskToDisplay", 2);
                        if (mv != null) {
                            for (Object t : tasksOnDisplay(svc, 0)) {
                                android.content.ComponentName cn = componentOfTask(t);
                                if (cn == null || !pkg.equals(cn.getPackageName())) continue;
                                int id = taskIdOf(t);
                                if (id <= 0) continue;
                                try { mv.invoke(svc, id, d); log("ext_launch move task=" + id + " 0->" + d); } catch (Throwable e) { log("ext_launch move err " + e); }
                            }
                        }
                    }
                    Thread.sleep(90);
                }
                if (tid <= 0) { log("ext_launch fail: task not on ext d=" + d + " pkg=" + pkg); return; }
                log("ext_launch task=" + tid + " pkg=" + pkg + " d=" + d);
                if (dw > 0 && dh > 0) {
                    String rz = shOut("/system/bin/am task resize " + tid + " 0 0 " + dw + " " + dh);
                    log("ext_launch resize task=" + tid + " -> " + dw + "x" + dh + (rz.isEmpty() ? "" : " out=" + rz.replace('\n', ' ')));
                    Thread.sleep(160);
                }
                for (Object t : tasksOnDisplay(svc, d)) {
                    if (taskIdOf(t) != tid) continue;
                    Object b = fieldOf(t, "bounds");
                    if (b == null) b = fieldOf(t, "mBounds");
                    log("ext_launch final task=" + tid + " bounds=" + b);
                    break;
                }
            } catch (Throwable t) {
                log("ext_launch err " + t);
            }
        }, "ext-launch").start();
    }

    /** 外接屏回桌面（ZUI 扩展桌面 SecondaryDisplayLauncher），先抑制画中画防止播放器缩成电视角落小窗。 */
    static void extHome(final int d) {
        if (d <= 0) return;
        new Thread(() -> {
            java.util.Map<String, String> pipSaved = suppressPipForHome(d);
            String r = shOut("/system/bin/am start --display " + d + " --windowingMode 1 -n com.zui.launcher/.secondarydisplay.SecondaryDisplayLauncher");
            log("ext_home d=" + d + " out=" + (r.isEmpty() ? "ok" : r.replace('\n', ' ')));
            try { Thread.sleep(800); } catch (InterruptedException ignored) { }
            if (pipSaved != null && !pipSaved.isEmpty()) restorePipAfterHome(pipSaved);
        }, "ext-home").start();
    }

    /** 仅移除指定 display 上匹配 pkg 的任务（removeTask，不 force-stop，绝不影响平板主屏同一 App）。返回移除个数。 */
    static int removePkgTasksOnDisplaySync(int d, String pkg) {
        if (d <= 0 || pkg == null || pkg.isEmpty() || "com.y700.probe".equals(pkg)) return 0;
        int removed = 0;
        try {
            Object svc = atmService();
            java.lang.reflect.Method rm = findMethod(svc, "removeTask", 1);
            if (rm == null) return 0;
            for (Object t : tasksOnDisplay(svc, d)) {
                android.content.ComponentName cn = componentOfTask(t);
                if (cn == null || !pkg.equals(cn.getPackageName())) continue;
                int tid = taskIdOf(t);
                if (tid > 0) {
                    try { rm.invoke(svc, tid); removed++; } catch (Throwable e) { log("ext rm task err " + e); }
                }
            }
        } catch (Throwable t) {
            log("removePkgTasksOnDisplay err " + t);
        }
        return removed;
    }

    /** 退出直出控制台清理：只移除 ext 上的第三方应用任务（保留 ZUI launcher/systemui/输入法），不 force-stop。 */
    static void extCleanTasks(final int d) {
        if (d <= 0) return;
        new Thread(() -> {
            int removed = 0;
            try {
                Object svc = atmService();
                java.lang.reflect.Method rm = findMethod(svc, "removeTask", 1);
                if (rm == null) return;
                for (Object t : tasksOnDisplay(svc, d)) {
                    android.content.ComponentName cn = componentOfTask(t);
                    if (cn == null) continue;
                    String pkg = cn.getPackageName();
                    if (pkg == null || "com.y700.probe".equals(pkg) || "com.zui.launcher".equals(pkg)
                            || pkg.startsWith("com.android.systemui") || pkg.startsWith("com.zui.")) continue;
                    int tid = taskIdOf(t);
                    if (tid > 0) {
                        try { rm.invoke(svc, tid); removed++; } catch (Throwable ignored) { }
                    }
                }
            } catch (Throwable t) {
                log("ext_clean err " + t);
            }
            log("ext_clean done d=" + d + " removed=" + removed);
        }, "ext-clean").start();
    }

    static void writeExtLaunchResult(long token, int d, int ok, String pkg, int l, int t, int r, int b) {
        File dir = sharedDir;
        if (dir == null) dir = new File("/data/user/0/com.y700.probe/files");
        String line = "result " + token + " " + d + " " + ok + " " + pkg + " " + l + " " + t + " " + r + " " + b + "\n";
        File tmp = new File(dir, "ext_launch.tmp");
        File out = new File(dir, "ext_launch.txt");
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            fo.write(line.getBytes("UTF-8"));
        } catch (Throwable e) {
            log("ext_launch write tmp err " + e);
            return;
        }
        tmp.setReadable(true, false);
        if (!tmp.renameTo(out)) {
            try (FileOutputStream fo = new FileOutputStream(out)) {
                fo.write(line.getBytes("UTF-8"));
            } catch (Throwable ignored) { }
            out.setReadable(true, false);
            tmp.delete();
        }
    }

    /**
     * 直出控制台「点一个 App 投到显示器」：关旧开新（prevPkg 与本次不同则先 removeTask 关旧）→ 启动到 ext
     * → 校验落点在 ext（不在则迁移）→ ZUI freeform 兜底 resize 铺满物理全屏 → 写 files/ext_launch.txt 结果。
     */
    static void extCastLaunch(final long token, final int d, final String pkg, final String cls, final String prevPkg) {
        if (!pkg.matches("[A-Za-z0-9_.]+") || !cls.matches("[A-Za-z0-9_.$]+")) return;
        if ("com.y700.probe".equals(pkg) || d <= 0) return;
        new Thread(() -> {
            java.util.Map<String, String> pipSaved = suppressPipForHome(d);
            try {
                android.hardware.display.DisplayManager dm =
                        (android.hardware.display.DisplayManager) ctx().getSystemService(android.content.Context.DISPLAY_SERVICE);
                android.view.Display disp = dm != null ? dm.getDisplay(d) : null;
                if (disp == null || disp.getMode() == null) {
                    writeExtLaunchResult(token, d, 0, pkg, 0, 0, 0, 0);
                    return;
                }
                int mw = disp.getMode().getPhysicalWidth(), mh = disp.getMode().getPhysicalHeight();
                writeExtLaunchResult(token, d, -1, pkg, 0, 0, mw, mh); // -1 = 启动中

                Object svc = atmService();
                if (prevPkg != null && !"-".equals(prevPkg) && !prevPkg.equals(pkg)) {
                    int rm = removePkgTasksOnDisplaySync(d, prevPkg);
                    log("ext_cast close prev pkg=" + prevPkg + " removed=" + rm);
                    if (rm > 0) Thread.sleep(250);
                }

                // 若该 App 任务已在平板主屏，先迁到 ext 复用原进程；再显式在 ext 启动目标 Activity
                try {
                    java.lang.reflect.Method mv = findMethod(svc, "moveRootTaskToDisplay", 2);
                    if (mv != null) {
                        for (Object t : tasksOnDisplay(svc, 0)) {
                            android.content.ComponentName cn = componentOfTask(t);
                            if (cn == null || !pkg.equals(cn.getPackageName())) continue;
                            int id = taskIdOf(t);
                            if (id > 0) {
                                try { mv.invoke(svc, id, d); log("ext_cast pre-move task=" + id + " 0->" + d); } catch (Throwable ignored) { }
                            }
                        }
                    }
                } catch (Throwable ignored) { }

                String out = shOut("/system/bin/am start --display " + d + " --windowingMode 1 -n " + pkg + "/" + cls);
                if (!out.isEmpty()) log("ext_cast am out> " + out.replace('\n', ' '));
                ensureLaunchOnVd(d, pkg, "-n " + pkg + "/" + cls);

                int tid = -1;
                long end = SystemClock.uptimeMillis() + 3000;
                while (SystemClock.uptimeMillis() < end) {
                    for (Object t : tasksOnDisplay(svc, d)) {
                        android.content.ComponentName cn = componentOfTask(t);
                        if (cn != null && pkg.equals(cn.getPackageName())) { tid = taskIdOf(t); break; }
                    }
                    if (tid > 0) break;
                    Thread.sleep(100);
                }
                if (tid <= 0) {
                    writeExtLaunchResult(token, d, 0, pkg, 0, 0, 0, 0);
                    log("ext_cast FAIL task not on ext d=" + d + " pkg=" + pkg);
                    return;
                }

                // ZUI PC 模式常落成 freeform 小窗：resize 到全屏物理尺寸并复查 bounds（最多 3 次）
                int l = 0, tp = 0, r = 0, b = 0;
                boolean full = false;
                for (int attempt = 0; attempt < 3; attempt++) {
                    shOut("/system/bin/am task resize " + tid + " 0 0 " + mw + " " + mh);
                    Thread.sleep(280);
                    for (Object t : tasksOnDisplay(svc, d)) {
                        if (taskIdOf(t) != tid) continue;
                        Object bo = fieldOf(t, "bounds");
                        if (bo instanceof android.graphics.Rect) {
                            android.graphics.Rect rc = (android.graphics.Rect) bo;
                            l = rc.left; tp = rc.top; r = rc.right; b = rc.bottom;
                            full = Math.abs(l) <= 4 && Math.abs(tp) <= 4
                                    && Math.abs(r - mw) <= 12 && Math.abs(b - mh) <= 12;
                        }
                        break;
                    }
                    if (full) break;
                    log("ext_cast bounds not full attempt=" + attempt + " " + l + "," + tp + " " + r + "x" + b);
                }
                log("ext_cast final task=" + tid + " full=" + full + " bounds=" + l + "," + tp + " " + r + "x" + b);
                writeExtLaunchResult(token, d, full ? 1 : 0, pkg, l, tp, r, b);
                writeTasksSnapshot(d, tasksOnDisplay(svc, d));
            } catch (Throwable t) {
                log("ext_cast err " + t);
                writeExtLaunchResult(token, d, 0, pkg, 0, 0, 0, 0);
            } finally {
                if (pipSaved != null && !pipSaved.isEmpty()) {
                    try { Thread.sleep(800); } catch (InterruptedException ignored) { }
                    restorePipAfterHome(pipSaved);
                }
            }
        }, "ext-cast-launch").start();
    }

    static void launchOnVd(final int vd, final String rest) {
        new Thread(() -> {
            String pkg = launchPkgOf(rest);
            java.util.Map<String, String> pipSaved = null;
            if ("com.y700.probe".equals(pkg) && rest.contains("DeskActivity")) {
                pipSaved = suppressPipForHome(vd);
            }
            if (pkg != null && !"com.y700.probe".equals(pkg)) {
                try {
                    Object svc = atmService();
                    java.lang.reflect.Method mv = findMethod(svc, "moveRootTaskToDisplay", 2);
                    if (mv != null) {
                        java.util.List<?> mainTasks = tasksOnDisplay(svc, 0);
                        int moved = 0;
                        for (Object t : mainTasks) {
                            android.content.ComponentName cn = componentOfTask(t);
                            if (cn == null || !pkg.equals(cn.getPackageName())) continue;
                            int tid = taskIdOf(t);
                            if (tid <= 0) continue;
                            try {
                                mv.invoke(svc, tid, vd);
                                moved++;
                                log("am pre-move task=" + tid + " pkg=" + pkg + " 0->" + vd);
                            } catch (Throwable e) {
                                log("am pre-move err task=" + tid + " " + e);
                            }
                        }
                        if (moved > 0) Thread.sleep(280);
                    }
                } catch (Throwable t) {
                    log("am pre-move fail " + t);
                }
            }
            runAmAsync("/system/bin/am start --display " + vd + " --windowingMode 1 " + rest);
            // 热回插电视后，系统可能把新 Activity 错误投到外接屏（--display <vd> 被忽略）；以实际任务落点为准纠正回 VD。
            if (pkg != null) ensureLaunchOnVd(vd, pkg, rest);
            if (pipSaved != null && !pipSaved.isEmpty()) {
                try { Thread.sleep(800); } catch (InterruptedException ignored) { }
                restorePipAfterHome(pipSaved);
            }
        }, "am-launch").start();
    }

    /** 核对本次启动的真实任务落点：系统把新任务放到了主屏/外接屏时迁回目标 VD；仅针对 -n 指定的组件。 */
    static void ensureLaunchOnVd(int vd, String pkg, String rest) {
        boolean own = "com.y700.probe".equals(pkg);
        String onlyCls = own ? ("com.y700.probe." + (rest.contains("DeskActivity") ? "DeskActivity" : "")) : null;
        if (onlyCls != null && "com.y700.probe.".equals(onlyCls)) return; // 不干预其他自身 Activity
        try {
            Object svc = atmService();
            java.lang.reflect.Method mv = findMethod(svc, "moveRootTaskToDisplay", 2);
            if (mv == null) return;
            android.hardware.display.DisplayManager dm = ctx().getSystemService(android.hardware.display.DisplayManager.class);
            long end = SystemClock.uptimeMillis() + 1300;
            while (SystemClock.uptimeMillis() < end) {
                boolean foundOnVd = false;
                for (Object t : tasksOnDisplay(svc, vd)) {
                    android.content.ComponentName cn = componentOfTask(t);
                    if (cn != null && pkg.equals(cn.getPackageName()) && (onlyCls == null || onlyCls.equals(cn.getClassName()))) {
                        foundOnVd = true;
                        break;
                    }
                }
                if (foundOnVd) return;
                int moved = 0;
                if (dm != null) {
                    for (android.view.Display d : dm.getDisplays()) {
                        int did = d.getDisplayId();
                        if (did == vd) continue;
                        for (Object t : tasksOnDisplay(svc, did)) {
                            android.content.ComponentName cn = componentOfTask(t);
                            if (cn == null || !pkg.equals(cn.getPackageName())) continue;
                            if (onlyCls != null && !onlyCls.equals(cn.getClassName())) continue;
                            int tid = taskIdOf(t);
                            if (tid <= 0) continue;
                            try {
                                mv.invoke(svc, tid, vd);
                                moved++;
                                log("am post-move task=" + tid + " pkg=" + pkg + " " + did + "->" + vd);
                            } catch (Throwable e) {
                                log("am post-move err task=" + tid + " " + e);
                            }
                        }
                    }
                }
                if (moved > 0) {
                    Thread.sleep(120);
                    return;
                }
                Thread.sleep(70);
            }
            log("am post-check timeout pkg=" + pkg + " vd=" + vd);
        } catch (Throwable t) {
            log("am post-move fail " + t);
        }
    }

    static void runAmAsync(final String cmd) {        log("exec " + cmd);
        new Thread(() -> {
            try {
                Process pr = new ProcessBuilder("/system/bin/sh", "-c", cmd)
                        .redirectErrorStream(true).start();
                try (BufferedReader out = new BufferedReader(
                        new InputStreamReader(pr.getInputStream()))) {
                    String o;
                    while ((o = out.readLine()) != null) log("am> " + o);
                }
                log("am rc=" + pr.waitFor());
            } catch (Throwable t) {
                log("am err " + t);
            }
        }, "am-exec").start();
    }
}
