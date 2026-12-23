package com.y700.probe;

import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;
import android.view.Surface;

/**
 * 与 root 守护进程（Binder 服务 y700vd）通信，请求创建「受信任」虚拟屏。
 *
 * 普通 App 无法创建 VIRTUAL_DISPLAY_FLAG_TRUSTED 的虚拟屏（系统只给 root/system），
 * 而不受信任的虚拟屏会拒绝第三方 App 内部 startActivity（实测 B 站点视频后被丢回主屏）。
 * 所以虚拟屏改由 root 守护进程创建，渲染用 Surface 由这里通过 Binder 传过去。
 */
public final class VdBridge {
    static final String TAG = "Y700Probe";
    static volatile IBinder binder;
    static final Object LOCK = new Object();

    private VdBridge() {
    }

    /** 由 VdProvider 回调：守护进程把它的 Binder 交过来。 */
    public static void onBinder(IBinder b) {
        binder = b;
        synchronized (LOCK) {
            LOCK.notifyAll();
        }
        Log.i(TAG, "VdBridge binder=" + b);
    }

    public static boolean hasBinder() {
        return binder != null;
    }

    /** 等待守护进程的 Binder（最多 ms 毫秒）。 */
    public static IBinder await(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (binder == null && System.currentTimeMillis() < end) {
            synchronized (LOCK) {
                try {
                    LOCK.wait(Math.max(10, end - System.currentTimeMillis()));
                } catch (InterruptedException ignored) {
                }
            }
        }
        return binder;
    }

    /** 请求守护进程创建受信任虚拟屏，返回 displayId（<=0 失败）；hz=请求刷新率上限。 */
    public static int createVd(Surface s, int w, int h, int dpi, int hz) {
        IBinder b = binder;
        if (b == null) {
            Log.i(TAG, "VdBridge createVd no binder");
            return -1;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken("y700vd");
            data.writeParcelable(s, 0);
            data.writeInt(w);
            data.writeInt(h);
            data.writeInt(dpi);
            data.writeFloat(hz);
            if (!b.transact(1, data, reply, 0)) {
                Log.i(TAG, "VdBridge createVd transact false");
                return -1;
            }
            reply.readException();
            int id = reply.readInt();
            String err = reply.readString();
            Log.i(TAG, "VdBridge createVd id=" + id + " err=" + err);
            return id;
        } catch (Throwable t) {
            Log.i(TAG, "VdBridge createVd fail " + t);
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** 通知守护进程释放虚拟屏。 */
    public static void release() {
        IBinder b = binder;
        if (b == null) return;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken("y700vd");
            b.transact(2, data, reply, 0);
        } catch (Throwable t) {
            Log.i(TAG, "VdBridge release fail " + t);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
