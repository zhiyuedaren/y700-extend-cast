package com.y700.probe;

import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.Locale;

/**
 * 万能指针 v0：实体普通遥控器 → root 独占采集 → 本控制器。
 *   方向键：移动屏幕上的系统鼠标指针，单击一步，按住连续移动并加速；
 *   OK 短按：在指针位置鼠标左键单击；
 *   OK 长按约450ms：进入“拖动锁”，方向键移动指针同时以合成触摸拖动内容；再按一次 OK 放下；
 *   Back：拖动中先取消拖动，否则转发系统 Back；
 *   短按 MENU：给 App 自己的菜单；长按 MENU：仍走全局“运行中”任务栏。
 * 指针使用 Injector 原生 SOURCE_MOUSE 光标（VD 与投送画面同步），拖动使用 SOURCE_TOUCHSCREEN，保证列表滑动按触摸语义处理。
 */
final class PointerController {
    interface Listener {
        void onPointerShortMenu();
        void onPointerMenuLong();
    }

    static final String TAG = "Y700Pointer";
    static final long OK_LONG_MS = 450L;
    static final long MENU_LONG_MS = 560L;
    static final int RAW_VOICE_F5 = 63;
    // 滚动模式：约60Hz高频小步滚轮，按下逐渐加速，松开后短暂惯性滑行；数值已在网易爆米花上实测可平滑累计与反向恢复。
    static final long SCROLL_TICK_MS = 16L;
    static final float SCROLL_START = 0.022f;
    static final float SCROLL_ACC = 0.0032f;
    static final float SCROLL_MAX = 0.095f;
    static final float SCROLL_COAST = 0.88f;
    static final float SCROLL_MIN = 0.004f;
    // 普通指针平滑跟随：方向键只移动目标点，显示位置约60Hz插值追上目标，点击/拖动前先落点。
    static final long POINTER_TICK_MS = 16L;
    static final float POINTER_FOLLOW = 0.48f;
    // 横向电影栏用合成触摸：原生ViewPager会对横向滚轮响应并切Tab；触摸拖动只由指针所在横向RecyclerView消费。
    static final long POINTER_HIDE_MS = 5000L;
    static final long HZ_TICK_MS = 16L;
    static final float HZ_START_SPEED = 650f;   // px/s
    static final float HZ_ACC = 2800f;          // px/s^2
    static final float HZ_MAX_SPEED = 3650f;    // px/s
    static final float HZ_ANCHOR_LOW = 0.28f;   // 向右滚：手指从右侧向左滑
    static final float HZ_ANCHOR_HIGH = 0.72f;  // 向左滚：手指从左侧向右滑
    static final float HZ_EDGE_LOW = 0.12f;
    static final float HZ_EDGE_HIGH = 0.88f;

    final MainActivity host;
    final Listener listener;
    final Handler h;
    boolean active, suspended, dragging;
    int W, H;
    float x, y, targetX, targetY;
    boolean moveAnimRunning;
    int animFrames = 0;
    long animStartUptime = 0L;
    float step;
    int holdDir = -1;
    int repeatCount = 0;
    int lastTapDir = -1;
    long lastTapAt = 0L;
    int streak = 0;
    boolean okDown, okLongFired;
    boolean menuDown, menuLongFired;
    long dragDownTime = 0L;
    boolean scrollMode, scrollHeld, scrollTickerRunning, voiceDown;
    int scrollDir = -1;
    float scrollVel = 0f, scrollSum = 0f;
    int scrollEvents = 0;
    boolean pointerShown;
    long lastPointerActivity = 0L, pointerHiddenAt = 0L;
    boolean hzActive, hzHeld, hzRestartPending, hzTickerRunning;
    int hzDir = -1, hzMoves = 0, hzCycles = 0;
    long hzDownTime = 0L;
    float hzX = 0f, hzY = 0f, hzSpeed = 0f, hzDist = 0f;

