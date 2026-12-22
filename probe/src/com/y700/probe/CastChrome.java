package com.y700.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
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
 *      右侧：翻转界面 / 直接触控（唯一输入方式）/ 立即息屏 / 断开（90/104/82/88×78）；触控板入口已移除
 * 电视端不经过本 View，保持纯 16:9 满屏。
 */
public class CastChrome extends View {
    public interface Listener {
        void onBack();
        void onHome();
        void onRecents();
        void onApps();
        void onRotateUi();
        void onSleepNow();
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
    float fps = 0f;
    float renderMs = 0f;
    int gpu = -1, cpu = -1;
    int bypass = -1; // 1=旁路充电已开启，0=未开启，-1=未知
    long memUsed = 0, memTotal = 0;

    float s = 1f, offX = 0f, offY = 0f;
    int pressed = -1;
    boolean downChrome = false;
    // 第二屏底座底栏遥控焦点：只遍历可操作按钮，跳过恒亮 noop 的“直接触控”和遥测区。
    static final int[] REMOTE_ORDER = {0, 1, 2, 3, 7, 8, 6}; // 返回/主页/多任务/应用/翻转/息屏/断开
    static final String[] REMOTE_NAMES = {"back", "home", "recents", "apps", "rotate_ui", "sleep", "disconnect"};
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
    final RectF rRotate = new RectF();
    final RectF rSleep = new RectF();
    final RectF rBtnDirect = new RectF();
    final RectF[] rNav = {new RectF(), new RectF(), new RectF(), new RectF()};

    final String[] navLabels = {"返回", "主页", "多任务", "应用"};
    final String directLabel = "直接触控";

