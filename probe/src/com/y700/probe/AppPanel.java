package com.y700.probe;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/** 应用面板 / 最近任务（覆盖在投送画面上的全屏面板）。 */
public class AppPanel extends View {
    public static class AppItem {
        public String label, pkg, cls;
        public Drawable icon;
        public String key() { return pkg + "/" + cls; }
    }

    public interface Listener {
        void onLaunch(AppItem item);
        void onClose();
        void onPinChanged(String label, boolean pinned);
    }

    Listener listener;
    int tab = 0; // 0 全部应用, 1 最近任务
    float scrollY = 0;      // 网格滚动偏移（设计坐标）
    float gridTop, gridH, ch, cw, gridLeft, contentH, maxScroll;
    static final int COLS = 5, ROWS = 3, PER_PAGE = COLS * ROWS;
    final List<AppItem> all = new ArrayList<>();
    final List<AppItem> shown = new ArrayList<>();
    final List<AppItem> recentsCache = new ArrayList<>();
    boolean recentsLoaded = false;
    boolean loaded = false;
    float s = 1f, offX = 0, offY = 0;
    final RectF panel = new RectF(60, 32, 1020, 643);
    final RectF rTab0 = new RectF(), rTab1 = new RectF(), rClose = new RectF(),
            rPrev = new RectF(), rNext = new RectF();
    final List<RectF> itemRects = new ArrayList<>();
    final Handler h = new Handler(Looper.getMainLooper());
    static final float SLOP = 26f;
    static final int ACT_CLOSE = 1, ACT_TAB0 = 2, ACT_TAB1 = 3,
            ACT_PREV = 4, ACT_NEXT = 5, ACT_ITEM = 6;
    int pending = 0, pendingIdx = -1;
    float downX, downY, startScroll;
    boolean moved, longPressed, inGrid;
    // 无缝滚动：采样手指速度（设计坐标/秒），抬手后惯性减速，不再跳回整页
    final float[] vyHist = new float[8];
    final long[] vtHist = new long[8];
    int vn = 0;
    float flingVel = 0;
    long flingLastT = 0;
    // 固定状态缓存：滚动时每帧每应用解析 SharedPreferences 是卡顿来源之一
    final HashSet<String> pinnedKeys = new HashSet<>();

