package com.y700.probe;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;

/**
 * App 与 root 守护进程之间的 FIFO 文本协议客户端（进程内单例）。
 */
public final class Bridge {
    static final String TAG = "Y700Bridge";
    static final Object LOCK = new Object();
    static OutputStream out;
    static boolean connecting;
    static volatile boolean connected;
    static final ArrayDeque<String> pending = new ArrayDeque<>();
    static int dropped = 0;

    private Bridge() {
    }

    public static boolean isConnected() {
        return connected;
    }

    public static void connect(Context ctx) {
        synchronized (LOCK) {
            if (connected || connecting) return;
            connecting = true;
        }
        final File dir = ctx.getApplicationContext().getFilesDir();
        new Thread(() -> {
            try {
                if (!dir.exists()) dir.mkdirs();
                File fifo = new File(dir, "inj.fifo");
                if (!fifo.exists()) {
                    try {
                        android.system.Os.mkfifo(fifo.getAbsolutePath(), 0666);
                    } catch (Throwable t) {
                        Log.e(TAG, "mkfifo " + t);
                    }
                }
                FileOutputStream fos = new FileOutputStream(fifo);
                synchronized (LOCK) {
                    out = fos;
                    connecting = false;
                    connected = true;
                    String s;
                    while ((s = pending.poll()) != null) {
                        try {
                            fos.write((s + "\n").getBytes());
                        } catch (Throwable t) {
                            Log.e(TAG, "flush " + t);
                        }
                    }
                    fos.flush();
                }
                Log.i(TAG, "fifo connected");
            } catch (Throwable t) {
                synchronized (LOCK) {
                    connecting = false;
                    connected = false;
                }
                Log.e(TAG, "connect fail " + t);
            }
        }, "bridge-connect").start();
    }

    public static void send(String line) {
        Log.i(TAG, ">> " + (line.length() > 80 ? line.substring(0, 80) + "..." : line));
        sendInternal(line);
    }

    /** 高频连续滚轮等不逐条打 Log 的发送，协议与 send 完全相同。 */
    public static void sendQuiet(String line) {
        sendInternal(line);
    }

    private static void sendInternal(String line) {
        synchronized (LOCK) {
            if (out != null) {
                try {
                    out.write((line + "\n").getBytes());
                    out.flush();
                    return;
                } catch (Throwable t) {
                    Log.e(TAG, "write fail, reconnect " + t);
                    closeLocked();
                }
            }
            if (pending.size() > 64) {
                dropped++;
            } else {
                pending.add(line);
            }
        }
    }

    static void closeLocked() {
        try {
            if (out != null) out.close();
        } catch (Throwable ignored) {
        }
        out = null;
        connected = false;
        connecting = false;
    }

    public static void close() {
        synchronized (LOCK) {
            closeLocked();
            pending.clear();
        }
    }
}
