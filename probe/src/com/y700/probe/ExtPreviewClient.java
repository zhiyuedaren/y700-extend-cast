package com.y700.probe;

import android.content.Context;
import android.hardware.HardwareBuffer;
import android.os.IBinder;
import android.os.Parcel;

/**
 * App 侧拉帧客户端：通过 y700vd Binder（code 10）向 root 守护要一帧外接屏缩略 HardwareBuffer。
 * 守护只抓帧并返回 HardwareBuffer（不接触 App 的 Surface），画屏完全由 App 自己控制。
 */
public final class ExtPreviewClient {
    public static final int CODE_CAPTURE_ONCE = 10;
    private static volatile long lastNeedBinderMs;

    public static final class Reply {
        public HardwareBuffer hb;
        public String csName;
        public boolean secure;
        public long capMs;
        public String err;
    }

    private ExtPreviewClient() { }

    /** 阻塞等待可用 Binder（仅在工作线程调用）。 */
    public static IBinder ensureBinder(Context ctx, long waitMs) {
        IBinder b = VdBridge.binder;
        if (b != null) return b;
        Bridge.connect(ctx.getApplicationContext());
        long now = System.currentTimeMillis();
        if (now - lastNeedBinderMs > 1500) {
            lastNeedBinderMs = now;
            Bridge.send("need_binder");
        }
        return VdBridge.await(Math.max(0, Math.min(waitMs, 1500)));
    }

    /** 拉一帧。失败时返回的 Reply.err != null（不抛异常），hb 可能为 null。 */
    public static Reply next(int displayId, int capW, int capH) {
        Reply out = new Reply();
        IBinder b = VdBridge.binder;
        if (b == null) {
            out.err = "no_binder";
            return out;
        }
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken("y700vd");
            d.writeInt(displayId);
            d.writeInt(capW);
            d.writeInt(capH);
            boolean ok = b.transact(CODE_CAPTURE_ONCE, d, r, 0);
            if (!ok) {
                out.err = "transact false";
                return out;
            }
            r.readException();
            out.err = r.readString();
            out.csName = r.readString();
            out.secure = r.readInt() != 0;
            out.capMs = r.readLong();
            if (r.readInt() != 0) {
                HardwareBuffer hb = HardwareBuffer.CREATOR.createFromParcel(r);
                if (out.err == null || out.err.isEmpty()) out.hb = hb;
                else hb.close();
            }
            if (out.err != null && out.err.isEmpty()) out.err = null;
            return out;
        } catch (Throwable t) {
            out.err = String.valueOf(t);
            // 守护重启/死亡时清掉缓存 binder，让下一次 ensureBinder 重新走 HANDOVER
            VdBridge.binder = null;
            return out;
        } finally {
            d.recycle();
            r.recycle();
        }
    }
}
