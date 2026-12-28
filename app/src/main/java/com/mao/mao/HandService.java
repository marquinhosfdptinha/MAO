package com.mao.mao;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.display.DisplayManager;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;
import android.util.Log;
import android.view.Display;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.tasks.components.containers.Landmark;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.core.Delegate;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult;
import java.nio.ByteBuffer;
import java.util.Collections;

public class HandService extends Service {
    private static final float[] BOXES = {0.6f, 0.45f, 0.35f, 0.25f};
    private int W = 640, H = 480, camFps = 30;
    private Range<Integer> range;
    private byte[] yd, ud, vd;
    private long convSum, inferSum;
    private final Logic[] hands = {new Logic(), new Logic()};
    private final float[][] wrist = new float[2][2];
    private final long[] seen = new long[2];
    private int[] pixels;
    private HandlerThread thread;
    private Handler handler;
    private CameraDevice camera;
    private ImageReader reader;
    private HandLandmarker detector;
    private Bitmap frame;
    private SharedPreferences prefs;
    private int sensor = 270, two = -1, frames, lastTurn = -1;
    private boolean gpu = true, opening;
    private long fpsAt, lastMs, zoomAt;
    private double span;
    private String fps = "";

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) close(); else open();
        }
    };

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("mao", MODE_PRIVATE);
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("mao", "MAO", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, new Notification.Builder(this, "mao").setContentTitle("MAO: câmera ligada")
            .setSmallIcon(android.R.drawable.ic_menu_camera).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
        thread = new HandlerThread("mao");
        thread.start();
        handler = new Handler(thread.getLooper());
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screen, filter, null, handler);
        handler.post(this::open);
    }

    @Override public void onDestroy() {
        unregisterReceiver(screen);
        handler.post(() -> {
            close();
            if (detector != null) detector.close();
            detector = null;
        });
        thread.quitSafely();
        super.onDestroy();
    }

    private void open() {
        if (camera != null || opening) return;
        CameraManager manager = getSystemService(CameraManager.class);
        try {
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics c = manager.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_FRONT) continue;
                sensor = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
                // menor tamanho 4:3 a partir de 320: o modelo reduz a imagem mesmo
                W = 640; H = 480;
                for (Size s : c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                        .getOutputSizes(ImageFormat.YUV_420_888)) {
                    if (s.getWidth() >= 320 && s.getWidth() < W && s.getWidth() * 3 == s.getHeight() * 4) {
                        W = s.getWidth(); H = s.getHeight();
                    }
                }
                pixels = new int[W * H];
                frame = null;
                range = null;
                for (Range<Integer> r : c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)) {
                    int up = r.getUpper();
                    if (up > 60) continue;
                    if (range == null || up > range.getUpper()
                        || (up == range.getUpper() && r.getLower() > range.getLower())) range = r;
                }
                camFps = range == null ? 30 : range.getUpper();
                reader = ImageReader.newInstance(W, H, ImageFormat.YUV_420_888, 2);
                reader.setOnImageAvailableListener(this::onImage, handler);
                opening = true;
                manager.openCamera(id, new CameraDevice.StateCallback() {
                    @Override public void onOpened(CameraDevice d) { opening = false; camera = d; capture(d); }
                    @Override public void onDisconnected(CameraDevice d) { opening = false; d.close(); stopSelf(); }
                    @Override public void onError(CameraDevice d, int e) { opening = false; d.close(); stopSelf(); }
                }, handler);
                return;
            }
        } catch (CameraAccessException | SecurityException e) {
            Log.w("mao", "camera", e);
        }
        stopSelf();
    }

    @SuppressWarnings("deprecation")
    private void capture(CameraDevice d) {
        try {
            CaptureRequest.Builder b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(reader.getSurface());
            if (range != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range);
            d.createCaptureSession(Collections.singletonList(reader.getSurface()),
                new CameraCaptureSession.StateCallback() {
                    @Override public void onConfigured(CameraCaptureSession s) {
                        try {
                            if (camera == d) s.setRepeatingRequest(b.build(), null, handler);
                        } catch (CameraAccessException e) { stopSelf(); }
                    }
                    @Override public void onConfigureFailed(CameraCaptureSession s) { stopSelf(); }
                }, handler);
        } catch (CameraAccessException e) { stopSelf(); }
    }

    private void close() {
        if (camera != null) camera.close();
        camera = null;
        if (reader != null) reader.close();
        reader = null;
        hands[0].reset();
        hands[1].reset();
        if (CursorService.instance != null) CursorService.instance.hide();
    }

    private void createDetector(int count) {
        if (detector != null) detector.close();
        detector = null;
        two = count;
        try {
            detector = build(gpu ? Delegate.GPU : Delegate.CPU);
        } catch (RuntimeException e) {
            gpu = false;
            detector = build(Delegate.CPU);
        }
    }

    private HandLandmarker build(Delegate delegate) {
        return HandLandmarker.createFromOptions(this, HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task")
                .setDelegate(delegate).build())
            .setRunningMode(RunningMode.VIDEO)
            .setNumHands(two == 1 ? 2 : 1)
            .build());
    }

    /** YUV para bitmap já girado e espelhado. */
    private void convert(Image image) {
        Display display = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        // câmera frontal: soma a rotação da tela (com menos, a paisagem fica invertida)
        int turn = (sensor + display.getRotation() * 90) % 360;
        if (turn != lastTurn) {
            lastTurn = turn;
            hands[0].reset();
            hands[1].reset();
            seen[0] = seen[1] = 0;
        }
        int base = W - 1, sx = -1, sy = W;
        if (turn == 90) { base = 0; sx = H; sy = 1; }
        else if (turn == 180) { base = (H - 1) * W; sx = 1; sy = -W; }
        else if (turn == 270) { base = W * H - 1; sx = -H; sy = -1; }
        Image.Plane[] p = image.getPlanes();
        ByteBuffer yb = p[0].getBuffer(), ub = p[1].getBuffer(), vb = p[2].getBuffer();
        int yRow = p[0].getRowStride(), uvRow = p[1].getRowStride(), uvStep = p[1].getPixelStride();
        int ny = yb.remaining(), nu = ub.remaining(), nv = vb.remaining();
        if (yd == null || yd.length < ny) yd = new byte[ny];
        if (ud == null || ud.length < nu) ud = new byte[nu];
        if (vd == null || vd.length < nv) vd = new byte[nv];
        yb.get(yd, 0, ny); ub.get(ud, 0, nu); vb.get(vd, 0, nv); // cópia em bloco
        for (int row = 0; row < H; row++) {
            int src = row * yRow, c = (row >> 1) * uvRow, dst = base + row * sy;
            for (int col = 0; col < W; col += 2, c += uvStep) {
                int u = (ud[c] & 255) - 128, v = (vd[c] & 255) - 128;
                int dr = (1436 * v) >> 10, dg = (352 * u + 731 * v) >> 10, db = (1815 * u) >> 10;
                for (int k = 0; k < 2; k++, dst += sx) {
                    int l = yd[src++] & 255;
                    int r = l + dr, g = l - dg, b = l + db;
                    r = r < 0 ? 0 : r > 255 ? 255 : r;
                    g = g < 0 ? 0 : g > 255 ? 255 : g;
                    b = b < 0 ? 0 : b > 255 ? 255 : b;
                    pixels[dst] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }
        }
        int width = turn % 180 == 0 ? W : H, height = turn % 180 == 0 ? H : W;
        if (frame == null || frame.getWidth() != width) {
            frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        }
        frame.setPixels(pixels, 0, width, 0, 0, width, height);
    }

    private void onImage(ImageReader source) {
        try (Image image = source.acquireLatestImage()) {
            if (image == null || CursorService.instance == null) return;
            int count = prefs.getInt("two", 0);
            if (detector == null || count != two) createDetector(count);
            long t = SystemClock.uptimeMillis();
            convert(image);
            convSum += SystemClock.uptimeMillis() - t;
        }
        long ms = Math.max(SystemClock.uptimeMillis(), lastMs + 1);
        lastMs = ms;
        HandLandmarkerResult result;
        try {
            result = detector.detectForVideo(new BitmapImageBuilder(frame).build(), ms);
        } catch (RuntimeException e) {
            Log.w("mao", "detector", e);
            gpu = false;
            two = -1;
            return;
        }
        frames++;
        inferSum += SystemClock.uptimeMillis() - ms;
        if (ms - fpsAt >= 1000) {
            fps = "FPS " + frames + " cam " + camFps + " conv " + convSum / frames + "ms mao "
                + inferSum / frames + "ms " + (gpu ? "GPU" : "CPU");
            frames = 0; convSum = 0; inferSum = 0; fpsAt = ms;
        }
        process(result, ms);
    }

    private void process(HandLandmarkerResult result, long ms) {
        CursorService cursor = CursorService.instance;
        if (cursor == null) return;
        int n = Math.min(result.landmarks().size(), 2);
        float ratio = frame.getHeight() / (float) frame.getWidth();
        int point = MainActivity.POINTS[prefs.getInt("point2", 8)];
        boolean[] used = new boolean[2];
        float[][] at = new float[2][2];
        for (int h = 0; h < n; h++) {
            float[] img = new float[63], w = new float[63];
            for (int j = 0; j < 21; j++) {
                NormalizedLandmark a = result.landmarks().get(h).get(j);
                Landmark b = result.worldLandmarks().get(h).get(j);
                img[3 * j] = a.x(); img[3 * j + 1] = a.y() * ratio; img[3 * j + 2] = a.z();
                w[3 * j] = b.x(); w[3 * j + 1] = b.y(); w[3 * j + 2] = b.z();
            }
            // cada mão fica na vaga cujo pulso estava mais perto
            double d0 = seen[0] == 0 ? 0.5 : Math.hypot(img[0] - wrist[0][0], img[1] - wrist[0][1]);
            double d1 = seen[1] == 0 ? 0.6 : Math.hypot(img[0] - wrist[1][0], img[1] - wrist[1][1]);
            int s = d1 < d0 ? 1 : 0;
            if (used[s]) s = 1 - s;
            used[s] = true;
            wrist[s][0] = img[0]; wrist[s][1] = img[1]; seen[s] = ms;
            at[s][0] = img[3 * point]; at[s][1] = img[3 * point + 1];
            // área útil da câmera: menor = menos movimento do braço
            float box = BOXES[prefs.getInt("sens", 1)] * Math.min(1f, ratio);
            float bw = box * (ratio > 1 ? 1f : 1.25f), bh = box * (ratio > 1 ? 1.25f : 1f);
            float nx = Math.max(0, Math.min(1, (at[s][0] - 0.5f) / bw + 0.5f));
            float ny = Math.max(0, Math.min(1, (at[s][1] - 0.55f * ratio) / bh + 0.5f));
            float[] area = {bw, bh, 0.55f * ratio}; // mesma área do cursor, pra ancorar a palma
            Logic logic = hands[s];
            Logic.Event e = logic.update(Logic.classify(img, w, logic.pose), nx, ny,
                prefs.getInt("stability", 1), ms);
            cursor.act(e, logic.startX, logic.startY, logic.x, logic.y);
            if (s == 0 || n == 1) {
                cursor.show(logic.x, logic.y, logic.pose, fps, img, point,
                    prefs.getInt("view", 1), prefs.getInt("clear", 0), area);
            }
        }
        for (int s = 0; s < 2; s++) {
            if (seen[s] != 0 && ms - seen[s] > 250) { hands[s].reset(); seen[s] = 0; }
        }
        if (n == 0 && seen[0] == 0 && seen[1] == 0) cursor.hide();
        zoom(cursor, used[0] && used[1], at, ms);
    }

    private void zoom(CursorService cursor, boolean both, float[][] at, long ms) {
        if (!both || hands[0].pose != Logic.Pose.PINCH || hands[1].pose != Logic.Pose.PINCH) { span = 0; return; }
        hands[0].consume();
        hands[1].consume();
        double now = Math.max(Math.hypot(at[0][0] - at[1][0], at[0][1] - at[1][1]), 0.01);
        if (span == 0) { span = now; return; }
        if (ms - zoomAt < 400 || (now < span * 1.3 && now > span * 0.77)) return;
        cursor.zoom(now > span);
        span = now;
        zoomAt = ms;
    }
}
