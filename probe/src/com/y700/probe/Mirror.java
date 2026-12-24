package com.y700.probe;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.opengl.GLUtils;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Locale;

/**
 * 把 16:9 虚拟屏画面用 GPU 同帧输出到电视(TV Presentation Surface)与平板预览 SurfaceView。
 * 分辨率/密度可配置：2560×1440@320 或 1920×1080@240（均为 1280×720dp）。
 */
public class Mirror implements SurfaceTexture.OnFrameAvailableListener {
    static final String TAG = "Y700Mirror";

    public interface Listener {
        void onVdReady(int vdId);
        void onLog(String msg);
    }

    public final int W, H, DPI, requestedHz;
    final DisplayManager dm;
    final Listener listener;
    final HandlerThread ht;
    final Handler gh;

    EGLDisplay dpy;
    EGLContext ctx;
    EGLConfig cfg;
    EGLSurface pb;
    EGLSurface tvEgl, pvEgl;
    Surface tvSurface, pvSurface;
    int tvW, tvH, pvW = 160, pvH = 90;

    SurfaceTexture st;
    Surface vdSurf;
    VirtualDisplay vd;
    int vdId = -1;
    volatile boolean trusted;

    int tex, prog, aPos, aTex, uMtx, sTexLoc;
    int curProg, curPos, curColor;
    FloatBuffer curBuf;
    // 电视端覆盖层（Dock/面板/音量条）：MainActivity 离屏画到 Bitmap，这里上传纹理叠在电视帧上，HDMI 端始终只有一层
    public final Object ovlLock = new Object();
    Bitmap ovlBmp;
    int ovlX, ovlY;
    long ovlSeq = 0, ovlAppliedSeq = -1;
    Bitmap ovlAppliedBmp;
    int ovlProg, ovlAPos, ovlATex, ovlTexLoc, ovlTexId;
    FloatBuffer ovlQuad;

    public void setTvOverlayLocked(Bitmap b, int x, int y) {
        ovlBmp = b;
        ovlX = x;
        ovlY = y;
        ovlSeq++;
    }
    volatile boolean pointerVisible;
    volatile int pointerStyle = 0; // 0=普通指针白芯；1=滚动模式青玉芯
    volatile float pointerX, pointerY;
    FloatBuffer quad;
    final float[] mtx = new float[16];
    volatile boolean running;
    volatile float fps = 0f;
    volatile float renderMs = 0f;   // 最近一个统计窗口内单帧电视+预览渲染耗时（含交换缓冲）
    // 我们自己的浮层（应用面板/键盘）打开时，预览降到低帧率而不是完全停：
    // 停掉会让预览层变静止，反而触发"静止画面 → DPU 周期性垃圾帧"的闪屏。
    volatile int pvInterval = 1;   // 每 N 帧渲染一次预览，1 = 每帧
    // 平板主屏熄灭时 SurfaceView 不再消费缓冲，继续 eglSwapBuffers 会阻塞整个 GL 线程（连电视也停）。
    // 息屏前由 MainActivity 置 false：仍 updateTexImage 消费 VD 帧并绘制电视，只是跳过平板预览；亮屏恢复。
    volatile boolean hostScreenOn = true;
    // 底栏“仅电视”：主动暂停预览路（不依赖 Surface 销毁时序），电视/VD/解码继续。
    volatile boolean previewSuppressed = false;
    int pvCounter = 0;
    int frames = 0;
    long fpsT0;
    // 逐帧统计（纳秒）：每秒输出帧间隔分位、长帧计数，以及电视/预览的渲染与交换耗时
    static final int STAT_CAP = 256;
    final long[] ivNs = new long[STAT_CAP];
    final long[] sortedNs = new long[STAT_CAP];
    int ivCount = 0;
    long statLastNs = 0, statWinStartNs = 0;
    long frameAvailNs = 0, statQueueNs = 0, statQueueMaxNs = 0;
    long statTvNs = 0, statTvMaxNs = 0, statTvSwapNs = 0, statTvSwapMaxNs = 0;
    long statPvNs = 0, statPvMaxNs = 0, statPvSwapNs = 0, statPvSwapMaxNs = 0;
    long lastSwapNs = 0;
    int statLong20 = 0, statLong34 = 0;
    int tvDrawn = 0, pvDrawn = 0; // 当前统计窗口内实际提交到两路的帧数（每个新帧都提交，不做输出丢帧）
    int fastRunFrames = 0; // 最近的连续接近60fps帧数，用于区分正常低帧内容与60fps流中的掉拍

