package com.rfvp.launcher;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 独立的大存档目录与隔离管理页：
 * - 展示该游戏目录下所有大存档（默认手动推进档、全 CG 独立赏析档、自定义新建档）；
 * - 点击任意大存档即时切换激活目录（自动隔离，互不覆盖）；
 * - 右侧直接点击「▶ 从当前存档进入游戏」，以所选大存档启动游戏。
 */
public final class SaveProfileActivity extends AppCompatActivity {

    static final String EXTRA_GAME_ROOT = "game_root";
    static final String EXTRA_GAME_TITLE = "game_title";
    static final String EXTRA_GAME_NLS = "game_nls";

    private static final String SETTINGS_NAME = "rfvp_settings";
    private static final String LAST_ROOT_KEY = "last_game_root";
    private static final String LAST_NLS_KEY = "last_game_nls";

    private File gameRoot;
    private String gameTitle;
    private String gameNls;

    private ProfileAdapter adapter;
    private TextView tvActiveName;
    private TextView tvActiveMeta;
    private Button btnFullCg;
    private Button btnExport;
    private Button btnRestore;

    private final ActivityResultLauncher<String[]> openSaveFileLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onSaveFilePicked);

    private final ActivityResultLauncher<String> exportSaveZipLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/zip"), this::onSaveExportUriCreated);

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String rootPath = getIntent().getStringExtra(EXTRA_GAME_ROOT);
        gameTitle = getIntent().getStringExtra(EXTRA_GAME_TITLE);
        gameNls = getIntent().getStringExtra(EXTRA_GAME_NLS);
        if (gameTitle == null || gameTitle.isEmpty()) {
            gameTitle = getString(R.string.app_name);
        }
        if (gameNls == null || gameNls.isEmpty()) {
            gameNls = "gbk";
        }
        if (rootPath == null || rootPath.isEmpty() || !new File(rootPath).isDirectory()) {
            Toast.makeText(this, R.string.save_mgr_no_game, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        gameRoot = new File(rootPath);

        getWindow().setStatusBarColor(0xFFFFFCFD);
        getWindow().setNavigationBarColor(0xFFFFFCFD);
        setContentView(R.layout.activity_save_profiles);

        TextView tvTitle = findViewById(R.id.tv_profile_game_title);
        if (tvTitle != null) {
            tvTitle.setText(gameTitle);
        }
        tvActiveName = findViewById(R.id.tv_active_profile_name);
        tvActiveMeta = findViewById(R.id.tv_active_profile_meta);
        btnFullCg = findViewById(R.id.btn_profile_fullcg);
        btnExport = findViewById(R.id.btn_profile_export);
        btnRestore = findViewById(R.id.btn_profile_restore);

        Button btnBack = findViewById(R.id.btn_back_launcher);
        if (btnBack != null) {
            btnBack.setOnClickListener(v -> finish());
        }

        Button btnEnter = findViewById(R.id.btn_enter_with_profile);
        if (btnEnter != null) {
            btnEnter.setOnClickListener(v -> launchGameWithActiveProfile());
        }

        if (btnFullCg != null) {
            btnFullCg.setVisibility(SaveManagerHelper.hasBundledFullCg(this) ? View.VISIBLE : View.GONE);
            btnFullCg.setOnClickListener(v -> onClickFullCgProfile());
        }

        Button btnNew = findViewById(R.id.btn_profile_new);
        if (btnNew != null) {
            btnNew.setOnClickListener(v -> showCreateProfileDialog());
        }

        Button btnImport = findViewById(R.id.btn_profile_import);
        if (btnImport != null) {
            btnImport.setOnClickListener(v -> openSaveFileLauncher.launch(new String[] { "*/*" }));
        }

        if (btnExport != null) {
            btnExport.setOnClickListener(v -> {
                String activeName = SaveProfileManager.getActiveProfileName(gameRoot)
                        .replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
                exportSaveZipLauncher.launch("rfvp_" + activeName + ".zip");
            });
        }

        if (btnRestore != null) {
            btnRestore.setOnClickListener(v -> {
                try {
                    SaveManagerHelper.restoreBackup(gameRoot);
                    Toast.makeText(this, R.string.save_mgr_restore_done, Toast.LENGTH_SHORT).show();
                    refreshProfiles();
                } catch (Throwable t) {
                    Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
                }
            });
        }

        RecyclerView rv = findViewById(R.id.rv_profiles);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new ProfileAdapter();
        rv.setAdapter(adapter);

        refreshProfiles();
    }

    private void refreshProfiles() {
        List<SaveProfileManager.ProfileInfo> list = SaveProfileManager.listProfiles(gameRoot);
        adapter.setItems(list);

        SaveProfileManager.ProfileInfo active = null;
        boolean hasFullCgProfile = false;
        for (SaveProfileManager.ProfileInfo p : list) {
            if (p.active) {
                active = p;
            }
            if (SaveProfileManager.ID_FULLCG.equals(p.id)) {
                hasFullCgProfile = true;
            }
        }
        if (active != null) {
            if (tvActiveName != null) {
                tvActiveName.setText(active.name);
            }
            if (tvActiveMeta != null) {
                tvActiveMeta.setText(formatProfileSummary(active));
            }
        }
        if (btnFullCg != null && SaveManagerHelper.hasBundledFullCg(this)) {
            if (active != null && SaveProfileManager.ID_FULLCG.equals(active.id)) {
                btnFullCg.setText("★ 已在全 CG 独立档（点击重置）");
            } else if (hasFullCgProfile) {
                btnFullCg.setText("★ 切换到全 CG 独立档");
            } else {
                btnFullCg.setText("★ 一键创建全 CG 独立档");
            }
        }
        boolean hasSave = SaveManagerHelper.hasAnySaveFiles(gameRoot);
        if (btnExport != null) {
            btnExport.setEnabled(hasSave);
            btnExport.setAlpha(hasSave ? 1.0f : 0.45f);
        }
        if (btnRestore != null) {
            btnRestore.setVisibility(SaveManagerHelper.hasBackup(gameRoot) ? View.VISIBLE : View.GONE);
        }
    }

    private String formatProfileSummary(SaveProfileManager.ProfileInfo p) {
        StringBuilder sb = new StringBuilder();
        if (p.fullCgUnlocked) {
            sb.append("★ 全CG已解锁 · ");
        }
        sb.append(p.slotCount).append(" 个进度槽");
        if (p.hasGlobal) {
            sb.append(" · 已有全局档");
        } else if (p.slotCount == 0) {
            sb.append(" · 空白存档");
        }
        if (p.lastModified > 0L) {
            String t = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                    .format(new Date(p.lastModified));
            sb.append(" · ").append(t);
        }
        return sb.toString();
    }

    private void switchToProfile(SaveProfileManager.ProfileInfo p) {
        if (p == null || p.active) {
            return;
        }
        try {
            SaveProfileManager.switchProfile(gameRoot, p.id);
            Toast.makeText(this, "已切换到：" + p.name, Toast.LENGTH_SHORT).show();
            refreshProfiles();
        } catch (Throwable t) {
            Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
        }
    }

    private void onClickFullCgProfile() {
        String activeId = SaveProfileManager.getActiveProfileId(gameRoot);
        boolean alreadyOnFullCg = SaveProfileManager.ID_FULLCG.equals(activeId);
        if (alreadyOnFullCg) {
            new AlertDialog.Builder(this)
                    .setTitle("重置全 CG 独立档？")
                    .setMessage("仅重新写入「全 CG 赏析档」的全局解锁数据，不会影响你的手动推进存档。")
                    .setPositiveButton("重新写入", (d, w) -> runFullCgSwitch(true))
                    .setNegativeButton(R.string.allfiles_cancel, null)
                    .show();
        } else {
            runFullCgSwitch(false);
        }
    }

    private void runFullCgSwitch(boolean forceRewrite) {
        try {
            SaveProfileManager.ProfileInfo info =
                    SaveProfileManager.ensureAndSwitchFullCgProfile(this, gameRoot, forceRewrite);
            Toast.makeText(this, "已切换到独立「" + info.name + "」，手动存档已自动隔离保护", Toast.LENGTH_LONG).show();
            refreshProfiles();
        } catch (Throwable t) {
            Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
        }
    }

    private void showCreateProfileDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("例如：二周目、PC 导入档、某角色线");
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(this)
                .setTitle("新建空白大存档")
                .setMessage("新建的大存档与现有存档完全隔离，创建后会自动切换到该存档。")
                .setView(input)
                .setPositiveButton("创建并切换", (d, w) -> {
                    String name = input.getText() == null ? "" : input.getText().toString().trim();
                    if (name.isEmpty()) {
                        name = "新建存档 " + new SimpleDateFormat("MMdd-HHmm", Locale.getDefault()).format(new Date());
                    }
                    try {
                        SaveProfileManager.ProfileInfo created =
                                SaveProfileManager.createBlankProfile(gameRoot, name, true);
                        Toast.makeText(this, "已创建并切换到：" + created.name, Toast.LENGTH_SHORT).show();
                        refreshProfiles();
                    } catch (Throwable t) {
                        Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.allfiles_cancel, null)
                .show();
    }

    private void showProfileMoreDialog(SaveProfileManager.ProfileInfo p) {
        boolean isDefault = SaveProfileManager.ID_DEFAULT.equals(p.id);
        String[] actions = isDefault
                ? new String[] { "重命名" }
                : new String[] { "重命名", "删除此大存档" };

        new AlertDialog.Builder(this)
                .setTitle(p.name)
                .setItems(actions, (d, which) -> {
                    if (which == 0) {
                        showRenameDialog(p);
                    } else if (which == 1 && !isDefault) {
                        confirmDeleteProfile(p);
                    }
                })
                .setNegativeButton(R.string.allfiles_cancel, null)
                .show();
    }

    private void showRenameDialog(SaveProfileManager.ProfileInfo p) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(p.name);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(this)
                .setTitle("重命名大存档")
                .setView(input)
                .setPositiveButton(R.string.nls_ok, (d, w) -> {
                    String name = input.getText() == null ? "" : input.getText().toString().trim();
                    if (name.isEmpty()) return;
                    try {
                        SaveProfileManager.renameProfile(gameRoot, p.id, name);
                        refreshProfiles();
                    } catch (Throwable t) {
                        Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.allfiles_cancel, null)
                .show();
    }

    private void confirmDeleteProfile(SaveProfileManager.ProfileInfo p) {
        new AlertDialog.Builder(this)
                .setTitle("删除「" + p.name + "」？")
                .setMessage("该独立存档目录内的进度与全局数据会被永久删除，不会影响其他大存档。")
                .setPositiveButton("确认删除", (d, w) -> {
                    try {
                        SaveProfileManager.deleteProfile(gameRoot, p.id);
                        Toast.makeText(this, "已删除：" + p.name, Toast.LENGTH_SHORT).show();
                        refreshProfiles();
                    } catch (Throwable t) {
                        Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.allfiles_cancel, null)
                .show();
    }

    private void launchGameWithActiveProfile() {
        try {
            getSharedPreferences(SETTINGS_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(LAST_ROOT_KEY, gameRoot.getAbsolutePath())
                    .putString(LAST_NLS_KEY, gameNls)
                    .apply();

            LaunchConfig.write(this, gameRoot.getAbsolutePath(), gameNls);
            Intent it = new Intent(this, RfvpGameActivity.class);
            startActivity(it);
            finish();
        } catch (Throwable t) {
            Toast.makeText(this, "Failed to start: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void onSaveFilePicked(@Nullable Uri uri) {
        if (uri == null) return;
        new Thread(() -> {
            try {
                SaveManagerHelper.ImportResult res = SaveManagerHelper.importFromUri(this, uri, gameRoot);
                runOnUiThread(() -> {
                    Toast.makeText(this, res.buildSummary(), Toast.LENGTH_LONG).show();
                    refreshProfiles();
                });
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show());
            }
        }, "save-profile-import").start();
    }

    private void onSaveExportUriCreated(@Nullable Uri uri) {
        if (uri == null) return;
        new Thread(() -> {
            try {
                int count = SaveManagerHelper.exportSavesToUri(this, uri, gameRoot);
                runOnUiThread(() -> Toast.makeText(this, getString(R.string.save_mgr_export_done, count), Toast.LENGTH_LONG).show());
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this, getString(R.string.save_mgr_failed, String.valueOf(t.getMessage())), Toast.LENGTH_LONG).show());
            }
        }, "save-profile-export").start();
    }

    private final class ProfileAdapter extends RecyclerView.Adapter<ProfileAdapter.VH> {
        private final List<SaveProfileManager.ProfileInfo> items = new ArrayList<>();

        void setItems(List<SaveProfileManager.ProfileInfo> list) {
            items.clear();
            if (list != null) {
                items.addAll(list);
            }
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_save_profile, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            SaveProfileManager.ProfileInfo p = items.get(position);
            holder.name.setText(p.name);
            holder.activeBadge.setVisibility(p.active ? View.VISIBLE : View.GONE);
            holder.cgBadge.setVisibility(p.fullCgUnlocked ? View.VISIBLE : View.GONE);

            String meta = p.slotCount + " 个进度槽" + (p.hasGlobal ? " · 有全局档" : (p.slotCount == 0 ? " · 空白" : ""));
            holder.meta.setText(meta);

            holder.card.setAlpha(p.active ? 1.0f : 0.88f);
            holder.card.setOnClickListener(v -> switchToProfile(p));
            holder.btnMore.setOnClickListener(v -> showProfileMoreDialog(p));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        final class VH extends RecyclerView.ViewHolder {
            final View card;
            final TextView name;
            final TextView activeBadge;
            final TextView cgBadge;
            final TextView meta;
            final Button btnMore;

            VH(@NonNull View itemView) {
                super(itemView);
                card = itemView.findViewById(R.id.layout_profile_card);
                name = itemView.findViewById(R.id.tv_item_profile_name);
                activeBadge = itemView.findViewById(R.id.tv_item_profile_active);
                cgBadge = itemView.findViewById(R.id.tv_item_profile_cg);
                meta = itemView.findViewById(R.id.tv_item_profile_meta);
                btnMore = itemView.findViewById(R.id.btn_item_profile_more);
            }
        }
    }
}
