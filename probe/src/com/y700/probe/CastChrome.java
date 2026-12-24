package com.y700.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * 投送中的底部一体控制台（v0.5 石墨墨绿 · 单行大按钮版），按 1600×1002 虚拟画布绘制后等比适配屏幕。
 *  - y=0..900（1600×900，严格 16:9）是视频区域：本 View 不在该区域画任何东西，也不消费触摸。
 *  - y=900..1002（对应真机 194px 高）是整块石墨底控制台，只有一行，全部垂直居中：
 *      左侧：返回 / 主页 / 多任务 / 应用 四个大号圆角按钮（90×78）
 *      中间：两行遥测面板（上：输出+刷新率 / 实时帧率 / 旁路充电标志；下：渲染 / GPU / CPU / 内存）
 *      右侧：声音增强 / 仅电视 / 翻转界面 / 立即息屏 / 断开（94/94/86/82/84×78）；仅电视为受HDMI可用性约束的资源开关
 * 电视端不复用宿主触摸实例；纯桌面由 TvDockOverlay 调用只读 drawTvDock 镜像到底部，App 内长按主页由 drawTvFloatDock
 * 画半透明浮出 Dock（共用同一实例/焦点/遥测 + 3秒倒计时线），其余时候保持纯 16:9 满屏。
 */
public class CastChrome extends View {
    public interface Listener {
        void onBack();
        void onHome();
        void onRecents();
        void onApps();
        void onRotateUi();
        void onSleepNow();
        void onHdmiBoost();
        void onBypassToggle();
        void onOnlyTv();
        void onDisconnect();
        void onCastExitConfirmed();
        void onCastExitCanceled();
    }

    static final float DW = 1600f, DH = 1002f, DECK_TOP = 900f;
    static final int INK = 0xFF052017;
    static final int JADE = 0xFF4ADEA8;
    static final int JADE_SOFT = 0xFF7BEBC2;
    static final int TEXT = 0xFFF3F7F4;
    static final int TEXT2 = 0xFFD2DED8;
    static final int MUTED = 0xFF93A89F;
    static final int DANGER_TEXT = 0xFFFF9B95;

    Listener listener;
    String outRes = "3840×2160";
    String outUnit = "60Hz";
    int targetHz = 60; // 首屏选择的虚拟屏帧率（30/60/120）：决定渲染压力预算与帧率稳定判定
    float fps = 0f;
    float renderMs = 0f;
    int gpu = -1, cpu = -1;
    int bypass = -1; // 1=旁路充电已开启，0=未开启，-1=未知
    long memUsed = 0, memTotal = 0;
    int hdmiBoostDb = 0; // HDMI 声音增强档位（0=关，3/6/9/12/15/18 dB）；root 守护在 HDMI 输出时实际启用 LoudnessEnhancer 目标增益
    boolean hdmiPresent = false; // 仅外接 HDMI 输出可用时允许“仅电视”开关操作，否则置灰
    boolean onlyTvOn = false;    // true=停止平板预览渲染，只保留电视输出与VD/解码
    boolean extMode = false;     // 直出控制台模式：原「仅电视」槽位改作 直接触控/触控板 切换
    boolean extTouchpad = false;

    float s = 1f, offX = 0f, offY = 0f;
    int pressed = -1;
    boolean downChrome = false;
    // 第二屏底座底栏遥控焦点：只遍历可操作按钮，跳过恒亮 noop 的“直接触控”和遥测区。
    static final int[] REMOTE_ORDER = {0, 1, 2, 3, 9, 10, 7, 8, 6}; // 返回/主页/多任务/应用/声音增强/仅电视/翻转/息屏/断开
    static final String[] REMOTE_NAMES = {"back", "home", "recents", "apps", "hdmi_boost", "only_tv", "rotate_ui", "sleep", "disconnect"};
    static final String RTAG = "Y700Chrome";
    boolean remoteFocusVisible = false;
    int remoteFocus = 3; // 默认锚点：应用
    boolean remoteOkHeld = false;
    // 退出投屏二次确认（宿主模态框）：默认焦点在安全的“继续投屏”。
    static final int EXIT_CANCEL = 0, EXIT_CONFIRM = 1;
    static final String[] CONFIRM_NAMES = {"continue_casting", "exit_casting"};
    boolean exitConfirmVisible = false;
    int exitConfirmFocus = EXIT_CANCEL;
    boolean exitConfirmOkHeld = false;
    int exitConfirmTouchDown = -1;
    int exitConfirmReturnFocus = 3; // 取消后回到打开确认前的底栏按钮（触摸断开=disconnect）
    final RectF rExitCancel = new RectF(506, 548, 786, 606);
    final RectF rExitConfirm = new RectF(814, 548, 1094, 606);

    final RectF rDeck = new RectF(0, DECK_TOP, DW, DH);
    final RectF rDisc = new RectF();
    final RectF rBoost = new RectF();
    final RectF rRotate = new RectF();
    final RectF rSleep = new RectF();
    final RectF rOnlyTv = new RectF();
    final RectF rBypass = new RectF(); // 旁路充电开关（含左侧标签）触摸热区，handler=11
    final RectF[] rNav = {new RectF(), new RectF(), new RectF(), new RectF()};

    final String[] navLabels = {"返回", "主页", "多任务", "应用"};

    public CastChrome(Context c) {
        super(c);
        setClickable(false);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 电视端 Dock 只读镜像：宿主底栏任何状态/按压/焦点重绘时，同步让 Presentation 覆盖层重绘。 */
    Runnable tvInvalidator;

    public void setTvInvalidator(Runnable r) {
        tvInvalidator = r;
    }

    @Override
    public void invalidate() {
        super.invalidate();
        Runnable r = tvInvalidator;
        if (r != null) r.run();
    }

    static boolean changed(String a, String b) {
        return a == null ? b != null : !a.equals(b);
    }

    public void setState(String outRes, String outUnit, float fps, float renderMs,
                         int gpu, int cpu, int bypass, long memUsed, long memTotal, int targetHz) {
        boolean ch = this.fps != fps || this.renderMs != renderMs || this.gpu != gpu || this.cpu != cpu
                || this.bypass != bypass || this.memUsed != memUsed || this.memTotal != memTotal
                || this.targetHz != targetHz;
        if (outRes != null && changed(this.outRes, outRes)) { this.outRes = outRes; ch = true; }
        if (outUnit != null && changed(this.outUnit, outUnit)) { this.outUnit = outUnit; ch = true; }
        this.targetHz = targetHz == 30 || targetHz == 120 ? targetHz : 60;
        this.fps = fps;
        this.renderMs = renderMs;
        this.gpu = gpu;
        this.cpu = cpu;
        this.bypass = bypass;
        this.memUsed = memUsed;
        this.memTotal = memTotal;
        if (ch) invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fit();
        layout();
    }

    void fit() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        s = Math.min(w / DW, h / DH);
        offX = (w - DW * s) / 2f;
        offY = (h - DH * s) / 2f;
    }

    void layout() {
        rDeck.set(0, DECK_TOP, DW, DH);
        // 单行高 78，在 102 高的控制台内上下各留 12，垂直居中
        float top = 912f, h = 78f, gap = 8f;

        float x = 28f;
        for (int i = 0; i < 4; i++) {
            rNav[i].set(x, top, x + 90f, top + h);
            x += 90f + gap;
        }

        // 右侧五颗：声音增强94 / 仅电视94 / 翻转86 / 息屏82 / 断开84，gap6；1108..1572。
        // 中部遥测面板收到1088，保留20px安全间距。
        float gapR = 6f;
        float right = DW - 28f;
        rDisc.set(right - 84f, top, right, top + h);
        rSleep.set(rDisc.left - gapR - 82f, top, rDisc.left - gapR, top + h);
        rRotate.set(rSleep.left - gapR - 86f, top, rSleep.left - gapR, top + h);
        rOnlyTv.set(rRotate.left - gapR - 94f, top, rRotate.left - gapR, top + h);
        rBoost.set(rOnlyTv.left - gapR - 94f, top, rOnlyTv.left - gapR, top + h);
        // 遥测面板上排右侧“旁路充电”开关：胶囊+左侧标签整体可点（虚拟 x892..1082, y908..952）
        rBypass.set(892f, 906f, 1084f, 954f);
    }

