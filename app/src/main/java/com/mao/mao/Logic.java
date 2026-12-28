package com.mao.mao;

/** Gestos, sem Android. Polegar, indicador e médio. */
final class Logic {
    enum Pose { NONE, FIST, PINCH, DRAG, VOL_UP, VOL_DOWN }
    enum Event { NONE, CLICK, DOUBLE, LONG, DRAG, VOL_UP, VOL_DOWN }

    private static float dist(float[] w, int a, int b) {
        float x = w[3 * a] - w[3 * b], y = w[3 * a + 1] - w[3 * b + 1], z = w[3 * a + 2] - w[3 * b + 2];
        return (float) Math.sqrt(x * x + y * y + z * z);
    }

    /** Distância na imagem (só x,y). */
    private static float flat(float[] p, int a, int b) {
        return (float) Math.hypot(p[3 * a] - p[3 * b], p[3 * a + 1] - p[3 * b + 1]);
    }

    /** img: 21 pontos da imagem (x,y,z); w: 21 pontos 3D em metros. */
    static Pose classify(float[] img, float[] w, Pose before) {
        float palm = Math.max(dist(w, 0, 5), 1e-4f);
        float dot = 0;
        for (int n = 0; n < 3; n++) dot += (w[18 + n] - w[15 + n]) * (w[24 + n] - w[18 + n]);
        // pinça: médio + polegar (no punho o médio fica perto do pulso e não conta)
        if (dist(w, 0, 12) > palm * 1.1f
            && dist(w, 4, 12) < palm * (before == Pose.PINCH ? 0.45f : 0.3f)
            // as pontas também precisam estar juntas na imagem (o 3D sozinho dá clique falso)
            && flat(img, 4, 12) < Math.max(flat(img, 0, 5), flat(img, 5, 17))
                * (before == Pose.PINCH ? 0.55f : 0.4f)) return Pose.PINCH;
        // indicador e médio esticados + polegar fechado: arrastar
        float mid = (w[30] - w[27]) * (w[36] - w[30]) + (w[31] - w[28]) * (w[37] - w[31])
            + (w[32] - w[29]) * (w[38] - w[32]);
        float bend = before == Pose.DRAG ? 0.2f : 0.5f;
        if (dot / Math.max(dist(w, 5, 6) * dist(w, 6, 8), 1e-6f) > bend
            && mid / Math.max(dist(w, 9, 10) * dist(w, 10, 12), 1e-6f) > bend
            && dist(w, 4, 5) < palm * (before == Pose.DRAG ? 0.7f : 0.55f)) return Pose.DRAG;
        // indicador esticado: aponta
        if (dot / Math.max(dist(w, 5, 6) * dist(w, 6, 8), 1e-6f) > 0.2f) return Pose.NONE;
        boolean thumb = dist(w, 4, 5) > palm * 0.55f;
        float dx = img[12] - img[6], dy = img[13] - img[7];
        float size = (float) Math.hypot(img[15] - img[0], img[16] - img[1]);
        if (thumb && Math.abs(dy) > Math.abs(dx) * 1.2f && Math.abs(dy) > size * 0.4f)
            return dy < 0 ? Pose.VOL_UP : Pose.VOL_DOWN;
        return Pose.FIST;
    }

    /** Filtro 1€ (Casiez): parado treme pouco, rápido quase sem atraso. */
    private static final class OneEuro {
        private float x, dx;
        private long t = -1;
        private static float alpha(float cut, float dt) { return 1f / (1f + 1f / (6.2832f * cut * dt)); }
        float filter(float v, float minCut, long ms) {
            if (t < 0) { x = v; t = ms; return v; }
            float dt = Math.max(ms - t, 1) / 1000f;
            t = ms;
            dx += alpha(1f, dt) * ((v - x) / dt - dx);
            x += alpha(minCut + 8f * Math.abs(dx), dt) * (v - x);
            return x;
        }
    }
    private OneEuro fx = new OneEuro(), fy = new OneEuro();

    Pose pose = Pose.NONE;
    float x = 0.5f, y = 0.5f, startX, startY;
    private Pose candidate = Pose.NONE;
    private int count;
    private long candAt, since, tapAt = -9999;
    private boolean done;
    private float tapX, tapY;

    void reset() { pose = candidate = Pose.NONE; count = 0; done = false; tapAt = -9999; fx = new OneEuro(); fy = new OneEuro(); }

    /** Cancela clique e arraste do gesto atual (usado pelo zoom). */
    void consume() { done = true; }

    Event update(Pose raw, float nx, float ny, int stability, long ms) {
        float cut = stability == 0 ? 3f : stability == 1 ? 1.5f : stability == 2 ? 0.8f : 0.4f;
        if (raw == pose && (pose == Pose.NONE || pose == Pose.DRAG)) {
            x = fx.filter(nx, cut, ms);
            y = fy.filter(ny, cut, ms);
        }
        if (raw == candidate) count++; else { candidate = raw; count = 1; candAt = ms; }
        if (raw != pose) {
            if (count < 2 || ms - candAt < 60) return Event.NONE;
            Event e = Event.NONE;
            if (pose == Pose.PINCH && !done) {
                if (ms - tapAt < 700 && Math.hypot(x - tapX, y - tapY) < 0.08) {
                    e = Event.DOUBLE; tapAt = -9999; x = tapX; y = tapY;
                } else {
                    e = Event.CLICK; tapAt = ms; tapX = x; tapY = y;
                }
            } else if (pose == Pose.DRAG && Math.hypot(x - startX, y - startY) > 0.03) {
                e = Event.DRAG;
            }
            pose = raw; since = ms; done = false;
            if (raw == Pose.DRAG) { startX = x; startY = y; }
            return e;
        }
        if (pose == Pose.PINCH && !done && ms - since >= 1000) { done = true; return Event.LONG; }
        if ((pose == Pose.VOL_UP || pose == Pose.VOL_DOWN) && ms - since >= 500) {
            since = ms;
            return pose == Pose.VOL_UP ? Event.VOL_UP : Event.VOL_DOWN;
        }
        return Event.NONE;
    }
}
