package com.y700.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** 平板端内置精简键盘：按键通过 FIFO 注入文本/按键到虚拟屏，不依赖系统 IME。 */
public class KbdView extends View {
    public interface Listener {
        void onHide();
    }

    static class Key {
        static final int TYPE_CHAR = 0, TYPE_BACKSPACE = 1, TYPE_ENTER = 2,
                TYPE_SHIFT = 3, TYPE_SYM = 4, TYPE_HIDE = 5, TYPE_SPACE = 6;
        String label;
        String out;   // 字符输出
        int code;     // 特殊键码
        int type;     // 见 TYPE_*
        float weight = 1f;
        RectF rect = new RectF();
    }

    Listener listener;
    boolean shift = false;
    boolean sym = false;
    final List<Key> keys = new ArrayList<>();
    float d;
    float pad, toolbarH, gap;
    String pressedId = null;
    String spaceLabel = "空格";

    public KbdView(Context c) {
        super(c);
        d = getResources().getDisplayMetrics().density;
        setBackground(null);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    void buildKeys() {
        keys.clear();
        float w = getWidth();
        if (w <= 0) return;
        d = getResources().getDisplayMetrics().density;
        pad = 14 * d;
        gap = 7 * d;
        toolbarH = 42 * d;
        float h = getHeight();
        float rowsTop = toolbarH;
        float rowH = (h - rowsTop - pad - gap * 3) / 4f;
        float usableW = w - pad * 2;

        if (!sym) {
            addCharRow("qwertyuiop".split(""), rowsTop, rowH, usableW, pad, 0);
            addCharRow("asdfghjkl".split(""), rowsTop + (rowH + gap), rowH, usableW, pad, 0);
            List<Key> r3 = new ArrayList<>();
            r3.add(special("⇧", Key.TYPE_SHIFT, 1.5f));
            for (String ch : "zxcvbnm".split("")) r3.add(chr(ch, 1f));
            r3.add(special("⌫", Key.TYPE_BACKSPACE, 1.5f));
            addRow(r3, rowsTop + (rowH + gap) * 2, rowH, usableW, pad);
            List<Key> r4 = new ArrayList<>();
            r4.add(special("123", Key.TYPE_SYM, 1.4f));
            r4.add(chr(",", 1f));
            Key sp = special(spaceLabel, Key.TYPE_SPACE, 4.2f);
            r4.add(sp);
            r4.add(chr(".", 1f));
            r4.add(special("↵", Key.TYPE_ENTER, 1.6f));
            addRow(r4, rowsTop + (rowH + gap) * 3, rowH, usableW, pad);
        } else {
            addCharRow("1234567890".split(""), rowsTop, rowH, usableW, pad, 0);
            addCharRow(new String[]{"-", "_", "=", "+", "/", "\\", ":", ";", "(", ")"},
                    rowsTop + (rowH + gap), rowH, usableW, pad, 0);
            List<Key> r3 = new ArrayList<>();
            r3.add(special("⇧", Key.TYPE_SHIFT, 1.4f));
            for (String ch : new String[]{"@", ".", ",", "?", "!", "'", "\"", "#"}) r3.add(chr(ch, 1f));
            r3.add(special("⌫", Key.TYPE_BACKSPACE, 1.4f));
            addRow(r3, rowsTop + (rowH + gap) * 2, rowH, usableW, pad);
            List<Key> r4 = new ArrayList<>();
            r4.add(special("ABC", Key.TYPE_SYM, 1.5f));
            r4.add(chr("%", 1f));
            r4.add(chr("$", 1f));
            r4.add(special(spaceLabel, Key.TYPE_SPACE, 4f));
            r4.add(chr("&", 1f));
            r4.add(special("↵", Key.TYPE_ENTER, 1.5f));
            addRow(r4, rowsTop + (rowH + gap) * 3, rowH, usableW, pad);
        }
    }

    Key chr(String ch, float weight) {
        Key k = new Key();
        k.label = shift && !sym && ch.length() == 1 && Character.isLetter(ch.charAt(0))
                ? ch.toUpperCase() : ch;
        k.out = ch;
        k.type = Key.TYPE_CHAR;
        k.weight = weight;
        return k;
    }

    Key special(String label, int type, float weight) {
        Key k = new Key();
        k.label = label;
        k.type = type;
        k.weight = weight;
        return k;
    }

    void addCharRow(String[] chars, float top, float rowH, float usableW, float left, int dummy) {
        List<Key> row = new ArrayList<>();
        for (String ch : chars) row.add(chr(ch, 1f));
        addRow(row, top, rowH, usableW, left, chars.length == 9 ? 0.5f : 0f);
    }

    void addRow(List<Key> row, float top, float rowH, float usableW, float left) {
        addRow(row, top, rowH, usableW, left, 0f);
    }

    void addRow(List<Key> row, float top, float rowH, float usableW, float left, float sideInset) {
        float totalW = usableW - sideInset * 2 * d;
        float totalWeight = 0;
        for (Key k : row) totalWeight += k.weight;
        float x = left + sideInset * d;
        for (Key k : row) {
            float kw = totalW * k.weight / totalWeight;
            k.rect.set(x, top, x + kw - gap * 0.15f, top + rowH);
            x += kw;
            keys.add(k);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        buildKeys();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        d = getResources().getDisplayMetrics().density;
        if (keys.isEmpty()) buildKeys();
        float w = getWidth(), h = getHeight();
        Paint bg = U.fill(0xF5161D25);
        canvas.drawRoundRect(new RectF(0, -20 * d, w, h), 18 * d, 18 * d, bg);
        canvas.drawLine(0, 0, w, 0, U.stroke(0xFF2E3946, Math.max(1, d)));

        // 工具栏
        canvas.drawText("键盘 · 输入到外接画面", pad, toolbarH * 0.66f, U.text(13 * d, U.DIM, U.SANS));
        String hint = shift ? "⇧ 大写" : (sym ? "符号" : "字母");
        canvas.drawText(hint, w - pad - 86 * d, toolbarH * 0.66f, U.text(11 * d, U.LIME, U.MED));
        RectF hideR = new RectF(w - pad - 64 * d, 7 * d, w - pad, toolbarH - 6 * d);
        U.rr(canvas, hideR.left, hideR.top, hideR.width(), hideR.height(), 10 * d, U.fill(0x1FFFFFFF));
        U.rr(canvas, hideR.left, hideR.top, hideR.width(), hideR.height(), 10 * d, U.stroke(U.LINE2, Math.max(1, d)));
        TextPaint ht = U.text(12 * d, 0xFFD7E1EC, U.MED);
        ht.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("收起", hideR.centerX(), hideR.centerY() + 4.5f * d, ht);
        ht.setTextAlign(Paint.Align.LEFT);

        for (Key k : keys) {
            boolean press = k.label.equals(pressedId);
            boolean active = (k.type == Key.TYPE_SHIFT && shift) || (k.type == Key.TYPE_SYM && sym);
            int bgc = press ? 0xFFC9F43F : (active ? 0x33C9F43F : 0xFF202A35);
            U.rr(canvas, k.rect.left, k.rect.top, k.rect.width(), k.rect.height(), 9 * d,
                    U.fill(bgc));
            if (press) {
                // 按键按下态
            } else {
                U.rr(canvas, k.rect.left, k.rect.top, k.rect.width(), k.rect.height(), 9 * d,
                        U.stroke(active ? 0x80C9F43F : 0xFF2E3A48, Math.max(1, d * 0.8f)));
            }
            TextPaint tp = U.text(k.label.length() > 1 ? 14 * d : 21 * d,
                    press ? U.LIME_INK : (active ? U.LIME : U.TEXT),
                    k.label.length() > 1 ? U.MED : U.SANS);
            tp.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(k.label, k.rect.centerX(), k.rect.centerY() + tp.getTextSize() * 0.34f, tp);
            tp.setTextAlign(Paint.Align.LEFT);
        }
    }

    Key findKey(float x, float y) {
        for (Key k : keys) if (k.rect.contains(x, y)) return k;
        return null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            if (ev.getY() < toolbarH && ev.getX() > getWidth() - pad - 64 * d) {
                pressedId = "__hide__";
                invalidate();
                return true;
            }
            Key k = findKey(ev.getX(), ev.getY());
            pressedId = k == null ? null : k.label;
            invalidate();
            return true;
        }
        if (act == MotionEvent.ACTION_UP) {
            String pid = pressedId;
            pressedId = null;
            invalidate();
            if ("__hide__".equals(pid)) {
                if (listener != null) listener.onHide();
                return true;
            }
            Key k = findKey(ev.getX(), ev.getY());
            if (k != null && k.label.equals(pid)) {
                onKey(k);
            }
            return true;
        }
        if (act == MotionEvent.ACTION_CANCEL) {
            pressedId = null;
            invalidate();
        }
        return true;
    }

    void onKey(Key k) {
        switch (k.type) {
            case Key.TYPE_CHAR:
                Bridge.send("txt " + Base64.encodeToString(k.out.getBytes(), Base64.NO_WRAP));
                break;
            case Key.TYPE_SPACE:
                Bridge.send("txt " + Base64.encodeToString(" ".getBytes(), Base64.NO_WRAP));
                break;
            case Key.TYPE_BACKSPACE:
                Bridge.send("key 67");
                break;
            case Key.TYPE_ENTER:
                Bridge.send("key 66");
                break;
            case Key.TYPE_SHIFT:
                shift = !shift;
                buildKeys();
                invalidate();
                break;
            case Key.TYPE_SYM:
                sym = !sym;
                buildKeys();
                invalidate();
                break;
            default:
                break;
        }
    }
}