    PointerController(MainActivity host, Listener listener) {
        this.host = host;
        this.listener = listener;
        this.h = host.h;
    }

    void activate(String label) {
        if (active) deactivate("reactivate");
        W = host.mirror != null ? host.mirror.W : (host.resolutionIdx == 2 ? 3840 : (host.resolutionIdx == 1 ? 1920 : 2560));
        H = host.mirror != null ? host.mirror.H : (host.resolutionIdx == 2 ? 2160 : (host.resolutionIdx == 1 ? 1080 : 1440));
        x = W / 2f;
        y = H / 2f;
        targetX = x; targetY = y; moveAnimRunning = false;
        step = Math.max(24f, W / 72f);
        active = true;
        suspended = false;
        dragging = false;
        holdDir = -1; streak = 0; lastTapDir = -1;
        okDown = false; okLongFired = false;
        menuDown = false; menuLongFired = false;
        scrollMode = false; scrollHeld = false; scrollTickerRunning = false; voiceDown = false;
        scrollDir = -1; scrollVel = 0f; scrollSum = 0f; scrollEvents = 0;
        hzActive = false; hzHeld = false; hzRestartPending = false; hzTickerRunning = false; hzDir = -1;
        hzMoves = 0; hzCycles = 0; hzSpeed = 0f; hzDist = 0f;
        h.removeCallbacks(repeatTask);
        h.removeCallbacks(okLongTask);
        h.removeCallbacks(menuLongTask);
        h.removeCallbacks(scrollTick);
        h.removeCallbacks(hzTick);
        h.removeCallbacks(pointerAnimTick);
        h.removeCallbacks(pointerHideTask);
        pointerShown = false; lastPointerActivity = 0L; pointerHiddenAt = 0L;
        if (host.mirror != null) host.mirror.setPointerStyle(0);
        Log.i(TAG, "POINTER ON app=" + label + " screen=" + W + "x" + H + " start=" + x + "," + y + " step=" + step);
        host.pointerHint("指针模式：方向键移动 · OK点击");
        pointerActivity("activate");
        // App 启动动画期间焦点未稳，稍后补发 hover；这些补发不延长5秒空闲计时。
        h.postDelayed(() -> { if (active && !suspended) sendHover("activate"); }, 450);
        h.postDelayed(() -> { if (active && !suspended) sendHover("activate2"); }, 1100);
    }

    /** 任一次指针操作重置5秒空闲隐藏计时；隐藏后首次操作立即在原位重新显示。 */
    void pointerActivity(String why) {
        if (!active || suspended) return;
        long now = SystemClock.uptimeMillis();
        lastPointerActivity = now;
        if (!pointerShown) {
            long hiddenFor = pointerHiddenAt > 0L ? now - pointerHiddenAt : -1L;
            pointerShown = true;
            if (host.mirror != null) {
                host.mirror.setPointerStyle(scrollMode ? 1 : 0);
                host.mirror.setPointerVisible(true);
            }
            Log.i(TAG, "pointer SHOW reason=" + why + (hiddenFor >= 0L ? " after_hidden_ms=" + hiddenFor : "") + " at=" + Math.round(x) + "," + Math.round(y));
        }
        h.removeCallbacks(pointerHideTask);
        h.postDelayed(pointerHideTask, POINTER_HIDE_MS);
    }

    final Runnable pointerHideTask = new Runnable() {
        @Override public void run() {
            if (!active || suspended || !pointerShown) return;
            long now = SystemClock.uptimeMillis();
            pointerShown = false;
            pointerHiddenAt = now;
            if (host.mirror != null) host.mirror.setPointerVisible(false);
            Log.i(TAG, "pointer HIDE idle_ms=" + (now - lastPointerActivity) + " timeout_ms=" + POINTER_HIDE_MS
                    + " at=" + Math.round(x) + "," + Math.round(y));
        }
    };

