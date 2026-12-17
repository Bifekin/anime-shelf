package com.animeshelf.app;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import com.animeshelf.app.imagesearch.ImageSearchModel;
import com.animeshelf.app.imagesearch.ImageSearchService;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** Centralized AI model management grouped by module function (autoTag / autoTagGpu / imageSearch). */
public final class ModelManagementActivity extends BaseGalleryActivity {
    private static final int REQUEST_IMPORT = 211;
    private static final long HARUKA_QNN_ESTIMATE_BYTES = 13L * 1024L * 1024L;

    enum ModelSlot {
        HARUKA("Haruka Base 448",
                "动漫/通用标签推荐（98,782 维，支持中文翻译）",
                AssistModel.HARUKA_SIZE, true, true, false, AssistEngine.HARUKA, null),
        PIXAI("PixAI v1.0（INT8）",
                "偏重角色与画师识别（30,877 维，1008×1008）",
                AssistModel.PIXAI_SIZE, true, true, false, AssistEngine.PIXAI, null),
        HARUKA_QNN("Haruka QNN 加速图",
                "高通 NPU/GPU 硬件加速配套图（haruka-qnn.onnx）",
                HARUKA_QNN_ESTIMATE_BYTES, false, false, true, null, null),
        CLIP("CLIP ViT-B/32（INT8）",
                "本地视觉向量索引与自动标签聚类",
                AutoTagModel.SIZE, true, true, false, null, null),
        DINO("DINOv2 Small（INT8）",
                "全局 + 局部视觉语义编码（384 维 × 6 块）",
                ImageSearchModel.Kind.DINO.bytes, true, false, false, null, ImageSearchModel.Kind.DINO),
        SSCD("SSCD Mixup 224",
                "副本/裁剪/同源画面编码（512 维）",
                ImageSearchModel.Kind.SSCD.bytes, false, false, false, null, ImageSearchModel.Kind.SSCD);

        final String title;
        final String purpose;
        final long expectedBytes;
        final boolean supportsDownload;
        final boolean supportsMirror;
        final boolean builtIn;
        final AssistEngine assistEngine;
        final ImageSearchModel.Kind imageSearchKind;

        ModelSlot(String title, String purpose, long expectedBytes, boolean supportsDownload,
                  boolean supportsMirror, boolean builtIn, AssistEngine assistEngine,
                  ImageSearchModel.Kind imageSearchKind) {
            this.title = title;
            this.purpose = purpose;
            this.expectedBytes = expectedBytes;
            this.supportsDownload = supportsDownload;
            this.supportsMirror = supportsMirror;
            this.builtIn = builtIn;
            this.assistEngine = assistEngine;
            this.imageSearchKind = imageSearchKind;
        }

        File file(Context c) {
            if (assistEngine != null) return AssistModel.file(c, assistEngine);
            if (this == CLIP) return AutoTagModel.file(c);
            if (imageSearchKind != null) return imageSearchKind.file(c);
            return null;
        }

        String filename(Context c) {
            if (this == HARUKA_QNN) return "haruka-qnn.onnx";
            File f = file(c);
            return f == null ? "" : f.getName();
        }

        boolean installed(Context c) {
            if (builtIn) return true;
            if (assistEngine != null) return AssistModel.installed(c, assistEngine);
            if (this == CLIP) return AutoTagModel.installed(c);
            if (imageSearchKind != null) return imageSearchKind.installed(c);
            return false;
        }

        long installedBytes(Context c) {
            if (builtIn) return 0L;
            File f = file(c);
            if (f == null || !f.isFile()) return 0L;
            return installed(c) ? f.length() : 0L;
        }

        String rowTag() {
            return "model_" + name().toLowerCase(Locale.ROOT);
        }
    }

    static final class Snapshot {
        final int readyCount;
        final int totalCount;
        final long occupiedBytes;
        final AssistEngine defaultEngine;
        final boolean harukaInstalled;
        final boolean pixaiInstalled;
        final boolean clipInstalled;
        final boolean dinoInstalled;
        final boolean sscdInstalled;
        final long harukaBytes;
        final long pixaiBytes;
        final long clipBytes;
        final long dinoBytes;
        final long sscdBytes;

