package com.rfvp.launcher;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.List;

/**
 * Minimal launcher UI:
 * - Shows imported games as a scrollable grid.
 * - Import: select a directory (SAF), then record a direct path in no-copy mode.
 * - Run: taps a tile -> writes launch.json -> starts GameActivity.
 */
public final class LauncherActivity extends AppCompatActivity implements GameAdapter.Listener {

    private static final String SETTINGS_NAME = "rfvp_settings";
    private static final String TEXT_HIDPI_KEY = "text_hidpi_enabled";
    private static final int MAX_SCAN_DEPTH = 4;
    private static final int MAX_SCAN_DIRS = 20000;
    private static final long SCAN_TIMEOUT_MS = 20000L;

    private static final String ALL_FILES_PROMPTED_KEY = "all_files_prompted";
    /** Last game the user started, so a second launch can skip the library. */
    private static final String LAST_ROOT_KEY = "last_game_root";
    private static final String LAST_NLS_KEY = "last_game_nls";
    /** The only encoding this build ships with; the picker is no longer shown. */
    private static final String DEFAULT_NLS = "gbk";
    /** When true (default) the app boots straight into the last game. */
    private static final String AUTO_LAUNCH_KEY = "auto_launch_last";
    static final String EXTRA_SKIP_AUTO_LAUNCH = "skip_auto_launch";
    static final String EXTRA_OPEN_SAVE_MANAGER = "open_save_manager";

    /** Well known locations scanned on first launch (no folder picker needed). */
    private static final String[] AUTO_IMPORT_DIRS = new String[] {
            "/sdcard/StarWhite",
            "/sdcard/0StarWhite",
            "/sdcard/Download/StarWhite",
            "/sdcard/Games/StarWhite"
    };

    private static final String RESOURCE_GUIDE_URL_1 =
            "https://www.touchgal.pro/80c0f752/resource/96786";
    private static final String RESOURCE_GUIDE_URL_2 =
            "https://www.zfsya.moe/92392.html";
    private static final String AFDIAN_URL =
            "https://ifdian.net/a/luoluo1413";
    private static final String CREDITS_CACHE_KEY = "credits_json_cache";
    private static final String DEFAULT_CREDITS_MESSAGE =
            "感谢支持着哈基落从零做到现在的诸位，\n你们的善意会狠狠变成我开码的动力喵！";
    /** 离线兜底爱发电鸣谢名单（联网后会自动拉取仓库根目录的 credits.json 实时更新） */
    private static final String[] AFDIAN_SUPPORTERS = new String[] {
            "★ TAD",
            "♥ alche",
            "♥ 一位神秘小伙伴"
    };

    private GameLibrary library;
    private GameAdapter adapter;
    private RecyclerView grid;
    private View onboarding;

