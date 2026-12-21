package com.y700.probe;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;

/**
 * 读取 root 守护进程每秒写入 files/perf.txt 的整机负载采样。
 * App 自身无权读取 /proc/stat 与 kgsl sysfs，所以由 Injector 采样后落到应用私有目录。
 * 格式：gpu=<整数或-1> cpu=<整数或-1> bypass=<1开启/0未开启/-1未知> t=<毫秒时间戳>
 */
final class Perf {
    static int gpu = -1;
    static int cpu = -1;
    static int bypass = -1; // 1=旁路充电已开启，0=未开启，-1=未知/采样失效

    private Perf() {
    }

    static void sample(Context ctx) {
        File f = new File(ctx.getFilesDir(), "perf.txt");
        int g = -1, c = -1, bp = -1;
        long ts = 0;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            String line = br.readLine();
            if (line != null) {
                for (String p : line.trim().split("\\s+")) {
                    int eq = p.indexOf('=');
                    if (eq <= 0) continue;
                    String k = p.substring(0, eq), v = p.substring(eq + 1);
                    try {
                        if (k.equals("gpu")) g = Integer.parseInt(v);
                        else if (k.equals("cpu")) c = Integer.parseInt(v);
                        else if (k.equals("bypass")) bp = Integer.parseInt(v);
                        else if (k.equals("t")) ts = Long.parseLong(v);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        long now = System.currentTimeMillis();
        if (ts <= 0 || now - ts > 5000 || now < ts - 5000) {
            gpu = -1;
            cpu = -1;
            bypass = -1;
            return;
        }
        gpu = (g >= 0 && g <= 100) ? g : -1;
        cpu = (c >= 0 && c <= 100) ? c : -1;
        bypass = (bp == 0 || bp == 1) ? bp : -1;
    }
}