        Snapshot(Context c) {
            defaultEngine = AssistEngine.selected(c);
            harukaInstalled = ModelSlot.HARUKA.installed(c);
            pixaiInstalled = ModelSlot.PIXAI.installed(c);
            clipInstalled = ModelSlot.CLIP.installed(c);
            dinoInstalled = BuildConfig.IMAGE_SEARCH && ModelSlot.DINO.installed(c);
            sscdInstalled = BuildConfig.IMAGE_SEARCH && ModelSlot.SSCD.installed(c);
            harukaBytes = ModelSlot.HARUKA.installedBytes(c);
            pixaiBytes = ModelSlot.PIXAI.installedBytes(c);
            clipBytes = ModelSlot.CLIP.installedBytes(c);
            dinoBytes = BuildConfig.IMAGE_SEARCH ? ModelSlot.DINO.installedBytes(c) : 0L;
            sscdBytes = BuildConfig.IMAGE_SEARCH ? ModelSlot.SSCD.installedBytes(c) : 0L;
            int total = 3 + (BuildConfig.IMAGE_SEARCH ? 2 : 0);
            int ready = (harukaInstalled ? 1 : 0)
                    + (pixaiInstalled ? 1 : 0)
                    + (clipInstalled ? 1 : 0)
                    + (dinoInstalled ? 1 : 0)
                    + (sscdInstalled ? 1 : 0);
            this.readyCount = ready;
            this.totalCount = total;
            this.occupiedBytes = harukaBytes + pixaiBytes + clipBytes + dinoBytes + sscdBytes;
        }

        boolean installed(ModelSlot slot) {
            return switch (slot) {
                case HARUKA -> harukaInstalled;
                case PIXAI -> pixaiInstalled;
                case HARUKA_QNN -> true;
                case CLIP -> clipInstalled;
                case DINO -> dinoInstalled;
                case SSCD -> sscdInstalled;
            };
        }

        long bytes(ModelSlot slot) {
            return switch (slot) {
                case HARUKA -> harukaBytes;
                case PIXAI -> pixaiBytes;
                case HARUKA_QNN -> HARUKA_QNN_ESTIMATE_BYTES;
                case CLIP -> clipBytes;
                case DINO -> dinoBytes;
                case SSCD -> sscdBytes;
            };
        }
    }

    /** Called reflectively by ToolsActivity to display an async summary without coupling main to autoTag. */
    public static String summary(Context context) {
        Snapshot snap = new Snapshot(context.getApplicationContext());
        return "已就绪 " + snap.readyCount + " / " + snap.totalCount + " 个模型 · 已占用 " + formatMiB(snap.occupiedBytes);
    }

