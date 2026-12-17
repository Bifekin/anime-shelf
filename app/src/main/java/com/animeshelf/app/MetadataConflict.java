package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Continuous pipeline conflict review dialog with diff highlighting:
 * - Top bar: progress counter (X / Y), Previous / Next navigation, thumbnail + filename.
 * - Diff view: highlights only-in-library tags (+green/accent), only-in-external tags (+amber),
 *   collapsed common tag count, and side-by-side rating/favorite only when different.
 * - Bottom quick actions: Merge (recommended) / Use Library / Use External / Skip,
 *   auto-advancing smoothly to the next conflict and closing when finished.
 */
final class MetadataConflict {
    private MetadataConflict() {}

    static void show(Activity activity, long id, String name, Runnable changed) {
        showQueue(activity, Collections.singletonList(id), 0, changed);
    }

    static void showQueue(Activity activity, List<Long> conflictIds, int startIndex, Runnable changed) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (conflictIds == null || conflictIds.isEmpty()) {
            Ui.toast(activity, "没有待核对的冲突");
            return;
        }
        new PipelineSession(activity, new ArrayList<>(conflictIds),
                Math.max(0, Math.min(startIndex, conflictIds.size() - 1)), changed).start();
    }

    private record Compared(int revision, long epoch, String primary, String secondary) {}

    static final class Inspection {
        private final Compared compared;
        final long id;
        final Models.MediaItem media;
        final String name;
        final String errorText;
        final String badge;
        final XmpCodec.Data libraryData;
        final XmpCodec.Data externalData;
        final XmpMerger.DiffSummary diff;
        final String externalHash;
        final boolean externalDeleted;
        final boolean available;
        final boolean hasLegacyFile;
        final String unavailableReason;
        final boolean dualNamingConflict;
        final XmpCodec.Data legacyExternalData;
        final String canonicalHash;
        final String legacyHash;

        Inspection(Compared compared, long id, Models.MediaItem media, String name, String errorText, String badge,
                   XmpCodec.Data libraryData, XmpCodec.Data externalData, XmpMerger.DiffSummary diff,
                   String externalHash, boolean externalDeleted, boolean available,
                   boolean hasLegacyFile, String unavailableReason) {
            this(compared, id, media, name, errorText, badge, libraryData, externalData, diff,
                    externalHash, externalDeleted, available, hasLegacyFile, unavailableReason,
                    false, null, null, null);
        }

        Inspection(Compared compared, long id, Models.MediaItem media, String name, String errorText, String badge,
                   XmpCodec.Data libraryData, XmpCodec.Data externalData, XmpMerger.DiffSummary diff,
                   String externalHash, boolean externalDeleted, boolean available,
                   boolean hasLegacyFile, String unavailableReason,
                   boolean dualNamingConflict, XmpCodec.Data legacyExternalData,
                   String canonicalHash, String legacyHash) {
            this.compared = compared;
            this.id = id;
            this.media = media;
            this.name = name;
            this.errorText = errorText;
            this.badge = badge;
            this.libraryData = libraryData;
            this.externalData = externalData;
            this.diff = diff;
            this.externalHash = externalHash;
            this.externalDeleted = externalDeleted;
            this.available = available;
            this.hasLegacyFile = hasLegacyFile;
            this.unavailableReason = unavailableReason;
            this.dualNamingConflict = dualNamingConflict;
            this.legacyExternalData = legacyExternalData;
            this.canonicalHash = canonicalHash;
            this.legacyHash = legacyHash;
        }

        String primaryDigest() {
            return compared.primary() == null ? null : dualNamingConflict ? canonicalHash : externalHash;
        }

        String secondaryDigest() {
            return compared.secondary() == null ? null : dualNamingConflict ? legacyHash : externalHash;
        }

        void requireCurrent(Activity activity, AppDatabase db) throws Exception {
            if (!available || compared == null) throw new IOException("请重新打开比较页");
            Inspection now = inspect(activity, db, id);
            if (!now.available || !compared.equals(now.compared)
                    || !java.util.Objects.equals(media.uri, now.media.uri)
                    || !java.util.Objects.equals(media.path, now.media.path)
                    || !java.util.Objects.equals(media.name, now.media.name)
                    || media.size != now.media.size || media.dateModified != now.media.dateModified
                    || !libraryData.tags.equals(now.libraryData.tags)
                    || !java.util.Objects.equals(libraryData.rating, now.libraryData.rating)
                    || !java.util.Objects.equals(libraryData.favorite, now.libraryData.favorite)
                    || !java.util.Objects.equals(primaryDigest(), now.primaryDigest())
                    || !java.util.Objects.equals(secondaryDigest(), now.secondaryDigest())) {
                throw new SidecarManager.Conflict("图库或外部 XMP 已变化，请重新比较");
            }
        }
    }

    static Inspection inspect(Activity activity, AppDatabase db, long id) throws Exception {
        SidecarManager manager = new SidecarManager(activity, db);
        int revision = manager.job(id).revision;
        long epoch = FileJobs.epoch(activity);
        Models.MediaItem media = db.getMedia(id);
        if (media == null) throw new IOException("媒体已无法读取");
        List<String> tags = new ArrayList<>();
        for (Models.Tag tag : db.getTagsForMedia(id)) tags.add(tag.name);
        XmpCodec.Data libData = XmpMerger.fromLibrary(tags, media.rating, media.favorite);
        String jobError = "";
        try (android.database.Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT error FROM sidecar_jobs WHERE media_id=?", new String[]{Long.toString(id)})) {
            if (c.moveToFirst() && !c.isNull(0)) jobError = c.getString(0);
        }
        String badge = MetadataSave.conflictBadge(jobError);
        boolean hasLegacy = false;
        try {
            StorageAccess.Ref dir = manager.access.directory(media);
            java.util.Map<String, StorageAccess.Ref> files = new SidecarManager.IndexedSidecars(manager.access.list(dir));
            StorageAccess.Ref canonical = SidecarManager.named(files, SidecarManager.canonicalName(media));
            StorageAccess.Ref full = SidecarManager.named(files, SidecarManager.legacyName(media));
            hasLegacy = full != null;
            if (manager.access.hasPendingWrite(dir,SidecarManager.canonicalName(media))
                    || manager.access.hasPendingWrite(dir,SidecarManager.legacyName(media)))
                throw new IOException("XMP 上次写入尚未恢复，请先处理恢复记录");
            Compared compared = new Compared(revision, epoch, canonical == null ? null : canonical.token(),
                    full == null ? null : full.token());

            if (canonical != null && full != null) {
                byte[] canonicalRaw = manager.access.read(canonical, 16 * 1024 * 1024);
                byte[] fullRaw = manager.access.read(full, 16 * 1024 * 1024);
                String cHash = StorageAccess.hash(canonicalRaw);
                String fHash = StorageAccess.hash(fullRaw);
                if (!cHash.equals(fHash)) {
                    XmpCodec.Data cData = null;
                    XmpCodec.Data fData = null;
                    Exception parseErr = null;
                    try { cData = XmpCodec.read(canonicalRaw); } catch (Exception e) { parseErr = e; }
                    try { fData = XmpCodec.read(fullRaw); } catch (Exception e) { if (parseErr == null) parseErr = e; }
                    if (cData == null && fData == null && parseErr != null) {
                        throw parseErr;
                    }
                    XmpMerger.MergedResult extUnion = XmpMerger.merge(cData, canonicalRaw, fData, fullRaw);
                    XmpCodec.Data extPreview = XmpMerger.fromLibrary(extUnion.tags, extUnion.rating, extUnion.favorite);
                    XmpMerger.DiffSummary diff = XmpMerger.diff(libData, extPreview);
                    return new Inspection(compared, id, media, media.name, jobError, "双 XMP 共存",
                            libData, cData, diff, SidecarManager.dualComparisonHash(cHash, fHash),
                            false, true, true, null, true, fData, cHash, fHash);
                }
                XmpCodec.Data extData = XmpCodec.read(canonicalRaw);
                XmpMerger.DiffSummary diff = XmpMerger.diff(libData, extData);
                return new Inspection(compared, id, media, media.name, jobError, badge,
                        libData, extData, diff, cHash, false, true, true, null);
            }

            StorageAccess.Ref ref = canonical != null ? canonical : full;
            if (ref == null) {
                return new Inspection(compared, id, media, media.name, jobError, "外部 XMP 已删",
                        libData, null, null, null, true, true, hasLegacy, null);
            }
            byte[] raw = manager.access.read(ref, 16 * 1024 * 1024);
            XmpCodec.Data extData = XmpCodec.read(raw);
            XmpMerger.DiffSummary diff = XmpMerger.diff(libData, extData);
            return new Inspection(compared, id, media, media.name, jobError, badge,
                    libData, extData, diff, StorageAccess.hash(raw), false, true, hasLegacy, null);
        } catch (Exception unavailable) {
            return new Inspection(null, id, media, media.name, jobError, badge,
                    libData, null, null, null, false, false, hasLegacy, SidecarManager.message(unavailable));
        }
    }

    private static final class PipelineSession {
        final Activity activity;
        final AppDatabase db;
        final List<Long> queue;
        final Runnable onChanged;
        int index;
        int generation;
        boolean busy;
        AlertDialog dialog;
        Inspection current;

        TextView counterView, prevBtn, nextBtn, nameView, badgeView;
        ImageView thumbView;
        LinearLayout diffContainer;
        Button mergeBtn, libraryBtn, externalBtn, skipBtn, legacyBtn;

        PipelineSession(Activity activity, List<Long> queue, int startIndex, Runnable onChanged) {
            this.activity = activity;
            this.db = AppDatabase.get(activity);
            this.queue = queue;
            this.index = startIndex;
            this.onChanged = onChanged;
        }

        private boolean isDark() {
            return (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
        }

        void start() {
            LinearLayout root = buildView();
            dialog = new GalleryDialogBuilder(activity)
                    .setView(root)
                    .setCancelable(true)
                    .create();
            dialog.setOnDismissListener(d -> {
                generation++;
                if (onChanged != null) onChanged.run();
            });
            dialog.show();
            loadCurrent();
        }

        private LinearLayout buildView() {
            LinearLayout root = new LinearLayout(activity);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 14));

            // Top bar: counter + Prev / Next + Close
            LinearLayout top = new LinearLayout(activity);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            counterView = new TextView(activity);
            counterView.setTag("conflict_counter");
            counterView.setTextSize(15);
            counterView.setTypeface(null, Typeface.BOLD);
            counterView.setTextColor(activity.getColor(R.color.text));
            top.addView(counterView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            prevBtn = navButton("‹ 上一张", "conflict_prev", () -> {
                if (!busy && index > 0) { index--; loadCurrent(); }
            });
            nextBtn = navButton("下一张 ›", "conflict_next", () -> {
                if (!busy && index + 1 < queue.size()) { index++; loadCurrent(); }
            });
            top.addView(prevBtn);
            top.addView(nextBtn);

            TextView closeBtn = new TextView(activity);
            closeBtn.setTag("conflict_close");
            closeBtn.setText("×");
            closeBtn.setContentDescription("关闭核对");
            ActionStyle.icon(closeBtn);
            closeBtn.setTextSize(18);
            closeBtn.setMinimumWidth(Ui.dp(activity, 48));
            closeBtn.setMinimumHeight(Ui.dp(activity, 48));
            closeBtn.setGravity(Gravity.CENTER);
            closeBtn.setTextColor(activity.getColor(R.color.muted));
            closeBtn.setPadding(0, 0, 0, 0);
            closeBtn.setOnClickListener(v -> { if (dialog != null) dialog.dismiss(); });
            top.addView(closeBtn);
            root.addView(top);

            // Media header: thumbnail + filename + conflict badge
            LinearLayout mediaHeader = new LinearLayout(activity);
            mediaHeader.setOrientation(LinearLayout.HORIZONTAL);
            mediaHeader.setGravity(Gravity.CENTER_VERTICAL);
            mediaHeader.setPadding(0, Ui.dp(activity, 12), 0, Ui.dp(activity, 10));

            thumbView = new ImageView(activity);
            thumbView.setTag("conflict_thumb");
            thumbView.setBackgroundColor(Color.BLACK);
            thumbView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(Ui.dp(activity, 56), Ui.dp(activity, 56));
            thumbLp.rightMargin = Ui.dp(activity, 12);
            mediaHeader.addView(thumbView, thumbLp);

            LinearLayout titleCol = new LinearLayout(activity);
            titleCol.setOrientation(LinearLayout.VERTICAL);
            nameView = new TextView(activity);
            nameView.setTag("conflict_name");
            nameView.setTextSize(14);
            nameView.setTypeface(null, Typeface.BOLD);
            nameView.setTextColor(activity.getColor(R.color.text));
            nameView.setMaxLines(2);
            titleCol.addView(nameView);

            badgeView = new TextView(activity);
            badgeView.setTag("conflict_badge");
            badgeView.setTextSize(11);
            badgeView.setTypeface(null, Typeface.BOLD);
            badgeView.setTextColor(Color.WHITE);
            badgeView.setPadding(Ui.dp(activity, 8), Ui.dp(activity, 2), Ui.dp(activity, 8), Ui.dp(activity, 2));
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setCornerRadius(Ui.dp(activity, 10));
            badgeBg.setColor(isDark() ? 0xFFB91C1C : 0xFFDC2626);
            badgeView.setBackground(badgeBg);
            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(-2, -2);
            badgeLp.topMargin = Ui.dp(activity, 4);
            titleCol.addView(badgeView, badgeLp);

            mediaHeader.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));
            root.addView(mediaHeader);

            // Divider
            View div = new View(activity);
            div.setBackgroundColor(activity.getColor(R.color.line));
            root.addView(div, new LinearLayout.LayoutParams(-1, Ui.dp(activity, 1)));

            // Scrollable diff content area
            ScrollView scroll = new ScrollView(activity);
            diffContainer = new LinearLayout(activity);
            diffContainer.setTag("conflict_diff_body");
            diffContainer.setOrientation(LinearLayout.VERTICAL);
            diffContainer.setPadding(0, Ui.dp(activity, 10), 0, Ui.dp(activity, 10));
            scroll.addView(diffContainer);
            LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, Ui.dp(activity, 260));
            root.addView(scroll, scrollLp);

            // Optional legacy convert button
            legacyBtn = Ui.button(activity, "转换旧文件名 (.ext.xmp → .xmp)");
            legacyBtn.setTag("btn_convert_legacy");
            legacyBtn.setVisibility(View.GONE);
            legacyBtn.setOnClickListener(v -> runAction("legacy"));
            LinearLayout.LayoutParams legacySize = new LinearLayout.LayoutParams(-2, -2);
            legacySize.gravity = Gravity.END;
            root.addView(legacyBtn, legacySize);

            LinearLayout actions = new SearchWrap(activity, Gravity.END);
            actions.setPadding(0, Ui.dp(activity, 8), 0, 0);
            skipBtn = quickButton("跳过", "btn_skip", false, this::skipCurrent);
            libraryBtn = quickButton("用图库", "btn_library", false, () -> runAction("library"));
            externalBtn = quickButton("用外部", "btn_external", false, () -> runAction("external"));
            mergeBtn = quickButton("合并保留（推荐）", "btn_merge", true, () -> runAction("merge"));
            for (Button button : List.of(skipBtn, libraryBtn, externalBtn, mergeBtn)) {
                actions.addView(button, new LinearLayout.LayoutParams(-2, -2));
            }
            root.addView(actions, new LinearLayout.LayoutParams(-1, -2));

            return root;
        }

        private TextView navButton(String text, String tag, Runnable onClick) {
            TextView tv = new TextView(activity);
            tv.setTag(tag);
            tv.setText(text);
            ActionStyle.secondary(tv);
            tv.setOnClickListener(v -> onClick.run());
            return tv;
        }

        private Button quickButton(String text, String tag, boolean primary, Runnable onClick) {
            Button btn = Ui.button(activity, text);
            btn.setTag(tag);
            if(primary)ActionStyle.primary(btn);
            btn.setOnClickListener(v -> onClick.run());
            return btn;
        }

        private void updateNavState() {
            counterView.setText("冲突核对  " + (index + 1) + " / " + queue.size());
            boolean hasPrev = !busy && index > 0;
            boolean hasNext = !busy && index + 1 < queue.size();
            prevBtn.setEnabled(hasPrev);
            prevBtn.setAlpha(hasPrev ? 1f : 0.35f);
            nextBtn.setEnabled(hasNext);
            nextBtn.setAlpha(hasNext ? 1f : 0.35f);
        }

        private void setActionsEnabled(boolean enabled) {
            mergeBtn.setEnabled(enabled && current != null && current.available);
            libraryBtn.setEnabled(enabled && current != null);
            externalBtn.setEnabled(enabled && current != null && current.available);
            skipBtn.setEnabled(enabled);
            legacyBtn.setEnabled(enabled);
        }

        private void loadCurrent() {
            if (queue.isEmpty()) {
                finishSession();
                return;
            }
            if (index >= queue.size()) index = queue.size() - 1;
            if (index < 0) index = 0;

            busy = true;
            current = null;
            int token = ++generation;
            long mediaId = queue.get(index);
            updateNavState();
            setActionsEnabled(false);
            nameView.setText("读取中…");
            badgeView.setVisibility(View.GONE);
            diffContainer.removeAllViews();
            diffContainer.addView(Ui.muted(activity, "正在比较图库数据与外部 XMP…"));
            legacyBtn.setVisibility(View.GONE);

            TaskUi.worker.execute(() -> {
                Inspection inspected = null;
                Exception error = null;
                try {
                    inspected = inspect(activity, db, mediaId);
                } catch (Exception e) {
                    error = e;
                }
                Inspection result = inspected;
                Exception err = error;
                activity.runOnUiThread(() -> {
                    if (token != generation || activity.isFinishing() || activity.isDestroyed()) return;
                    busy = false;
                    if (err != null || result == null) {
                        nameView.setText("图片 #" + mediaId);
                        diffContainer.removeAllViews();
                        diffContainer.addView(Ui.muted(activity, err == null ? "无法读取" : SidecarManager.message(err)));
                        updateNavState();
                        setActionsEnabled(true);
                        return;
                    }
                    current = result;
                    bindInspection(result);
                    updateNavState();
                    setActionsEnabled(true);
                });
            });
        }

        private void bindInspection(Inspection info) {
            nameView.setText(info.name);
            badgeView.setText(info.badge);
            badgeView.setVisibility(View.VISIBLE);

            if (info.media != null) {
                ThumbnailLoader.get(activity).load(info.media, thumbView, 160);
                thumbView.setOnClickListener(v -> {
                    String token = SelectionStore.save(activity, Collections.singletonList(info.media.id));
                    activity.startActivity(new Intent(activity, ViewerActivity.class)
                            .putExtra("selection", token)
                            .putExtra("selectedId", info.media.id)
                            .putExtra("index", 0));
                });
            }

            legacyBtn.setVisibility(info.hasLegacyFile && !info.dualNamingConflict ? View.VISIBLE : View.GONE);
            diffContainer.removeAllViews();

            if (info.dualNamingConflict) {
                TextView callout = new TextView(activity);
                callout.setTag("diff_dual_naming");
                callout.setText("检测到同名 .xmp 与旧格式 .ext.xmp 同时存在且内容不同\n点「合并保留（推荐）」可将图库与两份 XMP 无损合并到 .xmp 并清理旧命名；点「用图库」将以图库覆盖 .xmp 并清理旧命名；点「用外部」可单独指定保留哪一份。");
                callout.setTextSize(13);
                callout.setTextColor(isDark() ? 0xFFFDE68A : 0xFF92400E);
                callout.setPadding(Ui.dp(activity, 10), Ui.dp(activity, 8), Ui.dp(activity, 10), Ui.dp(activity, 8));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(Ui.dp(activity, 8));
                bg.setColor(isDark() ? 0x33F59E0B : 0x22F59E0B);
                callout.setBackground(bg);
                diffContainer.addView(callout);

                addExternalSourceSummary(".xmp 内容", info.externalData);
                addExternalSourceSummary(".ext.xmp 内容（旧命名）", info.legacyExternalData);
            }

            if (info.externalDeleted) {
                TextView callout = new TextView(activity);
                callout.setTag("diff_external_deleted");
                callout.setText("外部 XMP 文件已不存在\n选择「合并保留」或「用图库」将保留图库数据并重建 XMP；选择「用外部」将清除图库标注。");
                callout.setTextSize(13);
                callout.setTextColor(isDark() ? 0xFFFDE68A : 0xFF92400E);
                callout.setPadding(Ui.dp(activity, 10), Ui.dp(activity, 8), Ui.dp(activity, 10), Ui.dp(activity, 8));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(Ui.dp(activity, 8));
                bg.setColor(isDark() ? 0x33F59E0B : 0x22F59E0B);
                callout.setBackground(bg);
                diffContainer.addView(callout);

                addLibrarySummary(info.libraryData);
                return;
            }

            if (!info.available) {
                TextView errView = Ui.muted(activity, info.unavailableReason == null ? "无法读取外部 XMP" : info.unavailableReason);
                errView.setTextColor(isDark() ? 0xFFF87171 : 0xFFDC2626);
                diffContainer.addView(errView);
                addLibrarySummary(info.libraryData);
                return;
            }

            if (!info.dualNamingConflict && info.externalData != null) {
                if (!info.externalData.updatesTags()) {
                    diffContainer.addView(Ui.muted(activity, "外部没有提供标签。选择「用外部」仍会保留图库标签。"));
                } else if (info.externalData.tags.isEmpty() && !info.libraryData.tags.isEmpty()) {
                    diffContainer.addView(Ui.muted(activity, "外部标签已明确清空。选择「用外部」将移除 "
                            + info.libraryData.tags.size() + " 个图库标签。"));
                }
            }
            XmpMerger.DiffSummary diff = info.diff;
            if (diff == null || !diff.hasAnyDiff()) {
                TextView same = Ui.muted(activity, "两边标签、评分与收藏内容一致（仅文件格式或第三方字段存在差异）。点「合并保留」可立即同步并保留第三方字段。");
                diffContainer.addView(same);
                return;
            }

            if (!diff.onlyInLibraryTags.isEmpty()) {
                addTagDiffSection("仅图库新增", diff.onlyInLibraryTags, isDark() ? 0xFF166534 : 0xFFDCFCE7,
                        isDark() ? 0xFFBBF7D0 : 0xFF166534, "diff_lib_tags");
            }
            if (!diff.onlyInExternalTags.isEmpty()) {
                addTagDiffSection("仅外部新增", diff.onlyInExternalTags, isDark() ? 0xFF78350F : 0xFFFEF3C7,
                        isDark() ? 0xFFFDE68A : 0xFF92400E, "diff_ext_tags");
            }
            if (diff.commonTagCount > 0) {
                TextView common = Ui.muted(activity, "已有 " + diff.commonTagCount + " 个相同标签");
                common.setTag("diff_common_tags");
                common.setTextSize(12);
                common.setPadding(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 4));
                diffContainer.addView(common);
            }
            if (diff.ratingDiff) {
                TextView rating = new TextView(activity);
                rating.setTag("diff_rating");
                rating.setText("评分：图库 ★" + diff.libraryRating + "  ↔  外部 ★" + diff.externalRating
                        + "（合并取 ★" + Math.max(diff.libraryRating, diff.externalRating) + "）");
                rating.setTextSize(13);
                rating.setTypeface(null, Typeface.BOLD);
                rating.setTextColor(activity.getColor(R.color.text));
                rating.setPadding(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 2));
                diffContainer.addView(rating);
            }
            if (diff.favoriteDiff) {
                TextView fav = new TextView(activity);
                fav.setTag("diff_favorite");
                fav.setText("收藏：图库 " + (diff.libraryFavorite ? "♥" : "♡") + "  ↔  外部 " + (diff.externalFavorite ? "♥" : "♡")
                        + "（合并保留 ♥）");
                fav.setTextSize(13);
                fav.setTypeface(null, Typeface.BOLD);
                fav.setTextColor(activity.getColor(R.color.text));
                fav.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 2));
                diffContainer.addView(fav);
            }
        }

        private void addLibrarySummary(XmpCodec.Data lib) {
            if (lib == null) return;
            TextView heading = new TextView(activity);
            heading.setText("当前图库数据");
            heading.setTextSize(12);
            heading.setTypeface(null, Typeface.BOLD);
            heading.setTextColor(activity.getColor(R.color.muted));
            heading.setPadding(0, Ui.dp(activity, 10), 0, Ui.dp(activity, 4));
            diffContainer.addView(heading);

            String summary = "标签：" + (lib.tags.isEmpty() ? "无" : String.join("、", lib.tags))
                    + "\n评分：" + (lib.rating == null || lib.rating == 0 ? "未评分" : lib.rating + " 星")
                    + " · 收藏：" + (Boolean.TRUE.equals(lib.favorite) ? "是" : "否");
            TextView body = new TextView(activity);
            body.setText(summary);
            body.setTextSize(13);
            body.setTextColor(activity.getColor(R.color.text));
            diffContainer.addView(body);
        }

        private void addTagDiffSection(String titleText, List<String> tags, int bgColor, int fgColor, String tagKey) {
            TextView label = new TextView(activity);
            label.setText(titleText + " (" + tags.size() + ")");
            label.setTextSize(12);
            label.setTypeface(null, Typeface.BOLD);
            label.setTextColor(activity.getColor(R.color.muted));
            label.setPadding(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 4));
            diffContainer.addView(label);

            HorizontalScrollView scroller = new HorizontalScrollView(activity);
            scroller.setHorizontalScrollBarEnabled(false);
            LinearLayout chips = new LinearLayout(activity);
            chips.setTag(tagKey);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            for (String tag : tags) {
                TextView chip = new TextView(activity);
                chip.setText("+" + tag);
                chip.setTextSize(12);
                chip.setTypeface(null, Typeface.BOLD);
                chip.setTextColor(fgColor);
                chip.setPadding(Ui.dp(activity, 8), Ui.dp(activity, 4), Ui.dp(activity, 8), Ui.dp(activity, 4));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(Ui.dp(activity, 12));
                bg.setColor(bgColor);
                chip.setBackground(bg);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.rightMargin = Ui.dp(activity, 6);
                chips.addView(chip, lp);
            }
            scroller.addView(chips);
            diffContainer.addView(scroller);
        }

        private void skipCurrent() {
            if (busy) return;
            if (index + 1 < queue.size()) {
                index++;
                loadCurrent();
            } else {
                finishSession();
            }
        }

        private void addExternalSourceSummary(String headingText, XmpCodec.Data data) {
            TextView heading = new TextView(activity);
            heading.setText(headingText);
            heading.setTextSize(12);
            heading.setTypeface(null, Typeface.BOLD);
            heading.setTextColor(activity.getColor(R.color.muted));
            heading.setPadding(0, Ui.dp(activity, 8), 0, Ui.dp(activity, 2));
            diffContainer.addView(heading);

            String summary;
            if (data == null) {
                summary = "无法解析此文件内容（合并时会自动跳过损坏文件）";
            } else {
                summary = "标签：" + (data.tags.isEmpty() ? "无" : String.join("、", data.tags))
                        + " · 评分：" + (data.rating == null || data.rating == 0 ? "未评分" : data.rating + " 星")
                        + " · 收藏：" + (Boolean.TRUE.equals(data.favorite) ? "是" : "否");
            }
            TextView body = new TextView(activity);
            body.setText(summary);
            body.setTextSize(12);
            body.setTextColor(activity.getColor(R.color.text));
            diffContainer.addView(body);
        }

        private void runAction(String mode) {
            if (busy || current == null) return;
            Inspection snap = current;
            if ("external".equals(mode) && snap.dualNamingConflict) {
                showDualExternalChoice(snap);
                return;
            }
            executeAction(snap, mode, false);
        }

        private void showDualExternalChoice(Inspection snap) {
            List<String> labels = new ArrayList<>();
            List<Boolean> useLegacyChoices = new ArrayList<>();
            if (snap.externalData != null) {
                labels.add("采用 .xmp 并删旧命名 (.ext.xmp)");
                useLegacyChoices.add(false);
            }
            if (snap.legacyExternalData != null) {
                labels.add("采用 .ext.xmp 并转为 .xmp");
                useLegacyChoices.add(true);
            }
            if (labels.isEmpty()) {
                Ui.toast(activity, "两份外部 XMP 均无法解析，请使用「用图库」重建");
                return;
            }
            new GalleryDialogBuilder(activity)
                    .setTitle("选择要保留的外部 XMP")
                    .setItems(labels.toArray(new String[0]), (d, which) ->
                            executeAction(snap, "dual_external", useLegacyChoices.get(which)))
                    .setNegativeButton("取消", null)
                    .show();
        }

        private void executeAction(Inspection snap, String mode, boolean useLegacy) {
            busy = true;
            setActionsEnabled(false);
            updateNavState();
            int token = ++generation;
            TaskUi.worker.execute(() -> {
                String message;
                boolean resolved = false;
                try {
                    synchronized (SidecarManager.LOCK) {
                        snap.requireCurrent(activity, db);
                        SidecarManager manager = new SidecarManager(activity, db);
                        if ("merge".equals(mode)) {
                            boolean hadExternal = manager.mergeConflict(snap.id, snap.externalHash, true);
                            message = snap.dualNamingConflict
                                    ? "已三方合并到 .xmp 并清理旧命名"
                                    : (hadExternal ? "已合并保留并写入 XMP" : "已保留图库数据并重建 XMP");
                            resolved = true;
                        } else if ("library".equals(mode)) {
                            resolved = manager.exportCompared(snap.id, snap.primaryDigest(), snap.secondaryDigest());
                            message = resolved
                                    ? (snap.dualNamingConflict ? "已采用图库数据并清理旧命名" : "已采用图库数据")
                                    : "未保存，请查看原因";
                        } else if ("dual_external".equals(mode)) {
                            manager.acceptDualExternal(snap.id, useLegacy, snap.canonicalHash, snap.legacyHash);
                            message = useLegacy ? "已采用 .ext.xmp 并转为 .xmp" : "已采用 .xmp 并清理旧命名";
                            resolved = true;
                        } else if ("external".equals(mode)) {
                            boolean hadExternal = manager.acceptExternal(snap.id, snap.externalHash);
                            message = hadExternal ? "已采用外部 XMP" : "已接受外部 XMP 删除并清除图库标注";
                            resolved = true;
                        } else {
                            manager.convertLegacy(db.getMedia(snap.id));
                            message = "已转换为同名 .xmp";
                            resolved = true;
                        }
                    }
                } catch (Exception e) {
                    message = SidecarManager.message(e);
                }
                String toast = message;
                boolean ok = resolved;
                activity.runOnUiThread(() -> {
                    if (token != generation || activity.isFinishing() || activity.isDestroyed()) return;
                    busy = false;
                    Ui.toast(activity, toast);
                    if (ok) {
                        activity.sendBroadcast(new Intent(activity.getPackageName() + ".FILES_CHANGED")
                                .setPackage(activity.getPackageName()));
                        if (index >= 0 && index < queue.size()) {
                            queue.remove(index);
                        }
                        if (queue.isEmpty()) {
                            finishSession();
                        } else {
                            if (index >= queue.size()) index = queue.size() - 1;
                            loadCurrent();
                        }
                    } else {
                        loadCurrent();
                    }
                });
            });
        }

        private void finishSession() {
            if (dialog != null && dialog.isShowing()) {
                dialog.dismiss();
            } else if (onChanged != null) {
                onChanged.run();
            }
        }
    }
}
