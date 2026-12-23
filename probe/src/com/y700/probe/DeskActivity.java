package com.y700.probe;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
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
import android.os.SystemClock;
import android.text.TextPaint;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 虚拟屏上的 16:9 扩展桌面（1280×720 设计稿，3840×2160 上 3× 渲染）。
 * v0.6：首页只展示固定快捷方式；长按不再直接移除，而是弹出二次确认；可撤销；右上角「整理首页」提供显式管理入口。
 */
public class DeskActivity extends Activity implements DeskPins.Listener {
    static volatile DeskActivity current;
    DeskView desk;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = this;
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

    @Override
    public void onPinsChanged() {
        runOnUiThread(() -> { if (desk != null) desk.loadApps(); });
    }

    @Override protected void onResume() {
        super.onResume();
        VdGuard.check(this);
        notifyDeskReady();
    }

    void notifyDeskReady() {
        MainActivity m = MainActivity.current;
        if (m != null && desk != null && desk.loaded) m.onDeskReady(this);
    }

    void notifyTileLaunched(Tile t) {
        MainActivity m = MainActivity.current;
        if (m != null) m.onDeskTileLaunched(this, t);
    }

    void notifyDeskFingerDown(int tileIndex) {
        MainActivity m = MainActivity.current;
        if (m != null) m.onDeskFingerDown(this, tileIndex);
    }

    void notifyNoTiles() {
        MainActivity m = MainActivity.current;
        if (m != null) m.toast("没有图标，无法整理");
    }

