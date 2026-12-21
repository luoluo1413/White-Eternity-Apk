package com.rfvp.launcher;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 大存档目录隔离管理器：
 * - 当前激活的大存档文件始终位于 <gameRoot>/save/（供 rfvp 引擎零改动直接读写）；
 * - 其余非激活大存档隔离保存在 <gameRoot>/save_profiles/<profileId>/；
 * - 切换大存档时，在引擎未运行状态下原子交换目录，保证手动推进档与全 CG 赏析档彻底隔离、互不覆盖。
 */
final class SaveProfileManager {

    static final String PROFILES_ROOT_DIR = "save_profiles";
    static final String META_FILE_NAME = "profiles.json";

    static final String ID_DEFAULT = "default";
    static final String ID_FULLCG = "fullcg";

    static final String TYPE_DEFAULT = "default";
    static final String TYPE_FULLCG = "fullcg";
    static final String TYPE_CUSTOM = "custom";

    static final String DEFAULT_NAME = "默认存档（手动推进）";
    static final String FULLCG_NAME = "全 CG 赏析档";

    private static final Object LOCK = new Object();

    static final class ProfileInfo {
        final String id;
        final String name;
        final String type;
        final long createdAt;
        final boolean active;
        final boolean fullCgUnlocked;
        final boolean hasGlobal;
        final int slotCount;
        final long lastModified;

