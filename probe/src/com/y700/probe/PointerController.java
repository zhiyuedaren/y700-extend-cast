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

    final MainActivity host;
    final Listener listener;
    final Handler h;
    boolean active, suspended, dragging;
    int W, H;
    float x, y;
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
        step = Math.max(24f, W / 72f);
        active = true;
        suspended = false;
        dragging = false;
        holdDir = -1; streak = 0; lastTapDir = -1;
        okDown = false; okLongFired = false;
        menuDown = false; menuLongFired = false;
        scrollMode = false; scrollHeld = false; scrollTickerRunning = false; voiceDown = false;
        scrollDir = -1; scrollVel = 0f; scrollSum = 0f; scrollEvents = 0;
        h.removeCallbacks(repeatTask);
        h.removeCallbacks(okLongTask);
        h.removeCallbacks(menuLongTask);
        h.removeCallbacks(scrollTick);
        if (host.mirror != null) host.mirror.setPointerStyle(0);
        Log.i(TAG, "POINTER ON app=" + label + " screen=" + W + "x" + H + " start=" + x + "," + y + " step=" + step);
        host.toast("指针模式：方向键移动 · OK点击 · 长按OK拖动");
        // App 启动动画期间焦点未稳，稍后补发 hover，确保系统指针显示出来。
        h.postDelayed(() -> { if (active && !suspended) sendHover("activate"); }, 450);
        h.postDelayed(() -> { if (active && !suspended) sendHover("activate2"); }, 1100);
    }

    void deactivate(String why) {
        if (!active) return;
        h.removeCallbacks(repeatTask);
        h.removeCallbacks(okLongTask);
        h.removeCallbacks(menuLongTask);
        h.removeCallbacks(scrollTick);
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
        if (dragging) {
            sendTouch(android.view.MotionEvent.ACTION_UP, dragDownTime, SystemClock.uptimeMillis());
            dragging = false;
        }
        if (scrollMode) Log.i(TAG, "scroll stop reason=overlay events=" + scrollEvents + " sum=" + String.format(Locale.US, "%.3f", scrollSum));
        scrollMode = false; scrollHeld = false; scrollTickerRunning = false; scrollDir = -1; scrollVel = 0f;
        holdDir = -1; okDown = false; okLongFired = false; menuDown = false; menuLongFired = false;
        suspended = true;
        Bridge.send("input_mode native");
        if (host.mirror != null) host.mirror.clearPointer();
        Log.i(TAG, "POINTER SUSPEND for overlay reason=" + why);
    }

    void resumeAfterOverlay(String why) {
        if (!active || !suspended) return;
        suspended = false;
        Bridge.send("input_mode pointer");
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
        x = Math.max(0f, Math.min(W - 1f, x + dx * dist));
        y = Math.max(0f, Math.min(H - 1f, y + dy * dist));
        sendHover(why);
        if (dragging) sendTouch(android.view.MotionEvent.ACTION_MOVE, dragDownTime, SystemClock.uptimeMillis());
        Log.i(TAG, "pointer move code=" + code + " factor=" + String.format(Locale.US, "%.2f", factor)
                + " -> " + Math.round(x) + "," + Math.round(y) + " dragging=" + dragging + " (" + why + ")");
    }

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
        dragging = true;
        dragDownTime = SystemClock.uptimeMillis();
        sendTouch(android.view.MotionEvent.ACTION_DOWN, dragDownTime, dragDownTime);
        Log.i(TAG, "POINTER DRAG START at " + Math.round(x) + "," + Math.round(y) + " (long OK)");
        host.toast("拖动中：方向键滑动 · 再按OK放下");
    }

    void endDrag(String why) {
        if (!dragging) return;
        sendTouch(android.view.MotionEvent.ACTION_UP, dragDownTime, SystemClock.uptimeMillis());
        dragging = false;
        Log.i(TAG, "POINTER DRAG END at " + Math.round(x) + "," + Math.round(y) + " reason=" + why);
        host.toast("已放下");
    }

    void click() {
        Bridge.send(String.format(Locale.US, "mc %.1f %.1f", x, y));
        Log.i(TAG, "POINTER CLICK at " + Math.round(x) + "," + Math.round(y));
    }

    void enterScrollMode(String source) {
        if (!active || suspended || scrollMode) return;
        if (dragging) endDrag("enter scroll mode");
        h.removeCallbacks(okLongTask);
        h.removeCallbacks(repeatTask);
        okDown = false; okLongFired = false; holdDir = -1; streak = 0;
        scrollMode = true; scrollHeld = false; scrollTickerRunning = false;
        scrollDir = -1; scrollVel = 0f; scrollSum = 0f; scrollEvents = 0;
        if (host.mirror != null) host.mirror.setPointerStyle(1);
        Log.i(TAG, "SCROLL MODE ON source=" + source + " at=" + Math.round(x) + "," + Math.round(y));
        host.toast("滚动模式：按住上下键平滑滚动 · 返回/语音键退出");
    }

    void exitScrollMode(String source) {
        if (!scrollMode) return;
        stopScroll("exit_" + source);
        scrollMode = false; scrollHeld = false;
        if (host.mirror != null) host.mirror.setPointerStyle(0);
        Log.i(TAG, "SCROLL MODE OFF source=" + source);
        host.toast("已退出滚动模式");
    }

    void toggleScrollMode(String source) {
        if (scrollMode) exitScrollMode(source);
        else enterScrollMode(source);
    }

    void stopScroll(String why) {
        boolean was = scrollTickerRunning || scrollDir >= 0;
        h.removeCallbacks(scrollTick);
        scrollTickerRunning = false; scrollHeld = false; scrollDir = -1; scrollVel = 0f;
        if (was) Log.i(TAG, "scroll stop reason=" + why + " events=" + scrollEvents + " sum=" + String.format(Locale.US, "%.3f", scrollSum));
    }

    void startScrollHold(int dir, String why) {
        if (!scrollMode || !active || suspended) return;
        boolean restart = !scrollHeld || scrollDir != dir;
        scrollDir = dir;
        if (restart) {
            scrollVel = SCROLL_START;
            scrollSum = 0f;
            scrollEvents = 0;
        }
        scrollHeld = true;
        Log.i(TAG, "scroll hold start dir=" + (dir == 103 ? "UP" : "DOWN") + " why=" + why + " at=" + Math.round(x) + "," + Math.round(y));
        if (!scrollTickerRunning) {
            scrollTickerRunning = true;
            h.removeCallbacks(scrollTick);
            h.postDelayed(scrollTick, 0L);
        }
    }

    void releaseScrollHold(int dir) {
        if (!scrollMode || !scrollHeld || scrollDir != dir) return;
        scrollHeld = false;
        Log.i(TAG, "scroll release -> inertia dir=" + (dir == 103 ? "UP" : "DOWN") + " v=" + String.format(Locale.US, "%.4f", scrollVel));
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
            // Up(raw103)显示上方内容→滚轮正方向；Down(raw108)往下浏览→滚轮负方向。x/y为当前指针位置。
            float v = scrollDir == 103 ? scrollVel : -scrollVel;
            Bridge.sendQuiet(String.format(Locale.US, "ms %.1f %.1f %.4f 0", x, y, v));
            scrollEvents++;
            scrollSum += scrollVel;
            if (scrollEvents == 1) {
                Log.i(TAG, "scroll tick first v=" + String.format(Locale.US, "%.4f", v) + " at=" + Math.round(x) + "," + Math.round(y) + " interval=" + SCROLL_TICK_MS + "ms");
            }
            h.postDelayed(this, SCROLL_TICK_MS);
        }
    };

    boolean handleDir(int code, int value) {
        if (scrollMode) {
            if (code == 103 || code == 108) {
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
        if (code == 139) return handleMenu(value);
        if (code == 115) { if (value == 1) Bridge.send("key 24 0"); return true; }
        if (code == 114) { if (value == 1) Bridge.send("key 25 0"); return true; }
        if (code == 113) { if (value == 1) Bridge.send("key 164 0"); return true; }
        return true;
    }
}
