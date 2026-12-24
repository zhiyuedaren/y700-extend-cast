package com.y700.probe;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 直出控制台的「选应用投到显示器」覆盖层（挂在 castRoot 上，打开时盖住预览和控制台）。
 * 设计画布 1600×1002（与 CastChrome 一致）；只负责展示本机 Launcher 应用与点击回调。
 */
public class ExtAppPanel extends View {
    public interface Listener {
        void onPick(String pkg, String cls, String label);
        void onClose();
    }

    static final class Item {
        String pkg, cls, label;
        Bitmap icon;
    }

    private final PackageManager pm;
    private Listener listener;
    private final List<Item> items = new ArrayList<>();
    private boolean loading = false;

    private float s = 1f, offX = 0f, offY = 0f;
    private float scrollY = 0f, maxScroll = 0f;
    private float downX = 0f, downY = 0f, startScroll = 0f;
    private boolean dragging = false, downInPanel = false;
    private int pressedIdx = -1;
    private String subtitle = "";

    private static final float DW = 1600f, DH = 1002f;
    private static final int COLS = 5;
    private static final float GRID_L = 44f, GRID_T = 156f, GRID_W = 1512f, GRID_H = 796f;
    private static final float CELL_W = GRID_W / COLS, CELL_H = 232f;
    private final android.graphics.RectF rClose = new android.graphics.RectF(1396f, 42f, 1556f, 110f);

    public ExtAppPanel(Context c) {
        super(c);
        pm = c.getPackageManager();
        setClickable(true);
    }

    public void setListener(Listener l) { this.listener = l; }

    public void setSubtitle(String s) { this.subtitle = s == null ? "" : s; }

    public void open() {
        setVisibility(VISIBLE);
        invalidate();
        if (items.isEmpty() && !loading) loadAppsAsync();
    }