    private final ActivityResultLauncher<Uri> openTreeLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), this::onImportTreeSelected);

    private final ActivityResultLauncher<String[]> openBundledApkLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onBundledApkPicked);

    private final ActivityResultLauncher<String[]> openSaveFileLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onSaveFilePicked);

    private final ActivityResultLauncher<String> exportSaveZipLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/zip"), this::onSaveExportUriCreated);

    @Nullable
    private File pendingSaveTargetRoot = null;

    private boolean skipAutoLaunchSession = false;
    private boolean bundledApkPrompted = false;

    private final ActivityResultLauncher<String[]> legacyStoragePermissionLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.RequestMultiplePermissions(),
                    result -> {
                        boolean readGranted = Boolean.TRUE.equals(
                                result.get(Manifest.permission.READ_EXTERNAL_STORAGE)
                        );
                        boolean writeGranted = Boolean.TRUE.equals(
                                result.get(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        );

                        if (readGranted && writeGranted) {
                            openTreeLauncher.launch(null);
                        } else {
                            Toast.makeText(
                                    this,
                                    "Storage access is required for no-copy import.",
                                    Toast.LENGTH_LONG
                            ).show();
                        }
                    }
            );

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        skipAutoLaunchSession = getIntent().getBooleanExtra(EXTRA_SKIP_AUTO_LAUNCH, false);
        boolean openSaveManager = getIntent().getBooleanExtra(EXTRA_OPEN_SAVE_MANAGER, false);

        // A game is still running behind us: a standard launch would put the library on top of it.
        // Get out of the way so the session comes back to the front.
        if (!skipAutoLaunchSession && RfvpGameActivity.liveSession() != null) {
            finish();
            return;
        }

        getWindow().setStatusBarColor(0xFFFFFCFD);
        getWindow().setNavigationBarColor(0xFFFFFCFD);
        setContentView(R.layout.activity_launcher);

        TextView versionView = findViewById(R.id.tv_version);
        if (versionView != null) {
            String ver = "";
            try {
                ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Throwable ignored) {
            }
            versionView.setText(ver != null && !ver.isEmpty() ? ("RFVP 系统页 · " + ver) : "RFVP 系统页");
        }

        library = new GameLibrary(this);

        RecyclerView rv = findViewById(R.id.game_grid);
        rv.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(this));
        adapter = new GameAdapter(this);
        adapter.setHasBundledFullCg(SaveManagerHelper.hasBundledFullCg(this));
        rv.setAdapter(adapter);
        grid = rv;
        onboarding = findViewById(R.id.onboarding);

        Button importBtn = findViewById(R.id.btn_import);
        importBtn.setOnClickListener(v -> startImportFlow());

        Button checkUpdateBtn = findViewById(R.id.btn_check_update);
        checkUpdateBtn.setOnClickListener(v -> UpdateChecker.checkManually(this));

        View aboutCreditsBtn = findViewById(R.id.btn_about_credits);
        if (aboutCreditsBtn != null) {
            aboutCreditsBtn.setOnClickListener(v -> showAboutCreditsDialog());
        }

        Button onboardImport = findViewById(R.id.btn_onboard_import);
        onboardImport.setOnClickListener(v -> startImportFlow());
        Button onboardImportApk = findViewById(R.id.btn_onboard_import_apk);
        onboardImportApk.setOnClickListener(v ->
                openBundledApkLauncher.launch(new String[] { "*/*" }));
        Button onboardRescan = findViewById(R.id.btn_onboard_rescan);
        onboardRescan.setOnClickListener(v -> {
            autoImportKnownFolders();
            refresh();
            if (adapter.getItemCount() == 0) {
                bundledApkPrompted = false;
                maybePromptBundledApk();
            }
        });
        Button onboardGetResource = findViewById(R.id.btn_onboard_get_resource);
        onboardGetResource.setOnClickListener(v -> showResourceGuideDialog());

        SwitchCompat textHidpiSwitch = findViewById(R.id.switch_text_hidpi);
        boolean textHidpiEnabled = getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                .getBoolean(TEXT_HIDPI_KEY, false);
        textHidpiSwitch.setChecked(textHidpiEnabled);
        textHidpiSwitch.setOnCheckedChangeListener((buttonView, isChecked) ->
                getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                        .edit()
                        .putBoolean(TEXT_HIDPI_KEY, isChecked)
                        .apply()
        );


        File embeddedDir = new File(getExternalFilesDir(null), "StarWhite");
        if (EmbeddedData.isInstalled(embeddedDir) && !library.hasRootPath(embeddedDir.getAbsolutePath())) {
            try {
                library.addAutoImportedGame(embeddedDir, DEFAULT_NLS);
            } catch (Throwable ignored) {
            }
        }
        refresh();
        if (!maybeExtractEmbeddedData()) {
            autoImportKnownFolders();
            if (adapter.getItemCount() == 0) {
                maybePromptBundledApk();
            }
        }
        if (!skipAutoLaunchSession) {
            maybeAutoLaunchLastGame();
        } else if (openSaveManager) {
            grid.post(() -> openSaveProfilesForRoot(resolveSaveTargetRoot(null)));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (library != null && adapter != null) {
            refresh();
        }
    }

    private void maybePromptBundledApk() {
        if (bundledApkPrompted || isFinishing() || isDestroyed()) {
            return;
        }
        bundledApkPrompted = true;
        new Thread(() -> {
            File apk = EmbeddedData.findBundledApkInCommonDirs();
            if (apk == null) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || adapter.getItemCount() > 0) {
                        return;
                    }
                    showResourceGuideDialog();
                });
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || adapter.getItemCount() > 0) {
                    return;
                }
                String sizeText = android.text.format.Formatter.formatFileSize(this, apk.length());
                new AlertDialog.Builder(this)
                        .setTitle(R.string.apk_import_found_title)
                        .setMessage(getString(R.string.apk_import_found_msg, apk.getName(), sizeText))
                        .setPositiveButton(R.string.apk_import_confirm, (d, w) ->
                                extractFromExternalSource(apk, null))
                        .setNegativeButton(R.string.allfiles_cancel, null)
                        .show();
            });
        }, "scan-bundled-apk").start();
    }

    private void showAboutCreditsDialog() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        View view = getLayoutInflater().inflate(R.layout.dialog_about_credits, null);
        TextView verTv = view.findViewById(R.id.tv_credits_version);
        if (verTv != null) {
            String ver = "";
            try {
                ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Throwable ignored) {
            }
            if (ver != null && !ver.isEmpty()) {
                verTv.setText(ver);
            }
        }

        final TextView msgTv = view.findViewById(R.id.tv_credits_message);
        final View pinnedSection = view.findViewById(R.id.credits_pinned_section);
        final android.widget.LinearLayout pinnedContainer = view.findViewById(R.id.credits_pinned_container);
        final android.widget.LinearLayout container = view.findViewById(R.id.credits_supporters_container);
        final android.widget.ScrollView supportersScroll = view.findViewById(R.id.credits_supporters_scroll);

        final float density = getResources().getDisplayMetrics().density;
        final int maxWidth = (int) (520 * density);
        final int screenWidth = getResources().getDisplayMetrics().widthPixels;
        final int targetWidth = Math.min(maxWidth, (int) (screenWidth * 0.90f));
        final int contentWidthPx = Math.max((int) (260 * density), targetWidth - (int) (52 * density));

        // 1. 先立即用本地缓存或内置兜底名单渲染（零等待、完全离线可用）
        String cachedJson = getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE).getString(CREDITS_CACHE_KEY, null);
        applyCreditsToView(cachedJson, msgTv, pinnedSection, pinnedContainer, container, supportersScroll, contentWidthPx);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(view)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        }

        View afdianBtn = view.findViewById(R.id.btn_credits_afdian);
        if (afdianBtn != null) {
            afdianBtn.setOnClickListener(v -> openExternalUrl(AFDIAN_URL));
        }
        View closeBtn = view.findViewById(R.id.btn_credits_close);
        if (closeBtn != null) {
            closeBtn.setOnClickListener(v -> dialog.dismiss());
        }

        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(
                    targetWidth,
                    android.view.WindowManager.LayoutParams.WRAP_CONTENT
            );
        }

        // 2. 后台静默拉取最新 credits.json（Gitee 优先 -> GitHub 兜底），有新人/置顶自动刷新并缓存
        new Thread(() -> {
            String remoteJson = fetchRemoteCreditsJson();
            if (remoteJson == null || remoteJson.isEmpty()) {
                return;
            }
            getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(CREDITS_CACHE_KEY, remoteJson)
                    .apply();
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed() && dialog.isShowing()) {
                    applyCreditsToView(remoteJson, msgTv, pinnedSection, pinnedContainer, container, supportersScroll, contentWidthPx);
                }
            });
        }, "fetch-credits").start();
    }

    private void applyCreditsToView(
            @Nullable String jsonStr,
            @Nullable TextView msgTv,
            @Nullable View pinnedSection,
            @Nullable android.widget.LinearLayout pinnedContainer,
            @Nullable android.widget.LinearLayout container,
            @Nullable android.widget.ScrollView supportersScroll,
            int maxRowWidthPx
    ) {
        String message = DEFAULT_CREDITS_MESSAGE;
        java.util.List<String> pinned = new java.util.ArrayList<>();
        java.util.List<String> supporters = new java.util.ArrayList<>();
        if (jsonStr != null && !jsonStr.isEmpty()) {
            try {
                org.json.JSONObject obj = new org.json.JSONObject(jsonStr);
                String m = obj.optString("message", "").trim();
                if (!m.isEmpty()) {
                    message = m;
                }
                org.json.JSONArray pArr = obj.optJSONArray("pinned");
                if (pArr != null) {
                    for (int i = 0; i < pArr.length(); i++) {
                        String name = pArr.optString(i, "").trim();
                        if (!name.isEmpty()) {
                            pinned.add(name);
                        }
                    }
                }
                org.json.JSONArray arr = obj.optJSONArray("supporters");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String name = arr.optString(i, "").trim();
                        if (!name.isEmpty()) {
                            supporters.add(name);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (supporters.isEmpty() && pinned.isEmpty()) {
            for (String s : AFDIAN_SUPPORTERS) {
                supporters.add(s);
            }
        }

        if (msgTv != null) {
            msgTv.setText(message);
        }

        float density = getResources().getDisplayMetrics().density;
        if (pinnedSection != null && pinnedContainer != null) {
            if (pinned.isEmpty()) {
                pinnedSection.setVisibility(View.GONE);
            } else {
                pinnedSection.setVisibility(View.VISIBLE);
                populateChipRows(pinnedContainer, pinned, maxRowWidthPx, true);
            }
        }

        if (container != null) {
            int rowCount = populateChipRows(container, supporters, maxRowWidthPx, false);
            if (supportersScroll != null) {
                android.view.ViewGroup.LayoutParams slp = supportersScroll.getLayoutParams();
                int maxRows = pinned.isEmpty() ? 3 : 2;
                slp.height = (rowCount > maxRows)
                        ? (int) ((maxRows == 3 ? 112 : 76) * density)
                        : android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                supportersScroll.setLayoutParams(slp);
            }
        }
    }

    private int populateChipRows(
            android.widget.LinearLayout container,
            java.util.List<String> labels,
            int maxRowWidthPx,
            boolean goldStyle
    ) {
        container.removeAllViews();
        float density = getResources().getDisplayMetrics().density;
        int hPad = (int) ((goldStyle ? 15 : 13) * density);
        int vPad = (int) ((goldStyle ? 7 : 6) * density);
        int gap = (int) (8 * density);

        android.widget.LinearLayout currentRow = null;
        int currentRowWidth = 0;
        int rowCount = 0;
        for (String label : labels) {
            TextView chip = new TextView(this);
            chip.setText(label);
            chip.setTextColor(goldStyle ? 0xFF92400E : 0xFF9D174D);
            chip.setTextSize(goldStyle ? 13.5f : 12.5f);
            chip.setTypeface(chip.getTypeface(), android.graphics.Typeface.BOLD);
            chip.setBackgroundResource(goldStyle ? R.drawable.bg_credit_chip_gold : R.drawable.bg_credit_chip);
            chip.setPadding(hPad, vPad, hPad, vPad);
            chip.measure(
                    View.MeasureSpec.makeMeasureSpec(maxRowWidthPx, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            );
            int chipW = chip.getMeasuredWidth();

            if (currentRow == null || (currentRowWidth > 0 && currentRowWidth + gap + chipW > maxRowWidthPx)) {
                currentRow = new android.widget.LinearLayout(this);
                currentRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
                android.widget.LinearLayout.LayoutParams rlp = new android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                );
                if (rowCount > 0) {
                    rlp.topMargin = gap;
                }
                currentRow.setLayoutParams(rlp);
                container.addView(currentRow);
                currentRowWidth = 0;
                rowCount++;
            }

            android.widget.LinearLayout.LayoutParams clp = new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            );
            if (currentRowWidth > 0) {
                clp.leftMargin = gap;
                currentRowWidth += gap;
            }
            chip.setLayoutParams(clp);
            currentRow.addView(chip);
            currentRowWidth += chipW;
        }
        return rowCount;
    }

    @Nullable
    private static String fetchRemoteCreditsJson() {
        for (String urlStr : UpdateChecker.creditsUrls()) {
            java.net.HttpURLConnection conn = null;
            try {
                java.net.URL url = new java.net.URL(urlStr);
                conn = (java.net.HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(3500);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "WhiteEternity-Android-Credits/1.0");
                if (conn.getResponseCode() != 200) {
                    continue;
                }
                try (java.io.InputStream in = conn.getInputStream();
                     java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
                    byte[] buf = new byte[2048];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > 64 * 1024) {
                            break;
                        }
                        bos.write(buf, 0, n);
                    }
                    String text = bos.toString("UTF-8").trim();
                    if (text.startsWith("{")) {
                        // 校验合法 JSON 且含 supporters 数组
                        org.json.JSONObject obj = new org.json.JSONObject(text);
                        if (obj.optJSONArray("supporters") != null) {
                            return text;
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return null;
    }

    private void showResourceGuideDialog() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.resource_guide_title)
                .setMessage(R.string.resource_guide_msg)
                .setPositiveButton(R.string.resource_guide_site1, (d, w) ->
                        openExternalUrl(RESOURCE_GUIDE_URL_1))
                .setNeutralButton(R.string.resource_guide_site2, (d, w) ->
                        openExternalUrl(RESOURCE_GUIDE_URL_2))
                .setNegativeButton(R.string.resource_guide_later, null)
                .show();
    }

    private void openExternalUrl(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.open_url_failed, e.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void onBundledApkPicked(@Nullable Uri uri) {
        if (uri == null) {
            return;
        }
        extractFromExternalSource(null, uri);
    }

    private void extractFromExternalSource(@Nullable File apkFile, @Nullable Uri pickedUri) {
        final File target = new File(getExternalFilesDir(null), "StarWhite");
        final TextView label = new TextView(this);
        final android.widget.ProgressBar bar = new android.widget.ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        box.addView(label);
        box.addView(bar);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.extract_title)
                .setView(box)
                .setCancelable(false)
                .create();
        dialog.show();

        final long[] lastUiUpdate = new long[] { 0L };
        EmbeddedData.Progress progress = (done, total) -> {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastUiUpdate[0] < 120L && (total <= 0 || done < total)) {
                return;
            }
            lastUiUpdate[0] = now;
            String text = android.text.format.Formatter.formatFileSize(this, done)
                    + (total > 0 ? " / " + android.text.format.Formatter.formatFileSize(this, total) : "");
            int permille = total <= 0 ? 0 : (int) Math.min(1000L, done * 1000L / total);
            runOnUiThread(() -> {
                label.setText(text);
                bar.setProgress(permille);
            });
        };

        new Thread(() -> {
            try {
                if (apkFile != null) {
                    EmbeddedData.extractFromBundledApk(apkFile, target, progress);
                } else if (pickedUri != null) {
                    EmbeddedData.extractFromPickedUri(this, pickedUri, target, progress);
                }
                GameLibrary.ensurePatchAlias(target);
                runOnUiThread(() -> {
                    dialog.dismiss();
                    Toast.makeText(this, R.string.apk_import_done, Toast.LENGTH_SHORT).show();
                    String path = target.getAbsolutePath();
                    getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                            .edit()
                            .putString(LAST_ROOT_KEY, path)
                            .putString(LAST_NLS_KEY, DEFAULT_NLS)
                            .apply();
                    try {
                        LaunchConfig.write(this, path, DEFAULT_NLS);
                        startActivity(new Intent(this, RfvpGameActivity.class));
                        finish();
                    } catch (Exception exc) {
                        Toast.makeText(this, getString(R.string.extract_failed, exc.getMessage()),
                                Toast.LENGTH_LONG).show();
                        autoImportKnownFolders();
                        refresh();
                    }
                });
            } catch (Exception exc) {
                runOnUiThread(() -> {
                    dialog.dismiss();
                    Toast.makeText(this, getString(R.string.extract_failed, exc.getMessage()),
                            Toast.LENGTH_LONG).show();
                });
            }
        }, "import-bundled-apk").start();
    }

    /**
     * 首次启动时解包内置数据（如果 APK 里带了 data.zip）。
     *
     * @return true 表示已经开始解包，调用方不要再立即扫描目录。
     */
    private boolean maybeExtractEmbeddedData() {
        final File target = new File(getExternalFilesDir(null), "StarWhite");
        if (EmbeddedData.isInstalled(target) || !EmbeddedData.hasPayload(this)) {
            return false;
        }

        final TextView label = new TextView(this);
        final android.widget.ProgressBar bar = new android.widget.ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        box.addView(label);
        box.addView(bar);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.extract_title)
                .setView(box)
                .setCancelable(false)
                .create();
        dialog.show();

        new Thread(() -> {
            try {
                EmbeddedData.extract(this, target, (done, total) -> runOnUiThread(() -> {
                    label.setText(android.text.format.Formatter.formatFileSize(this, done)
                            + " / " + android.text.format.Formatter.formatFileSize(this, total));
                    bar.setProgress(total <= 0 ? 0 : (int) (done * 1000L / total));
                }));
                runOnUiThread(() -> {
                    dialog.dismiss();
                    autoImportKnownFolders();
                    refresh();
                });
            } catch (Exception exc) {
                runOnUiThread(() -> {
                    dialog.dismiss();
                    Toast.makeText(this, getString(R.string.extract_failed, exc.getMessage()),
                            Toast.LENGTH_LONG).show();
                });
            }
        }, "embedded-data").start();
        return true;
    }

    /**
     * Skip the library when the user already picked a game once.
     *
     * The game activity is started on top of this one, so quitting the game lands back on the
     * list instead of the home screen.
     */
    private void maybeAutoLaunchLastGame() {
        android.content.SharedPreferences sp = getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE);
        if (!sp.getBoolean(AUTO_LAUNCH_KEY, true)) {
            return;
        }
        String root = sp.getString(LAST_ROOT_KEY, null);
        if (root == null || root.isEmpty()) {
            return;
        }
        java.io.File dir = new java.io.File(root);
        if (!dir.isDirectory()) {
            return;
        }
        String nls = sp.getString(LAST_NLS_KEY, DEFAULT_NLS);
        try {
            LaunchConfig.write(this, root, nls);
            startActivity(new Intent(this, RfvpGameActivity.class));
        } catch (Throwable ignored) {
            // Fall through to the library; the user can pick the game manually.
        }
    }

    /**
     * Pick up a game that was pushed to a well known path, so a fresh install is
     * usable without walking the folder picker.
     */
    private void autoImportKnownFolders() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && !Environment.isExternalStorageManager()) {
            boolean alreadyPrompted = getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                    .getBoolean(ALL_FILES_PROMPTED_KEY, false);
            if (!alreadyPrompted) {
                getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                        .edit()
                        .putBoolean(ALL_FILES_PROMPTED_KEY, true)
                        .apply();
                showAllFilesAccessPrompt();
            }
            return;
        }

        new Thread(() -> {
            boolean changed = false;
            for (String path : AUTO_IMPORT_DIRS) {
                try {
                    File dir = new File(path);
                    if (!dir.isDirectory()) continue;
                    if (library.hasRootPath(dir.getAbsolutePath())) continue;
                    if (GameLibrary.findHcbIn(dir) == null) continue;
                    library.addAutoImportedGame(dir, DEFAULT_NLS);
                    changed = true;
                } catch (Throwable ignored) {
                    // Keep scanning the remaining candidates.
                }
            }
            // Nothing at the well known spots: the archive was probably unpacked somewhere else,
            // so walk the storage once and look for a folder that holds the game data.
            if (!changed) {
                changed = scanStorageForGame();
            }
            if (changed) {
                runOnUiThread(this::refresh);
            }
            runOnUiThread(this::maybeAutoLaunchSingleGame);
        }, "rfvp-autoscan").start();
    }

    /**
     * Walk the shared storage looking for the game data.
     *
     * The APK cannot learn the folder it was installed from (ApplicationInfo.sourceDir points into
     * /data/app), so a search is the only way to find a custom unpack location such as
     * Download/SomeName/StarWhite. Directory listing only: no file is opened, and the walk is
     * bounded by depth, entry count and wall clock so a fresh start never hangs.
     */
    private boolean scanStorageForGame() {
        File root = Environment.getExternalStorageDirectory();
        if (root == null || !root.isDirectory()) {
            return false;
        }
        final TextView status = findViewById(R.id.tv_scan_status);
        if (status != null) {
            runOnUiThread(() -> status.setText(R.string.scan_running));
        }

        ArrayDeque<Object[]> queue = new ArrayDeque<>();
        queue.add(new Object[] { root, 0 });
        int visited = 0;
        long deadline = System.currentTimeMillis() + SCAN_TIMEOUT_MS;
        boolean changed = false;

        while (!queue.isEmpty()) {
            Object[] item = queue.poll();
            File dir = (File) item[0];
            int depth = (Integer) item[1];
            if (++visited > MAX_SCAN_DIRS) break;
            if ((visited & 0x3F) == 0 && System.currentTimeMillis() > deadline) break;

            File[] kids = dir.listFiles();
            if (kids == null) continue;

            if (looksLikeGameDir(kids)) {
                try {
                    String path = dir.getAbsolutePath();
                    if (!library.hasRootPath(path)) {
                        library.addAutoImportedGame(dir, DEFAULT_NLS);
                        changed = true;
                    }
                } catch (Throwable ignored) {
                    // A bad candidate must not stop the search.
                }
            }

            if (depth >= MAX_SCAN_DEPTH) continue;
            for (File kid : kids) {
                if (!kid.isDirectory()) continue;
                String name = kid.getName();
                if (name == null || name.isEmpty() || name.startsWith(".")) continue;
                if (name.equalsIgnoreCase("Android") || name.equalsIgnoreCase("LOST.DIR")) continue;
                queue.add(new Object[] { kid, depth + 1 });
            }
        }

        final boolean found = changed;
        if (status != null) {
            runOnUiThread(() -> status.setText(found ? R.string.scan_found : R.string.scan_none));
        }
        return changed;
    }

    /** A folder holds the game when the script pack or the two big data packs are inside. */
    private static boolean looksLikeGameDir(File[] kids) {
        boolean hasGraphBs = false;
        boolean hasVoice = false;
        for (File kid : kids) {
            if (!kid.isFile()) continue;
            String name = kid.getName().toLowerCase(Locale.ROOT);
            if ((name.endsWith(".bch") || name.endsWith(".hcb") || name.endsWith(".chb"))
                    && kid.length() > 1024L * 1024L) {
                return true;
            }
            if (name.equals("graph_bs.bin")) {
                hasGraphBs = true;
            } else if (name.equals("voice.bin")) {
                hasVoice = true;
            }
        }
        return hasGraphBs && hasVoice;
    }

    /**
     * If the library ends up with exactly one game and the stored last-game path is gone, start it
     * so tapping the icon goes straight into the game.
     */
    private void maybeAutoLaunchSingleGame() {
        if (skipAutoLaunchSession || RfvpGameActivity.liveSession() != null) {
            return;
        }
        android.content.SharedPreferences sp = getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE);
        if (!sp.getBoolean(AUTO_LAUNCH_KEY, true)) {
            return;
        }
        String root = sp.getString(LAST_ROOT_KEY, null);
        if (root != null && !root.isEmpty() && new java.io.File(root).isDirectory()) {
            return; // already handled by maybeAutoLaunchLastGame()
        }
        List<GameEntry> entries = library.load();
        if (entries.size() != 1) {
            return;
        }
        GameEntry only = entries.get(0);
        sp.edit()
                .putString(LAST_ROOT_KEY, only.rootPath)
                .putString(LAST_NLS_KEY, only.nls)
                .apply();
        try {
            LaunchConfig.write(this, only.rootPath, only.nls);
            startActivity(new Intent(this, RfvpGameActivity.class));
        } catch (Throwable ignored) {
            // Stay on the list.
        }
    }

    private void refresh() {
        List<GameEntry> rawEntries = library.load();
        String activeRoot = getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                .getString(LAST_ROOT_KEY, null);
        java.util.LinkedHashMap<String, GameEntry> dedup = new java.util.LinkedHashMap<>();
        for (GameEntry entry : rawEntries) {
            if (entry == null || entry.rootPath == null) continue;
            File dir = new File(entry.rootPath);
            GameLibrary.ensurePatchAlias(dir);
            String key;
            try {
                key = dir.getCanonicalPath();
            } catch (Throwable ignored) {
                key = dir.getAbsolutePath();
            }
            if (!dedup.containsKey(key) || (activeRoot != null && activeRoot.equals(entry.rootPath))) {
                dedup.put(key, entry);
            }
        }
        List<GameEntry> entries = new java.util.ArrayList<>(dedup.values());
        adapter.setActiveRootPath(activeRoot);
        adapter.setItems(entries);
        // No game yet: show the first-run guide instead of an empty grid.
        if (grid != null && onboarding != null) {
            boolean empty = entries.isEmpty();
            onboarding.setVisibility(empty ? View.VISIBLE : View.GONE);
            grid.setVisibility(empty ? View.GONE : View.VISIBLE);
        }
    }

    private void startImportFlow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                showAllFilesAccessPrompt();
                return;
            }
            openTreeLauncher.launch(null);
            return;
        }

        if (!hasLegacyStorageAccess()) {
            legacyStoragePermissionLauncher.launch(new String[] {
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
            });
            return;
        }

        openTreeLauncher.launch(null);
    }

    private boolean hasLegacyStorageAccess() {
        return ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED;
    }

    private void showAllFilesAccessPrompt() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.allfiles_title)
                .setMessage(R.string.allfiles_msg)
                .setPositiveButton(R.string.allfiles_open, (d, w) -> {
                    try {
                        Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                        i.setData(Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Throwable t) {
                        // Fallback to generic all-files access settings.
                        Intent i = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                        startActivity(i);
                    }
                })
                .setNegativeButton(R.string.allfiles_cancel, null)
                .show();
    }

    private void onImportTreeSelected(@Nullable Uri treeUri) {
        if (treeUri == null) {
            return;
        }

        // Persist permission so we can re-import / retry if needed.
        final int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            getContentResolver().takePersistableUriPermission(treeUri, flags);
        } catch (Throwable ignored) {
            // Some providers may not support persistable perms; direct-path import may still work.
        }

        Toast.makeText(this, "Importing...", Toast.LENGTH_SHORT).show();

        new Thread(() -> {
            try {
                GameLibrary.ImportedGameDraft draft = library.importFromTreeUri(treeUri);
                runOnUiThread(() -> addWithDefaultNls(draft));
            } catch (Throwable t) {
                library.cleanupPartialImport();
                runOnUiThread(() -> Toast.makeText(this, "Import failed: " + t.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "rfvp-import").start();
    }

    /**
     * This build targets a single known Chinese localization, so the text encoding is fixed to
     * GBK instead of asking the player to choose one.
     */
    private void addWithDefaultNls(GameLibrary.ImportedGameDraft draft) {
        if (draft == null) return;
        try {
            GameEntry e = library.addImportedGame(draft, DEFAULT_NLS);
            Toast.makeText(this, getString(R.string.toast_imported, e.title), Toast.LENGTH_SHORT).show();
            refresh();
            maybeAutoLaunchSingleGame();
        } catch (Throwable t) {
            library.cleanupPartialImport();
            Toast.makeText(this, getString(R.string.toast_import_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
        }
    }

    private void showNlsPickerThenAdd(GameLibrary.ImportedGameDraft draft) {
        if (draft == null) return;

        final String[] labels = new String[] { "Shift-JIS (sjis)", "GBK (gbk)", "UTF-8 (utf8)" };
        final String[] values = new String[] { "sjis", "gbk", "utf8" };

        final int[] chosen = new int[] { 1 }; // default gbk (Chinese localizations)

        new AlertDialog.Builder(this)
                .setTitle(R.string.nls_title)
                .setSingleChoiceItems(labels, 1, (d, which) -> chosen[0] = which)
                .setPositiveButton(R.string.nls_ok, (d, w) -> {
                    try {
                        GameEntry e = library.addImportedGame(draft, values[Math.max(0, Math.min(chosen[0], values.length - 1))]);
                        Toast.makeText(this, getString(R.string.toast_imported, e.title), Toast.LENGTH_SHORT).show();
                        refresh();
                    } catch (Throwable t) {
                        library.cleanupPartialImport();
                        Toast.makeText(this, getString(R.string.toast_import_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.nls_cancel, (d, w) -> {
                    // Keep behavior deterministic: if user cancels, default to gbk.
                    try {
                        GameEntry e = library.addImportedGame(draft, DEFAULT_NLS);
                        Toast.makeText(this, getString(R.string.toast_imported, e.title), Toast.LENGTH_SHORT).show();
                        refresh();
                    } catch (Throwable t) {
                        library.cleanupPartialImport();
                        Toast.makeText(this, getString(R.string.toast_import_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
                    }
                })
                .setCancelable(false)
                .show();
    }

    @Override
    public void onGameClicked(GameEntry e) {
        try {
            // Remember the choice so the next launch can skip this list.
            getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(LAST_ROOT_KEY, e.rootPath)
                    .putString(LAST_NLS_KEY, e.nls)
                    .apply();

            // Write launch config that native code can read on startup.
            LaunchConfig.write(this, e.rootPath, e.nls);

            Intent it = new Intent(this, RfvpGameActivity.class);
            startActivity(it);
        } catch (Throwable t) {
            Toast.makeText(this, "Failed to start: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onGameLongPressed(GameEntry e) {
        if (e == null) return;

        final String[] labels = new String[] { "Shift-JIS (sjis)", "GBK (gbk)", "UTF-8 (utf8)" };
        final String[] values = new String[] { "sjis", "gbk", "utf8" };

        int initial = 0;
        if ("gbk".equalsIgnoreCase(e.nls)) initial = 1;
        else if ("utf8".equalsIgnoreCase(e.nls)) initial = 2;

        final int[] chosen = new int[] { initial };

        new AlertDialog.Builder(this)
                .setTitle("Change NLS")
                .setSingleChoiceItems(labels, initial, (d, which) -> chosen[0] = which)
                .setPositiveButton(R.string.nls_ok, (d, w) -> {
                    try {
                        String nls = values[Math.max(0, Math.min(chosen[0], values.length - 1))];
                        library.updateGameNls(e.id, nls);
                        Toast.makeText(this, "Updated NLS: " + nls, Toast.LENGTH_SHORT).show();
                        refresh();
                    } catch (Throwable t) {
                        Toast.makeText(this, "Failed: " + t.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.allfiles_cancel, null)
                .show();
    }

    @Override
    public void onGameOpenProfiles(GameEntry e) {
        if (e == null || e.rootPath == null) return;
        Intent it = new Intent(this, SaveProfileActivity.class);
        it.putExtra(SaveProfileActivity.EXTRA_GAME_ROOT, e.rootPath);
        it.putExtra(SaveProfileActivity.EXTRA_GAME_TITLE, e.title);
        it.putExtra(SaveProfileActivity.EXTRA_GAME_NLS, e.nls);
        startActivity(it);
    }

    private void openSaveProfilesForRoot(@Nullable File target) {
        if (target == null || !target.isDirectory()) {
            Toast.makeText(this, R.string.save_mgr_no_game, Toast.LENGTH_LONG).show();
            return;
        }
        String targetPath = target.getAbsolutePath();
        String title = getString(R.string.app_name);
        String nls = getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                .getString(LAST_NLS_KEY, DEFAULT_NLS);
        List<GameEntry> entries = library.load();
        for (GameEntry e : entries) {
            if (e != null && targetPath.equals(e.rootPath)) {
                title = e.title;
                nls = e.nls;
                break;
            }
        }
        Intent it = new Intent(this, SaveProfileActivity.class);
        it.putExtra(SaveProfileActivity.EXTRA_GAME_ROOT, targetPath);
        it.putExtra(SaveProfileActivity.EXTRA_GAME_TITLE, title);
        it.putExtra(SaveProfileActivity.EXTRA_GAME_NLS, nls);
        startActivity(it);
    }

    @Override
    public void onGameUnlockFullCg(GameEntry e) {
        if (e == null || e.rootPath == null) return;
        try {
            SaveProfileManager.ProfileInfo info = SaveProfileManager.ensureAndSwitchFullCgProfile(
                    this, new File(e.rootPath), false);
            Toast.makeText(this, "已切换到独立「" + info.name + "」，手动存档已自动隔离", Toast.LENGTH_SHORT).show();
            refresh();
            onGameOpenProfiles(e);
        } catch (Throwable t) {
            Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onGameImportSave(GameEntry e) {
        if (e == null || e.rootPath == null) return;
        pendingSaveTargetRoot = new File(e.rootPath);
        openSaveFileLauncher.launch(new String[] { "*/*" });
    }

    @Override
    public void onGameExportSave(GameEntry e) {
        if (e == null || e.rootPath == null) return;
        pendingSaveTargetRoot = new File(e.rootPath);
        exportSaveZipLauncher.launch("rfvp_saves_backup.zip");
    }

    @Nullable
    private File resolveSaveTargetRoot(@Nullable File explicitRoot) {
        if (explicitRoot != null && explicitRoot.isDirectory()) {
            return explicitRoot;
        }
        String lastRoot = getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                .getString(LAST_ROOT_KEY, null);
        if (lastRoot != null && !lastRoot.isEmpty()) {
            File dir = new File(lastRoot);
            if (dir.isDirectory()) {
                return dir;
            }
        }
        List<GameEntry> entries = library.load();
        for (GameEntry e : entries) {
            if (e != null && e.rootPath != null) {
                File dir = new File(e.rootPath);
                if (dir.isDirectory()) {
                    return dir;
                }
            }
        }
        File embedded = new File(getExternalFilesDir(null), "StarWhite");
        if (embedded.isDirectory()) {
            return embedded;
        }
        return null;
    }

    private void confirmInstallBundledFullCg(File gameRoot) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.save_mgr_fullcg_confirm_title)
                .setMessage(R.string.save_mgr_fullcg_confirm_msg)
                .setPositiveButton(R.string.save_mgr_fullcg_ok, (d, w) -> {
                    try {
                        SaveManagerHelper.installBundledFullCg(this, gameRoot);
                        Toast.makeText(this, R.string.save_mgr_fullcg_done, Toast.LENGTH_LONG).show();
                        refresh();
                    } catch (Throwable t) {
                        Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.allfiles_cancel, null)
                .show();
    }

    private void onSaveFilePicked(@Nullable Uri uri) {
        if (uri == null) return;
        final File gameRoot = resolveSaveTargetRoot(pendingSaveTargetRoot);
        if (gameRoot == null) {
            Toast.makeText(this, R.string.save_mgr_no_game, Toast.LENGTH_LONG).show();
            return;
        }
        new Thread(() -> {
            try {
                SaveManagerHelper.ImportResult res = SaveManagerHelper.importFromUri(this, uri, gameRoot);
                runOnUiThread(() -> {
                    Toast.makeText(this, res.buildSummary(), Toast.LENGTH_LONG).show();
                    refresh();
                });
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show());
            }
        }, "save-import").start();
    }

    private void onSaveExportUriCreated(@Nullable Uri uri) {
        if (uri == null) return;
        final File gameRoot = resolveSaveTargetRoot(pendingSaveTargetRoot);
        if (gameRoot == null) {
            Toast.makeText(this, R.string.save_mgr_no_game, Toast.LENGTH_LONG).show();
            return;
        }
        new Thread(() -> {
            try {
                int count = SaveManagerHelper.exportSavesToUri(this, uri, gameRoot);
                runOnUiThread(() -> Toast.makeText(this, getString(R.string.save_mgr_export_done, count), Toast.LENGTH_LONG).show());
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show());
            }
        }, "save-export").start();
    }
}
