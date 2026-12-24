package com.y700.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/** 主界面（复刻 mockup-v0.3 屏幕 1），全部自绘。设计坐标系 1080×675。 */
public class HomeView extends View {
    public interface Listener {
        void onStart();
        void onExtConsole();
        void onResolution(int idx);
        void onFrameLimit(int hz);
        void onKeepAwake();
        void onRotateUi();
        void onExitConfirmed();
    }

    // 首屏遥控焦点图：所有可操作控件共用同一套四向/确认处理，不按控件写特殊按键分支。
    static final int FOCUS_START = 0;
    static final int FOCUS_RES0 = 1;
    static final int FOCUS_RES1 = 2;
    static final int FOCUS_RES2 = 3;
    static final int FOCUS_AWAKE = 4;
    static final int FOCUS_ROTATE = 5;
    static final int FOCUS_FPS30 = 6;
    static final int FOCUS_FPS60 = 7;
    static final int FOCUS_FPS120 = 8;
    static final int FOCUS_EXT_START = 9;
    static final int DIR_UP = 0, DIR_DOWN = 1, DIR_LEFT = 2, DIR_RIGHT = 3;
    static final String REMOTE_TAG = "Y700Home";
    static final String[] FOCUS_NAMES = {"start", "res_2560x1440", "res_1920x1080", "res_3840x2160", "keep_awake", "rotate_ui", "fps_30", "fps_60", "fps_120", "ext_console"};
    int remoteFocus = FOCUS_START;  // 冷启动默认焦点：开始扩展投送
    int lastResFocus = -1;          // 离开分辨率组后记住上次停留档；-1 表示使用当前生效档
    int lastFpsFocus = FOCUS_FPS60; // 从常亮行按↑回到上次停留的帧率档
    boolean okHeld = false;         // OK 按下反馈；仅在抬手时执行一次
    boolean remoteFocusVisible = true; // 输入模式：遥控按键显示白环；手指触摸隐藏白环，变为普通触摸
    boolean exitConfirmVisible = false; // 首页 Back 二次确认：默认焦点在“是，彻底关闭”
    static final int EXIT_NO = 0, EXIT_YES = 1;
    int exitConfirmFocus = EXIT_YES;
    final RectF rExitNo = new RectF(), rExitYes = new RectF();

    Listener listener;
    int resolutionIdx = 0;      // 0 = 2560x1440, 1 = 1920x1080, 2 = 3840x2160
    boolean keepAwake = false; // 默认关闭：投送约2分钟无操作自动息屏但不断投送，触屏恢复
    int frameLimitHz = 60;      // 虚拟屏原生刷新率：30/60/120，默认60；仅传给 VD 创建，不做输出门控
    boolean externalConnected = false;
    boolean rootOk = false;
    String mainRes = "3040 × 1904";
    String mainDpi = "440 dpi";
    String extTitle = "外接 16:9 显示器";
    String extIdText = "";
    String extLine1 = "";
    String extLine2 = "系统 PC 桌面将由「扩展投送」全屏接管";

    float s = 1f, offX = 0, offY = 0;

    // 全屏渐变只创建一次：每次 onDraw 新建 shader 会让整屏重绘变重。
    Paint pBoard, pGlow, pGlow2, pMark, pStartGradient;
    final RectF rRes0 = new RectF(), rRes1 = new RectF(), rRes2 = new RectF(),
            rFps30 = new RectF(), rFps60 = new RectF(), rFps120 = new RectF(),
            rAwake = new RectF(), rStart = new RectF(), rExtStart = new RectF(), rRotate = new RectF();

    void initPaints() {
        if (pBoard != null) return;
        pBoard = U.fill(U.BOARD);
        pGlow = U.fill(0xFFFFFFFF);
        pGlow.setShader(new RadialGradient(80, -40, 520,
                new int[]{0x244ADEA8, 0x004ADEA8}, null, Shader.TileMode.CLAMP));
        pGlow2 = U.fill(0xFFFFFFFF);
        pGlow2.setShader(new RadialGradient(1010, 100, 480,
                new int[]{0x147DB7E8, 0x007DB7E8}, null, Shader.TileMode.CLAMP));
        pMark = U.fill(0xFFFFFFFF);
        pMark.setShader(new LinearGradient(28, 24, 72, 68, new int[]{0xFF78EDC3, 0xFF2BCB94},
                null, Shader.TileMode.CLAMP));
        pStartGradient = U.fill(0xFFFFFFFF);
        pStartGradient.setShader(new LinearGradient(28, 593, 585, 651,
                new int[]{0xFF7AEFC6, 0xFF4ADEA8, 0xFF2BCB94}, new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP));
    }

