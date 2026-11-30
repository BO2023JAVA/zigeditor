package org.libsdl.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/**
 * 原生界面 APK 的 Java 壳：没有 SDL / EGL / SurfaceView。
 *
 * 流程：Activity 直接挂一个自定义 View；View.onDraw 调 Zig 导出的 nativeFrame
 * 取一帧绘制指令（矩形 / 圆角矩形 / 文字 / 按钮），在本进程的 Canvas 上画出来。
 * 触摸由 Java 做命中测试，再把被点中的按钮序号交给 Zig（nativeSetClick），
 * 下一帧 ui.button() 就会返回 true。
 *
 * 类名与 Zig 里的 JNI 符号一一对应，改名时两边必须同步。
 */
public class ViewActivity extends Activity {

    static {
        System.loadLibrary("microzig");
    }

    /** 记下屏幕像素尺寸与密度（后续 nativeFrame 都用这套单位）。 */
    private static native void nativeStart(int widthPx, int heightPx, float density);
    /** 生成一帧绘制指令写入 out，返回写入的字节数。 */
    private static native int nativeFrame(int widthPx, int heightPx, byte[] out);
    /** 本次点击命中的按钮序号；-1 表示没有点中按钮。 */
    private static native void nativeSetClick(int index);

    private FrameView view;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        view = new FrameView(this);
        setContentView(view);
    }

    private static final class FrameView extends View {
        private static final int OP_RECT = 1;
        private static final int OP_ROUND = 2;
        private static final int OP_TEXT = 3;
        private static final int OP_BUTTON = 4;

        private final byte[] buf = new byte[64 * 1024];
        private final ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ArrayList<float[]> hits = new ArrayList<>();
        private final RectF rect = new RectF();

        private float density = 1f;
        private boolean started;
        private int pressed = -1;

        FrameView(Context c) {
            super(c);
            setBackgroundColor(0xFFFEF7FF);
            text.setTypeface(Typeface.DEFAULT);
            text.setSubpixelText(true);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            density = getResources().getDisplayMetrics().density;
            if (density <= 0f) density = 1f;
            nativeStart(w, h, density);
            started = true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (!started) return;
            hits.clear();
            int n = nativeFrame(getWidth(), getHeight(), buf);
            if (n <= 0 || n > buf.length) return;

            bb.clear();
            bb.limit(n);
            while (bb.remaining() >= 4) {
                int op = bb.getInt();
                if (op == OP_RECT) {
                    float x = bb.getInt(), y = bb.getInt();
                    float w = bb.getInt(), h = bb.getInt();
                    fill.setColor(bb.getInt());
                    canvas.drawRect(x, y, x + w, y + h, fill);
                } else if (op == OP_ROUND) {
                    float x = bb.getInt(), y = bb.getInt();
                    float w = bb.getInt(), h = bb.getInt();
                    float r = bb.getInt();
                    fill.setColor(bb.getInt());
                    rect.set(x, y, x + w, y + h);
                    canvas.drawRoundRect(rect, r, r, fill);
                } else if (op == OP_TEXT) {
                    float x = bb.getInt(), y = bb.getInt(), w = bb.getInt();
                    int align = bb.getInt();
                    float size = bb.getInt();
                    text.setColor(bb.getInt());
                    String s = readText();
                    if (s == null) break;
                    text.setTextSize(size);
                    text.setTextAlign(align == 1 ? Paint.Align.CENTER
                            : (align == 2 ? Paint.Align.RIGHT : Paint.Align.LEFT));
                    float tx = align == 1 ? x + w / 2f : (align == 2 ? x + w : x);
                    canvas.drawText(s, tx, y - text.ascent(), text);
                } else if (op == OP_BUTTON) {
                    float x = bb.getInt(), y = bb.getInt();
                    float w = bb.getInt(), h = bb.getInt();
                    float size = bb.getInt();
                    int fillColor = bb.getInt();
                    int textColor = bb.getInt();
                    String s = readText();
                    if (s == null) break;
                    text.setTextSize(size);
                    float tw = text.measureText(s);
                    float bw = w > 0 ? w : tw + 48 * density;
                    float bx = w > 0 ? x : (getWidth() - bw) / 2f;
                    rect.set(bx, y, bx + bw, y + h);
                    fill.setColor(fillColor);
                    canvas.drawRoundRect(rect, h / 2f, h / 2f, fill);
                    text.setColor(textColor);
                    text.setTextAlign(Paint.Align.CENTER);
                    float baseline = y + (h - (text.descent() - text.ascent())) / 2f - text.ascent();
                    canvas.drawText(s, bx + bw / 2f, baseline, text);
                    hits.add(new float[]{bx, y, bx + bw, y + h});
                } else {
                    break; // 未知指令：放弃这一帧，避免错位解析
                }
            }

            // 按下反馈：在被按下的按钮上叠一层淡白
            if (pressed >= 0 && pressed < hits.size()) {
                float[] r = hits.get(pressed);
                rect.set(r[0], r[1], r[2], r[3]);
                fill.setColor(0x1FFFFFFF);
                canvas.drawRoundRect(rect, (r[3] - r[1]) / 2f, (r[3] - r[1]) / 2f, fill);
            }
        }

        /** 读 len + UTF-8 文本，并跳过 4 字节对齐填充；数据不足返回 null。 */
        private String readText() {
            if (bb.remaining() < 4) return null;
            int len = bb.getInt();
            if (len < 0 || len > bb.remaining()) return null;
            int p = bb.position();
            String s = new String(buf, p, len, StandardCharsets.UTF_8);
            int pad = (4 - (len & 3)) & 3;
            bb.position(Math.min(bb.limit(), p + len + pad));
            return s;
        }

        /** 命中测试：返回按钮序号，没点中返回 -1。 */
        private int hitTest(float x, float y) {
            for (int i = 0; i < hits.size(); i++) {
                float[] r = hits.get(i);
                if (x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3]) return i;
            }
            return -1;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressed = hitTest(e.getX(), e.getY());
                    if (pressed >= 0) invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (pressed >= 0 && hitTest(e.getX(), e.getY()) != pressed) {
                        pressed = -1;
                        invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_UP: {
                    int idx = pressed >= 0 && hitTest(e.getX(), e.getY()) == pressed ? pressed : -1;
                    pressed = -1;
                    if (idx >= 0) {
                        nativeSetClick(idx);
                        invalidate();
                    } else {
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    pressed = -1;
                    invalidate();
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }
    }
}
