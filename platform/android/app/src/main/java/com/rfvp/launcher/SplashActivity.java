package com.rfvp.launcher;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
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
 * Two-stage fullscreen launch screen:
 * - Stage 1: Pure, unobstructed port attribution & non-commercial notice art.
 * - Stage 2: Clean dark-sky quick-entry screen ("立即进入游戏" / "系统页 · 存档管理")
 *   that auto-launches the game after a short pause.
 */
public final class SplashActivity extends AppCompatActivity {

    private static final String SETTINGS_NAME = "rfvp_settings";
    private static final String LAST_ROOT_KEY = "last_game_root";
    private static final String LAST_NLS_KEY = "last_game_nls";
    private static final String DEFAULT_NLS = "gbk";

    private static final long STAGE1_DISPLAY_MS = 2200L;
    private static final long STAGE1_MIN_SKIP_MS = 500L;
    private static final long STAGE2_AUTO_LAUNCH_MS = 2800L;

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
    private boolean inStage2 = false;
    @Nullable
    private File resolvedGameDir = null;

    private LinearLayout progressBox;
    private TextView statusLabel;
    private ProgressBar progressBar;
    private FrameLayout stage2Overlay;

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

        // Stage 1: Pure unobstructed splash artwork
        ImageView splashImg = new ImageView(this);
        splashImg.setImageResource(R.drawable.splash_notice);
        splashImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        splashImg.setOnClickListener(v -> {
            if (!busyExtracting && !inStage2 && resolvedGameDir != null) {
                long elapsed = android.os.SystemClock.uptimeMillis() - createdAtMs;
                if (elapsed >= STAGE1_MIN_SKIP_MS) {
                    enterStage2(resolvedGameDir);
                }
            }
        });
        root.addView(splashImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // First-launch data extraction progress box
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

        // Stage 2: Clean, spacious quick-entry overlay
        stage2Overlay = new FrameLayout(this);
        stage2Overlay.setBackgroundColor(0xF50B1226);
        stage2Overlay.setVisibility(View.GONE);
        stage2Overlay.setClickable(true);
        stage2Overlay.setFocusable(true);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(32), dp(26), dp(32), dp(26));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFF131F3D);
        cardBg.setCornerRadius(dp(20));
        cardBg.setStroke(dp(1), 0xFF273A63);
        card.setBackground(cardBg);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(58), dp(58));
        card.addView(icon, iconLp);

        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextColor(0xFFF8FAFC);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(12);
        card.addView(title, titleLp);

        TextView tip = new TextView(this);
        tip.setText("即将自动进入游戏 · 游玩中三指轻点屏幕可随时呼出菜单");
        tip.setTextColor(0xFF94A3B8);
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = dp(6);
        tipLp.bottomMargin = dp(20);
        card.addView(tip, tipLp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);

        Button playBtn = new Button(this);
        playBtn.setText("立即进入游戏");
        playBtn.setTextColor(0xFFFFFFFF);
        playBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        playBtn.setTypeface(Typeface.DEFAULT_BOLD);
        playBtn.setAllCaps(false);
        playBtn.setMinWidth(0);
        playBtn.setMinimumWidth(0);
        playBtn.setPadding(dp(24), dp(10), dp(24), dp(10));
        GradientDrawable playBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] { 0xFF1D4ED8, 0xFF3B82F6 }
        );
        playBg.setCornerRadius(dp(14));
        playBtn.setBackground(playBg);
        playBtn.setOnClickListener(v -> {
            if (resolvedGameDir != null) {
                launchGameOnce(resolvedGameDir);
            }
        });

        Button sysBtn = new Button(this);
        sysBtn.setText("⚙ 系统页 · 存档管理");
        sysBtn.setTextColor(0xFFE2E8F0);
        sysBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sysBtn.setTypeface(Typeface.DEFAULT_BOLD);
        sysBtn.setAllCaps(false);
        sysBtn.setMinWidth(0);
        sysBtn.setMinimumWidth(0);
        sysBtn.setPadding(dp(22), dp(10), dp(22), dp(10));
        GradientDrawable sysBg = new GradientDrawable();
        sysBg.setColor(0xFF1B2A4D);
        sysBg.setCornerRadius(dp(14));
        sysBg.setStroke(dp(1), 0xFF3B558C);
        sysBtn.setBackground(sysBg);
        sysBtn.setOnClickListener(v -> openLauncherManual());

        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        sLp.leftMargin = dp(14);
        btnRow.addView(playBtn, pLp);
        btnRow.addView(sysBtn, sLp);

        card.addView(btnRow);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.CENTER;
        stage2Overlay.addView(card, cardLp);

        root.addView(stage2Overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
    }

    private void enterStage2(File dir) {
        if (inStage2 || launched || isFinishing() || isDestroyed()) {
            return;
        }
        inStage2 = true;
        mainHandler.removeCallbacksAndMessages(null);
        stage2Overlay.setAlpha(0f);
        stage2Overlay.setVisibility(View.VISIBLE);
        stage2Overlay.animate().alpha(1f).setDuration(240L).start();
        mainHandler.postDelayed(() -> launchGameOnce(dir), STAGE2_AUTO_LAUNCH_MS);
    }

    private void openLauncherManual() {
        if (launched || isFinishing() || isDestroyed()) {
            return;
        }
        launched = true;
        mainHandler.removeCallbacksAndMessages(null);
        Intent it = new Intent(this, LauncherActivity.class);
        it.putExtra(LauncherActivity.EXTRA_SKIP_AUTO_LAUNCH, true);
        startActivity(it);
        finish();
    }

    private void decideNextAction() {
        File embeddedDir = new File(getExternalFilesDir(null), "StarWhite");
        if (EmbeddedData.isInstalled(embeddedDir)) {
            resolvedGameDir = embeddedDir;
            scheduleStage2(embeddedDir);
            return;
        }

        if (EmbeddedData.hasPayload(this)) {
            startEmbeddedExtraction(embeddedDir);
            return;
        }

        File externalDir = findReadyExternalGameDir();
        if (externalDir != null) {
            resolvedGameDir = externalDir;
            scheduleStage2(externalDir);
            return;
        }

        mainHandler.postDelayed(() -> {
            if (!launched && !isFinishing() && !isDestroyed()) {
                launched = true;
                startActivity(new Intent(this, LauncherActivity.class));
                finish();
            }
        }, STAGE1_DISPLAY_MS);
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
                    progressBox.setVisibility(View.GONE);
                    resolvedGameDir = target;
                    long elapsed = android.os.SystemClock.uptimeMillis() - createdAtMs;
                    long remain = Math.max(0L, STAGE1_DISPLAY_MS - elapsed);
                    mainHandler.postDelayed(() -> enterStage2(target), remain);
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

    private void scheduleStage2(File dir) {
        mainHandler.postDelayed(() -> enterStage2(dir), STAGE1_DISPLAY_MS);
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
        WindowInsetsControllerCompat controller = ViewCompat.getWindowInsetsController(decor);
        if (controller != null) {
            controller.hide(WindowInsetsCompat.Type.systemBars());
            controller.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