    void deactivate(String why) {
        if (!active) return;
        h.removeCallbacks(repeatTask);
        h.removeCallbacks(okLongTask);
        h.removeCallbacks(menuLongTask);
        h.removeCallbacks(scrollTick);
        h.removeCallbacks(hzTick);
        h.removeCallbacks(pointerAnimTick);
        h.removeCallbacks(pointerHideTask);
        pointerShown = false; pointerHiddenAt = 0L;
        moveAnimRunning = false;
        abortHorizontal("pointer_off");
        if (dragging) {
            sendTouch(android.view.MotionEvent.ACTION_UP, dragDownTime, SystemClock.uptimeMillis());
            dragging = false;
        }
        if (scrollMode) Log.i(TAG, "scroll stop reason=pointer_off events=" + scrollEvents + " sum=" + String.format(Locale.US, "%.3f", scrollSum));
        active = false; suspended = false; dragging = false;
        holdDir = -1; okDown = false; okLongFired = false; menuDown = false; menuLongFired = false;
        scrollMode = false; scrollHeld = false; scrollTickerRunning = false; voiceDown = false; scrollDir = -1; scrollVel = 0f;
        if (host.mirror != null) host.mirror.clearPointer();
        Log.i(TAG, "POINTER OFF reason=" + why);
    }

    /** 长按 MENU 等宿主浮层出现时先释放独占抓取，让实体键按正常系统路径操作浮层；关闭后恢复。 */
    void suspendForOverlay(String why) {
        if (!active || suspended) return;
        h.removeCallbacks(repeatTask);
        h.removeCallbacks(okLongTask);
        h.removeCallbacks(menuLongTask);
        h.removeCallbacks(scrollTick);
        h.removeCallbacks(hzTick);
        h.removeCallbacks(pointerAnimTick);
        h.removeCallbacks(pointerHideTask);
        pointerShown = false; pointerHiddenAt = 0L;
        moveAnimRunning = false;
        targetX = x; targetY = y;
        abortHorizontal("overlay");
        if (dragging) {
            sendTouch(android.view.MotionEvent.ACTION_UP, dragDownTime, SystemClock.uptimeMillis());
            dragging = false;
        }
        if (scrollMode) Log.i(TAG, "scroll stop reason=overlay events=" + scrollEvents + " sum=" + String.format(Locale.US, "%.3f", scrollSum));
        scrollMode = false; scrollHeld = false; scrollTickerRunning = false; scrollDir = -1; scrollVel = 0f;
        holdDir = -1; okDown = false; okLongFired = false; menuDown = false; menuLongFired = false;
        suspended = true;
        // 保持root守护对遥控器的捕获：任务浮层期间原始键仍回传宿主，绝不能释放后让实体键落到下层VD App。
        if (host.mirror != null) host.mirror.clearPointer();
        Log.i(TAG, "POINTER SUSPEND for overlay reason=" + why);
    }

    void resumeAfterOverlay(String why) {
        if (!active || !suspended) return;
        suspended = false;
        // 守护捕获在浮层期间一直保持，关闭后无需重新disable设备，继续由本控制器消费原始键。
        pointerActivity("resume");
        h.postDelayed(() -> { if (active && !suspended) sendHover("resume"); }, 180);
        Log.i(TAG, "POINTER RESUME after overlay reason=" + why);
    }

    void sendHover(String why) {
        Bridge.send(String.format(Locale.US, "mm %.1f %.1f", x, y));
        if (host.mirror != null) host.mirror.setPointer(x, y);
        Log.i(TAG, "pointer hover " + Math.round(x) + "," + Math.round(y) + " (" + why + ")");
    }

    void sendTouch(int action, long downTime, long eventTime) {
        Bridge.send(String.format(Locale.US, "mt %d 0 %d %d 1 %.1f %.1f 0", action, downTime, eventTime, x, y));
    }