    private void loadAppsAsync() {
        loading = true;
        new Thread(() -> {
            try {
                Intent it = new Intent(Intent.ACTION_MAIN);
                it.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> res = pm.queryIntentActivities(it, 0);
                List<Item> tmp = new ArrayList<>();
                Collator coll = Collator.getInstance(Locale.CHINESE);
                if (res != null) {
                    for (ResolveInfo ri : res) {
                        if (ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                        String pkg = ri.activityInfo.packageName;
                        if ("com.y700.probe".equals(pkg)) continue; // 不把自己投到自己身上
                        String cls = ri.activityInfo.name;
                        CharSequence cs = ri.loadLabel(pm);
                        String label = cs != null ? cs.toString() : pkg;
                        Item item = new Item();
                        item.pkg = pkg; item.cls = cls; item.label = label;
                        item.icon = loadScaledIcon(pkg);
                        tmp.add(item);
                    }
                    Collections.sort(tmp, (a, b) -> coll.compare(a.label, b.label));
                }
                post(() -> {
                    items.clear();
                    items.addAll(tmp);
                    scrollY = 0f;
                    loading = false;
                    invalidate();
                });
            } catch (Throwable t) {
                post(() -> { loading = false; invalidate(); });
            }
        }, "ext-app-load").start();
    }

    private Bitmap loadScaledIcon(String pkg) {
        try {
            Drawable d = pm.getApplicationIcon(pkg);
            Bitmap bmp = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            d.setBounds(0, 0, 120, 120);
            d.draw(c);
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    private void fit() {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        s = Math.min(w / DW, h / DH);
        offX = (w - DW * s) * 0.5f;
        offY = (h - DH * s) * 0.5f;
    }

    @Override
    protected void onDraw(Canvas c) {
        fit();
        c.drawColor(Color.BLACK);
        c.save();
        c.translate(offX, offY);
        c.scale(s, s);

        // 背景与标题栏
        c.drawRect(0, 0, DW, DH, U.fill(0xFA0A0F0E));
        c.drawRect(0, 0, DW, 134f, U.fill(0xFF111A17));
        c.drawLine(0, 134f, DW, 134f, U.stroke(0x334ADEA8, 1.5f));

        android.graphics.Paint tp = U.text(36f, U.TEXT, U.BOLD);
        c.drawText("选择应用投放到显示器", 44f, 82f, tp);
        android.graphics.Paint sp = U.text(20f, U.DIM, U.SANS);
        c.drawText(subtitle.isEmpty() ? "点图标即全屏投放（关旧开新）" : subtitle + "  ·  点图标即投放（关旧开新）", 44f, 118f, sp);

        // 关闭按钮
        U.rr(c, rClose.left, rClose.top, rClose.width(), rClose.height(), 18f, U.fill(0x264ADEA8));
        U.rr(c, rClose.left, rClose.top, rClose.width(), rClose.height(), 18f, U.stroke(0x804ADEA8, 1.5f));
        android.graphics.Paint cp = U.text(24f, 0xFF8CEBC7, U.BOLD);
        cp.setTextAlign(android.graphics.Paint.Align.CENTER);
        c.drawText("返回", rClose.centerX(), rClose.centerY() + 9f, cp);
        cp.setTextAlign(android.graphics.Paint.Align.LEFT);

        if (loading || items.isEmpty()) {
            android.graphics.Paint lp = U.text(28f, U.DIM, U.SANS);
            c.drawText(loading ? "正在加载应用…" : "未找到可启动的应用", DW / 2f - 140f, DH / 2f, lp);
        } else {
            c.save();
            c.clipRect(GRID_L - 10f, GRID_T - 6f, GRID_L + GRID_W + 10f, GRID_T + GRID_H);
            int rows = (items.size() + COLS - 1) / COLS;
            maxScroll = Math.max(0f, rows * CELL_H - GRID_H + 24f);
            scrollY = Math.max(0f, Math.min(maxScroll, scrollY));

            for (int i = 0; i < items.size(); i++) {
                int col = i % COLS, row = i / COLS;
                float x = GRID_L + col * CELL_W, y = GRID_T + row * CELL_H - scrollY;
                if (y + CELL_H < GRID_T || y > GRID_T + GRID_H) continue;
                Item it = items.get(i);
                boolean press = pressedIdx == i && !dragging;
                U.card(c, x + 10f, y + 8f, CELL_W - 20f, CELL_H - 20f, 24f,
                        press ? 0xFF1E352C : 0xFF14201C, press ? 0xFF162820 : 0xFF0F1815);
                if (press) {
                    U.rr(c, x + 10f, y + 8f, CELL_W - 20f, CELL_H - 20f, 24f, U.stroke(0x994ADEA8, 2f));
                }
                float cx = x + CELL_W / 2f;
                if (it.icon != null) {
                    android.graphics.RectF dst = new android.graphics.RectF(cx - 56f, y + 24f, cx + 56f, y + 136f);
                    c.drawBitmap(it.icon, null, dst, null);
                }
                android.text.TextPaint lp = U.text(23f, U.TEXT, U.MED);
                lp.setTextAlign(android.graphics.Paint.Align.CENTER);
                String label = TextUtils.ellipsize(it.label, lp, CELL_W - 42f, TextUtils.TruncateAt.END).toString();
                c.drawText(label, cx, y + 178f, lp);
                lp.setTextAlign(android.graphics.Paint.Align.LEFT);
            }
            c.restore();

            // 底部页码/提示
            android.graphics.Paint bp = U.text(18f, U.DIM, U.SANS);
            String tip = items.size() + " 个应用  ·  上下滑动查看更多";
            bp.setTextAlign(android.graphics.Paint.Align.CENTER);
            c.drawText(tip, DW / 2f, 986f, bp);
            bp.setTextAlign(android.graphics.Paint.Align.LEFT);
        }
        c.restore();
        super.onDraw(c);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        fit();
        float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            downX = x; downY = y; startScroll = scrollY;
            dragging = false; pressedIdx = -1; downInPanel = true;
            return true;
        }
        if (!downInPanel) return false;
        if (act == MotionEvent.ACTION_MOVE) {
            float dy = y - downY, dx = x - downX;
            if (!dragging && Math.hypot(dx, dy) > 24f) {
                dragging = true;
                pressedIdx = -1;
            }
            if (dragging) {
                scrollY = Math.max(0f, Math.min(maxScroll, startScroll - dy));
                invalidate();
            }
            return true;
        }
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            downInPanel = false;
            pressedIdx = -1;
            invalidate();
            if (act == MotionEvent.ACTION_CANCEL || dragging) return true;
            if (rClose.contains(x, y)) {
                if (listener != null) listener.onClose();
                return true;
            }
            if (y >= GRID_T && y <= GRID_T + GRID_H) {
                float gy = y + scrollY - GRID_T;
                int col = (int) ((x - GRID_L) / CELL_W), row = (int) (gy / CELL_H);
                int idx = row * COLS + col;
                if (col >= 0 && col < COLS && row >= 0 && idx >= 0 && idx < items.size()) {
                    Item it = items.get(idx);
                    if (listener != null) listener.onPick(it.pkg, it.cls, it.label);
                }
            }
            return true;
        }
        return true;
    }
}
