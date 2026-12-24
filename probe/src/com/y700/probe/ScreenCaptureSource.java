package com.y700.probe;

import android.content.Context;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * 守护侧（root app_process）外接屏抓帧源：只负责 ScreenCapture.captureDisplay，
 * 不持有任何 App 的 Surface、不创建任何抓帧线程、不做绘制（拉取式，App 来一帧抓一帧）。
 *
 * 底层按 displayId 缓存 physicalDisplayId -> displayToken（SurfaceFlingerAIDL transact 7）
 * 与当前 (w,h) 对应的 DisplayCaptureArgs；尺寸变化只换 capArgs，异常/拔线时自动失效 token 下次重取。
 */
public final class ScreenCaptureSource {
    static final String TAG = "Y700ExtCap";
    private static final Object LOCK = new Object();

    /** 回显上限：平板物理屏 16:9 区域（3040x1710）。 */
    static final int MAX_CAP_W = 3040;
    static final int MAX_CAP_H = 1710;

    public static final class Frame {
        public HardwareBuffer hb;
        public ColorSpace cs;
        public boolean secure;
        public long capMs;
        public String err;
    }

    private static final class Entry {
        long physicalId = -1;
        IBinder token;
        Object capArgs;
        int capW = -1, capH = -1;
    }

    private static final Map<Integer, Entry> ENTRIES = new HashMap<>();

    private static Class<?> scCls, dcaCls, bCls, shbCls;
    private static Constructor<?> bCtor;
    private static Method mSetSize, mBuild, mCapDisplay, mGetHb, mGetCs, mSecure;
    private static boolean reflectReady;

    private ScreenCaptureSource() { }