    void moveBy(int code, float factor, String why) {
        float dx = 0f, dy = 0f;
        if (code == 103) dy = -1f;       // KEY_UP
        else if (code == 108) dy = 1f;   // KEY_DOWN
        else if (code == 105) dx = -1f;  // KEY_LEFT
        else if (code == 106) dx = 1f;   // KEY_RIGHT
        else return;
        float dist = step * factor;
        pointerActivity("move_" + why);
        targetX = Math.max(0f, Math.min(W - 1f, targetX + dx * dist));
        targetY = Math.max(0f, Math.min(H - 1f, targetY + dy * dist));
        Log.i(TAG, "pointer target code=" + code + " factor=" + String.format(Locale.US, "%.2f", factor)
                + " -> " + Math.round(targetX) + "," + Math.round(targetY) + " dragging=" + dragging + " (" + why + ")");
        if (!moveAnimRunning) {
            moveAnimRunning = true;
            animFrames = 0;
            animStartUptime = SystemClock.uptimeMillis();
            h.removeCallbacks(pointerAnimTick);
            h.postDelayed(pointerAnimTick, 0L);
        }
    }

    void emitPointer(boolean touchMove) {
        pointerActivity("pointer_emit");
        Bridge.sendQuiet(String.format(Locale.US, "mm %.1f %.1f", x, y));
        if (host.mirror != null) host.mirror.setPointer(x, y);
        if (touchMove && dragging) sendTouch(android.view.MotionEvent.ACTION_MOVE, dragDownTime, SystemClock.uptimeMillis());
    }

    /** 点击/进入滚动/开始拖动前，把显示位置落到最终目标，避免平滑跟随途中产生坐标偏差。 */
    void settlePointer(String why) {
        h.removeCallbacks(pointerAnimTick);
        moveAnimRunning = false;
        boolean changed = Math.abs(targetX - x) > 0.01f || Math.abs(targetY - y) > 0.01f;
        x = targetX; y = targetY;
        if (changed) {
            emitPointer(false);
            Log.i(TAG, "pointer settle " + Math.round(x) + "," + Math.round(y) + " reason=" + why);
        }
    }

    final Runnable pointerAnimTick = new Runnable() {
        @Override public void run() {
            if (!active || suspended) {
                moveAnimRunning = false;
                return;
            }
            float dx = targetX - x, dy = targetY - y;
            if (Math.abs(dx) < 0.45f && Math.abs(dy) < 0.45f) {
                x = targetX; y = targetY; moveAnimRunning = false;
                emitPointer(true);
                Log.i(TAG, "pointer settle " + Math.round(x) + "," + Math.round(y) + " reason=follow_done frames=" + animFrames
                        + " ms=" + (SystemClock.uptimeMillis() - animStartUptime));
                return;
            }
            x += dx * POINTER_FOLLOW;
            y += dy * POINTER_FOLLOW;
            animFrames++;
            if (animFrames <= 2) Log.i(TAG, "pointer anim frame=" + animFrames + " -> " + String.format(Locale.US, "%.1f,%.1f", x, y));
            emitPointer(true);
            h.postDelayed(this, POINTER_TICK_MS);
        }
    };

    final Runnable repeatTask = new Runnable() {
        @Override public void run() {
            if (!active || suspended || holdDir < 0) return;
            repeatCount++;
            float factor = 1f + Math.min(repeatCount, 10) * 0.15f;
            moveBy(holdDir, factor, "hold-repeat-" + repeatCount);
            h.postDelayed(this, 55);
        }
    };

    final Runnable okLongTask = new Runnable() {
        @Override public void run() {
            if (!active || suspended || !okDown || dragging) return;
            okLongFired = true;
            beginDrag();
        }
    };

    final Runnable menuLongTask = new Runnable() {
        @Override public void run() {
            if (!active || suspended || !menuDown) return;
            menuLongFired = true;
            Log.i(TAG, "pointer raw MENU long -> global running tasks");
            listener.onPointerMenuLong();
        }
    };

