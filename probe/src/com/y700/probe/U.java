package com.y700.probe;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;

/** 绘制常量与工具（设计单位：1080×675）。 */
final class U {
    static final int HIT_GRID = 1, HIT_LAYERS = 2;
    // v0.4「石墨墨绿」：保留绿色识别，但由荧光黄绿改为更克制的青玉绿；绿色只做主操作/在线/选中/正常状态。
    static final int PAGE = 0xFF0A0F0E;
    static final int BOARD = 0xFF0B1210;
    static final int CARD = 0xFF141D1A;
    static final int CARD2 = 0xFF1A2622;
    static final int LINE = 0xFF26342F;
    static final int LINE2 = 0xFF33463F;
    static final int TEXT = 0xFFF1F5F2;
    static final int DIM = 0xFF83958D;
    static final int DIM2 = 0xFF5E7169;
    static final int JADE = 0xFF4ADEA8;
    static final int JADE_SOFT = 0xFF7BEBC2;
    static final int JADE_DEEP = 0xFF2FC98F;
    static final int JADE_INK = 0xFF052017;
    static final int LIME = JADE;          // 兼容旧引用：原 LIME 常量现在就是青玉绿
    static final int LIME2 = JADE_DEEP;
    static final int LIME_INK = JADE_INK;
    static final int RED = 0xFFFF7A76;
    static final int BLUE = 0xFF7DB7E8;
    static final int AMBER = 0xFFF2B866;

