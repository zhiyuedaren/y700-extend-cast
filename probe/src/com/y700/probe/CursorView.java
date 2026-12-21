package com.y700.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** 触控板模式下的指针光标（仅显示，不接收触摸）。 */
public class CursorView extends View {
    final float d;
    float x = -1, y = -1;

    public CursorView(Context c) {
        super(c);
        d = getResources().getDisplayMetrics().density;
    }

    public void setPos(float x, float y) {
        this.x = x;
        this.y = y;
        invalidate();
    }

    public void clear() {
        x = -1;
        y = -1;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (x < 0 || y < 0) return;
        float r = 12 * d;
        Paint ring = U.stroke(0xFFC9F43F, 2 * d);
        ring.setShadowLayer(3 * d, 0, 0, 0x99000000);
        canvas.drawCircle(x, y, r, ring);
        canvas.drawCircle(x, y, 4 * d, U.fill(0xFFC9F43F));
    }
}
