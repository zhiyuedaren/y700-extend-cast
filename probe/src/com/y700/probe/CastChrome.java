package com.y700.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

/** 投送中的顶部状态条 + 底部控制条（透明覆盖层）。 */
public class CastChrome extends View {
    public interface Listener {
        void onBack();
        void onHome();
        void onRecents();
        void onKeyboard();
        void onApps();
        void onToggleInput();
        void onDisconnect();
    }

    Listener listener;
    boolean keyboardOn;
    boolean trackpad;
    String info = "";
    String chipText = "平板主屏未改动";

    float s = 1f, offX = 0, offY = 0;
    final float[] bar = new float[4];
    final float[] btn = new float[7];
    final float[] row = new float[4]; // left, top, w, h
    int pressed = -1;
    final String[] labels = {"返回", "主页", "多任务", "键盘", "应用", "直接触控", "断开"};
    final RectF tmp = new RectF();

    public CastChrome(Context c) {
        super(c);
        setClickable(false);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setState(boolean keyboardOn, boolean trackpad, String info, String chipText) {
        boolean changed = this.keyboardOn != keyboardOn || this.trackpad != trackpad
                || !eq(this.info, info) || !eq(this.chipText, chipText);
        this.keyboardOn = keyboardOn;
        this.trackpad = trackpad;
        if (info != null) this.info = info;
        if (chipText != null) this.chipText = chipText;
        // 状态没变就不重绘：控制条是全屏透明层，每次重绘都要让合成器重新混合整屏
        if (changed) invalidate();
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fit();
    }

    void fit() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        s = Math.min(w / 1080f, h / 675f);
        offX = (w - 1080f * s) / 2f;
        offY = (h - 675f * s) / 2f;
    }

    void layoutBar() {
        float btnW = 60, btnH = 42, gap = 2, divW = 12, pad = 9;
        float total = 7 * btnW + 6 * gap + divW + pad * 2;
        float bx = (1080 - total) / 2f;
        float by = 675 - 8 - 52;
        bar[0] = bx; bar[1] = by; bar[2] = total; bar[3] = 52;
        float cx = bx + pad;
        for (int i = 0; i < 7; i++) {
            btn[i] = cx;
            cx += btnW + gap;
            if (i == 5) cx += divW;
        }
        row[0] = bx + pad; row[1] = by + 5; row[2] = btnW; row[3] = btnH;
    }

    /** 控制条上沿在屏幕像素坐标中的位置（供预览区避开，避免遮挡投送窗口）。 */
    public int barTopPx() {
        fit();
        layoutBar();
        return Math.round(offY + bar[1] * s);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        fit();
        layoutBar();
        canvas.save();
        canvas.translate(offX, offY);
        canvas.scale(s, s);

        // 顶部状态
        Paint dot = U.fill(U.LIME);
        dot.setShadowLayer(8, 0, 0, 0xB0C9F43F);
        canvas.drawCircle(24 + 3.5f, 18 + 15, 3.5f, dot);
        canvas.drawText("扩展投送中", 36, 18 + 19, U.text(12f, 0xFFD7E1EC, U.MED));
        TextPaint inf = U.text(11f, U.DIM, U.SANS);
        float titleW = U.text(12f, 0xFFD7E1EC, U.MED).measureText("扩展投送中");
        canvas.drawText(info, 36 + titleW + 10, 18 + 19, inf);
        String chip = chipText;
        float cw = U.chipWidth(chip);
        U.chip(canvas, 1080 - 24 - cw, 18 + 2, chip, 0xFFB9E83A, 0x1AC9F43F, 0x40C9F43F);

        // 底部控制条
        U.rr(canvas, bar[0], bar[1], bar[2], bar[3], 18, U.fill(0xF7161D25));
        U.rr(canvas, bar[0], bar[1], bar[2], bar[3], 18, U.stroke(0xFF2C3846, 1f));

        for (int i = 0; i < 7; i++) {
            float x = btn[i], y = bar[1] + 5, w = 60, h = 42;
            boolean on = (i == 3 && keyboardOn) || (i == 5 && trackpad);
            int fg = i == 6 ? 0xFFFF8A80 : (on ? U.LIME : 0xFFC4CFDB);
            if (on || i == pressed) {
                U.rr(canvas, x, y, w, h, 12, U.fill(i == pressed && !on ? 0x14FFFFFF : 0x21C9F43F));
            }
            float cx = x + w / 2f, iy = y + 16;
            switch (i) {
                case 0: U.iconBack(canvas, cx, iy, 18, fg); break;
                case 1: U.iconHome(canvas, cx, iy, 18, fg); break;
                case 2: U.iconRecents(canvas, cx, iy, 18, fg); break;
                case 3: U.iconKeyboard(canvas, cx, iy, 18, fg); break;
                case 4: U.iconApps(canvas, cx, iy, 18, fg); break;
                case 5: U.iconTouch(canvas, cx, iy, 18, fg); break;
                default: U.iconPower(canvas, cx, iy, 18, fg); break;
            }
            String label = i == 5 ? (trackpad ? "触控板" : "直接触控") : labels[i];
            TextPaint lt = U.text(10f, i == 6 ? 0xFFFF8A80 : (on ? U.LIME : U.DIM), U.SANS);
            lt.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(label, cx, y + 37, lt);
            lt.setTextAlign(Paint.Align.LEFT);
            if (i == 5) canvas.drawLine(x + 60 + 5, bar[1] + 12, x + 60 + 5, bar[1] + 40, U.stroke(0xFF2E3A48, 1f));
        }

        canvas.restore();
    }

    int hit(float x, float y) {
        if (y < bar[1] || y > bar[1] + bar[3]) return -1;
        for (int i = 0; i < 7; i++) {
            if (x >= btn[i] && x <= btn[i] + 60) return i;
        }
        return -1;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            int h = hit(x, y);
            if (h < 0) return false;
            pressed = h;
            invalidate();
            return true;
        }
        if (act == MotionEvent.ACTION_UP) {
            int h = hit(x, y);
            int p = pressed;
            pressed = -1;
            invalidate();
            if (h >= 0 && h == p && listener != null) {
                switch (h) {
                    case 0: listener.onBack(); break;
                    case 1: listener.onHome(); break;
                    case 2: listener.onRecents(); break;
                    case 3: listener.onKeyboard(); break;
                    case 4: listener.onApps(); break;
                    case 5: listener.onToggleInput(); break;
                    case 6: listener.onDisconnect(); break;
                }
            }
            return true;
        }
        if (act == MotionEvent.ACTION_CANCEL) {
            pressed = -1;
            invalidate();
            return true;
        }
        return true;
    }
}
