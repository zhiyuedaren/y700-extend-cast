package com.y700.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * 投送中的底部一体控制台（v0.5 石墨墨绿 · 单行大按钮版），按 1600×1002 虚拟画布绘制后等比适配屏幕。
 *  - y=0..900（1600×900，严格 16:9）是视频区域：本 View 不在该区域画任何东西，也不消费触摸。
 *  - y=900..1002（对应真机 194px 高）是整块石墨底控制台，只有一行，全部垂直居中：
 *      左侧：返回 / 主页 / 多任务 / 应用 四个大号圆角按钮（90×78）
 *      中间：输出分辨率+刷新率 / 实时帧率 / 渲染负载 / GPU / CPU，横向排开
 *      右侧：直接触控 / 触控板 / 断开 三个大号圆角按钮（108×78、92×78、92×78）
 * 电视端不经过本 View，保持纯 16:9 满屏。
 */
public class CastChrome extends View {
    public interface Listener {
        void onBack();
        void onHome();
        void onRecents();
        void onApps();
        void onRotateUi();
        void onToggleInput();
        void onDisconnect();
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
    boolean trackpad;
    String outRes = "3840×2160";
    String outUnit = "60Hz";
    float fps = 0f;
    float renderMs = 0f;
    int gpu = -1, cpu = -1;

    float s = 1f, offX = 0f, offY = 0f;
    int pressed = -1;
    boolean downChrome = false;

    final RectF rDeck = new RectF(0, DECK_TOP, DW, DH);
    final RectF rDisc = new RectF();
    final RectF rRotate = new RectF();
    final RectF rBtnDirect = new RectF();
    final RectF rBtnTouch = new RectF();
    final RectF[] rNav = {new RectF(), new RectF(), new RectF(), new RectF()};

    final String[] navLabels = {"返回", "主页", "多任务", "应用"};
    final String directLabel = "直接触控";
    final String touchLabel = "触控板";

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