    void beginDrag() {
        if (dragging) return;
        pointerActivity("begin_drag");
        settlePointer("begin_drag");
        dragging = true;
        dragDownTime = SystemClock.uptimeMillis();
        sendTouch(android.view.MotionEvent.ACTION_DOWN, dragDownTime, dragDownTime);
        Log.i(TAG, "POINTER DRAG START at " + Math.round(x) + "," + Math.round(y) + " (long OK)");
        host.pointerHint("拖动中：方向键滑动 · OK放下");
    }

    void endDrag(String why) {
        if (!dragging) return;
        pointerActivity("end_drag");
        sendTouch(android.view.MotionEvent.ACTION_UP, dragDownTime, SystemClock.uptimeMillis());
        dragging = false;
        Log.i(TAG, "POINTER DRAG END at " + Math.round(x) + "," + Math.round(y) + " reason=" + why);
        host.pointerHint("已放下");
    }

    void click() {
        pointerActivity("click");
        settlePointer("click");
        Bridge.send(String.format(Locale.US, "mc %.1f %.1f", x, y));
        Log.i(TAG, "POINTER CLICK at " + Math.round(x) + "," + Math.round(y));
    }

    void enterScrollMode(String source) {
        if (!active || suspended || scrollMode) return;
        if (dragging) endDrag("enter scroll mode");
        settlePointer("enter_scroll");
        h.removeCallbacks(okLongTask);
        h.removeCallbacks(repeatTask);
        okDown = false; okLongFired = false; holdDir = -1; streak = 0;
        scrollMode = true; scrollHeld = false; scrollTickerRunning = false;
        scrollDir = -1; scrollVel = 0f; scrollSum = 0f; scrollEvents = 0;
        pointerActivity("enter_scroll");
        if (host.mirror != null) host.mirror.setPointerStyle(1);
        Log.i(TAG, "SCROLL MODE ON source=" + source + " at=" + Math.round(x) + "," + Math.round(y));
        host.pointerHint("滚动模式：方向键滚动 · 返回/语音退出");
    }

    void exitScrollMode(String source) {
        if (!scrollMode) return;
        stopScroll("exit_" + source);
        scrollMode = false; scrollHeld = false;
        pointerActivity("exit_scroll");
        if (host.mirror != null) host.mirror.setPointerStyle(0);
        Log.i(TAG, "SCROLL MODE OFF source=" + source);
        host.pointerHint("已退出滚动模式");
    }

    void toggleScrollMode(String source) {
        if (scrollMode) exitScrollMode(source);
        else enterScrollMode(source);
    }

    void sendScrollTouch(int action, long downTime, long eventTime, float tx, float ty) {
        Bridge.sendQuiet(String.format(Locale.US, "mt %d 0 %d %d 1 %.1f %.1f 0", action, downTime, eventTime, tx, ty));
    }

    void hzBeginGesture(boolean restart, String why) {
        pointerActivity("hscroll_down");
        long now = SystemClock.uptimeMillis();
        hzY = y;
        hzX = hzDir == 106 ? W * HZ_ANCHOR_HIGH : W * HZ_ANCHOR_LOW;
        hzDownTime = now;
        sendScrollTouch(android.view.MotionEvent.ACTION_DOWN, hzDownTime, now, hzX, hzY);
        hzActive = true;
        Log.i(TAG, "hscroll touch DOWN dir=" + scrollDirName(hzDir) + " anchor=" + Math.round(hzX) + "," + Math.round(hzY)
                + " speed=" + Math.round(hzSpeed) + (restart ? " restart=1" : "") + " why=" + why);
    }

    void startHorizontalHold(int dir, String why) {
        if (!scrollMode || !active || suspended) return;
        if (hzActive || hzRestartPending || hzTickerRunning) abortHorizontal("switch_dir");
        hzDir = dir; hzHeld = true; hzRestartPending = false; hzTickerRunning = true;
        hzSpeed = HZ_START_SPEED; hzDist = 0f; hzMoves = 0; hzCycles = 0;
        hzY = y;
        hzBeginGesture(false, why);
        h.removeCallbacks(hzTick);
        h.postDelayed(hzTick, HZ_TICK_MS);
    }

