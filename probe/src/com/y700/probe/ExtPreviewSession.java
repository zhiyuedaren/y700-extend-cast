package com.y700.probe;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.RectF;
import android.hardware.HardwareBuffer;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.util.Locale;

/**
 * 可复用的「外接屏抓帧回显会话」（App 侧，挂在一个已有的预览 SurfaceView 上）。
 *
 * 模型：拉取式。工作线程循环调 ExtPreviewClient.next() 从守护拉一帧 HardwareBuffer，
 * 然后在【本 App 进程】内用自己的 Surface.lockHardwareCanvas() 画上去。
 * 守护从不持有/绘制 App 的 Surface，因此 App 被杀、Surface 重建都不会让守护 hwui abort。
 *
 * 生命周期纪律：
 * - 只有 surfaceCreated 之后且 enabled=true 才允许进入绘制；surfaceDestroyed / pause / stop
 *   先在 surfaceLock 内把 mSurface 置 null 阻断后续绘制，再停止并 join 工作线程（join 在锁外做），
 *   保证回调返回前渲染线程已退出、不会再碰该 Surface。
 */
public class ExtPreviewSession implements SurfaceHolder.Callback {
    static final String TAG = "Y700ExtPV";

    private final Context appCtx;
    private final SurfaceView sv;
    private final Object surfaceLock = new Object();

    private Thread worker;
    private volatile boolean enabled = true;
    private volatile boolean running;
    private volatile boolean paused;

    private volatile int displayId = -1;
    private volatile int capW = 0, capH = 0; // <=0 表示由守护按 min(源,3040x1710) 自动计算
    private volatile int targetFps = 60;
    private Surface mSurface;

    // 遥测（供控制台/状态栏直接读取，不写文件、不解析 logcat）
    public volatile float fps;
    public volatile float avgCapMs;
    public volatile float avgDrawMs;
    public volatile boolean secure;
    public volatile String lastError = "";
    public volatile long totalFrames;

    public interface Listener {
        void onSecureChanged(boolean secure);
    }
    private volatile Listener listener;

    public ExtPreviewSession(Context ctx, SurfaceView sv) {
        this.appCtx = ctx.getApplicationContext();
        this.sv = sv;
        sv.getHolder().addCallback(this);
    }

    public void setListener(Listener l) { this.listener = l; }

    public void setSource(int extDisplayId, int capW, int capH, int fps) {
        boolean dispChanged = this.displayId != extDisplayId;
        this.displayId = extDisplayId;
        this.capW = capW;
        this.capH = capH;
        if (fps > 0) this.targetFps = Math.min(120, fps);
        if (dispChanged) secure = false;
        // 线程若因意外退出且当前仍应运行，借 setSource 心跳自愈拉起
        synchronized (surfaceLock) {
            if (shouldRunLocked() && (worker == null || !worker.isAlive())) {
                running = true;
                worker = new Thread(this::loop, "ext-preview");
                worker.start();
            }
        }
    }

    public void setFps(int fps) {
        if (fps > 0) this.targetFps = Math.min(120, fps);
    }

    public void setEnabled(boolean on) {
        enabled = on;
        syncWorker();
    }

    public void setPaused(boolean p) {
        paused = p;
        syncWorker();
    }

    public void start() {
        enabled = true;
        paused = false;
        syncWorker();
    }

    public void stop() {
        enabled = false;
        syncWorker();
    }

    /** 释放回调并停止线程；调用后本实例不再使用。 */
    public void release() {
        stop();
        sv.getHolder().removeCallback(this);
    }

    private boolean shouldRunLocked() {
        return enabled && !paused && displayId > 0 && mSurface != null && mSurface.isValid();
    }

    private void syncWorker() {
        Thread toJoin = null;
        synchronized (surfaceLock) {
            if (shouldRunLocked()) {
                if (worker == null || !worker.isAlive()) {
                    running = true;
                    worker = new Thread(this::loop, "ext-preview");
                    worker.start();
                }
            } else {
                running = false;
                toJoin = worker;
            }
        }
        if (toJoin != null) joinQuiet(toJoin, 800);
        synchronized (surfaceLock) {
            if (!running) worker = null;
        }
    }

