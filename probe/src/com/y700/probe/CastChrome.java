package com.y700.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * 投送中的悬浮界面（v0.4 石墨墨绿），按 1600×1002 虚拟画布绘制后等比适配屏幕：
 *  - 顶部玻璃 HUD：投送状态、输出分辨率、实时帧率、渲染负载、GPU/CPU 负载、主屏未改动
 *  - 底部通栏控制台：左侧导航（返回/主页/多任务/应用）、中间手势提示、右侧 直接触控/触控板 分段开关 + 断开
 * 画面在 HUD / 控制台后面全屏铺满；只有 HUD 与控制台区域消费触摸，其余区域穿透给预览。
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

    static final float DW = 1600f, DH = 1002f;
    // 调色板（与 U.java 的 v0.4 石墨墨绿一致）
    static final int INK = 0xFF052017;
    static final int JADE = 0xFF4ADEA8;
    static final int JADE_SOFT = 0xFF7BEBC2;
    static final int TEXT = 0xFFF3F7F4;
    static final int TEXT2 = 0xFFD2DED8;
    static final int MUTED = 0xFF93A89F;
    static final int MUTED2 = 0xFF92A79D;
    static final int DANGER_TEXT = 0xFFFF9B95;

    Listener listener;
    boolean trackpad;
    String outRes = "3840×2160";
    String outSub = "4K UHD · 60Hz";
    String chipText = "主屏 3040×1904 · 未改动";
    float fps = 0f;
    float renderMs = 0f;
    int gpu = -1, cpu = -1;

    float s = 1f, offX = 0f, offY = 0f;
    int pressed = -1;
    boolean downChrome = false;

    final RectF rHud = new RectF(28, 18, 1572, 102);
    final RectF rDock = new RectF(28, 902, 1572, 986);
    final RectF rDisc = new RectF();
    final RectF rSegDirect = new RectF();
    final RectF rSegTouch = new RectF();
    final RectF[] rNav = {new RectF(), new RectF(), new RectF(), new RectF()};
    final RectF rSegBox = new RectF();

    final String[] navLabels = {"返回", "主页", "多任务", "应用"};
    final String directLabel = "直接触控";
    final String touchLabel = "触控板";

    public CastChrome(Context c) {
        super(c);
        setClickable(false);
        for (RectF r : rNav) r.setEmpty();
    }

    public void setListener(Listener l) {
        listener = l;
    }

    boolean changed(String a, String b) {
        return a == null ? b != null : !a.equals(b);
    }

    public void setState(boolean trackpad, String outRes, String outSub, float fps, float renderMs,
                         int gpu, int cpu, String chipText) {
        boolean ch = this.trackpad != trackpad
                || changed(this.chipText, chipText)
                || this.fps != fps || this.renderMs != renderMs || this.gpu != gpu || this.cpu != cpu;
        if (outRes != null && changed(this.outRes, outRes)) { this.outRes = outRes; ch = true; }
        if (outSub != null && changed(this.outSub, outSub)) { this.outSub = outSub; ch = true; }
        this.trackpad = trackpad;
        this.fps = fps;
        this.renderMs = renderMs;
        this.gpu = gpu;
        this.cpu = cpu;
        if (chipText != null) this.chipText = chipText;
        // 状态没变就不重绘：控制台是透明覆盖层，整屏重绘会让合成器重新混合画面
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
        rHud.set(28, 18, 1572, 102);
        rDock.set(28, 902, 1572, 986);

        // 左侧四个导航键：88×62，圆角19，间距7
        float x = 41f, top = 913f, gap = 7f, bw = 88f, bh = 62f;
        for (int i = 0; i < 4; i++) {
            rNav[i].set(x, top, x + bw, top + bh);
            x += bw + gap;
        }

        // 右侧：断开按钮 + 分段开关，从右往左排
        float right = rDock.right - 15f;
        TextPaint discT = U.text(15.5f, 0, U.MED);
        float discW = 17f + 22f + 9f + discT.measureText("断开") + 20f;
        rDisc.set(right - discW, 913, right, 975);

        TextPaint optT = U.text(14.5f, 0, U.MED);
        float wDirect = 17f + 21f + 8f + optT.measureText(directLabel) + 17f;
        float wTouch = 17f + 21f + 8f + optT.measureText(touchLabel) + 17f;
        float segW = 10f + wDirect + 2f + wTouch;
        float segRight = rDisc.left - 11f;
        float segLeft = segRight - segW;
        rSegBox.set(segLeft, 913, segRight, 975);
        rSegDirect.set(segLeft + 5f, 918, segLeft + 5f + wDirect, 968);
        rSegTouch.set(rSegDirect.right + 2f, 918, rSegDirect.right + 2f + wTouch, 968);
    }

    int loadColor(float pct) {
        return U.loadColor(pct);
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

        // 16:9 视频从 y=102 铺到 y=1002（1600×900），顶部 0..102 是 HUD 专用石墨底；
        // 顶部只轻压暗底带，底部暗角叠在视频下沿给控制台垫底，不占布局、不拉伸画面。
        Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
        scrim.setShader(new LinearGradient(0, 0, 0, 102, new int[]{0x99030807, 0x00030807},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, DW, 102, scrim);
        scrim.setShader(new LinearGradient(0, DH - 240, 0, DH, new int[]{0x00030706, 0x85030706, 0xE6030706},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, DH - 240, DW, DH, scrim);

        drawHud(canvas);
        drawDock(canvas);
        canvas.restore();
    }

    void drawHud(Canvas c) {
        // 阴影 + 玻璃底
        U.rr(c, 28, 26, 1544, 84, 25, U.fill(0x26000000));
        U.rr(c, 28, 18, 1544, 84, 25, U.fill(0xD109100E));
        U.rr(c, 28, 18, 1544, 84, 25, U.stroke(0x299BEBCD, 1f));

        // 品牌标记：青玉渐变圆角方块 + 投送图标
        Paint mark = U.fill(0xFFFFFFFF);
        mark.setShader(new LinearGradient(47, 38, 91, 82,
                new int[]{0xFF78EDC3, 0xFF42D8A1, 0xFF27B985}, new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP));
        U.rr(c, 47, 38, 44, 44, 14, mark);
        Paint ink = U.stroke(INK, 1.9f);
        U.rr(c, 57.5f, 49.5f, 23, 21, 4.5f, ink);
        android.graphics.Path tri = new android.graphics.Path();
        tri.moveTo(65.5f, 55f);
        tri.lineTo(74.5f, 60f);
        tri.lineTo(65.5f, 65f);
        tri.close();
        c.drawPath(tri, U.fill(INK));

        c.drawText("扩展投送中", 104, 59, U.text(20f, 0xFFF4F8F5, U.BOLD));
        c.drawText("Y700 · 有线扩展", 104, 79, U.text(12.5f, 0xFF90A49B, U.SANS));

        // 竖向渐变分隔线
        Paint vr = new Paint(Paint.ANTI_ALIAS_FLAG);
        vr.setShader(new LinearGradient(225.5f, 38, 225.5f, 82, new int[]{0x00FFFFFF, 0x29FFFFFF, 0x29FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.25f, 0.75f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(225f, 38, 226f, 82, vr);

        // 输出
        drawLabel(c, 248, "输出");
        c.drawText(outRes, 248, 72, U.text(26f, TEXT, U.BOLD));
        c.drawText(outSub, 248, 92, U.text(12.5f, MUTED, U.SANS));

        // 帧率
        drawLabel(c, 462, "帧率");
        boolean live = fps > 0.05f;
        boolean steady = fps >= 59.5f;
        c.drawText(live ? String.format(Locale.US, "%.1f", fps) : "--", 462, 72, U.text(26f, steady ? JADE : TEXT, U.BOLD));
        c.drawText("fps", 520.3f + (live && fps >= 100f ? 12f : 0f), 72, U.text(13.5f, MUTED, U.SANS));
        if (steady) {
            c.drawCircle(465f, 88f, 3f, U.fill(JADE));
            c.drawText("帧间隔稳定", 474f, 92, U.text(12.5f, 0xFF72E9BD, U.SANS));
        } else if (live) {
            c.drawCircle(465f, 88f, 3f, U.fill(0xFF83958D));
            c.drawText("实时采样", 474f, 92, U.text(12.5f, MUTED, U.SANS));
        } else {
            c.drawText("等待画面", 462, 92, U.text(12.5f, MUTED, U.SANS));
        }

        // 渲染负载：单帧电视+预览耗时 / 60Hz 预算 16.7ms
        float renderPct = renderMs > 0f ? renderMs / 16.67f * 100f : 0f;
        drawLabel(c, 614, "渲染负载");
        c.drawText(renderMs > 0f ? String.format(Locale.US, "%.1f", renderMs) : "--", 614, 72, U.text(26f, TEXT, U.BOLD));
        c.drawText("ms / 16.7ms", 657.3f, 72, U.text(13.5f, MUTED, U.SANS));
        bar(c, 614, 85.5f, 188f, renderPct, renderPct > 0f ? loadColor(renderPct) : U.JADE);

        // GPU
        drawLabel(c, 826, "GPU");
        c.drawText(gpu >= 0 ? String.valueOf(gpu) : "--", 826, 72, U.text(26f, TEXT, U.BOLD));
        c.drawText("%", 862.1f, 72, U.text(13.5f, MUTED, U.SANS));
        bar(c, 826, 85.5f, 92f, gpu >= 0 ? gpu : 0f, gpu >= 0 ? loadColor(gpu) : U.JADE);

        // CPU
        drawLabel(c, 940, "CPU");
        c.drawText(cpu >= 0 ? String.valueOf(cpu) : "--", 940, 72, U.text(26f, TEXT, U.BOLD));
        c.drawText("%", 976.1f, 72, U.text(13.5f, MUTED, U.SANS));
        bar(c, 940, 85.5f, 92f, cpu >= 0 ? cpu : 0f, cpu >= 0 ? loadColor(cpu) : U.JADE);

        // 右侧：主屏未改动（中性灰，不再抢绿色）
        TextPaint cp = U.text(13.5f, 0xFFD0DDD6, U.SANS);
        float tw = cp.measureText(chipText);
        float cw = 13f + 18f + 8f + tw + 15f;
        float cx = 1550f - cw;
        U.rr(c, cx, 40, cw, 40, 14, U.fill(0x11FFFFFF));
        U.rr(c, cx, 40, cw, 40, 14, U.stroke(0x1AFFFFFF, 1f));
        U.iconShield(c, cx + 22f, 60f, 18f, 0xFF9FB5AB);
        c.drawText(chipText, cx + 39f, 65f, cp);
    }

    void drawLabel(Canvas c, float x, String s) {
        c.drawText(s, x, 40f, U.text(13f, MUTED, U.SANS));
    }

    void drawDock(Canvas c) {
        U.rr(c, 28, 910, 1544, 84, 27, U.fill(0x30000000));
        U.rr(c, 28, 902, 1544, 84, 27, U.fill(0xDB09100E));
        U.rr(c, 28, 902, 1544, 84, 27, U.stroke(0x299BEBCD, 1f));

        // 左侧导航
        for (int i = 0; i < 4; i++) {
            RectF r = rNav[i];
            boolean press = pressed == i;
            U.rr(c, r.left, r.top, r.width(), r.height(), 19f, U.fill(press ? 0x264ADEA8 : 0x0FFFFFFF));
            U.rr(c, r.left, r.top, r.width(), r.height(), 19f, U.stroke(press ? 0x804ADEA8 : 0x13FFFFFF, 1f));
            int fg = press ? JADE_SOFT : 0xFFDDE9E3;
            float cx = r.centerX(), iy = 934f;
            switch (i) {
                case 0: U.iconBack(c, cx, iy, 24f, fg); break;
                case 1: U.iconHome(c, cx, iy, 24f, fg); break;
                case 2: U.iconRecents(c, cx, iy, 24f, fg); break;
                default: U.iconApps(c, cx, iy, 24f, fg); break;
            }
            TextPaint lt = U.text(14f, press ? 0xFFEDF5F0 : TEXT2, U.SANS);
            lt.setTextAlign(Paint.Align.CENTER);
            c.drawText(navLabels[i], cx, 965f, lt);
            lt.setTextAlign(Paint.Align.LEFT);
        }

        // 中间：当前输入模式提示（居中于左侧导航与右侧开关之间）
        TextPaint ht = U.text(15f, 0xFFEDF4F0, U.MED);
        String mode = trackpad ? touchLabel : directLabel;
        String tail = " · 已连接";
        float mw = ht.measureText(mode), tw2 = ht.measureText(tail);
        String sub = trackpad
                ? "拖动移动指针，轻点即点击，双指上下滚动"
                : "在预览画面上点按、滑动或双指缩放，直接操作外接 App";
        TextPaint st = U.text(13f, MUTED2, U.SANS);
        float subW = st.measureText(sub);
        float blockW = Math.max(mw + tw2, subW);
        float availL = rNav[3].right, availR = rSegBox.left;
        float total = 42f + 12f + blockW;
        float iconLeft = availL + (availR - availL - total) / 2f;
        float icx = iconLeft + 21f, icy = 944f;
        c.drawCircle(icx, icy, 21f, U.fill(0x1F4ADEA8));
        c.drawCircle(icx, icy, 21f, U.stroke(0x474ADEA8, 1f));
        U.iconTouch(c, icx, icy, 22f, JADE);
        float tx = iconLeft + 42f + 12f;
        c.drawText(mode, tx, 940f, U.text(15f, JADE, U.MED));
        c.drawText(tail, tx + mw, 940f, ht);
        c.drawText(sub, tx, 959f, st);

        // 右侧：直接触控 / 触控板 分段开关
        U.rr(c, rSegBox.left, rSegBox.top, rSegBox.width(), rSegBox.height(), 20f, U.fill(0x0FFFFFFF));
        U.rr(c, rSegBox.left, rSegBox.top, rSegBox.width(), rSegBox.height(), 20f, U.stroke(0x13FFFFFF, 1f));
        drawSegment(c, rSegDirect, directLabel, !trackpad, true);
        drawSegment(c, rSegTouch, touchLabel, trackpad, false);

        // 断开（珊瑚红，只在右侧危险操作出现）
        boolean dp = pressed == 6;
        U.rr(c, rDisc.left, rDisc.top, rDisc.width(), rDisc.height(), 19f,
                U.fill(dp ? 0x33FF7A76 : 0x1CFF7A76));
        U.rr(c, rDisc.left, rDisc.top, rDisc.width(), rDisc.height(), 19f,
                U.stroke(dp ? 0x66FF7A76 : 0x47FF7A76, 1f));
        int dc = dp ? 0xFFFFC1BC : DANGER_TEXT;
        U.iconPower(c, rDisc.left + 28f, 944f, 22f, dc);
        c.drawText("断开", rDisc.left + 48f, 949f, U.text(15.5f, dc, U.MED));
    }

    void drawSegment(Canvas c, RectF r, String label, boolean active, boolean isDirect) {
        float cy = r.centerY();
        if (active) {
            Paint p = U.fill(0xFFFFFFFF);
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, new int[]{0xFF73EDC1, 0xFF42D8A1}, null, Shader.TileMode.CLAMP));
            U.rr(c, r.left, r.top, r.width(), r.height(), 15f, p);
        }
        float ix = r.left + 17f + 10.5f;
        int fg = active ? INK : 0xFFA8BAB0;
        if (isDirect) U.iconTouch(c, ix, cy, 21f, fg);
        else U.iconMonitor(c, ix, cy, 21f, fg);
        c.drawText(label, r.left + 17f + 21f + 8f, cy + 5.2f, U.text(14.5f, fg, U.MED));
    }

    int hit(float x, float y) {
        for (int i = 0; i < 4; i++) if (rNav[i].contains(x, y)) return i;
        if (rSegDirect.contains(x, y)) return 4;
        if (rSegTouch.contains(x, y)) return 5;
        if (rDisc.contains(x, y)) return 6;
        return -1;
    }

    boolean inChrome(float x, float y) {
        return rHud.contains(x, y) || rDock.contains(x, y);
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