    void releaseHorizontalHold(int dir) {
        if (hzDir != dir || !hzHeld) return;
        pointerActivity("hscroll_release");
        hzHeld = false;
        h.removeCallbacks(hzTick);
        hzTickerRunning = false;
        if (hzActive) {
            long now = SystemClock.uptimeMillis();
            if (hzDist < 32f) {
                // 极短按键也要越过触摸滑动阈值，避免把滚动键误识别成点击卡片。
                float sign = hzDir == 106 ? -1f : 1f;
                hzX += sign * (32f - hzDist);
                hzDist = 32f;
                hzMoves++;
                sendScrollTouch(android.view.MotionEvent.ACTION_MOVE, hzDownTime, now, hzX, hzY);
            }
            sendScrollTouch(android.view.MotionEvent.ACTION_UP, hzDownTime, SystemClock.uptimeMillis(), hzX, hzY);
            Log.i(TAG, "hscroll release -> native fling dir=" + scrollDirName(hzDir) + " speed=" + Math.round(hzSpeed)
                    + " moves=" + hzMoves + " dist=" + Math.round(hzDist) + " cycles=" + hzCycles);
        } else {
            Log.i(TAG, "hscroll release during restart gap dir=" + scrollDirName(hzDir) + " speed=" + Math.round(hzSpeed)
                    + " dist=" + Math.round(hzDist) + " cycles=" + hzCycles);
        }
        hzActive = false; hzRestartPending = false; hzDir = -1;
    }

    void abortHorizontal(String why) {
        boolean was = hzActive || hzRestartPending || hzTickerRunning;
        h.removeCallbacks(hzTick);
        hzTickerRunning = false; hzRestartPending = false; hzHeld = false;
        if (hzActive) {
            long now = SystemClock.uptimeMillis();
            sendScrollTouch(android.view.MotionEvent.ACTION_UP, hzDownTime, now, hzX, hzY);
            hzActive = false;
        }
        hzDir = -1;
        if (was) Log.i(TAG, "hscroll stop reason=" + why + " moves=" + hzMoves + " dist=" + Math.round(hzDist) + " cycles=" + hzCycles);
    }

    final Runnable hzTick = new Runnable() {
        @Override public void run() {
            if (!active || suspended || !scrollMode || (!hzActive && !hzRestartPending)) {
                hzTickerRunning = false;
                return;
            }
            if (hzRestartPending) {
                hzRestartPending = false;
                hzBeginGesture(true, "continue_hold");
                h.postDelayed(this, HZ_TICK_MS);
                return;
            }
            long now = SystemClock.uptimeMillis();
            pointerActivity("hscroll_move");
            float dt = HZ_TICK_MS / 1000f;
            if (hzHeld) hzSpeed = Math.min(HZ_MAX_SPEED, hzSpeed + HZ_ACC * dt);
            float delta = hzSpeed * dt;
            boolean right = hzDir == 106;
            float edge = right ? W * HZ_EDGE_LOW : W * HZ_EDGE_HIGH;
            float nx = hzX + (right ? -delta : delta);
            boolean hit = right ? nx <= edge : nx >= edge;
            if (hit) nx = edge;
            hzDist += Math.abs(nx - hzX);
            hzX = nx;
            hzMoves++;
            sendScrollTouch(android.view.MotionEvent.ACTION_MOVE, hzDownTime, now, hzX, hzY);
            if (hit && hzHeld) {
                sendScrollTouch(android.view.MotionEvent.ACTION_UP, hzDownTime, SystemClock.uptimeMillis(), hzX, hzY);
                hzCycles++;
                hzActive = false;
                hzRestartPending = true;
                if (hzCycles == 1 || hzCycles % 4 == 0) {
                    Log.i(TAG, "hscroll swipe segment dir=" + scrollDirName(hzDir) + " cycle=" + hzCycles + " speed=" + Math.round(hzSpeed)
                            + " moves=" + hzMoves + " dist=" + Math.round(hzDist));
                }
            }
            h.postDelayed(this, HZ_TICK_MS);
        }
    };