    public void setPreviewInterval(int n) {
        pvInterval = Math.max(1, n);
    }

    public void setHostScreenOn(boolean on) {
        hostScreenOn = on;
    }

    /** 只停平板预览 GL 输出；不清电视、不停止消费 VD 新帧。 */
    public void setPreviewSuppressed(boolean suppressed) {
        previewSuppressed = suppressed;
        if (running) gh.post(() -> {
            if (!suppressed && running && dpy != null && st != null) {
                drawFrameInternal(false);
            }
        });
    }

    /** 万能指针：由 Mirror 在预览与电视两路 EGL 画面上同帧绘制高对比箭头（VD 像素坐标）。 */
    public void setPointer(float x, float y) {
        pointerX = x; pointerY = y; pointerVisible = true;
        if (running) gh.post(() -> { if (running && dpy != null && st != null) drawFrameInternal(false); });
    }

    public void setPointerStyle(int style) {
        pointerStyle = style;
        if (running) gh.post(() -> { if (running && dpy != null && st != null) drawFrameInternal(false); });
    }

    /** 空闲隐藏/重新显示：保留位置与样式，只切换GL光标绘制，不向App注入额外输入。 */
    public void setPointerVisible(boolean visible) {
        if (pointerVisible == visible) return;
        pointerVisible = visible;
        if (running) gh.post(() -> { if (running && dpy != null && st != null) drawFrameInternal(false); });
    }

    public void clearPointer() {
        if (!pointerVisible) return;
        pointerVisible = false;
        pointerStyle = 0;
        if (running) gh.post(() -> { if (running && dpy != null && st != null) drawFrameInternal(false); });
    }

    public Mirror(DisplayManager dm, Listener l, int w, int h, int dpi, int requestedHz) {
        this.dm = dm;
        this.listener = l;
        this.W = w;
        this.H = h;
        this.DPI = dpi;
        this.requestedHz = requestedHz == 30 || requestedHz == 120 ? requestedHz : 60;
        this.tvW = w;
        this.tvH = h;
        ht = new HandlerThread("glmirror");
        ht.start();
        gh = new Handler(ht.getLooper());
    }

    void log(String s) {
        Log.i(TAG, s);
        if (listener != null) listener.onLog(s);
    }

    public float getFps() {
        return fps;
    }

    public float getRenderMs() {
        return renderMs;
    }

    public int getVdId() {
        return vdId;
    }

    public void start() {
        running = true;
        gh.post(this::initGl);
    }

    public void stop() {
        running = false;
        gh.post(this::releaseAll);
        ht.quitSafely();
    }

    public void setTvSurface(Surface s, int w, int h) {
        gh.post(() -> {
            tvSurface = s;
            tvW = w;
            tvH = h;
            // 热拔线：只销毁电视 EGLSurface，绝不触碰虚拟屏/预览/EGLContext，下一帧继续输出平板预览。
            if (s == null || !s.isValid()) {
                detachTv();
                return;
            }
            attachTv();
            if (running && dpy != null) drawFrameInternal(false);
        });
    }

    public void setPreviewSurface(Surface s, int w, int h) {
        gh.post(() -> {
            pvSurface = s;
            pvW = w;
            pvH = h;
            if (s == null || !s.isValid()) {
                detachPv();
                return;
            }
            attachPv();
            if (running && dpy != null && st != null && !previewSuppressed) drawFrameInternal(false);
        });
    }

