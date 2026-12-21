package com.rfvp.launcher;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.format.Formatter;
import android.util.Log;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Domestic-first in-app updater for the lightweight (~51 MB) APK.
 *
 * Checks Gitee first (direct connection in mainland China) and falls back to GitHub.
 * Installing a newer lightweight APK with the same package name and signing key
 * preserves both extracted game data and saves.
 */
final class UpdateChecker {

    private static final String TAG = "RFVP_UPDATE";
    private static final String SETTINGS_NAME = "rfvp_settings";
    private static final String IGNORED_VERSION_KEY = "ignored_update_version_code";
    private static final String UPDATE_DIR_NAME = "updates";
    private static final String UPDATE_FILE_NAME = "update.apk";
    private static final String UPDATE_TMP_NAME = "update.apk.tmp";
    private static final String USER_AGENT = "WhiteEternity-Android-Updater/1.0";
    private static final int MAX_REDIRECTS = 8;

    private static final String[] VERSION_URLS = new String[] {
            "https://gitee.com/luoluo1413/White-Eternity-Apk/raw/main/version.json",
            "https://raw.githubusercontent.com/luoluo1413/White-Eternity-Apk/main/version.json"
    };

    static String[] creditsUrls() {
        String[] out = new String[VERSION_URLS.length];
        for (int i = 0; i < VERSION_URLS.length; i++) {
            out[i] = VERSION_URLS[i].replace("version.json", "credits.json");
        }
        return out;
    }

    private static volatile boolean checkedThisProcess = false;
    private static volatile UpdateInfo pendingUpdateAfterPermission = null;

    private UpdateChecker() {}

    static final class UpdateInfo {
        final long versionCode;
        final String versionName;
        final long apkSizeBytes;
        final String sha256;
        final String changelog;
        final List<String> apkUrls;

