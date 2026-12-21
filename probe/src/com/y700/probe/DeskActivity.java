package com.y700.probe;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.text.TextPaint;
import android.text.format.DateFormat;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 虚拟屏上的 16:9 大屏桌面（运行于 VirtualDisplay 内），提供时钟与常用应用入口。
 */
public class DeskActivity extends Activity implements DeskPins.Listener {
    DeskView desk;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        Bridge.connect(getApplicationContext());
        VdGuard.attach(this);
        DeskPins.addListener(this);
        desk = new DeskView(this);
        setContentView(desk);
        desk.loadApps();
    }

    /** 抽屉里固定/取消固定后，首页立刻刷新。 */
    @Override
    public void onPinsChanged() {
        runOnUiThread(() -> {
            if (desk != null) desk.loadApps();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        VdGuard.check(this);
    }

    @Override
    protected void onDestroy() {
        DeskPins.removeListener(this);
        VdGuard.detach(this);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // 大屏桌面作为“主页”，返回键不退出
    }

    static class Tile {
        String label, pkg, cls;
        Drawable icon;
        RectF rect = new RectF();
        int style;
        boolean pinned;
    }

    static class DeskView extends View {
        final Context ctx;
        final List<Tile> tiles = new ArrayList<>();
        volatile boolean loaded = false;
        float scrollX = 0;       // 横向滚动偏移（设计坐标 px）
        float maxScrollX = 0;    // 当前最大横向偏移
        float contentW = 0;      // 图标行内容总宽
        float downScroll = 0;    // 按下时的滚动偏移
        float flingV = 0;        // 释放速度 px/s（惯性用）
        float prevMoveX = 0;
        long prevMoveT = 0;
        final Handler h = new Handler(Looper.getMainLooper());
        static final float SLOP = 26f;      // 设计坐标下的移动容差：超过就认为是滑动
        Tile pressed;
        float downX, downY;
        long downT;
        boolean moved, longPressed;
        float s = 1f, offX = 0, offY = 0;
        final SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.getDefault());
        final SimpleDateFormat md = new SimpleDateFormat("M月d日 EEEE", Locale.CHINA);

        DeskView(Context c) {
            super(c);
            ctx = c;
        }

        void loadApps() {
            new Thread(() -> {
                List<Tile> pool = new ArrayList<>();
                List<Tile> out = new ArrayList<>();
                // 1) 先按用户固定的顺序（抽屉里长按固定到首页的应用）；已卸载的自动清理
                List<DeskPins.Item> pins = DeskPins.list(ctx);
                if (!pins.isEmpty()) {
                    PackageManager pm0 = ctx.getPackageManager();
                    for (DeskPins.Item pin : pins) {
                        try {
                            boolean installed = true;
                            try {
                                pm0.getActivityInfo(new ComponentName(pin.pkg, pin.cls), 0);
                            } catch (PackageManager.NameNotFoundException e) {
                                installed = false;
                            }
                            if (!installed) {
                                Log.i("Y700Desk", "drop stale pin " + pin.pkg + "/" + pin.cls);
                                DeskPins.remove(ctx, pin.pkg, pin.cls);
                                continue;
                            }
                            boolean dup = false;
                            for (Tile e : out) if (e.pkg.equals(pin.pkg) && e.cls.equals(pin.cls)) dup = true;
                            if (dup) continue;
                            Tile t = new Tile();
                            t.pkg = pin.pkg;
                            t.cls = pin.cls;
                            t.label = pin.label;
                            t.pinned = true;
                            try {
                                t.icon = pm0.getActivityIcon(new ComponentName(pin.pkg, pin.cls));
                            } catch (Throwable ignored) {
                            }
                            out.add(t);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                try {
                    PackageManager pm = ctx.getPackageManager();
                    if (pm == null) pm = getContext().getPackageManager();
                    Intent it = new Intent(Intent.ACTION_MAIN, null);
                    it.addCategory(Intent.CATEGORY_LAUNCHER);
                    List<ResolveInfo> ris = pm.queryIntentActivities(it, 0);
                    Log.i("Y700Desk", "query launchable=" + (ris == null ? -1 : ris.size()));
                    if (ris != null) {
                        for (ResolveInfo ri : ris) {
                            try {
                                String pkg = ri.activityInfo.packageName;
                                if (pkg.equals(ctx.getPackageName())) continue;
                                Tile t = new Tile();
                                t.pkg = pkg;
                                t.cls = ri.activityInfo.name;
                                t.label = String.valueOf(ri.loadLabel(pm));
                                t.icon = ri.loadIcon(pm);
                                pool.add(t);
                            } catch (Throwable te) {
                                Log.e("Y700Desk", "item fail " + te);
                            }
                        }
                    }
                    // 首页只显示用户主动固定的应用，不再自动填充
                } catch (Throwable t) {
                    Log.e("Y700Desk", "loadApps fail " + t);
                }
                for (int i = 0; i < out.size(); i++) out.get(i).style = i;
                final List<Tile> result = out;
                h.post(() -> {
                    tiles.clear();
                    tiles.addAll(result);
                    loaded = true;
                    Log.i("Y700Desk", "tiles=" + tiles.size() + " pool=" + pool.size());
                    invalidate();
                });
            }, "desk-apps").start();
        }

        void fit() {
            int w = getWidth(), hh = getHeight();
            if (w <= 0 || hh <= 0) return;
            s = Math.min(w / 1280f, hh / 720f);
            offX = (w - 1280f * s) / 2f;
            offY = (hh - 720f * s) / 2f;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            fit();
            canvas.drawColor(0xFF0A0F0E);
            canvas.save();
            canvas.translate(offX, offY);
            canvas.scale(s, s);

            Paint bg = U.fill(0xFF0E1614);
            bg.setShader(new LinearGradient(0, 0, 1280, 720, 0xFF16231F, 0xFF0A0F0E, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, 1280, 720, bg);
            Paint g1 = U.fill(0xFFFFFFFF);
            g1.setShader(new RadialGradient(180, 0, 560, new int[]{0x244ADEA8, 0x004ADEA8}, null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, 1280, 720, g1);
            Paint g2 = U.fill(0xFFFFFFFF);
            g2.setShader(new RadialGradient(1180, 680, 520, new int[]{0x147DB7E8, 0x007DB7E8}, null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, 1280, 720, g2);

            Date now = new Date();
            canvas.drawText(hm.format(now), 64, 118, U.text(76f, U.TEXT, U.BOLD));
            canvas.drawText(md.format(now), 68, 158, U.text(20f, U.DIM, U.SANS));
            TextPaint tr = U.text(15f, U.DIM, U.SANS);
            tr.setTextAlign(Paint.Align.RIGHT);
            String res = getResources().getDisplayMetrics().widthPixels + "×" + getResources().getDisplayMetrics().heightPixels;
            canvas.drawText("16:9 大屏桌面 · " + res, 1280 - 64, 84, tr);
            TextPaint tr2 = U.text(13f, U.DIM2, U.SANS);
            tr2.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText("Y700 扩展投送", 1280 - 64, 108, tr2);
            tr.setTextAlign(Paint.Align.LEFT);

            if (tiles.isEmpty()) {
                TextPaint p = U.text(18f, U.DIM, U.SANS);
                p.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(loaded ? "没有找到可启动的应用" : "正在加载应用…", 640, 380, p);
                p.setTextAlign(Paint.Align.LEFT);
            }

            // 应用磁贴：超过一行时支持左右滑动
            float tw = 168, th = 178, gap = 26;
            contentW = tiles.size() * tw + Math.max(0, tiles.size() - 1) * gap;
            maxScrollX = Math.max(0f, contentW - 1280f);
            if (scrollX > maxScrollX) scrollX = maxScrollX;
            if (scrollX < 0f) scrollX = 0f;
            float x0 = contentW <= 1280f ? (1280f - contentW) / 2f : -scrollX;
            float y0 = 268;
            int[] cA = {0xFF2A4560, 0xFF3F4D1F, 0xFF443567, 0xFF5A4526, 0xFF5C2F2D, 0xFF245049};
            int[] cB = {0xFF16222F, 0xFF25300F, 0xFF251C3A, 0xFF2C2113, 0xFF2E1817, 0xFF122A27};
            canvas.save();
            canvas.clipRect(0f, 180f, 1280f, 540f);
            for (int i = 0; i < tiles.size(); i++) {
                Tile t = tiles.get(i);
                float x = x0 + i * (tw + gap);
                if (x + tw < 0f || x > 1280f) {
                    t.rect.set(0f, 0f, 0f, 0f);
                    continue;
                }
                t.rect.set(x, y0, x + tw, y0 + th);
                Paint p = U.fill(cA[t.style % 6]);
                p.setShader(new LinearGradient(x, y0, x + tw, y0 + th, cA[t.style % 6], cB[t.style % 6], Shader.TileMode.CLAMP));
                U.rr(canvas, x, y0, tw, th, 28, p);
                U.rr(canvas, x, y0, tw, th, 28, U.stroke(0x1FFFFFFF, 1.2f));
                // 图标底板
                float cx = x + tw / 2f, cy = y0 + 74;
                U.rr(canvas, cx - 42, cy - 42, 84, 84, 22, U.fill(0x33000000));
                if (t.icon != null) {
                    try {
                        Drawable d = t.icon;
                        d.setBounds((int) (cx - 34), (int) (cy - 34), (int) (cx + 34), (int) (cy + 34));
                        d.draw(canvas);
                    } catch (Throwable ignored) {
                    }
                }
                TextPaint lp = U.text(19f, 0xFFEAF0F6, U.MED);
                lp.setTextAlign(Paint.Align.CENTER);
                String lbl = t.label;
                while (lbl.length() > 1 && lp.measureText(lbl) > tw - 24) lbl = lbl.substring(0, lbl.length() - 1);
                if (!lbl.equals(t.label)) lbl = lbl + "…";
                canvas.drawText(lbl, cx, y0 + th - 28, lp);
                lp.setTextAlign(Paint.Align.LEFT);
            }
            canvas.restore();
            // 横向滚动位置指示条
            if (maxScrollX > 0f) {
                float trackW = 220f, trackX = 640f - trackW / 2f, trackY = y0 + th + 20f;
                float thumbW = Math.max(44f, trackW * 1280f / contentW);
                float thumbX = trackX + (trackW - thumbW) * (scrollX / maxScrollX);
                U.rr(canvas, trackX, trackY, trackW, 6f, 3f, U.fill(0x33FFFFFF));
                U.rr(canvas, thumbX, trackY, thumbW, 6f, 3f, U.fill(0xB84ADEA8));
            }

            // 底部提示与 dock
            String hint = "触控已回传 · 左右滑动查看更多应用 · 长按图标可移出首页";
            TextPaint hp = U.text(14f, 0xFF8CEBC7, U.SANS);
            float hw = hp.measureText(hint) + 44;
            U.rr(canvas, 640 - hw / 2, 560, hw, 42, 21, U.fill(0xB809100E));
            U.rr(canvas, 640 - hw / 2, 560, hw, 42, 21, U.stroke(0x594ADEA8, 1f));
            hp.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(hint, 640, 587, hp);
            hp.setTextAlign(Paint.Align.LEFT);

            String dock = "平板底部控制条 · 返回 / 主页 / 多任务 / 应用 / 直接触控 / 断开";
            TextPaint dp = U.text(13f, 0xFFA8BAB0, U.SANS);
            float dw = dp.measureText(dock) + 44;
            U.rr(canvas, 640 - dw / 2, 626, dw, 38, 19, U.fill(0x9E09100E));
            U.rr(canvas, 640 - dw / 2, 626, dw, 38, 19, U.stroke(0x1AFFFFFF, 1f));
            dp.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(dock, 640, 651, dp);
            dp.setTextAlign(Paint.Align.LEFT);

            canvas.restore();
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            // 只在"抬起"时启动，且手指没有明显移动 —— 否则滑动会被误判成点击直接启动 App
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
                downX = x;
                downY = y;
                downT = ev.getEventTime();
                h.removeCallbacks(flingTask);
                flingV = 0;
                downScroll = scrollX;
                prevMoveX = x;
                prevMoveT = ev.getEventTime();
                moved = false;
                longPressed = false;
                pressed = null;
                for (Tile t : tiles) {
                    if (t.rect.contains(x, y)) {
                        pressed = t;
                        break;
                    }
                }
                h.removeCallbacks(longPressTask);
                if (pressed != null) h.postDelayed(longPressTask, 550);
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
                if (Math.abs(x - downX) > SLOP || Math.abs(y - downY) > SLOP) {
                    if (!moved) {
                        moved = true;
                        h.removeCallbacks(longPressTask);
                    }
                }
                if (moved) {
                    // 横向拖动：手指向左 → 内容向左移（scrollX 增大）
                    float target = downScroll + (downX - x);
                    if (target < 0f) target = 0f;
                    if (target > maxScrollX) target = maxScrollX;
                    scrollX = target;
                    long dt = ev.getEventTime() - prevMoveT;
                    if (dt > 0) flingV = (x - prevMoveX) / dt * 1000f;
                    prevMoveX = x;
                    prevMoveT = ev.getEventTime();
                    invalidate();
                }
                return true;
            }
            if (act == MotionEvent.ACTION_UP) {
                h.removeCallbacks(longPressTask);
                float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
                Tile t = pressed;
                pressed = null;
                if (longPressed) return true;
                if (moved) {
                    // 快速滑动释放 → 惯性继续滑
                    if (Math.abs(flingV) > 300f) h.post(flingTask);
                } else if (t != null && t.rect.contains(x, y)) {
                    Recents.add(ctx, t.pkg, t.cls, t.label);
                    Bridge.send("am -n " + t.pkg + "/" + t.cls);
                }
                invalidate();
                return true;
            }
            if (act == MotionEvent.ACTION_CANCEL) {
                h.removeCallbacks(longPressTask);
                h.removeCallbacks(flingTask);
                pressed = null;
                return true;
            }
            return true;
        }

        /** 长按图标：把它从首页固定列表里移除。 */
        final Runnable longPressTask = new Runnable() {
            @Override
            public void run() {
                if (moved || pressed == null) return;
                longPressed = true;
                Tile t = pressed;
                pressed = null;
                // 先从 DeskPins 移除（如果是固定应用）
                boolean removed = DeskPins.remove(ctx, t.pkg, t.cls);
                // 如果不在 DeskPins 中，直接从显示列表移除
                if (!removed) {
                    for (int i = 0; i < tiles.size(); i++) {
                        Tile tile = tiles.get(i);
                        if (tile.pkg.equals(t.pkg) && tile.cls.equals(t.cls)) {
                            tiles.remove(i);
                            break;
                        }
                    }
                }
                Log.i("Y700Desk", "remove " + t.pkg + " from desk, removed=" + removed);
                Toast.makeText(ctx, "已从首页移除：" + t.label, Toast.LENGTH_SHORT).show();
                invalidate();
            }
        };

        /** 释放惯性：按 flingV 继续滑动并逐帧衰减。 */
        final Runnable flingTask = new Runnable() {
            @Override
            public void run() {
                scrollX -= flingV * 0.016f;
                if (scrollX <= 0f) {
                    scrollX = 0f;
                    flingV = 0f;
                } else if (scrollX >= maxScrollX) {
                    scrollX = maxScrollX;
                    flingV = 0f;
                }
                flingV *= 0.92f;
                invalidate();
                if (Math.abs(flingV) > 60f) h.postDelayed(this, 16);
            }
        };

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            h.postDelayed(tick, 1000);
        }

        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                invalidate();
                h.postDelayed(this, 1000);
            }
        };
    }
}