    public HomeView(Context c) {
        super(c);
        // 遥控导航由 MainActivity.dispatchKeyEvent → handleRemoteKey 统一处理，不依赖 View 自身焦点。
        // 若保留 setFocusable(true)，硬件方向键离开触摸模式后系统会给整块全屏 View 画默认焦点高亮（全屏灰白罩）。
        setFocusable(false);
        setFocusableInTouchMode(false);
        setDefaultFocusHighlightEnabled(false);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    private static boolean same(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    public void update(int resIdx, int frameLimitHz, boolean keepAwake, boolean ext, boolean root,
                       String mainRes, String mainDpi, String extTitle, String extIdText,
                       String extLine1) {
        // 首页定时器每 1.5 秒会调一次；内容没变就不要重绘整屏。
        // 全屏自绘 View 反复 invalidate 会在外接屏接入时造成可见闪帧。
        if (resIdx == resolutionIdx && frameLimitHz == this.frameLimitHz
                && keepAwake == this.keepAwake && ext == externalConnected
                && root == rootOk
                && same(mainRes, this.mainRes) && same(mainDpi, this.mainDpi)
                && same(extTitle, this.extTitle) && same(extIdText, this.extIdText)
                && same(extLine1, this.extLine1)) {
            return;
        }
        this.resolutionIdx = resIdx;
        this.frameLimitHz = frameLimitHz == 30 || frameLimitHz == 120 ? frameLimitHz : 60;
        this.keepAwake = keepAwake;
        this.externalConnected = ext;
        this.rootOk = root;
        if (mainRes != null) this.mainRes = mainRes;
        if (mainDpi != null) this.mainDpi = mainDpi;
        if (extTitle != null) this.extTitle = extTitle;
        if (extIdText != null) this.extIdText = extIdText;
        if (extLine1 != null) this.extLine1 = extLine1;
        invalidate();
    }

    private void fit() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        s = Math.min(w / 1080f, h / 675f);
        offX = (w - 1080f * s) / 2f;
        offY = (h - 675f * s) / 2f;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fit();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        fit();
        canvas.drawColor(U.PAGE);
        canvas.save();
        canvas.translate(offX, offY);
        canvas.scale(s, s);

        // 背景
        initPaints();
        canvas.drawRect(0, 0, 1080, 675, pBoard);
        canvas.drawRect(0, 0, 1080, 675, pGlow);
        canvas.drawRect(0, 0, 1080, 675, pGlow2);

        // 顶栏
        U.rr(canvas, 28, 24, 44, 44, 13, pMark);
        TextPaint markT = U.text(14f, U.LIME_INK, U.BOLD);
        markT.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("16:9", 50, 24 + 27, markT);

        canvas.drawText("扩展投送", 85, 24 + 19, U.text(19f, U.TEXT, U.BOLD));
        canvas.drawText("拯救者 Y700 四代 · TB322FC · 有线扩展 DP Alt", 85, 24 + 40, U.text(11.5f, U.DIM2, U.SANS));

        // 右上角 chips
        String chip1 = externalConnected ? "外接已连接" : "未检测到外接";
        String chip2 = rootOk ? "Root 已连接" : "守护未连接";
        float w1 = U.chipWidth(chip1), w2 = U.chipWidth(chip2);
        float chipY = 24 + 9;
        U.chip(canvas, 1080 - 28 - w1, chipY, chip1,
                externalConnected ? 0xFF8CEBC7 : U.AMBER,
                externalConnected ? 0x1F4ADEA8 : 0x1FF2B866,
                externalConnected ? 0x4D4ADEA8 : 0x4DF2B866);
        U.chip(canvas, 1080 - 28 - w1 - 10 - w2, chipY, chip2,
                rootOk ? 0xFF8CEBC7 : U.AMBER,
                rootOk ? 0x1F4ADEA8 : 0x1FF2B866,
                rootOk ? 0x4D4ADEA8 : 0x4DF2B866);

        // 顶栏手动“翻转界面”按钮：只旋转平板宿主 UI 180°，电视和虚拟屏方向不变
        TextPaint rotT = U.text(12.5f, 0xFF8CEBC7, U.MED);
        float rotW = rotT.measureText("翻转界面") + 48f, rotH = 32f;
        float rotX = 1080 - 28 - w1 - 10 - w2 - 12 - rotW, rotY = chipY - 3f;
        rRotate.set(rotX, rotY, rotX + rotW, rotY + rotH);
        U.rr(canvas, rotX, rotY, rotW, rotH, 16f, U.fill(0x1F4ADEA8));
        U.rr(canvas, rotX, rotY, rotW, rotH, 16f, U.stroke(0x594ADEA8, 1f));
        U.iconRotate(canvas, rotX + 19f, rotY + rotH / 2f, 17f, 0xFF8CEBC7);
        canvas.drawText("翻转界面", rotX + 33f, rotY + rotH / 2f + 4.5f, rotT);

        // ---------------- 左列 ----------------
        float lx = 28, lw = 557;
        float top = 96;

        // 卡片1：当前主屏
        float c1h = 184;
        U.card(canvas, lx, top, lw, c1h, 18, 0xF21A2622, 0xF2111A17);
        canvas.drawText("当前主屏", lx + 18, top + 28, U.text(12f, U.DIM, U.SANS));
        String nativeChip = "16:10 原生 · 不修改";
        float nw = U.chipWidth(nativeChip);
        U.chip(canvas, lx + lw - 18 - nw, top + 12, nativeChip, 0xFFA7B8C4, 0x148FA8A0, 0x338FA8A0);

        TextPaint numP = U.text(43f, U.TEXT, U.BOLD);
        float nx = lx + 18;
        String a = mainRes.split("×")[0].trim();
        String b = mainRes.contains("×") ? mainRes.split("×")[1].trim() : "";
        canvas.drawText(a, nx, top + 88, numP);
        nx += numP.measureText(a) + 8;
        canvas.drawText("×", nx, top + 88, U.text(23f, U.DIM2, U.SANS));
        nx += U.text(23f, U.DIM2, U.SANS).measureText("×") + 10;
        canvas.drawText(b, nx, top + 88, numP);

        float rx = lx + lw - 18 - 86, ry = top + 44;
        U.rr(canvas, rx, ry, 86, 54, 9, U.fill(0x144ADEA8));
        U.rr(canvas, rx, ry, 86, 54, 9, U.stroke(0x804ADEA8, 1.5f));
        Paint dash = U.stroke(0x664ADEA8, 1f);
        dash.setPathEffect(new android.graphics.DashPathEffect(new float[]{4, 3}, 0));
        U.rr(canvas, rx + 7, ry + 7, 72, 40, 5, dash);
        TextPaint ratioT = U.text(13f, U.LIME, U.BOLD);
        ratioT.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("16:10", rx + 43, ry + 32, ratioT);
        ratioT.setTextAlign(Paint.Align.LEFT);

        // 主屏 meta
        canvas.drawLine(lx + 18, top + 112, lx + lw - 18, top + 112, U.stroke(0x0DFFFFFF, 1f));
        String[][] meta = {
                {"逻辑密度", mainDpi, ""},
                {"主屏参数", "零改动", "good"},
                {"触控设备", "NVT · 正常", ""},
                {"投送时平板", "预览 + 触控", ""}
        };
        float mx = lx + 18;
        float colW = (lw - 36) / 4f;
        for (int i = 0; i < meta.length; i++) {
            if (i > 0) canvas.drawLine(mx + 13, top + 122, mx + 13, top + 164, U.stroke(0x0DFFFFFF, 1f));
            canvas.drawText(meta[i][0], mx + (i > 0 ? 13 : 0), top + 134, U.text(10.5f, U.DIM2, U.SANS));
            canvas.drawText(meta[i][1], mx + (i > 0 ? 13 : 0), top + 153,
                    U.text(12.5f, "good".equals(meta[i][2]) ? U.JADE : 0xFFE3EEE8, U.MED));
            mx += colW;
        }

        // 卡片2：外接显示器
        float c2y = top + c1h + 14;
        float c2h = 124;
        U.card(canvas, lx, c2y, lw, c2h, 18, 0xF21A2622, 0xF2111A17);
        canvas.drawText("外接显示器", lx + 18, c2y + 28, U.text(12f, U.DIM, U.SANS));
        String extChip = externalConnected ? "16:9 · 扩展模式" : "等待连接";
        float ew = U.chipWidth(extChip);
        U.chip(canvas, lx + lw - 18 - ew, c2y + 12, extChip,
                externalConnected ? U.LIME : U.AMBER,
                externalConnected ? 0x1F4ADEA8 : 0x1FF2B866,
                externalConnected ? 0x4D4ADEA8 : 0x4DF2B866);

        // 外接缩略图（3×2 小格）
        float tx = lx + 18, ty = c2y + 42;
        U.rr(canvas, tx, ty, 128, 72, 9, U.fill(0xFF0B1512));
        U.rr(canvas, tx, ty, 128, 72, 9, U.stroke(0x804ADEA8, 1f));
        for (int r = 0; r < 2; r++) {
            for (int c = 0; c < 3; c++) {
                float bx = tx + 6 + c * 39, by = ty + 6 + r * 31;
                Paint tp = U.fill(0xFF162821);
                tp.setStrokeWidth(1f);
                U.rr(canvas, bx, by, 36, 28, 4, tp);
                U.rr(canvas, bx, by, 36, 28, 4, U.stroke(0x334ADEA8, 1f));
            }
        }

        float ix = tx + 128 + 16;
        TextPaint extT = U.text(15f, U.TEXT, U.BOLD);
        canvas.drawText(extTitle, ix, c2y + 62, extT);
        float tw = extT.measureText(extTitle) + 8;
        canvas.drawText(extIdText == null ? "" : extIdText, ix + tw, c2y + 62, U.text(10f, U.DIM2, U.SANS));

        if (externalConnected) {
            TextPaint l1 = U.text(11f, U.DIM, U.SANS);
            canvas.drawText(extLine1 == null ? "" : extLine1, ix, c2y + 82, l1);
            canvas.drawText(extLine2, ix, c2y + 100, U.text(11f, U.DIM, U.SANS));
        } else {
            canvas.drawText("请用 USB-C 线连接 16:9 显示器 / 电视", ix, c2y + 82, U.text(11f, U.DIM, U.SANS));
            canvas.drawText("插线后可手动点下方直出控制台", ix, c2y + 100, U.text(11f, U.DIM2, U.SANS));
        }

        // 底部动作按钮（左列底部）：插线时提供「显示器直出控制台」主按钮 + 旧「虚拟屏投送」次按钮；未插线保留原单按钮
        float by = 651 - 58;
        rExtStart.set(0, 0, 0, 0);
        if (externalConnected) {
            rExtStart.set(lx, by, lx + 326, by + 58);
            rStart.set(lx + 340, by, lx + lw, by + 58);
            U.rr(canvas, rExtStart.left, by, rExtStart.width(), 58, 16, U.fill(0xFF4ADEA8));
            U.iconPlay(canvas, rExtStart.left + 20, rExtStart.centerY() - 1, 18, U.LIME_INK);
            canvas.drawText("显示器直出控制台", rExtStart.left + 42, rExtStart.centerY() + 5.5f, U.text(15.5f, U.LIME_INK, U.BOLD));

            U.rr(canvas, rStart.left, by, rStart.width(), 58, 16, U.fill(0x1A4ADEA8));
            U.rr(canvas, rStart.left, by, rStart.width(), 58, 16, U.stroke(0x594ADEA8, 1.2f));
            TextPaint vp = U.text(14.5f, 0xFFB8FFE8, U.MED);
            vp.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("虚拟屏投送", rStart.centerX(), rStart.centerY() + 5f, vp);
            vp.setTextAlign(Paint.Align.LEFT);
        } else {
            rStart.set(lx, by, lx + lw, by + 58);
            U.rr(canvas, rStart.left, by, rStart.width(), 58, 16, pStartGradient);
            U.iconPlay(canvas, rStart.centerX() - 76, rStart.centerY() - 1, 20, U.LIME_INK);
            canvas.drawText("开始扩展投送", rStart.centerX() - 58, rStart.centerY() + 6, U.text(16f, U.LIME_INK, U.BOLD));
        }

        // ---------------- 右列 ----------------
        float rx0 = 603, rw = 449;

        // 设置卡片（12-23 加入虚拟屏原生刷新率行）
        float sh = 288;
        U.card(canvas, rx0, 96, rw, sh, 18, 0xF21A2622, 0xF2111A17);
        canvas.drawText("投送设置", rx0 + 18, 96 + 28, U.text(12f, U.DIM, U.SANS));
        TextPaint tiny = U.text(10f, U.DIM2, U.SANS);
        tiny.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("无需改主屏", rx0 + rw - 18, 96 + 28, tiny);
        tiny.setTextAlign(Paint.Align.LEFT);

        float segY = 96 + 44;
        float segW = (rw - 36 - 20) / 3f, segH = 72;
        rRes0.set(rx0 + 18, segY, rx0 + 18 + segW, segY + segH);
        rRes1.set(rx0 + 18 + segW + 10, segY, rx0 + 18 + 2 * segW + 10, segY + segH);
        rRes2.set(rx0 + 18 + 2 * (segW + 10), segY, rx0 + rw - 18, segY + segH);
        drawResOption(canvas, rRes0, "2560 × 1440", "最清晰 · 1280×720dp", "推荐", resolutionIdx == 0, true);
        drawResOption(canvas, rRes1, "1920 × 1080", "更省电 · 1280×720dp", null, resolutionIdx == 1, false);
        drawResOption(canvas, rRes2, "3840 × 2160", "4K · 1280×720dp", null, resolutionIdx == 2, false);

        // 虚拟屏原生刷新率：30 / 60 / 120，默认60；App 按该刷新率运行，Mirror 不丢帧
        canvas.drawText("虚拟屏帧率", rx0 + 18, 233, U.text(12.5f, 0xFFC9D4E0, U.MED));
        TextPaint fpsHint = U.text(10f, U.DIM2, U.SANS);
        fpsHint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("原生刷新 · 默认 60", rx0 + rw - 18, 233, fpsHint);
        fpsHint.setTextAlign(Paint.Align.LEFT);
        float fY = 241f, fH = 34f;
        rFps30.set(rx0 + 18, fY, rx0 + 18 + segW, fY + fH);
        rFps60.set(rx0 + 18 + segW + 10, fY, rx0 + 18 + 2 * segW + 10, fY + fH);
        rFps120.set(rx0 + 18 + 2 * (segW + 10), fY, rx0 + rw - 18, fY + fH);
        drawFpsOption(canvas, rFps30, "30 fps", frameLimitHz == 30);
        drawFpsOption(canvas, rFps60, "60 fps", frameLimitHz == 60);
        drawFpsOption(canvas, rFps120, "120 fps", frameLimitHz == 120);

        float rowY = fY + fH + 8;
        float rowH = 45;
        // row1 逻辑密度
        drawRow(canvas, rx0 + 18, rowY, rw - 36, rowH, "逻辑密度", "按 16:9 标准换算，App 正常排版",
                resolutionIdx == 0 ? "320 dpi" : (resolutionIdx == 1 ? "240 dpi" : "480 dpi"));
        // row2 屏幕常亮（触控板入口已移除：平板预览始终直接触控）
        rAwake.set(rx0 + 18, rowY + rowH, rx0 + rw - 18, rowY + rowH * 2);
        drawRow(canvas, rx0 + 18, rowY + rowH, rw - 36, rowH, "投送时屏幕常亮",
                keepAwake ? "投送期间保持亮屏，不自动息屏" : "约2分钟无操作自动息屏，触屏恢复，投送不断", null);
        float sw = 34, shh = 19;
        float swX = rx0 + rw - 18 - sw, swY = rowY + rowH + (rowH - shh) / 2f;
        if (keepAwake) {
            U.rr(canvas, swX, swY, sw, shh, 9.5f, U.fill(0x384ADEA8));
            U.rr(canvas, swX, swY, sw, shh, 9.5f, U.stroke(0x994ADEA8, 1f));
            canvas.drawCircle(swX + sw - 10, swY + shh / 2, 6.5f, U.fill(U.JADE));
        } else {
            U.rr(canvas, swX, swY, sw, shh, 9.5f, U.fill(0xFF1F2B27));
            U.rr(canvas, swX, swY, sw, shh, 9.5f, U.stroke(U.LINE2, 1f));
            canvas.drawCircle(swX + 10, swY + shh / 2, 6.5f, U.fill(0xFF8FA49A));
        }

        // 说明卡片
        float ey = 96 + sh + 14;
        float eh = 651 - ey;
        U.card(canvas, rx0, ey, rw, eh, 18, 0xF21A2622, 0xF2111A17);
        canvas.drawText("投送时会发生什么", rx0 + 18, ey + 28, U.text(12f, U.DIM, U.SANS));
        tiny.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("3 步", rx0 + rw - 18, ey + 28, tiny);
        tiny.setTextAlign(Paint.Align.LEFT);

        String[][] steps = {
                {"1", "外接屏：16:9 原生排版，满屏、不变形、不裁切。"},
                {"2", "平板：默认镜像预览并可直接触控，底栏可切「仅电视」。"},
                {"3", "拔线仅暂停电视输出并恢复预览；回插自动续投。"}
        };
        float sy = ey + 46;
        for (String[] st : steps) {
            U.rr(canvas, rx0 + 18, sy, 20, 20, 7, U.fill(0x1F4ADEA8));
            U.rr(canvas, rx0 + 18, sy, 20, 20, 7, U.stroke(0x4D4ADEA8, 1f));
            TextPaint numT = U.text(11f, U.LIME, U.BOLD);
            numT.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(st[0], rx0 + 28, sy + 14, numT);
            numT.setTextAlign(Paint.Align.LEFT);
            sy = drawWrapped(canvas, st[1], U.text(11.3f, 0xFFBCCBC4, U.SANS),
                    rx0 + 48, sy + 13, rw - 18 - 48, 17) + 9;
        }

        float noteY = 651 - 64;
        canvas.drawLine(rx0 + 18, noteY, rx0 + rw - 18, noteY, U.stroke(0x0EFFFFFF, 1f));
        drawWrapped(canvas, "全程不执行 wm size / wm density；触摸失灵风险极低。只做受信任虚拟屏满屏投送，主屏参数零改动。",
                U.text(10.5f, U.DIM2, U.SANS), rx0 + 18, noteY + 18, rw - 36, 16);

        if (exitConfirmVisible) drawExitConfirm(canvas);
        else if (remoteFocusVisible) drawRemoteFocus(canvas);
        canvas.restore();
    }

    private void drawResOption(Canvas c, RectF r, String title, String sub, String tag,
                               boolean selected, boolean recommended) {
        if (selected) {
            Paint p = U.fill(U.CARD);
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, 0x294ADEA8, 0xFF141D1A, Shader.TileMode.CLAMP));
            U.rr(c, r.left, r.top, r.width(), r.height(), 14, p);
            U.rr(c, r.left, r.top, r.width(), r.height(), 14, U.stroke(0x994ADEA8, 1.5f));
        } else {
            U.rr(c, r.left, r.top, r.width(), r.height(), 14, U.fill(U.CARD));
            U.rr(c, r.left, r.top, r.width(), r.height(), 14, U.stroke(U.LINE, 1f));
        }
        c.drawText(title, r.left + 12, r.top + 37, U.text(18f, selected ? U.TEXT : 0xFFE3EEE8, U.BOLD));
        c.drawText(sub, r.left + 12, r.top + 56, U.text(10f, selected ? 0xFFB7C4BE : U.DIM2, U.SANS));
        if (tag != null) {
            TextPaint tt = U.text(9f, selected ? U.LIME_INK : U.LIME, U.BOLD);
            float tw = tt.measureText(tag) + 12;
            float tx = r.right - 9 - tw, ty = r.top + 9;
            U.rr(c, tx, ty, tw, 16, 8, U.fill(selected ? U.JADE : 0x294ADEA8));
            tt.setTextAlign(Paint.Align.CENTER);
            c.drawText(tag, tx + tw / 2, ty + 12, tt);
            tt.setTextAlign(Paint.Align.LEFT);
        }
    }

    private void drawFpsOption(Canvas c, RectF r, String label, boolean selected) {
        if (selected) {
            U.rr(c, r.left, r.top, r.width(), r.height(), 13, U.fill(0x334ADEA8));
            U.rr(c, r.left, r.top, r.width(), r.height(), 13, U.stroke(0xCC4ADEA8, 1.6f));
            Paint dot = U.fill(U.JADE);
            c.drawCircle(r.left + 17, r.centerY(), 3.2f, dot);
        } else {
            U.rr(c, r.left, r.top, r.width(), r.height(), 13, U.fill(0x0FFFFFFF));
            U.rr(c, r.left, r.top, r.width(), r.height(), 13, U.stroke(U.LINE, 1f));
        }
        TextPaint tp = U.text(15.5f, selected ? 0xFFB8FFE8 : 0xFFD2DED8, selected ? U.BOLD : U.MED);
        tp.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, r.centerX() + (selected ? 5f : 0f), r.centerY() + 5.5f, tp);
        tp.setTextAlign(Paint.Align.LEFT);
    }

    private void drawRow(Canvas c, float x, float y, float w, float h,
                         String title, String sub, String value) {
        c.drawText(title, x, y + 20, U.text(12f, 0xFFC9D4E0, U.MED));
        c.drawText(sub, x, y + 36, U.text(10f, U.DIM2, U.SANS));
        if (value != null) {
            TextPaint vt = U.text(11f, U.LIME, U.MED);
            vt.setTextAlign(Paint.Align.RIGHT);
            c.drawText(value, x + w, y + 27, vt);
            vt.setTextAlign(Paint.Align.LEFT);
        }
        if (y + h < 640) c.drawLine(x, y + h, x + w, y + h, U.stroke(0x0DFFFFFF, 1f));
    }

    private float drawWrapped(Canvas c, String text, TextPaint p, float x, float baseline,
                              float maxW, float lineH) {
        float y = baseline;
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\n') {
                c.drawText(line.toString(), x, y, p);
                line.setLength(0);
                y += lineH;
                continue;
            }
            line.append(ch);
            if (p.measureText(line.toString()) > maxW) {
                line.setLength(line.length() - 1);
                c.drawText(line.toString(), x, y, p);
                line.setLength(0);
                line.append(ch);
                y += lineH;
            }
        }
        if (line.length() > 0) {
            c.drawText(line.toString(), x, y, p);
        }
        return y;
    }

    // ---------------- 首屏遥控焦点图 ----------------
    /** 白色外环=遥控焦点；青玉高亮仍只表示当前生效值；按下 OK 时短暂加亮。 */
    private void drawRemoteFocus(Canvas c) {
        RectF r;
        float radius;
        switch (remoteFocus) {
            case FOCUS_START: r = rStart; radius = 16f; break;
            case FOCUS_EXT_START: r = rExtStart; radius = 16f; break;
            case FOCUS_RES0: r = rRes0; radius = 14f; break;
            case FOCUS_RES1: r = rRes1; radius = 14f; break;
            case FOCUS_RES2: r = rRes2; radius = 14f; break;
            case FOCUS_FPS30: r = rFps30; radius = 13f; break;
            case FOCUS_FPS60: r = rFps60; radius = 13f; break;
            case FOCUS_FPS120: r = rFps120; radius = 13f; break;
            case FOCUS_AWAKE: r = rAwake; radius = 12f; break;
            case FOCUS_ROTATE: r = rRotate; radius = 16f; break;
            default: return;
        }
        if (r == null || r.isEmpty()) return;
        float e = okHeld ? 3f : 5f;
        Paint glow = U.stroke(okHeld ? 0x994ADEA8 : 0x554ADEA8, okHeld ? 10f : 8f);
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, radius + e, glow);
        if (okHeld) {
            Paint overlay = U.fill(remoteFocus == FOCUS_START ? 0x66FFFFFF : 0x554ADEA8);
            U.rr(c, r.left, r.top, r.width(), r.height(), radius, overlay);
        }
        Paint ring = U.stroke(okHeld ? 0xFFFFFFFF : 0xFFEAFFF6, okHeld ? 3.5f : 3f);
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, radius + e, ring);
    }

    /** 首页 Back 二次确认：全屏压暗 + 居中模态卡；默认高亮“是，彻底关闭”，Back/否取消。 */
    private void drawExitConfirm(Canvas c) {
        c.drawRect(0, 0, 1080, 675, U.fill(0xC80A0F0E));
        U.card(c, 270, 205, 540, 270, 24, 0xFF172620, 0xFF101B17);
        U.rr(c, 270, 205, 540, 270, 24, U.stroke(0x667A6260, 1.5f));
        TextPaint title = U.text(24f, U.TEXT, U.BOLD);
        title.setTextAlign(Paint.Align.CENTER);
        c.drawText("彻底关闭应用？", 540, 255, title);
        title.setTextAlign(Paint.Align.LEFT);
        c.drawLine(304, 277, 776, 277, U.stroke(0x22343F38, 1f));
        TextPaint body1 = U.text(16f, 0xFFD6E4DD, U.MED);
        body1.setTextAlign(Paint.Align.CENTER);
        c.drawText("将关闭宿主 App，并结束虚拟屏中所有已打开的应用任务。", 540, 310, body1);
        TextPaint body2 = U.text(14.5f, U.DIM, U.SANS);
        body2.setTextAlign(Paint.Align.CENTER);
        c.drawText("平板主屏上的其他应用不受影响。", 540, 337, body2);
        body2.setTextAlign(Paint.Align.LEFT);

        rExitNo.set(308, 385, 524, 441);
        rExitYes.set(556, 385, 772, 441);
        boolean yes = exitConfirmFocus == EXIT_YES;
        // 未选中按钮保持可辨认，但降低强调；选中项白环 + 对应语义色光晕。
        U.rr(c, rExitNo.left, rExitNo.top, rExitNo.width(), rExitNo.height(), 15, U.fill(yes ? 0xFF172822 : 0xFF204438));
        U.rr(c, rExitNo.left, rExitNo.top, rExitNo.width(), rExitNo.height(), 15, U.stroke(yes ? 0xFF38594D : 0xFF66C7A4, yes ? 1.2f : 1.8f));
        U.rr(c, rExitYes.left, rExitYes.top, rExitYes.width(), rExitYes.height(), 15, U.fill(yes ? 0xFF5A2826 : 0xFF3D2221));
        U.rr(c, rExitYes.left, rExitYes.top, rExitYes.width(), rExitYes.height(), 15, U.stroke(yes ? 0xFFFF8B86 : 0xFF9A504D, yes ? 2f : 1.2f));
        TextPaint btn = U.text(17.5f, yes ? 0xFF8FA69A : 0xFFEAF2EE, U.BOLD);
        btn.setTextAlign(Paint.Align.CENTER);
        c.drawText("否，继续留存", rExitNo.centerX(), rExitNo.centerY() + 6, btn);
        TextPaint yesBtn = U.text(17.5f, 0xFFFFF3F1, U.BOLD);
        yesBtn.setTextAlign(Paint.Align.CENTER);
        c.drawText("是，彻底关闭", rExitYes.centerX(), rExitYes.centerY() + 6, yesBtn);

        RectF r = yes ? rExitYes : rExitNo;
        float e = okHeld ? 3f : 5f;
        int accent = yes ? 0xFFFF7A76 : 0xFF4ADEA8;
        Paint glow = U.stroke((okHeld ? 0x99 : 0x55) << 24 | (accent & 0x00FFFFFF), okHeld ? 10f : 8f);
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 15 + e, glow);
        if (okHeld) {
            Paint overlay = U.fill(0x40FFFFFF);
            U.rr(c, r.left, r.top, r.width(), r.height(), 15, overlay);
        }
        Paint ring = U.stroke(okHeld ? 0xFFFFFFFF : 0xFFEAFFF6, okHeld ? 3.5f : 3f);
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 15 + e, ring);
        btn.setTextAlign(Paint.Align.LEFT);
    }

    void openExitConfirm() {
        exitConfirmVisible = true;
        exitConfirmFocus = EXIT_YES;
        okHeld = false;
        invalidate();
        Log.i(REMOTE_TAG, "exit confirm OPEN default=yes");
    }

    void cancelExitConfirm(String why) {
        if (!exitConfirmVisible) return;
        exitConfirmVisible = false;
        okHeld = false;
        invalidate();
        Log.i(REMOTE_TAG, "exit confirm CANCEL reason=" + why);
    }

    /** 首页 Back（包括 Activity.onBackPressed 兜底）：首次打开确认，再次关闭并继续留存。 */
    public void handleHomeBack() {
        if (exitConfirmVisible) cancelExitConfirm("back");
        else openExitConfirm();
    }

    public boolean isExitConfirmVisible() {
        return exitConfirmVisible;
    }

    static boolean isOkKey(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
    }

    static int directionOf(int code) {
        if (code == KeyEvent.KEYCODE_DPAD_UP) return DIR_UP;
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) return DIR_DOWN;
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) return DIR_LEFT;
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) return DIR_RIGHT;
        return -1;
    }

    private int resReturnFocus() {
        if (lastResFocus >= FOCUS_RES0 && lastResFocus <= FOCUS_RES2) return lastResFocus;
        return FOCUS_RES0 + Math.max(0, Math.min(2, resolutionIdx));
    }

    /** 统一邻居表：返回下一焦点；无邻居返回当前焦点（按键被消费但不移动）。 */
    private int neighbor(int focus, int dir) {
        switch (focus) {
            case FOCUS_EXT_START:
                if (dir == DIR_UP) return FOCUS_AWAKE;
                if (dir == DIR_RIGHT) return FOCUS_START;
                break;
            case FOCUS_START:
                if (dir == DIR_UP) return FOCUS_AWAKE;
                if (dir == DIR_LEFT && externalConnected) return FOCUS_EXT_START;
                if (dir == DIR_RIGHT) return resReturnFocus();
                break;
            case FOCUS_RES0:
                if (dir == DIR_UP) return FOCUS_ROTATE;
                if (dir == DIR_DOWN) return FOCUS_FPS30;
                if (dir == DIR_LEFT) return FOCUS_START;
                if (dir == DIR_RIGHT) return FOCUS_RES1;
                break;
            case FOCUS_RES1:
                if (dir == DIR_UP) return FOCUS_ROTATE;
                if (dir == DIR_DOWN) return FOCUS_FPS60;
                if (dir == DIR_LEFT) return FOCUS_RES0;
                if (dir == DIR_RIGHT) return FOCUS_RES2;
                break;
            case FOCUS_RES2:
                if (dir == DIR_UP) return FOCUS_ROTATE;
                if (dir == DIR_DOWN) return FOCUS_FPS120;
                if (dir == DIR_LEFT) return FOCUS_RES1;
                break;
            case FOCUS_FPS30:
                if (dir == DIR_UP) return FOCUS_RES0;
                if (dir == DIR_DOWN) return FOCUS_AWAKE;
                if (dir == DIR_RIGHT) return FOCUS_FPS60;
                break;
            case FOCUS_FPS60:
                if (dir == DIR_UP) return FOCUS_RES1;
                if (dir == DIR_DOWN) return FOCUS_AWAKE;
                if (dir == DIR_LEFT) return FOCUS_FPS30;
                if (dir == DIR_RIGHT) return FOCUS_FPS120;
                break;
            case FOCUS_FPS120:
                if (dir == DIR_UP) return FOCUS_RES2;
                if (dir == DIR_DOWN) return FOCUS_AWAKE;
                if (dir == DIR_LEFT) return FOCUS_FPS60;
                break;
            case FOCUS_AWAKE:
                if (dir == DIR_UP) return lastFpsFocus;
                if (dir == DIR_DOWN) return FOCUS_START;
                if (dir == DIR_LEFT) return FOCUS_FPS60 == lastFpsFocus ? FOCUS_START : FOCUS_FPS60;
                break;
            case FOCUS_ROTATE:
                if (dir == DIR_DOWN) return resReturnFocus();
                break;
        }
        return focus;
    }

    private void activateRemoteFocus() {
        int f = remoteFocus;
        Log.i(REMOTE_TAG, "OK activate " + FOCUS_NAMES[f]);
        switch (f) {
            case FOCUS_START:
                if (listener != null) listener.onStart();
                break;
            case FOCUS_EXT_START:
                if (listener != null && externalConnected) listener.onExtConsole();
                break;
            case FOCUS_RES0:
            case FOCUS_RES1:
            case FOCUS_RES2:
                if (listener != null) listener.onResolution(f - FOCUS_RES0);
                break;
            case FOCUS_FPS30:
                if (listener != null) listener.onFrameLimit(30);
                break;
            case FOCUS_FPS60:
                if (listener != null) listener.onFrameLimit(60);
                break;
            case FOCUS_FPS120:
                if (listener != null) listener.onFrameLimit(120);
                break;
            case FOCUS_AWAKE:
                if (listener != null) listener.onKeepAwake();
                break;
            case FOCUS_ROTATE:
                if (listener != null) listener.onRotateUi();
                break;
        }
    }

    /** MainActivity.dispatchKeyEvent 在首屏可见时调用；只消费方向与确认，其他键交给系统/后续页面。 */
    public boolean handleRemoteKey(KeyEvent ev) {
        int code = ev.getKeyCode();
        int action = ev.getAction();
        boolean remoteHandled = code == KeyEvent.KEYCODE_BACK || isOkKey(code) || directionOf(code) >= 0;
        if (remoteHandled && !remoteFocusVisible) {
            remoteFocusVisible = true;
            okHeld = false;
            invalidate();
            Log.i(REMOTE_TAG, "input mode=remote focus ring ON");
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (ev.getRepeatCount() == 0) handleHomeBack();
                return true;
            }
            return action == KeyEvent.ACTION_UP;
        }
        if (exitConfirmVisible) {
            if (isOkKey(code)) {
                if (action == KeyEvent.ACTION_DOWN) {
                    if (ev.getRepeatCount() == 0 && !okHeld) {
                        okHeld = true;
                        Log.i(REMOTE_TAG, "exit confirm OK down focus=" + (exitConfirmFocus == EXIT_YES ? "yes" : "no"));
                        invalidate();
                    }
                    return true;
                }
                if (action == KeyEvent.ACTION_UP) {
                    if (okHeld) {
                        okHeld = false;
                        boolean yes = exitConfirmFocus == EXIT_YES;
                        exitConfirmVisible = false;
                        invalidate();
                        if (yes) {
                            Log.i(REMOTE_TAG, "exit confirm YES");
                            if (listener != null) listener.onExitConfirmed();
                        } else {
                            Log.i(REMOTE_TAG, "exit confirm CANCEL reason=no");
                        }
                    }
                    return true;
                }
                return true;
            }
            int dir = directionOf(code);
            if (dir < 0) return false;
            if (action == KeyEvent.ACTION_DOWN) {
                if (!okHeld) {
                    if (dir == DIR_LEFT && exitConfirmFocus != EXIT_NO) {
                        exitConfirmFocus = EXIT_NO;
                        invalidate();
                        Log.i(REMOTE_TAG, "exit confirm focus=no");
                    } else if (dir == DIR_RIGHT && exitConfirmFocus != EXIT_YES) {
                        exitConfirmFocus = EXIT_YES;
                        invalidate();
                        Log.i(REMOTE_TAG, "exit confirm focus=yes");
                    }
                }
                return true;
            }
            return action == KeyEvent.ACTION_UP;
        }
        if (isOkKey(code)) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (ev.getRepeatCount() == 0 && !okHeld) {
                    okHeld = true;
                    Log.i(REMOTE_TAG, "OK down focus=" + FOCUS_NAMES[remoteFocus]);
                    invalidate();
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                if (okHeld) {
                    okHeld = false;
                    invalidate();
                    activateRemoteFocus();
                }
                return true;
            }
            return true;
        }
        int dir = directionOf(code);
        if (dir < 0) return false;
        if (action == KeyEvent.ACTION_DOWN) {
            if (okHeld) return true;
            int old = remoteFocus;
            int next = neighbor(old, dir);
            if (next != old) {
                remoteFocus = next;
                if (next >= FOCUS_RES0 && next <= FOCUS_RES2) lastResFocus = next;
                if (next >= FOCUS_FPS30 && next <= FOCUS_FPS120) lastFpsFocus = next;
                invalidate();
                Log.i(REMOTE_TAG, "move dir=" + dir + " " + FOCUS_NAMES[old] + " -> " + FOCUS_NAMES[next]);
            } else {
                Log.i(REMOTE_TAG, "move dir=" + dir + " stay " + FOCUS_NAMES[old]);
            }
            return true;
        }
        if (action == KeyEvent.ACTION_UP) return true;
        return false;
    }

    /** 回到首屏时清掉可能丢失抬手事件的按下态；默认焦点保留。 */
    public void onHomeShown() {
        okHeld = false;
        exitConfirmVisible = false;
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // 手指是普通触摸输入：隐藏遥控焦点环（不触发按钮），后续遥控按键到来再恢复。
            if (remoteFocusVisible) {
                remoteFocusVisible = false;
                invalidate();
                Log.i(REMOTE_TAG, "input mode=touch focus ring OFF");
            }
            okHeld = false;
            float x = (ev.getX() - offX) / s;
            float y = (ev.getY() - offY) / s;
            if (exitConfirmVisible) {
                // 模态确认框消费全部触摸；只有两个按钮可操作，点框外不穿透到底层控件。
                if (rExitNo.contains(x, y)) {
                    exitConfirmFocus = EXIT_NO;
                    okHeld = false;
                    exitConfirmVisible = false;
                    invalidate();
                    Log.i(REMOTE_TAG, "exit confirm CANCEL reason=touch_no");
                } else if (rExitYes.contains(x, y)) {
                    exitConfirmFocus = EXIT_YES;
                    okHeld = false;
                    exitConfirmVisible = false;
                    invalidate();
                    Log.i(REMOTE_TAG, "exit confirm YES reason=touch_yes");
                    if (listener != null) listener.onExitConfirmed();
                }
                return true;
            }
            int hit = -1;
            if (externalConnected && rExtStart.contains(x, y)) hit = FOCUS_EXT_START;
            else if (rStart.contains(x, y)) hit = FOCUS_START;
            else if (rRes0.contains(x, y)) hit = FOCUS_RES0;
            else if (rRes1.contains(x, y)) hit = FOCUS_RES1;
            else if (rRes2.contains(x, y)) hit = FOCUS_RES2;
            else if (rFps30.contains(x, y)) hit = FOCUS_FPS30;
            else if (rFps60.contains(x, y)) hit = FOCUS_FPS60;
            else if (rFps120.contains(x, y)) hit = FOCUS_FPS120;
            else if (rAwake.contains(x, y)) hit = FOCUS_AWAKE;
            else if (rRotate.contains(x, y)) hit = FOCUS_ROTATE;
            if (hit >= 0) {
                remoteFocus = hit;
                okHeld = false;
                if (hit >= FOCUS_RES0 && hit <= FOCUS_RES2) lastResFocus = hit;
                if (hit >= FOCUS_FPS30 && hit <= FOCUS_FPS120) lastFpsFocus = hit;
                invalidate();
                Log.i(REMOTE_TAG, "touch focus=" + FOCUS_NAMES[hit]);
                if (listener != null) {
                    if (hit == FOCUS_START) listener.onStart();
                    else if (hit == FOCUS_EXT_START) listener.onExtConsole();
                    else if (hit >= FOCUS_RES0 && hit <= FOCUS_RES2) listener.onResolution(hit - FOCUS_RES0);
                    else if (hit == FOCUS_FPS30) listener.onFrameLimit(30);
                    else if (hit == FOCUS_FPS60) listener.onFrameLimit(60);
                    else if (hit == FOCUS_FPS120) listener.onFrameLimit(120);
                    else if (hit == FOCUS_AWAKE) listener.onKeepAwake();
                    else if (hit == FOCUS_ROTATE) listener.onRotateUi();
                }
            }
        }
        return true;
    }
}
