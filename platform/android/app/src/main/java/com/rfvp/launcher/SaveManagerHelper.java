package com.rfvp.launcher;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.Nullable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 通用 FVP / rfvp 存档管理工具（全系列 FAVORITE 移植可零改动复用）：
 * - 一键解锁内置全 CG（assets/fullcg/rfvp_global.bin），自动备份原全局档；
 * - 从本地导入单个 rfvp_global.bin 或存档 .zip 包（SAF 免权限）；
 * - 导出当前 save/ 目录为 .zip 备份；
 * - 一键恢复最近一次自动备份（rfvp_global.bin.bak）。
 *
 * 注意：所有读写操作均应在引擎未启动前（LauncherActivity 阶段）执行，
 * 避免与运行中引擎 onPause 写回的全局存档冲突。
 */
final class SaveManagerHelper {

    static final String FULLCG_ASSET = "fullcg/rfvp_global.bin";
    static final String SAVE_DIR_NAME = "save";
    static final String GLOBAL_SAVE_NAME = "rfvp_global.bin";
    static final String GLOBAL_SAVE_BAK = "rfvp_global.bin.bak";
    static final String FULLCG_MARKER = ".fullcg_unlocked";

    private static final byte[] RFVG_MAGIC = "RFVG".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] RFVS_MAGIC = "RFVS".getBytes(StandardCharsets.US_ASCII);
    private static final long MAX_SINGLE_FILE_BYTES = 64L * 1024L * 1024L;

    private SaveManagerHelper() {
    }

    static boolean hasBundledFullCg(Context ctx) {
        try (InputStream is = ctx.getAssets().open(FULLCG_ASSET)) {
            return is != null;
        } catch (IOException ignored) {
            return false;
        }
    }

    static File saveDir(File gameRoot) {
        return new File(gameRoot, SAVE_DIR_NAME);
    }

    static File globalSaveFile(File gameRoot) {
        return new File(saveDir(gameRoot), GLOBAL_SAVE_NAME);
    }

    static File globalBackupFile(File gameRoot) {
        return new File(saveDir(gameRoot), GLOBAL_SAVE_BAK);
    }

    static boolean hasBackup(File gameRoot) {
        return globalBackupFile(gameRoot).isFile();
    }

    /** 判断指定游戏目录当前是否已解锁全 CG（标记文件或高全局解锁数检测）。 */
    static boolean isFullCgUnlocked(File gameRoot) {
        return isFullCgUnlockedInDir(saveDir(gameRoot));
    }

    static boolean isFullCgUnlockedInDir(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return false;
        }
        File global = new File(dir, GLOBAL_SAVE_NAME);
        if (!global.isFile()) {
            return false;
        }
        if (new File(dir, FULLCG_MARKER).isFile()) {
            return true;
        }
        return countNonNilVolatileGlobals(global) >= 800;
    }

    static int countSlotFilesInDir(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return 0;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return 0;
        }
        int count = 0;
        for (File f : files) {
            if (f.isFile() && isSafeSlotFileName(f.getName())) {
                count++;
            }
        }
        return count;
    }

    static long lastModifiedInDir(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return 0L;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return 0L;
        }
        long latest = 0L;
        for (File f : files) {
            if (f.isFile() && !f.getName().endsWith(".tmp") && !f.getName().startsWith(".")) {
                if (f.lastModified() > latest) {
                    latest = f.lastModified();
                }
            }
        }
        return latest;
    }

    private static int countNonNilVolatileGlobals(File f) {
        if (!f.isFile() || f.length() < 32) {
            return 0;
        }
        try (InputStream in = new BufferedInputStream(new FileInputStream(f), 1 << 15)) {
            byte[] hdr = new byte[14];
            if (readFully(in, hdr) < 14) return 0;
            int ver = (hdr[0] & 0xFF) | ((hdr[1] & 0xFF) << 8);
            if (ver != 1) return 0;
            long len = 0;
            for (int i = 0; i < 8; i++) {
                len |= ((long) (hdr[6 + i] & 0xFF)) << (8 * i);
            }
            if (len <= 0 || len > 16384) return 0;
            int nonNil = 0;
            byte[] buf4 = new byte[4];
            byte[] buf8 = new byte[8];
            for (long i = 0; i < len; i++) {
                if (readFully(in, buf4) < 4) return nonNil;
                int tag = (buf4[0] & 0xFF) | ((buf4[1] & 0xFF) << 8)
                        | ((buf4[2] & 0xFF) << 16) | ((buf4[3] & 0xFF) << 24);
                if (tag == 0) {
                    // Nil
                } else if (tag == 1) {
                    nonNil++;
                } else if (tag == 2 || tag == 3) {
                    if (readFully(in, buf4) < 4) return nonNil;
                    nonNil++;
                } else if (tag == 4 || tag == 5) {
                    if (readFully(in, buf8) < 8) return nonNil;
                    long slen = 0;
                    for (int k = 0; k < 8; k++) slen |= ((long) (buf8[k] & 0xFF)) << (8 * k);
                    if (slen < 0 || slen > 65536) return nonNil;
                    long skipBytes = slen + (tag == 5 ? 4 : 0);
                    while (skipBytes > 0) {
                        long s = in.skip(skipBytes);
                        if (s <= 0) return nonNil;
                        skipBytes -= s;
                    }
                    nonNil++;
                } else {
                    return nonNil;
                }
            }
            return nonNil;
        } catch (IOException ignored) {
            return 0;
        }
    }

    private static int readFully(InputStream in, byte[] dst) throws IOException {
        int off = 0;
        while (off < dst.length) {
            int n = in.read(dst, off, dst.length - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    static boolean hasAnySaveFiles(File gameRoot) {
        return hasAnySaveFilesInDir(saveDir(gameRoot));
    }

    static boolean hasAnySaveFilesInDir(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return false;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return false;
        }
        for (File f : files) {
            if (f.isFile() && !f.getName().endsWith(".tmp") && !f.getName().startsWith(".")) {
                return true;
            }
        }
        return false;
    }

    /** 将 APK 内置的 assets/fullcg/rfvp_global.bin 写入指定 save 目录，写入前自动备份原档。 */
    static void installBundledFullCgIntoDir(Context ctx, File dir) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("无法创建存档目录：" + dir.getAbsolutePath());
        }
        File target = new File(dir, GLOBAL_SAVE_NAME);
        File tmp = new File(dir, GLOBAL_SAVE_NAME + ".tmp");

        try (InputStream in = ctx.getAssets().open(FULLCG_ASSET)) {
            copyStreamToFile(in, tmp, MAX_SINGLE_FILE_BYTES);
        } catch (IOException exc) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw exc;
        }

        if (!hasFooterMagic(tmp, RFVG_MAGIC)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("内置全 CG 存档格式校验失败（缺少 RFVG 标记）");
        }

        backupIfExists(target, new File(dir, GLOBAL_SAVE_BAK));
        replaceAtomically(tmp, target);
        try {
            //noinspection ResultOfMethodCallIgnored
            new File(dir, FULLCG_MARKER).createNewFile();
        } catch (IOException ignored) {
        }
    }

    /** 将 APK 内置的 assets/fullcg/rfvp_global.bin 写入游戏 save 目录，写入前自动备份原档。 */
    static void installBundledFullCg(Context ctx, File gameRoot) throws IOException {
        installBundledFullCgIntoDir(ctx, ensureSaveDir(gameRoot));
    }

    /** 恢复最近一次自动备份的全局存档。 */
    static void restoreBackup(File gameRoot) throws IOException {
        File dir = saveDir(gameRoot);
        File bak = new File(dir, GLOBAL_SAVE_BAK);
        if (!bak.isFile()) {
            throw new IOException("未找到可恢复的备份文件");
        }
        if (!hasFooterMagic(bak, RFVG_MAGIC)) {
            throw new IOException("备份文件已损坏（缺少 RFVG 标记）");
        }
        File target = new File(dir, GLOBAL_SAVE_NAME);
        File tmp = new File(dir, GLOBAL_SAVE_NAME + ".tmp");
        copyFile(bak, tmp);
        replaceAtomically(tmp, target);
        //noinspection ResultOfMethodCallIgnored
        new File(dir, FULLCG_MARKER).delete();
    }

    static final class ImportResult {
        final int importedCount;
        final boolean convertedOriginalSaveBin;
        final int skippedOriginalSlots;

        ImportResult(int importedCount, boolean convertedOriginalSaveBin, int skippedOriginalSlots) {
            this.importedCount = importedCount;
            this.convertedOriginalSaveBin = convertedOriginalSaveBin;
            this.skippedOriginalSlots = skippedOriginalSlots;
        }

        String buildSummary() {
            StringBuilder sb = new StringBuilder();
            if (convertedOriginalSaveBin && importedCount == 1) {
                sb.append("已转换并导入原版 PC 全局档 save.bin（全 CG / 回想 / 音乐已生效）");
            } else if (convertedOriginalSaveBin) {
                sb.append("已成功导入 ").append(importedCount).append(" 个存档（含原版 PC save.bin 自动转换）");
            } else {
                sb.append("已成功导入 ").append(importedCount).append(" 个存档文件");
            }
            if (skippedOriginalSlots > 0) {
                sb.append("；另有 ").append(skippedOriginalSlots)
                  .append(" 个原版 PC 进度槽 s*.bin 因引擎虚拟机格式不兼容已跳过");
            }
            return sb.toString();
        }
    }

    /**
     * 从用户通过 SAF 选择的文件导入存档：
     * - 支持原版 PC FVP 全局存档 save.bin（自动读取当前游戏 .chb/.hcb 头部并实时转换为 rfvp_global.bin）
     * - 支持单个 rfvp_global.bin（校验 RFVG 尾部与载荷长度）
     * - 支持单个 rfvp_s*.bin 进度槽（校验 RFVS 尾部，自动规范小写文件名）
     * - 支持 .zip 压缩包（自动兼容 UTF-8 与 Windows GBK 中文路径，自动识别 rfvp_*.bin 与原版 save.bin）
     */
    static ImportResult importFromUri(Context ctx, Uri uri, File gameRoot) throws IOException {
        File dir = ensureSaveDir(gameRoot);
        String name = EmbeddedData.queryDisplayName(ctx, uri);
        String trimmedName = name == null ? "" : name.trim();
        String lower = trimmedName.toLowerCase(Locale.ROOT);

        if (lower.endsWith(".zip")) {
            return importZip(ctx, uri, gameRoot, dir);
        }

        // 先拷到临时文件并校验魔数
        File tmp = new File(dir, "import_check.tmp");
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IOException("无法读取所选文件");
            }
            copyStreamToFile(in, tmp, MAX_SINGLE_FILE_BYTES);
        } catch (IOException exc) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw exc;
        }

        // 也允许用户没带 .zip 后缀的 ZIP 压缩包（PK 头）
        if (startsWithZipMagic(tmp)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return importZip(ctx, uri, gameRoot, dir);
        }

        if (hasFooterMagic(tmp, RFVG_MAGIC)) {
            File target = new File(dir, GLOBAL_SAVE_NAME);
            backupIfExists(target, new File(dir, GLOBAL_SAVE_BAK));
            replaceAtomically(tmp, target);
            return new ImportResult(1, false, 0);
        }

        if (hasFooterMagic(tmp, RFVS_MAGIC) && isSafeSlotFileName(lower)) {
            File target = new File(dir, lower);
            replaceAtomically(tmp, target);
            return new ImportResult(1, false, 0);
        }

        // 尝试按原版 PC FVP 全局存档 (save.bin) 直接转换导入
        if (tryConvertOriginalSaveBin(tmp, gameRoot, dir)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return new ImportResult(1, true, 0);
        }

        //noinspection ResultOfMethodCallIgnored
        tmp.delete();
        if (isOriginalPcSlotFileName(lower)) {
            throw new IOException("检测到原版 PC 进度槽（" + trimmedName
                    + "）：原版 FVP 与 rfvp 虚拟机快照格式不兼容，暂不支持直接导入单个进度槽；请导入原版 save.bin（保留全 CG/回想/音乐）或 rfvp_s*.bin");
        }
        throw new IOException("所选文件不是有效的存档（支持原版 PC 的 save.bin、rfvp_global.bin 或存档 .zip 包）");
    }

    /** 将游戏 save/ 目录下的所有 rfvp 存档打包导出到用户指定的 SAF URI。 */
    static int exportSavesToUri(Context ctx, Uri uri, File gameRoot) throws IOException {
        File dir = saveDir(gameRoot);
        if (!dir.isDirectory()) {
            throw new IOException("当前游戏还没有任何存档");
        }
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            throw new IOException("当前游戏还没有任何存档");
        }

        int count = 0;
        try (OutputStream rawOut = ctx.getContentResolver().openOutputStream(uri);
             ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(rawOut, 1 << 16))) {
            if (rawOut == null) {
                throw new IOException("无法写入目标文件");
            }
            byte[] buf = new byte[1 << 16];
            for (File f : files) {
                if (!f.isFile()) {
                    continue;
                }
                String fn = f.getName();
                if (fn.endsWith(".tmp") || fn.endsWith(".bak")) {
                    continue;
                }
                zos.putNextEntry(new ZipEntry(fn));
                try (InputStream fis = new BufferedInputStream(new FileInputStream(f), 1 << 16)) {
                    int n;
                    while ((n = fis.read(buf)) > 0) {
                        zos.write(buf, 0, n);
                    }
                }
                zos.closeEntry();
                count++;
            }
        }
        if (count == 0) {
            throw new IOException("未找到可导出的存档文件");
        }
        return count;
    }

    private static ImportResult importZip(Context ctx, Uri uri, File gameRoot, File saveDir) throws IOException {
        try {
            return importZipWithCharset(ctx, uri, gameRoot, saveDir, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException utf8Malformed) {
            // Windows 压缩包常使用 GBK (CP936) 编码中文目录名，自动回退 GBK 重试
            return importZipWithCharset(ctx, uri, gameRoot, saveDir, Charset.forName("GBK"));
        }
    }

    private static ImportResult importZipWithCharset(
            Context ctx, Uri uri, File gameRoot, File saveDir, Charset charset) throws IOException {
        int imported = 0;
        int skippedOrigSlots = 0;
        boolean convertedOrigSaveBin = false;
        boolean hasRfvpGlobal = false;
        File pendingOrigSaveBin = null;
        try (InputStream raw = ctx.getContentResolver().openInputStream(uri);
             ZipInputStream zis = new ZipInputStream(new BufferedInputStream(raw, 1 << 16), charset)) {
            if (raw == null) {
                throw new IOException("无法读取压缩包");
            }
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String baseName = extractSafeBaseName(entry.getName());
                if (baseName == null) {
                    continue;
                }
                String lowerBase = baseName.toLowerCase(Locale.ROOT);
                boolean isGlobal = GLOBAL_SAVE_NAME.equals(lowerBase);
                boolean isSlot = isSafeSlotFileName(lowerBase);
                boolean isOrigSaveBin = "save.bin".equals(lowerBase);
                if (!isGlobal && !isSlot && !isOrigSaveBin) {
                    if (isOriginalPcSlotFileName(lowerBase)) {
                        skippedOrigSlots++;
                    }
                    continue;
                }

                File tmp = new File(saveDir, lowerBase + ".tmp");
                try {
                    copyStreamToFile(zis, tmp, MAX_SINGLE_FILE_BYTES);
                    if (isOrigSaveBin) {
                        if (pendingOrigSaveBin != null) {
                            //noinspection ResultOfMethodCallIgnored
                            pendingOrigSaveBin.delete();
                        }
                        pendingOrigSaveBin = tmp;
                        continue;
                    }
                    byte[] expectedMagic = isGlobal ? RFVG_MAGIC : RFVS_MAGIC;
                    if (!hasFooterMagic(tmp, expectedMagic)) {
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                        continue;
                    }
                    File target = new File(saveDir, lowerBase);
                    if (isGlobal) {
                        backupIfExists(target, new File(saveDir, GLOBAL_SAVE_BAK));
                        hasRfvpGlobal = true;
                    }
                    replaceAtomically(tmp, target);
                    imported++;
                } catch (IOException exc) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                    throw exc;
                }
            }
        }
        if (pendingOrigSaveBin != null) {
            try {
                if (!hasRfvpGlobal && tryConvertOriginalSaveBin(pendingOrigSaveBin, gameRoot, saveDir)) {
                    imported++;
                    convertedOrigSaveBin = true;
                }
            } finally {
                //noinspection ResultOfMethodCallIgnored
                pendingOrigSaveBin.delete();
            }
        }
        if (imported == 0) {
            if (skippedOrigSlots > 0) {
                throw new IOException("压缩包中仅找到 " + skippedOrigSlots
                        + " 个原版 PC 进度槽（s*.bin），未包含 save.bin 或 rfvp 存档；原版单槽进度暂不兼容，请确保打包了原版 save.bin");
            }
            throw new IOException("压缩包中未找到有效存档（支持原版 PC 的 save.bin 或 rfvp_*.bin）");
        }
        return new ImportResult(imported, convertedOrigSaveBin, skippedOrigSlots);
    }

    /**
     * 将原版 Windows FVP 引擎全局存档 save.bin 直接转换为 rfvp_global.bin 并写入 save/。
     * 通过读取当前游戏 .chb/.hcb 文件头动态获取全局变量数量，适用于所有 FAVORITE FVP 作品。
     */
    private static boolean tryConvertOriginalSaveBin(File saveBinFile, File gameRoot, File saveDir) {
        final int READED_TEXT_U32S = 0x800000 / 4 / 8; // 262,144 u32s
        final int READED_TEXT_BYTES = READED_TEXT_U32S * 4; // 1,048,576 bytes (0x100000)

        File hcb = GameLibrary.findHcbIn(gameRoot);
        if (hcb == null || !hcb.isFile()) {
            return false;
        }

        int nvCnt;
        int vCnt;
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(hcb, "r")) {
            byte[] b4 = new byte[4];
            if (raf.read(b4) != 4) return false;
            long sysOff = u32le(b4, 0);
            if (sysOff <= 4 || sysOff + 8 > raf.length()) return false;
            raf.seek(sysOff + 4);
            byte[] b4c = new byte[4];
            if (raf.read(b4c) != 4) return false;
            nvCnt = u16le(b4c, 0);
            vCnt = u16le(b4c, 2);
        } catch (IOException ignored) {
            return false;
        }

        if (vCnt <= 0 || vCnt > 16384) {
            return false;
        }
        long globalsBytes = (long) vCnt * 8L;
        long minSize = globalsBytes + 24L + READED_TEXT_BYTES + 256L;
        long fileLen = saveBinFile.length();
        if (fileLen < minSize || fileLen > MAX_SINGLE_FILE_BYTES) {
            return false;
        }

        byte[] data = new byte[(int) fileLen];
        try (InputStream in = new BufferedInputStream(new FileInputStream(saveBinFile), 1 << 16)) {
            if (readFully(in, data) != data.length) return false;
        } catch (IOException ignored) {
            return false;
        }

        // 校验全局变量区 tag 字节是否符合 FVP save.bin 特征
        int validTags = 0;
        for (int i = 0; i < vCnt; i++) {
            int tag = data[i * 8] & 0xFF;
            if (tag <= 3) validTags++;
        }
        if (validTags < (int) (vCnt * 0.95)) {
            return false;
        }

        int metaOff = (int) globalsBytes;
        int thumbW = (int) u32le(data, metaOff + 12);
        int thumbH = (int) u32le(data, metaOff + 16);
        if (thumbW <= 0 || thumbW > 1920 || thumbH <= 0 || thumbH > 1080) {
            thumbW = 160;
            thumbH = 90;
        }

        int flagsOff = metaOff + 24 + READED_TEXT_BYTES;
        int nonZeroFlags = 0;
        for (int i = 0; i < 256; i++) {
            if (data[flagsOff + i] != 0) nonZeroFlags++;
        }

        java.io.ByteArrayOutputStream payload = new java.io.ByteArrayOutputStream(READED_TEXT_BYTES + vCnt * 8 + 128);
        try {
            // version=1, non_volatile_global_count, volatile_global_count
            writeU16le(payload, 1);
            writeU16le(payload, nvCnt);
            writeU16le(payload, vCnt);

            // volatile_globals: Vec<Variant>
            writeU64le(payload, vCnt);
            for (int i = 0; i < vCnt; i++) {
                int off = i * 8;
                int tag = data[off] & 0xFF;
                if (tag == 1) {
                    writeU32le(payload, 1);
                } else if (tag == 2 || tag == 3) {
                    writeU32le(payload, tag);
                    payload.write(data, off + 4, 4);
                } else {
                    writeU32le(payload, 0);
                }
            }

            // flags: StableHashMap<u8, u8>
            writeU64le(payload, nonZeroFlags);
            for (int i = 0; i < 256; i++) {
                int val = data[flagsOff + i] & 0xFF;
                if (val != 0) {
                    payload.write(i);
                    payload.write(val);
                }
            }

            // readed_text: 清空已读位图，避免导入他人全通档后自己推剧情 Ctrl 乱跳过
            writeU64le(payload, READED_TEXT_U32S);
            byte[] zeros = new byte[4096];
            int remain = READED_TEXT_BYTES;
            while (remain > 0) {
                int chunk = Math.min(zeros.length, remain);
                payload.write(zeros, 0, chunk);
                remain -= chunk;
            }

            // thumb_w, thumb_h, cursor_idx, render_flag, is_first_frame, close_immediate, sys_fontface_id
            writeU32le(payload, thumbW);
            writeU32le(payload, thumbH);
            writeU32le(payload, 0);
            writeU32le(payload, 0);
            payload.write(1);
            payload.write(0);
            writeU32le(payload, -2);

            // current_font_name
            byte[] fontBytes = "MS Gothic".getBytes(StandardCharsets.UTF_8);
            writeU64le(payload, fontBytes.length);
            payload.write(fontBytes);

            byte[] payloadBytes = payload.toByteArray();
            File outTmp = new File(saveDir, GLOBAL_SAVE_NAME + ".tmp");
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(outTmp), 1 << 16)) {
                out.write(payloadBytes);
                byte[] foot = new byte[8];
                int plen = payloadBytes.length;
                foot[0] = (byte) (plen & 0xFF);
                foot[1] = (byte) ((plen >>> 8) & 0xFF);
                foot[2] = (byte) ((plen >>> 16) & 0xFF);
                foot[3] = (byte) ((plen >>> 24) & 0xFF);
                System.arraycopy(RFVG_MAGIC, 0, foot, 4, 4);
                out.write(foot);
            }
            if (!hasFooterMagic(outTmp, RFVG_MAGIC)) {
                //noinspection ResultOfMethodCallIgnored
                outTmp.delete();
                return false;
            }
            File target = new File(saveDir, GLOBAL_SAVE_NAME);
            backupIfExists(target, new File(saveDir, GLOBAL_SAVE_BAK));
            replaceAtomically(outTmp, target);
            //noinspection ResultOfMethodCallIgnored
            new File(saveDir, FULLCG_MARKER).delete();
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static int u16le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32le(byte[] b, int off) {
        return ((long) (b[off] & 0xFF))
                | ((long) (b[off + 1] & 0xFF) << 8)
                | ((long) (b[off + 2] & 0xFF) << 16)
                | ((long) (b[off + 3] & 0xFF) << 24);
    }

    private static void writeU16le(OutputStream out, int v) throws IOException {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
    }

    private static void writeU32le(OutputStream out, int v) throws IOException {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    private static void writeU64le(OutputStream out, long v) throws IOException {
        for (int i = 0; i < 8; i++) {
            out.write((int) ((v >>> (8 * i)) & 0xFF));
        }
    }

    @Nullable
    private static String extractSafeBaseName(@Nullable String entryName) {
        if (entryName == null || entryName.isEmpty() || entryName.contains("..")) {
            return null;
        }
        String normalized = entryName.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String base = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        if (base.isEmpty() || base.contains("..")) {
            return null;
        }
        return base;
    }

    private static boolean isSafeSlotFileName(@Nullable String name) {
        if (name == null) {
            return false;
        }
        return name.toLowerCase(Locale.ROOT).matches("rfvp_s\\d{1,4}\\.bin");
    }

    private static boolean isOriginalPcSlotFileName(@Nullable String name) {
        if (name == null) {
            return false;
        }
        return name.toLowerCase(Locale.ROOT).matches("s\\d{1,4}\\.bin");
    }

    private static File ensureSaveDir(File gameRoot) throws IOException {
        File dir = saveDir(gameRoot);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("无法创建存档目录：" + dir.getAbsolutePath());
        }
        return dir;
    }

    private static void backupIfExists(File src, File bak) throws IOException {
        if (src.isFile()) {
            File tmpBak = new File(bak.getParentFile(), bak.getName() + ".tmp");
            copyFile(src, tmpBak);
            replaceAtomically(tmpBak, bak);
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(src), 1 << 16)) {
            copyStreamToFile(in, dst, MAX_SINGLE_FILE_BYTES);
        }
    }

    private static void copyStreamToFile(InputStream in, File dst, long maxBytes) throws IOException {
        byte[] buf = new byte[1 << 16];
        long total = 0;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dst), 1 << 16)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("文件体积超出限制");
                }
                out.write(buf, 0, n);
            }
        }
    }

    private static void replaceAtomically(File tmp, File target) throws IOException {
        if (target.exists() && !target.delete()) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("无法覆盖旧存档文件：" + target.getName());
        }
        if (!tmp.renameTo(target)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("写入存档文件失败：" + target.getName());
        }
    }

    private static boolean startsWithZipMagic(File f) {
        if (f.length() < 4) {
            return false;
        }
        byte[] head = new byte[4];
        try (InputStream in = new FileInputStream(f)) {
            int n = in.read(head);
            return n == 4 && head[0] == 0x50 && head[1] == 0x4B;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static boolean hasFooterMagic(File f, byte[] magic) {
        long len = f.length();
        if (len < 8) {
            return false;
        }
        byte[] foot = new byte[8];
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            raf.seek(len - 8);
            raf.readFully(foot);
            if (foot[4] != magic[0] || foot[5] != magic[1] || foot[6] != magic[2] || foot[7] != magic[3]) {
                return false;
            }
            long payloadLen = u32le(foot, 0);
            return payloadLen > 0 && payloadLen + 8L <= len;
        } catch (IOException ignored) {
            return false;
        }
    }
}
