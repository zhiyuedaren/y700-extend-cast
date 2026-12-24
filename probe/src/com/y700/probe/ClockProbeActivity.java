package com.y700.probe;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.Choreographer;
import android.view.View;
import android.view.WindowManager;

/**
 * 端到端延迟测量用的「时间码时钟」（跑在外接屏，如 137）：
 * 每帧把 Choreographer 的 frameTimeNanos（毫秒低 16 位）编码成 16 个黑白块横排在屏幕中间，
 * 回显侧抓到该帧后读块中心像素即可解码出该帧的时间戳，进而求出
 * 「该帧被显示 → 被抓起 → 回写到平板」的端到端延迟。
 * 布局公式必须与 CapPreview.decodeClock 一致。
 */
public class ClockProbeActivity extends Activity implements Choreographer.FrameCallback {
    static final String TAG = "Y700Clock";
    View view;
    volatile long frameNs;
    Choreographer ch;
    boolean running;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        view = new View(this) {
            @Override
            protected void onDraw(Canvas c) {
                drawBars(c, getWidth(), getHeight(), frameNs);
            }
        };
        setContentView(view);
        ch = Choreographer.getInstance();
    }

    @Override
    protected void onResume() {
        super.onResume();
        running = true;
        ch.postFrameCallback(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        running = false;
        ch.removeFrameCallback(this);
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        frameNs = frameTimeNanos;
        view.invalidate();
        if (running) ch.postFrameCallback(this);
    }

    static void drawBars(Canvas c, int w, int h, long ns) {
        c.drawColor(Color.BLACK);
        int ms = (int) ((ns / 1000000L) & 0xFFFF);
        float cellW = w / 16f;
        float l0 = cellW * 0.25f, l1 = cellW * 0.75f;
        float t = h * 0.25f, b = h * 0.75f;
        Paint pp = new Paint();
        pp.setColor(Color.WHITE);
        for (int i = 0; i < 16; i++) {
            if (((ms >> i) & 1) != 0) {
                c.drawRect(i * cellW + l0, t, i * cellW + l1, b, pp);
            }
        }
    }
}
