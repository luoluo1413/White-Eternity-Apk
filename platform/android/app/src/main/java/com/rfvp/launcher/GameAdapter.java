package com.rfvp.launcher;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public final class GameAdapter extends RecyclerView.Adapter<GameAdapter.Holder> {

    public interface Listener {
        void onGameClicked(GameEntry e);
        void onGameLongPressed(GameEntry e);
        void onGameOpenProfiles(GameEntry e);
        void onGameUnlockFullCg(GameEntry e);
        void onGameImportSave(GameEntry e);
        void onGameExportSave(GameEntry e);
    }

    private final Listener listener;
    private final List<GameEntry> items = new ArrayList<>();
    @Nullable
    private String activeRootPath = null;
    @Nullable
    private String expandedRootPath = null;
    private boolean hasBundledFullCg = false;

    public GameAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setHasBundledFullCg(boolean bundled) {
        this.hasBundledFullCg = bundled;
    }

    public void setActiveRootPath(@Nullable String rootPath) {
        this.activeRootPath = rootPath;
    }

    public void setExpandedRootPath(@Nullable String rootPath) {
        this.expandedRootPath = rootPath;
        notifyDataSetChanged();
    }

    public void setItems(List<GameEntry> newItems) {
        items.clear();
        if (newItems != null) {
            items.addAll(newItems);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_game, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        GameEntry e = items.get(position);
        holder.title.setText(e.title);

        String rawPath = e.rootPath == null ? "" : e.rootPath;
        File rootFile = new File(rawPath);

        boolean isActive = activeRootPath != null && activeRootPath.equals(rawPath);
        if (holder.badge != null) {
            holder.badge.setVisibility(isActive ? View.VISIBLE : View.GONE);
            if (isActive) {
                holder.badge.setText("● 当前使用");
            }
        }

        String activeProfileName = rawPath.isEmpty()
                ? SaveProfileManager.DEFAULT_NAME
                : SaveProfileManager.getActiveProfileName(rootFile);
        boolean fullCgUnlocked = !rawPath.isEmpty() && SaveManagerHelper.isFullCgUnlocked(rootFile);
        if (holder.cgStatus != null) {
            if (fullCgUnlocked) {
                holder.cgStatus.setText("★ 当前档：" + activeProfileName);
                holder.cgStatus.setTextColor(0xFFD97706);
            } else {
                holder.cgStatus.setText("当前档：" + activeProfileName);
                holder.cgStatus.setTextColor(0xFF475569);
            }
        }

        boolean isInternal = rawPath.contains("/Android/data/");
        String sourceTag = isInternal ? "内置数据" : "外部目录";
        boolean hasSave = !rawPath.isEmpty() && SaveManagerHelper.hasAnySaveFiles(rootFile);
        String meta = sourceTag + " · " + e.nls + (hasSave ? " · 已有存档" : " · 暂无存档");
        holder.nls.setText(meta);

        if (holder.path != null) {
            String displayPath = rawPath.replace("/storage/emulated/0/", "/sdcard/");
            holder.path.setText(displayPath);
        }

        boolean isExpanded = expandedRootPath != null && expandedRootPath.equals(rawPath);
        if (holder.saveDrawer != null) {
            holder.saveDrawer.setVisibility(isExpanded ? View.VISIBLE : View.GONE);
        }
        if (holder.manageBtn != null) {
            holder.manageBtn.setText(isExpanded ? "收起 ▴" : "管理 ▾");
            holder.manageBtn.setOnClickListener(v -> {
                if (isExpanded) {
                    expandedRootPath = null;
                } else {
                    expandedRootPath = rawPath;
                }
                notifyDataSetChanged();
            });
        }

        View clickTarget = holder.cardMain != null ? holder.cardMain : holder.itemView;
        clickTarget.setOnClickListener(v -> listener.onGameClicked(e));
        clickTarget.setOnLongClickListener(v -> {
            listener.onGameLongPressed(e);
            return true;
        });

        if (holder.btnDrawerProfiles != null) {
            holder.btnDrawerProfiles.setOnClickListener(v -> listener.onGameOpenProfiles(e));
        }
        if (holder.btnDrawerFullCg != null) {
            holder.btnDrawerFullCg.setVisibility(hasBundledFullCg ? View.VISIBLE : View.GONE);
            holder.btnDrawerFullCg.setText(
                    SaveProfileManager.ID_FULLCG.equals(SaveProfileManager.getActiveProfileId(rootFile))
                            ? "★ 已在全 CG 独立档"
                            : "★ 全 CG 独立档"
            );
            holder.btnDrawerFullCg.setOnClickListener(v -> listener.onGameUnlockFullCg(e));
        }
        if (holder.btnDrawerImport != null) {
            holder.btnDrawerImport.setOnClickListener(v -> listener.onGameImportSave(e));
        }
        if (holder.btnDrawerExport != null) {
            holder.btnDrawerExport.setEnabled(hasSave);
            holder.btnDrawerExport.setAlpha(hasSave ? 1.0f : 0.45f);
            holder.btnDrawerExport.setOnClickListener(v -> listener.onGameExportSave(e));
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        @Nullable final View cardMain;
        final TextView title;
        final TextView nls;
        @Nullable final TextView badge;
        @Nullable final TextView cgStatus;
        @Nullable final TextView path;
        @Nullable final Button manageBtn;
        @Nullable final View saveDrawer;
        @Nullable final Button btnDrawerProfiles;
        @Nullable final Button btnDrawerFullCg;
        @Nullable final Button btnDrawerImport;
        @Nullable final Button btnDrawerExport;

        Holder(@NonNull View itemView) {
            super(itemView);
            cardMain = itemView.findViewById(R.id.layout_card_main);
            title = itemView.findViewById(R.id.txt_title);
            nls = itemView.findViewById(R.id.txt_nls);
            badge = itemView.findViewById(R.id.txt_badge);
            cgStatus = itemView.findViewById(R.id.txt_cg_status);
            path = itemView.findViewById(R.id.txt_path);
            manageBtn = itemView.findViewById(R.id.btn_card_save);
            saveDrawer = itemView.findViewById(R.id.layout_save_drawer);
            btnDrawerProfiles = itemView.findViewById(R.id.btn_drawer_profiles);
            btnDrawerFullCg = itemView.findViewById(R.id.btn_drawer_fullcg);
            btnDrawerImport = itemView.findViewById(R.id.btn_drawer_import);
            btnDrawerExport = itemView.findViewById(R.id.btn_drawer_export);
        }
    }
}
