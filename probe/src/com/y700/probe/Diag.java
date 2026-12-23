package com.y700.probe;

import android.content.Context;
import android.util.Log;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * App 侧可持久化诊断日志：每秒渲染统计、逐帧异常、GPU/CPU 采样与关键操作。
 * 调用方只做非阻塞入队，独立后台线程写应用私有目录 files/diag.log，带4MB×3备份轮转。
 * 目的：用户只用 App 复现现象，事后按时间点拉取日志分析，不依赖 logcat 环形缓冲。
 */
public final class Diag {
    static final String TAG = "Y700Diag";
    static final long MAX_BYTES = 4L * 1024 * 1024;
    static final int MAX_BACKUPS = 3;
    static final ArrayBlockingQueue<Entry> QUEUE = new ArrayBlockingQueue<>(8192);
    static final AtomicInteger DROPPED = new AtomicInteger();

    static final class Entry {
        final long t;
        final String tag;
        final String msg;

        Entry(long t, String tag, String msg) {
            this.t = t;
            this.tag = tag;
            this.msg = msg;
        }
    }

    static volatile boolean started = false;
    static File dir;
    static long initWallMs;

    private Diag() {
    }

    public static void init(Context ctx) {
        try {
            synchronized (Diag.class) {
                if (started) return;
                dir = ctx.getApplicationContext().getFilesDir();
                if (dir == null) return;
                if (!dir.exists()) dir.mkdirs();
                initWallMs = System.currentTimeMillis();
                started = true;
            }
            Thread th = new Thread(Diag::loop, "y700-diag");
            th.setDaemon(true);
            th.start();
        } catch (Throwable t) {
            Log.e(TAG, "diag init fail " + t);
        }
    }

    /** 非阻塞写入一条诊断事件；队列满时丢弃并计数，不阻塞渲染线程/主线程。 */
    public static void event(String tag, String msg) {
        if (!started || tag == null || msg == null) return;
        if (!QUEUE.offer(new Entry(System.currentTimeMillis(), tag, msg))) DROPPED.incrementAndGet();
    }

    static File currentFile() {
        return new File(dir, "diag.log");
    }

    static void rotate() {
        try {
            File oldest = new File(dir, "diag." + MAX_BACKUPS + ".log");
            if (oldest.exists()) oldest.delete();
            for (int i = MAX_BACKUPS - 1; i >= 1; i--) {
                File from = new File(dir, "diag." + i + ".log");
                File to = new File(dir, "diag." + (i + 1) + ".log");
                if (from.exists()) {
                    if (to.exists()) to.delete();
                    from.renameTo(to);
                }
            }
            File cur = currentFile();
            if (cur.exists()) cur.renameTo(new File(dir, "diag.1.log"));
        } catch (Throwable t) {
            Log.e(TAG, "diag rotate fail " + t);
        }
    }

    static void loop() {
        BufferedWriter w = null;
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
        try {
            File f = currentFile();
            if (f.exists() && f.length() >= MAX_BYTES) {
                rotate();
                f = currentFile();
            }
            w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8), 8192);
            long now = System.currentTimeMillis();
            w.write("# DIAG_START wall=" + now + " local=" + fmt.format(new Date(now)) + " pid=" + android.os.Process.myPid() + "\n");
            w.flush();
            while (true) {
                Entry e = QUEUE.take();
                int drop = DROPPED.getAndSet(0);
                if (drop > 0) write(w, fmt, new Entry(System.currentTimeMillis(), "DIAG", "dropped_events=" + drop));
                write(w, fmt, e);
                for (int i = 0; i < 31; i++) {
                    Entry n = QUEUE.poll();
                    if (n == null) break;
                    int d = DROPPED.getAndSet(0);
                    if (d > 0) write(w, fmt, new Entry(System.currentTimeMillis(), "DIAG", "dropped_events=" + d));
                    write(w, fmt, n);
                }
                w.flush();
                if (f.length() >= MAX_BYTES) {
                    try { w.close(); } catch (Throwable ignored) { }
                    w = null;
                    rotate();
                    f = currentFile();
                    w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8), 8192);
                    long t = System.currentTimeMillis();
                    w.write("# DIAG_ROTATE wall=" + t + " local=" + fmt.format(new Date(t)) + "\n");
                    w.flush();
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "diag writer stopped " + t);
        } finally {
            if (w != null) try { w.close(); } catch (Throwable ignored) { }
        }
    }

    static void write(BufferedWriter w, SimpleDateFormat fmt, Entry e) throws Exception {
        w.write(Long.toString(e.t));
        w.write(' ');
        w.write(fmt.format(new Date(e.t)));
        w.write(" [");
        w.write(e.tag);
        w.write("] ");
        w.write(e.msg);
        w.write('\n');
    }
}
