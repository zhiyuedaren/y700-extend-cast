package com.y700.probe;

import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.view.Display;

/**
 * 外接屏信息读取（App 侧）：displayId 永远动态枚举，绝不写死（插拔/重启后会变）。
 */
public final class ExtScreen {
    public static final class Info {
        public int displayId;
        public String name = "";
        public int modeW, modeH;     // 物理模式分辨率（用于判断源比例/铺满全屏）
        public int logicalW, logicalH; // 逻辑坐标尺寸（用于注入坐标映射）
        public float hz = 60f;
    }

    private ExtScreen() { }

    public static Display findExternalDisplay(DisplayManager dm) {
        if (dm == null) return null;
        Display fallback = null;
        for (Display d : dm.getDisplays()) {
            int id = d.getDisplayId();
            if (id == 0) continue;
            if ((d.getFlags() & Display.FLAG_PRESENTATION) != 0) return d;
            if (fallback == null) fallback = d;
        }
        return fallback;
    }

    public static Info read(DisplayManager dm) {
        Display d = findExternalDisplay(dm);
        if (d == null) return null;
        Info info = new Info();
        info.displayId = d.getDisplayId();
        info.name = d.getName() == null ? "外接显示器" : d.getName();
        try {
            if (d.getMode() != null) {
                info.modeW = d.getMode().getPhysicalWidth();
                info.modeH = d.getMode().getPhysicalHeight();
                info.hz = d.getMode().getRefreshRate();
            }
        } catch (Throwable ignored) { }
        Point p = new Point();
        try { d.getRealSize(p); } catch (Throwable ignored) { }
        info.logicalW = p.x > 0 ? p.x : info.modeW;
        info.logicalH = p.y > 0 ? p.y : info.modeH;
        if (info.modeW <= 0) info.modeW = info.logicalW;
        if (info.modeH <= 0) info.modeH = info.logicalH;
        return info;
    }
}
