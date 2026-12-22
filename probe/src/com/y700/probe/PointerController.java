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
        h.removeCallbacks(repeatTask);
        h.removeCallbacks(okLongTask);
        h.removeCallbacks(menuLongTask);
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
        if (dragging) {
            sendTouch(android.view.MotionEvent.ACTION_UP, dragDownTime, SystemClock.uptimeMillis());
            dragging = false;
        }
        active = false; suspended = false; dragging = false;
        holdDir = -1; okDown = false; okLongFired = false; menuDown = false; menuLongFired = false;
        if (host.mirror != null) host.mirror.clearPointer();
        Log.i(TAG, "POINTER OFF reason=" + why);
    }

    /** 长按 MENU 等宿主浮层出现时先释放独占抓取，让实体键按正常系统路径操作浮层；关闭后恢复。 */
    void suspendForOverlay(String why) {
        if (!active || suspended) return;
        h.removeCallbacks(repeatTask);
        h.removeCallbacks(okLongTask);
        h.removeCallbacks(menuLongTask);
        if (dragging) {
            sendTouch(android.view.MotionEvent.ACTION_UP, dragDownTime, SystemClock.uptimeMillis());
            dragging = false;
        }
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

    boolean handleDir(int code, int value) {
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
        if (code == 103 || code == 108 || code == 105 || code == 106) return handleDir(code, value);
        if (code == 28) return handleOk(value);
        if (code == 158) {
            if (value == 1) {
                if (dragging) endDrag("Back cancel drag");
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