        ProfileInfo(String id, String name, String type, long createdAt,
                    boolean active, boolean fullCgUnlocked, boolean hasGlobal,
                    int slotCount, long lastModified) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.createdAt = createdAt;
            this.active = active;
            this.fullCgUnlocked = fullCgUnlocked;
            this.hasGlobal = hasGlobal;
            this.slotCount = slotCount;
            this.lastModified = lastModified;
        }
    }

    private static final class Store {
        String activeId = ID_DEFAULT;
        final List<MetaEntry> entries = new ArrayList<>();
    }

    private static final class MetaEntry {
        String id;
        String name;
        String type;
        long createdAt;

        MetaEntry(String id, String name, String type, long createdAt) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.createdAt = createdAt;
        }
    }

    private SaveProfileManager() {
    }

    static File profilesRoot(File gameRoot) {
        return new File(gameRoot, PROFILES_ROOT_DIR);
    }

    private static File metaFile(File gameRoot) {
        return new File(profilesRoot(gameRoot), META_FILE_NAME);
    }

    private static File stashedDir(File gameRoot, String profileId) {
        return new File(profilesRoot(gameRoot), profileId);
    }

    /** 读取某个大存档当前对应的真实目录（激活档在 save/，非激活档在 save_profiles/<id>/）。 */
    static File resolveProfileDir(File gameRoot, String profileId, String activeId) {
        if (profileId.equals(activeId)) {
            return SaveManagerHelper.saveDir(gameRoot);
        }
        return stashedDir(gameRoot, profileId);
    }

    /** 列出该游戏目录下所有大存档（自动初始化默认档，旧版 save/ 无损纳入默认档）。 */
    static List<ProfileInfo> listProfiles(File gameRoot) {
        synchronized (LOCK) {
            Store store = loadOrInitStore(gameRoot);
            List<ProfileInfo> out = new ArrayList<>(store.entries.size());
            for (MetaEntry e : store.entries) {
                boolean active = e.id.equals(store.activeId);
                File dir = resolveProfileDir(gameRoot, e.id, store.activeId);
                boolean hasGlobal = new File(dir, SaveManagerHelper.GLOBAL_SAVE_NAME).isFile();
                boolean fullCg = SaveManagerHelper.isFullCgUnlockedInDir(dir);
                int slots = SaveManagerHelper.countSlotFilesInDir(dir);
                long mtime = SaveManagerHelper.lastModifiedInDir(dir);
                out.add(new ProfileInfo(
                        e.id, e.name, e.type, e.createdAt,
                        active, fullCg, hasGlobal, slots, mtime
                ));
            }
            return out;
        }
    }

    /** 获取当前激活大存档的显示名称（供系统页卡片展示）。 */
    static String getActiveProfileName(File gameRoot) {
        synchronized (LOCK) {
            if (gameRoot == null || !gameRoot.isDirectory()) {
                return DEFAULT_NAME;
            }
            Store store = loadOrInitStore(gameRoot);
            for (MetaEntry e : store.entries) {
                if (e.id.equals(store.activeId)) {
                    return e.name;
                }
            }
            return DEFAULT_NAME;
        }
    }

    static String getActiveProfileId(File gameRoot) {
        synchronized (LOCK) {
            if (gameRoot == null || !gameRoot.isDirectory()) {
                return ID_DEFAULT;
            }
            return loadOrInitStore(gameRoot).activeId;
        }
    }

    /** 切换当前激活大存档：将当前 save/ 移回旧档位，把目标档位移入 save/。 */
    static void switchProfile(File gameRoot, String targetId) throws IOException {
        synchronized (LOCK) {
            Store store = loadOrInitStore(gameRoot);
            MetaEntry target = findEntry(store, targetId);
            if (target == null) {
                throw new IOException("目标存档不存在：" + targetId);
            }
            if (targetId.equals(store.activeId)) {
                return;
            }
            File root = profilesRoot(gameRoot);
            if (!root.isDirectory() && !root.mkdirs()) {
                throw new IOException("无法创建存档隔离目录");
            }

            File liveSave = SaveManagerHelper.saveDir(gameRoot);
            File oldStash = stashedDir(gameRoot, store.activeId);
            File newStash = stashedDir(gameRoot, targetId);

            // 1. 把当前激活中的 save/ 归档到 save_profiles/<oldActiveId>/
            if (liveSave.isDirectory()) {
                if (oldStash.exists()) {
                    deleteRecursively(oldStash);
                }
                moveDirSafely(liveSave, oldStash);
            } else {
                if (!oldStash.isDirectory()) {
                    //noinspection ResultOfMethodCallIgnored
                    oldStash.mkdirs();
                }
            }

            // 2. 把目标档位 save_profiles/<targetId>/ 移入 save/
            if (newStash.isDirectory()) {
                moveDirSafely(newStash, liveSave);
            } else {
                //noinspection ResultOfMethodCallIgnored
                liveSave.mkdirs();
            }

            // 3. 原子持久化新的 activeId
            store.activeId = targetId;
            saveStore(gameRoot, store);
        }
    }

    /**
     * 创建并切换到隔离的「全 CG 赏析档」：
     * - 绝不覆盖玩家的「默认存档（手动推进）」或其他自定义大存档；
     * - 如果全 CG 独立档尚不存在，自动创建并写入内置全 CG 数据；
     * - 若已存在且 forceRewrite=true，则仅重置全 CG 独立档自身。
     */
    static ProfileInfo ensureAndSwitchFullCgProfile(Context ctx, File gameRoot, boolean forceRewrite) throws IOException {
        synchronized (LOCK) {
            Store store = loadOrInitStore(gameRoot);
            MetaEntry fullEntry = findEntry(store, ID_FULLCG);
            boolean created = false;
            if (fullEntry == null) {
                fullEntry = new MetaEntry(ID_FULLCG, FULLCG_NAME, TYPE_FULLCG, System.currentTimeMillis());
                store.entries.add(fullEntry);
                File stash = stashedDir(gameRoot, ID_FULLCG);
                SaveManagerHelper.installBundledFullCgIntoDir(ctx, stash);
                saveStore(gameRoot, store);
                created = true;
            }

            // 切换到全 CG 独立档（自动把当前手动存档完整归档保存）
            if (!ID_FULLCG.equals(store.activeId)) {
                switchProfile(gameRoot, ID_FULLCG);
            }

            if (!created && forceRewrite) {
                SaveManagerHelper.installBundledFullCgIntoDir(ctx, SaveManagerHelper.saveDir(gameRoot));
            } else if (!SaveManagerHelper.isFullCgUnlocked(gameRoot)) {
                SaveManagerHelper.installBundledFullCgIntoDir(ctx, SaveManagerHelper.saveDir(gameRoot));
            }

            for (ProfileInfo info : listProfiles(gameRoot)) {
                if (ID_FULLCG.equals(info.id)) {
                    return info;
                }
            }
            throw new IOException("无法加载全 CG 独立档");
        }
    }

    /** 新建一个空白独立大存档，可选立即切换过去。 */
    static ProfileInfo createBlankProfile(File gameRoot, String name, boolean switchImmediately) throws IOException {
        synchronized (LOCK) {
            String trimmed = name == null ? "" : name.trim();
            if (trimmed.isEmpty()) {
                throw new IOException("存档名称不能为空");
            }
            Store store = loadOrInitStore(gameRoot);
            String id = "p_" + System.currentTimeMillis();
            while (findEntry(store, id) != null) {
                id = id + "_1";
            }
            File stash = stashedDir(gameRoot, id);
            if (!stash.isDirectory() && !stash.mkdirs()) {
                throw new IOException("无法创建新存档目录");
            }
            store.entries.add(new MetaEntry(id, trimmed, TYPE_CUSTOM, System.currentTimeMillis()));
            saveStore(gameRoot, store);

            if (switchImmediately) {
                switchProfile(gameRoot, id);
            }
            for (ProfileInfo info : listProfiles(gameRoot)) {
                if (id.equals(info.id)) {
                    return info;
                }
            }
            throw new IOException("创建存档失败");
        }
    }

    /** 重命名指定大存档。 */
    static void renameProfile(File gameRoot, String profileId, String newName) throws IOException {
        synchronized (LOCK) {
            String trimmed = newName == null ? "" : newName.trim();
            if (trimmed.isEmpty()) {
                throw new IOException("存档名称不能为空");
            }
            Store store = loadOrInitStore(gameRoot);
            MetaEntry target = findEntry(store, profileId);
            if (target == null) {
                throw new IOException("存档不存在");
            }
            target.name = trimmed;
            saveStore(gameRoot, store);
        }
    }

    /** 删除指定大存档（默认档受保护不可删除；若删除的是当前激活档则自动先切回默认档）。 */
    static void deleteProfile(File gameRoot, String profileId) throws IOException {
        synchronized (LOCK) {
            if (ID_DEFAULT.equals(profileId)) {
                throw new IOException("默认存档受保护，不可删除");
            }
            Store store = loadOrInitStore(gameRoot);
            MetaEntry target = findEntry(store, profileId);
            if (target == null) {
                return;
            }
            if (profileId.equals(store.activeId)) {
                switchProfile(gameRoot, ID_DEFAULT);
                store = loadOrInitStore(gameRoot);
                target = findEntry(store, profileId);
            }
            File stash = stashedDir(gameRoot, profileId);
            if (stash.exists()) {
                deleteRecursively(stash);
            }
            if (target != null) {
                store.entries.remove(target);
            }
            saveStore(gameRoot, store);
        }
    }

    @Nullable
    private static MetaEntry findEntry(Store store, String id) {
        for (MetaEntry e : store.entries) {
            if (e.id.equals(id)) {
                return e;
            }
        }
        return null;
    }

    private static Store loadOrInitStore(File gameRoot) {
        Store store = new Store();
        File mf = metaFile(gameRoot);
        if (mf.isFile()) {
            try {
                String json = readUtf8File(mf);
                JSONObject obj = new JSONObject(json);
                store.activeId = obj.optString("activeId", ID_DEFAULT);
                JSONArray arr = obj.optJSONArray("profiles");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item == null) continue;
                        String id = item.optString("id", "");
                        if (id.isEmpty()) continue;
                        String name = item.optString("name", id);
                        String type = item.optString("type", TYPE_CUSTOM);
                        long createdAt = item.optLong("createdAt", 0L);
                        store.entries.add(new MetaEntry(id, name, type, createdAt));
                    }
                }
            } catch (Throwable ignored) {
                store.entries.clear();
            }
        }

        boolean changed = false;
        if (findEntry(store, ID_DEFAULT) == null) {
            store.entries.add(0, new MetaEntry(ID_DEFAULT, DEFAULT_NAME, TYPE_DEFAULT, System.currentTimeMillis()));
            changed = true;
        }
        if (findEntry(store, store.activeId) == null) {
            store.activeId = ID_DEFAULT;
            changed = true;
        }
        if (changed || !mf.isFile()) {
            try {
                saveStore(gameRoot, store);
            } catch (IOException ignored) {
            }
        }
        return store;
    }

    private static void saveStore(File gameRoot, Store store) throws IOException {
        File root = profilesRoot(gameRoot);
        if (!root.isDirectory() && !root.mkdirs()) {
            throw new IOException("无法创建存档隔离目录");
        }
        JSONObject obj = new JSONObject();
        try {
            obj.put("activeId", store.activeId);
            JSONArray arr = new JSONArray();
            for (MetaEntry e : store.entries) {
                JSONObject item = new JSONObject();
                item.put("id", e.id);
                item.put("name", e.name);
                item.put("type", e.type);
                item.put("createdAt", e.createdAt);
                arr.put(item);
            }
            obj.put("profiles", arr);
        } catch (Throwable t) {
            throw new IOException("序列化存档配置失败", t);
        }

        File mf = metaFile(gameRoot);
        File tmp = new File(root, META_FILE_NAME + ".tmp");
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp))) {
            out.write(obj.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("写入存档配置失败", t);
        }
        if (mf.exists() && !mf.delete()) {
            // ignore, try rename
        }
        if (!tmp.renameTo(mf)) {
            copyFile(tmp, mf);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static void moveDirSafely(@NonNull File src, @NonNull File dst) throws IOException {
        if (!src.exists()) {
            return;
        }
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("无法创建目录：" + parent.getAbsolutePath());
        }
        if (src.renameTo(dst)) {
            return;
        }
        copyDirRecursively(src, dst);
        deleteRecursively(src);
    }

    private static void copyDirRecursively(File src, File dst) throws IOException {
        if (!dst.isDirectory() && !dst.mkdirs()) {
            throw new IOException("无法创建目录：" + dst.getAbsolutePath());
        }
        File[] children = src.listFiles();
        if (children == null) return;
        for (File f : children) {
            File target = new File(dst, f.getName());
            if (f.isDirectory()) {
                copyDirRecursively(f, target);
            } else if (f.isFile()) {
                copyFile(f, target);
            }
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(src), 1 << 16);
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dst), 1 << 16)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursively(c);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static String readUtf8File(File f) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                baos.write(buf, 0, n);
            }
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }
}
