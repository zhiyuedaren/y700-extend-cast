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
 * 投送中的底部一体控制台（v0.5 石墨墨绿），按 1600×1002 虚拟画布绘制后等比适配屏幕。
 *  - y=0..900（1600×900，严格 16:9）是视频区域：本 View 不在该区域画任何东西，也不消费触摸。
 *  - y=900..1002（对应真机 194px 高）是整块石墨底控制台，分两行：
 *      状态行：品牌状态 / 输出分辨率刷新率 / 实时帧率 / 渲染负载 / GPU / CPU / 主屏未改动
 *      操作行：左侧 返回/主页/多任务/应用；中间 当前输入模式与手势提示；右侧 直接触控/触控板 分段开关 + 断开
 * 电视端不经过本 View，保持纯 16:9 满屏。
 */
public class CastChrome extends View {
    public interface Listener {
        void onBack();
        void onHome();
        void onRecents();
        void onApps();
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
    static final int SUB = 0xFF8FA69B;
    static final int DANGER_TEXT = 0xFFFF9B95;

    Listener listener;
    boolean trackpad;
    String outRes = "3840×2160";
    String outUnit = "60Hz";
    String chipText = "主屏 3040×1904 · 未改动";
    float fps = 0f;
    float renderMs = 0f;
    int gpu = -1, cpu = -1;

    float s = 1f, offX = 0f, offY = 0f;
    int pressed = -1;
    boolean downChrome = false;

    final RectF rDeck = new RectF(0, DECK_TOP, DW, DH);
    final RectF rDisc = new RectF();
    final RectF rSegBox = new RectF();
    final RectF rSegDirect = new RectF();
    final RectF rSegTouch = new RectF();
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
                         int gpu, int cpu, String chipText) {
        boolean ch = this.trackpad != trackpad
                || changed(this.chipText, chipText)
                || this.fps != fps || this.renderMs != renderMs || this.gpu != gpu || this.cpu != cpu;
        if (outRes != null && changed(this.outRes, outRes)) { this.outRes = outRes; ch = true; }
        if (outUnit != null && changed(this.outUnit, outUnit)) { this.outUnit = outUnit; ch = true; }
        this.trackpad = trackpad;
        this.fps = fps;
        this.renderMs = renderMs;
        this.gpu = gpu;
        this.cpu = cpu;
        if (chipText != null) this.chipText = chipText;
        // 状态没变就不重绘；底部控制台只在数据变化时提交一小块区域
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

        // 操作行：y=957..995，高 38
        float x = 28f, top = 957f, h = 38f, gap = 6f;
        TextPaint nt = U.text(12.5f, 0, U.MED);
        for (int i = 0; i < 4; i++) {
            // 横向按钮：边框 1×2 + 左右 padding 12×2 + 图标 18 + 间距 6 + 文字
            float w = 2f + 24f + 18f + 6f + nt.measureText(navLabels[i]);
            rNav[i].set(x, top, x + w, top + h);
            x += w + gap;
        }

        float right = DW - 28f;
        TextPaint discT = U.text(13.5f, 0, U.MED);
        float discW = 2f + 28f + 18f + 7f + discT.measureText("断开");
        rDisc.set(right - discW, top, right, top + h);

        TextPaint optT = U.text(12.5f, 0, U.MED);
        float wDirect = 22f + 17f + 6f + optT.measureText(directLabel);
        float wTouch = 22f + 17f + 6f + optT.measureText(touchLabel);
        float segW = 2f + 6f + wDirect + 2f + wTouch;
        float segRight = rDisc.left - 9f;
        float segLeft = segRight - segW;
        rSegBox.set(segLeft, top, segRight, top + h);
        rSegDirect.set(segLeft + 4f, top + 4f, segLeft + 4f + wDirect, top + 36f);
        rSegTouch.set(rSegDirect.right + 2f, top + 4f, rSegDirect.right + 2f + wTouch, top + 36f);
    }