    private static synchronized boolean ensureReflect() {
        if (reflectReady) return true;
        try {
            scCls = Class.forName("android.window.ScreenCapture");
            dcaCls = Class.forName("android.window.ScreenCapture$DisplayCaptureArgs");
            bCls = Class.forName("android.window.ScreenCapture$DisplayCaptureArgs$Builder");
            shbCls = Class.forName("android.window.ScreenCapture$ScreenshotHardwareBuffer");
            bCtor = bCls.getConstructor(IBinder.class);
            mSetSize = bCls.getMethod("setSize", int.class, int.class);
            mBuild = bCls.getMethod("build");
            mCapDisplay = scCls.getMethod("captureDisplay", dcaCls);
            mGetHb = shbCls.getMethod("getHardwareBuffer");
            mGetCs = shbCls.getMethod("getColorSpace");
            try {
                mSecure = shbCls.getMethod("containsSecureLayers");
            } catch (Throwable t) {
                mSecure = null;
            }
            reflectReady = true;
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "reflect init fail " + t);
            return false;
        }
    }

    /** 外接屏源分辨率（Display.Mode 物理宽高），读不到时返回 {1280,720} 兜底。 */
    public static int[] sourceSize(int displayId) {
        try {
            Context c = Injector.ctx();
            DisplayManager dm = (DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm != null ? dm.getDisplay(displayId) : null;
            if (d != null && d.getMode() != null) {
                int w = d.getMode().getPhysicalWidth(), h = d.getMode().getPhysicalHeight();
                if (w > 0 && h > 0) return new int[]{w, h};
            }
        } catch (Throwable t) {
            Log.w(TAG, "sourceSize err d=" + displayId + " " + t);
        }
        return new int[]{1280, 720};
    }

    /** 默认回显尺寸：min(源分辨率, 3040x1710) 等比不放大、偶数对齐（保持源宽高比）。 */
    public static int[] defaultCapSize(int displayId) {
        int[] src = sourceSize(displayId);
        double k = Math.min(1.0, Math.min(MAX_CAP_W / (double) src[0], MAX_CAP_H / (double) src[1]));
        int w = Math.max(64, ((int) Math.round(src[0] * k)) & ~1);
        int h = Math.max(64, ((int) Math.round(src[1] * k)) & ~1);
        return new int[]{w, h};
    }

    private static void buildCapArgs(Entry e, int w, int h) throws Exception {
        Object builder = bCtor.newInstance(e.token);
        mSetSize.invoke(builder, w, h);
        e.capArgs = mBuild.invoke(builder);
        e.capW = w;
        e.capH = h;
    }

    private static Entry getOrCreateEntry(int displayId, int w, int h) throws Exception {
        Entry e = ENTRIES.get(displayId);
        if (e == null || e.token == null) {
            long pid = physicalIdOfDisplay(displayId);
            if (pid < 0) throw new IllegalStateException("no physical id for display " + displayId);
            IBinder token = displayToken(pid);
            if (token == null) throw new IllegalStateException("no display token for physical " + pid);
            if (e == null) {
                e = new Entry();
                ENTRIES.put(displayId, e);
            }
            e.physicalId = pid;
            e.token = token;
            e.capW = e.capH = -1;
            Log.i(TAG, "token ready d=" + displayId + " physical=" + pid);
        }
        if (e.capArgs == null || e.capW != w || e.capH != h) {
            buildCapArgs(e, w, h);
            Log.i(TAG, "capArgs d=" + displayId + " " + w + "x" + h);
        }
        return e;
    }

    private static void invalidate(int displayId) {
        Entry e = ENTRIES.remove(displayId);
        if (e != null) {
            e.token = null;
            e.capArgs = null;
        }
    }

    /**
     * 抓一帧（同步执行在调用 Binder 线程上，由调用方先 clearCallingIdentity 到 root）。
     * 返回的 Frame.hb 归调用方所有（序列化进 reply 后调用方负责 close）。
     */
    public static Frame captureOnce(int displayId, int capW, int capH) {
        Frame out = new Frame();
        long t0 = SystemClock.uptimeMillis();
        if (displayId <= 0) {
            out.err = "bad displayId " + displayId;
            return out;
        }
        if (!ensureReflect()) {
            out.err = "ScreenCapture reflection unavailable";
            return out;
        }
        if (capW <= 0 || capH <= 0) {
            int[] def = defaultCapSize(displayId);
            capW = def[0];
            capH = def[1];
        }
        capW = Math.min(4096, Math.max(64, capW)) & ~1;
        capH = Math.min(4096, Math.max(64, capH)) & ~1;

        synchronized (LOCK) {
            for (int attempt = 0; attempt < 2; attempt++) {
                HardwareBuffer hb = null;
                try {
                    Entry e = getOrCreateEntry(displayId, capW, capH);
                    Object shb = mCapDisplay.invoke(null, e.capArgs);
                    if (shb == null) {
                        invalidate(displayId);
                        if (attempt == 0) continue;
                        out.err = "captureDisplay returned null";
                        return out;
                    }
                    hb = (HardwareBuffer) mGetHb.invoke(shb);
                    if (hb == null) {
                        invalidate(displayId);
                        if (attempt == 0) continue;
                        out.err = "HardwareBuffer null";
                        return out;
                    }
                    out.cs = (ColorSpace) mGetCs.invoke(shb);
                    if (mSecure != null) {
                        try { out.secure = (Boolean) mSecure.invoke(shb); } catch (Throwable ignored) { }
                    }
                    out.hb = hb;
                    out.capMs = SystemClock.uptimeMillis() - t0;
                    return out;
                } catch (Throwable t) {
                    if (hb != null) try { hb.close(); } catch (Throwable ignored) { }
                    invalidate(displayId);
                    out.err = t.toString();
                    if (attempt == 1) {
                        Log.w(TAG, "captureOnce err d=" + displayId + " " + t);
                        return out;
                    }
                    // 第一次异常（token 失效/拔线后重建）尝试刷新 token 重抓一次
                    Log.w(TAG, "captureOnce retry after err d=" + displayId + " " + t);
                }
            }
        }
        out.capMs = SystemClock.uptimeMillis() - t0;
        return out;
    }

    /** 清空缓存（外接屏移除或模式大变时可主动调；正常靠异常自恢复即可）。 */
    public static void resetCache() {
        synchronized (LOCK) {
            ENTRIES.clear();
        }
    }

    static long physicalIdOfDisplay(int displayId) {
        try {
            Class<?> dmg = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Method gi = dmg.getDeclaredMethod("getInstance");
            gi.setAccessible(true);
            Object inst = gi.invoke(null);
            Method gdi = dmg.getDeclaredMethod("getDisplayInfo", int.class);
            gdi.setAccessible(true);
            Object info = gdi.invoke(inst, displayId);
            if (info == null) return -1;
            Object addr = info.getClass().getField("address").get(info);
            if (addr != null) {
                Class<?> pc = Class.forName("android.view.DisplayAddress$Physical");
                if (pc.isInstance(addr)) {
                    return (Long) pc.getMethod("getPhysicalDisplayId").invoke(addr);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "physicalIdOfDisplay err " + t);
        }
        return -1;
    }

    static IBinder displayToken(long physicalId) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method gs = sm.getDeclaredMethod("getService", String.class);
            gs.setAccessible(true);
            IBinder sf = (IBinder) gs.invoke(null, "SurfaceFlingerAIDL");
            if (sf == null) return null;
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try {
                data.writeInterfaceToken("android.gui.ISurfaceComposer");
                data.writeLong(physicalId);
                boolean ok = sf.transact(7, data, reply, 0);
                if (!ok) return null;
                reply.readException();
                return reply.readStrongBinder();
            } finally {
                data.recycle();
                reply.recycle();
            }
        } catch (Throwable t) {
            Log.w(TAG, "displayToken err " + t);
            return null;
        }
    }
}