    void initGl() {
        try {
            // 渲染线程提到显示优先级，减少 4K 双路合成被普通后台线程抢占造成的长帧
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver = new int[2];
            EGL14.eglInitialize(dpy, ver, 0, ver, 1);
            int[] ca = {
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE};
            EGLConfig[] cfgs = new EGLConfig[1];
            int[] n = new int[1];
            EGL14.eglChooseConfig(dpy, ca, 0, cfgs, 0, 1, n, 0);
            cfg = cfgs[0];
            int[] cta = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
            ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, cta, 0);
            int[] pba = {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE};
            pb = EGL14.eglCreatePbufferSurface(dpy, cfg, pba, 0);
            if (!EGL14.eglMakeCurrent(dpy, pb, pb, ctx)) {
                log("eglMakeCurrent failed");
                return;
            }
            initGlState();
            st = new SurfaceTexture(tex);
            st.setDefaultBufferSize(W, H);
            st.setOnFrameAvailableListener(this, gh);
            vdSurf = new Surface(st);
            // 优先由 root 守护进程创建「受信任」虚拟屏：不受信任的屏会拒绝第三方 App 内部
            // startActivity（B 站点视频后会被丢回主屏），受信任屏才能全程留在投送屏内。
            vd = null;
            boolean trusted = false;
            VdBridge.await(1500);
            // 只把设定刷新率交给系统创建 VD；App 跟随 VD 的原生 vsync 节奏运行。Mirror 输出不设上限、不跳帧。
            int tid = VdBridge.createVd(vdSurf, W, H, DPI, requestedHz);
            if (tid > 0) {
                vdId = tid;
                trusted = true;
            } else {
                int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                        | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
                try {
                    vd = dm.createVirtualDisplay(new android.hardware.display.VirtualDisplayConfig.Builder("y700-vd", W, H, DPI)
                            .setSurface(vdSurf).setFlags(flags).setRequestedRefreshRate(requestedHz).build());
                } catch (Throwable t) {
                    log("local VD native refresh fail hz=" + requestedHz + " err=" + t);
                }
                if (vd == null) vd = dm.createVirtualDisplay("y700-vd", W, H, DPI, vdSurf, flags);
                if (vd == null) {
                    log("createVirtualDisplay null");
                    return;
                }
                vdId = vd.getDisplay().getDisplayId();
            }
            this.trusted = trusted;
            fpsT0 = SystemClock.elapsedRealtime();
            String actualHz = "?";
            try {
                if (vd != null && vd.getDisplay() != null && vd.getDisplay().getMode() != null)
                    actualHz = String.format(Locale.US, "%.2f", vd.getDisplay().getMode().getRefreshRate());
                else if (trusted) actualHz = "daemon";
            } catch (Throwable ignored) { }
            log("VD ready id=" + vdId + " " + W + "x" + H + "@" + DPI + " requestedHz=" + requestedHz + " actualHz=" + actualHz
                    + (trusted ? " trusted" : " untrusted(fallback)"));
            attachTv();
            attachPv();
            if (listener != null) listener.onVdReady(vdId);
        } catch (Throwable t) {
            Log.e(TAG, "initGl", t);
            log("initGl fail " + t);
        }
    }

    static int compile(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            String info = GLES20.glGetShaderInfoLog(s);
            GLES20.glDeleteShader(s);
            throw new RuntimeException("shader compile: " + info);
        }
        return s;
    }

    void initGlState() {
        String vs = "attribute vec4 aPos; attribute vec4 aTex; uniform mat4 uMtx; varying vec2 vTex;\n"
                + "void main(){ gl_Position = aPos; vTex = (uMtx * aTex).xy; }";
        String fs = "#extension GL_OES_EGL_image_external : require\n"
                + "precision mediump float; varying vec2 vTex; uniform samplerExternalOES sTex;\n"
                + "void main(){ gl_FragColor = texture2D(sTex, vTex); }";
        int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, v);
        GLES20.glAttachShader(prog, f);
        GLES20.glLinkProgram(prog);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("link: " + GLES20.glGetProgramInfoLog(prog));
        aPos = GLES20.glGetAttribLocation(prog, "aPos");
        aTex = GLES20.glGetAttribLocation(prog, "aTex");
        uMtx = GLES20.glGetUniformLocation(prog, "uMtx");
        sTexLoc = GLES20.glGetUniformLocation(prog, "sTex");

        String cvs = "attribute vec2 aP; void main(){ gl_Position = vec4(aP, 0.0, 1.0); }";
        String cfs = "precision mediump float; uniform vec4 uColor; void main(){ gl_FragColor = uColor; }";
        int cv = compile(GLES20.GL_VERTEX_SHADER, cvs);
        int cf = compile(GLES20.GL_FRAGMENT_SHADER, cfs);
        curProg = GLES20.glCreateProgram();
        GLES20.glAttachShader(curProg, cv);
        GLES20.glAttachShader(curProg, cf);
        GLES20.glLinkProgram(curProg);
        GLES20.glGetProgramiv(curProg, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("cursor link: " + GLES20.glGetProgramInfoLog(curProg));
        curPos = GLES20.glGetAttribLocation(curProg, "aP");
        curColor = GLES20.glGetUniformLocation(curProg, "uColor");
        curBuf = ByteBuffer.allocateDirect(64 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();

        // 叠加层：普通 2D 纹理 + 预乘 alpha
        String ovs = "attribute vec2 aP; attribute vec2 aT; varying vec2 vT; void main(){ gl_Position = vec4(aP, 0.0, 1.0); vT = aT; }";
        String ofs = "precision mediump float; varying vec2 vT; uniform sampler2D sTex; void main(){ gl_FragColor = texture2D(sTex, vT); }";
        int ov = compile(GLES20.GL_VERTEX_SHADER, ovs);
        int of = compile(GLES20.GL_FRAGMENT_SHADER, ofs);
        ovlProg = GLES20.glCreateProgram();
        GLES20.glAttachShader(ovlProg, ov);
        GLES20.glAttachShader(ovlProg, of);
        GLES20.glLinkProgram(ovlProg);
        GLES20.glGetProgramiv(ovlProg, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("overlay link: " + GLES20.glGetProgramInfoLog(ovlProg));
        ovlAPos = GLES20.glGetAttribLocation(ovlProg, "aP");
        ovlATex = GLES20.glGetAttribLocation(ovlProg, "aT");
        ovlTexLoc = GLES20.glGetUniformLocation(ovlProg, "sTex");
        int[] ot = new int[1];
        GLES20.glGenTextures(1, ot, 0);
        ovlTexId = ot[0];
        ovlQuad = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();

        float[] q = {-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1};
        quad = ByteBuffer.allocateDirect(q.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(q).position(0);

        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        tex = t[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    void detachTv() {
        if (tvEgl == null) return;
        try {
            if (dpy != null && pb != null && pb != EGL14.EGL_NO_SURFACE && ctx != null) {
                EGL14.eglMakeCurrent(dpy, pb, pb, ctx);
            }
            EGL14.eglDestroySurface(dpy, tvEgl);
        } catch (Throwable t) {
            Log.e(TAG, "detachTv", t);
        }
        tvEgl = null;
        log("tv surface detached; virtual display/preview continue");
    }

    void attachTv() {
        if (ctx == null || tvSurface == null || !tvSurface.isValid()) return;
        if (tvEgl != null) detachTv();
        try {
            int[] a = {EGL14.EGL_NONE};
            tvEgl = EGL14.eglCreateWindowSurface(dpy, cfg, tvSurface, a, 0);
            log("tv surface attach " + (tvEgl != null) + " " + tvW + "x" + tvH);
        } catch (Throwable t) {
            log("attachTv fail " + t);
        }
    }

    void detachPv() {
        if (pvEgl == null) return;
        try {
            if (dpy != null && pb != null && ctx != null) EGL14.eglMakeCurrent(dpy, pb, pb, ctx);
            EGL14.eglDestroySurface(dpy, pvEgl);
        } catch (Throwable t) {
            log("detachPv fail " + t);
        }
        pvEgl = null;
        log("preview surface detached");
    }

    void attachPv() {
        if (previewSuppressed || ctx == null || pvSurface == null || !pvSurface.isValid()) return;
        if (pvEgl != null) detachPv();
        try {
            int[] a = {EGL14.EGL_NONE};
            pvEgl = EGL14.eglCreateWindowSurface(dpy, cfg, pvSurface, a, 0);
            log("preview surface attach " + (pvEgl != null) + " " + pvW + "x" + pvH);
        } catch (Throwable t) {
            log("attachPv fail " + t);
        }
    }

    @Override
    public void onFrameAvailable(SurfaceTexture surfaceTexture) {
        // 回调本来就派发在 glmirror 线程上，直接画，省掉一次 Handler 排队和每帧一个 lambda 分配
        frameAvailNs = SystemClock.elapsedRealtimeNanos();
        drawFrameInternal(true);
    }

    void drawFrame() {
        drawFrameInternal(true);
    }

    void drawFrameInternal(boolean update) {
        if (!running || dpy == null || st == null) return;
        long nowNs = SystemClock.elapsedRealtimeNanos();
        float framePvMs = 0f, framePvSwapMs = 0f, frameTvMs = 0f, frameTvSwapMs = 0f;
        try {
            if (!EGL14.eglMakeCurrent(dpy, pb, pb, ctx)) return;
            if (update) {
                st.updateTexImage();
                st.getTransformMatrix(mtx);
                long q = nowNs - frameAvailNs;
                if (frameAvailNs > 0 && q >= 0) {
                    statQueueNs += q;
                    if (q > statQueueMaxNs) statQueueMaxNs = q;
                }
            }
            // 先提交平板预览、再画电视：电视端 eglSwapBuffers 等缓冲/VSYNC 时不再拖住平板反馈
            long t1 = SystemClock.elapsedRealtimeNanos();
            int iv = pvInterval;
            boolean doPv = hostScreenOn && !previewSuppressed && pvEgl != null && pvSurface != null && pvSurface.isValid()
                    && (iv <= 1 || (pvCounter++ % iv) == 0);
            if (doPv) {
                render(pvEgl, pvW, pvH);
                long d = SystemClock.elapsedRealtimeNanos() - t1;
                if (update) {
                    pvDrawn++;
                    statPvNs += d;
                    if (d > statPvMaxNs) statPvMaxNs = d;
                    statPvSwapNs += lastSwapNs;
                    if (lastSwapNs > statPvSwapMaxNs) statPvSwapMaxNs = lastSwapNs;
                    framePvMs = d / 1000000f;
                    framePvSwapMs = lastSwapNs / 1000000f;
                }
            }
            long t2 = SystemClock.elapsedRealtimeNanos();
            // 每个到达的新帧都提交到电视；帧率只由 VD 原生刷新率决定，不做时间门控/跳帧。
            if (tvEgl != null && tvSurface != null && tvSurface.isValid()) {
                render(tvEgl, tvW, tvH);
                long d = SystemClock.elapsedRealtimeNanos() - t2;
                if (update) {
                    tvDrawn++;
                    statTvNs += d;
                    if (d > statTvMaxNs) statTvMaxNs = d;
                    statTvSwapNs += lastSwapNs;
                    if (lastSwapNs > statTvSwapMaxNs) statTvSwapMaxNs = lastSwapNs;
                    frameTvMs = d / 1000000f;
                    frameTvSwapMs = lastSwapNs / 1000000f;
                }
            }
            if (update) {
                frames++;
                if (frames == 1) {
                    fpsT0 = nowNs;
                    statWinStartNs = nowNs;
                    statLastNs = nowNs;
                } else {
                    long gap = nowNs - statLastNs;
                    statLastNs = nowNs;
                    if (ivCount < STAT_CAP) ivNs[ivCount++] = gap;
                    if (gap > 20000000L) statLong20++;
                    if (gap > 34000000L) statLong34++;
                    // 持久诊断：仅记录"60fps流中的丢拍/晚到"或单帧渲染/交换异常，正常帧/静止桌面不写，避免膨胀与干扰。
                    int priorFast = fastRunFrames;
                    if (gap >= 12000000L && gap <= 20800000L) {
                        if (fastRunFrames < 120) fastRunFrames++;
                    } else if (gap > 20800000L && gap <= 45000000L) {
                        if (fastRunFrames > 0) fastRunFrames--;
                    } else if (gap > 45000000L) {
                        fastRunFrames = 0;
                    }
                    boolean gapAnom = gap > 20800000L && gap < 800000000L && priorFast >= 2;
                    boolean renderSlow = frameTvMs > 8f || frameTvSwapMs > 8f || framePvMs > 8f || framePvSwapMs > 8f;
                    if (gapAnom || renderSlow) {
                        Diag.event(gapAnom ? "FRAME_GAP" : "RENDER_SLOW", String.format(Locale.US,
                                "gapMs=%.2f gapAnom=%s renderSlow=%s qMs=%.2f tvMs=%.2f tvSwapMs=%.2f pvMs=%.2f pvSwapMs=%.2f fastRun=%d",
                                gap / 1000000f, gapAnom, renderSlow, frameAvailNs > 0 ? Math.max(0, nowNs - frameAvailNs) / 1000000f : 0f,
                                frameTvMs, frameTvSwapMs, framePvMs, framePvSwapMs, fastRunFrames));
                    }
                    // 交互/离屏恢复诊断：静止流被按键/触摸触发的新帧，记录到达间隔与两路提交耗时，用于区分输入丢失、VD不出帧、GL阻塞。
                    if (gap > 25000000L && gap < 950000000L && !gapAnom) {
                        Diag.event("FRAME_WAKE", String.format(Locale.US, "gapMs=%.2f tvMs=%.2f tvSwapMs=%.2f pvMs=%.2f pvSwapMs=%.2f tvN=%d pvN=%d",
                                gap / 1000000f, frameTvMs, frameTvSwapMs, framePvMs, framePvSwapMs, tvDrawn, pvDrawn));
                    }
                }
                long win = nowNs - statWinStartNs;
                if (frames > 1 && win >= 1000000000L) {
                    int n = frames - 1;
                    fps = n * 1000000000f / win;
                    long sum = 0, max = 0;
                    for (int i = 0; i < ivCount; i++) {
                        long v = ivNs[i];
                        sum += v;
                        if (v > max) max = v;
                    }
                    System.arraycopy(ivNs, 0, sortedNs, 0, ivCount);
                    java.util.Arrays.sort(sortedNs, 0, ivCount);
                    long p50 = ivCount > 0 ? sortedNs[Math.min(ivCount - 1, (int) (ivCount * 0.50))] : 0;
                    long p95 = ivCount > 0 ? sortedNs[Math.min(ivCount - 1, (int) (ivCount * 0.95))] : 0;
                    renderMs = n > 0 ? (statTvNs + statPvNs) / 1000000f / n : 0f;
                    log(String.format(Locale.US,
                            "fps=%.1f n=%d ivAvg=%.2f p50=%.2f p95=%.2f max=%.2f >20ms=%d >34ms=%d"
                                    + " qAvg=%.2f qMax=%.2f"
                                    + " tvAvg=%.2f tvMax=%.2f tvSwapAvg=%.2f tvSwapMax=%.2f"
                                    + " pvAvg=%.2f pvMax=%.2f pvSwapAvg=%.2f pvSwapMax=%.2f tvN=%d pvN=%d",
                            fps, n, ivCount > 0 ? sum / 1000000f / ivCount : 0f,
                            p50 / 1000000f, p95 / 1000000f, max / 1000000f, statLong20, statLong34,
                            n > 0 ? statQueueNs / 1000000f / n : 0f, statQueueMaxNs / 1000000f,
                            tvDrawn > 0 ? statTvNs / 1000000f / tvDrawn : 0f, statTvMaxNs / 1000000f,
                            tvDrawn > 0 ? statTvSwapNs / 1000000f / tvDrawn : 0f, statTvSwapMaxNs / 1000000f,
                            pvDrawn > 0 ? statPvNs / 1000000f / pvDrawn : 0f, statPvMaxNs / 1000000f,
                            pvDrawn > 0 ? statPvSwapNs / 1000000f / pvDrawn : 0f, statPvSwapMaxNs / 1000000f,
                            tvDrawn, pvDrawn));
                    frames = 0;
                    ivCount = 0;
                    statLong20 = 0;
                    statLong34 = 0;
                    statQueueNs = 0;
                    statQueueMaxNs = 0;
                    statTvNs = 0;
                    statTvMaxNs = 0;
                    statTvSwapNs = 0;
                    statTvSwapMaxNs = 0;
                    statPvNs = 0;
                    statPvMaxNs = 0;
                    statPvSwapNs = 0;
                    statPvSwapMaxNs = 0;
                    tvDrawn = 0;
                    pvDrawn = 0;
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "drawFrame", t);
        }
    }

    void render(EGLSurface s, int w, int h) {
        if (!EGL14.eglMakeCurrent(dpy, s, s, ctx)) return;
        GLES20.glViewport(0, 0, w, h);
        GLES20.glClearColor(0.039f, 0.059f, 0.055f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

        int vw = w, vh = (int) ((long) w * H / W);
        if (vh > h) {
            vh = h;
            vw = (int) ((long) h * W / H);
        }
        int vx = (w - vw) / 2, vy = (h - vh) / 2;
        GLES20.glViewport(vx, vy, vw, vh);

        GLES20.glUseProgram(prog);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex);
        GLES20.glUniform1i(sTexLoc, 0);
        GLES20.glUniformMatrix4fv(uMtx, 1, false, mtx, 0);
        quad.position(0);
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(aTex);
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(aPos);
        GLES20.glDisableVertexAttribArray(aTex);
        drawPointer(w, h, vx, vy, vw, vh);
        if (s == tvEgl) drawTvOverlay(w, h);
        long ts = SystemClock.elapsedRealtimeNanos();
        EGL14.eglSwapBuffers(dpy, s);
        lastSwapNs = SystemClock.elapsedRealtimeNanos() - ts;
    }

    void drawTvOverlay(int w, int h) {
        if (ovlProg == 0) return;
        Bitmap bmp;
        int ox, oy;
        synchronized (ovlLock) {
            bmp = ovlBmp;
            ox = ovlX;
            oy = ovlY;
            if (bmp == null) {
                ovlAppliedSeq = -1;
                ovlAppliedBmp = null;
                return;
            }
            if (ovlSeq != ovlAppliedSeq || bmp != ovlAppliedBmp) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ovlTexId);
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                ovlAppliedSeq = ovlSeq;
                ovlAppliedBmp = bmp;
            }
        }
        int bw = bmp.getWidth(), bh = bmp.getHeight();
        float x0 = (float) ox / w * 2f - 1f;
        float x1 = (float) (ox + bw) / w * 2f - 1f;
        float y0 = 1f - (float) oy / h * 2f;
        float y1 = 1f - (float) (oy + bh) / h * 2f;
        ovlQuad.clear();
        ovlQuad.put(x0); ovlQuad.put(y0); ovlQuad.put(0f); ovlQuad.put(0f);
        ovlQuad.put(x0); ovlQuad.put(y1); ovlQuad.put(0f); ovlQuad.put(1f);
        ovlQuad.put(x1); ovlQuad.put(y0); ovlQuad.put(1f); ovlQuad.put(0f);
        ovlQuad.put(x1); ovlQuad.put(y1); ovlQuad.put(1f); ovlQuad.put(1f);
        ovlQuad.position(0);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glUseProgram(ovlProg);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ovlTexId);
        GLES20.glUniform1i(ovlTexLoc, 0);
        ovlQuad.position(0);
        GLES20.glEnableVertexAttribArray(ovlAPos);
        GLES20.glVertexAttribPointer(ovlAPos, 2, GLES20.GL_FLOAT, false, 16, ovlQuad);
        ovlQuad.position(2);
        GLES20.glEnableVertexAttribArray(ovlATex);
        GLES20.glVertexAttribPointer(ovlATex, 2, GLES20.GL_FLOAT, false, 16, ovlQuad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(ovlAPos);
        GLES20.glDisableVertexAttribArray(ovlATex);
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    // YoloMouse 风格经典鼠标箭头：大号亮粉填充 + 粗黑描边 + 浅粉高光；滚动模式换高亮青绿以区分状态。
    static final float[] POINTER_OUTLINE = {0f, 0f, 0f, 32f, 7.6f, 25.4f, 12.6f, 36f, 18.0f, 34f, 13.5f, 22.5f, 24.0f, 22.5f};
    static final float[] POINTER_FILL = {2.8f, 3.8f, 2.8f, 26.0f, 7.6f, 21.3f, 11.4f, 30.3f, 14.8f, 29.0f, 11.5f, 19.7f, 19.4f, 19.7f};
    static final float[] POINTER_GLOSS = {4.4f, 7.2f, 4.4f, 19.8f, 9.4f, 18.5f};

    void drawPointer(int w, int h, int vx, int vy, int vw, int vh) {
        if (!pointerVisible || curProg == 0) return;
        float scale = Math.max(1.2f, w / 1280f);
        float px = vx + pointerX / W * vw;
        float py = vy + pointerY / H * vh;
        drawPointerFan(w, h, px, py, scale, POINTER_OUTLINE, 0.035f, 0.005f, 0.045f, 1f);
        if (pointerStyle == 1) {
            drawPointerFan(w, h, px, py, scale, POINTER_FILL, 0.25f, 0.95f, 0.68f, 1f);
            drawPointerFan(w, h, px, py, scale, POINTER_GLOSS, 0.76f, 1.0f, 0.90f, 1f);
        } else {
            drawPointerFan(w, h, px, py, scale, POINTER_FILL, 1.0f, 0.10f, 0.56f, 1f);
            drawPointerFan(w, h, px, py, scale, POINTER_GLOSS, 1.0f, 0.60f, 0.82f, 1f);
        }
    }

    /** 7 顶点经典鼠标轮廓用扇形三角剖分（顶点0为所有三角形的公共尖端），一次 GL_TRIANGLES 填满。 */
    void drawPointerFan(int w, int h, float px, float py, float scale, float[] o, float r, float g, float b, float a) {
        curBuf.clear();
        int n = o.length / 2;
        for (int i = 1; i < n - 1; i++) {
            for (int k = 0; k < 3; k++) {
                int vi = k == 0 ? 0 : (k == 1 ? i : i + 1);
                float sx = px + o[vi * 2] * scale;
                float sy = py + o[vi * 2 + 1] * scale;
                curBuf.put(sx / w * 2f - 1f);
                curBuf.put(1f - sy / h * 2f);
            }
        }
        curBuf.position(0);
        GLES20.glUseProgram(curProg);
        GLES20.glVertexAttribPointer(curPos, 2, GLES20.GL_FLOAT, false, 0, curBuf);
        GLES20.glEnableVertexAttribArray(curPos);
        GLES20.glUniform4f(curColor, r, g, b, a);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, (n - 2) * 3);
        GLES20.glDisableVertexAttribArray(curPos);
    }

    void releaseAll() {
        try {
            if (dpy == null) return;
            if (vd != null) {
                vd.release();
                vd = null;
            }
            if (trusted) {
                VdBridge.release();
                trusted = false;
            }
            if (vdSurf != null) {
                vdSurf.release();
                vdSurf = null;
            }
            if (st != null) {
                st.setOnFrameAvailableListener(null);
                st.release();
                st = null;
            }
            EGL14.eglMakeCurrent(dpy, pb, pb, ctx);
            if (tvEgl != null) {
                EGL14.eglDestroySurface(dpy, tvEgl);
                tvEgl = null;
            }
            if (pvEgl != null) {
                EGL14.eglDestroySurface(dpy, pvEgl);
                pvEgl = null;
            }
            if (pb != null) {
                EGL14.eglDestroySurface(dpy, pb);
                pb = null;
            }
            if (ctx != null) {
                EGL14.eglDestroyContext(dpy, ctx);
                ctx = null;
            }
            EGL14.eglReleaseThread();
            EGL14.eglTerminate(dpy);
            dpy = null;
            log("released");
        } catch (Throwable t) {
            Log.e(TAG, "releaseAll", t);
        }
    }
}
