package com.mao.mao;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

public class CursorService extends AccessibilityService {
    static volatile CursorService instance;
    private WindowManager windows;
    private Pointer pointer;
    private Hand hand;
    private WindowManager.LayoutParams handParams;

    @Override protected void onServiceConnected() {
        windows = getSystemService(WindowManager.class);
        hand = new Hand(this);
        pointer = new Pointer(this);
        handParams = params();
        windows.addView(hand, handParams);
        windows.addView(pointer, params());
        instance = this;
        hide();
    }

    private static WindowManager.LayoutParams params() {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
        p.setFitInsetsTypes(0); // tela inteira nas duas rotações, senão o toque sai deslocado
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        return p;
    }

    @Override public void onDestroy() {
        instance = null;
        if (hand != null) { windows.removeView(hand); windows.removeView(pointer); }
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }

    void hide() {
        if (pointer == null) return;
        pointer.post(() -> { pointer.setVisibility(View.INVISIBLE); hand.setVisibility(View.INVISIBLE); });
    }

    void show(float x, float y, Logic.Pose pose, String fps, float[] img, int point, int mode, int clear,
              float[] area) {
        pointer.post(() -> {
            pointer.x = x; pointer.y = y;
            pointer.pinch = pose == Logic.Pose.PINCH;
            pointer.text = "MAO v7  " + fps + "  " + (pose == Logic.Pose.NONE ? "" : pose.name());
            pointer.setVisibility(View.VISIBLE);
            pointer.invalidate();
            hand.setVisibility(mode > 0 ? View.VISIBLE : View.INVISIBLE);
            if (mode == 0) return;
            hand.mode = mode;
            float alpha = 1f - clear * 0.25f;
            if (handParams.alpha != alpha) { handParams.alpha = alpha; windows.updateViewLayout(hand, handParams); }
            hand.set(img, point, x, y, area, pose);
        });
    }

    void act(Logic.Event e, float sx, float sy, float x, float y) {
        if (e == Logic.Event.NONE || pointer == null) return;
        pointer.post(() -> {
            float w = pointer.getWidth() - 1, h = pointer.getHeight() - 1;
            if (e == Logic.Event.CLICK || e == Logic.Event.DOUBLE) {
                pointer.clickUntil = SystemClock.uptimeMillis() + 180;
                pointer.invalidate();
            }
            switch (e) {
                case CLICK: send(stroke(x * w, y * h, x * w, y * h, 0, 60)); break;
                case DOUBLE: send(stroke(x * w, y * h, x * w, y * h, 0, 50),
                    stroke(x * w, y * h, x * w, y * h, 150, 50)); break;
                case LONG: send(stroke(x * w, y * h, x * w, y * h, 0, 700)); break;
                case DRAG: send(stroke(sx * w, sy * h, x * w, y * h, 0, 300)); break;
                case VOL_UP: volume(AudioManager.ADJUST_RAISE); break;
                case VOL_DOWN: volume(AudioManager.ADJUST_LOWER); break;
                default: break;
            }
        });
    }

    void zoom(boolean in) {
        pointer.post(() -> {
            float cx = pointer.getWidth() / 2f, cy = pointer.getHeight() / 2f;
            float a = in ? 80 : 300, b = in ? 300 : 80;
            send(stroke(cx - a, cy, cx - b, cy, 0, 250), stroke(cx + a, cy, cx + b, cy, 0, 250));
        });
    }

    private void volume(int direction) {
        getSystemService(AudioManager.class).adjustStreamVolume(AudioManager.STREAM_MUSIC, direction,
            AudioManager.FLAG_SHOW_UI);
    }

    private static GestureDescription.StrokeDescription stroke(float x1, float y1, float x2, float y2,
                                                               long delay, long time) {
        Path p = new Path();
        p.moveTo(Math.max(0, x1), Math.max(0, y1));
        p.lineTo(Math.max(0, x2), Math.max(0, y2));
        return new GestureDescription.StrokeDescription(p, delay, time);
    }

    private void send(GestureDescription.StrokeDescription... strokes) {
        GestureDescription.Builder b = new GestureDescription.Builder();
        for (GestureDescription.StrokeDescription s : strokes) b.addStroke(s);
        dispatchGesture(b.build(), null, null);
    }

    private static final class Pointer extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float x, y;
        String text = "";
        boolean pinch;
        long clickUntil;
        private float gap = 14f;

        Pointer(Context c) { super(c); }

        /** Mira: 4 traços em +, centro vazio. No clique eles se juntam e viram bola. */
        @Override protected void onDraw(Canvas c) {
            float px = x * getWidth(), py = y * getHeight();
            boolean closed = pinch || SystemClock.uptimeMillis() < clickUntil;
            float target = closed ? 0f : 14f;
            gap += (target - gap) * 0.5f;
            if (Math.abs(target - gap) < 0.5f) gap = target;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(Color.BLACK); // contorno, pra aparecer em fundo claro
            paint.setStrokeWidth(10);
            cross(c, px, py);
            if (closed) c.drawCircle(px, py, 13, paint);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(5);
            cross(c, px, py);
            if (closed) c.drawCircle(px, py, 10, paint);
            paint.setTextSize(34);
            paint.setColor(Color.GREEN);
            c.drawText(text, 20, 90, paint);
            if (gap != target || (closed && !pinch)) postInvalidateOnAnimation();
        }