    @Override protected void onDestroy() {
        DeskPins.removeListener(this);
        VdGuard.detach(this);
        if (current == this) current = null;
        super.onDestroy();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        MainActivity m = MainActivity.current;
        if (m != null) {
            // HOME 房子键最高优先级：无论 VD 当前焦点/owner，都按一次回主页普通模式。
            if (m.casting && m.handleHomeKey(event)) return true;
            // MENU 即使在 DeskActivity 聚焦、或 owner=app 守卫之前也必须先缓冲：短按给 App，长按全局呼出运行中。
            if (m.casting && m.handleMenuKey(event)) return true;
            // APP 前台的按键若由宿主转发，会再注入 VD 给第三方 App；此时桌面绝不能再次转发形成回环。
            if (m.remoteOwner == MainActivity.OWNER_APP) return true;
            if (m.handleSecondScreenKey(event)) return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        // 虚拟屏桌面即主页，返回键不退出
    }

    static class Tile {
        String label, pkg, cls;
        Drawable icon;
        RectF rect = new RectF();
        int style;
        boolean pressed;
    }

    static class DeskView extends View {
        final Context ctx;
        final List<Tile> tiles = new ArrayList<>();
        volatile boolean loaded = false;
        final Handler h = new Handler(Looper.getMainLooper());
        float s = 1f, offX = 0f, offY = 0f;
        final SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.getDefault());
        final SimpleDateFormat dateFmt = new SimpleDateFormat("M月d日 · EEEE", Locale.CHINA);

        boolean editMode = false;
        boolean dialogOpen = false;
        Tile pendingRemove;
        final RectF rDialogCancel = new RectF(389, 488, 607, 542);
        final RectF rDialogConfirm = new RectF(619, 488, 891, 542);
        final RectF rManage = new RectF();
        final RectF rUndoAction = new RectF();
        int dialogBtnDown = 0;

        // 撤销条
        String undoLabel, undoPkg, undoCls;
        long undoUntil = 0L;

        // 横向滚动（固定应用超过一屏时）
        float scrollX = 0f, maxScrollX = 0f, downScroll = 0f;
        float downX, downY;
        long downT;
        boolean moved, longPressed, downUndo;
        Tile pressed;
        static final float SLOP = 22f;
        // 第二屏遥控焦点：固定图标单行环形遍历，自动横向滚动跟随。触摸时隐藏白环。
        static final String RTAG = "Y700DeskNav";
        boolean remoteVisible = false;
        boolean remotePressed = false;
        int remoteTile = 0;
        boolean remoteManage = false;       // 正常桌面：遥控焦点在顶部“整理首页”
        boolean remoteManagePressed = false;
        int dialogRemoteFocus = 1;           // 移除确认：1=取消保留（安全默认），2=移除快捷方式
        boolean dialogRemoteVisible = false; // 手指长按打开时无遥控环；遥控打开/按方向键后显示
        boolean dialogRemotePressed = false;

        final int[] cA = {0xFF3B2230, 0xFF16304D, 0xFF3B2D19, 0xFF173528, 0xFF2A2345, 0xFF3A2630};
        final int[] cB = {0xFF21171F, 0xFF122236, 0xFF242018, 0xFF12261F, 0xFF1C1930, 0xFF21171D};

        public DeskView(Context c) { super(c); ctx = c; }

        void loadApps() {
            final List<DeskPins.Item> pins = DeskPins.list(ctx);
            new Thread(() -> {
                final List<Tile> out = new ArrayList<>();
                android.content.pm.PackageManager pm = ctx.getPackageManager();
                for (int i = 0; i < pins.size(); i++) {
                    DeskPins.Item p = pins.get(i);
                    Tile t = new Tile();
                    t.label = p.label == null ? p.pkg : p.label;
                    t.pkg = p.pkg; t.cls = p.cls; t.style = i;
                    try { t.icon = pm.getActivityIcon(new ComponentName(p.pkg, p.cls)); } catch (Throwable ignored) { }
                    out.add(t);
                }
                h.post(() -> {
                    tiles.clear(); tiles.addAll(out); loaded = true;
                    if (remoteTile >= tiles.size()) remoteTile = Math.max(0, tiles.size() - 1);
                    if (tiles.isEmpty() && editMode) {
                        // 最后一个图标移除后自动退出整理，空桌面回正常底座状态。
                        editMode = false;
                        remoteManage = false;
                        remoteManagePressed = false;
                        remoteVisible = false;
                        remotePressed = false;
                        android.util.Log.i(RTAG, "last tile removed -> leave edit mode");
                    }
                    if (remoteVisible) scrollToRemoteTile();
                    android.util.Log.i("Y700Desk", "tiles=" + tiles.size());
                    invalidate();
                    if (ctx instanceof DeskActivity) ((DeskActivity) ctx).notifyDeskReady();
                });
            }, "desk-apps").start();
        }

        int remoteTileCount() { return loaded ? tiles.size() : 0; }
        boolean remoteTileLoaded() { return loaded; }

        void scrollToRemoteTile() {
            int n = tiles.size();
            if (n <= 0) return;
            remoteTile = Math.max(0, Math.min(n - 1, remoteTile));
            float total = n * 176f + Math.max(0, n - 1) * 26f;
            float max = Math.max(0, total - 1224f);
            if (max <= 0f) { scrollX = 0f; return; }
            float unscrolledCenter = 28f + remoteTile * 202f + 88f;
            scrollX = Math.max(0f, Math.min(max, unscrolledCenter - 640f));
        }

        void remoteSetFocus(int index, boolean visible) {
            remoteManage = false;
            remoteManagePressed = false;
            int n = tiles.size();
            if (n <= 0) { remoteVisible = false; remotePressed = false; invalidate(); return; }
            remoteTile = Math.max(0, Math.min(n - 1, index));
            remoteVisible = visible;
            remotePressed = false;
            scrollToRemoteTile();
            invalidate();
            if (visible) android.util.Log.i(RTAG, "focus tile=" + remoteTile + "/" + n + " scrollX=" + scrollX);
        }

        void remoteMove(int delta) {
            int n = tiles.size();
            if (n <= 0) return;
            // 环形单行：末个右移回首，首个左移回末；12个可一直按左右循环推进。
            remoteManage = false;
            remoteManagePressed = false;
            remoteTile = (remoteTile + delta % n + n) % n;
            remoteVisible = true;
            remotePressed = false;
            scrollToRemoteTile();
            invalidate();
            String move = "move dir=" + delta + " focus tile=" + remoteTile + "/" + n + " scrollX=" + scrollX;
            android.util.Log.i(RTAG, move);
            Diag.event("DESK", move);
        }

        void remoteSetPressed(boolean down) {
            remotePressed = down;
            if (down) remoteVisible = true;
            invalidate();
        }

        void remoteHide() {
            if (!remoteVisible && !remotePressed && !remoteManage && !remoteManagePressed && !dialogRemoteVisible) return;
            remoteVisible = false;
            remotePressed = false;
            remoteManage = false;
            remoteManagePressed = false;
            dialogRemoteVisible = false;
            dialogRemotePressed = false;
            invalidate();
            android.util.Log.i(RTAG, "remote focus OFF");
        }

        /** 正常桌面：焦点移到顶部“整理首页”（空桌面也允许聚焦，按OK只提示不可整理）。 */
        void remoteFocusManage(boolean visible) {
            remoteManage = visible;
            remoteManagePressed = false;
            remoteVisible = false;
            remotePressed = false;
            invalidate();
            if (visible) android.util.Log.i(RTAG, "focus manage button (tiles=" + tiles.size() + ")");
        }

        void remoteSetManagePressed(boolean down) {
            remoteManagePressed = down;
            if (down) remoteManage = true;
            invalidate();
        }

        /** 遥控 OK：按当前逻辑焦点统一分派——整理按钮 / 普通图标启动 / 整理模式图标移除确认。 */
        boolean remoteActivateFocused() {
            if (remoteManage) {
                remoteManagePressed = false;
                if (tiles.isEmpty()) {
                    invalidate();
                    android.util.Log.i(RTAG, "manage OK refused: no tiles");
                    if (ctx instanceof DeskActivity) ((DeskActivity) ctx).notifyNoTiles();
                    return false;
                }
                remoteManage = false;
                editMode = true;
                remoteVisible = true;
                remotePressed = false;
                dialogRemoteVisible = false;
                dialogRemotePressed = false;
                scrollToRemoteTile();
                invalidate();
                android.util.Log.i(RTAG, "enter edit mode by remote manage OK tile=" + remoteTile + "/" + tiles.size());
                return true;
            }
            return false;
        }

        boolean remoteActivateCurrent() {
            if (remoteManage) return remoteActivateFocused();
            int n = tiles.size();
            if (remoteTile < 0 || remoteTile >= n) return false;
            Tile t = tiles.get(remoteTile);
            remotePressed = false;
            if (editMode) {
                openConfirmRemote(t);
                return true;
            }
            return remoteLaunchFocused();
        }

        void remoteSetOkPressed(boolean down) {
            if (remoteManage) remoteSetManagePressed(down);
            else remoteSetPressed(down);
        }

        /** 遥控 Back：整理模式只退出整理回正常桌面；普通图标/管理按钮的返回由 MainActivity 统一路由。 */
        boolean remoteExitEditMode() {
            if (!editMode) return false;
            editMode = false;
            remoteManage = false;
            remoteManagePressed = false;
            remotePressed = false;
            remoteVisible = !tiles.isEmpty();
            scrollToRemoteTile();
            invalidate();
            android.util.Log.i(RTAG, "exit edit mode by remote Back -> normal desktop tile=" + remoteTile + "/" + tiles.size());
            return true;
        }

        void openConfirmRemote(Tile t) {
            if (t == null) return;
            openConfirm(t);
            dialogRemoteVisible = true;
            dialogRemoteFocus = 1;
            dialogRemotePressed = false;
            invalidate();
            android.util.Log.i(RTAG, "remove confirm OPEN by remote tile=" + remoteTile + " label=" + t.label + " default=cancel");
        }

        /** 移除确认框遥控：←/→在取消/移除间移动，OK按下加亮抬手执行，Back等同取消。 */
        boolean handleRemoveDialogKey(KeyEvent ev) {
            if (!dialogOpen) return false;
            int code = ev.getKeyCode(), action = ev.getAction();
            if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                    || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER) return false;
            boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
            if (ok) {
                if (action == KeyEvent.ACTION_DOWN) {
                    if (ev.getRepeatCount() == 0 && !dialogRemotePressed) {
                        dialogRemoteVisible = true;
                        dialogRemotePressed = true;
                        invalidate();
                        android.util.Log.i(RTAG, "remove confirm OK down focus=" + (dialogRemoteFocus == 1 ? "cancel" : "remove"));
                    }
                } else if (action == KeyEvent.ACTION_UP && dialogRemotePressed) {
                    dialogRemotePressed = false;
                    int choice = dialogRemoteFocus;
                    invalidate();
                    android.util.Log.i(RTAG, "remove confirm OK activate=" + (choice == 1 ? "cancel" : "remove"));
                    if (choice == 1) {
                        dialogOpen = false; pendingRemove = null; dialogRemoteVisible = false; invalidate();
                    } else {
                        removeConfirmed();
                    }
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_BACK) {
                if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                    dialogOpen = false; pendingRemove = null; dialogRemoteVisible = false; dialogRemotePressed = false; invalidate();
                    android.util.Log.i(RTAG, "remove confirm CANCEL by back");
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (action == KeyEvent.ACTION_DOWN && !dialogRemotePressed) {
                    int next = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 2 : 1;
                    dialogRemoteVisible = true;
                    if (next != dialogRemoteFocus) {
                        dialogRemoteFocus = next;
                        invalidate();
                        android.util.Log.i(RTAG, "remove confirm focus=" + (next == 1 ? "cancel" : "remove"));
                    }
                }
            }
            return true;
        }

        /** 长按 MENU 全局呼出任务栏时，收起桌面的移除确认框，避免两层模态叠在一起。 */
        void cancelRemoveDialogForTasks() {
            if (!dialogOpen) return;
            dialogOpen = false; pendingRemove = null; dialogRemoteVisible = false; dialogRemotePressed = false;
            invalidate();
            android.util.Log.i(RTAG, "remove confirm dismissed by long MENU -> tasks");
        }

        /** HOME 房子键全局主页：退出整理/管理焦点/移除确认/遥控按压态，回到普通桌面（焦点由 enterBaseRemote 恢复）。 */
        void remoteHomeNormalize() {
            boolean wasEdit = editMode, wasManage = remoteManage, wasDialog = dialogOpen, wasRing = remoteVisible || remotePressed;
            h.removeCallbacks(longPressTask);
            pressed = null; moved = false; longPressed = false;
            editMode = false;
            remoteManage = false; remoteManagePressed = false;
            remoteVisible = false; remotePressed = false;
            dialogOpen = false; pendingRemove = null;
            dialogRemoteVisible = false; dialogRemotePressed = false;
            invalidate();
            android.util.Log.i(RTAG, "HOME reset desktop normal: wasEdit=" + wasEdit + " wasManage=" + wasManage
                    + " wasDialog=" + wasDialog + " wasRing=" + wasRing + " tile=" + remoteTile + "/" + tiles.size());
        }

        boolean remoteReveal() {
            if (tiles.isEmpty()) return false;
            remoteVisible = true;
            remotePressed = false;
            scrollToRemoteTile();
            invalidate();
            android.util.Log.i(RTAG, "remote focus ON tile=" + remoteTile + "/" + tiles.size());
            return true;
        }

        boolean remoteLaunchFocused() {
            int n = tiles.size();
            if (n <= 0 || remoteTile < 0 || remoteTile >= n) return false;
            Tile t = tiles.get(remoteTile);
            remotePressed = false;
            Recents.add(ctx, t.pkg, t.cls, t.label);
            Bridge.send("am -n " + t.pkg + "/" + t.cls);
            android.util.Log.i(RTAG, "launch tile=" + remoteTile + " " + t.pkg + "/" + t.cls);
            invalidate();
            if (ctx instanceof DeskActivity) ((DeskActivity) ctx).notifyTileLaunched(t);
            return true;
        }

        private void drawRemoteTileFocus(Canvas c) {
            if (dialogOpen) return;
            if (remoteManage && !editMode) {
                // 正常桌面：顶部“整理首页”遥控焦点，青玉光晕 + 白色外环。
                RectF m = rManage;
                if (m.isEmpty()) return;
                float e = remoteManagePressed ? 3f : 5f;
                Paint glow = U.stroke(remoteManagePressed ? 0x994ADEA8 : 0x554ADEA8, remoteManagePressed ? 10f : 8f);
                U.rr(c, m.left - e, m.top - e, m.width() + 2f * e, m.height() + 2f * e, 14f + e, glow);
                if (remoteManagePressed) U.rr(c, m.left, m.top, m.width(), m.height(), 14f, U.fill(0x40FFFFFF));
                Paint ring = U.stroke(remoteManagePressed ? 0xFFFFFFFF : 0xFFEAFFF6, remoteManagePressed ? 3.5f : 3f);
                U.rr(c, m.left - e, m.top - e, m.width() + 2f * e, m.height() + 2f * e, 14f + e, ring);
                return;
            }
            if (!remoteVisible || remoteTile < 0 || remoteTile >= tiles.size()) return;
            Tile t = tiles.get(remoteTile);
            RectF r = t.rect;
            // 正常图标：青玉光晕；整理模式：珊瑚红警示光晕。两者外圈都为醒目的白色焦点。
            int accent = editMode ? 0xFFFF7A76 : 0xFF4ADEA8;
            float e = remotePressed ? 3f : 6f;
            Paint glow = U.stroke((remotePressed ? 0x99 : 0x55) << 24 | (accent & 0x00FFFFFF), remotePressed ? 10f : 8f);
            U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 30f + e, glow);
            if (remotePressed) U.rr(c, r.left, r.top, r.width(), r.height(), 30f, U.fill(editMode ? 0x40FFE1DD : 0x40FFFFFF));
            Paint ring = U.stroke(remotePressed ? 0xFFFFFFFF : 0xFFEAFFF6, remotePressed ? 3.5f : 3f);
            U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 30f + e, ring);
        }

        void fit() {
            int w = getWidth(), hh = getHeight();
            if (w <= 0 || hh <= 0) return;
            s = Math.min(w / 1280f, hh / 720f);
            offX = (w - 1280f * s) / 2f;
            offY = (hh - 720f * s) / 2f;
        }

        @Override protected void onSizeChanged(int w, int hh, int oldw, int oldh) { super.onSizeChanged(w, hh, oldw, oldh); fit(); }

        @Override protected void onDraw(Canvas c) {
            fit();
            c.save(); c.translate(offX, offY); c.scale(s, s);
            drawHome(c);
            if (dialogOpen && pendingRemove != null) drawDialog(c);
            else if (undoPkg != null && SystemClock.uptimeMillis() < undoUntil) drawUndo(c);
            c.restore();
        }

        void drawHome(Canvas c) {
            Paint bg = U.fill(0xFFFFFFFF);
            bg.setShader(new LinearGradient(0, 0, 1280, 720, 0xFF12211C, 0xFF08100E, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, 1280, 720, bg);
            Paint g1 = U.fill(0xFFFFFFFF);
            g1.setShader(new RadialGradient(250, 160, 560, new int[]{0x2B4ADEA8, 0x004ADEA8}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, 1280, 720, g1);
            Paint g2 = U.fill(0xFFFFFFFF);
            g2.setShader(new RadialGradient(1140, 640, 580, new int[]{0x1A7DB7E8, 0x007DB7E8}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, 1280, 720, g2);
            // 左上品牌
            Paint mark = U.fill(0xFFFFFFFF);
            mark.setShader(new LinearGradient(60, 40, 98, 78, new int[]{0xFF78EDC3, 0xFF42D8A1, 0xFF27B985}, null, Shader.TileMode.CLAMP));
            U.rr(c, 60, 40, 38, 38, 12, mark);
            drawCast(c, 79, 59, 22, 0xFF052017);
            c.drawText("Y700 扩展桌面", 109, 57, U.text(16, 0xFFF3F8F5, U.BOLD));
            c.drawText("虚拟屏 3840×2160 · 60Hz", 109, 74, U.text(10.5f, 0xFF80978C, U.SANS));
            // 右侧：已固定计数 + 整理首页
            String cnt = "已固定 " + tiles.size() + " 个";
            TextPaint cp = U.text(12.5f, 0xFFA8BEB3, U.MED);
            float cntW = 14 + 15 + 7 + cp.measureText(cnt) + 14;
            String mgrLabel = editMode ? "完成" : "整理首页";
            TextPaint mp = U.text(13.5f, editMode ? 0xFF052017 : 0xFFDCEBE3, U.MED);
            float mgrW = 17 + 18 + 8 + mp.measureText(mgrLabel) + 17;
            float mr = 1220, mt = 40, mh = 42;
            rManage.set(mr - mgrW, mt, mr, mt + mh);
            U.rr(c, mr - mgrW, mt, mgrW, mh, 14, editMode ? U.fill(0xFF58DDAE) : U.fill(0x12FFFFFF));
            if (!editMode) U.rr(c, mr - mgrW, mt, mgrW, mh, 14, U.stroke(0x1DFFFFFF, 1));
            U.iconEdit(c, rManage.left + 17 + 9, rManage.centerY(), 18, editMode ? 0xFF052017 : COL_JADE_SOFT());
            c.drawText(mgrLabel, rManage.left + 17 + 18 + 8, rManage.centerY() + 4.8f, mp);
            float cr = rManage.left - 12, cl = cr - cntW;
            U.rr(c, cl, mt + 1, cntW, 39, 13, U.fill(0x8509110E));
            U.rr(c, cl, mt + 1, cntW, 39, 13, U.stroke(0x14FFFFFF, 1));
            U.iconPin(c, cl + 19, mt + 21, 15, COL_JADE_SOFT());
            c.drawText(cnt, cl + 33, mt + 26, cp);

            // 大时钟
            Date now = new Date();
            c.drawText(hm.format(now), 64, 220, U.text(110, 0xFFF5F9F6, U.BOLD));
            c.drawText(dateFmt.format(now) + " · 下午", 68, 264, U.text(20, 0xFFA8BDB2, U.MED));
            c.drawText("虚拟屏已连接 · 平板触控直接操作", 68, 296, U.text(13.5f, 0xFF6F8B7E, U.SANS));

            // 固定应用磁贴
            // 首页磁贴保持正方形；正常状态不画右上角图钉，仅“整理首页”模式显示 − 移除入口
            float tw = 176, th = 176, gap = 26, top = 338;
            float total = tiles.size() * tw + Math.max(0, tiles.size() - 1) * gap;
            maxScrollX = Math.max(0, total - (1280 - 56));
            if (scrollX > maxScrollX) scrollX = maxScrollX;
            if (scrollX < 0) scrollX = 0;
            float x0 = total <= 1224 ? (1280 - total) / 2f : 28 - scrollX;
            if (tiles.isEmpty()) {
                TextPaint ep = U.text(20, 0xFFAFC2B8, U.MED); ep.setTextAlign(Paint.Align.CENTER);
                c.drawText(loaded ? "还没有首页快捷方式" : "正在加载首页…", 640, 410, ep);
                TextPaint ep2 = U.text(14, 0xFF7F9A8E, U.SANS);
                c.drawText("点底部「应用」打开应用库，再点应用卡片右上角的图钉固定到首页", 640, 450, ep2);
                ep.setTextAlign(Paint.Align.LEFT);
            }
            for (int i = 0; i < tiles.size(); i++) {
                Tile t = tiles.get(i);
                float x = x0 + i * (tw + gap);
                t.rect.set(x, top, x + tw, top + th);
                if (x + tw < 0 || x > 1280) continue;
                Paint tp = U.fill(0xFFFFFFFF);
                tp.setShader(new LinearGradient(x, top, x + tw, top + th, cA[t.style % cA.length], cB[t.style % cB.length], Shader.TileMode.CLAMP));
                U.rr(c, x, top, tw, th, 30, tp);
                U.rr(c, x, top, tw, th, 30, U.stroke(t.pressed ? 0xAA7BEBC2 : 0x1DFFFFFF, t.pressed ? 2f : 1f));
                // 图标
                float icx = x + tw / 2f, icy = top + 88;
                if (t.icon != null) {
                    try {
                        Drawable d = t.icon;
                        d.setBounds((int) (icx - 41), (int) (icy - 41), (int) (icx + 41), (int) (icy + 41));
                        d.draw(c);
                    } catch (Throwable ignored) { }
                } else {
                    TextPaint fp = U.text(36, COL_JADE_SOFT(), U.BOLD); fp.setTextAlign(Paint.Align.CENTER);
                    c.drawText(t.label.isEmpty() ? "?" : t.label.substring(0, 1), icx, icy + 12, fp); fp.setTextAlign(Paint.Align.LEFT);
                }
                TextPaint lp = U.text(19, 0xFFF0F6F2, U.MED); lp.setTextAlign(Paint.Align.CENTER);
                String lbl = t.label;
                while (lbl.length() > 1 && lp.measureText(lbl) > tw - 22) lbl = lbl.substring(0, lbl.length() - 1);
                if (!lbl.equals(t.label)) lbl += "…";
                c.drawText(lbl, icx, top + 149, lp); lp.setTextAlign(Paint.Align.LEFT);
                // 正常状态不显示任何角标；只有进入“整理首页”模式后才出现珊瑚红 −
                if (editMode) {
                    float bx = x + tw - 39, by = top + 12;
                    U.rr(c, bx, by, 27, 27, 9, U.fill(0xFF3B1C19));
                    U.rr(c, bx, by, 27, 27, 9, U.stroke(0x99FF7A76, 1));
                    U.iconClose(c, bx + 13.5f, by + 13.5f, 14, 0xFFFFB0AA);
                }
            }
            drawRemoteTileFocus(c);
            if (maxScrollX > 1) {
                float trackW = 200, tx = 640 - trackW / 2, ty = top + th + 16;
                U.rr(c, tx, ty, trackW, 5, 2.5f, U.fill(0x24FFFFFF));
                float thumbW = Math.max(40, trackW * 1224 / total);
                U.rr(c, tx + (trackW - thumbW) * (scrollX / maxScrollX), ty, thumbW, 5, 2.5f, U.fill(0xB84ADEA8));
            }
            // 提示胶囊：普通桌面不显示“长按图标…”提示；仅整理模式保留移除操作说明。
            if (editMode) {
                String hint = "点图标右上角 − 可移除快捷方式 · 移除前仍会确认";
                TextPaint hp = U.text(13.5f, 0xFFFFD08C, U.SANS);
                float hw = 18 + 17 + 8 + hp.measureText(hint) + 19;
                U.rr(c, 640 - hw / 2, 570, hw, 43, 22, U.fill(0xC2070F0C));
                U.rr(c, 640 - hw / 2, 570, hw, 43, 22, U.stroke(0x44F2B866, 1));
                U.iconPin(c, 640 - hw / 2 + 18 + 8, 591.5f, 16, 0xFFF2B866);
                c.drawText(hint, 640 - hw / 2 + 18 + 17 + 8, 596, hp);
            }
            // 页脚
            c.drawCircle(66, 680, 3, U.fill(0xFF4ADEA8));
            c.drawText("扩展投送 · 平板预览与电视同步显示", 78, 685, U.text(12, 0xFF7D978A, U.SANS));
            TextPaint fr = U.text(12, 0xFF7D978A, U.SANS); fr.setTextAlign(Paint.Align.RIGHT);
            c.drawText("Y700 · 16:9 虚拟屏", 1220, 685, fr); fr.setTextAlign(Paint.Align.LEFT);
        }

        int COL_JADE_SOFT() { return 0xFF7BEBC2; }

        void drawCast(Canvas c, float cx, float cy, float size, int color) {
            float k = size / 24f;
            Paint p = U.stroke(color, 1.9f * k);
            U.rr(c, cx - 9.2f * k, cy - 7.4f * k, 18.4f * k, 14.2f * k, 3.2f * k, p);
            android.graphics.Path tri = new android.graphics.Path();
            tri.moveTo(cx - 2.2f * k, cy - 2.4f * k); tri.lineTo(cx + 2.4f * k, cy + 0.3f * k); tri.lineTo(cx - 2.2f * k, cy + 3.2f * k); tri.close();
            c.drawPath(tri, U.fill(color));
        }

        void drawDialog(Canvas c) {
            Tile t = pendingRemove;
            c.drawRect(0, 0, 1280, 720, U.fill(0xB5020706));
            float dx = 350, dy = 144, dw = 580, dh = 432;
            Paint bg = U.fill(0xFFFFFFFF);
            bg.setShader(new LinearGradient(dx, dy, dx + dw, dy + dh, new int[]{0xFF172520, 0xFF101A16, 0xFF0C1411}, null, Shader.TileMode.CLAMP));
            U.rr(c, dx, dy, dw, dh, 31, bg);
            U.rr(c, dx, dy, dw, dh, 31, U.stroke(0x1DFFFFFF, 1));
            // 应用图标 + 琥珀图钉徽标
            float cx = 640, icy = 218;
            U.rr(c, cx - 39, icy - 39, 78, 78, 24, U.fill(0xFF20352D));
            if (t.icon != null) {
                try { t.icon.setBounds((int) (cx - 32), (int) (icy - 32), (int) (cx + 32), (int) (icy + 32)); t.icon.draw(c); }
                catch (Throwable ignored) { }
            } else {
                TextPaint fp = U.text(30, COL_JADE_SOFT(), U.BOLD); fp.setTextAlign(Paint.Align.CENTER);
                c.drawText(t.label.isEmpty() ? "?" : t.label.substring(0, 1), cx, icy + 11, fp); fp.setTextAlign(Paint.Align.LEFT);
            }
            c.drawCircle(cx + 39 - 7, icy + 39 - 7, 15.5f, U.fill(0xFF111B17));
            c.drawCircle(cx + 39 - 7, icy + 39 - 7, 13.5f, U.fill(0xFF3B2B17));
            U.iconPin(c, cx + 39 - 7, icy + 39 - 7, 15, 0xFFFFD08C);
            TextPaint kp = U.text(11.5f, 0xFF7F9B90, U.BOLD); kp.setTextAlign(Paint.Align.CENTER);
            c.drawText("首页快捷方式", cx, 291, kp);
            TextPaint tp = U.text(24, 0xFFF4F8F5, U.BOLD);
            tp.setTextAlign(Paint.Align.CENTER);
            String title = "从首页移除「" + t.label + "」？";
            c.drawText(ellipsize(title, tp, 500), cx, 326, tp);
            TextPaint bp = U.text(14.5f, 0xFF9EB3A9, U.SANS);
            bp.setTextAlign(Paint.Align.CENTER);
            c.drawText("只会移除首页快捷方式。应用仍保留在应用库，", cx, 365, bp);
            c.drawText("正在运行的任务也不会被关闭。", cx, 390, bp);
            tp.setTextAlign(Paint.Align.LEFT); bp.setTextAlign(Paint.Align.LEFT);
            // 温和提示条
            U.rr(c, 389, 416, 502, 47, 15, U.fill(0x09FFFFFF));
            U.rr(c, 389, 416, 502, 47, 15, U.stroke(0x11FFFFFF, 1));
            U.iconPin(c, 413, 439.5f, 17, 0xFFA9BDB3);
            c.drawText("移除后可随时在应用库重新固定到首页。", 430, 444.5f, U.text(13, 0xFFADC0B7, U.SANS));
            // 按钮
            U.rr(c, rDialogCancel.left, rDialogCancel.top, rDialogCancel.width(), rDialogCancel.height(), 17, U.fill(0x11FFFFFF));
            U.rr(c, rDialogCancel.left, rDialogCancel.top, rDialogCancel.width(), rDialogCancel.height(), 17, U.stroke(0x1DFFFFFF, 1));
            TextPaint cb = U.text(15.5f, 0xFFE1ECE6, U.MED); cb.setTextAlign(Paint.Align.CENTER);
            c.drawText("取消，保留", rDialogCancel.centerX(), rDialogCancel.centerY() + 5.5f, cb);
            Paint amber = U.fill(0xFFFFFFFF);
            amber.setShader(new LinearGradient(0, rDialogConfirm.top, 0, rDialogConfirm.bottom, new int[]{0xFFFFD38B, 0xFFF5B45C, 0xFFE99D42}, null, Shader.TileMode.CLAMP));
            U.rr(c, rDialogConfirm.left, rDialogConfirm.top, rDialogConfirm.width(), rDialogConfirm.height(), 17, amber);
            TextPaint cf = U.text(15.5f, 0xFF2E1B04, U.BOLD);
            String label = "移除快捷方式";
            float tw = cf.measureText(label);
            float totalW = 19 + 7 + tw;
            float startX = rDialogConfirm.centerX() - totalW / 2;
            U.iconPin(c, startX + 9, rDialogConfirm.centerY(), 18, 0xFF2E1B04);
            c.drawText(label, startX + 26, rDialogConfirm.centerY() + 5.5f, cf);
            cb.setTextAlign(Paint.Align.LEFT);
            if (dialogRemoteVisible) {
                RectF r = dialogRemoteFocus == 2 ? rDialogConfirm : rDialogCancel;
                boolean confirm = dialogRemoteFocus == 2;
                float e = dialogRemotePressed ? 3f : 5f;
                int accent = confirm ? 0xFFF2B866 : 0xFF4ADEA8;
                Paint glow = U.stroke((dialogRemotePressed ? 0x99 : 0x55) << 24 | (accent & 0x00FFFFFF), dialogRemotePressed ? 10f : 8f);
                U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 17f + e, glow);
                if (dialogRemotePressed) U.rr(c, r.left, r.top, r.width(), r.height(), 17f, U.fill(confirm ? 0x40FFFFFF : 0x40FFFFFF));
                Paint ring = U.stroke(dialogRemotePressed ? 0xFFFFFFFF : 0xFFEAFFF6, dialogRemotePressed ? 3.5f : 3f);
                U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 17f + e, ring);
            }
        }

        String ellipsize(String s, TextPaint p, float max) {
            if (p.measureText(s) <= max) return s;
            String t = s;
            while (t.length() > 1 && p.measureText(t + "…") > max) t = t.substring(0, t.length() - 1);
            return t + "…";
        }

        void drawUndo(Canvas c) {
            TextPaint mp = U.text(14.5f, 0xFFEDF5F0, U.MED);
            TextPaint ap = U.text(14.5f, COL_JADE_SOFT(), U.BOLD);
            String msg = "已从首页移除「" + undoLabel + "」";
            float mw = mp.measureText(msg), aw = ap.measureText("撤销");
            float w = 24 + mw + 24 + aw + 22, x = (1280 - w) / 2, y = 610;
            U.rr(c, x, y, w, 50, 18, U.fill(0xF2101B17));
            U.rr(c, x, y, w, 50, 18, U.stroke(0x3B4ADEA8, 1));
            c.drawText(msg, x + 24, y + 32, mp);
            float ax = x + 24 + mw + 24;
            U.rr(c, ax - 11, y + 9, aw + 22, 32, 11, U.fill(0x244ADEA8));
            c.drawText("撤销", ax, y + 32, ap);
            rUndoAction.set(x + 24 + mw + 8, y, x + w, y + 50);
        }

        void openConfirm(Tile t) {
            if (t == null) return;
            pendingRemove = t; dialogOpen = true; dialogBtnDown = 0;
            invalidate();
        }

        void removeConfirmed() {
            Tile t = pendingRemove;
            dialogOpen = false; pendingRemove = null;
            dialogRemoteVisible = false; dialogRemotePressed = false;
            if (t != null) {
                boolean removed = DeskPins.setPinned(ctx, t.pkg, t.cls, t.label, false);
                if (removed) {
                    undoPkg = t.pkg; undoCls = t.cls; undoLabel = t.label;
                    undoUntil = SystemClock.uptimeMillis() + 6500;
                    h.postDelayed(new Runnable() { @Override public void run() { invalidate(); } }, 6600);
                    android.util.Log.i("Y700Desk", "unpin confirm " + t.pkg);
                }
            }
            invalidate();
        }

        void undoRemoval() {
            if (undoPkg == null) return;
            DeskPins.setPinned(ctx, undoPkg, undoCls, undoLabel, true);
            undoPkg = null; undoCls = null; undoLabel = null; undoUntil = 0;
            invalidate();
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            fit();
            float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                moved = false; longPressed = false; downUndo = false; dialogBtnDown = 0;
                downX = x; downY = y; downT = ev.getEventTime(); downScroll = scrollX; pressed = null;
                if (remoteVisible || remotePressed || remoteManage || remoteManagePressed || dialogRemoteVisible || dialogRemotePressed) {
                    remoteVisible = false; remotePressed = false;
                    remoteManage = false; remoteManagePressed = false;
                    dialogRemoteVisible = false; dialogRemotePressed = false;
                    invalidate();
                    android.util.Log.i(RTAG, "input mode=touch remote ring OFF");
                }
                if (dialogOpen) {
                    if (rDialogCancel.contains(x, y)) dialogBtnDown = 1;
                    else if (rDialogConfirm.contains(x, y)) dialogBtnDown = 2;
                    return true;
                }
                if (undoPkg != null && SystemClock.uptimeMillis() < undoUntil && rUndoAction.contains(x, y)) {
                    downUndo = true; return true;
                }
                if (rManage.contains(x, y)) { pressed = null; return true; }
                for (Tile t : tiles) if (t.rect.contains(x, y)) { pressed = t; break; }
                if (pressed != null) remoteTile = tiles.indexOf(pressed);
                if (!editMode && !dialogOpen && ctx instanceof DeskActivity)
                    ((DeskActivity) ctx).notifyDeskFingerDown(pressed == null ? -1 : remoteTile);
                h.removeCallbacks(longPressTask);
                if (pressed != null) h.postDelayed(longPressTask, 560);
                return true;
            }
            if (act == MotionEvent.ACTION_MOVE) {
                if (dialogOpen) return true;
                float dx = x - downX, dy = y - downY;
                if (Math.abs(dx) > SLOP || Math.abs(dy) > SLOP) {
                    if (!moved) { moved = true; h.removeCallbacks(longPressTask); }
                }
                if (moved && maxScrollX > 0 && pressed != null) {
                    scrollX = Math.max(0, Math.min(maxScrollX, downScroll + (downX - x)));
                    invalidate();
                }
                return true;
            }
            if (act == MotionEvent.ACTION_UP) {
                h.removeCallbacks(longPressTask);
                if (dialogOpen) {
                    int hit = rDialogCancel.contains(x, y) ? 1 : (rDialogConfirm.contains(x, y) ? 2 : 0);
                    if (hit != 0 && hit == dialogBtnDown) {
                        if (hit == 1) { dialogOpen = false; pendingRemove = null; invalidate(); }
                        else removeConfirmed();
                    }
                    dialogBtnDown = 0;
                    return true;
                }
                if (downUndo) {
                    downUndo = false;
                    if (undoPkg != null && SystemClock.uptimeMillis() < undoUntil && rUndoAction.contains(x, y)) undoRemoval();
                    return true;
                }
                if (longPressed) { pressed = null; return true; }
                if (rManage.contains(x, y) && !moved) {
                    if (!editMode) {
                        if (tiles.isEmpty()) {
                            android.util.Log.i(RTAG, "manage refused: no tiles");
                            if (ctx instanceof DeskActivity) ((DeskActivity) ctx).notifyNoTiles();
                            return true;
                        }
                        editMode = true;
                        remoteManage = false; remoteManagePressed = false;
                        remoteVisible = false; remotePressed = false;
                        android.util.Log.i(RTAG, "enter edit mode by touch manage");
                        invalidate();
                    } else {
                        editMode = false;
                        remoteManage = false; remoteManagePressed = false;
                        remoteVisible = false; remotePressed = false;
                        android.util.Log.i(RTAG, "exit edit mode by touch done");
                        invalidate();
                    }
                    return true;
                }
                Tile t = pressed; pressed = null;
                if (moved) return true;
                if (t != null) {
                    if (editMode) {
                        // 与遥控统一：整理模式下点击图标任意位置（含右上角 X）都进入同一个二次确认移除框。
                        openConfirm(t);
                        android.util.Log.i(RTAG, "edit mode touch ask remove label=" + t.label);
                    } else if (t.rect.contains(x, y)) {
                        Recents.add(ctx, t.pkg, t.cls, t.label);
                        Bridge.send("am -n " + t.pkg + "/" + t.cls);
                        invalidate();
                        if (ctx instanceof DeskActivity) ((DeskActivity) ctx).notifyTileLaunched(t);
                    }
                }
                return true;
            }
            if (act == MotionEvent.ACTION_CANCEL) {
                h.removeCallbacks(longPressTask); pressed = null; dialogBtnDown = 0; downUndo = false; return true;
            }
            return true;
        }

        final Runnable longPressTask = new Runnable() {
            @Override public void run() {
                if (moved || pressed == null) return;
                longPressed = true;
                Tile t = pressed;
                pressed = null;
                // v0.6：长按绝不直接移除，只弹出二次确认（默认取消）
                openConfirm(t);
                android.util.Log.i("Y700Desk", "longpress ask remove " + t.pkg);
            }
        };

        // 桌面持续跟随主屏物理 vsync 节拍标脏；虚拟屏由 SurfaceFlinger 以首屏选择的原生刷新率(30/60/120)派发/合成。
        // 实测仅靠零散 invalidate 时，原生30/60Hz VD 对按键触发的偶发新帧交付很慢；持续标脏后，VD回调稳定在目标值，
        // 按键后的焦点变化下一拍即提交。Mirror 仍每个新帧都提交，不做任何输出限速/跳帧。
        final Runnable tick = new Runnable() {
            @Override public void run() {
                invalidate();
                h.postDelayed(this, 8);
            }
        };

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            h.postDelayed(tick, 8);
        }

        @Override protected void onDetachedFromWindow() {
            h.removeCallbacks(tick);
            super.onDetachedFromWindow();
        }
    }
}