    void bar(Canvas c, float x, float y, float w, float pct, int color) {
        U.rr(c, x, y, w, 3f, 1.5f, U.fill(0x1CFFFFFF));
        float p = Math.max(0f, Math.min(100f, pct));
        if (p <= 0f) return;
        float fw = Math.max(3f, w * p / 100f);
        Paint fp = U.fill(color);
        if (color == U.JADE) {
            fp.setShader(new LinearGradient(x, 0, x + fw, 0, new int[]{0xFF27B985, 0xFF7BEBC2}, null, Shader.TileMode.CLAMP));
        }
        U.rr(c, x, y, fw, 3f, 1.5f, fp);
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

        // 左上角很淡的青玉光晕 + 顶部 1px 青玉描边
        c.save();
        c.clipRect(0, DECK_TOP, DW, DH);
        Paint glow = U.fill(0xFFFFFFFF);
        glow.setShader(new RadialGradient(86, DECK_TOP, 250, new int[]{0x1F4ADEA8, 0x004ADEA8}, null, Shader.TileMode.CLAMP));
        c.drawCircle(86, DECK_TOP, 250, glow);
        c.restore();
        c.drawRect(0, DECK_TOP, DW, DECK_TOP + 1f, U.fill(0x3D7BEBC2));
        c.drawRect(0, DECK_TOP + 1f, DW, DECK_TOP + 2f, U.fill(0x0BFFFFFF));

        drawStatus(c);
        drawControls(c);
    }

