package com.y700.probe;

import android.app.Activity;
import android.graphics.Color;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * 抓帧回显模块的调试/压测宿主（非正式入口，正式版由 MainActivity S1/S2 复用 ExtPreviewSession）。
 * 预览 SurfaceView 顶部严格 16:9；下方剩余区域放遥测文字，不遮挡画面。
 */
public class CapPreviewActivity extends Activity {
    static final String TAG = "Y700ExtPVAct";

    SurfaceView sv;
    TextView statusTv;
    FrameLayout root;
    ExtPreviewSession session;
    int extDisplayId = -1;
    int extW = 1920, extH = 1080;
    int reqW = 0, reqH = 0, reqFps = 60;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (extDisplayId <= 0) tryBindDisplay();
            if (session != null && extDisplayId > 0) {
                session.setSource(extDisplayId, reqW, reqH, reqFps);
                statusTv.setText(String.format(Locale.US,
                        "ext d=%d %dx%d cap=%s fps=%.1f capMs=%.1f drawMs=%.1f secure=%b err=%s",
                        extDisplayId, extW, extH, session.totalFrames > 0 ? "on" : "init",
                        session.fps, session.avgCapMs, session.avgDrawMs, session.secure,
                        session.lastError.length() == 0 ? "-" : session.lastError));
            }
            ui.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Bridge.connect(getApplicationContext());
        Bridge.send("need_binder");

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        sv = new SurfaceView(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, 0, Gravity.TOP);
        root.addView(sv, lp);

        statusTv = new TextView(this);
        statusTv.setTextColor(0xFF4ADEA8);
        statusTv.setTextSize(14);
        statusTv.setPadding(24, 20, 24, 0);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-1, -2);
        tp.topMargin = 0;
        root.addView(statusTv, tp);

        root.addOnLayoutChangeListener((v, l, t, r, b0, ol, ot, or_, ob) -> {
            int w = r - l;
            int h169 = Math.round(w * 9f / 16f);
            FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) sv.getLayoutParams();
            if (slp.height != h169) {
                slp.height = h169;
                sv.setLayoutParams(slp);
            }
            FrameLayout.LayoutParams stp = (FrameLayout.LayoutParams) statusTv.getLayoutParams();
            stp.topMargin = h169;
            statusTv.setLayoutParams(stp);
        });
        setContentView(root);

        reqW = getIntent().getIntExtra("w", 0);
        reqH = getIntent().getIntExtra("h", 0);
        reqFps = getIntent().getIntExtra("fps", 60);

        session = new ExtPreviewSession(this, sv);
        sv.setOnTouchListener((v, ev) -> {
            int action = ev.getActionMasked();
            if (extDisplayId <= 0) return true;
            if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_UP
                    && action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_CANCEL) return true;
            float[] xy = ExtPreviewSession.mapToExt(ev.getX(), ev.getY(), v.getWidth(), v.getHeight(), extW, extH);
            String cmd = ExtPreviewSession.touchCmd(action, ev, xy[0], xy[1]);
            if (cmd != null) Bridge.sendQuiet(cmd);
            if (action != MotionEvent.ACTION_MOVE) {
                Log.i(TAG, "touch " + action + " -> (" + Math.round(xy[0]) + "," + Math.round(xy[1]) + ") d=" + extDisplayId);
            }
            return true;
        });

        tryBindDisplay();
        ui.post(tick);
    }

    void tryBindDisplay() {
        int id = findExternalDisplay();
        if (id <= 0) {
            statusTv.setText("no external display");
            return;
        }
        if (id != extDisplayId) {
            extDisplayId = id;
            try {
                DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
                Display d = dm.getDisplay(extDisplayId);
                if (d != null && d.getMode() != null) {
                    extW = d.getMode().getPhysicalWidth();
                    extH = d.getMode().getPhysicalHeight();
                }
            } catch (Throwable t) { Log.w(TAG, "read ext size err " + t); }
            Log.i(TAG, "bound ext displayId=" + extDisplayId + " " + extW + "x" + extH);
        }
        session.setSource(extDisplayId, reqW, reqH, reqFps);
        Bridge.send("inj_disp " + extDisplayId);
    }

    int findExternalDisplay() {
        try {
            DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
            int fallback = -1;
            for (Display d : dm.getDisplays()) {
                int id = d.getDisplayId();
                if (id == 0) continue;
                if ((d.getFlags() & Display.FLAG_PRESENTATION) != 0) return id;
                if (fallback < 0) fallback = id;
            }
            return fallback;
        } catch (Throwable t) { Log.w(TAG, "findExternalDisplay err " + t); }
        return -1;
    }

    @Override protected void onNewIntent(android.content.Intent it) {
        super.onNewIntent(it);
        setIntent(it);
        reqW = it.getIntExtra("w", 0);
        reqH = it.getIntExtra("h", 0);
        reqFps = it.getIntExtra("fps", 60);
        tryBindDisplay();
    }

    @Override protected void onResume() {
        super.onResume();
        if (session != null) session.setPaused(false);
    }

    @Override protected void onPause() {
        if (session != null) session.setPaused(true);
        super.onPause();
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (session != null) session.release();
        Bridge.sendQuiet("inj_disp -1");
        super.onDestroy();
    }
}
