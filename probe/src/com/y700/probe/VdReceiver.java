package com.y700.probe;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

/**
 * 接收 root 守护进程发来的 Binder（广播通道）。
 * App 不能直接 ServiceManager.getService（hidden API 被拦），ContentProvider.call 也会被
 * 系统拒绝，所以守护进程用 sendBroadcast + Bundle.putBinder 把 Binder 交给 App。
 */
public class VdReceiver extends BroadcastReceiver {
    static final String ACTION = "com.y700.probe.HANDOVER";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        Bundle b = intent.getBundleExtra("b");
        if (b == null) return;
        IBinder ib = b.getBinder("binder");
        if (ib != null) {
            VdBridge.onBinder(ib);
        }
    }
}