    public CastChrome(Context c) {
        super(c);
        setClickable(false);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    static boolean changed(String a, String b) {
        return a == null ? b != null : !a.equals(b);
    }

    public void setState(String outRes, String outUnit, float fps, float renderMs,
                         int gpu, int cpu, int bypass, long memUsed, long memTotal) {
        boolean ch = this.fps != fps || this.renderMs != renderMs || this.gpu != gpu || this.cpu != cpu
                || this.bypass != bypass || this.memUsed != memUsed || this.memTotal != memTotal;
        if (outRes != null && changed(this.outRes, outRes)) { this.outRes = outRes; ch = true; }
        if (outUnit != null && changed(this.outUnit, outUnit)) { this.outUnit = outUnit; ch = true; }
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

        // 右侧四颗：翻转界面90 / 直接触控104 / 立即息屏82 / 断开88，gap8；总宽388，位于1184..1572。
        // 触控板入口已移除，直接触控恒为唯一输入方式。
        float gapR = 8f;
        float right = DW - 28f;
        rDisc.set(right - 88f, top, right, top + h);
        rSleep.set(rDisc.left - gapR - 82f, top, rDisc.left - gapR, top + h);
        rBtnDirect.set(rSleep.left - gapR - 104f, top, rSleep.left - gapR, top + h);
        rRotate.set(rBtnDirect.left - gapR - 90f, top, rBtnDirect.left - gapR, top + h);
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
                if (ev.getRepeatCount() == 0 && !remoteOkHeld) {
                    if (!remoteFocusVisible) { remoteFocusVisible = true; }
                    remoteOkHeld = true;
                    invalidate();
                    Log.i(RTAG, "OK down -> " + REMOTE_NAMES[orderPos(remoteFocus)]);
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                if (remoteOkHeld) {
                    remoteOkHeld = false;
                    int h = remoteFocus;
                    invalidate();
                    Log.i(RTAG, "OK activate -> " + REMOTE_NAMES[orderPos(h)]);
                    fire(h);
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
        if (rectOfHandler(h) != null) remoteFocus = h;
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

        // 右侧：直接触控（唯一输入方式，恒高亮）/ 翻转界面 / 断开
        drawModeButton(c, rBtnDirect, directLabel, true, true, pressed == 4);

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

    void drawModeButton(Canvas c, RectF r, String label, boolean isDirect, boolean active, boolean press) {
        if (active) {
            Paint p = U.fill(0xFFFFFFFF);
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, new int[]{0xFF73EDC1, 0xFF42D8A1}, null, Shader.TileMode.CLAMP));
            U.rr(c, r.left, r.top, r.width(), r.height(), 20f, p);
            if (press) U.rr(c, r.left, r.top, r.width(), r.height(), 20f, U.fill(0x14052017));
        } else {
            U.rr(c, r.left, r.top, r.width(), r.height(), 20f, U.fill(press ? 0x264ADEA8 : 0x0FFFFFFF));
            U.rr(c, r.left, r.top, r.width(), r.height(), 20f, U.stroke(press ? 0x804ADEA8 : 0x13FFFFFF, 1f));
        }
        int fg = active ? INK : (press ? JADE_SOFT : 0xFFDDE9E3);
        float cx = r.centerX(), iy = r.top + 27f;
        if (isDirect) U.iconTouch(c, cx, iy, 26f, fg);
        else U.iconTouchpad(c, cx, iy, 26f, fg);
        TextPaint lt = U.text(14.5f, fg, active ? U.MED : U.MED);
        lt.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, cx, r.top + 60f, lt);
        lt.setTextAlign(Paint.Align.LEFT);
    }

    void drawMetrics(Canvas c) {
        // 两行紧凑状态面板：上排 输出 / 帧率 / 旁路充电标志；下排 渲染 / GPU / CPU / 内存（带细进度条）。
        // 面板 424..1176、y910..994；不遮挡左侧导航和右侧翻转/触控/断开按钮。
        final float L = 424f, R = 1176f, T = 910f, B = 994f;
        U.rr(c, L, T, R - L, B - T, 20f, U.fill(0x0BFFFFFF));
        U.rr(c, L, T, R - L, B - T, 20f, U.stroke(0x12FFFFFF, 1f));
        final float x0 = 444f, x1 = 1160f;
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
        boolean steady = fps >= 59.5f;
        String fpsStr = live ? String.format(Locale.US, "%.1f", fps) : "--";
        TextPaint fpsP = U.text(22f, steady ? JADE : TEXT, U.BOLD);
        float fx = xFps + 34f;
        c.drawText(fpsStr, fx, 938f, fpsP);
        float ux = fx + fpsP.measureText(fpsStr) + 6f;
        c.drawText("fps", ux, 937f, unit);
        float dx = ux + unit.measureText("fps") + 10f;
        c.drawCircle(dx, 931f, 3.2f, U.fill(steady ? JADE : (live ? 0xFF9EB3A9 : 0xFF586C63)));

        // ---- 上排右侧：旁路充电权威状态徽标 ----
        float pillW = 112f, pillH = 30f, pillR = x1, pillL = pillR - pillW, pillT = 916f;
        TextPaint bpLab = U.text(12.5f, MUTED, U.SANS);
        c.drawText("旁路充电", pillL - 9f - bpLab.measureText("旁路充电"), 936f, bpLab);
        boolean bpOn = bypass == 1;
        boolean bpKnown = bypass == 0 || bypass == 1;
        U.rr(c, pillL, pillT, pillW, pillH, 15f, U.fill(bpOn ? 0x2B4ADEA8 : 0x12FFFFFF));
        U.rr(c, pillL, pillT, pillW, pillH, 15f, U.stroke(bpOn ? 0xAA4ADEA8 : 0x29FFFFFF, 1f));
        TextPaint bpTxt = U.text(14.5f, bpOn ? 0xFF9AF4D6 : (bpKnown ? 0xFFB1C0B9 : MUTED), U.BOLD);
        bpTxt.setTextAlign(Paint.Align.CENTER);
        c.drawText(bpOn ? "已开启" : (bpKnown ? "未开启" : "检测中"), (pillL + pillR) / 2f, 936.5f, bpTxt);

        // 两排之间的细分隔线
        c.drawLine(x0, 951f, x1, 951f, U.stroke(0x10FFFFFF, 1f));

        // ---- 下排：四个等宽遥测格，标签左对齐、数值右对齐、底部细条 ----
        final float gap = 14f, cy = 973f, valY = 976f, barY = 984f;
        final float cw = (x1 - x0 - gap * 3f) / 4f;
        TextPaint val = U.text(19f, TEXT, U.BOLD);
        TextPaint valR = U.text(19f, TEXT, U.BOLD);
        valR.setTextAlign(Paint.Align.RIGHT);
        Paint sep = U.stroke(0x12FFFFFF, 1f);

        // 1) 渲染耗时（16.7ms 帧预算占比）
        float cx = x0;
        c.drawText("渲染", cx, cy, lab);
        String renderStr = renderMs > 0f ? String.format(Locale.US, "%.1fms", renderMs) : "--";
        c.drawText(renderStr, cx + cw, valY, valR);
        float renderPct = renderMs > 0f ? renderMs / 16.67f * 100f : 0f;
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

    int hit(float x, float y) {
        for (int i = 0; i < 4; i++) if (rNav[i].contains(x, y)) return i;
        if (rBtnDirect.contains(x, y)) return 4;
        if (rDisc.contains(x, y)) return 6;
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
            case 4: break; // 只有直接触控模式，点击不再切换
            case 6: listener.onDisconnect(); break;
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
        if (act == MotionEvent.ACTION_MOVE) {
            return downChrome || pressed >= 0;
        }
        if (act == MotionEvent.ACTION_UP) {
            int h = hit(x, y);
            int p = pressed;
            boolean was = downChrome;
            pressed = -1;
            downChrome = false;
            if (p >= 0 && h == p) fire(p);
            invalidate();
            return was || h >= 0;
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