    public AppPanel(Context c) {
        super(c);
        setBackground(null);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void open(int tab) {
        this.tab = tab;
        this.scrollY = 0;
        stopFling();
        refreshPinned();
        setVisibility(VISIBLE);
        if (!loaded) loadAsync();
        else refreshShown();
        invalidate();
    }

    /** 投送开始时就后台预热应用列表，第一次点"应用"不用等图标加载。 */
    public void prepare() {
        if (!loaded) loadAsync();
        if (!recentsLoaded) loadRecentsAsync();
    }

    /** 最近任务图标加载很慢（每个 getActivityIcon 都要解码），放到后台预热。 */
    void loadRecentsAsync() {
        final Context ctx = getContext().getApplicationContext();
        new Thread(() -> {
            List<AppItem> list = new ArrayList<>();
            final List<Recents.Item> all = Recents.list(ctx);
            final List<Recents.Item> kept = new ArrayList<>();
            try {
                PackageManager pm = ctx.getPackageManager();
                for (Recents.Item r : all) {
                    if (!isInstalled(pm, r.pkg)) continue;   // 已卸载的应用不再显示
                    AppItem a = new AppItem();
                    a.pkg = r.pkg;
                    a.cls = r.cls;
                    a.label = r.label;
                    try {
                        a.icon = pm.getActivityIcon(new android.content.ComponentName(r.pkg, r.cls));
                    } catch (Throwable t) {
                        a.icon = null;
                    }
                    list.add(a);
                    kept.add(r);
                }
            } catch (Throwable ignored) {
            }
            h.post(() -> {
                if (kept.size() != all.size()) Recents.save(ctx, kept);   // 清掉已卸载条目，避免越积越多
                recentsCache.clear();
                recentsCache.addAll(list);
                recentsLoaded = true;
                if (tab == 1) {
                    refreshShown();
                    invalidate();
                }
            });
        }, "load-recents").start();
    }

    static boolean isInstalled(PackageManager pm, String pkg) {
        try {
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    void loadAsync() {
        final Context ctx = getContext().getApplicationContext();
        new Thread(() -> {
            List<AppItem> list = new ArrayList<>();
            try {
                PackageManager pm = ctx.getPackageManager();
                Intent it = new Intent(Intent.ACTION_MAIN, null);
                it.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> ris = pm.queryIntentActivities(it, 0);
                for (ResolveInfo ri : ris) {
                    try {
                        String pkg = ri.activityInfo.packageName;
                        if (pkg.equals(ctx.getPackageName())) continue;
                        AppItem a = new AppItem();
                        a.pkg = pkg;
                        a.cls = ri.activityInfo.name;
                        a.label = String.valueOf(ri.loadLabel(pm));
                        a.icon = ri.loadIcon(pm);
                        list.add(a);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            Collections.sort(list, new Comparator<AppItem>() {
                @Override
                public int compare(AppItem a, AppItem b) {
                    return a.label.compareToIgnoreCase(b.label);
                }
            });
            h.post(() -> {
                all.clear();
                all.addAll(list);
                loaded = true;
                refreshShown();
                invalidate();
            });
        }, "load-apps").start();
    }

    void refreshShown() {
        shown.clear();
        if (tab == 0) {
            shown.addAll(all);
        } else if (recentsLoaded) {
            shown.addAll(recentsCache);
        } else {
            Context ctx = getContext();
            PackageManager pm = ctx.getPackageManager();
            for (Recents.Item r : Recents.list(ctx)) {
                if (!isInstalled(pm, r.pkg)) continue;   // 已卸载的应用不再显示
                AppItem a = new AppItem();
                a.pkg = r.pkg;
                a.cls = r.cls;
                a.label = r.label;
                try {
                    a.icon = pm.getActivityIcon(new android.content.ComponentName(r.pkg, r.cls));
                } catch (Throwable t) {
                    a.icon = null;
                }
                shown.add(a);
            }
        }
        int pages = pages();
        if (pages > 0 && scrollY > maxScroll) scrollY = maxScroll;
    }

    int pages() {
        return Math.max(1, (shown.size() + COLS - 1) / COLS);
    }

    void fit() {
        int w = getWidth(), hh = getHeight();
        if (w <= 0 || hh <= 0) return;
        s = Math.min(w / 1080f, hh / 675f);
        offX = (w - 1080f * s) / 2f;
        offY = (hh - 675f * s) / 2f;
    }

    @Override
    protected void onSizeChanged(int w, int hh, int oldw, int oldh) {
        super.onSizeChanged(w, hh, oldw, oldh);
        fit();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        fit();
        canvas.save();
        canvas.translate(offX, offY);
        canvas.scale(s, s);

        canvas.drawRect(0, 0, 1080, 675, U.fill(0xB8050B09));
        U.card(canvas, panel.left, panel.top, panel.width(), panel.height(), 22, 0xFF1A2622, 0xFF111A17);
        U.rr(canvas, panel.left, panel.top, panel.width(), panel.height(), 22, U.stroke(U.LINE2, 1.2f));

        // 标题 + tabs
        canvas.drawText("应用", panel.left + 28, panel.top + 44, U.text(21f, U.TEXT, U.BOLD));
        rTab0.set(panel.left + 110, panel.top + 20, panel.left + 230, panel.top + 54);
        rTab1.set(panel.left + 240, panel.top + 20, panel.left + 360, panel.top + 54);
        drawTab(canvas, rTab0, "全部应用", tab == 0);
        drawTab(canvas, rTab1, "最近任务", tab == 1);

        // 关闭按钮
        rClose.set(panel.right - 66, panel.top + 14, panel.right - 18, panel.top + 62);
        U.rr(canvas, rClose.left, rClose.top, rClose.width(), rClose.height(), 14, U.fill(0x14FFFFFF));
        U.rr(canvas, rClose.left, rClose.top, rClose.width(), rClose.height(), 14, U.stroke(U.LINE2, 1f));
        Paint xp = U.stroke(0xFFD2DED8, 2f);
        xp.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(rClose.centerX() - 7, rClose.centerY() - 7, rClose.centerX() + 7, rClose.centerY() + 7, xp);
        canvas.drawLine(rClose.centerX() + 7, rClose.centerY() - 7, rClose.centerX() - 7, rClose.centerY() + 7, xp);

        canvas.drawLine(panel.left + 28, panel.top + 76, panel.right - 28, panel.top + 76, U.stroke(0x14FFFFFF, 1f));

        // 网格（可上下滑动）
        itemRects.clear();
        if (!loaded) {
            canvas.drawText("正在加载应用…", panel.centerX(), panel.centerY(), U.text(15f, U.DIM, U.SANS));
            canvas.restore();
            return;
        }
        if (shown.isEmpty()) {
            String msg = tab == 1 ? "暂无最近任务" : "没有可启动的应用";
            cameraCenter(canvas, msg, panel.centerX(), panel.centerY(), 15f, U.DIM);
            canvas.restore();
            return;
        }
        gridLeft = panel.left + 28;
        gridTop = panel.top + 96;
        float gridW = panel.width() - 56;
        gridH = panel.height() - 96 - 70;
        cw = gridW / COLS;
        ch = gridH / ROWS;
        int rows = (shown.size() + COLS - 1) / COLS;
        contentH = rows * ch;
        maxScroll = Math.max(0, contentH - gridH);
        if (scrollY > maxScroll) scrollY = maxScroll;
        if (scrollY < 0) scrollY = 0;

        canvas.save();
        canvas.clipRect(gridLeft, gridTop, gridLeft + gridW, gridTop + gridH);
        canvas.translate(0, -scrollY);
        for (int i = 0; i < shown.size(); i++) {
            AppItem a = shown.get(i);
            int col = i % COLS, row = i / COLS;
            float cx = gridLeft + col * cw + cw / 2f;
            float cy = gridTop + row * ch + ch * 0.38f;
            RectF ir = new RectF(cx - cw * 0.42f, gridTop + row * ch + 8,
                    cx + cw * 0.42f, gridTop + (row + 1) * ch - 8);
            itemRects.add(ir);
            float iconSz = Math.min(60, ch * 0.42f);
            if (a.icon != null) {
                try {
                    Drawable d = a.icon;
                    d.setBounds((int) (cx - iconSz / 2f), (int) (cy - iconSz / 2f), (int) (cx + iconSz / 2f), (int) (cy + iconSz / 2f));
                    d.draw(canvas);
                } catch (Throwable t) {
                    U.rr(canvas, cx - iconSz / 2, cy - iconSz / 2, iconSz, iconSz, 14, U.fill(U.CARD2));
                }
            } else {
                U.rr(canvas, cx - iconSz / 2, cy - iconSz / 2, iconSz, iconSz, 14, U.fill(U.CARD2));
                TextPaint it = U.text(18f, U.LIME, U.BOLD);
                it.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(a.label.isEmpty() ? "?" : a.label.substring(0, 1), cx, cy + 6, it);
                it.setTextAlign(Paint.Align.LEFT);
            }
            TextPaint lp = U.text(12f, 0xFFE3EEE8, U.SANS);
            lp.setTextAlign(Paint.Align.CENTER);
            String lbl = a.label;
            if (lp.measureText(lbl) > cw - 12) {
                while (lbl.length() > 1 && lp.measureText(lbl + "…") > cw - 12) lbl = lbl.substring(0, lbl.length() - 1);
                lbl = lbl + "…";
            }
            canvas.drawText(lbl, cx, cy + iconSz / 2f + 24, lp);
            lp.setTextAlign(Paint.Align.LEFT);
            // 已在首页固定的图标打个标记
            if (tab == 0 && pinnedKeys.contains(a.pkg + "/" + a.cls)) {
                Paint pk = U.fill(U.LIME);
                canvas.drawCircle(cx + cw * 0.30f, cy - iconSz * 0.42f, 7f, pk);
                TextPaint pt = U.text(10f, U.LIME_INK, U.BOLD);
                pt.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("★", cx + cw * 0.30f, cy - iconSz * 0.42f + 4f, pt);
                pt.setTextAlign(Paint.Align.LEFT);
            }
            // 最近任务：右上角 ✕ 角标，提示长按可移除/关闭
            if (tab == 1) {
                float bx = cx + cw * 0.30f, by = cy - iconSz * 0.42f;
                canvas.drawCircle(bx, by, 7f, U.fill(0x664ADEA8));
                TextPaint xt = U.text(10f, U.LIME_INK, U.BOLD);
                xt.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("✕", bx, by + 4f, xt);
                xt.setTextAlign(Paint.Align.LEFT);
            }
        }
        canvas.restore();

        // 滚动条 + 提示
        float fy = panel.bottom - 40;
        String hint = tab == 1
                ? "共 " + shown.size() + " 个 · 上下滑动查看更多 · 长按可移除"
                : "共 " + shown.size() + " 个 · 上下滑动查看更多 · 长按可固定到首页";
        cameraCenter(canvas, hint, panel.centerX(), fy + 4, 11f, U.DIM2);
        if (maxScroll > 1) {
            float trackX = panel.right - 18, trackTop = gridTop + 6, trackH = gridH - 12;
            float knobH = Math.max(28, trackH * gridH / contentH);
            float knobY = trackTop + (trackH - knobH) * (scrollY / maxScroll);
            U.rr(canvas, trackX - 2, trackTop, 4, trackH, 2, U.fill(0x14FFFFFF));
            U.rr(canvas, trackX - 3, knobY, 6, knobH, 3, U.fill(0x664ADEA8));
        }

        canvas.restore();
    }

    void cameraCenter(Canvas c, String text, float cx, float cy, float size, int color) {
        TextPaint p = U.text(size, color, U.SANS);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(text, cx, cy, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    void drawTab(Canvas c, RectF r, String label, boolean on) {
        U.rr(c, r.left, r.top, r.width(), r.height(), 17, U.fill(on ? 0x2E4ADEA8 : 0x0DFFFFFF));
        U.rr(c, r.left, r.top, r.width(), r.height(), 17, U.stroke(on ? 0x994ADEA8 : U.LINE, 1f));
        TextPaint p = U.text(13f, on ? U.LIME : U.DIM, on ? U.MED : U.SANS);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, r.centerX(), r.top + 22, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    void drawPager(Canvas c, RectF r, String label, boolean enabled) {
        U.rr(c, r.left, r.top, r.width(), r.height(), 11, U.fill(enabled ? 0x14FFFFFF : 0x08FFFFFF));
        U.rr(c, r.left, r.top, r.width(), r.height(), 11, U.stroke(enabled ? U.LINE2 : 0x14FFFFFF, 1f));
        TextPaint p = U.text(11.5f, enabled ? 0xFFE3EEE8 : U.DIM2, U.MED);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, r.centerX(), r.centerY() + 4, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        // 抬手才生效；拖动是上下滑动；长按图标可固定/取消固定到首页
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
            downX = x;
            downY = y;
            startScroll = scrollY;
            stopFling();   // 再次按下立即打断惯性，手指接管
            vn = 0;
            moved = false;
            longPressed = false;
            pending = 0;
            pendingIdx = -1;
            if (!panel.contains(x, y)) {
                pending = ACT_CLOSE;
            } else if (rClose.contains(x, y)) {
                pending = ACT_CLOSE;
            } else if (rTab0.contains(x, y)) {
                pending = ACT_TAB0;
            } else if (rTab1.contains(x, y)) {
                pending = ACT_TAB1;
            } else {
                inGrid = (y >= gridTop && y <= gridTop + gridH);
                int idx = indexAt(x, y);
                if (idx >= 0) {
                    pending = ACT_ITEM;
                    pendingIdx = idx;
                }
            }
            h.removeCallbacks(longPressTask);
            h.postDelayed(longPressTask, 550);
            android.util.Log.i("Y700Panel", "DOWN x=" + x + " y=" + y + " pending=" + pending
                    + " idx=" + pendingIdx + " grid=" + gridLeft + "," + gridTop + "," + cw + "," + ch);
            return true;
        }
        if (act == MotionEvent.ACTION_MOVE) {
            float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
            pushSample(y, ev.getEventTime());
            float dx = x - downX, dy = y - downY;
            if (Math.abs(dx) > SLOP || Math.abs(dy) > SLOP) {
                if (!moved) {
                    moved = true;
                    h.removeCallbacks(longPressTask);
                }
            }
            if (moved && inGrid) {
                // 网格内上下滑动
                float ny = startScroll - dy;
                if (ny < 0) ny = 0;
                if (ny > maxScroll) ny = maxScroll;
                if (ny != scrollY) {
                    scrollY = ny;
                    invalidate();
                }
            }
            return true;
        }
        if (act == MotionEvent.ACTION_UP) {
            h.removeCallbacks(longPressTask);
            float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
            android.util.Log.i("Y700Panel", "UP x=" + x + " y=" + y + " pending=" + pending
                    + " idx=" + pendingIdx + " moved=" + moved);
            int p = pending;
            int idx = pendingIdx;
            pending = 0;
            pendingIdx = -1;
            if (longPressed) return true;
            if (moved) {
                startFling(releaseVelocity(ev.getEventTime()));
                return true;
            }
            switch (p) {
                case ACT_CLOSE:
                    if (listener != null) listener.onClose();
                    return true;
                case ACT_TAB0:
                    tab = 0;
                    scrollY = 0;
                    refreshShown();
                    invalidate();
                    return true;
                case ACT_TAB1:
                    tab = 1;
                    scrollY = 0;
                    refreshShown();
                    invalidate();
                    return true;
                case ACT_ITEM:
                    if (idx >= 0 && idx < shown.size() && listener != null) {
                        listener.onLaunch(shown.get(idx));
                    }
                    return true;
                default:
                    return true;
            }
        }
        if (act == MotionEvent.ACTION_CANCEL) {
            android.util.Log.i("Y700Panel", "CANCEL pending=" + pending + " idx=" + pendingIdx);
            h.removeCallbacks(longPressTask);
            pending = 0;
            pendingIdx = -1;
            return true;
        }
        return true;
    }

    /** 缓存固定集合（key=pkg/cls）：开抽屉和切换固定后刷新，滚动时不再每帧解析。 */
    void refreshPinned() {
        pinnedKeys.clear();
        try {
            for (DeskPins.Item it : DeskPins.list(getContext())) pinnedKeys.add(it.pkg + "/" + it.cls);
        } catch (Throwable ignored) {
        }
    }

    /** 每个 MOVE 帧推一个速度采样（设计坐标+毫秒），供抬手时计算速度。 */
    void pushSample(float y, long t) {
        if (vn < vyHist.length) {
            vyHist[vn] = y;
            vtHist[vn] = t;
            vn++;
        } else {
            System.arraycopy(vyHist, 1, vyHist, 0, vyHist.length - 1);
            System.arraycopy(vtHist, 1, vtHist, 0, vtHist.length - 1);
            vyHist[vyHist.length - 1] = y;
            vtHist[vtHist.length - 1] = t;
        }
    }

    /** 抬手速度（设计坐标/秒）：取最近 120ms 内最早采样，比整段手势平均更接近真实手指速度。 */
    float releaseVelocity(long now) {
        if (vn < 2 || now - vtHist[vn - 1] > 120) return 0f;
        int i0 = 0;
        for (int i = vn - 1; i >= 0; i--) {
            if (now - vtHist[i] <= 120) i0 = i;
            else break;
        }
        float dt = (vtHist[vn - 1] - vtHist[i0]) / 1000f;
        if (dt <= 0.004f) return 0f;
        return (vyHist[vn - 1] - vyHist[i0]) / dt;   // 正=手指向下=内容向上滚
    }

    void stopFling() {
        h.removeCallbacks(flingTask);
        flingVel = 0f;
    }

    /** 抬手后惯性减速（无缝丝滑滚动），不再吸附跳回整页。 */
    void startFling(float v) {
        stopFling();
        if (v > 4500f) v = 4500f;
        if (v < -4500f) v = -4500f;
        if (Math.abs(v) < 50f) return;   // 慢放：停在手指离开的位置
        flingVel = v;
        flingLastT = SystemClock.uptimeMillis();
        h.postDelayed(flingTask, 16);
    }

    final Runnable flingTask = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.uptimeMillis();
            float dt = (now - flingLastT) / 1000f;
            flingLastT = now;
            if (dt <= 0f) dt = 0.016f;
            flingVel *= (float) Math.exp(-dt / 0.22f);   // 指数衰减≈摩擦
            float ny = scrollY - flingVel * dt;          // 手指向下(v>0) -> 偏移减小
            if (ny < 0f || ny > maxScroll) {             // 碰边即停，不回弹不吸附
                scrollY = ny < 0f ? 0f : maxScroll;
                invalidate();
                stopFling();
                return;
            }
            scrollY = ny;
            invalidate();
            if (Math.abs(flingVel) < 30f) {
                stopFling();
                return;
            }
            h.postDelayed(flingTask, 16);
        }
    };

    /** 命中测试：返回 shown 里的下标，-1 表示没命中。 */
    int indexAt(float x, float y) {
        // 先判断是否落在可见网格区（视图坐标），再换算成内容坐标找行
        if (y < gridTop || y > gridTop + gridH) return -1;
        if (x < gridLeft || x > gridLeft + cw * COLS) return -1;
        float cy = y + scrollY;                 // 内容坐标
        int col = (int) ((x - gridLeft) / cw);
        int row = (int) ((cy - gridTop) / ch);
        if (col < 0 || col >= COLS || row < 0) return -1;
        int idx = row * COLS + col;
        return idx < shown.size() ? idx : -1;
    }

    final Runnable longPressTask = new Runnable() {
        @Override
        public void run() {
            if (moved || pending != ACT_ITEM) return;
            int idx = pendingIdx;
            if (idx < 0 || idx >= shown.size()) return;
            longPressed = true;
            AppItem it = shown.get(idx);
            if (tab == 1) {
                // 最近任务：长按移除（卸载或不再需要的条目直接清掉），不再固定到首页
                Recents.remove(getContext(), it.pkg, it.cls);
                for (int i = recentsCache.size() - 1; i >= 0; i--) {
                    AppItem a = recentsCache.get(i);
                    if (a.pkg.equals(it.pkg) && a.cls.equals(it.cls)) recentsCache.remove(i);
                }
                refreshShown();
                invalidate();
                android.widget.Toast.makeText(getContext(), "已移除「" + it.label + "」", android.widget.Toast.LENGTH_SHORT).show();
            } else {
                boolean pinned = DeskPins.toggle(getContext(), it.pkg, it.cls, it.label);
                refreshPinned();
                invalidate();
                if (listener != null) listener.onPinChanged(it.label, pinned);
            }
        }
    };
}