    void stopScroll(String why) {
        boolean was = scrollTickerRunning || scrollDir >= 0;
        boolean hzWas = hzActive || hzRestartPending || hzTickerRunning;
        if (hzWas) abortHorizontal(why);
        h.removeCallbacks(scrollTick);
        scrollTickerRunning = false; scrollHeld = false; scrollDir = -1; scrollVel = 0f;
        if (was) Log.i(TAG, "scroll stop reason=" + why + " events=" + scrollEvents + " sum=" + String.format(Locale.US, "%.3f", scrollSum));
    }

    String scrollDirName(int dir) {
        if (dir == 103) return "UP";
        if (dir == 108) return "DOWN";
        if (dir == 105) return "LEFT";
        if (dir == 106) return "RIGHT";
        return "?";
    }

    boolean isScrollDirection(int code) {
        return code == 103 || code == 108 || code == 105 || code == 106;
    }

    void startScrollHold(int dir, String why) {
        if (!scrollMode || !active || suspended) return;
        if (dir == 105 || dir == 106) {
            startHorizontalHold(dir, why);
            return;
        }
        boolean restart = !scrollHeld || scrollDir != dir;
        scrollDir = dir;
        if (restart) {
            scrollVel = SCROLL_START;
            scrollSum = 0f;
            scrollEvents = 0;
        }
        scrollHeld = true;
        Log.i(TAG, "scroll hold start dir=" + scrollDirName(dir) + " why=" + why + " at=" + Math.round(x) + "," + Math.round(y));
        if (!scrollTickerRunning) {
            scrollTickerRunning = true;
            h.removeCallbacks(scrollTick);
            h.postDelayed(scrollTick, 0L);
        }
    }

    void releaseScrollHold(int dir) {
        if (!scrollMode) return;
        if (dir == 105 || dir == 106) {
            releaseHorizontalHold(dir);
            return;
        }
        if (!scrollHeld || scrollDir != dir) return;
        scrollHeld = false;
        Log.i(TAG, "scroll release -> inertia dir=" + scrollDirName(dir) + " v=" + String.format(Locale.US, "%.4f", scrollVel));
    }

    final Runnable scrollTick = new Runnable() {
        @Override public void run() {
            if (!active || suspended || !scrollMode || scrollDir < 0) {
                scrollTickerRunning = false;
                return;
            }
            if (scrollHeld) {
                scrollVel = Math.min(SCROLL_MAX, scrollVel + SCROLL_ACC);
            } else {
                scrollVel *= SCROLL_COAST;
                if (scrollVel < SCROLL_MIN) {
                    stopScroll("inertia_end");
                    return;
                }
            }
            // 竖向仍用原生滚轮：AXIS_VSCROLL负值向下/后续内容，正值返回上方。
            // 横向不走h轴滚轮：那会让网易爆米花外层ViewPager/Tab和内部电影行同时滚动；横摇由hzTick合成触摸只拖指针所在电影行。
            float v = scrollDir == 103 ? scrollVel : -scrollVel;
            pointerActivity("wheel_scroll");
            Bridge.sendQuiet(String.format(Locale.US, "ms %.1f %.1f %.4f 0", x, y, v));
            scrollEvents++;
            scrollSum += scrollVel;
            if (scrollEvents == 1) {
                Log.i(TAG, "scroll tick first dir=" + scrollDirName(scrollDir) + " v=" + String.format(Locale.US, "%.4f", v)
                        + " at=" + Math.round(x) + "," + Math.round(y) + " interval=" + SCROLL_TICK_MS + "ms");
            }
            h.postDelayed(this, SCROLL_TICK_MS);
        }
    };