    static final Typeface SANS = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);

    private U() {
    }

    static Paint fill(int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        return p;
    }

    static Paint stroke(int color, float w) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(color);
        p.setStrokeWidth(w);
        return p;
    }

    static TextPaint text(float size, int color, Typeface tf) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setTextSize(size);
        p.setTypeface(tf);
        return p;
    }

    static void rr(Canvas c, float x, float y, float w, float h, float r, Paint p) {
        c.drawRoundRect(new RectF(x, y, x + w, y + h), r, r, p);
    }

    static void card(Canvas c, float x, float y, float w, float h, float r, int top, int bottom) {
        Paint p = fill(top);
        p.setShader(new LinearGradient(x, y, x, y + h, top, bottom, Shader.TileMode.CLAMP));
        rr(c, x, y, w, h, r, p);
        rr(c, x, y, w, h, r, stroke(LINE, 1f));
    }

    static void chip(Canvas c, float x, float y, String label, int fg, int bg, int border) {
        TextPaint tp = text(11.5f, fg, SANS);
        float tw = tp.measureText(label);
        float w = tw + 34, h = 26;
        rr(c, x, y, w, h, 13, fill(bg));
        rr(c, x, y, w, h, 13, stroke(border, 1f));
        Paint dot = fill(fg);
        c.drawCircle(x + 13, y + h / 2, 3f, dot);
        c.drawText(label, x + 22, y + h / 2 + tp.getTextSize() * 0.36f, tp);
    }

    static float chipWidth(String label) {
        TextPaint tp = text(11.5f, Color.WHITE, SANS);
        return tp.measureText(label) + 34;
    }

    // ---------- 简单线性图标（按 viewBox 24 映射到 size） ----------
    static void iconBack(Canvas c, float cx, float cy, float s, int color) {
        Paint p = stroke(color, 2f * s / 24f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        float k = s / 24f;
        Path path = new Path();
        path.moveTo(cx - 3 * k, cy - 3 * k);
        path.lineTo(cx - 8 * k, cy);
        path.lineTo(cx - 3 * k, cy + 3 * k);
        path.moveTo(cx - 8 * k, cy);
        path.lineTo(cx + 3 * k, cy);
        path.quadTo(cx + 8 * k, cy, cx + 8 * k, cy + 5 * k);
        c.drawPath(path, p);
    }

    static void iconHome(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 2f * k);
        p.setStrokeJoin(Paint.Join.ROUND);
        Path path = new Path();
        path.moveTo(cx - 9 * k, cy - 1 * k);
        path.lineTo(cx, cy - 9 * k);
        path.lineTo(cx + 9 * k, cy - 1 * k);
        path.moveTo(cx - 7 * k, cy - 2 * k);
        path.lineTo(cx - 7 * k, cy + 8 * k);
        path.lineTo(cx + 7 * k, cy + 8 * k);
        path.lineTo(cx + 7 * k, cy - 2 * k);
        c.drawPath(path, p);
    }

    static void iconRecents(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.8f * k);
        rr(c, cx - 4 * k, cy - 8 * k, 12 * k, 14 * k, 2.4f * k, p);
        rr(c, cx - 8 * k, cy - 5 * k, 12 * k, 14 * k, 2.4f * k, p);
    }

    /** 负载颜色语义：<70% 青玉绿，70~90% 琥珀，>90% 珊瑚红。 */
    static int loadColor(float percent) {
        if (percent >= 90f) return RED;
        if (percent >= 70f) return AMBER;
        return JADE;
    }

    static void iconShield(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.9f * k);
        p.setStrokeJoin(Paint.Join.ROUND);
        Path path = new Path();
        path.moveTo(cx, cy - 9 * k);
        path.lineTo(cx + 7 * k, cy - 6 * k);
        path.lineTo(cx + 7 * k, cy);
        path.quadTo(cx + 7 * k, cy + 6 * k, cx, cy + 9 * k);
        path.quadTo(cx - 7 * k, cy + 6 * k, cx - 7 * k, cy);
        path.lineTo(cx - 7 * k, cy - 6 * k);
        path.close();
        c.drawPath(path, p);
        Path tick = new Path();
        tick.moveTo(cx - 3.2f * k, cy);
        tick.lineTo(cx - 0.8f * k, cy + 2.4f * k);
        tick.lineTo(cx + 3.6f * k, cy - 2.2f * k);
        c.drawPath(tick, p);
    }

    static void iconKeyboard(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.9f * k);
        rr(c, cx - 10 * k, cy - 6 * k, 20 * k, 12 * k, 3 * k, p);
        Paint f = fill(color);
        for (int i = -3; i <= 3; i++) c.drawCircle(cx + i * 4.2f * k, cy - 2f * k, 1.1f * k, f);
        rr(c, cx - 4.5f * k, cy + 2.5f * k, 9 * k, 1.6f * k, 0.8f * k, f);
    }

    static void iconApps(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 2f * k);
        float o = 5 * k, sz = 6 * k, r = 1.6f * k;
        rr(c, cx - o - sz / 2, cy - o - sz / 2, sz, sz, r, p);
        rr(c, cx + o - sz / 2, cy - o - sz / 2, sz, sz, r, p);
        rr(c, cx - o - sz / 2, cy + o - sz / 2, sz, sz, r, p);
        rr(c, cx + o - sz / 2, cy + o - sz / 2, sz, sz, r, p);
    }

    static void iconTouch(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.9f * k);
        rr(c, cx - 10 * k, cy - 7 * k, 20 * k, 14 * k, 4 * k, p);
        c.drawCircle(cx, cy + 0.5f * k, 2.6f * k, stroke(color, 1.8f * k));
    }

    static void iconPower(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 2f * k);
        p.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(cx, cy - 9 * k, cx, cy - 1 * k, p);
        RectF rf = new RectF(cx - 8.5f * k, cy - 4 * k, cx + 8.5f * k, cy + 10 * k);
        c.drawArc(rf, -55, 290, false, p);
    }

    /** 翻转界面：圆弧箭头（仅旋转平板宿主 UI，不改变电视输出方向）。 */
    static void iconRotate(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 2f * k);
        p.setStrokeCap(Paint.Cap.ROUND);
        RectF r = new RectF(cx - 8.5f * k, cy - 8.5f * k, cx + 8.5f * k, cy + 8.5f * k);
        c.drawArc(r, -45, 270, false, p);
        Path head = new Path();
        head.moveTo(cx - 2.4f * k, cy - 9.6f * k);
        head.lineTo(cx - 3.6f * k, cy - 3.5f * k);
        head.lineTo(cx - 8.4f * k, cy - 8.4f * k);
        head.close();
        c.drawPath(head, fill(color));
    }

    /** 立即息屏：弯月图标（只关平板主屏，投送继续）。 */
    static void iconSleep(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Path p = new Path();
        p.moveTo(cx + 4.5f * k, cy - 9f * k);
        p.cubicTo(cx - 4.5f * k, cy - 7f * k, cx - 8.5f * k, cy - 1f * k, cx - 5f * k, cy + 6f * k);
        p.cubicTo(cx - 2f * k, cy + 11f * k, cx + 5f * k, cy + 11f * k, cx + 8.5f * k, cy + 6f * k);
        p.cubicTo(cx + 3f * k, cy + 8f * k, cx - 2f * k, cy + 5f * k, cx - 2f * k, cy);
        p.cubicTo(cx - 2f * k, cy - 4f * k, cx + 1f * k, cy - 7f * k, cx + 4.5f * k, cy - 9f * k);
        p.close();
        c.drawPath(p, fill(color));
    }

    /** HDMI 声音增强：扬声器 + 声波 + 右上角加号。 */
    static void iconBoost(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Path sp = new Path();
        sp.moveTo(cx - 10f * k, cy - 3.5f * k);
        sp.lineTo(cx - 6.5f * k, cy - 3.5f * k);
        sp.lineTo(cx - 1.5f * k, cy - 8f * k);
        sp.lineTo(cx - 1.5f * k, cy + 8f * k);
        sp.lineTo(cx - 6.5f * k, cy + 3.5f * k);
        sp.lineTo(cx - 10f * k, cy + 3.5f * k);
        sp.close();
        c.drawPath(sp, fill(color));
        Paint wave = stroke(color, 1.9f * k);
        wave.setStrokeCap(Paint.Cap.ROUND);
        c.drawArc(new RectF(cx - 4f * k, cy - 6.5f * k, cx + 4.5f * k, cy + 6.5f * k), -48, 96, false, wave);
        float px = cx + 8.2f * k, py = cy - 5.4f * k, a = 3.5f * k;
        Paint plus = stroke(color, 2f * k);
        plus.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(px - a, py, px + a, py, plus);
        c.drawLine(px, py - a, px, py + a, plus);
    }

    static void iconPlay(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Path path = new Path();
        path.moveTo(cx - 5 * k, cy - 7 * k);
        path.lineTo(cx + 7 * k, cy);
        path.lineTo(cx - 5 * k, cy + 7 * k);
        path.close();
        c.drawPath(path, fill(color));
    }

    /** 触控板：圆角面板 + 小指针箭头。 */
    static void iconTouchpad(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.8f * k);
        p.setStrokeJoin(Paint.Join.ROUND);
        rr(c, cx - 10 * k, cy - 7 * k, 20 * k, 14 * k, 3.6f * k, p);
        Path arrow = new Path();
        arrow.moveTo(cx - 1.6f * k, cy - 2.4f * k);
        arrow.lineTo(cx + 4.4f * k, cy + 0.4f * k);
        arrow.lineTo(cx + 1.8f * k, cy + 1.4f * k);
        arrow.lineTo(cx + 0.7f * k, cy + 4.0f * k);
        arrow.close();
        c.drawPath(arrow, fill(color));
    }

    /** 图钉：空心描边，用于固定状态与确认弹层。 */
    static void iconPin(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.9f * k);
        p.setStrokeJoin(Paint.Join.ROUND);
        c.drawLine(cx, cy + 4.6f * k, cx, cy + 10.6f * k, p);
        Path pin = new Path();
        pin.moveTo(cx - 4.8f * k, cy - 9.2f * k);
        pin.lineTo(cx + 4.8f * k, cy - 9.2f * k);
        pin.lineTo(cx + 3.4f * k, cy - 3.4f * k);
        pin.lineTo(cx + 6.1f * k, cy + 0.7f * k);
        pin.lineTo(cx + 6.1f * k, cy + 3.2f * k);
        pin.lineTo(cx - 6.1f * k, cy + 3.2f * k);
        pin.lineTo(cx - 6.1f * k, cy + 0.7f * k);
        pin.lineTo(cx - 3.4f * k, cy - 3.4f * k);
        pin.close();
        c.drawPath(pin, p);
    }

    static void iconGrid(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.8f * k);
        float d = 7.2f * k, gap = 3.2f * k;
        float l = cx - gap - d, t = cy - gap - d;
        rr(c, l, t, d, d, 2.1f * k, p);
        rr(c, l + d + gap, t, d, d, 2.1f * k, p);
        rr(c, l, t + d + gap, d, d, 2.1f * k, p);
        rr(c, l + d + gap, t + d + gap, d, d, 2.1f * k, p);
    }

    static void iconLayers(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.8f * k);
        p.setStrokeJoin(Paint.Join.ROUND);
        Path top = new Path();
        top.moveTo(cx, cy - 8.8f * k);
        top.lineTo(cx + 9f * k, cy - 3.9f * k);
        top.lineTo(cx, cy + 1f * k);
        top.lineTo(cx - 9f * k, cy - 3.9f * k);
        top.close();
        c.drawPath(top, p);
        Path l2 = new Path();
        l2.moveTo(cx - 8.7f * k, cy + 0.2f * k); l2.lineTo(cx, cy + 4.8f * k); l2.lineTo(cx + 8.7f * k, cy + 0.2f * k);
        c.drawPath(l2, p);
        Path l3 = new Path();
        l3.moveTo(cx - 8.7f * k, cy + 4.2f * k); l3.lineTo(cx, cy + 8.8f * k); l3.lineTo(cx + 8.7f * k, cy + 4.2f * k);
        c.drawPath(l3, p);
    }

    static void iconSearch(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 2f * k);
        c.drawCircle(cx - 1.2f * k, cy - 1.2f * k, 6.8f * k, p);
        c.drawLine(cx + 4.0f * k, cy + 4.0f * k, cx + 8.2f * k, cy + 8.2f * k, p);
    }

    static void iconClose(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 2.1f * k);
        c.drawLine(cx - 5.5f * k, cy - 5.5f * k, cx + 5.5f * k, cy + 5.5f * k, p);
        c.drawLine(cx + 5.5f * k, cy - 5.5f * k, cx - 5.5f * k, cy + 5.5f * k, p);
    }

    static void iconArrowUpRight(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.9f * k);
        p.setStrokeJoin(Paint.Join.ROUND);
        c.drawLine(cx - 5f * k, cy + 5f * k, cx + 5f * k, cy - 5f * k, p);
        Path a = new Path();
        a.moveTo(cx - 3.8f * k, cy - 5f * k); a.lineTo(cx + 5f * k, cy - 5f * k); a.lineTo(cx + 5f * k, cy + 3.8f * k);
        c.drawPath(a, p);
    }

    static void iconEdit(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.8f * k);
        c.drawLine(cx - 8f * k, cy - 5f * k, cx + 1f * k, cy - 5f * k, p);
        c.drawLine(cx + 4.2f * k, cy - 5f * k, cx + 8f * k, cy - 5f * k, p);
        c.drawCircle(cx + 2.6f * k, cy - 5f * k, 2f * k, p);
        c.drawLine(cx - 8f * k, cy + 5f * k, cx - 4.2f * k, cy + 5f * k, p);
        c.drawLine(cx - 1f * k, cy + 5f * k, cx + 8f * k, cy + 5f * k, p);
        c.drawCircle(cx - 2.6f * k, cy + 5f * k, 2f * k, p);
    }

    static void iconInfo(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 1.8f * k);
        c.drawCircle(cx, cy, 9f * k, p);
        c.drawLine(cx, cy - 1f * k, cx, cy + 4.2f * k, p);
        c.drawCircle(cx, cy - 4.4f * k, 0.8f * k, fill(color));
    }

    static void iconMonitor(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Paint p = stroke(color, 2f * k);
        p.setStrokeCap(Paint.Cap.ROUND);
        rr(c, cx - 10 * k, cy - 8 * k, 20 * k, 13 * k, 2.5f * k, p);
        c.drawLine(cx - 4 * k, cy + 8.5f * k, cx + 4 * k, cy + 8.5f * k, p);
        c.drawLine(cx, cy + 5 * k, cx, cy + 8.5f * k, p);
    }
}