    private static void joinQuiet(Thread t, long ms) {
        try { t.join(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        if (t.isAlive()) Log.w(TAG, "worker still alive after join " + ms + "ms");
    }

    @Override public void surfaceCreated(SurfaceHolder h) {
        synchronized (surfaceLock) { mSurface = h.getSurface(); }
        syncWorker();
    }

    @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int height) {
        synchronized (surfaceLock) { mSurface = h.getSurface(); }
        syncWorker();
    }

    @Override public void surfaceDestroyed(SurfaceHolder h) {
        synchronized (surfaceLock) { mSurface = null; running = false; }
        Thread t;
        synchronized (surfaceLock) { t = worker; }
        if (t != null) joinQuiet(t, 800);
        synchronized (surfaceLock) { if (worker == t) worker = null; }
    }

    private void loop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
        Bitmap prevBmp = null;
        HardwareBuffer prevHb = null;
        long tWinStart = SystemClock.uptimeMillis();
        long nFrames = 0, sumCap = 0, sumDraw = 0;
        long nextFrameNs = 0;
        int lastFw = 0, lastFh = 0;

        try {
            while (running) {
                int disp, w, h, fpsLimit;
                Surface s;
                synchronized (surfaceLock) {
                    if (!shouldRunLocked()) break;
                    disp = displayId; w = capW; h = capH; fpsLimit = targetFps; s = mSurface;
                }

                // 按绝对 deadline 节流：Thread.sleep 睡大头 + 末 2ms 自旋，消除系统 timer slack 造成的 49fps 漂移
                long intervalNs = 1_000_000_000L / Math.max(1, fpsLimit);
                long nowNs = System.nanoTime();
                if (nextFrameNs == 0 || nowNs > nextFrameNs + 50_000_000L) nextFrameNs = nowNs;
                long remNs = nextFrameNs - nowNs;
                if (remNs > 2_500_000L) {
                    long sleepMs = (remNs - 2_000_000L) / 1_000_000L;
                    try { Thread.sleep(Math.max(1, sleepMs)); } catch (InterruptedException ignored) { }
                    while (running && System.nanoTime() < nextFrameNs) { /* short spin <=2ms */ }
                }
                nextFrameNs += intervalNs;
                long tIter0 = SystemClock.uptimeMillis();

                // 确保守护 Binder 可用（节流重连，不在 Binder 失效时狂发）
                if (VdBridge.binder == null) {
                    ExtPreviewClient.ensureBinder(appCtx, 600);
                    synchronized (surfaceLock) { if (!shouldRunLocked()) break; }
                    if (VdBridge.binder == null) {
                        lastError = "no_binder";
                        SystemClock.sleep(200);
                        continue;
                    }
                }

                ExtPreviewClient.Reply rep = ExtPreviewClient.next(disp, w, h);
                synchronized (surfaceLock) {
                    // 拉帧期间 Surface 失效或会话停止：不画，直接回收后退出/下一轮
                    if (!running || s != mSurface || !mSurface.isValid()) {
                        if (rep.hb != null) rep.hb.close();
                        break;
                    }
                }

                if (rep.secure != secure) {
                    secure = rep.secure;
                    Listener l = listener;
                    if (l != null) try { l.onSecureChanged(secure); } catch (Throwable ignored) { }
                }

                if (rep.hb == null) {
                    lastError = rep.err != null ? rep.err : "null frame";
                    SystemClock.sleep(20);
                    continue;
                }

                long tDraw0 = SystemClock.uptimeMillis();
                Canvas c = null;
                boolean drew = false;
                try {
                    ColorSpace cs = resolveColorSpace(rep.csName);
                    Bitmap bmp = Bitmap.wrapHardwareBuffer(rep.hb, cs);
                    synchronized (surfaceLock) {
                        Surface cur = mSurface;
                        if (running && cur != null && cur == s && cur.isValid() && bmp != null) {
                            c = cur.lockHardwareCanvas();
                            if (c != null) {
                                int vw = c.getWidth(), vh = c.getHeight();
                                int bw = bmp.getWidth(), bh = bmp.getHeight();
                                c.drawColor(Color.BLACK);
                                float k = Math.min(vw / (float) bw, vh / (float) bh);
                                float dw = bw * k, dh = bh * k;
                                float l = (vw - dw) * 0.5f, tp = (vh - dh) * 0.5f;
                                RectF dst = new RectF(l, tp, l + dw, tp + dh);
                                c.drawBitmap(bmp, null, dst, null);
                                cur.unlockCanvasAndPost(c);
                                drew = true;
                            }
                        }
                    }
                    // 帧引用保留到下一帧回收，防 GPU 驱动缓存延迟释放问题
                    if (drew) {
                        lastFw = rep.hb.getWidth();
                        lastFh = rep.hb.getHeight();
                        if (prevBmp != null) prevBmp.recycle();
                        if (prevHb != null) prevHb.close();
                        prevBmp = bmp; prevHb = rep.hb; bmp = null;
                        long nowMs = SystemClock.uptimeMillis();
                        nFrames++;
                        totalFrames++;
                        sumCap += rep.capMs;
                        sumDraw += (nowMs - tDraw0);
                        if (rep.secure != secure) {
                            secure = rep.secure;
                            Listener l = listener;
                            if (l != null) try { l.onSecureChanged(secure); } catch (Throwable ignored) { }
                        }
                        if (lastError.length() > 0) lastError = "";
                    }
                    if (bmp != null) bmp.recycle();
                } catch (Throwable t) {
                    lastError = t.toString();
                    Log.w(TAG, "draw err " + t);
                    // 绘制异常时不强退循环，下一轮 isValid 检查会自动收敛退出
                } finally {
                    if (rep.hb != null) {
                        // 若已放入 prevHb（作为当前帧保留），则此处不能重复 close
                        if (rep.hb != prevHb) rep.hb.close();
                    }
                }

                long now = SystemClock.uptimeMillis();
                if (now - tWinStart >= 1000) {
                    long dt = now - tWinStart;
                    ExtPreviewSession.this.fps = nFrames * 1000f / dt;
                    avgCapMs = nFrames > 0 ? (float) (sumCap / (double) nFrames) : 0;
                    avgDrawMs = nFrames > 0 ? (float) (sumDraw / (double) nFrames) : 0;
                    Log.i(TAG, String.format(Locale.US, "size=%dx%d fps=%.1f cap=%.1fms draw=%.1fms secure=%b",
                            lastFw, lastFh, ExtPreviewSession.this.fps, avgCapMs, avgDrawMs, secure)
                            + (lastError.isEmpty() ? "" : " err=" + lastError));
                    nFrames = 0; sumCap = 0; sumDraw = 0; tWinStart = now;
                }
            }
        } catch (Throwable t) {
            lastError = t.toString();
            Log.e(TAG, "loop fatal " + t);
        } finally {
            if (prevBmp != null) try { prevBmp.recycle(); } catch (Throwable ignored) { }
            if (prevHb != null) try { prevHb.close(); } catch (Throwable ignored) { }
            Log.i(TAG, "loop exit disp=" + displayId);
        }
    }

