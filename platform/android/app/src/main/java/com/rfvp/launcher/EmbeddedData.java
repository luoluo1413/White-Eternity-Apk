package com.rfvp.launcher;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import androidx.annotation.Nullable;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * 内置数据包（assets/data.zip）及外部完整包 APK 的解包器。
 *
 * APK 里不带数据时内置检测是空操作；若外部目录存在包含 assets/data.zip 的完整包 APK，
 * 可由轻量化版一键提取资源到应用专属目录，无需安装 >2 GB 大包。
 */
final class EmbeddedData {

    private static final String ASSET = "data.zip";
    private static final String OUTER_ASSET_PATH = "assets/data.zip";
    private static final String MARKER = "WhiteEternity-CN.chb";
    private static final long MIN_BUNDLED_APK_BYTES = 100L * 1024L * 1024L;

    private static final String[] COMMON_APK_DIRS = new String[] {
            "/sdcard/Download",
            "/sdcard",
            "/sdcard/Downloads",
            "/sdcard/Documents",
            "/sdcard/123云盘",
            "/sdcard/123CloudDisk",
            "/sdcard/QuarkDownloads",
            "/sdcard/QQBrowser",
            "/sdcard/BaiduNetdisk"
    };

    interface Progress {
        void onProgress(long done, long total);
    }

    private EmbeddedData() {
    }

    static boolean hasPayload(Context ctx) {
        try {
            String[] list = ctx.getAssets().list("");
            if (list == null) {
                return false;
            }
            for (String n : list) {
                if (ASSET.equals(n)) {
                    return true;
                }
            }
        } catch (IOException ignored) {
            // 没有 assets 目录就当没有数据包
        }
        return false;
    }

    static boolean isInstalled(File target) {
        return new File(target, MARKER).isFile();
    }

    static long payloadBytes(Context ctx) {
        try (AssetFileDescriptor fd = ctx.getAssets().openFd(ASSET)) {
            return fd.getLength();
        } catch (IOException exc) {
            return 0L;
        }
    }

    /** 把 APK 内置的 assets/data.zip 解到 target（zip 内路径相对 target）。 */
    static void extract(Context ctx, File target, Progress progress) throws IOException {
        AssetManager am = ctx.getAssets();
        long total = payloadBytes(ctx);
        try (InputStream raw = am.open(ASSET)) {
            extractFromZipStream(raw, total, target, progress);
        }
    }

    /** 扫描常见下载目录，寻找包含 assets/data.zip 的完整版 APK。 */
    @Nullable
    static File findBundledApkInCommonDirs() {
        for (String dirPath : COMMON_APK_DIRS) {
            File dir = new File(dirPath);
            if (!dir.isDirectory()) {
                continue;
            }
            File[] children = dir.listFiles();
            if (children == null) {
                continue;
            }
            for (File f : children) {
                if (isBundledApkFile(f)) {
                    return f;
                }
            }
        }
        return null;
    }

    /** 检查本地文件是否为包含 assets/data.zip 的完整直装包 APK。 */
    static boolean isBundledApkFile(File f) {
        if (f == null || !f.isFile() || f.length() < MIN_BUNDLED_APK_BYTES) {
            return false;
        }
        String lower = f.getName().toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".apk")) {
            return false;
        }
        try (ZipFile zf = new ZipFile(f)) {
            return zf.getEntry(OUTER_ASSET_PATH) != null;
        } catch (IOException ignored) {
            return false;
        }
    }

    /** 从本地完整版 APK 文件中直接读取 assets/data.zip 并解压到 target。 */
    static void extractFromBundledApk(File apkFile, File target, Progress progress) throws IOException {
        try (ZipFile zf = new ZipFile(apkFile)) {
            ZipEntry dataEntry = zf.getEntry(OUTER_ASSET_PATH);
            if (dataEntry == null) {
                throw new IOException("所选 APK 中未找到游戏资源包 (assets/data.zip)");
            }
            long total = dataEntry.getSize();
            try (InputStream raw = zf.getInputStream(dataEntry)) {
                extractFromZipStream(raw, total, target, progress);
            }
        }
    }

    /** 从用户通过系统文件选择器选中的 URI（完整包 APK 或独立 data.zip）解压游戏资源到 target。 */
    static void extractFromPickedUri(Context ctx, Uri uri, File target, Progress progress) throws IOException {
        String displayName = queryDisplayName(ctx, uri);
        boolean looksLikeApk = displayName != null
                && displayName.toLowerCase(Locale.ROOT).endsWith(".apk");
        boolean looksLikeZip = displayName != null
                && displayName.toLowerCase(Locale.ROOT).endsWith(".zip");

        try (ParcelFileDescriptor pfd = ctx.getContentResolver().openFileDescriptor(uri, "r")) {
            if (pfd == null) {
                throw new IOException("无法读取所选文件");
            }
            long fileSize = Math.max(0L, pfd.getStatSize());
            if (looksLikeZip && !looksLikeApk) {
                try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor())) {
                    extractFromZipStream(fis, fileSize, target, progress);
                    return;
                }
            }

            try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor());
                 ZipInputStream outer = new ZipInputStream(new BufferedInputStream(fis, 1 << 20))) {
                ZipEntry entry;
                while ((entry = outer.getNextEntry()) != null) {
                    if (OUTER_ASSET_PATH.equals(entry.getName())) {
                        long total = entry.getSize() > 0 ? entry.getSize() : fileSize;
                        extractFromZipStream(outer, total, target, progress);
                        return;
                    }
                }
            }
        }
        throw new IOException("所选文件中未找到游戏资源包 (assets/data.zip)");
    }

    @Nullable
    static String queryDisplayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    return c.getString(idx);
                }
            }
        } catch (Throwable ignored) {
        }
        return uri.getLastPathSegment();
    }

    private static void extractFromZipStream(
            InputStream rawZipStream,
            long totalBytes,
            File target,
            Progress progress
    ) throws IOException {
        if (!target.isDirectory() && !target.mkdirs()) {
            throw new IOException("无法创建目录 " + target);
        }
        String targetCanonical = target.getCanonicalPath() + File.separator;
        byte[] buf = new byte[1 << 16];
        long done = 0;

        ZipInputStream zin = new ZipInputStream(new BufferedInputStream(rawZipStream, 1 << 20));
        ZipEntry entry;
        while ((entry = zin.getNextEntry()) != null) {
            File out = new File(target, entry.getName());
            String outCanonical = out.getCanonicalPath();
            if (!outCanonical.startsWith(targetCanonical)
                    && !outCanonical.equals(target.getCanonicalPath())) {
                throw new IOException("非法压缩包路径: " + entry.getName());
            }
            if (entry.isDirectory()) {
                //noinspection ResultOfMethodCallIgnored
                out.mkdirs();
                continue;
            }
            File parent = out.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("无法创建目录 " + parent);
            }
            try (OutputStream os = new FileOutputStream(out)) {
                int n;
                while ((n = zin.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    done += n;
                    if (progress != null) {
                        progress.onProgress(done, totalBytes);
                    }
                }
            }
        }
    }
}
