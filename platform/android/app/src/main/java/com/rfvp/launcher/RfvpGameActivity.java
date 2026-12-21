package com.rfvp.launcher;

import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Android player activity using the same host-driven model as iOS:
 * - Java owns the main loop (Choreographer)
 * - Java owns the Surface lifecycle (SurfaceView)
 * - Rust is stepped via rfvp_android_* exported symbols
 */
public final class RfvpGameActivity extends AppCompatActivity
        implements SurfaceHolder.Callback, Choreographer.FrameCallback, View.OnTouchListener {

    private static final String SETTINGS_NAME = "rfvp_settings";

    /** Live game activity, so the launcher can tell whether a playable session exists. */
    public static volatile java.lang.ref.WeakReference<android.app.Activity> INSTANCE = null;

    /**
     * The activity that still hosts a playable session, or {@code null} when there is none.
     *
     * Used by the launcher: tapping the app icon while a game is running should hand the task back
     * to the running game instead of showing the library again.
     */
    @Nullable
    public static android.app.Activity liveSession() {
        java.lang.ref.WeakReference<android.app.Activity> ref = INSTANCE;
        android.app.Activity activity = ref != null ? ref.get() : null;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }
        return activity;
    }
    private static final String TEXT_HIDPI_KEY = "text_hidpi_enabled";

    private SurfaceView surfaceView;

    private long handle = 0;
    /** Save slot used by the overlay's quick save / quick load buttons. */
    private static final int QUICK_SLOT = 99;
    private boolean running = false;
    /** True while the SurfaceView has a live surface bound to the engine. */
    private volatile boolean surfaceReady = false;
    /** Size the engine's swapchain was last configured with, in surface pixels. */
    private int lastSurfaceW = 0;
    private int lastSurfaceH = 0;
    private long lastFrameNs = 0;

    private String gameRoot;
    private String nls;

    private android.view.ScaleGestureDetector scaleDetector;
    private float pinchAccum = 1.0f;
    private boolean isPinching = false;
    private static final long MOVIE_TAP_MAX_DURATION_MS = 600L;
    private static final long MOVIE_DOUBLE_TAP_WINDOW_MS = 1200L;
    private static final long MOVIE_SKIP_AUTO_HIDE_MS = 5000L;
    private static final long BACK_BTN_AUTO_HIDE_MS = 3000L;

    private Button backBtn;
    private boolean backBtnVisible = false;
    private boolean hideModeActive = false;
    private Button skipMovieBtn;
    private boolean moviePlaying = false;
    private final android.os.Handler uiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable hideBackBtnRunnable = () -> {
        if (backBtn != null) {
            backBtn.setVisibility(View.GONE);
        }
        backBtnVisible = false;
    };
    private final Runnable hideSkipMovieRunnable = () -> {
        if (skipMovieBtn != null) {
            skipMovieBtn.setVisibility(View.GONE);
        }
    };
    private long movieDownMs = 0L;
    private float movieDownX = 0f;
    private float movieDownY = 0f;
    private long lastMovieTapUpMs = 0L;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        INSTANCE = new java.lang.ref.WeakReference<android.app.Activity>(this);

        // Fullscreen immersive.
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_player);
        android.util.Log.i("RFVPT", "onCreate handle=" + handle);

        surfaceView = findViewById(R.id.surface_view);
        LaunchParams p = readLaunchParams();
        if (p == null) {
            Toast.makeText(this, "Missing launch.json", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        gameRoot = p.gameRoot;
        nls = p.nls;

        surfaceView.getHolder().addCallback(this);
        surfaceView.setOnTouchListener(this);
        surfaceView.setFocusable(true);
        surfaceView.setFocusableInTouchMode(true);
        surfaceView.requestFocus();
        surfaceView.setKeepScreenOn(true);
        // The first SurfaceHolder callback can fire before the final layout pass, which used to
        // leave the swapchain at a narrower width and produce a black band on one side.
        surfaceView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                applySurfaceSize(v.getWidth(), v.getHeight()));

        applyImmersive();
        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (handle != 0) {
                    NativeRfvp.touch(handle, 4, 0.0, 0.0);
                }
            }
        });
        scaleDetector = new android.view.ScaleGestureDetector(this, new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(android.view.ScaleGestureDetector d) {
                pinchAccum = 1.0f;
                isPinching = true;
                return true;
            }

            @Override
            public boolean onScale(android.view.ScaleGestureDetector d) {
                if (handle == 0) {
                    return true;
                }
                pinchAccum *= d.getScaleFactor();
                if (pinchAccum >= 1.15f) {
                    NativeRfvp.touch(handle, 5, d.getFocusX(), d.getFocusY());
                    pinchAccum = 1.0f;
                } else if (pinchAccum <= 0.87f) {
                    NativeRfvp.touch(handle, 6, d.getFocusX(), d.getFocusY());
                    pinchAccum = 1.0f;
                }
                return true;
            }

            @Override
            public void onScaleEnd(android.view.ScaleGestureDetector d) {
                pinchAccum = 1.0f;
            }
        });
        buildBackButton();
        buildSkipMovieButton();
        surfaceView.post(() -> positionOverlayButtons(surfaceView.getWidth(), surfaceView.getHeight()));
        // Floating overlay disabled on request: the game's own system bar is used instead.
        // buildOverlay();
        UpdateChecker.checkSilently(this);
    }

    /** Dedicated eye-catching top-left "← 返回" pill button shown only in HIDE mode, kept inside the 16:9 game frame. */
    private void buildBackButton() {
        ViewGroup parent = (ViewGroup) surfaceView.getParent();
        if (parent == null) {
            return;
        }
        Button btn = new Button(this);
        btn.setText("‹ 返回剧情");
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btn.setLetterSpacing(0.03f);
        btn.setTextColor(0xFFF8FAFC);
        btn.setAllCaps(false);
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        btn.setPadding(dp(18), dp(9), dp(18), dp(9));
        btn.setElevation(dp(6));
        btn.setVisibility(View.GONE);

        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] { 0xD90F172A, 0xD91E3A8A }
        );
        bg.setCornerRadius(dp(24));
        bg.setStroke(Math.max(2, dp(1)), 0xB393C5FD);
        btn.setBackground(bg);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
        lp.leftMargin = dp(20);
        lp.topMargin = dp(20);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(v -> {
            uiHandler.removeCallbacks(hideBackBtnRunnable);
            if (handle != 0) {
                NativeRfvp.touch(handle, 4, 0.0, 0.0);
            }
        });
        parent.addView(btn);
        backBtn = btn;
        backBtnVisible = false;
    }

    private void showBackButtonTemporarily() {
        if (backBtn == null || !hideModeActive) {
            return;
        }
        if (!backBtnVisible) {
            backBtn.setAlpha(0f);
            backBtn.setVisibility(View.VISIBLE);
            backBtn.animate().alpha(1f).setDuration(160L).start();
            backBtnVisible = true;
        }
        uiHandler.removeCallbacks(hideBackBtnRunnable);
        uiHandler.postDelayed(hideBackBtnRunnable, BACK_BTN_AUTO_HIDE_MS);
    }

    /** Top-right "跳过 »" pill button revealed on double-tap during OP/ED cutscene playback. */
    private void buildSkipMovieButton() {
        ViewGroup parent = (ViewGroup) surfaceView.getParent();
        if (parent == null) {
            return;
        }
        Button btn = new Button(this);
        btn.setText("跳过动画 »");
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btn.setLetterSpacing(0.03f);
        btn.setTextColor(0xFFF8FAFC);
        btn.setAllCaps(false);
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        btn.setPadding(dp(18), dp(9), dp(18), dp(9));
        btn.setElevation(dp(6));
        btn.setVisibility(View.GONE);

        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] { 0xD90F172A, 0xD91E3A8A }
        );
        bg.setCornerRadius(dp(24));
        bg.setStroke(Math.max(2, dp(1)), 0xB393C5FD);
        btn.setBackground(bg);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.END;
        lp.rightMargin = dp(20);
        lp.topMargin = dp(20);
        btn.setLayoutParams(lp);
        btn.setOnClickListener(v -> {
            uiHandler.removeCallbacks(hideSkipMovieRunnable);
            btn.setVisibility(View.GONE);
            lastMovieTapUpMs = 0L;
            if (handle != 0) {
                NativeRfvp.touch(handle, 4, 0.0, 0.0);
            }
        });
        parent.addView(btn);
        skipMovieBtn = btn;
    }

    /** Anchor overlay buttons inside the rendered 16:9 viewport (outside any letterbox bars). */
    private void positionOverlayButtons(int viewW, int viewH) {
        if (viewW <= 0 || viewH <= 0) {
            return;
        }
        float scale = Math.min(viewW / 1920f, viewH / 1080f);
        float offx = (viewW - 1920f * scale) * 0.5f;
        float offy = (viewH - 1080f * scale) * 0.5f;
        int marginX = Math.round(offx + 28f * scale);
        int marginY = Math.round(offy + 28f * scale);
        if (backBtn != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) backBtn.getLayoutParams();
            if (lp != null && (lp.leftMargin != marginX || lp.topMargin != marginY)) {
                lp.leftMargin = marginX;
                lp.topMargin = marginY;
                backBtn.setLayoutParams(lp);
            }
        }
        if (skipMovieBtn != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) skipMovieBtn.getLayoutParams();
            if (lp != null && (lp.rightMargin != marginX || lp.topMargin != marginY)) {
                lp.rightMargin = marginX;
                lp.topMargin = marginY;
                skipMovieBtn.setLayoutParams(lp);
            }
        }
    }

    /**
     * Floating system bar.
     *
     * The original FVP system bar is drawn by the game script at the bottom right and its icons are
     * tiny on a 20:9 phone, so this overlay re-exposes the same engine operations as plain Android
     * buttons: slot save / slot load / quick save / quick load / quit.
     */
    private void buildOverlay() {
        ViewGroup parent = (ViewGroup) surfaceView.getParent();
        if (parent == null) {
            return;
        }

        // Full-screen scrim: while the panel is open every touch lands here, so nothing reaches
        // the game underneath. Tapping the scrim closes the panel.
        final View scrim = new View(this);
        scrim.setBackgroundColor(0x66000000);
        scrim.setVisibility(View.GONE);
        FrameLayout.LayoutParams scrimLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        parent.addView(scrim, scrimLp);

        final LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xE6000000);
        panel.setPadding(dp(10), dp(10), dp(10), dp(10));
        panel.setVisibility(View.GONE);
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(
                dp(200), ViewGroup.LayoutParams.WRAP_CONTENT);
        panelLp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
        panelLp.leftMargin = dp(10);
        panelLp.topMargin = dp(24);
        parent.addView(panel, panelLp);

        final Button toggle = new Button(this);
        toggle.setText("\u2630");
        toggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        toggle.setMinWidth(0);
        toggle.setMinimumWidth(0);
        toggle.setPadding(dp(18), dp(8), dp(18), dp(8));
        toggle.setAlpha(0.75f);
        FrameLayout.LayoutParams toggleLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toggleLp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.START;
        toggleLp.leftMargin = dp(8);
        toggleLp.bottomMargin = dp(8);
        parent.addView(toggle, toggleLp);

        final Runnable[] showRef = new Runnable[1];
        toggle.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX, downRawY;
            private int downLeft, downTop;

            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                android.widget.FrameLayout.LayoutParams lp =
                        (android.widget.FrameLayout.LayoutParams) v.getLayoutParams();
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        downLeft = lp.leftMargin;
                        downTop = lp.topMargin;
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE: {
                        int left = downLeft + (int) (e.getRawX() - downRawX);
                        int top = downTop + (int) (e.getRawY() - downRawY);
                        View par = (View) v.getParent();
                        int maxL = Math.max(0, par.getWidth() - v.getWidth());
                        int maxT = Math.max(0, par.getHeight() - v.getHeight());
                        lp.leftMargin = Math.max(0, Math.min(maxL, left));
                        lp.topMargin = Math.max(0, Math.min(maxT, top));
                        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
                        v.setLayoutParams(lp);
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_UP: {
                        float dx = Math.abs(e.getRawX() - downRawX);
                        float dy = Math.abs(e.getRawY() - downRawY);
                        if (dx < dp(8) && dy < dp(8)) {
                            if (showRef[0] != null) showRef[0].run();
                        }
                        return true;
                    }
                    default:
                        return false;
                }
            }
        });

        final Runnable show = () -> {
            scrim.setVisibility(View.VISIBLE);
            panel.setVisibility(View.VISIBLE);
            toggle.setVisibility(View.GONE);
        };
        showRef[0] = show;
        final Runnable hide = () -> {
            scrim.setVisibility(View.GONE);
            panel.setVisibility(View.GONE);
            toggle.setVisibility(View.VISIBLE);
        };

        toggle.setOnClickListener(v -> show.run());
        scrim.setOnClickListener(v -> hide.run());

        String[] labels = new String[]{"存档", "读档", "快存", "快读", "自动", "跳过", "语音", "锁定", "系统页", "存档管理", "关闭", "退出"};
        LinearLayout row = null;
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            if (i % 2 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
                rlp.bottomMargin = dp(6);
                row.setLayoutParams(rlp);
                panel.addView(row);
            }
            Button b = new Button(this);
            b.setText(labels[i]);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            b.setAllCaps(false);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            blp.rightMargin = dp(4);
            b.setLayoutParams(blp);
            b.setOnClickListener(v -> {
                long h = handle;
                if (index == 8) {
                    openLauncherAndFinish(false);
                    return;
                }
                if (index == 9) {
                    openLauncherAndFinish(true);
                    return;
                }
                if (index == 10) {
                    hide.run();
                    return;
                }
                if (index == 11) {
                    finish();
                    return;
                }
                if (h == 0) {
                    return;
                }
                switch (index) {
                    case 0:
                        tapVirtual(1708, 1018);
                        break;
                    case 1:
                        tapVirtual(1650, 1031);
                        break;
                    case 2:
                        NativeRfvp.quickSave(h, QUICK_SLOT);
                        Toast.makeText(this, "已快速存档", Toast.LENGTH_SHORT).show();
                        break;
                    case 3:
                        NativeRfvp.quickLoad(h, QUICK_SLOT);
                        Toast.makeText(this, "已快速读档", Toast.LENGTH_SHORT).show();
                        break;
                    case 4:
                        tapVirtual(1651, 1004);
                        break;
                    case 5:
                        tapVirtual(1680, 1004);
                        break;
                    case 6:
                        tapVirtual(1680, 1033);
                        break;
                    case 7:
                        tapVirtual(1708, 1033);
                        break;
                    default:
                        break;
                }
                hide.run();
            });
            row.addView(b);
        }
    }

    /** Cleanly stop the Rust engine first (preventing onPause overwrite), then open LauncherActivity. */
    private void openLauncherAndFinish(boolean openSaveManager) {
        stopFrameLoop();
        if (handle != 0) {
            NativeRfvp.setSuspended(handle, true);
        }
        INSTANCE = null;
        destroyEngine();
        android.content.Intent it = new android.content.Intent(this, LauncherActivity.class);
        it.putExtra(LauncherActivity.EXTRA_SKIP_AUTO_LAUNCH, true);
        it.putExtra(LauncherActivity.EXTRA_OPEN_SAVE_MANAGER, openSaveManager);
        startActivity(it);
        finish();
    }

    private long lastThreeFingerMenuMs = 0L;

    private void showQuickSystemDialog() {
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("系统菜单")
                .setItems(new String[]{"存档管理（全 CG / 导入导出）", "返回系统页"}, (d, which) -> {
                    if (which == 0) {
                        openLauncherAndFinish(true);
                    } else if (which == 1) {
                        openLauncherAndFinish(false);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** Virtual (1920x1080 game space) -> screen pixels, using the same letterbox the engine does. */
    private float[] virtualToScreen(float vx, float vy) {
        int w = surfaceView.getWidth();
        int h = surfaceView.getHeight();
        if (w <= 0 || h <= 0) {
            w = 1920;
            h = 1080;
        }
        float scale = Math.min(w / 1920f, h / 1080f);
        float offx = (w - 1920f * scale) * 0.5f;
        float offy = (h - 1080f * scale) * 0.5f;
        return new float[]{offx + vx * scale, offy + vy * scale};
    }

    /** Replay a tap on the game's own script-drawn system bar button at virtual (vx, vy). */
    private void tapVirtual(float vx, float vy) {
        long h = handle;
        if (h == 0) {
            return;
        }
        float[] p = virtualToScreen(vx, vy);
        NativeRfvp.touch(h, 0, p[0], p[1]);
        NativeRfvp.touch(h, 2, p[0], p[1]);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersive();
        if (handle != 0) {
            NativeRfvp.setSuspended(handle, false);
        }
        maybeStartFrameLoop();
        UpdateChecker.resumePendingUpdateIfAllowed(this);
    }

    @Override
    protected void onPause() {
        stopFrameLoop();
        if (handle != 0) {
            // Keep the engine (and therefore the session) alive; just silence it.
            NativeRfvp.setSuspended(handle, true);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacks(hideSkipMovieRunnable);
        INSTANCE = null;
        stopFrameLoop();
        destroyEngine();
        super.onDestroy();
    }

    private void applyImmersive() {
        final View decor = getWindow().getDecorView();
        WindowInsetsControllerCompat c = ViewCompat.getWindowInsetsController(decor);
        if (c != null) {
            c.hide(WindowInsetsCompat.Type.systemBars());
            c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    // ---- Surface lifecycle ----

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        if (handle != 0) {
            // Returning from background: the old ANativeWindow is gone, so rebind a fresh surface
            // to the live engine instead of rebuilding it (which would restart the script).
            if (!rebindSurface(holder)) {
                destroyEngine();
            }
        }
        if (handle == 0) {
            ensureEngine(holder);
        }
        surfaceReady = handle != 0;
        maybeStartFrameLoop();
    }

    private boolean rebindSurface(@NonNull SurfaceHolder holder) {
        try {
            android.view.Surface surface = holder.getSurface();
            if (surface == null || !surface.isValid()) {
                return false;
            }
            int w = surfaceView.getWidth();
            int h = surfaceView.getHeight();
            if (w <= 0 || h <= 0) {
                android.graphics.Rect frame = holder.getSurfaceFrame();
                w = frame != null ? frame.width() : 1;
                h = frame != null ? frame.height() : 1;
            }
            NativeRfvp.setSurface(handle, surface, Math.max(1, w), Math.max(1, h));
            lastSurfaceW = Math.max(1, w);
            lastSurfaceH = Math.max(1, h);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        // The SurfaceView can be laid out to a different size than the one reported here (and the
        // first frame is often reported before the final layout pass), so trust the view itself.
        int w = surfaceView.getWidth() > 0 ? surfaceView.getWidth() : width;
        int h = surfaceView.getHeight() > 0 ? surfaceView.getHeight() : height;
        if (handle == 0) {
            ensureEngine(holder);
        } else if (surfaceReady) {
            // SurfaceChanged fires frequently (format/size). Avoid recreating the WGPU surface here;
            // just resize the existing swapchain. Surface recreation is handled by surfaceCreated/Destroyed.
            applySurfaceSize(w, h);
        }
    }

    /** Resize the swapchain only when the size actually changed, so the present stays centred. */
    private void applySurfaceSize(int w, int h) {
        if (w > 0 && h > 0) {
            positionOverlayButtons(w, h);
        }
        if (handle == 0 || !surfaceReady || w <= 0 || h <= 0) {
            return;
        }
        if (w == lastSurfaceW && h == lastSurfaceH) {
            return;
        }
        lastSurfaceW = w;
        lastSurfaceH = h;
        NativeRfvp.resize(handle, w, h);
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        // The ANativeWindow behind this Surface is about to become invalid. Keep the engine around:
        // surfaceCreated() rebinds a new one. Destroying the engine here is what made a background
        // trip lose the whole session.
        surfaceReady = false;
        stopFrameLoop();
    }

    private void ensureEngine(@NonNull SurfaceHolder holder) {
        if (handle != 0) {
            return;
        }
        if (gameRoot == null || gameRoot.isEmpty()) {
            Toast.makeText(this, "Missing game root", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        DisplayMetrics dm = getResources().getDisplayMetrics();
        double scale = dm.density;

        // Must initialize ndk-context before the Rust engine initializes audio backends.
        NativeRfvp.initAndroidContext(getApplicationContext());

        int w = holder.getSurfaceFrame() != null ? holder.getSurfaceFrame().width() : surfaceView.getWidth();
        int h = holder.getSurfaceFrame() != null ? holder.getSurfaceFrame().height() : surfaceView.getHeight();
        // The layout pass is often not finished when the first surface callback fires, so prefer the
        // view's own size; a stale width here leaves a black band on one side forever.
        if (surfaceView.getWidth() > 0 && surfaceView.getHeight() > 0) {
            w = surfaceView.getWidth();
            h = surfaceView.getHeight();
        }
        if (w <= 0 || h <= 0) {
            w = Math.max(1, surfaceView.getWidth());
            h = Math.max(1, surfaceView.getHeight());
        }

        lastSurfaceW = Math.max(1, w);
        lastSurfaceH = Math.max(1, h);
        long hnd = NativeRfvp.create(holder.getSurface(), w, h, scale, gameRoot, nls);
        if (hnd == 0) {
            Toast.makeText(this, "Failed to create engine", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        boolean textHidpiEnabled = getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                .getBoolean(TEXT_HIDPI_KEY, true);
        NativeRfvp.setTextHidpi(hnd, textHidpiEnabled);
        handle = hnd;
        // Re-check after the engine exists: the layout listener may have fired while `handle` was 0.
        lastSurfaceW = 0;
        lastSurfaceH = 0;
        applySurfaceSize(surfaceView.getWidth(), surfaceView.getHeight());
    }

    private void destroyEngine() {
        if (handle != 0) {
            NativeRfvp.destroy(handle);
            handle = 0;
        }
    }

    // ---- Frame loop ----

    private void maybeStartFrameLoop() {
        if (!running && handle != 0 && surfaceReady) {
            running = true;
            lastFrameNs = 0;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    private void stopFrameLoop() {
        if (running) {
            running = false;
            lastFrameNs = 0;
            Choreographer.getInstance().removeFrameCallback(this);
        }
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running || handle == 0 || !surfaceReady) {
            return;
        }

        if (lastFrameNs == 0) {
            lastFrameNs = frameTimeNanos;
        }
        long dtNs = frameTimeNanos - lastFrameNs;
        lastFrameNs = frameTimeNanos;

        int dtMs = (int) (dtNs / 1_000_000L);
        if (dtMs < 0) dtMs = 0;
        if (dtMs > 250) dtMs = 250; // clamp (pause/background)

        int status = NativeRfvp.step(handle, dtMs);
        if ((status & 1) != 0) {
            finish();
            return;
        }
        boolean hideNow = (status & 2) != 0;
        if (hideNow != hideModeActive) {
            hideModeActive = hideNow;
            if (hideNow) {
                showBackButtonTemporarily();
            } else {
                uiHandler.removeCallbacks(hideBackBtnRunnable);
                if (backBtn != null) {
                    backBtn.setVisibility(View.GONE);
                }
                backBtnVisible = false;
            }
        }
        boolean movieNow = (status & 4) != 0;
        if (movieNow != moviePlaying) {
            moviePlaying = movieNow;
            if (!movieNow) {
                uiHandler.removeCallbacks(hideSkipMovieRunnable);
                if (skipMovieBtn != null) {
                    skipMovieBtn.setVisibility(View.GONE);
                }
                lastMovieTapUpMs = 0L;
            }
        }

        Choreographer.getInstance().postFrameCallback(this);
    }

    // ---- Touch ----

    @Override
    public boolean onTouch(View v, MotionEvent e) {
        if (handle == 0 || e == null) {
            return false;
        }
        if (e.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() == 3) {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastThreeFingerMenuMs > 600L) {
                lastThreeFingerMenuMs = now;
                showQuickSystemDialog();
            }
            return true;
        }

        if (hideModeActive) {
            showBackButtonTemporarily();
        }

        if (scaleDetector != null) {
            scaleDetector.onTouchEvent(e);
        }

        int action = e.getActionMasked();
        if (e.getPointerCount() > 1 || (scaleDetector != null && scaleDetector.isInProgress())) {
            isPinching = true;
            return true;
        }
        if (isPinching) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                isPinching = false;
            }
            return true;
        }

        if (moviePlaying) {
            if (action == MotionEvent.ACTION_DOWN) {
                movieDownMs = android.os.SystemClock.uptimeMillis();
                movieDownX = e.getX();
                movieDownY = e.getY();
            } else if (action == MotionEvent.ACTION_UP) {
                long now = android.os.SystemClock.uptimeMillis();
                double downDist = Math.hypot(e.getX() - movieDownX, e.getY() - movieDownY);
                if (downDist <= dp(48) && (now - movieDownMs) <= MOVIE_TAP_MAX_DURATION_MS) {
                    if (skipMovieBtn != null && skipMovieBtn.getVisibility() == View.VISIBLE) {
                        uiHandler.removeCallbacks(hideSkipMovieRunnable);
                        uiHandler.postDelayed(hideSkipMovieRunnable, MOVIE_SKIP_AUTO_HIDE_MS);
                        lastMovieTapUpMs = 0L;
                    } else if (lastMovieTapUpMs > 0
                            && (movieDownMs - lastMovieTapUpMs) <= MOVIE_DOUBLE_TAP_WINDOW_MS) {
                        if (skipMovieBtn != null) {
                            skipMovieBtn.setVisibility(View.VISIBLE);
                            uiHandler.removeCallbacks(hideSkipMovieRunnable);
                            uiHandler.postDelayed(hideSkipMovieRunnable, MOVIE_SKIP_AUTO_HIDE_MS);
                        }
                        lastMovieTapUpMs = 0L;
                    } else {
                        lastMovieTapUpMs = now;
                    }
                }
            }
            return true;
        }

        int phase;
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                phase = 0;
                break;
            case MotionEvent.ACTION_MOVE:
                phase = 1;
                break;
            case MotionEvent.ACTION_UP:
                phase = 2;
                break;
            case MotionEvent.ACTION_CANCEL:
                phase = 3;
                break;
            default:
                return false;
        }

        double x = e.getX();
        double y = e.getY();
        NativeRfvp.touch(handle, phase, x, y);
        return true;
    }

    // ---- Launch contract ----

    private static final class LaunchParams {
        final String gameRoot;
        final String nls;

        LaunchParams(String gameRoot, String nls) {
            this.gameRoot = gameRoot;
            this.nls = nls;
        }
    }

    @Nullable
    private LaunchParams readLaunchParams() {
        try {
            File base = new File(getFilesDir(), "RFVPLauncher");
            File f = new File(base, "launch.json");
            if (!f.isFile()) {
                return null;
            }
            byte[] data;
            try (FileInputStream in = new FileInputStream(f);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n > 0) {
                        out.write(buf, 0, n);
                    }
                }
                data = out.toByteArray();
            }
            String s = new String(data, StandardCharsets.UTF_8);
            JSONObject o = new JSONObject(s);
            String root = o.optString("game_root_utf8", "");
            String nls = o.optString("nls_utf8", "sjis");
            if (root == null || root.isEmpty()) {
                return null;
            }
            return new LaunchParams(root, nls);
        } catch (Throwable t) {
            return null;
        }
    }
}
