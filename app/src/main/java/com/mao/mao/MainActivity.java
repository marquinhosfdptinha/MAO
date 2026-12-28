package com.mao.mao;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.function.Supplier;

public class MainActivity extends Activity {
    static final int[] POINTS = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 13, 17};
    private static final String[] NAMES = {"pulso", "polegar base", "polegar junta 1", "polegar junta 2",
        "polegar ponta", "indicador base", "indicador junta 1", "indicador junta 2", "indicador ponta",
        "base do médio", "base do anelar", "base do mínimo"};
    private LinearLayout page;
    private SharedPreferences prefs;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("mao", MODE_PRIVATE);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(40, 80, 40, 80);
        TextView title = new TextView(this);
        title.setText("MAO v5");
        title.setTextSize(28);
        page.addView(title);
        button(() -> "1. Ativar acessibilidade",
            () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        button(() -> "2. Ligar câmera", this::start);
        button(() -> "Desligar câmera", () -> stopService(new Intent(this, HandService.class)));
        button(() -> "Cursor: " + NAMES[prefs.getInt("point2", 8)], () -> {
            int next = (prefs.getInt("point2", 8) + 1) % POINTS.length;
            prefs.edit().putInt("point2", next).apply();
        });
        cycle("Estabilidade", "stability", 4, 1);
        cycle("Sensibilidade (maior = menos movimento)", "sens", 4, 1);
        cycle("Mão (0 = nada, 1 = linhas, 2 = 3D)", "view", 3, 1);
        cycle("Transparência (x25%)", "clear", 4, 0);
        cycle("Zoom 2 mãos (1 = sim, mais pesado)", "two", 2, 0);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
    }

    private void cycle(String label, String key, int size, int start) {
        button(() -> label + ": " + prefs.getInt(key, start),
            () -> prefs.edit().putInt(key, (prefs.getInt(key, start) + 1) % size).apply());
    }

    private void button(Supplier<String> label, Runnable action) {
        Button b = new Button(this);
        b.setText(label.get());
        b.setOnClickListener(v -> { action.run(); b.setText(label.get()); });
        page.addView(b);
    }

    private void start() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.CAMERA,
                "android.permission.POST_NOTIFICATIONS"}, 1);
        } else if (CursorService.instance == null) {
            Toast.makeText(this, "Ative a acessibilidade primeiro", Toast.LENGTH_LONG).show();
        } else {
            startForegroundService(new Intent(this, HandService.class));
        }
    }
}