    void drawStatus(Canvas c) {
        float cy = 930f;

        // 品牌：青玉渐变圆角方块 + 投送图标 + 两行文字
        Paint mark = U.fill(0xFFFFFFFF);
        mark.setShader(new LinearGradient(28, 913, 62, 947,
                new int[]{0xFF78EDC3, 0xFF42D8A1, 0xFF27B985}, new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP));
        U.rr(c, 28, 913, 34, 34, 11, mark);
        Paint ink = U.stroke(INK, 1.5f);
        U.rr(c, 36.2f, 921.9f, 17.8f, 16.2f, 3.5f, ink);
        android.graphics.Path tri = new android.graphics.Path();
        tri.moveTo(42.3f, 926.1f);
        tri.lineTo(49.3f, 930f);
        tri.lineTo(42.3f, 933.9f);
        tri.close();
        c.drawPath(tri, U.fill(INK));

        TextPaint title = U.text(16f, 0xFFF4F8F5, U.BOLD);
        TextPaint sub = U.text(10.5f, SUB, U.SANS);
        c.drawText("扩展投送中", 72, 929.5f, title);
        c.drawText("Y700 · 有线扩展", 72, 944.5f, sub);
        float brandW = 34f + 10f + Math.max(title.measureText("扩展投送中"), sub.measureText("Y700 · 有线扩展"));

        // 竖向分隔线
        float vrX = 28f + brandW + 16f;
        Paint vr = new Paint(Paint.ANTI_ALIAS_FLAG);
        vr.setShader(new LinearGradient(0, 915, 0, 945, new int[]{0x00FFFFFF, 0x26FFFFFF, 0x26FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.22f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(vrX, 915, vrX + 1f, 945, vr);

        // 右侧胶囊
        TextPaint cp = U.text(11.5f, 0xFFCDDCD4, U.SANS);
        float chipW = 9f + 15f + 6f + cp.measureText(chipText) + 11f;
        float chipLeft = DW - 28f - chipW;

        // 指标组：auto 外边距三等分剩余空间（与预览 flex 布局一致）
        final float wOut = 176f, wFps = 132f, wRender = 172f, wGpu = 84f, wCpu = 84f, mgap = 24f;
        float metricsW = wOut + wFps + wRender + wGpu + wCpu + 4f * mgap;
        float fixed = brandW + 17f + metricsW + chipW;
        float slot = Math.max(0f, (1544f - fixed) / 3f);
        float mx = 28f + brandW + 17f + slot;

        TextPaint lab = U.text(11f, MUTED, U.SANS);
        TextPaint big = U.text(20f, TEXT, U.BOLD);
        TextPaint small = U.text(11f, MUTED, U.SANS);
        float labY = 920f, valY = 942f;

        // 输出
        c.drawText("输出", mx, labY, lab);
        c.drawText(outRes, mx, valY, U.text(20f, TEXT, U.BOLD));
        float outW = U.text(20f, TEXT, U.BOLD).measureText(outRes);
        c.drawText(outUnit, mx + outW + 5f, valY, small);
        mx += wOut + mgap;

        // 帧率
        boolean live = fps > 0.05f;
        boolean steady = fps >= 59.5f;
        c.drawText("帧率", mx, labY, lab);
        String fpsStr = live ? String.format(Locale.US, "%.1f", fps) : "--";
        TextPaint fpsP = U.text(20f, steady ? JADE : TEXT, U.BOLD);
        c.drawText(fpsStr, mx, valY, fpsP);
        float fw = fpsP.measureText(fpsStr);
        c.drawText("fps", mx + fw + 5f, valY, small);
        float sx = mx + fw + 5f + small.measureText("fps") + 8f;
        if (steady) {
            c.drawCircle(sx + 2.5f, 938.2f, 2.5f, U.fill(JADE));
            c.drawText("稳定", sx + 9f, 942f, U.text(10.5f, 0xFF72E9BD, U.SANS));
        } else if (live) {
            c.drawCircle(sx + 2.5f, 938.2f, 2.5f, U.fill(0xFF83958D));
            c.drawText("实时", sx + 9f, 942f, U.text(10.5f, MUTED, U.SANS));
        }
        mx += wFps + mgap;

        // 渲染负载：单帧电视+预览耗时 / 60Hz 预算 16.7ms
        float renderPct = renderMs > 0f ? renderMs / 16.67f * 100f : 0f;
        c.drawText("渲染负载", mx, labY, lab);
        c.drawText(renderMs > 0f ? String.format(Locale.US, "%.1f", renderMs) : "--", mx, valY, big);
        c.drawText("ms / 16.7ms", mx + 34f, valY, small);
        bar(c, mx, 949.5f, wRender, renderPct, renderPct > 0f ? U.loadColor(renderPct) : U.JADE);
        mx += wRender + mgap;

        // GPU
        c.drawText("GPU", mx, labY, lab);
        c.drawText(gpu >= 0 ? String.valueOf(gpu) : "--", mx, valY, big);
        c.drawText("%", mx + 27f, valY, small);
        bar(c, mx, 949.5f, wGpu, gpu >= 0 ? gpu : 0f, gpu >= 0 ? U.loadColor(gpu) : U.JADE);
        mx += wGpu + mgap;

        // CPU
        c.drawText("CPU", mx, labY, lab);
        c.drawText(cpu >= 0 ? String.valueOf(cpu) : "--", mx, valY, big);
        c.drawText("%", mx + 27f, valY, small);
        bar(c, mx, 949.5f, wCpu, cpu >= 0 ? cpu : 0f, cpu >= 0 ? U.loadColor(cpu) : U.JADE);

        // 主屏未改动胶囊
        U.rr(c, chipLeft, 916, chipW, 28, 10, U.fill(0x0EFFFFFF));
        U.rr(c, chipLeft, 916, chipW, 28, 10, U.stroke(0x17FFFFFF, 1f));
        U.iconShield(c, chipLeft + 16.5f, cy, 15f, 0xFF9FB5AB);
        c.drawText(chipText, chipLeft + 30f, 934.1f, cp);
    }

    void drawControls(Canvas c) {
        // 左侧四个导航键：横向图标+文字，高度 38
        for (int i = 0; i < 4; i++) {
            RectF r = rNav[i];
            boolean press = pressed == i;
            U.rr(c, r.left, r.top, r.width(), r.height(), 12f, U.fill(press ? 0x264ADEA8 : 0x0FFFFFFF));
            U.rr(c, r.left, r.top, r.width(), r.height(), 12f, U.stroke(press ? 0x804ADEA8 : 0x13FFFFFF, 1f));
            int fg = press ? JADE_SOFT : 0xFFDDE9E3;
            float icx = r.left + 1f + 12f + 9f, icy = r.centerY();
            switch (i) {
                case 0: U.iconBack(c, icx, icy, 18f, fg); break;
                case 1: U.iconHome(c, icx, icy, 18f, fg); break;
                case 2: U.iconRecents(c, icx, icy, 18f, fg); break;
                default: U.iconApps(c, icx, icy, 18f, fg); break;
            }
            c.drawText(navLabels[i], r.left + 37f, r.centerY() + 4.5f,
                    U.text(12.5f, press ? 0xFFEDF5F0 : TEXT2, U.MED));
        }

        // 中间：当前输入模式 + 手势说明，单行居中于左导航与右开关之间
        TextPaint ht = U.text(13.5f, 0xFFEDF4F0, U.MED);
        String mode = trackpad ? touchLabel : directLabel;
        String tail = " · 已连接";
        float mw = ht.measureText(mode), tw = ht.measureText(tail);
        String subText = trackpad
                ? "拖动移动指针，轻点即点击，双指上下滚动"
                : "在预览画面上点按、滑动或双指缩放，直接操作外接 App";
        TextPaint st = U.text(12.5f, SUB, U.SANS);
        float subW = st.measureText(subText);
        float total = 28f + 9f + mw + tw + 10f + subW;
        float regionL = rNav[3].right, regionR = rSegBox.left;
        float iconLeft = regionL + (regionR - regionL - total) / 2f;
        float icx = iconLeft + 14f, icy = 976f;
        c.drawCircle(icx, icy, 14f, U.fill(0x1F4ADEA8));
        c.drawCircle(icx, icy, 14f, U.stroke(0x474ADEA8, 1f));
        U.iconTouch(c, icx, icy, 16f, JADE);
        float tx = iconLeft + 28f + 9f;
        c.drawText(mode, tx, 980.5f, U.text(13.5f, JADE, U.MED));
        c.drawText(tail, tx + mw, 980.5f, ht);
        c.drawText(subText, tx + mw + tw + 10f, 980.5f, st);

        // 右侧：直接触控 / 触控板 分段开关
        U.rr(c, rSegBox.left, rSegBox.top, rSegBox.width(), rSegBox.height(), 13f, U.fill(0x0EFFFFFF));
        U.rr(c, rSegBox.left, rSegBox.top, rSegBox.width(), rSegBox.height(), 13f, U.stroke(0x12FFFFFF, 1f));
        drawSegment(c, rSegDirect, directLabel, !trackpad, true);
        drawSegment(c, rSegTouch, touchLabel, trackpad, false);

        // 断开：珊瑚红危险操作
        boolean dp = pressed == 6;
        U.rr(c, rDisc.left, rDisc.top, rDisc.width(), rDisc.height(), 12f,
                U.fill(dp ? 0x33FF7A76 : 0x1CFF7A76));
        U.rr(c, rDisc.left, rDisc.top, rDisc.width(), rDisc.height(), 12f,
                U.stroke(dp ? 0x66FF7A76 : 0x47FF7A76, 1f));
        int dc = dp ? 0xFFFFC1BC : DANGER_TEXT;
        U.iconPower(c, rDisc.left + 24f, rDisc.centerY(), 18f, dc);
        c.drawText("断开", rDisc.left + 40f, rDisc.centerY() + 4.9f, U.text(13.5f, dc, U.MED));
    }

    void drawSegment(Canvas c, RectF r, String label, boolean active, boolean isDirect) {
        if (active) {
            Paint p = U.fill(0xFFFFFFFF);
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, new int[]{0xFF73EDC1, 0xFF42D8A1}, null, Shader.TileMode.CLAMP));
            U.rr(c, r.left, r.top, r.width(), r.height(), 10f, p);
        }
        int fg = active ? INK : 0xFFA8BAB0;
        float icx = r.left + 11f + 8.5f, icy = r.centerY();
        if (isDirect) U.iconTouch(c, icx, icy, 17f, fg);
        else U.iconMonitor(c, icx, icy, 17f, fg);
        c.drawText(label, r.left + 11f + 17f + 6f, r.centerY() + 4.5f, U.text(12.5f, fg, U.MED));
    }

    int hit(float x, float y) {
        for (int i = 0; i < 4; i++) if (rNav[i].contains(x, y)) return i;
        if (rSegDirect.contains(x, y)) return 4;
        if (rSegTouch.contains(x, y)) return 5;
        if (rDisc.contains(x, y)) return 6;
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