    public void setState(boolean trackpad, String outRes, String outUnit, float fps, float renderMs,
                         int gpu, int cpu) {
        boolean ch = this.trackpad != trackpad
                || this.fps != fps || this.renderMs != renderMs || this.gpu != gpu || this.cpu != cpu;
        if (outRes != null && changed(this.outRes, outRes)) { this.outRes = outRes; ch = true; }
        if (outUnit != null && changed(this.outUnit, outUnit)) { this.outUnit = outUnit; ch = true; }
        this.trackpad = trackpad;
        this.fps = fps;
        this.renderMs = renderMs;
        this.gpu = gpu;
        this.cpu = cpu;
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

        float right = DW - 28f;
        rDisc.set(right - 88f, top, right, top + h);
        rBtnTouch.set(rDisc.left - gap - 88f, top, rDisc.left - gap, top + h);
        rBtnDirect.set(rBtnTouch.left - gap - 100f, top, rBtnTouch.left - gap, top + h);
        // 平板宿主 UI 翻转按钮：仅旋转平板界面，不改变电视/虚拟屏
        rRotate.set(rBtnDirect.left - gap - 88f, top, rBtnDirect.left - gap, top + h);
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
        canvas.restore();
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

        // 右侧三个独立按钮：直接触控 / 触控板 / 断开
        drawModeButton(c, rBtnDirect, directLabel, true, !trackpad, pressed == 4);
        drawModeButton(c, rBtnTouch, touchLabel, false, trackpad, pressed == 5);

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
        // 中间区域为右侧新增的“翻转界面”按钮让位：430..1170，五项指标合计690，间距均分
        final float wOut = 212f, wFps = 152f, wRender = 146f, wGpu = 90f, wCpu = 90f;
        final float regionL = 430f, regionR = 1170f;
        float gap = (regionR - regionL - (wOut + wFps + wRender + wGpu + wCpu)) / 4f;
        float xOut = regionL;
        float xFps = xOut + wOut + gap;
        float xRender = xFps + wFps + gap;
        float xGpu = xRender + wRender + gap;
        float xCpu = xGpu + wGpu + gap;

        final float labY = 936f, bigY = 968f, loadY = 966f, barY = 975f;
        TextPaint lab = U.text(12.5f, MUTED, U.SANS);
        TextPaint small = U.text(13.5f, MUTED, U.SANS);

        // 输出：大号分辨率 + 刷新率
        c.drawText("输出", xOut, labY, lab);
        TextPaint outP = U.text(30f, TEXT, U.BOLD);
        c.drawText(outRes, xOut, bigY, outP);
        c.drawText(outUnit, xOut + outP.measureText(outRes) + 7f, bigY, small);

        // 帧率：大号数值，稳态时带小号“稳定”
        boolean live = fps > 0.05f;
        boolean steady = fps >= 59.5f;
        c.drawText("帧率", xFps, labY, lab);
        String fpsStr = live ? String.format(Locale.US, "%.1f", fps) : "--";
        TextPaint fpsP = U.text(30f, steady ? JADE : TEXT, U.BOLD);
        c.drawText(fpsStr, xFps, bigY, fpsP);
        float fx = xFps + fpsP.measureText(fpsStr) + 7f;
        c.drawText("fps", fx, bigY, small);
        float sx = fx + small.measureText("fps") + 9f;
        if (steady) {
            c.drawCircle(sx + 3f, 963.5f, 3f, U.fill(JADE));
            c.drawText("稳定", sx + 11f, bigY, U.text(12.5f, 0xFF72E9BD, U.SANS));
        } else if (live) {
            c.drawCircle(sx + 3f, 963.5f, 3f, U.fill(0xFF83958D));
            c.drawText("实时", sx + 11f, bigY, U.text(12.5f, MUTED, U.SANS));
        }

        // 渲染负载 / GPU / CPU
        TextPaint loadP = U.text(24f, TEXT, U.BOLD);
        c.drawText("渲染负载", xRender, labY, lab);
        c.drawText(renderMs > 0f ? String.format(Locale.US, "%.1f", renderMs) : "--", xRender, loadY, loadP);
        c.drawText("ms / 16.7ms", xRender + loadP.measureText("5.5") + 7f, loadY, small);
        float renderPct = renderMs > 0f ? renderMs / 16.67f * 100f : 0f;
        bar(c, xRender, barY, wRender, renderPct, renderPct > 0f ? U.loadColor(renderPct) : U.JADE);

        c.drawText("GPU", xGpu, labY, lab);
        c.drawText(gpu >= 0 ? String.valueOf(gpu) : "--", xGpu, loadY, loadP);
        c.drawText("%", xGpu + loadP.measureText("100") + 6f, loadY, small);
        bar(c, xGpu, barY, wGpu, gpu >= 0 ? gpu : 0f, gpu >= 0 ? U.loadColor(gpu) : U.JADE);

        c.drawText("CPU", xCpu, labY, lab);
        c.drawText(cpu >= 0 ? String.valueOf(cpu) : "--", xCpu, loadY, loadP);
        c.drawText("%", xCpu + loadP.measureText("100") + 6f, loadY, small);
        bar(c, xCpu, barY, wCpu, cpu >= 0 ? cpu : 0f, cpu >= 0 ? U.loadColor(cpu) : U.JADE);
    }

    int hit(float x, float y) {
        for (int i = 0; i < 4; i++) if (rNav[i].contains(x, y)) return i;
        if (rBtnDirect.contains(x, y)) return 4;
        if (rBtnTouch.contains(x, y)) return 5;
        if (rDisc.contains(x, y)) return 6;
        if (rRotate.contains(x, y)) return 7;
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
            case 4: if (trackpad) listener.onToggleInput(); break;
            case 5: if (!trackpad) listener.onToggleInput(); break;
            case 6: listener.onDisconnect(); break;
            case 7: listener.onRotateUi(); break;
            default: break;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        fit();
        layout();
        float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            downChrome = inChrome(x, y);
            if (!downChrome) {
                pressed = -1;
                return false;
            }
            int h = hit(x, y);
            pressed = h;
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