    /** 仅电视开关状态：无 HDMI 输出时恒置灰且不可操作。 */
    public void setExtMode(boolean on, boolean touchpad) {
        if (extMode != on || extTouchpad != touchpad) {
            extMode = on;
            extTouchpad = touchpad;
            invalidate();
        }
    }

    public void setOnlyTvState(boolean hdmi, boolean on) {
        boolean nOn = hdmi && on;
        boolean ch = hdmiPresent != hdmi || onlyTvOn != nOn || (remoteFocus == 10 && !hdmi);
        hdmiPresent = hdmi;
        onlyTvOn = nOn;
        if (remoteFocus == 10 && !hdmi) remoteFocus = 9;
        if (ch) invalidate();
    }

    public boolean isOnlyTvOn() {
        return hdmiPresent && onlyTvOn;
    }

    /** HDMI 声音增强档位（dB）：0=关，其他为发往守护的 LoudnessEnhancer 目标增益；只更新 UI 状态。 */
    public void setHdmiBoostDb(int db) {
        if (this.hdmiBoostDb != db) {
            this.hdmiBoostDb = db;
            invalidate();
        }
    }

    void bar(Canvas c, float x, float y, float w, float pct, int color) {
        U.rr(c, x, y, w, 4f, 2f, U.fill(0x1CFFFFFF));
        float p = Math.max(0f, Math.min(100f, pct));
        if (p <= 0f) return;
        float fw = Math.max(4f, w * p / 100f);
        Paint fp = U.fill(color);
        if (color == U.JADE) {
            fp.setShader(new LinearGradient(x, 0, x + fw, 0, new int[]{0xFF27B985, 0xFF7BEBC2}, null, Shader.TileMode.CLAMP));
        }
        U.rr(c, x, y, fw, 4f, 2f, fp);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        fit();
        layout();
        canvas.save();
        canvas.translate(offX, offY);
        canvas.scale(s, s);
        drawDeck(canvas);
        if (exitConfirmVisible) drawExitConfirm(canvas);
        canvas.restore();
    }

