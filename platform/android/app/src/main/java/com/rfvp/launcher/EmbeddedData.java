package com.rfvp.launcher;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 内置数据包（assets/data.zip）的解包器。
 *
 * APK 里不带数据时这些方法全是空操作，行为和以前一样。
 */
final class EmbeddedData {

    private static final String ASSET = "data.zip";
    private static final String MARKER = "WhiteEternity-CN.chb";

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

    /** 把 assets/data.zip 解到 target（zip 内路径相对 target）。 */
    static void extract(Context ctx, File target, Progress progress) throws IOException {
        AssetManager am = ctx.getAssets();
        long total = payloadBytes(ctx);
        long done = 0;
        byte[] buf = new byte[1 << 16];
        if (!target.isDirectory() && !target.mkdirs()) {
            throw new IOException("无法创建目录 " + target);
        }
        try (InputStream raw = am.open(ASSET);
             ZipInputStream zin = new ZipInputStream(new java.io.BufferedInputStream(raw, 1 << 20))) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                File out = new File(target, entry.getName());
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
                            progress.onProgress(done, total);
                        }
                    }
                }
            }
        }
    }
}
