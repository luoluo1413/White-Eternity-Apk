// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 luoluo1413 (https://github.com/luoluo1413/White-Eternity-Apk)
// See NOTICE at the repository root for attribution requirements.

package com.rfvp.launcher;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.io.File;

/**
 * Fullscreen launch screen showing the port attribution & non-commercial notice.
 * Boots directly into {@link RfvpGameActivity} (skipping {@link LauncherActivity}) whenever
 * embedded assets or an external game directory is ready.
 */
public final class SplashActivity extends AppCompatActivity {

    private static final String SETTINGS_NAME = "rfvp_settings";
    private static final String LAST_ROOT_KEY = "last_game_root";
    private static final String LAST_NLS_KEY = "last_game_nls";
    private static final String DEFAULT_NLS = "gbk";

    private static final long SPLASH_DISPLAY_MS = 2200L;
    private static final long SPLASH_MIN_SKIP_MS = 600L;

    private static final String[] KNOWN_GAME_DIRS = new String[] {
            "/sdcard/0StarWhite",
            "/sdcard/StarWhite",
            "/sdcard/Download/StarWhite",
            "/sdcard/Games/StarWhite"
    };

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private long createdAtMs = 0L;
    private volatile boolean launched = false;
    private volatile boolean busyExtracting = false;
    @Nullable
    private File resolvedGameDir = null;

    private LinearLayout progressBox;
    private TextView statusLabel;
    private ProgressBar progressBar;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (RfvpGameActivity.liveSession() != null) {
            finish();
            return;
        }

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        buildContentView();
        applyImmersive();

        createdAtMs = android.os.SystemClock.uptimeMillis();
        decideNextAction();
    }

    private void buildContentView() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0B1226);

        ImageView splashImg = new ImageView(this);
        splashImg.setImageResource(R.drawable.splash_notice);
        splashImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        splashImg.setOnClickListener(v -> {
            if (!busyExtracting && resolvedGameDir != null) {
                long elapsed = android.os.SystemClock.uptimeMillis() - createdAtMs;
                if (elapsed >= SPLASH_MIN_SKIP_MS) {
                    launchGameOnce(resolvedGameDir);
                }
            }
        });
        root.addView(splashImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int padH = dp(24);
        int padV = dp(12);
        progressBox = new LinearLayout(this);
        progressBox.setOrientation(LinearLayout.VERTICAL);
        progressBox.setPadding(padH, padV, padH, padV);
        progressBox.setVisibility(View.GONE);
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(0xCC0C142A);
        boxBg.setCornerRadius(dp(16));
        boxBg.setStroke(dp(1), 0x55B4D7FF);
        progressBox.setBackground(boxBg);

        statusLabel = new TextView(this);
        statusLabel.setTextColor(Color.WHITE);
        statusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        statusLabel.setGravity(Gravity.CENTER);
        progressBox.addView(statusLabel);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                dp(360), ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(8);
        barLp.gravity = Gravity.CENTER_HORIZONTAL;
        progressBox.addView(progressBar, barLp);

        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        boxLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        boxLp.bottomMargin = dp(32);
        root.addView(progressBox, boxLp);

        setContentView(root);
    }

    private void decideNextAction() {
        File embeddedDir = new File(getExternalFilesDir(null), "StarWhite");
        if (EmbeddedData.isInstalled(embeddedDir)) {
            resolvedGameDir = embeddedDir;
            scheduleGameLaunch(embeddedDir);
            return;
        }

        if (EmbeddedData.hasPayload(this)) {
            startEmbeddedExtraction(embeddedDir);
            return;
        }

        File externalDir = findReadyExternalGameDir();
        if (externalDir != null) {
            resolvedGameDir = externalDir;
            scheduleGameLaunch(externalDir);
            return;
        }

        mainHandler.postDelayed(() -> {
            if (!launched && !isFinishing() && !isDestroyed()) {
                launched = true;
                startActivity(new Intent(this, LauncherActivity.class));
                finish();
            }
        }, SPLASH_DISPLAY_MS);
    }

    private void startEmbeddedExtraction(File target) {
        busyExtracting = true;
        progressBox.setVisibility(View.VISIBLE);
        statusLabel.setText("首次启动正在解压游戏数据，请稍候…");
        progressBar.setProgress(0);

        final long[] lastUiUpdate = new long[] { 0L };
        new Thread(() -> {
            try {
                EmbeddedData.extract(this, target, (done, total) -> {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastUiUpdate[0] < 120L && done < total) {
                        return;
                    }
                    lastUiUpdate[0] = now;
                    int permille = total <= 0 ? 0 : (int) Math.min(1000L, done * 1000L / total);
                    String text = "正在部署游戏资源："
                            + Formatter.formatFileSize(this, done)
                            + (total > 0 ? " / " + Formatter.formatFileSize(this, total) : "");
                    runOnUiThread(() -> {
                        statusLabel.setText(text);
                        progressBar.setProgress(permille);
                    });
                });
                GameLibrary.ensurePatchAlias(target);
                runOnUiThread(() -> {
                    busyExtracting = false;
                    resolvedGameDir = target;
                    long elapsed = android.os.SystemClock.uptimeMillis() - createdAtMs;
                    long remain = Math.max(0L, SPLASH_DISPLAY_MS - elapsed);
                    mainHandler.postDelayed(() -> launchGameOnce(target), remain);
                });
            } catch (Exception exc) {
                runOnUiThread(() -> {
                    busyExtracting = false;
                    progressBox.setVisibility(View.GONE);
                    Toast.makeText(this, getString(R.string.extract_failed, exc.getMessage()),
                            Toast.LENGTH_LONG).show();
                    startActivity(new Intent(this, LauncherActivity.class));
                    finish();
                });
            }
        }, "splash-extract").start();
    }

    private void scheduleGameLaunch(File dir) {
        mainHandler.postDelayed(() -> launchGameOnce(dir), SPLASH_DISPLAY_MS);
    }

    private void launchGameOnce(File dir) {
        if (launched || isFinishing() || isDestroyed()) {
            return;
        }
        launched = true;
        mainHandler.removeCallbacksAndMessages(null);
        try {
            GameLibrary.ensurePatchAlias(dir);
            String path = dir.getAbsolutePath();
            getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(LAST_ROOT_KEY, path)
                    .putString(LAST_NLS_KEY, DEFAULT_NLS)
                    .apply();
            LaunchConfig.write(this, path, DEFAULT_NLS);
            startActivity(new Intent(this, RfvpGameActivity.class));
            finish();
        } catch (Throwable t) {
            launched = false;
            startActivity(new Intent(this, LauncherActivity.class));
            finish();
        }
    }

    @Nullable
    private File findReadyExternalGameDir() {
        SharedPreferences sp = getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE);
        String saved = sp.getString(LAST_ROOT_KEY, null);
        if (saved != null && !saved.isEmpty()) {
            File dir = new File(saved);
            if (dir.isDirectory() && GameLibrary.findHcbIn(dir) != null) {
                return dir;
            }
        }
        for (String path : KNOWN_GAME_DIRS) {
            File dir = new File(path);
            if (dir.isDirectory() && GameLibrary.findHcbIn(dir) != null) {
                return dir;
            }
        }
        return null;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void applyImmersive() {
        View decor = getWindow().getDecorView();
        WindowInsetsControllerCompat c = ViewCompat.getWindowInsetsController(decor);
        if (c != null) {
            c.hide(WindowInsetsCompat.Type.systemBars());
            c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
