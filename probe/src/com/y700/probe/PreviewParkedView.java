package com.y700.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.text.TextPaint;
import android.view.View;

/** “仅电视”开启时的平板预览占位：不产生/不消费任何视频帧，只说明电视继续输出以及如何恢复。 */
public class PreviewParkedView extends View {
    static final float DW = 1600f, DH = 1002f;

    public PreviewParkedView(Context c) {
        super(c);
        setClickable(false);
        setFocusable(false);
        setWillNotDraw(false);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float s = Math.min(w / DW, h / DH);
        float ox = (w - DW * s) / 2f, oy = (h - DH * s) / 2f;
        canvas.save();
        canvas.translate(ox, oy);
        canvas.scale(s, s);

        Paint bg = U.fill(0xFFFFFFFF);
        bg.setShader(new LinearGradient(0, 0, 0, DH, new int[]{0xFF0C1714, 0xFF080E0D}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, DW, DH, bg);
        Paint glow = U.fill(0xFFFFFFFF);
        glow.setShader(new RadialGradient(800, 350, 430, new int[]{0x244ADEA8, 0x0A2FC98F, 0x004ADEA8},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, DW, 900, glow);

        // 16:9 电视轮廓 + 底座，延续石墨墨绿视觉
        final float cx = 800f, cy = 338f;
        U.rr(canvas, cx - 116f, cy - 72f, 232f, 132f, 24f, U.fill(0x1F4ADEA8));
        U.rr(canvas, cx - 116f, cy - 72f, 232f, 132f, 24f, U.stroke(0x994ADEA8, 3f));
        U.iconMonitor(canvas, cx, cy, 86f, 0xFFB8FFE8);
        canvas.drawLine(cx - 46f, cy + 72f, cx + 46f, cy + 72f, U.stroke(0x994ADEA8, 4f));
        // 信号亮点：表示 HDMI 输出仍在工作
        canvas.drawCircle(cx + 86f, cy - 49f, 6f, U.fill(U.JADE));
        canvas.drawCircle(cx + 86f, cy - 49f, 12f, U.stroke(0x554ADEA8, 2f));

        TextPaint title = U.text(46f, 0xFFF3F7F4, U.BOLD);
        title.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("仅电视输出中", cx, 506f, title);

        TextPaint sub = U.text(25f, 0xFFC9D9D2, U.MED);
        sub.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("平板预览已暂停，正在为你节省一份 GPU 渲染开销", cx, 558f, sub);

        TextPaint note = U.text(21f, 0xFF93A89F, U.SANS);
        note.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("HDMI 仍在正常投送，虚拟屏、播放、声音和遥控器都不受影响", cx, 602f, note);

        String hint = "想恢复看平板？点一下底栏的「仅电视」开关即可";
        TextPaint hintT = U.text(22f, 0xFFB8FFE8, U.MED);
        float tw = hintT.measureText(hint);
        float pw = tw + 72f, ph = 54f, px = cx - pw / 2f, py = 640f;
        U.rr(canvas, px, py, pw, ph, 27f, U.fill(0x1F4ADEA8));
        U.rr(canvas, px, py, pw, ph, 27f, U.stroke(0x664ADEA8, 1.4f));
        hintT.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(hint, cx, py + 35f, hintT);

        Paint line = U.fill(0x1F4ADEA8);
        canvas.drawRect(cx - 32f, 746f, cx + 32f, 749f, line);
        TextPaint small = U.text(18f, U.DIM2, U.SANS);
        small.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("切换仅电视 · 仅外接 HDMI 可用时生效 · 拔线自动恢复预览", cx, 783f, small);
        canvas.restore();
    }
}