    private static ColorSpace resolveColorSpace(String name) {
        if (name != null && !name.isEmpty()) {
            try { return ColorSpace.get(ColorSpace.Named.valueOf(name)); } catch (Throwable ignored) { }
        }
        return ColorSpace.get(ColorSpace.Named.SRGB);
    }

    /** 把预览 SurfaceView 内的触点 (vx,vy) 映射到外接屏 (extW x extH) 坐标（去 letterbox 并夹紧边界）。 */
    public static float[] mapToExt(float vx, float vy, float viewW, float viewH, int extW, int extH) {
        if (viewW <= 0 || viewH <= 0 || extW <= 0 || extH <= 0) return new float[]{0, 0};
        float k = Math.min(viewW / extW, viewH / extH);
        float dw = extW * k, dh = extH * k;
        float l = (viewW - dw) * 0.5f, tp = (viewH - dh) * 0.5f;
        float x = Math.max(l, Math.min(l + dw - 0.5f, vx));
        float y = Math.max(tp, Math.min(tp + dh - 0.5f, vy));
        return new float[]{(x - l) / dw * extW, (y - tp) / dh * extH};
    }

    /** 判断触点是否落在预览有效画面内（避免点到上下黑边也触发外接屏操作，供上层按需使用）。 */
    public static boolean insidePicture(float vx, float vy, float viewW, float viewH, int extW, int extH) {
        if (viewW <= 0 || viewH <= 0 || extW <= 0 || extH <= 0) return false;
        float k = Math.min(viewW / extW, viewH / extH);
        float dw = extW * k, dh = extH * k;
        float l = (viewW - dw) * 0.5f, tp = (viewH - dh) * 0.5f;
        return vx >= l && vx <= l + dw && vy >= tp && vy <= tp + dh;
    }

    public static String touchCmd(int actionMasked, MotionEvent ev, float ex, float ey) {
        int a2;
        if (actionMasked == MotionEvent.ACTION_DOWN) a2 = 0;
        else if (actionMasked == MotionEvent.ACTION_UP) a2 = 1;
        else if (actionMasked == MotionEvent.ACTION_MOVE) a2 = 2;
        else if (actionMasked == MotionEvent.ACTION_CANCEL) a2 = 3;
        else return null;
        return String.format(Locale.US, "mt %d 0 %d %d 1 %.1f %.1f 0",
                a2, ev.getDownTime(), ev.getEventTime(), ex, ey);
    }
}