    boolean handleDir(int code, int value) {
        if (scrollMode) {
            if (isScrollDirection(code)) {
                if (value == 1) startScrollHold(code, "dpad");
                else if (value == 0) releaseScrollHold(code);
            }
            return true;
        }
        if (value == 1) {
            long now = SystemClock.uptimeMillis();
            if (code == lastTapDir && now - lastTapAt < 220L) streak++;
            else streak = 0;
            lastTapDir = code;
            lastTapAt = now;
            holdDir = code;
            repeatCount = 0;
            h.removeCallbacks(repeatTask);
            float factor = 1f + Math.min(streak, 8) * 0.12f;
            moveBy(code, factor, "down");
            h.postDelayed(repeatTask, 300);
            return true;
        }
        if (value == 0) {
            if (holdDir == code) {
                holdDir = -1;
                h.removeCallbacks(repeatTask);
            }
            return true;
        }
        return true;
    }

    boolean handleOk(int value) {
        if (scrollMode) {
            // 滚动模式只做滚动；OK 不点击/不进入拖动，避免滚动时误触。
            okDown = false;
            return true;
        }
        if (value == 1) {
            if (dragging) {
                // 再按一次 OK：放下拖动；这次按下不再触发普通点击。
                endDrag("OK drop");
                okDown = false;
                return true;
            }
            if (!okDown) {
                okDown = true;
                okLongFired = false;
                h.removeCallbacks(okLongTask);
                h.postDelayed(okLongTask, OK_LONG_MS);
            }
            return true;
        }
        if (value == 0) {
            if (!okDown) return true;
            h.removeCallbacks(okLongTask);
            okDown = false;
            if (dragging) {
                // 长按已进入拖动锁，本次抬手只结束长按判定，拖动继续。
                okLongFired = false;
                return true;
            }
            if (!okLongFired) click();
            okLongFired = false;
            return true;
        }
        return true;
    }

    boolean handleMenu(int value) {
        if (value == 1) {
            if (!menuDown) {
                menuDown = true;
                menuLongFired = false;
                h.removeCallbacks(menuLongTask);
                h.postDelayed(menuLongTask, MENU_LONG_MS);
            }
            return true;
        }
        if (value == 0) {
            if (!menuDown) return true;
            h.removeCallbacks(menuLongTask);
            menuDown = false;
            if (menuLongFired) {
                menuLongFired = false;
            } else {
                Log.i(TAG, "pointer raw MENU short -> app menu");
                listener.onPointerShortMenu();
            }
            return true;
        }
        return true;
    }

    /** 守护在 pointer 模式独占抓取时回传的 Linux evdev key code/value；返回 true 表示已消费。 */
    boolean handleRawKey(int code, int value) {
        if (!active || suspended) return false;
        if (value == 1 && code != 102 && code != 172) pointerActivity("raw_key_" + code);
        if (code == 102 || code == 172) return true; // HOME/HOMEPAGE 由 remoteHomeReceiver 全局处理
        if (code == RAW_VOICE_F5) {
            if (value == 1) {
                if (!voiceDown) {
                    voiceDown = true;
                    toggleScrollMode("voice_key_F5");
                }
            } else if (value == 0) {
                voiceDown = false;
            }
            return true;
        }
        if (code == 103 || code == 108 || code == 105 || code == 106) return handleDir(code, value);
        if (code == 28) return handleOk(value);
        if (code == 158) {
            if (value == 1) {
                if (scrollMode) exitScrollMode("Back");
                else if (dragging) endDrag("Back cancel drag");
                else Bridge.send("key 4 0");
            }
            return true;
        }
        if (code == 139 || code == 127) return handleMenu(value); // KEY_MENU / 实际小米遥控器菜单键 KEY_COMPOSE(127)
        if (code == 115) { if (value == 1) Bridge.send("key 24 0"); return true; }
        if (code == 114) { if (value == 1) Bridge.send("key 25 0"); return true; }
        if (code == 113) { if (value == 1) Bridge.send("key 164 0"); return true; }
        return true;
    }
}
