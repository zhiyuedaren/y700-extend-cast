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
    static final int PAGE = 0xFF07090C;
    static final int BOARD = 0xFF0E1217;
    static final int CARD = 0xFF141A21;
    static final int CARD2 = 0xFF19212A;
    static final int LINE = 0xFF232C37;
    static final int LINE2 = 0xFF2E3946;
    static final int TEXT = 0xFFEEF2F6;
    static final int DIM = 0xFF8B97A6;
    static final int DIM2 = 0xFF63707F;
    static final int LIME = 0xFFC9F43F;
    static final int LIME2 = 0xFFA9D92A;
    static final int LIME_INK = 0xFF0E1404;
    static final int RED = 0xFFFF6355;
    static final int BLUE = 0xFF59A9FF;
    static final int AMBER = 0xFFFFB648;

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
        Paint p = stroke(color, 2f * k);
        rr(c, cx - 7 * k, cy - 7 * k, 14 * k, 14 * k, 3 * k, p);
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

    static void iconPlay(Canvas c, float cx, float cy, float s, int color) {
        float k = s / 24f;
        Path path = new Path();
        path.moveTo(cx - 5 * k, cy - 7 * k);
        path.lineTo(cx + 7 * k, cy);
        path.lineTo(cx - 5 * k, cy + 7 * k);
        path.close();
        c.drawPath(path, fill(color));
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