        UpdateInfo(
                long versionCode,
                String versionName,
                long apkSizeBytes,
                String sha256,
                String changelog,
                List<String> apkUrls) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.apkSizeBytes = apkSizeBytes;
            this.sha256 = sha256;
            this.changelog = changelog;
            this.apkUrls = apkUrls;
        }
    }

    /** Silent check run at most once per process launch; stays quiet on errors or up-to-date. */
    static void checkSilently(@NonNull AppCompatActivity activity) {
        if (checkedThisProcess) {
            return;
        }
        checkedThisProcess = true;
        runCheck(activity, true);
    }

    /** Manual check triggered from a button; always reports result and ignores skipped version. */
    static void checkManually(@NonNull AppCompatActivity activity) {
        Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show();
        runCheck(activity, false);
    }

    private static void runCheck(@NonNull AppCompatActivity activity, boolean silent) {
        final long currentVersionCode = getCurrentVersionCode(activity);
        final SharedPreferences prefs = activity.getSharedPreferences(SETTINGS_NAME, AppCompatActivity.MODE_PRIVATE);
        final long ignoredVersionCode = prefs.getLong(IGNORED_VERSION_KEY, -1L);
        final File cacheDir = activity.getCacheDir();

        new Thread(() -> {
            cleanupTmpFiles(cacheDir);
            UpdateInfo info = fetchLatestUpdateInfo();
            if (info == null) {
                if (!silent) {
                    runIfAlive(activity, () ->
                            Toast.makeText(activity, R.string.update_check_failed, Toast.LENGTH_SHORT).show());
                }
                return;
            }

            if (info.versionCode <= currentVersionCode || info.apkUrls.isEmpty()) {
                safeDelete(new File(new File(cacheDir, UPDATE_DIR_NAME), UPDATE_FILE_NAME));
                if (!silent) {
                    runIfAlive(activity, () ->
                            Toast.makeText(activity, R.string.update_latest, Toast.LENGTH_SHORT).show());
                }
                return;
            }

            if (silent && info.versionCode == ignoredVersionCode) {
                return;
            }

            runIfAlive(activity, () -> showUpdateDialog(activity, info));
        }, "rfvp-update-check").start();
    }

    private static long getCurrentVersionCode(@NonNull AppCompatActivity activity) {
        try {
            PackageInfo pi = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            return pi.getLongVersionCode();
        } catch (Exception e) {
            Log.w(TAG, "getPackageInfo failed", e);
            return 0L;
        }
    }

    /** Called from Activity.onResume() to continue immediately after the user grants install permission. */
    static void resumePendingUpdateIfAllowed(@NonNull AppCompatActivity activity) {
        UpdateInfo pending = pendingUpdateAfterPermission;
        if (pending == null) {
            return;
        }
        if (activity.getPackageManager().canRequestPackageInstalls()) {
            pendingUpdateAfterPermission = null;
            startDownload(activity, pending);
        }
    }

    private static void cleanupTmpFiles(@NonNull File cacheDir) {
        File dir = new File(cacheDir, UPDATE_DIR_NAME);
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(".tmp")) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    private static boolean isCachedApkValid(@NonNull File apkFile, @NonNull UpdateInfo info) {
        if (!apkFile.isFile() || apkFile.length() <= 0L) {
            return false;
        }
        if (info.apkSizeBytes > 0L && apkFile.length() != info.apkSizeBytes) {
            return false;
        }
        if (info.sha256.isEmpty()) {
            return false;
        }
        try (InputStream in = new java.io.FileInputStream(apkFile)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                digest.update(buf, 0, n);
            }
            return toHexLower(digest.digest()).equals(info.sha256);
        } catch (Exception e) {
            Log.w(TAG, "isCachedApkValid failed: " + e.getMessage());
            return false;
        }
    }

    @Nullable
    private static UpdateInfo fetchLatestUpdateInfo() {
        for (String url : VERSION_URLS) {
            HttpURLConnection conn = null;
            try {
                conn = openWithRedirects(url, 6000, 8000);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    Log.w(TAG, "version.json HTTP " + code + " from " + url);
                    continue;
                }
                String body = readUtf8(conn.getInputStream());
                UpdateInfo parsed = parseUpdateInfo(body);
                if (parsed != null) {
                    return parsed;
                }
            } catch (Exception e) {
                Log.w(TAG, "version.json fetch failed from " + url + ": " + e.getMessage());
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return null;
    }

    @Nullable
    private static UpdateInfo parseUpdateInfo(@NonNull String jsonText) {
        try {
            JSONObject obj = new JSONObject(jsonText);
            long versionCode = obj.optLong("version_code", -1L);
            if (versionCode <= 0L) {
                return null;
            }
            String versionName = obj.optString("version_name", "v" + versionCode).trim();
            long apkSizeBytes = Math.max(0L, obj.optLong("apk_size_bytes", 0L));
            String sha256 = obj.optString("sha256", "").trim().toLowerCase(Locale.ROOT);
            String changelog = obj.optString("changelog", "").trim();

            List<String> urls = new ArrayList<>();
            JSONArray arr = obj.optJSONArray("apk_urls");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String u = arr.optString(i, "").trim();
                    if (!u.isEmpty()) {
                        urls.add(u);
                    }
                }
            }
            return new UpdateInfo(versionCode, versionName, apkSizeBytes, sha256, changelog, urls);
        } catch (Exception e) {
            Log.w(TAG, "parseUpdateInfo failed: " + e.getMessage());
            return null;
        }
    }

    private static void showUpdateDialog(@NonNull AppCompatActivity activity, @NonNull UpdateInfo info) {
        String sizeText = info.apkSizeBytes > 0L
                ? Formatter.formatFileSize(activity, info.apkSizeBytes)
                : "51 MB";
        String footer = activity.getString(R.string.update_found_footer, sizeText);
        String msg = info.changelog.isEmpty()
                ? footer
                : info.changelog + "\n\n" + footer;

        new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.update_found_title, info.versionName))
                .setMessage(msg)
                .setPositiveButton(R.string.update_now, (d, w) -> beginUpdateFlow(activity, info))
                .setNegativeButton(R.string.update_later, null)
                .setNeutralButton(R.string.update_ignore, (d, w) ->
                        activity.getSharedPreferences(SETTINGS_NAME, AppCompatActivity.MODE_PRIVATE)
                                .edit()
                                .putLong(IGNORED_VERSION_KEY, info.versionCode)
                                .apply())
                .show();
    }

    private static void beginUpdateFlow(@NonNull AppCompatActivity activity, @NonNull UpdateInfo info) {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            pendingUpdateAfterPermission = info;
            showInstallPermissionDialog(activity);
            return;
        }
        pendingUpdateAfterPermission = null;
        startDownload(activity, info);
    }

    private static void showInstallPermissionDialog(@NonNull AppCompatActivity activity) {
        new AlertDialog.Builder(activity)
                .setTitle("需要允许安装应用")
                .setMessage("请在系统设置中允许「星辰恋曲的白色永恒」安装未知应用，开启后返回游戏即可自动继续覆盖安装（保留游戏本体、存档与 Album）。")
                .setPositiveButton("去设置", (d, w) -> {
                    Intent settingsIntent = new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + activity.getPackageName()));
                    settingsIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    activity.startActivity(settingsIntent);
                })
                .setNegativeButton(R.string.update_later, (d, w) -> pendingUpdateAfterPermission = null)
                .show();
    }

    private static void startDownload(@NonNull AppCompatActivity activity, @NonNull UpdateInfo info) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final TextView statusLabel = new TextView(activity);
        statusLabel.setText(R.string.update_downloading_init);
        final ProgressBar bar = new ProgressBar(
                activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setIndeterminate(true);

        int pad = (int) (24 * activity.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        box.addView(statusLabel);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = (int) (12 * activity.getResources().getDisplayMetrics().density);
        box.addView(bar, barLp);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.update_downloading_title, info.versionName))
                .setView(box)
                .setCancelable(false)
                .setNegativeButton(R.string.allfiles_cancel, (d, w) -> {
                    cancelled.set(true);
                    Toast.makeText(activity, R.string.update_cancelled, Toast.LENGTH_SHORT).show();
                })
                .create();
        dialog.show();

        final File cacheDir = activity.getCacheDir();
        new Thread(() -> {
            File updateDir = new File(cacheDir, UPDATE_DIR_NAME);
            if (!updateDir.exists() && !updateDir.mkdirs()) {
                runIfAlive(activity, () -> {
                    dialog.dismiss();
                    Toast.makeText(
                            activity,
                            activity.getString(R.string.update_download_failed, "无法创建缓存目录"),
                            Toast.LENGTH_LONG).show();
                });
                return;
            }

            File tmpFile = new File(updateDir, UPDATE_TMP_NAME);
            File finalFile = new File(updateDir, UPDATE_FILE_NAME);
            if (finalFile.exists()) {
                runIfAlive(activity, () -> {
                    bar.setIndeterminate(true);
                    statusLabel.setText(R.string.update_verifying);
                });
                if (isCachedApkValid(finalFile, info)) {
                    runIfAlive(activity, () -> {
                        dialog.dismiss();
                        launchInstaller(activity, finalFile);
                    });
                    return;
                }
                safeDelete(finalFile);
            }
            String lastError = "所有更新源均不可用";

            for (int i = 0; i < info.apkUrls.size(); i++) {
                if (cancelled.get()) {
                    safeDelete(tmpFile);
                    return;
                }
                String url = info.apkUrls.get(i);
                HttpURLConnection conn = null;
                try {
                    if (i > 0) {
                        runIfAlive(activity, () -> {
                            bar.setIndeterminate(true);
                            statusLabel.setText("正在切换备用更新源…");
                        });
                    }
                    conn = openWithRedirects(url, 15000, 30000);
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) {
                        lastError = "HTTP " + code;
                        Log.w(TAG, "APK HTTP " + code + " from " + url);
                        continue;
                    }

                    long contentLen = conn.getContentLengthLong();
                    long expectedSize = info.apkSizeBytes > 0L ? info.apkSizeBytes : contentLen;
                    long total = expectedSize > 0L ? expectedSize : contentLen;

                    safeDelete(tmpFile);
                    long downloaded = 0L;
                    long lastUiUpdate = 0L;
                    byte[] buf = new byte[64 * 1024];
                    int attempt = 0;
                    final int maxAttempts = 3;
                    boolean downloadComplete = false;
                    boolean fatalHttp = false;

                    while (attempt < maxAttempts) {
                        attempt++;
                        if (attempt > 1) {
                            conn.disconnect();
                            String rangeHeader = downloaded > 0L ? ("bytes=" + downloaded + "-") : null;
                            conn = openWithRedirects(url, 15000, 30000, rangeHeader);
                            code = conn.getResponseCode();
                            if (code == HttpURLConnection.HTTP_PARTIAL && downloaded > 0L) {
                                // Resume appending from existing tmpFile
                            } else if (code >= 200 && code < 300) {
                                // Server ignored Range; restart cleanly from 0
                                safeDelete(tmpFile);
                                downloaded = 0L;
                                long retryLen = conn.getContentLengthLong();
                                if (expectedSize <= 0L && retryLen > 0L) {
                                    expectedSize = retryLen;
                                    total = retryLen;
                                }
                            } else {
                                lastError = "HTTP " + code;
                                Log.w(TAG, "APK retry HTTP " + code + " from " + url);
                                fatalHttp = (code >= 400 && code < 500 && code != 408 && code != 429);
                                break;
                            }
                        }

                        boolean append = (attempt > 1 && code == HttpURLConnection.HTTP_PARTIAL && downloaded > 0L);
                        try (InputStream in = conn.getInputStream();
                             FileOutputStream out = new FileOutputStream(tmpFile, append)) {
                            int n;
                            while ((n = in.read(buf)) != -1) {
                                if (cancelled.get()) {
                                    safeDelete(tmpFile);
                                    return;
                                }
                                out.write(buf, 0, n);
                                downloaded += n;

                                long now = SystemClock.uptimeMillis();
                                if (now - lastUiUpdate >= 120L || (total > 0L && downloaded >= total)) {
                                    lastUiUpdate = now;
                                    final long doneSnap = downloaded;
                                    final long totalSnap = total;
                                    runIfAlive(activity, () -> {
                                        if (totalSnap > 0L) {
                                            bar.setIndeterminate(false);
                                            bar.setProgress((int) Math.min(1000L, doneSnap * 1000L / totalSnap));
                                            statusLabel.setText(
                                                    Formatter.formatFileSize(activity, doneSnap)
                                                            + " / "
                                                            + Formatter.formatFileSize(activity, totalSnap));
                                        } else {
                                            bar.setIndeterminate(true);
                                            statusLabel.setText(Formatter.formatFileSize(activity, doneSnap));
                                        }
                                    });
                                }
                            }
                            out.flush();
                        } catch (IOException ioEx) {
                            Log.w(TAG, "APK stream interrupted (attempt " + attempt + "/" + maxAttempts
                                    + ", got " + downloaded + "/" + expectedSize + "): " + ioEx.getMessage());
                            if (attempt >= maxAttempts) {
                                throw ioEx;
                            }
                            continue;
                        }

                        if (expectedSize <= 0L || downloaded == expectedSize) {
                            downloadComplete = true;
                            break;
                        }
                        if (downloaded > expectedSize) {
                            // Corrupted/oversized stream; restart from 0 next attempt
                            Log.w(TAG, "APK oversized (" + downloaded + " > " + expectedSize + "), restarting");
                            safeDelete(tmpFile);
                            downloaded = 0L;
                        } else {
                            Log.w(TAG, "APK early EOF (attempt " + attempt + "/" + maxAttempts
                                    + ", got " + downloaded + "/" + expectedSize + "), resuming");
                        }
                    }

                    if (fatalHttp) {
                        safeDelete(tmpFile);
                        continue;
                    }
                    if (!downloadComplete) {
                        safeDelete(tmpFile);
                        lastError = "下载不完整 ("
                                + Formatter.formatFileSize(activity, downloaded)
                                + " / "
                                + Formatter.formatFileSize(activity, expectedSize) + ")";
                        Log.w(TAG, "Incomplete APK from " + url + ": " + downloaded + "/" + expectedSize);
                        continue;
                    }

                    if (!info.sha256.isEmpty()) {
                        runIfAlive(activity, () -> {
                            bar.setIndeterminate(true);
                            statusLabel.setText(R.string.update_verifying);
                        });
                        String actualHash = computeSha256(tmpFile);
                        if (!actualHash.equals(info.sha256)) {
                            safeDelete(tmpFile);
                            String gotShort = actualHash.length() >= 8 ? actualHash.substring(0, 8) : actualHash;
                            String expShort = info.sha256.length() >= 8 ? info.sha256.substring(0, 8) : info.sha256;
                            lastError = "SHA-256 校验不一致 (" + gotShort + "≠" + expShort + ")";
                            Log.w(TAG, "SHA-256 mismatch from " + url + ": got=" + actualHash
                                    + " expected=" + info.sha256 + " size=" + tmpFile.length());
                            continue;
                        }
                    }

                    safeDelete(finalFile);
                    if (!tmpFile.renameTo(finalFile)) {
                        safeDelete(tmpFile);
                        lastError = "保存安装包失败";
                        continue;
                    }

                    runIfAlive(activity, () -> {
                        dialog.dismiss();
                        launchInstaller(activity, finalFile);
                    });
                    return;
                } catch (Exception e) {
                    safeDelete(tmpFile);
                    lastError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    Log.w(TAG, "APK download failed from " + url + ": " + lastError);
                } finally {
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
            }

            if (cancelled.get()) {
                return;
            }
            final String errText = lastError;
            runIfAlive(activity, () -> {
                dialog.dismiss();
                Toast.makeText(
                        activity,
                        activity.getString(R.string.update_download_failed, errText),
                        Toast.LENGTH_LONG).show();
            });
        }, "rfvp-update-download").start();
    }

    private static void launchInstaller(@NonNull AppCompatActivity activity, @NonNull File apkFile) {
        try {
            if (!activity.getPackageManager().canRequestPackageInstalls()) {
                showInstallPermissionDialog(activity);
                return;
            }
            Uri uri = FileProvider.getUriForFile(
                    activity, activity.getPackageName() + ".fileprovider", apkFile);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "launchInstaller failed", e);
            Toast.makeText(
                    activity,
                    activity.getString(R.string.update_install_error, e.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private static HttpURLConnection openWithRedirects(
            @NonNull String startUrl, int connectTimeoutMs, int readTimeoutMs) throws IOException {
        return openWithRedirects(startUrl, connectTimeoutMs, readTimeoutMs, null);
    }

    private static HttpURLConnection openWithRedirects(
            @NonNull String startUrl,
            int connectTimeoutMs,
            int readTimeoutMs,
            @Nullable String rangeHeader) throws IOException {
        String current = startUrl;
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("Pragma", "no-cache");
            if (rangeHeader != null && !rangeHeader.isEmpty()) {
                conn.setRequestProperty("Range", rangeHeader);
            }
            conn.connect();

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("Redirect without Location header");
                }
                current = new URL(new URL(current), location).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private static String readUtf8(@NonNull InputStream in) throws IOException {
        try (InputStream src = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = src.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > 1024 * 1024) {
                    throw new IOException("version.json too large");
                }
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static String computeSha256(@NonNull File file) throws IOException {
        try (InputStream in = new java.io.FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                digest.update(buf, 0, n);
            }
            return toHexLower(digest.digest());
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("SHA-256 failed", e);
        }
    }

    private static String toHexLower(@NonNull byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    private static void safeDelete(@NonNull File file) {
        if (file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static void runIfAlive(@NonNull AppCompatActivity activity, @NonNull Runnable task) {
        activity.runOnUiThread(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) {
                task.run();
            }
        });
    }
}
