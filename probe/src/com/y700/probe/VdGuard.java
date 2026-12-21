package com.y700.probe;

import android.app.Activity;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * 虚拟屏活动守卫。
 *
 * 虚拟屏（VirtualDisplay）被销毁后，系统会把其上的 Task 重新挂到默认屏（display 0），
 * 表现为 DeskActivity / PadTestActivity 突然占满平板、盖住本机桌面。
 * 这里让运行在虚拟屏上的 Activity 一旦发现自己在 display 0 上就自我结束，
 * 保证"断开投送 = 平板回到原生桌面"。
 */
public final class VdGuard {
    static final String TAG = "Y700Probe";
    private static final Map<Activity, DisplayManager.DisplayListener> LISTENERS = new WeakHashMap<>();

    private VdGuard() {
    }

    public static void setVdId(int id) {
        log("VdGuard vdId=" + id);
    }

    /** Activity 启动时调用：注册显示变化监听并立即自检一次。 */
    public static void attach(Activity a) {
        check(a);
        try {
            DisplayManager dm = a.getSystemService(DisplayManager.class);
            if (dm == null) return;
            DisplayManager.DisplayListener l = new DisplayManager.DisplayListener() {
                @Override
                public void onDisplayAdded(int displayId) {
                }

                @Override
                public void onDisplayChanged(int displayId) {
                    check(a);
                }

                @Override
                public void onDisplayRemoved(int displayId) {
                    check(a);
                }
            };
            dm.registerDisplayListener(l, new Handler(Looper.getMainLooper()));
            LISTENERS.put(a, l);
        } catch (Throwable t) {
            log("VdGuard attach err " + t);
        }
    }

    /** Activity 销毁时调用：注销监听。 */
    public static void detach(Activity a) {
        DisplayManager.DisplayListener l = LISTENERS.remove(a);
        if (l == null) return;
        try {
            DisplayManager dm = a.getSystemService(DisplayManager.class);
            if (dm != null) dm.unregisterDisplayListener(l);
        } catch (Throwable ignored) {
        }
    }

    /** 核心自检：虚拟屏活动只允许跑在虚拟屏上，落到 display 0 立即结束。 */
    public static void check(Activity a) {
        try {
            if (a == null || a.isFinishing() || a.isDestroyed()) return;
            Display d = a.getDisplay();
            int id = d == null ? -1 : d.getDisplayId();
            if (id == 0) {
                log("VdGuard finish " + a.getClass().getSimpleName() + " (moved to display 0)");
                a.finishAndRemoveTask();
            }
        } catch (Throwable t) {
            log("VdGuard check err " + t);
        }
    }

    static void log(String s) {
        Log.i(TAG, s);
    }
}