    static String formatMiB(long bytes) {
        if (bytes <= 0L) return "0 MiB";
        if (bytes < 1024L * 1024L) return Ui.size(bytes);
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0);
        }
        return String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0);
    }

    LinearLayout body;
    ScrollView scroll;
    private boolean resumed;
    private int generation;
    private ModelSlot pendingImportSlot;
    private boolean transferring;
    private AtomicBoolean activeCancel;
    private ProgressDialog activeProgress;

    @Override
    protected void onCreate(Bundle saved) {
        Ui.prepare(this);
        super.onCreate(saved);
        if (saved != null) {
            String slotName = saved.getString("pendingImportSlot");
            if (slotName != null) {
                try {
                    pendingImportSlot = ModelSlot.valueOf(slotName);
                } catch (IllegalArgumentException ignored) {
                    pendingImportSlot = null;
                }
            }
        }
        LinearLayout root = TagUi.column(this);
        root.setFitsSystemWindows(true);
        LinearLayout bar = SettingsUi.toolbar(this, "模型管理");
        ImageButton more = ToolbarIcons.button(this, "more", "更多选项", () -> {});
        more.setImageDrawable(new ToolbarIcons.Icon("more", Color.WHITE));
        more.setOnClickListener(v -> {
            PopupMenu menu = new PopupMenu(this, more);
            menu.getMenu().add(0, 1, 0, "说明").setOnMenuItemClickListener(item -> {
                showHelp();
                return true;
            });
            menu.show();
        });
        bar.addView(more);
        root.addView(bar);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body = TagUi.column(this);
        body.setPadding(0, 0, 0, Ui.dp(this, 16));
        scroll.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        SettingsUi.chrome(this, root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        reload();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        if (pendingImportSlot != null) out.putString("pendingImportSlot", pendingImportSlot.name());
        super.onSaveInstanceState(out);
    }

    @Override
    protected void onDestroy() {
        generation++;
        if (activeCancel != null) activeCancel.set(true);
        dismissProgress();
        super.onDestroy();
    }

    private void showHelp() {
        SettingsUi.showHelp(this, "模型管理说明",
                "• 一、标签推荐与辅助打标：Haruka Base 448 为默认推荐模型，覆盖 98,782 个动漫与通用标签且支持中文翻译，大多数场景只需安装 Haruka 即可；PixAI v1.0 偏重角色与画师识别，可按需额外安装。\n\n"
                        + "• 二、视觉索引与自动分类：CLIP ViT-B/32 用于构建本地视觉向量索引与相似风格自动补标。\n\n"
                        + "• 三、以图搜图与相似图查找：DINOv2 负责语义检索，SSCD 负责同源与裁剪查重（SSCD 仅支持本地导入 sscd-mixup-224.onnx）。\n\n"
                        + "• 校验与清理：所有模型导入/下载均采用文件字节长度 + SHA-256 严格校验，中断会自动清理临时文件；删除本地模型仅移除 .onnx 文件以释放空间，图库中已生成的推荐标签与搜图索引数据会被保留。");
    }

    void reload() {
        int token = ++generation;
        Context app = getApplicationContext();
        TaskUi.worker.execute(() -> {
            Snapshot snap = new Snapshot(app);
            runOnUiThread(() -> {
                if (token != generation || isFinishing() || isDestroyed()) return;
                render(snap);
            });
        });
    }

    private void render(Snapshot snap) {
        int scrollY = scroll.getScrollY();
        body.removeAllViews();

        // Top summary card
        LinearLayout summaryCard = TagUi.column(this);
        summaryCard.setTag("model_summary");
        summaryCard.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
        cardLp.setMargins(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 6));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(getColor(R.color.surface));
        cardBg.setCornerRadius(Ui.dp(this, 10));
        cardBg.setStroke(Ui.dp(this, 1), getColor(R.color.line));
        summaryCard.setBackground(cardBg);

        TextView summaryTitle = Ui.title(this,
                "已就绪 " + snap.readyCount + " / " + snap.totalCount + " 个模型 · 已占用 " + formatMiB(snap.occupiedBytes),
                15);
        summaryTitle.setTypeface(null, Typeface.BOLD);
        summaryCard.addView(summaryTitle);

        TextView summarySub = Ui.muted(this, "当前默认推荐模型：" + snap.defaultEngine.shortTitle()
                + (snap.installed(snap.defaultEngine == AssistEngine.HARUKA ? ModelSlot.HARUKA : ModelSlot.PIXAI)
                ? "（已就绪）" : "（未安装）"));
        summarySub.setTextSize(13);
        summarySub.setTextColor(getColor(R.color.settings_secondary));
        summarySub.setPadding(0, Ui.dp(this, 4), 0, 0);
        summaryCard.addView(summarySub);
        body.addView(summaryCard, cardLp);

        // Group 1: Tag recommendation & assisted tagging
        body.addView(SettingsUi.section(this, "一、标签推荐与辅助打标"));
        addModelRow(ModelSlot.HARUKA, snap);
        addModelRow(ModelSlot.PIXAI, snap);
        if (BuildConfig.MODEL_ACCEL) {
            addModelRow(ModelSlot.HARUKA_QNN, snap);
        }

        // Group 2: Visual index & auto classification
        body.addView(SettingsUi.section(this, "二、视觉索引与自动分类"));
        addModelRow(ModelSlot.CLIP, snap);

        // Group 3: Image search & similar image finder
        if (BuildConfig.IMAGE_SEARCH) {
            body.addView(SettingsUi.section(this, "三、以图搜图与相似图查找"));
            addModelRow(ModelSlot.DINO, snap);
            addModelRow(ModelSlot.SSCD, snap);
        }

        body.post(() -> scroll.scrollTo(0, scrollY));
    }

    private void addModelRow(ModelSlot slot, Snapshot snap) {
        boolean installed = snap.installed(slot);
        boolean isDefault = slot.assistEngine != null && slot.assistEngine == snap.defaultEngine;

        LinearLayout row = TagUi.column(this);
        row.setTag(slot.rowTag());
        row.setMinimumHeight(Ui.dp(this, 60));
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        android.util.TypedValue ripple = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        row.setBackgroundResource(ripple.resourceId);
        row.setClickable(true);
        row.setFocusable(true);

        LinearLayout topLine = new LinearLayout(this);
        topLine.setOrientation(LinearLayout.HORIZONTAL);
        topLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleView = Ui.title(this, slot.title, 16);
        titleView.setTypeface(titleView.getTypeface(), Typeface.NORMAL);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        topLine.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));

        String badgeText;
        int badgeColor;
        if (slot.builtIn) {
            badgeText = "已内置";
            badgeColor = SettingsUi.runningColor(this);
        } else if (installed) {
            badgeText = isDefault ? "已就绪 [当前默认]" : "已就绪";
            badgeColor = SettingsUi.doneColor(this);
        } else {
            badgeText = isDefault ? "未安装 [当前默认]" : "未安装";
            badgeColor = SettingsUi.skippedColor(this);
        }

        TextView statusBadge = new TextView(this);
        statusBadge.setText(badgeText);
        statusBadge.setTextSize(12);
        statusBadge.setTypeface(null, Typeface.BOLD);
        statusBadge.setTextColor(badgeColor);
        statusBadge.setPadding(Ui.dp(this, 8), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 2));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(Ui.dp(this, 10));
        badgeBg.setColor(getColor(R.color.surface));
        badgeBg.setStroke(Ui.dp(this, 1), badgeColor);
        statusBadge.setBackground(badgeBg);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(-2, -2);
        badgeLp.leftMargin = Ui.dp(this, 8);
        topLine.addView(statusBadge, badgeLp);
        row.addView(topLine, new LinearLayout.LayoutParams(-1, -2));

        TextView purposeView = Ui.muted(this, slot.purpose);
        purposeView.setTextSize(13);
        purposeView.setTextColor(getColor(R.color.settings_secondary));
        purposeView.setPadding(0, Ui.dp(this, 3), 0, 0);
        row.addView(purposeView);

        String detailText;
        int detailColor;
        if (slot.builtIn) {
            detailText = "内置加速图 · 约 " + formatMiB(slot.expectedBytes) + " · 点击配置硬件加速策略";
            detailColor = SettingsUi.runningColor(this);
        } else if (installed) {
            detailText = "已占用 " + formatMiB(snap.bytes(slot)) + " · " + slot.filename(this);
            detailColor = SettingsUi.doneColor(this);
        } else if (slot == ModelSlot.SSCD) {
            detailText = "仅支持本地导入 · 需 " + slot.filename(this) + "（约 " + formatMiB(slot.expectedBytes) + "）";
            detailColor = SettingsUi.skippedColor(this);
        } else {
            detailText = "需 " + slot.filename(this) + " · 约 " + formatMiB(slot.expectedBytes);
            detailColor = SettingsUi.skippedColor(this);
        }

        TextView detailView = Ui.muted(this, detailText);
        detailView.setTextSize(12);
        detailView.setTextColor(detailColor);
        detailView.setPadding(0, Ui.dp(this, 2), 0, 0);
        row.addView(detailView);

        row.setContentDescription(slot.title + "，" + badgeText + "，" + detailText);
        row.setOnClickListener(v -> openModelActions(slot, installed, isDefault));
        body.addView(row);
        SettingsUi.divider(body);
    }

    private void openModelActions(ModelSlot slot, boolean installed, boolean isDefault) {
        if (slot.builtIn) {
            TagInference.settings(this);
            return;
        }
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (!installed) {
            if (slot.supportsDownload) {
                labels.add("在线下载（Hugging Face）");
                actions.add(() -> startTransfer(slot, null, false));
            }
            if (slot.supportsMirror) {
                labels.add("使用镜像下载（hf-mirror）");
                actions.add(() -> startTransfer(slot, null, true));
            }
            labels.add(slot == ModelSlot.SSCD
                    ? "本地导入（" + slot.filename(this) + "）"
                    : "本地导入模型文件");
            actions.add(() -> startImport(slot));
        }
        if (slot.assistEngine != null && !isDefault) {
            labels.add("设为默认推荐模型");
            actions.add(() -> selectDefault(slot.assistEngine));
        }
        if (installed) {
            if(slot.assistEngine!=null||slot==ModelSlot.CLIP){
                labels.add("重新导入并校验模型");
                actions.add(()->startImport(slot));
            }
            labels.add("删除本地模型");
            actions.add(() -> confirmDelete(slot));
        }
        if (labels.isEmpty()) return;

        new GalleryDialogBuilder(this)
                .setTitle(slot.title)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (which >= 0 && which < actions.size()) actions.get(which).run();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void selectDefault(AssistEngine engine) {
        engine.select(this);
        AutoTagScanService.changed(this, "models");
        Ui.toast(this, "已将 " + engine.shortTitle() + " 设为默认推荐模型");
        reload();
    }

    private void startImport(ModelSlot slot) {
        if (transferring) {
            Ui.toast(this, "已有模型正在下载或导入");
            return;
        }
        if (ImageSearchService.modelBusy()) {
            Ui.toast(this, "请先在模型任务中暂停当前扫描后再导入模型");
            return;
        }
        pendingImportSlot = slot;
        startActivityForResult(AssistActivity.importIntent(), REQUEST_IMPORT);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_IMPORT) return;
        ModelSlot slot = pendingImportSlot;
        pendingImportSlot = null;
        if (slot == null || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        startTransfer(slot, data.getData(), false);
    }

    private void startTransfer(ModelSlot slot, Uri importUri, boolean mirror) {
        if (transferring) {
            Ui.toast(this, "已有模型正在下载或导入");
            return;
        }
        if (ImageSearchService.modelBusy()) {
            Ui.toast(this, "请先在模型任务中暂停当前扫描后再操作模型");
            return;
        }
        transferring = true;
        AtomicBoolean cancelled = new AtomicBoolean(false);
        activeCancel = cancelled;

        String actionTitle = importUri != null
                ? "正在导入 " + slot.title
                : (mirror ? "正在通过镜像下载 " : "正在下载 ") + slot.title;
        ProgressDialog dialog = new ProgressDialog(this);
        dialog.setTitle(actionTitle);
        dialog.setMessage("准备中（约 " + formatMiB(slot.expectedBytes) + "）…");
        dialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        dialog.setMax(100);
        dialog.setProgress(0);
        dialog.setCancelable(false);
        dialog.setButton(AlertDialog.BUTTON_NEGATIVE, "取消", (d, w) -> {});
        dialog.show();
        ActionStyle.dialog(dialog,false);
        if (dialog.getButton(AlertDialog.BUTTON_NEGATIVE) != null) {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
                cancelled.set(true);
                dialog.setMessage("正在取消并清理临时文件…");
                v.setEnabled(false);
            });
        }
        activeProgress = dialog;

        Context app = getApplicationContext();
        int[] lastReported = {-1};
        Thread worker = new Thread(() -> {
            try {
                boolean ok = installSlot(app, slot, importUri, mirror, cancelled::get, percent -> {
                    if (percent == lastReported[0]) return;
                    lastReported[0] = percent;
                    runOnUiThread(() -> {
                        if (activeProgress == dialog && dialog.isShowing() && !cancelled.get()) {
                            dialog.setProgress(percent);
                            dialog.setMessage((importUri != null ? "正在导入并校验 · " : "正在下载并校验 · ") + percent + "%");
                        }
                    });
                });
                runOnUiThread(() -> {
                    transferring = false;
                    activeCancel = null;
                    dismissProgress();
                    if (isFinishing() || isDestroyed()) return;
                    if (ok) {
                        AutoTagScanService.changed(this, "models");
                        Ui.toast(this, slot.title + " 已就绪");
                    } else {
                        Ui.toast(this, cancelled.get() ? "已取消" : "未能完成模型准备");
                    }
                    reload();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    transferring = false;
                    activeCancel = null;
                    dismissProgress();
                    if (isFinishing() || isDestroyed()) return;
                    if (cancelled.get()) {
                        Ui.toast(this, "已取消");
                    } else {
                        new GalleryDialogBuilder(this)
                                .setTitle(slot.title + (importUri != null ? " 导入失败" : " 下载失败"))
                                .setMessage(SidecarManager.message(error))
                                .setPositiveButton("知道了", null)
                                .show();
                    }
                    reload();
                });
            }
        }, "ModelManagement-Transfer");
        worker.setDaemon(true);
        worker.start();
    }

    private static boolean installSlot(Context app, ModelSlot slot, Uri importUri, boolean mirror,
                                       java.util.function.BooleanSupplier stopped,
                                       java.util.function.IntConsumer progress) throws Exception {
        if (slot.assistEngine != null) {
            return AssistModel.install(app, slot.assistEngine, importUri, mirror, stopped, progress);
        }
        if (slot == ModelSlot.CLIP) {
            return AutoTagModel.install(app, importUri, mirror, stopped, progress);
        }
        if (slot.imageSearchKind != null) {
            return ImageSearchModel.install(app, slot.imageSearchKind, importUri, stopped, progress);
        }
        return false;
    }

    private void confirmDelete(ModelSlot slot) {
        if (ImageSearchService.modelBusy()) {
            Ui.toast(this, "请先在模型任务中暂停当前扫描后再删除模型");
            return;
        }
        File target = slot.file(this);
        long bytes = target != null && target.isFile() ? target.length() : slot.expectedBytes;
        new GalleryDialogBuilder(this,true)
                .setTitle("删除 " + slot.title + "？")
                .setMessage("仅删除本地 .onnx 模型文件（约 " + formatMiB(bytes)
                        + "）以释放空间，图库中已生成的推荐标签与搜图索引数据会被保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> deleteModelFile(slot))
                .show();
    }

    private void deleteModelFile(ModelSlot slot) {
        if (ImageSearchService.modelBusy()) {
            Ui.toast(this, "请先在模型任务中暂停当前扫描后再删除模型");
            return;
        }
        Context app = getApplicationContext();
        TaskUi.worker.execute(() -> {
            if (slot.imageSearchKind != null) {
                ImageSearchModel.releaseIdle();
            }
            File target = slot.file(app);
            boolean removed = true;
            if (target != null && target.exists()) {
                removed = target.delete();
            }
            if (target != null) {
                File partialFilesDir = new File(app.getFilesDir(), target.getName() + ".partial");
                if (partialFilesDir.exists()) partialFilesDir.delete();
                File partBeside = new File(target.getPath() + ".part");
                if (partBeside.exists()) partBeside.delete();
            }
            boolean ok = removed;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (ok) {
                    AutoTagScanService.changed(this, "models");
                    Ui.toast(this, "已删除 " + slot.title + " 本地模型");
                } else {
                    Ui.toast(this, "无法删除模型文件，请稍后重试");
                }
                reload();
            });
        });
    }

    private void dismissProgress() {
        ProgressDialog dialog = activeProgress;
        activeProgress = null;
        if (dialog != null && dialog.isShowing()) {
            try {
                dialog.dismiss();
            } catch (Exception ignored) {
            }
        }
    }
}