    private void drawExitConfirm(Canvas c) {
        c.drawRect(0, 0, DW, DH, U.fill(0xC8080D0B));
        U.card(c, 460, 335, 680, 310, 24, 0xFF172620, 0xFF101B17);
        U.rr(c, 460, 335, 680, 310, 24, U.stroke(0x667A6260, 1.5f));
        TextPaint title = U.text(25f, TEXT, U.BOLD);
        title.setTextAlign(Paint.Align.CENTER);
        c.drawText("退出扩展投送？", 800, 398, title);
        c.drawLine(506, 424, 1094, 424, U.stroke(0x22343F38, 1f));
        TextPaint b1 = U.text(18f, 0xFFD6E4DD, U.MED);
        b1.setTextAlign(Paint.Align.CENTER);
        c.drawText("将断开电视输出，并结束虚拟屏中所有已打开的应用。", 800, 466, b1);
        TextPaint b2 = U.text(15f, MUTED, U.SANS);
        b2.setTextAlign(Paint.Align.CENTER);
        c.drawText("平板主屏上的其他应用不受影响。", 800, 497, b2);
        boolean exit = exitConfirmFocus == EXIT_CONFIRM;
        U.rr(c, rExitCancel.left, rExitCancel.top, rExitCancel.width(), rExitCancel.height(), 15,
                U.fill(exit ? 0xFF172822 : 0xFF204438));
        U.rr(c, rExitCancel.left, rExitCancel.top, rExitCancel.width(), rExitCancel.height(), 15,
                U.stroke(exit ? 0xFF38594D : 0xFF66C7A4, exit ? 1.2f : 1.8f));
        U.rr(c, rExitConfirm.left, rExitConfirm.top, rExitConfirm.width(), rExitConfirm.height(), 15,
                U.fill(exit ? 0xFF5A2826 : 0xFF3D2221));
        U.rr(c, rExitConfirm.left, rExitConfirm.top, rExitConfirm.width(), rExitConfirm.height(), 15,
                U.stroke(exit ? 0xFFFF8B86 : 0xFF9A504D, exit ? 2f : 1.2f));
        TextPaint cancelT = U.text(18f, exit ? 0xFF8FA69A : 0xFFEAF2EE, U.BOLD);
        cancelT.setTextAlign(Paint.Align.CENTER);
        c.drawText("继续投屏", rExitCancel.centerX(), rExitCancel.centerY() + 6, cancelT);
        TextPaint exitT = U.text(18f, exit ? 0xFFFFF3F1 : 0xFFD4B3B0, U.BOLD);
        exitT.setTextAlign(Paint.Align.CENTER);
        c.drawText("退出投屏", rExitConfirm.centerX(), rExitConfirm.centerY() + 6, exitT);
        RectF r = exit ? rExitConfirm : rExitCancel;
        float e = exitConfirmOkHeld ? 3f : 5f;
        int accent = exit ? 0xFFFF7A76 : JADE;
        Paint glow = U.stroke((exitConfirmOkHeld ? 0x99 : 0x55) << 24 | (accent & 0x00FFFFFF), exitConfirmOkHeld ? 10f : 8f);
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 15 + e, glow);
        if (exitConfirmOkHeld) U.rr(c, r.left, r.top, r.width(), r.height(), 15, U.fill(0x40FFFFFF));
        Paint ring = U.stroke(exitConfirmOkHeld ? 0xFFFFFFFF : 0xFFEAFFF6, exitConfirmOkHeld ? 3.5f : 3f);
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 15 + e, ring);
    }

    public boolean isExitConfirmVisible() {
        return exitConfirmVisible;
    }

    public boolean isExitConfirmFocusedExit() {
        return exitConfirmFocus == EXIT_CONFIRM;
    }

    public void openExitConfirm() {
        exitConfirmVisible = true;
        exitConfirmFocus = EXIT_CANCEL;
        exitConfirmOkHeld = false;
        exitConfirmTouchDown = -1;
        exitConfirmReturnFocus = remoteFocus;
        remoteFocusVisible = false;
        remoteOkHeld = false;
        invalidate();
        Log.i(RTAG, "cast exit confirm OPEN default=continue previous_focus=" + REMOTE_NAMES[orderPos(exitConfirmReturnFocus)]);
    }

    void closeExitConfirm() {
        exitConfirmVisible = false;
        exitConfirmOkHeld = false;
        exitConfirmTouchDown = -1;
        invalidate();
    }

    void activateExitConfirm(int choice) {
        activateExitConfirm(choice, exitConfirmTouchDown >= 0);
    }

    void activateExitConfirm(int choice, boolean byTouch) {
        boolean exit = choice == EXIT_CONFIRM;
        closeExitConfirm();
        if (!exit) {
            // 取消后恢复打开确认前的底栏焦点；遥控取消恢复白环，手指取消保持普通触摸模式（无环）。
            remoteFocus = exitConfirmReturnFocus;
            remoteFocusVisible = !byTouch;
            remoteOkHeld = false;
            invalidate();
        }
        Log.i(RTAG, exit ? "cast exit confirm YES" : "cast exit confirm CANCEL" + (byTouch ? " by touch" : " by remote"));
        if (listener != null) {
            if (exit) listener.onCastExitConfirmed();
            else listener.onCastExitCanceled();
        }
    }

    /** 退出投屏确认框为全屏宿主模态：所有遥控导航键都被它消费，只有选中“退出投屏”并确认才回调退出。 */
    boolean handleExitConfirmKey(KeyEvent ev) {
        int code = ev.getKeyCode(), action = ev.getAction();
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER) return false;
        if (ok) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (ev.getRepeatCount() == 0 && !exitConfirmOkHeld) {
                    exitConfirmOkHeld = true;
                    invalidate();
                    Log.i(RTAG, "cast exit confirm OK down focus=" + CONFIRM_NAMES[exitConfirmFocus]);
                }
            } else if (action == KeyEvent.ACTION_UP && exitConfirmOkHeld) {
                exitConfirmOkHeld = false;
                int choice = exitConfirmFocus;
                invalidate();
                activateExitConfirm(choice);
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) activateExitConfirm(EXIT_CANCEL);
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (action == KeyEvent.ACTION_DOWN && !exitConfirmOkHeld) {
                int next = code == KeyEvent.KEYCODE_DPAD_RIGHT ? EXIT_CONFIRM : EXIT_CANCEL;
                if (next != exitConfirmFocus) {
                    exitConfirmFocus = next;
                    invalidate();
                    Log.i(RTAG, "cast exit confirm focus=" + CONFIRM_NAMES[next]);
                }
            }
        }
        return true;
    }

    void drawDeck(Canvas c) {
        // 整块不透明石墨底：只在视频下方 900..1002 区域绘制，不压视频一个像素
        Paint bg = U.fill(0xFFFFFFFF);
        bg.setShader(new LinearGradient(0, DECK_TOP, 0, DH, new int[]{0xFF0D1714, 0xFF0A100E}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, DECK_TOP, DW, DH, bg);

        c.save();
        c.clipRect(0, DECK_TOP, DW, DH);
        Paint glow = U.fill(0xFFFFFFFF);
        glow.setShader(new RadialGradient(86, DECK_TOP, 250, new int[]{0x1F4ADEA8, 0x004ADEA8}, null, Shader.TileMode.CLAMP));
        c.drawCircle(86, DECK_TOP, 250, glow);
        c.restore();
        c.drawRect(0, DECK_TOP, DW, DECK_TOP + 1f, U.fill(0x3D7BEBC2));
        c.drawRect(0, DECK_TOP + 1f, DW, DECK_TOP + 2f, U.fill(0x0BFFFFFF));

        drawButtons(c);
        drawMetrics(c);
        if (remoteFocusVisible) drawRemoteFocus(c);
    }

    private RectF rectOfHandler(int h) {
        if (h >= 0 && h < 4) return rNav[h];
        if (h == 9) return rBoost;
        if (h == 10) return rOnlyTv;
        if (h == 11) return rBypass;
        if (h == 7) return rRotate;
        if (h == 8) return rSleep;
        if (h == 6) return rDisc;
        return null;
    }

    /** 与首屏一致：白色外环=遥控焦点；按下 OK 短暂加亮；青玉底/边仍表示当前状态。 */
    private void drawRemoteFocus(Canvas c) {
        RectF r = rectOfHandler(remoteFocus);
        if (r == null || r.isEmpty()) return;
        float e = remoteOkHeld ? 3f : 5f;
        int accent = remoteFocus == 6 ? 0xFFFF7A76 : JADE;
        Paint glow = U.stroke((remoteOkHeld ? 0x99 : 0x55) << 24 | (accent & 0x00FFFFFF), remoteOkHeld ? 10f : 8f);
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 20f + e, glow);
        if (remoteOkHeld) {
            U.rr(c, r.left, r.top, r.width(), r.height(), 20f, U.fill(remoteFocus == 6 ? 0x55FF7A76 : 0x40FFFFFF));
        }
        Paint ring = U.stroke(remoteOkHeld ? 0xFFFFFFFF : 0xFFEAFFF6, remoteOkHeld ? 3.5f : 3f);
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 20f + e, ring);
    }

    public void showRemoteFocus(int h) {
        if (rectOfHandler(h) == null) h = 3;
        if (h == 10 && !hdmiPresent && !extMode) h = 9;
        boolean ch = !remoteFocusVisible || remoteFocus != h || remoteOkHeld;
        remoteFocusVisible = true;
        remoteFocus = h;
        remoteOkHeld = false;
        if (ch) invalidate();
        Log.i(RTAG, "remote focus ON -> " + REMOTE_NAMES[orderPos(h)]);
    }

    public void hideRemoteFocus() {
        if (!remoteFocusVisible && !remoteOkHeld) return;
        remoteFocusVisible = false;
        remoteOkHeld = false;
        invalidate();
        Log.i(RTAG, "remote focus OFF");
    }

    public boolean hasRemoteFocus() {
        return remoteFocusVisible;
    }

    public int remoteFocusHandler() {
        return remoteFocus;
    }

    int orderPos(int h) {
        for (int i = 0; i < REMOTE_ORDER.length; i++) if (REMOTE_ORDER[i] == h) return i;
        return 3;
    }

    /** 第二屏底栏：只处理 ←/→/OK；↑/↓ 和跨屏归属由 MainActivity 统一调度。 */
    public boolean handleRemoteKey(KeyEvent ev) {
        int code = ev.getKeyCode(), action = ev.getAction();
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
        if (ok) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (ev.getRepeatCount() == 0) {
                    if (!remoteFocusVisible) { remoteFocusVisible = true; }
                    int h = remoteFocus;
                    if (h == 10 && !hdmiPresent && !extMode) return true;
                    if (h == 9) {
                        // 声音增强：按下沿立即切换一次，不等 UP；即使上一次 UP 丢失/过快也不吞下一次按键。
                        remoteOkHeld = false;
                        invalidate();
                        Log.i(RTAG, "OK down fire(immediate) -> " + REMOTE_NAMES[orderPos(h)]);
                        fire(h);
                    } else if (!remoteOkHeld) {
                        remoteOkHeld = true;
                        invalidate();
                        Log.i(RTAG, "OK down -> " + REMOTE_NAMES[orderPos(h)]);
                    }
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                if (remoteOkHeld) {
                    remoteOkHeld = false;
                    int h = remoteFocus;
                    invalidate();
                    Log.i(RTAG, "OK activate -> " + REMOTE_NAMES[orderPos(h)]);
                    if (h != 9) fire(h);
                }
                return true;
            }
            return true;
        }
        if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
        int dir = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
        if (action == KeyEvent.ACTION_DOWN) {
            if (remoteOkHeld) return true;
            if (!remoteFocusVisible) {
                remoteFocusVisible = true;
                invalidate();
                Log.i(RTAG, "remote focus ON -> " + REMOTE_NAMES[orderPos(remoteFocus)]);
            }
            int p = orderPos(remoteFocus);
            int np = Math.max(0, Math.min(REMOTE_ORDER.length - 1, p + dir));
            // 置灰的“仅电视”不进入遥控焦点，左右移动直接跳过。
            while (np >= 0 && np < REMOTE_ORDER.length && REMOTE_ORDER[np] == 10 && !hdmiPresent) np += dir;
            if (np < 0 || np >= REMOTE_ORDER.length) return true;
            int nh = REMOTE_ORDER[np];
            if (nh != remoteFocus) {
                remoteFocus = nh;
                invalidate();
                Log.i(RTAG, "move dir=" + dir + " -> " + REMOTE_NAMES[np]);
            }
            return true;
        }
        return action == KeyEvent.ACTION_UP;
    }

    public void onChromeFingerDown(int h) {
        remoteFocusVisible = false;
        remoteOkHeld = false;
        if (h != 11 && rectOfHandler(h) != null) remoteFocus = h;
        Log.i(RTAG, "finger down handler=" + h + " synced remoteFocus=" + REMOTE_NAMES[orderPos(remoteFocus)]);
        invalidate();
    }

    void drawButtons(Canvas c) {
        // 左侧四个导航按钮：图标 26 + 文字 14.5，垂直居中
        for (int i = 0; i < 4; i++) {
            RectF r = rNav[i];
            boolean press = pressed == i;
            U.rr(c, r.left, r.top, r.width(), r.height(), 20f, U.fill(press ? 0x264ADEA8 : 0x0FFFFFFF));
            U.rr(c, r.left, r.top, r.width(), r.height(), 20f, U.stroke(press ? 0x804ADEA8 : 0x13FFFFFF, 1f));
            int fg = press ? JADE_SOFT : 0xFFDDE9E3;
            float cx = r.centerX(), iy = r.top + 27f;
            switch (i) {
                case 0: U.iconBack(c, cx, iy, 26f, fg); break;
                case 1: U.iconHome(c, cx, iy, 26f, fg); break;
                case 2: U.iconRecents(c, cx, iy, 26f, fg); break;
                default: U.iconApps(c, cx, iy, 26f, fg); break;
            }
            TextPaint lt = U.text(14.5f, press ? 0xFFEDF5F0 : TEXT2, U.MED);
            lt.setTextAlign(Paint.Align.CENTER);
            c.drawText(navLabels[i], cx, r.top + 60f, lt);
            lt.setTextAlign(Paint.Align.LEFT);
        }

        // 右侧：声音增强 / 翻转界面 / 立即息屏 / 断开

        // 声音增强：关=中性；已选 +3/+6/+9/+12 dB=青玉高亮并直接显示档位。
        RectF br = rBoost;
        boolean bp = pressed == 9;
        boolean bon = hdmiBoostDb > 0;
        U.rr(c, br.left, br.top, br.width(), br.height(), 20f,
                U.fill(bp ? 0x3D4ADEA8 : (bon ? 0x2E4ADEA8 : 0x0FFFFFFF)));
        U.rr(c, br.left, br.top, br.width(), br.height(), 20f,
                U.stroke(bp ? 0xCC4ADEA8 : (bon ? 0xAA4ADEA8 : 0x13FFFFFF), bon || bp ? 1.4f : 1f));
        int bfg = bp ? 0xFFC9FFEA : (bon ? 0xFF8CEBC7 : 0xFFDDE9E3);
        U.iconBoost(c, br.centerX(), br.top + 27f, 26f, bfg);
        String bl = bon ? ("+" + hdmiBoostDb + "dB") : "声音增强";
        TextPaint bt = U.text(bon ? 15.5f : 14.5f, bon ? 0xFFB8FFE8 : bfg, bon ? U.BOLD : U.MED);
        bt.setTextAlign(Paint.Align.CENTER);
        c.drawText(bl, br.centerX(), br.top + 60f, bt);
        bt.setTextAlign(Paint.Align.LEFT);

        // 仅电视开关：默认关；只有 HDMI 输出就绪可操作，拔线置灰并强制恢复平板预览。直出模式改作触控模式切换。
        if (extMode) {
            RectF tr = rOnlyTv;
            boolean tp = pressed == 10;
            U.rr(c, tr.left, tr.top, tr.width(), tr.height(), 20f,
                    U.fill(tp ? 0x3D4ADEA8 : 0x2E4ADEA8));
            U.rr(c, tr.left, tr.top, tr.width(), tr.height(), 20f,
                    U.stroke(tp ? 0xCC4ADEA8 : 0xAA4ADEA8, 1.4f));
            TextPaint tl = U.text(15f, 0xFFB8FFE8, U.BOLD);
            tl.setTextAlign(Paint.Align.CENTER);
            c.drawText(extTouchpad ? "触控板" : "直接触控", tr.centerX(), tr.top + 48f, tl);
            c.drawText("切换模式", tr.centerX(), tr.top + 68f, U.text(10.5f, MUTED, U.SANS));
            tl.setTextAlign(Paint.Align.LEFT);
        } else {
        RectF tr = rOnlyTv;
        boolean enabled = hdmiPresent;
        boolean ton = enabled && onlyTvOn;
        boolean tp = enabled && pressed == 10;
        U.rr(c, tr.left, tr.top, tr.width(), tr.height(), 20f,
                U.fill(tp ? 0x3D4ADEA8 : (ton ? 0x2E4ADEA8 : (enabled ? 0x0FFFFFFF : 0x08000000))));
        U.rr(c, tr.left, tr.top, tr.width(), tr.height(), 20f,
                U.stroke(tp ? 0xCC4ADEA8 : (ton ? 0xAA4ADEA8 : (enabled ? 0x13FFFFFF : 0x0DFFFFFF)), ton || tp ? 1.4f : 1f));
        float tcx = tr.centerX(), tw = 40f, th = 21f, ty = tr.top + 17f;
        if (ton) {
            U.rr(c, tcx - tw / 2f, ty, tw, th, th / 2f, U.fill(0xFF268F6B));
            U.rr(c, tcx - tw / 2f, ty, tw, th, th / 2f, U.stroke(0xCC4ADEA8, 1.2f));
            c.drawCircle(tcx + tw / 2f - 10.5f, ty + th / 2f, 7.5f, U.fill(0xFFEFFFF8));
        } else if (enabled) {
            U.rr(c, tcx - tw / 2f, ty, tw, th, th / 2f, U.fill(0xFF1F2B27));
            U.rr(c, tcx - tw / 2f, ty, tw, th, th / 2f, U.stroke(U.LINE2, 1.2f));
            c.drawCircle(tcx - tw / 2f + 10.5f, ty + th / 2f, 7.5f, U.fill(0xFF8FA49A));
        } else {
            U.rr(c, tcx - tw / 2f, ty, tw, th, th / 2f, U.fill(0x12FFFFFF));
            U.rr(c, tcx - tw / 2f, ty, tw, th, th / 2f, U.stroke(0x1FFFFFFF, 1f));
            c.drawCircle(tcx - tw / 2f + 10.5f, ty + th / 2f, 7.5f, U.fill(0xFF3D4C46));
        }
        int tfg = !enabled ? 0xFF586C63 : (ton ? 0xFF8CEBC7 : (tp ? JADE_SOFT : 0xFFDDE9E3));
        TextPaint tl = U.text(ton ? 15.5f : 14.5f, ton ? 0xFFB8FFE8 : tfg, ton ? U.BOLD : U.MED);
        tl.setTextAlign(Paint.Align.CENTER);
        c.drawText("仅电视", tr.centerX(), tr.top + 60f, tl);
        tl.setTextAlign(Paint.Align.LEFT);
        }

        // 翻转界面（手动切换横屏朝向）
        RectF rr = rRotate;
        boolean rp = pressed == 7;
        U.rr(c, rr.left, rr.top, rr.width(), rr.height(), 20f, U.fill(rp ? 0x264ADEA8 : 0x0FFFFFFF));
        U.rr(c, rr.left, rr.top, rr.width(), rr.height(), 20f, U.stroke(rp ? 0x804ADEA8 : 0x13FFFFFF, 1f));
        int rfg = rp ? JADE_SOFT : 0xFFDDE9E3;
        U.iconRotate(c, rr.centerX(), rr.top + 27f, 26f, rfg);
        TextPaint rl = U.text(14.5f, rfg, U.MED);
        rl.setTextAlign(Paint.Align.CENTER);
        c.drawText("翻转界面", rr.centerX(), rr.top + 60f, rl);
        rl.setTextAlign(Paint.Align.LEFT);

        // 立即息屏：只关平板屏幕，虚拟屏/播放/触控注入继续；再次触屏即亮
        RectF sr = rSleep;
        boolean sp = pressed == 8;
        U.rr(c, sr.left, sr.top, sr.width(), sr.height(), 20f, U.fill(sp ? 0x264ADEA8 : 0x0FFFFFFF));
        U.rr(c, sr.left, sr.top, sr.width(), sr.height(), 20f, U.stroke(sp ? 0x804ADEA8 : 0x13FFFFFF, 1f));
        int sfg = sp ? JADE_SOFT : 0xFFDDE9E3;
        U.iconSleep(c, sr.centerX(), sr.top + 27f, 26f, sfg);
        TextPaint sl = U.text(14.5f, sfg, U.MED);
        sl.setTextAlign(Paint.Align.CENTER);
        c.drawText("立即息屏", sr.centerX(), sr.top + 60f, sl);
        sl.setTextAlign(Paint.Align.LEFT);

        RectF d = rDisc;
        boolean dp = pressed == 6;
        U.rr(c, d.left, d.top, d.width(), d.height(), 20f, U.fill(dp ? 0x33FF7A76 : 0x1CFF7A76));
        U.rr(c, d.left, d.top, d.width(), d.height(), 20f, U.stroke(dp ? 0x66FF7A76 : 0x47FF7A76, 1f));
        int dc = dp ? 0xFFFFC1BC : DANGER_TEXT;
        U.iconPower(c, d.centerX(), d.top + 27f, 26f, dc);
        TextPaint dt = U.text(14.5f, dc, U.MED);
        dt.setTextAlign(Paint.Align.CENTER);
        c.drawText("断开", d.centerX(), d.top + 60f, dt);
        dt.setTextAlign(Paint.Align.LEFT);
    }

    void drawMetrics(Canvas c) {
        // 两行紧凑状态面板：上排 输出 / 帧率 / 旁路充电标志；下排 渲染 / GPU / CPU / 内存（带细进度条）。
        // 右侧增加到五颗按钮后遥测面板收窄：424..1088、y910..994，距“声音增强”20px。
        final float L = 424f, R = 1088f, T = 910f, B = 994f;
        U.rr(c, L, T, R - L, B - T, 20f, U.fill(0x0BFFFFFF));
        U.rr(c, L, T, R - L, B - T, 20f, U.stroke(0x12FFFFFF, 1f));
        final float x0 = 444f, x1 = R - 16f;
        TextPaint lab = U.text(12.5f, MUTED, U.SANS);
        TextPaint unit = U.text(13f, MUTED, U.SANS);

        // ---- 上排：输出（分辨率 + 刷新率） ----
        c.drawText("输出", x0, 936f, lab);
        TextPaint outP = U.text(22f, TEXT, U.BOLD);
        float ox = x0 + 34f;
        c.drawText(outRes, ox, 938f, outP);
        c.drawText(outUnit, ox + outP.measureText(outRes) + 6f, 937f, unit);

        // ---- 上排：帧率（颜色/小圆点提示稳定或实时） ----
        final float xFps = 700f;
        c.drawText("帧率", xFps, 936f, lab);
        boolean live = fps > 0.05f;
        boolean steady = live && fps >= targetHz - 0.8f;
        String fpsStr = live ? String.format(Locale.US, "%.1f", fps) : "--";
        TextPaint fpsP = U.text(22f, steady ? JADE : TEXT, U.BOLD);
        float fx = xFps + 34f;
        c.drawText(fpsStr, fx, 938f, fpsP);
        float ux = fx + fpsP.measureText(fpsStr) + 6f;
        c.drawText("fps", ux, 937f, unit);
        float dx = ux + unit.measureText("fps") + 10f;
        c.drawCircle(dx, 931f, 3.2f, U.fill(steady ? JADE : (live ? 0xFF9EB3A9 : 0xFF586C63)));

        // ---- 上排右侧：旁路充电开关（点按/触摸切换，状态由系统 ZuiBatteryManager 检测；失败由宿主回退） ----
        float pillW = 112f, pillH = 30f, pillR = x1, pillL = pillR - pillW, pillT = 916f;
        TextPaint bpLab = U.text(12.5f, MUTED, U.SANS);
        c.drawText("旁路充电", pillL - 9f - bpLab.measureText("旁路充电"), 936f, bpLab);
        boolean bpOn = bypass == 1;
        boolean bpKnown = bypass == 0 || bypass == 1;
        boolean bpPress = pressed == 11;
        U.rr(c, pillL, pillT, pillW, pillH, 15f,
                U.fill(bpPress ? 0x3D4ADEA8 : (bpOn ? 0x2B4ADEA8 : 0x12FFFFFF)));
        U.rr(c, pillL, pillT, pillW, pillH, 15f,
                U.stroke(bpPress ? 0xCC4ADEA8 : (bpOn ? 0xAA4ADEA8 : 0x29FFFFFF), bpOn || bpPress ? 1.3f : 1f));
        // 胶囊内左侧小开关轨道+圆钮，右侧状态文字
        float tw = 26f, th = 14f, tx = pillL + 9f, ty = pillT + 8f;
        if (bpOn) {
            U.rr(c, tx, ty, tw, th, th / 2f, U.fill(0xFF268F6B));
            U.rr(c, tx, ty, tw, th, th / 2f, U.stroke(0xCC4ADEA8, 1f));
            c.drawCircle(tx + tw - 7f, ty + th / 2f, 5f, U.fill(0xFFEFFFF8));
        } else {
            U.rr(c, tx, ty, tw, th, th / 2f, U.fill(bpKnown ? 0xFF1F2B27 : 0x18FFFFFF));
            U.rr(c, tx, ty, tw, th, th / 2f, U.stroke(bpKnown ? U.LINE2 : 0x2AFFFFFF, 1f));
            c.drawCircle(tx + 7f, ty + th / 2f, 5f, U.fill(bpKnown ? 0xFF8FA49A : 0xFF586C63));
        }
        TextPaint bpTxt = U.text(13f, bpOn ? 0xFF9AF4D6 : (bpKnown ? 0xFFB1C0B9 : MUTED), bpOn ? U.BOLD : U.MED);
        c.drawText(bpOn ? "已开启" : (bpKnown ? "未开启" : "检测中"), pillL + 42f, 936.5f, bpTxt);

        // 两排之间的细分隔线
        c.drawLine(x0, 951f, x1, 951f, U.stroke(0x10FFFFFF, 1f));

        // ---- 下排：四个等宽遥测格，标签左对齐、数值右对齐、底部细条 ----
        final float gap = 14f, cy = 973f, valY = 976f, barY = 984f;
        final float cw = (x1 - x0 - gap * 3f) / 4f;
        TextPaint val = U.text(19f, TEXT, U.BOLD);
        TextPaint valR = U.text(19f, TEXT, U.BOLD);
        valR.setTextAlign(Paint.Align.RIGHT);
        Paint sep = U.stroke(0x12FFFFFF, 1f);

        // 1) 渲染耗时（按所选虚拟屏帧率的帧预算占比：30Hz=33.3ms / 60Hz=16.7ms / 120Hz=8.3ms）
        float budgetMs = 1000f / targetHz;
        float cx = x0;
        c.drawText("渲染", cx, cy, lab);
        String renderStr = renderMs > 0f ? String.format(Locale.US, "%.1fms", renderMs) : "--";
        c.drawText(renderStr, cx + cw, valY, valR);
        float renderPct = renderMs > 0f ? renderMs / budgetMs * 100f : 0f;
        bar(c, cx, barY, cw, renderPct, renderPct > 0f ? U.loadColor(renderPct) : JADE);

        // 2) GPU
        cx += cw + gap;
        c.drawLine(cx - gap / 2f, 958f, cx - gap / 2f, 988f, sep);
        c.drawText("GPU", cx, cy, lab);
        c.drawText(gpu >= 0 ? gpu + "%" : "--", cx + cw, valY, valR);
        bar(c, cx, barY, cw, gpu >= 0 ? gpu : 0f, gpu >= 0 ? U.loadColor(gpu) : JADE);

        // 3) CPU
        cx += cw + gap;
        c.drawLine(cx - gap / 2f, 958f, cx - gap / 2f, 988f, sep);
        c.drawText("CPU", cx, cy, lab);
        c.drawText(cpu >= 0 ? cpu + "%" : "--", cx + cw, valY, valR);
        bar(c, cx, barY, cw, cpu >= 0 ? cpu : 0f, cpu >= 0 ? U.loadColor(cpu) : JADE);

        // 4) 内存占用（已用 / 总内存，GiB；底部细条为占用率）
        cx += cw + gap;
        c.drawLine(cx - gap / 2f, 958f, cx - gap / 2f, 988f, sep);
        c.drawText("内存", cx, cy, lab);
        String memStr = "--";
        float memPct = 0f;
        if (memTotal > 0) {
            double gb = 1024.0 * 1024.0 * 1024.0;
            memPct = Math.max(0f, Math.min(100f, memUsed * 100f / memTotal));
            memStr = String.format(Locale.US, "%.1f/%.1fGB", memUsed / gb, memTotal / gb);
        }
        c.drawText(memStr, cx + cw, valY, valR);
        bar(c, cx, barY, cw, memPct, memTotal > 0 ? U.loadColor(memPct) : JADE);
    }

    // ---------------- 电视端只读 Dock 镜像（仅纯桌面由 MainActivity 调用） ----------------
    /** 把1920×1080设计坐标等比适配到电视实际分辨率。只绘制，不读触摸、不消费任何按键。 */
    private boolean tvCanvasBegin(Canvas c, int w, int h) {
        if (w <= 0 || h <= 0) return false;
        float k = Math.min(w / 1920f, h / 1080f);
        c.save();
        c.translate((w - 1920f * k) / 2f, (h - 1080f * k) / 2f);
        c.scale(k, k);
        return true;
    }

    private void tvButton(Canvas c, RectF r, String label, int icon, int handler, boolean warm) {
        if (handler == 10) {
            // 电视纯桌面 Dock 中的“仅电视”开关只读镜像；无 HDMI（桌面上一般不会出现）同样置灰规则。
            boolean enabled = hdmiPresent;
            boolean on = enabled && onlyTvOn;
            boolean press = enabled && pressed == 10;
            U.rr(c, r.left, r.top, r.width(), r.height(), 19f,
                    U.fill(press ? 0x3D4ADEA8 : (on ? 0x2E4ADEA8 : (enabled ? 0x14E4FFF5 : 0x08000000))));
            U.rr(c, r.left, r.top, r.width(), r.height(), 19f,
                    U.stroke(press ? 0xCC4ADEA8 : (on ? 0xAA4ADEA8 : (enabled ? 0x26E4FFF5 : 0x0DFFFFFF)), on || press ? 1.4f : 1.2f));
            float cx = r.centerX(), w = 46f, h = 24f, y = r.top + 22f;
            if (on) {
                U.rr(c, cx - w / 2f, y, w, h, h / 2f, U.fill(0xFF268F6B));
                U.rr(c, cx - w / 2f, y, w, h, h / 2f, U.stroke(0xCC4ADEA8, 1.2f));
                c.drawCircle(cx + w / 2f - 12f, y + h / 2f, 8.5f, U.fill(0xFFEFFFF8));
            } else {
                U.rr(c, cx - w / 2f, y, w, h, h / 2f, U.fill(enabled ? 0xFF1F2B27 : 0x12FFFFFF));
                U.rr(c, cx - w / 2f, y, w, h, h / 2f, U.stroke(enabled ? U.LINE2 : 0x1FFFFFFF, 1.2f));
                c.drawCircle(cx - w / 2f + 12f, y + h / 2f, 8.5f, U.fill(enabled ? 0xFF8FA49A : 0xFF3D4C46));
            }
            TextPaint t = U.text(18f, !enabled ? 0xFF586C63 : (on ? 0xFFB8FFE8 : (press ? 0xFFEDF5F0 : TEXT2)), on || press ? U.BOLD : U.MED);
            t.setTextAlign(Paint.Align.CENTER);
            c.drawText(label, cx, r.top + 81f, t);
            return;
        }
        boolean press = pressed == handler;
        boolean boostOn = handler == 9 && hdmiBoostDb > 0;
        int fill, outline, fg, labelColor;
        if (boostOn && !press) {
            fill = 0x2E4ADEA8;
            outline = 0xAA4ADEA8;
            fg = 0xFF8CEBC7;
            labelColor = 0xFFB8FFE8;
        } else if (warm) {
            fill = press ? 0x33FF7A76 : 0x1CFF7A76;
            outline = press ? 0x66FF7A76 : 0x47FF7A76;
            fg = press ? 0xFFFFC1BC : DANGER_TEXT;
            labelColor = fg;
        } else {
            fill = press ? 0x264ADEA8 : 0x14E4FFF5;
            outline = press ? 0x804ADEA8 : 0x26E4FFF5;
            fg = press ? JADE_SOFT : 0xFFDDE9E3;
            labelColor = press ? 0xFFEDF5F0 : TEXT2;
        }
        float rad = 19f;
        U.rr(c, r.left, r.top, r.width(), r.height(), rad, U.fill(fill));
        U.rr(c, r.left, r.top, r.width(), r.height(), rad, U.stroke(outline, 1.2f));
        float cx = r.centerX(), iy = r.top + 34f;
        switch (icon) {
            case 0: U.iconBack(c, cx, iy, 30f, fg); break;
            case 1: U.iconHome(c, cx, iy, 30f, fg); break;
            case 2: U.iconRecents(c, cx, iy, 30f, fg); break;
            case 3: U.iconApps(c, cx, iy, 30f, fg); break;
            case 4: U.iconRotate(c, cx, iy, 30f, fg); break;
            case 5: U.iconSleep(c, cx, iy, 30f, fg); break;
            case 7: U.iconBoost(c, cx, iy, 30f, fg); break;
            default: U.iconPower(c, cx, iy, 30f, fg); break;
        }
        TextPaint lt = U.text(18f, labelColor, press ? U.BOLD : U.MED);
        lt.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, cx, r.top + 81f, lt);
    }

    /** 与平板底栏完全同一组字段：pressed / remoteFocusVisible / remoteFocus / remoteOkHeld / 实时遥测。 */
    private void drawTvRemoteFocus(Canvas c, RectF r, int handler) {
        if (!remoteFocusVisible || remoteFocus != handler) return;
        float e = remoteOkHeld ? 3f : 5f;
        int accent = handler == 6 ? 0xFFFF7A76 : JADE;
        Paint glow = U.stroke((remoteOkHeld ? 0x99 : 0x55) << 24 | (accent & 0x00FFFFFF), remoteOkHeld ? 10f : 8f);
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 19f + e, glow);
        if (remoteOkHeld) {
            U.rr(c, r.left, r.top, r.width(), r.height(), 19f, U.fill(handler == 6 ? 0x55FF7A76 : 0x40FFFFFF));
        }
        Paint ring = U.stroke(remoteOkHeld ? 0xFFFFFFFF : 0xFFEAFFF6, remoteOkHeld ? 3.5f : 3f);
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 19f + e, ring);
    }

    private void drawTvDock1920(Canvas c) {
        drawTvDock1920(c, false, 1f);
    }

    /**
     * 电视端 Dock 只读镜像（1920×1080 设计坐标）。
     * floating=false：纯桌面常驻态（底部渐变遮罩 + 深墨绿胶囊）。
     * floating=true：App 内长按主页浮出态（无全屏遮罩，胶囊约 72% 不透明让 App 画面透出，底部细线为 3 秒倒计时）。
     */
    private void drawTvDock1920(Canvas c, boolean floating, float remainFrac) {
        if (!floating) {
            // 底部渐变遮罩：只在纯桌面覆盖层中让桌面自然压暗，不进入 Mirror、不改平板预览。
            Paint scrim = U.fill(0xFFFFFFFF);
            scrim.setShader(new LinearGradient(0, 800f, 0, 1080f,
                    new int[]{0x00020807, 0x52020807, 0xEC020807}, new float[]{0f, 0.47f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 800f, 1920f, 1080f, scrim);
        }

        final float L = 28f, T = 938f, W = 1864f, H = 122f, R = 25f;
        // 轻微青玉外辉 + 深墨绿悬浮胶囊；App 内浮出态半透明（约 72% 不透明）不完全遮挡下层画面。
        U.rr(c, L - 4f, T - 4f, W + 8f, H + 8f, R + 4f,
                U.stroke(floating ? 0x1F4ADEA8 : 0x154ADEA8, 9f));
        U.rr(c, L, T, W, H, R, U.fill(floating ? 0xBA0B1814 : 0xF40B1814));
        U.rr(c, L + 1f, T + 1f, W - 2f, H - 2f, R - 1f,
                U.stroke(floating ? 0x5C8DF4D1 : 0x4A8DF4D1, 1.3f));
        // 顶边一条极淡高光，模拟玻璃边缘。
        c.drawRect(L + 34f, T + 2f, L + W - 34f, T + 2.7f, U.fill(floating ? 0x26DCFFF1 : 0x20DCFFF1));

        final float bt = 952f, bh = 94f;
        RectF[] tr = new RectF[9];
        for (int i = 0; i < 4; i++) {
            RectF r = new RectF(46f + i * 116f, bt, 46f + i * 116f + 108f, bt + bh);
            tr[i] = r;
            tvButton(c, r, navLabels[i], i, i, false);
        }
        // 右侧五颗：声音增强100 / 仅电视100 / 翻转界面94 / 立即息屏98 / 断开106，gap10；1336..1874。
        float[] rx = {1336f, 1446f, 1556f, 1660f, 1768f};
        float[] rw = {100f, 100f, 94f, 98f, 106f};
        int[] rh = {9, 10, 7, 8, 6};
        int[] ri = {7, 10, 4, 5, 6};
        boolean[] rwarm = {false, false, false, false, true};
        String boostLabel = hdmiBoostDb > 0 ? ("+" + hdmiBoostDb + "dB") : "声音增强";
        String[] rl = {boostLabel, "仅电视", "翻转界面", "立即息屏", "断开"};
        for (int i = 0; i < 5; i++) {
            RectF r = new RectF(rx[i], bt, rx[i] + rw[i], bt + bh);
            tr[4 + i] = r;
            tvButton(c, r, rl[i], ri[i], rh[i], rwarm[i]);
        }

        // 中部直接复用平板遥测绘制：同一个输出/帧率/渲染/GPU/CPU/内存/旁路充电状态，等比铺在左右按钮之间。
        c.save();
        float ms = 890f / 748f;
        c.translate(530f - 424f * ms, 949f - 910f * ms);
        c.scale(ms, ms);
        drawMetrics(c);
        c.restore();

        for (int i = 0; i < 4; i++) drawTvRemoteFocus(c, tr[i], i);
        drawTvRemoteFocus(c, tr[4], 9);
        drawTvRemoteFocus(c, tr[5], 10);
        drawTvRemoteFocus(c, tr[6], 7);
        drawTvRemoteFocus(c, tr[7], 8);
        drawTvRemoteFocus(c, tr[8], 6);

        if (floating) {
            // 浮出态底部青玉细线：剩余 3 秒自动隐藏倒计时（随宿主 40ms tick 重绘）。
            float bx0 = L + 28f, bx1 = L + W - 28f, by = T + H - 6.5f;
            U.rr(c, bx0, by, bx1 - bx0, 3f, 1.5f, U.fill(0x24FFFFFF));
            float r = Math.max(0f, Math.min(1f, remainFrac));
            if (r > 0f) {
                float fw = Math.max(3f, (bx1 - bx0) * r);
                Paint cp = U.fill(JADE);
                cp.setShader(new LinearGradient(bx0, 0, bx0 + fw, 0,
                        new int[]{0xFF27B985, 0xFF7BEBC2}, null, Shader.TileMode.CLAMP));
                U.rr(c, bx0, by, fw, 3f, 1.5f, cp);
            }
        }
    }

    /** 电视端只读 Dock 正常桌面态。 */
    public void drawTvDock(Canvas c, int w, int h) {
        if (!tvCanvasBegin(c, w, h)) return;
        try {
            drawTvDock1920(c, false, 1f);
        } finally {
            c.restore();
        }
    }

    /** App 内长按主页浮出的半透明 Dock：与桌面态共用同一实例/焦点/遥测/开关，remainFrac=剩余隐藏时间比例。 */
    public void drawTvFloatDock(Canvas c, int w, int h, float remainFrac) {
        if (!tvCanvasBegin(c, w, h)) return;
        try {
            drawTvDock1920(c, true, remainFrac);
        } finally {
            c.restore();
        }
    }

    /** 退出投送确认是宿主模态：电视同步显示，沿用同一焦点/按住高亮状态。 */
    public void drawTvExitConfirm(Canvas c, int w, int h) {
        if (!tvCanvasBegin(c, w, h)) return;
        try {
            c.save();
            float k = 1.25f;
            c.translate(960f - 800f * k, 540f - 490f * k);
            c.scale(k, k);
            drawExitConfirm(c);
            c.restore();
        } finally {
            c.restore();
        }
    }

    // ---------------- 电视端左侧平板音量 OSD（仅遥控调音量时短暂显示） ----------------
    private void drawTvVolume1920(Canvas c, int percent, boolean muted) {
        percent = Math.max(0, Math.min(100, percent));
        boolean silent = muted || percent <= 0;
        final float cx = 122f, L = 56f, T = 318f, W = 132f, H = 444f, R = 36f;
        // 与 Dock 同一套石墨墨绿/青玉语言：悬浮竖胶囊叠在电视左侧，不占视频布局空间。
        U.rr(c, L - 4f, T - 4f, W + 8f, H + 8f, R + 4f, U.stroke(0x1A4ADEA8, 9f));
        Paint bg = U.fill(0xFFFFFFFF);
        bg.setShader(new LinearGradient(L, T, L, T + H, new int[]{0xF4142820, 0xFA081310}, null, Shader.TileMode.CLAMP));
        U.rr(c, L, T, W, H, R, bg);
        U.rr(c, L + 1f, T + 1f, W - 2f, H - 2f, R - 1f, U.stroke(silent ? 0x55FF9B95 : 0x5566E6BB, 1.4f));

        // 喇叭图标：上端，实心本体 + 两道声波；静音/音量为0时改暖红色并打叉。
        float iy = 386f, size = 54f;
        int fg = muted ? 0xFFFFADA7 : 0xFFF3F7F4;
        Path speaker = new Path();
        speaker.moveTo(cx - 0.36f * size, iy - 0.12f * size);
        speaker.lineTo(cx - 0.16f * size, iy - 0.12f * size);
        speaker.lineTo(cx + 0.06f * size, iy - 0.34f * size);
        speaker.lineTo(cx + 0.06f * size, iy + 0.34f * size);
        speaker.lineTo(cx - 0.16f * size, iy + 0.12f * size);
        speaker.lineTo(cx - 0.36f * size, iy + 0.12f * size);
        speaker.close();
        c.drawPath(speaker, U.fill(fg));
        int waveColor = silent ? 0xFFFFADA7 : JADE_SOFT;
        if (muted) {
            Paint x = U.stroke(0xFFFFADA7, 4.2f);
            x.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(cx + 0.19f * size, iy - 0.17f * size, cx + 0.46f * size, iy + 0.17f * size, x);
            c.drawLine(cx + 0.46f * size, iy - 0.17f * size, cx + 0.19f * size, iy + 0.17f * size, x);
        } else if (percent > 0) {
            Paint wave = U.stroke(waveColor, 4.2f);
            wave.setStrokeCap(Paint.Cap.ROUND);
            float wc = cx + 0.08f * size;
            c.drawArc(new RectF(wc - 0.22f * size, iy - 0.22f * size, wc + 0.22f * size, iy + 0.22f * size), -40f, 80f, false, wave);
            c.drawArc(new RectF(wc - 0.38f * size, iy - 0.38f * size, wc + 0.38f * size, iy + 0.38f * size), -42f, 84f, false, wave);
        }

        // 竖向音量条：底到顶填充；0/静音为空槽，低音量也至少显示一小段圆头。
        final float barW = 14f, barTop = 435f, barBottom = 653f, barH = barBottom - barTop;
        float bx = cx - barW / 2f;
        U.rr(c, bx, barTop, barW, barH, barW / 2f, U.fill(0x24FFFFFF));
        if (!muted && percent > 0) {
            float fh = Math.max(10f, barH * percent / 100f);
            Paint fp = U.fill(JADE);
            fp.setShader(new LinearGradient(0, barBottom - fh, 0, barBottom, new int[]{0xFF9AF4D6, 0xFF27B985}, null, Shader.TileMode.CLAMP));
            U.rr(c, bx, barBottom - fh, barW, fh, barW / 2f, fp);
        }

        // 百分比 + 小标签，电视观看距离也能一眼读到。
        String value = muted ? "静音" : percent + "%";
        TextPaint pct = U.text(32f, muted ? 0xFFFFADA7 : 0xFFF3F7F4, U.BOLD);
        pct.setTextAlign(Paint.Align.CENTER);
        c.drawText(value, cx, 710f, pct);
        TextPaint cap = U.text(17f, 0xFF9FB8AE, U.MED);
        cap.setTextAlign(Paint.Align.CENTER);
        c.drawText("平板音量", cx, 741f, cap);
    }

    /** 电视端只读音量浮层：左侧竖向胶囊，由 MainActivity 的音量键事件与最多1秒计时驱动。 */
    public void drawTvVolume(Canvas c, int w, int h, int percent, boolean muted) {
        if (!tvCanvasBegin(c, w, h)) return;
        try {
            drawTvVolume1920(c, percent, muted);
        } finally {
            c.restore();
        }
    }

    /** 声音增强按钮触摸热区比视觉矩形略放宽：左12/右2/上下6（虚拟 px），避免指腹落点稍偏就不响应。 */
    boolean hitBoost(float x, float y) {
        return rBoost.width() > 0f && x >= rBoost.left - 12f && x <= rBoost.right + 2f
                && y >= rBoost.top - 6f && y <= rBoost.bottom + 6f;
    }

    /** 抬手落点允许的触摸偏移（虚拟 px，约 45 物理 px）；按下时锁定的按钮在抬手仍在附近即算点击。 */
    static final float TOUCH_SLOP_V = 24f;

    boolean nearRect(RectF r, float x, float y, float pad) {
        return r != null && r.width() > 0f && x >= r.left - pad && x <= r.right + pad
                && y >= r.top - pad && y <= r.bottom + pad;
    }

    int hit(float x, float y) {
        for (int i = 0; i < 4; i++) if (rNav[i].contains(x, y)) return i;
        if (rDisc.contains(x, y)) return 6;
        if (hitBoost(x, y)) return 9;
        if (rBypass.contains(x, y)) return 11;
        if (rOnlyTv.contains(x, y)) return (extMode || hdmiPresent) ? 10 : -1;
        if (rRotate.contains(x, y)) return 7;
        if (rSleep.contains(x, y)) return 8;
        return -1;
    }

    boolean inChrome(float x, float y) {
        return rDeck.contains(x, y);
    }

    void fire(int h) {
        if (listener == null) return;
        switch (h) {
            case 0: listener.onBack(); break;
            case 1: listener.onHome(); break;
            case 2: listener.onRecents(); break;
            case 3: listener.onApps(); break;
            case 6: listener.onDisconnect(); break;
            case 9: listener.onHdmiBoost(); break;
            case 11: listener.onBypassToggle(); break;
            case 10: if (extMode || hdmiPresent) listener.onOnlyTv(); break;
            case 7: listener.onRotateUi(); break;
            case 8: listener.onSleepNow(); break;
            default: break;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        fit();
        layout();
        float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
        int act = ev.getActionMasked();
        if (exitConfirmVisible) {
            // 模态确认框消费全部触摸，点框外不穿透到底栏或预览。
            if (act == MotionEvent.ACTION_DOWN) {
                if (rExitCancel.contains(x, y)) exitConfirmTouchDown = EXIT_CANCEL;
                else if (rExitConfirm.contains(x, y)) exitConfirmTouchDown = EXIT_CONFIRM;
                else exitConfirmTouchDown = -1;
                return true;
            }
            if (act == MotionEvent.ACTION_UP) {
                int hit = rExitCancel.contains(x, y) ? EXIT_CANCEL : (rExitConfirm.contains(x, y) ? EXIT_CONFIRM : -1);
                int down = exitConfirmTouchDown;
                exitConfirmTouchDown = -1;
                if (hit >= 0 && hit == down) activateExitConfirm(hit, true);
                return true;
            }
            if (act == MotionEvent.ACTION_CANCEL) { exitConfirmTouchDown = -1; return true; }
            return true;
        }
        if (act == MotionEvent.ACTION_DOWN) {
            downChrome = inChrome(x, y);
            if (!downChrome) {
                pressed = -1;
                return false;
            }
            int h = hit(x, y);
            pressed = h;
            if (getContext() instanceof MainActivity) ((MainActivity) getContext()).onChromeFingerDown(h);
            if (h >= 0) invalidate();
            return true;
        }
        if (act == MotionEvent.ACTION_MOVE || act == MotionEvent.ACTION_POINTER_DOWN || act == MotionEvent.ACTION_POINTER_UP) {
            return downChrome || pressed >= 0;
        }
        if (act == MotionEvent.ACTION_UP) {
            int h = hit(x, y);
            int p = pressed;
            boolean was = downChrome;
            pressed = -1;
            downChrome = false;
            // 点击判定：按下时锁定的 handler 为准；抬手在同按钮内或仍在手指抖动容差内都触发，不再因轻微滑出边界丢点击。
            boolean fireIt = p >= 0 && (h == p || nearRect(rectOfHandler(p), x, y, TOUCH_SLOP_V));
            if (fireIt) fire(p);
            Log.i(RTAG, "finger up downHandler=" + p + " upHit=" + h + " fire=" + fireIt + " x=" + Math.round(x) + " y=" + Math.round(y));
            invalidate();
            return was || h >= 0 || fireIt;
        }
        if (act == MotionEvent.ACTION_CANCEL) {
            boolean was = downChrome;
            pressed = -1;
            downChrome = false;
            invalidate();
            return was;
        }
        return false;
    }
}