        private void cross(Canvas c, float px, float py) {
            float end = gap + 18;
            c.drawLine(px - end, py, px - gap, py, paint);
            c.drawLine(px + gap, py, px + end, py, paint);
            c.drawLine(px, py - end, px, py - gap, paint);
            c.drawLine(px, py + gap, px, py + end, paint);
        }
    }

    /** Mão 3D: tubos no polegar, indicador, médio e palma. */
    private static final class Hand extends View {
        private static final int SIDES = 6;
        private static final int[] BONES = {0,1, 1,2, 2,3, 3,4, 5,6, 6,7, 7,8, 9,10, 10,11, 11,12, 0,5, 0,9, 0,13, 0,17, 5,9, 9,13, 13,17};
        private final float[] verts = new float[BONES.length / 2 * SIDES * 12];
        private final int[] colors = new int[verts.length];
        private final Paint paint = new Paint();
        private float[] p;
        int mode = 1;
        // palma em triângulo, polegar saindo do pulso, indicador saindo do topo
        private static final int[] LINES = {0,5, 5,17, 17,0, 0,1, 1,2, 2,3, 3,4, 5,6, 6,7, 7,8, 9,10, 10,11, 11,12};
        private final float[] line = new float[LINES.length * 2];
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int point, n;
        private float[] area;
        private Logic.Pose pose;
        private final float[] pos = new float[63];
        private float x, y;

        Hand(Context c) { super(c); }

        void set(float[] points, int chosen, float cx, float cy, float[] box, Logic.Pose now) {
            if (p == null) p = points.clone();
            else for (int i = 0; i < p.length; i++) { // suaviza o tremor das linhas
                float d = points[i] - p[i];
                p[i] += d * Math.min(1f, 0.4f + Math.abs(d) * 20f);
            }
            point = chosen; x = cx; y = cy; area = box; pose = now;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            if (p == null) return;
            float scale = Math.min(getWidth(), getHeight()) * 1.1f;
            // palma ancorada na própria posição (ponto 5): mexer o indicador não arrasta o desenho
            float ax = ((p[15] - 0.5f) / area[0] + 0.5f) * getWidth();
            float ay = ((p[16] - area[2]) / area[1] + 0.5f) * getHeight();
            for (int j = 0; j < 21; j++) {
                pos[3 * j] = ax + (p[3 * j] - p[15]) * scale;
                pos[3 * j + 1] = ay + (p[3 * j + 1] - p[16]) * scale;
            }
            // só o indicador estica até a mira
            if (point == 8 && (pose == Logic.Pose.NONE || pose == Logic.Pose.DRAG || pose == Logic.Pose.PINCH)) {
                float dx = x * getWidth() - pos[24], dy = y * getHeight() - pos[25];
                for (int j = 6; j <= 8; j++) {
                    pos[3 * j] += dx * (j - 5) / 3f;
                    pos[3 * j + 1] += dy * (j - 5) / 3f;
                }
            }
            float palm = (float) Math.hypot(p[27] - p[0], p[28] - p[1]) * scale;
            if (mode == 1) {
                for (int i = 0; i < LINES.length; i++) {
                    line[2 * i] = pos[3 * LINES[i]];
                    line[2 * i + 1] = pos[3 * LINES[i] + 1];
                }
                stroke.setColor(0xFF00FF66);
                stroke.setStrokeWidth(5);
                stroke.setStrokeCap(Paint.Cap.ROUND);
                c.drawLines(line, stroke);
                return;
            }
            n = 0;
            // do fim para o começo: palma primeiro, indicador e polegar por cima
            for (int i = BONES.length - 2; i >= 0; i -= 2) {
                int a = 3 * BONES[i], b = 3 * BONES[i + 1];
                float x1 = pos[a], y1 = pos[a + 1], bx = pos[b], by = pos[b + 1];
                float len = Math.max((float) Math.hypot(bx - x1, by - y1), 1);
                float ex = -(by - y1) / len * palm * 0.12f, ey = (bx - x1) / len * palm * 0.12f;
                for (int s = 0; s < SIDES / 2; s++) {
                    // metade da frente do tubo, com luz por faixa
                    float c0 = (float) Math.cos(Math.PI * s / 3), c1 = (float) Math.cos(Math.PI * (s + 1) / 3);
                    float light = s == 1 ? 1f : s == 0 ? 0.8f : 0.55f;
                    int color = Color.rgb((int) (224 * light), (int) (172 * light), (int) (140 * light));
                    tri(x1 + ex * c0, y1 + ey * c0, bx + ex * c0, by + ey * c0, bx + ex * c1, by + ey * c1, color);
                    tri(x1 + ex * c0, y1 + ey * c0, bx + ex * c1, by + ey * c1, x1 + ex * c1, y1 + ey * c1, color);
                }
            }
            c.drawVertices(Canvas.VertexMode.TRIANGLES, n, verts, 0, null, 0, colors, 0, null, 0, 0, paint);
        }

        private void tri(float ax, float ay, float bx, float by, float cx, float cy, int color) {
            colors[n / 2] = colors[n / 2 + 1] = colors[n / 2 + 2] = color;
            verts[n++] = ax; verts[n++] = ay; verts[n++] = bx; verts[n++] = by; verts[n++] = cx; verts[n++] = cy;
        }
    }
}
