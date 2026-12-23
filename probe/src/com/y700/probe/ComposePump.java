package com.y700.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * 虚拟屏合成泵：在虚拟屏上挂一个 1x1 极低透明度的覆盖层，按主屏帧节拍持续请求重绘。
 *
 * 背景：SurfaceFlinger 对虚拟屏默认按需合成。只有一个视频层且帧率与 vsync 不整除（如 25fps）时，
 * 合成会漏拍，交付到捕获 Surface 的帧只剩 2/3（60Hz）或 1/4（30Hz）；有持续重绘层（如播放器菜单）
 * 时就会每个 vsync 都合成、恢复满拍。本类把这个“持续重绘层”常驻化。
 * 该层不可见、不可触、不抢焦点，对运行在虚拟屏上的 App 完全无感。
 */
public final class ComposePump {
    static final String TAG = "Y700Pump";
    static final int PIXEL_ALPHA = 0x01; // 1/255，肉眼不可见
    static View pumpView;
    static WindowManager pumpWm;
    static Handler pumpHandler;
    static Runnable pumpTick;
    static int pumpDisplay = -1;

    private ComposePump() {
    }

    public static synchronized void start(Context ctx, int displayId) {
        stop();
        try {
            Context app = ctx.getApplicationContext();
            DisplayManager dm = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm == null ? null : dm.getDisplay(displayId);
            if (d == null) {
                Log.i(TAG, "start vd=" + displayId + " display null");
                return;
            }
            Log.i(TAG, "start vd=" + displayId + " canDrawOverlays=" + Settings.canDrawOverlays(app)
                    + " flags=0x" + Integer.toHexString(d.getFlags()));
            Context dc = app.createDisplayContext(d);
            WindowManager wm = (WindowManager) dc.getSystemService(Context.WINDOW_SERVICE);
            final View v = new View(dc) {
                @Override
                protected void onDraw(Canvas canvas) {
                    // 不主动画；底色带极低 alpha 的像素由 background 绘制，目的是每帧提交新 buffer
                }
            };
            v.setBackgroundColor(PIXEL_ALPHA << 24);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = 0;
            lp.y = 0;
            lp.setTitle("y700-compose-pump");
            wm.addView(v, lp);
            pumpView = v;
            pumpWm = wm;
            pumpDisplay = displayId;
            pumpHandler = new Handler(Looper.getMainLooper());
            pumpTick = new Runnable() {
                @Override
                public void run() {
                    if (pumpView == null) return;
                    pumpView.invalidate();
                    pumpHandler.postDelayed(this, 8);
                }
            };
            pumpHandler.post(pumpTick);
            Log.i(TAG, "pump started vd=" + displayId);
        } catch (Throwable t) {
            Log.i(TAG, "start failed vd=" + displayId + " err=" + t);
            stop();
        }
    }

    public static synchronized void stop() {
        try {
            if (pumpHandler != null && pumpTick != null) pumpHandler.removeCallbacks(pumpTick);
            if (pumpWm != null && pumpView != null) pumpWm.removeView(pumpView);
        } catch (Throwable t) {
            Log.i(TAG, "stop err " + t);
        }
        pumpView = null;
        pumpWm = null;
        pumpHandler = null;
        pumpTick = null;
        pumpDisplay = -1;
    }

    public static boolean isRunning() {
        return pumpView != null;
    }
}
