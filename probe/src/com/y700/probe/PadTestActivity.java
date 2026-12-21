package com.y700.probe;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 测试页（启动到虚拟屏）：验证多指触摸、按键、内置键盘/系统输入法。
 * 所有事件写入 logcat tag=Y700Pad。
 */
public class PadTestActivity extends Activity {
    static final String TAG = "Y700Pad";
    EditText edit;
    TouchView touch;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int dpi = getResources().getDisplayMetrics().densityDpi;
        int w = getResources().getDisplayMetrics().widthPixels;
        int h = getResources().getDisplayMetrics().heightPixels;
        Log.i(TAG, "onCreate display=" + getDisplay().getDisplayId() + " " + w + "x" + h + " dpi=" + dpi);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(14, 18, 23));
        int pad = dp(24);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("扩展投送测试页 · display " + getDisplay().getDisplayId() + " · " + w + "×" + h + " @" + dpi + "dpi");
        title.setTextColor(Color.rgb(238, 242, 246));
        title.setTextSize(18);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("下方输入框：点一下后测试内置键盘 / 系统输入法；再下方区域测试多指触摸");
        sub.setTextColor(Color.rgb(139, 151, 166));
        sub.setTextSize(13);
        sub.setPadding(0, dp(6), 0, dp(10));
        root.addView(sub);

        edit = new EditText(this);
        edit.setHint("在此输入文字…");
        edit.setTextColor(Color.rgb(238, 242, 246));
        edit.setHintTextColor(Color.rgb(99, 112, 127));
        edit.setTextSize(18);
        edit.setBackgroundColor(Color.rgb(25, 33, 42));
        edit.setPadding(dp(14), dp(10), dp(14), dp(10));
        edit.setSingleLine(true);
        edit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        edit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b2, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b2, int c) { }
            @Override public void afterTextChanged(Editable s) {
                Log.i(TAG, "text=[" + s.toString() + "] len=" + s.length());
            }
        });
        root.addView(edit, new LinearLayout.LayoutParams(-1, dp(56)));

        touch = new TouchView(this);
        touch.setBackgroundColor(Color.rgb(20, 26, 34));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, 0, 1f);
        tlp.topMargin = dp(12);
        root.addView(touch, tlp);

        setContentView(root);
        VdGuard.attach(this);
        Bridge.connect(getApplicationContext());
    }

    int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        Log.i(TAG, "key act=" + e.getAction() + " code=" + e.getKeyCode() + " meta=" + e.getMetaState()
                + " src=0x" + Integer.toHexString(e.getSource()));
        return super.dispatchKeyEvent(e);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Log.i(TAG, "onResume display=" + getDisplay().getDisplayId());
        VdGuard.check(this);
    }

    @Override
    protected void onDestroy() {
        VdGuard.detach(this);
        super.onDestroy();
    }

    class TouchView extends View {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        String last = "在此区域触摸（支持多指）";
        int count = 0;
        float[] lx, ly;

        TouchView(Context c) {
            super(c);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            int n = ev.getPointerCount();
            StringBuilder sb = new StringBuilder();
            sb.append("evt#").append(++count).append(" act=").append(act)
                    .append(" idx=").append(ev.getActionIndex()).append(" n=").append(n);
            lx = new float[n];
            ly = new float[n];
            for (int i = 0; i < n; i++) {
                lx[i] = ev.getX(i);
                ly[i] = ev.getY(i);
                sb.append(" p").append(i).append("(id=").append(ev.getPointerId(i))
                        .append(" x=").append(String.format("%.1f", lx[i]))
                        .append(" y=").append(String.format("%.1f", ly[i])).append(")");
            }
            long age = SystemClock.uptimeMillis() - ev.getEventTime();
            sb.append(" ageMs=").append(age);
            Log.i(TAG, sb.toString());
            last = "act=" + act + " n=" + n + " age=" + age + "ms";
            invalidate();
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float d = getResources().getDisplayMetrics().density;
            p.setColor(Color.rgb(139, 151, 166));
            p.setTextSize(14 * d);
            canvas.drawText(last, 16 * d, 28 * d, p);
            if (lx != null) {
                for (int i = 0; i < lx.length; i++) {
                    p.setColor(i == 0 ? Color.rgb(201, 244, 63) : Color.rgb(89, 169, 255));
                    canvas.drawCircle(lx[i], ly[i], 26 * d, p);
                    p.setColor(Color.rgb(14, 20, 4));
                    p.setTextSize(13 * d);
                    canvas.drawText(String.valueOf(i), lx[i] - 4 * d, ly[i] + 4 * d, p);
                }
            }
        }
    }
}
