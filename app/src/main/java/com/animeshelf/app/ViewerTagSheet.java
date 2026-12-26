package com.animeshelf.app;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.Switch;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

/**
 * Immersive half-screen bottom tag sheet for rapid single-image tagging directly inside ViewerActivity.
 * Uses a resident lightweight tag catalog cache, virtualized wrapping-row RecyclerView, view-tree reuse,
 * diff-only swipe updates, and optimistic single-transaction background writes so opening and tagging
 * remain instantaneous even with thousands of tags and tens of thousands of media items.
 */
final class ViewerTagSheet {
    static final String PREF_AUTO_ADVANCE = "autoAdvanceQuickTag";
    static final String PREF_SELECTED_GROUP = "viewerTagSheetGroup";
    private static final long AUTO_ADVANCE_DELAY_MS = 120L;
    private static final long METADATA_FLUSH_DEBOUNCE_MS = 300L;
    private static final int ANIM_SHOW_MS = 180;
    private static final int ANIM_HIDE_MS = 150;
    private static final int SYNC_PACK_THRESHOLD = 300;
    private static final int INITIAL_PACK_SLICE = 72;

    private final Activity activity;
    private final Context appContext;
    private final AppDatabase db;
    private final SharedPreferences prefs;
    private final IntConsumer onNavigate;
    private final Runnable onOpenFullEditor;
    private final BiConsumer<Long, List<String>> onTagsMutated;
    private final Runnable onDismissed;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private FrameLayout overlay;
    private View scrim;
    private LinearLayout card;
    private TextView counterView;
    private Switch autoAdvanceSwitch;
    private TextView fullEditorBtn;
    private TextView groupSelector;
    private TextView prevBtn;
    private TextView nextBtn;
    private RecyclerView chipList;
    private TextView emptyView;
    private ChipRowAdapter chipAdapter;
    private ChipStyleCache chipStyle;
    private int builtSheetHeight;
    private int builtUiMode;

    private Models.MediaItem currentMedia;
    private int currentIndex;
    private int currentTotal;
    private long selectedGroupId = Long.MIN_VALUE;
    private TagCatalogCache.Snapshot activeSnapshot;
    private List<TagGroups.Group> availableGroups = Collections.emptyList();
    private List<Models.Tag> visibleTags = Collections.emptyList();
    private List<ChipRow> packedRows = Collections.emptyList();
    private Map<Long, Integer> tagRowIndex = Collections.emptyMap();
    private long packedGroupId = Long.MIN_VALUE;
    private int packedWidth;
    private TagCatalogCache.Snapshot packedSnapshot;
    private boolean packedComplete;
    private final Map<Long, PackedRows> packedByGroup = new HashMap<>(4);

    private final Set<Long> appliedTagIds = new HashSet<>();
    private final Object pendingLock = new Object();
    private final Map<Long, Map<Long, PendingMutation>> pendingMutations = new HashMap<>();
    private long mutationSeq;

    private boolean showing;
    private boolean dismissing;
    private int bindGeneration;
    // Changing images must not cancel the only in-flight catalog/row pack for this sheet.
    private int selectionGeneration;
    private int dismissGeneration;
    private Runnable pendingAdvance;
    private boolean metadataDirty;
    private final Runnable flushMetadataRunnable = this::flushMetadataQueue;

    private static final class PendingMutation {
        final boolean applied;
        final long seq;

        PendingMutation(boolean applied, long seq) {
            this.applied = applied;
            this.seq = seq;
        }
    }

    private static final class ChipRow {
        final List<Models.Tag> tags;
        final int[] widths;

        ChipRow(List<Models.Tag> tags, int[] widths) {
            this.tags = tags;
            this.widths = widths;
        }
    }

    private static final class PackedRows {
        final List<ChipRow> rows;
        final Map<Long, Integer> tagRowIndex;

        PackedRows(List<ChipRow> rows, Map<Long, Integer> tagRowIndex) {
            this.rows = rows;
            this.tagRowIndex = tagRowIndex;
        }
    }

    ViewerTagSheet(Activity activity,
                   AppDatabase db,
                   IntConsumer onNavigate,
                   Runnable onOpenFullEditor,
                   BiConsumer<Long, List<String>> onTagsMutated,
                   Runnable onDismissed) {
        this.activity = activity;
        this.appContext = activity.getApplicationContext();
        this.db = db;
        this.prefs = activity.getSharedPreferences("display", 0);
        this.onNavigate = onNavigate;
        this.onOpenFullEditor = onOpenFullEditor;
        this.onTagsMutated = onTagsMutated;
        this.onDismissed = onDismissed;
    }

    boolean isShowing() {
        return showing && overlay != null && overlay.getParent() != null;
    }

    void show(ViewGroup host, Models.MediaItem media, int index, int total) {
        if (host == null || media == null) return;
        cancelPendingAdvance();
        if (isShowing()) {
            bindMedia(media, index, total);
            return;
        }
        dismissGeneration++;
        dismissing = false;
        showing = true;
        int token = ++bindGeneration;

        ensureViews();
        if (overlay.getParent() instanceof ViewGroup && overlay.getParent() != host) {
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        }
        if (overlay.getParent() == null) {
            host.addView(overlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        currentMedia = media;
        currentIndex = index;
        currentTotal = total;
        autoAdvanceSwitch.setChecked(prefs.getBoolean(PREF_AUTO_ADVANCE, false));
        updateHeader();

        // Start open animation immediately, decoupled from any cold SQLite reads or large row packing.
        animateOpen();

        TagCatalogCache.Snapshot warm = TagCatalogCache.peekIfValid(db);
        if (warm != null) {
            applyWarmOpen(warm, media.id, token);
        } else {
            // Reused rows still belong to the previous opening until the new snapshot arrives.
            activeSnapshot = null;
            invalidatePackedCache();
            chipList.setVisibility(View.INVISIBLE);
            emptyView.setVisibility(View.GONE);
            groupSelector.setEnabled(false);
            loadCatalogAsync(media.id, token);
        }
    }

    private void applyWarmOpen(TagCatalogCache.Snapshot snap, long mediaId, int token) {
        activeSnapshot = snap;
        availableGroups = snap.groups;
        selectedGroupId = resolveSelectedGroup(availableGroups);
        updateGroupSelectorLabel();

        Set<Long> nextApplied = readAppliedTagIds(mediaId);
        int availW = resolveAvailableChipWidth();
        if (packedComplete
                && packedSnapshot == snap
                && packedGroupId == selectedGroupId
                && packedWidth == availW
                && !TagCatalogCache.hasDynamicShortcuts(snap, selectedGroupId)) {
            applyAppliedTagDiff(nextApplied);
            if (visibleTags.isEmpty()) {
                showEmptyState();
            } else {
                showChipList();
            }
            return;
        }

        appliedTagIds.clear();
        appliedTagIds.addAll(nextApplied);
        List<Models.Tag> tags = TagCatalogCache.tagsForGroup(db, snap, selectedGroupId);
        bindCatalogRows(tags, snap, selectedGroupId, token);
    }

    private void loadCatalogAsync(long mediaId, int token) {
        final int selectionToken = selectionGeneration;
        final int targetWidth = resolveAvailableChipWidth();
        final TextPaint bgPaint = chipStyle.copyMeasurePaint();
        final int padH = chipStyle.chipPadH;
        final int boldSlop = chipStyle.boldSlopPx;
        final int minChipW = chipStyle.minChipWidthPx;
        final int hGap = chipStyle.hGap;
        final long savedPref = savedGroupId();

        TaskUi.interactionWorker.execute(() -> {
            TagCatalogCache.Snapshot snap = TagCatalogCache.snapshot(db);
            long groupId = resolveSelectedGroup(snap.groups, savedPref);
            List<Models.Tag> tags = TagCatalogCache.tagsForGroup(db, snap, groupId);
            Set<Long> applied = readAppliedTagIds(mediaId);
            PackedRows packed = packRows(tags, targetWidth, bgPaint, padH, boldSlop, minChipW, hGap);

            mainHandler.post(() -> {
                if (token != bindGeneration || !isShowing() || activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                if (snap.tagRevision >= 0 && !TagCatalogCache.isSnapshotCurrent(db, snap)) {
                    loadCatalogAsync(currentMedia.id, token);
                    return;
                }
                if (packedSnapshot != snap || packedWidth != targetWidth) {
                    packedByGroup.clear();
                }
                activeSnapshot = snap;
                availableGroups = snap.groups;
                selectedGroupId = groupId;
                updateGroupSelectorLabel();

                // A newer bind (even A -> B -> A) or tap owns the selection, not this read.
                if (selectionToken == selectionGeneration && currentMedia.id == mediaId) {
                    appliedTagIds.clear();
                    appliedTagIds.addAll(applied);
                }
                visibleTags = tags;
                packedRows = packed.rows;
                tagRowIndex = packed.tagRowIndex;
                packedGroupId = groupId;
                packedWidth = targetWidth;
                packedSnapshot = snap;
                packedComplete = true;
                if (!TagCatalogCache.hasDynamicShortcuts(snap, groupId)) {
                    packedByGroup.put(groupId, packed);
                }

                if (visibleTags.isEmpty()) {
                    chipAdapter.setRows(Collections.emptyList());
                    showEmptyState();
                } else {
                    showChipList();
                    chipAdapter.setRows(packedRows);
                }
            });
        });
    }

    void bindMedia(Models.MediaItem media, int index, int total) {
        if (!isShowing() || media == null) return;
        cancelPendingAdvance();
        selectionGeneration++;
        currentMedia = media;
        currentIndex = index;
        currentTotal = total;
        updateHeader();

        Set<Long> nextApplied = readAppliedTagIds(media.id);
        applyAppliedTagDiff(nextApplied);
    }

    void reloadCatalog() {
        if (!isShowing() || currentMedia == null) return;
        int token = ++bindGeneration;
        invalidatePackedCache();
        TagCatalogCache.Snapshot fresh = TagCatalogCache.snapshot(db);
        activeSnapshot = fresh;
        availableGroups = fresh.groups;
        selectedGroupId = resolveSelectedGroup(availableGroups);
        updateGroupSelectorLabel();

        Set<Long> nextApplied = readAppliedTagIds(currentMedia.id);
        appliedTagIds.clear();
        appliedTagIds.addAll(nextApplied);
        List<Models.Tag> tags = TagCatalogCache.tagsForGroup(db, fresh, selectedGroupId);
        bindCatalogRows(tags, fresh, selectedGroupId, token);
    }

    void dismiss() {
        dismiss(true);
    }

    void dismiss(boolean animate) {
        cancelPendingAdvance();
        flushMetadataQueue();
        if (overlay == null) {
            showing = false;
            dismissing = false;
            return;
        }
        if (dismissing || !showing) return;
        dismissing = true;
        showing = false;
        bindGeneration++;
        int hideToken = ++dismissGeneration;
        View targetOverlay = overlay;
        View targetCard = card;
        View targetScrim = scrim;
        Runnable finishRemove = () -> {
            if (hideToken != dismissGeneration) return;
            if (targetOverlay.getParent() instanceof ViewGroup) {
                ((ViewGroup) targetOverlay.getParent()).removeView(targetOverlay);
            }
            dismissing = false;
            if (onDismissed != null) onDismissed.run();
        };

        if (!animate || !targetOverlay.isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) {
            finishRemove.run();
            return;
        }
        float distance = targetCard.getHeight() > 0 ? targetCard.getHeight() : computeSheetHeight();
        targetScrim.animate().cancel();
        targetCard.animate().cancel();
        targetScrim.animate().alpha(0f).setDuration(ANIM_HIDE_MS).start();
        targetCard.animate()
                .translationY(distance)
                .setDuration(ANIM_HIDE_MS)
                .setInterpolator(new DecelerateInterpolator(1.5f))
                .withEndAction(finishRemove)
                .start();
    }

    /** Releases the cached view hierarchy when ViewerActivity is destroyed. */
    void release() {
        dismiss(false);
        flushMetadataQueue();
        mainHandler.removeCallbacksAndMessages(null);
        if (overlay != null && overlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        }
        overlay = null;
        scrim = null;
        card = null;
        counterView = null;
        autoAdvanceSwitch = null;
        fullEditorBtn = null;
        groupSelector = null;
        prevBtn = null;
        nextBtn = null;
        chipList = null;
        emptyView = null;
        chipAdapter = null;
        chipStyle = null;
        invalidatePackedCache();
    }

    private void invalidatePackedCache() {
        visibleTags = Collections.emptyList();
        packedRows = Collections.emptyList();
        tagRowIndex = Collections.emptyMap();
        packedGroupId = Long.MIN_VALUE;
        packedWidth = 0;
        packedSnapshot = null;
        packedComplete = false;
        packedByGroup.clear();
    }

    void cancelPendingAdvance() {
        if (pendingAdvance != null) {
            mainHandler.removeCallbacks(pendingAdvance);
            pendingAdvance = null;
        }
    }

    private void scheduleMetadataFlush() {
        metadataDirty = true;
        mainHandler.removeCallbacks(flushMetadataRunnable);
        mainHandler.postDelayed(flushMetadataRunnable, METADATA_FLUSH_DEBOUNCE_MS);
    }

    private void flushMetadataQueue() {
        mainHandler.removeCallbacks(flushMetadataRunnable);
        if (!metadataDirty) return;
        metadataDirty = false;
        TaskUi.quickWriteWorker.execute(() -> MetadataQueue.changed(appContext));
    }

    private int computeSheetHeight() {
        int rawHeight = activity.getResources().getDisplayMetrics().heightPixels;
        int screenH = rawHeight > 0 ? rawHeight : Ui.dp(activity, 800);
        int desired = Math.round(screenH * 0.50f);
        int minH = Ui.dp(activity, 260);
        int maxH = Math.max(minH, Math.min(Ui.dp(activity, 480), Math.round(screenH * 0.56f)));
        return Math.max(minH, Math.min(desired, maxH));
    }

    private int currentUiMode() {
        return activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
    }

    private void ensureViews() {
        int desiredHeight = computeSheetHeight();
        int uiMode = currentUiMode();
        if (overlay != null && builtSheetHeight == desiredHeight && builtUiMode == uiMode) {
            return;
        }
        if (overlay != null && overlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        }
        invalidatePackedCache();
        builtSheetHeight = desiredHeight;
        builtUiMode = uiMode;
        buildViews(desiredHeight);
    }

    private void buildViews(int sheetHeight) {
        chipStyle = new ChipStyleCache(activity);
        int hPad = chipStyle.listPadH;

        overlay = new SwipeOverlayLayout(activity, this);
        overlay.setId(R.id.tagSheetOverlay);
        overlay.setClickable(true);

        scrim = new View(activity);
        scrim.setId(R.id.tagSheetScrim);
        scrim.setBackgroundColor(0x4D000000);
        scrim.setContentDescription(activity.getString(R.string.viewer_tag_sheet_scrim_desc));
        scrim.setOnClickListener(v -> dismiss(true));
        attachScrimTouchDismiss(scrim);
        overlay.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        card = new LinearLayout(activity);
        card.setId(R.id.tagSheetCard);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setElevation(Ui.dp(activity, 12));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(activity.getColor(R.color.surface));
        float topRadius = Ui.dp(activity, 20);
        cardBg.setCornerRadii(new float[]{topRadius, topRadius, topRadius, topRadius, 0, 0, 0, 0});
        cardBg.setStroke(Ui.dp(activity, 1), activity.getColor(R.color.line));
        card.setBackground(cardBg);

        // Compact drag-to-dismiss header zone (drag pill + Row 1 + Row 2)
        LinearLayout dragZone = new LinearLayout(activity);
        dragZone.setOrientation(LinearLayout.VERTICAL);

        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(activity.getColor(R.color.line));
        handleBg.setCornerRadius(Ui.dp(activity, 2));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(Ui.dp(activity, 36), Ui.dp(activity, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.topMargin = Ui.dp(activity, 8);
        handleLp.bottomMargin = Ui.dp(activity, 4);
        dragZone.addView(handle, handleLp);

        // Row 1: "快速打标签" + x / y  +  Auto-advance switch  +  Full edit
        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        row1.setPadding(hPad, Ui.dp(activity, 2), hPad, Ui.dp(activity, 2));

        TextView titleView = new TextView(activity);
        titleView.setId(R.id.tagSheetTitle);
        titleView.setText(R.string.viewer_tag_sheet_title);
        titleView.setTextColor(activity.getColor(R.color.text));
        titleView.setTextSize(14);
        titleView.setTypeface(null, Typeface.BOLD);
        titleView.setSingleLine(true);
        row1.addView(titleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        counterView = new TextView(activity);
        counterView.setId(R.id.tagSheetCounter);
        counterView.setTextColor(activity.getColor(R.color.muted));
        counterView.setTextSize(13);
        counterView.setTypeface(null, Typeface.BOLD);
        counterView.setSingleLine(true);
        LinearLayout.LayoutParams counterLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        counterLp.leftMargin = Ui.dp(activity, 8);
        row1.addView(counterView, counterLp);

        View row1Spacer = new View(activity);
        row1.addView(row1Spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        autoAdvanceSwitch = new Switch(activity);
        autoAdvanceSwitch.setId(R.id.tagSheetAutoAdvance);
        autoAdvanceSwitch.setText(R.string.viewer_tag_auto_advance);
        autoAdvanceSwitch.setTextColor(activity.getColor(R.color.muted));
        autoAdvanceSwitch.setTextSize(12);
        autoAdvanceSwitch.setSwitchPadding(Ui.dp(activity, 4));
        autoAdvanceSwitch.setMinHeight(Ui.dp(activity, 36));
        autoAdvanceSwitch.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean(PREF_AUTO_ADVANCE, isChecked).apply());
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.rightMargin = Ui.dp(activity, 8);
        row1.addView(autoAdvanceSwitch, swLp);

        fullEditorBtn = new TextView(activity);
        fullEditorBtn.setId(R.id.tagSheetFullEditor);
        fullEditorBtn.setText(R.string.viewer_tag_full_editor);
        fullEditorBtn.setTextColor(GalleryPalette.accent(activity));
        fullEditorBtn.setTextSize(12);
        fullEditorBtn.setTypeface(null, Typeface.BOLD);
        fullEditorBtn.setGravity(Gravity.CENTER);
        fullEditorBtn.setMinHeight(Ui.dp(activity, 34));
        fullEditorBtn.setPadding(Ui.dp(activity, 10), Ui.dp(activity, 4), Ui.dp(activity, 10), Ui.dp(activity, 4));
        fullEditorBtn.setBackground(pillDrawable(withAlpha(GalleryPalette.accent(activity), 28),
                withAlpha(GalleryPalette.accent(activity), 90), Ui.dp(activity, 17)));
        fullEditorBtn.setClickable(true);
        fullEditorBtn.setFocusable(true);
        fullEditorBtn.setOnClickListener(v -> {
            if (onOpenFullEditor != null) onOpenFullEditor.run();
        });
        row1.addView(fullEditorBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dragZone.addView(row1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Row 2: Left tag group selector + Right Prev/Next buttons (right-thumb friendly)
        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        row2.setPadding(hPad, Ui.dp(activity, 4), hPad, Ui.dp(activity, 6));

        groupSelector = new TextView(activity);
        groupSelector.setId(R.id.tagSheetGroupSelector);
        groupSelector.setTextColor(activity.getColor(R.color.text));
        groupSelector.setTextSize(13);
        groupSelector.setTypeface(null, Typeface.BOLD);
        groupSelector.setSingleLine(true);
        groupSelector.setEllipsize(TextUtils.TruncateAt.END);
        groupSelector.setGravity(Gravity.CENTER_VERTICAL);
        groupSelector.setMinHeight(Ui.dp(activity, 36));
        groupSelector.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 4), Ui.dp(activity, 12), Ui.dp(activity, 4));
        groupSelector.setBackground(pillDrawable(activity.getColor(R.color.ink),
                activity.getColor(R.color.line), Ui.dp(activity, 18)));
        groupSelector.setContentDescription(activity.getString(R.string.viewer_tag_group_selector_desc));
        groupSelector.setClickable(true);
        groupSelector.setFocusable(true);
        groupSelector.setOnClickListener(v -> showGroupMenu());
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        groupLp.rightMargin = Ui.dp(activity, 8);
        row2.addView(groupSelector, groupLp);

        prevBtn = buildNavButton(R.id.tagSheetPrev, R.string.viewer_prev, -1);
        row2.addView(prevBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        nextBtn = buildNavButton(R.id.tagSheetNext, R.string.viewer_next, 1);
        LinearLayout.LayoutParams nextLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nextLp.leftMargin = Ui.dp(activity, 6);
        row2.addView(nextBtn, nextLp);

        dragZone.addView(row2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        attachSheetDragDismiss(dragZone);
        card.addView(dragZone, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(activity);
        divider.setBackgroundColor(activity.getColor(R.color.line));
        card.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 1)));

        // Remaining height dedicated to virtualized colorful tag chips
        FrameLayout chipHost = new FrameLayout(activity);
        chipHost.setId(R.id.tagSheetScroll);

        chipList = new RecyclerView(activity);
        chipList.setId(R.id.tagSheetChips);
        chipList.setLayoutManager(new LinearLayoutManager(activity, RecyclerView.VERTICAL, false));
        chipList.setHasFixedSize(true);
        chipList.setItemAnimator(null);
        chipList.setItemViewCacheSize(8);
        chipList.setClipToPadding(false);
        chipList.setPadding(hPad, chipStyle.listPadTop, hPad, chipStyle.listPadBottom);
        chipAdapter = new ChipRowAdapter();
        chipList.setAdapter(chipAdapter);
        chipList.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int newW = (right - left) - v.getPaddingLeft() - v.getPaddingRight();
            if (newW > 0 && packedWidth > 0 && newW != packedWidth && !visibleTags.isEmpty() && isShowing()) {
                int token = ++bindGeneration;
                bindCatalogRows(visibleTags, activeSnapshot, selectedGroupId, token);
            }
        });
        chipHost.addView(chipList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(activity);
        emptyView.setText(R.string.viewer_tag_empty_group);
        emptyView.setTextColor(activity.getColor(R.color.muted));
        emptyView.setTextSize(13);
        emptyView.setPadding(hPad + Ui.dp(activity, 4), Ui.dp(activity, 16), hPad + Ui.dp(activity, 4), Ui.dp(activity, 16));
        emptyView.setVisibility(View.GONE);
        chipHost.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        card.addView(chipHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sheetHeight, Gravity.BOTTOM);
        overlay.addView(card, cardLp);
    }

    private TextView buildNavButton(int id, int textRes, int delta) {
        TextView btn = new TextView(activity);
        btn.setId(id);
        btn.setText(textRes);
        btn.setTextColor(activity.getColor(R.color.text));
        btn.setTextSize(12);
        btn.setGravity(Gravity.CENTER);
        btn.setMinHeight(Ui.dp(activity, 36));
        btn.setPadding(Ui.dp(activity, 11), Ui.dp(activity, 4), Ui.dp(activity, 11), Ui.dp(activity, 4));
        btn.setBackground(pillDrawable(activity.getColor(R.color.ink),
                activity.getColor(R.color.line), Ui.dp(activity, 18)));
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setOnClickListener(v -> {
            if (!btn.isEnabled()) return;
            cancelPendingAdvance();
            if (onNavigate != null) onNavigate.accept(delta);
        });
        return btn;
    }

    private void handleHorizontalSwipeNavigate(int delta) {
        cancelPendingAdvance();
        boolean canNavigate = (delta < 0 && currentIndex > 0)
                || (delta > 0 && currentIndex + 1 < currentTotal);
        if (!canNavigate || onNavigate == null) return;
        try {
            Haptics.perform(card, HapticFeedbackConstants.CLOCK_TICK);
        } catch (RuntimeException ignored) {}
        onNavigate.accept(delta);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachScrimTouchDismiss(View targetScrim) {
        final int touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        final int dismissDistance = Ui.dp(activity, 64);
        final int dismissVelocity = Ui.dp(activity, 600);
        targetScrim.setOnTouchListener(new View.OnTouchListener() {
            float downX;
            float downY;
            float downRawY;
            boolean draggingDown;
            boolean movedBeyondSlop;
            VelocityTracker velocity;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX();
                        downY = event.getY();
                        downRawY = event.getRawY();
                        draggingDown = false;
                        movedBeyondSlop = false;
                        if (velocity != null) velocity.recycle();
                        velocity = VelocityTracker.obtain();
                        velocity.addMovement(event);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (velocity != null) velocity.addMovement(event);
                        float dx = event.getX() - downX;
                        float dyLocal = event.getY() - downY;
                        float dyRaw = event.getRawY() - downRawY;
                        float dy = Math.abs(dyRaw) >= Math.abs(dyLocal) ? dyRaw : dyLocal;
                        if (Math.hypot(dx, dy) > touchSlop) {
                            movedBeyondSlop = true;
                        }
                        if (!draggingDown && dy > touchSlop && dy >= Math.abs(dx)) {
                            draggingDown = true;
                            card.animate().cancel();
                        }
                        if (draggingDown) {
                            card.setTranslationY(Math.max(0f, dy));
                            float ratio = Math.min(1f, Math.max(0f, dy) / Math.max(1f, card.getHeight()));
                            scrim.setAlpha(1f - ratio * 0.8f);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        float velY = 0f;
                        if (velocity != null) {
                            velocity.addMovement(event);
                            velocity.computeCurrentVelocity(1000);
                            velY = velocity.getYVelocity();
                            velocity.recycle();
                            velocity = null;
                        }
                        if (draggingDown) {
                            draggingDown = false;
                            if (card.getTranslationY() >= dismissDistance || velY > dismissVelocity) {
                                dismiss(true);
                            } else {
                                card.animate().translationY(0f).setDuration(140)
                                        .setInterpolator(new DecelerateInterpolator()).start();
                                scrim.animate().alpha(1f).setDuration(140).start();
                            }
                        } else if (!movedBeyondSlop) {
                            v.performClick();
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        if (velocity != null) {
                            velocity.recycle();
                            velocity = null;
                        }
                        if (draggingDown) {
                            draggingDown = false;
                            card.setTranslationY(0f);
                            scrim.setAlpha(1f);
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private static final class SwipeOverlayLayout extends FrameLayout {
        private final ViewerTagSheet owner;
        private final int touchSlop;
        private final int edgeGuardPx;
        private final int swipeDistancePx;
        private final int swipeMinDistWithVelPx;
        private final int swipeVelocityPxPerSec;
        private final int[] childLoc = new int[2];
        private final int[] overlayLoc = new int[2];

        private float downX;
        private float downY;
        private boolean ignoreHorizontal;
        private boolean axisLocked;
        private boolean horizontalSwiping;
        private VelocityTracker velocityTracker;

        SwipeOverlayLayout(Context context, ViewerTagSheet owner) {
            super(context);
            this.owner = owner;
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            edgeGuardPx = Ui.dp(context, 24);
            swipeDistancePx = Ui.dp(context, 56);
            swipeMinDistWithVelPx = Ui.dp(context, 24);
            swipeVelocityPxPerSec = Ui.dp(context, 450);
        }

        private boolean isPointInsideChild(View child, float localX, float localY) {
            if (child == null || child.getVisibility() != View.VISIBLE) return false;
            child.getLocationInWindow(childLoc);
            getLocationInWindow(overlayLoc);
            float left = childLoc[0] - overlayLoc[0];
            float top = childLoc[1] - overlayLoc[1];
            return localX >= left && localX <= left + child.getWidth()
                    && localY >= top && localY <= top + child.getHeight();
        }

        private void resetTracking() {
            ignoreHorizontal = false;
            axisLocked = false;
            horizontalSwiping = false;
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (owner.dismissing) {
                resetTracking();
                return false;
            }
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = ev.getX();
                downY = ev.getY();
                axisLocked = false;
                horizontalSwiping = false;
                int w = getWidth();
                boolean nearEdge = w > 0 && (downX < edgeGuardPx || downX > w - edgeGuardPx);
                boolean onSwitch = isPointInsideChild(owner.autoAdvanceSwitch, downX, downY);
                ignoreHorizontal = nearEdge || onSwitch;
                if (velocityTracker != null) velocityTracker.recycle();
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(ev);
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (velocityTracker != null) velocityTracker.addMovement(ev);
                if (horizontalSwiping) return true;
                if (ignoreHorizontal || axisLocked) return false;
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    axisLocked = true;
                    horizontalSwiping = true;
                    return true;
                }
                if (Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                    axisLocked = true;
                    horizontalSwiping = false;
                    return false;
                }
                return false;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                resetTracking();
            }
            return false;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!horizontalSwiping) {
                return super.onTouchEvent(ev);
            }
            if (velocityTracker != null) velocityTracker.addMovement(ev);
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_MOVE) {
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                float dx = ev.getX() - downX;
                float velX = 0f;
                if (velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000);
                    velX = velocityTracker.getXVelocity();
                }
                resetTracking();
                boolean trigger = Math.abs(dx) >= swipeDistancePx
                        || (Math.abs(velX) >= swipeVelocityPxPerSec && Math.abs(dx) >= swipeMinDistWithVelPx);
                if (trigger && !owner.dismissing) {
                    int delta = dx < 0f ? 1 : -1;
                    owner.handleHorizontalSwipeNavigate(delta);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                resetTracking();
                return true;
            }
            return true;
        }

        @Override
        protected void onDetachedFromWindow() {
            resetTracking();
            super.onDetachedFromWindow();
        }
    }

    private void attachSheetDragDismiss(View dragZone) {
        final int touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        final int dismissDistance = Ui.dp(activity, 64);
        dragZone.setOnTouchListener(new View.OnTouchListener() {
            float downRawY;
            boolean dragging;
            VelocityTracker velocity;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawY = event.getRawY();
                        dragging = false;
                        if (velocity != null) velocity.recycle();
                        velocity = VelocityTracker.obtain();
                        velocity.addMovement(event);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (velocity != null) velocity.addMovement(event);
                        float dy = event.getRawY() - downRawY;
                        if (!dragging && dy > touchSlop) {
                            dragging = true;
                            card.animate().cancel();
                        }
                        if (dragging) {
                            card.setTranslationY(Math.max(0f, dy));
                            float ratio = Math.min(1f, Math.max(0f, dy) / Math.max(1f, card.getHeight()));
                            scrim.setAlpha(1f - ratio * 0.8f);
                            return true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float velY = 0f;
                        if (velocity != null) {
                            velocity.addMovement(event);
                            velocity.computeCurrentVelocity(1000);
                            velY = velocity.getYVelocity();
                            velocity.recycle();
                            velocity = null;
                        }
                        if (dragging) {
                            dragging = false;
                            if (card.getTranslationY() >= dismissDistance || velY > Ui.dp(activity, 600)) {
                                dismiss(true);
                            } else {
                                card.animate().translationY(0f).setDuration(140)
                                        .setInterpolator(new DecelerateInterpolator()).start();
                                scrim.animate().alpha(1f).setDuration(140).start();
                            }
                            return true;
                        }
                        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            v.performClick();
                        }
                        return false;
                    default:
                        return false;
                }
            }
        });
    }

    private void animateOpen() {
        scrim.animate().cancel();
        card.animate().cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            scrim.setAlpha(1f);
            card.setTranslationY(0f);
            return;
        }
        int height = computeSheetHeight();
        scrim.setAlpha(0f);
        card.setTranslationY(height);
        scrim.animate().alpha(1f).setDuration(ANIM_SHOW_MS).start();
        card.animate()
                .translationY(0f)
                .setDuration(ANIM_SHOW_MS)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
    }

    private long savedGroupId() {
        try {
            // A missing preference selects the first group, unlike an explicit "all tags".
            return prefs.getLong(PREF_SELECTED_GROUP, Long.MIN_VALUE);
        } catch (ClassCastException wrongType) {
            // A restored display setting may contain an Integer. Repair only this key.
            Object value = prefs.getAll().get(PREF_SELECTED_GROUP);
            if (value instanceof Long id) return id;
            if (value instanceof Integer id) {
                prefs.edit().putLong(PREF_SELECTED_GROUP, id.longValue()).apply();
                return id.longValue();
            }
            prefs.edit().remove(PREF_SELECTED_GROUP).apply();
            return Long.MIN_VALUE;
        }
    }

    private long resolveSelectedGroup(List<TagGroups.Group> groups) {
        return resolveSelectedGroup(groups, savedGroupId());
    }

    private static long resolveSelectedGroup(List<TagGroups.Group> groups, long saved) {
        if (saved == TagGroups.ALL || (saved != Long.MIN_VALUE && findGroup(groups, saved) != null)) return saved;
        return groups.isEmpty() ? TagGroups.ALL : groups.get(0).id;
    }

    private static TagGroups.Group findGroup(List<TagGroups.Group> groups, long id) {
        for (int i = 0; i < groups.size(); i++) {
            TagGroups.Group g = groups.get(i);
            if (g.id == id) return g;
        }
        return null;
    }

    private void updateGroupSelectorLabel() {
        if (groupSelector == null) return;
        groupSelector.setEnabled(true);
        TagGroups.Group active = selectedGroupId == TagGroups.ALL ? null : findGroup(availableGroups, selectedGroupId);
        String name = active != null ? active.name : activity.getString(R.string.viewer_tag_all_tags);
        groupSelector.setText(name + " ▾");
    }

    private void showGroupMenu() {
        TagCatalogCache.Snapshot snap = TagCatalogCache.snapshot(db);
        activeSnapshot = snap;
        availableGroups = snap.groups;
        PopupMenu menu = new PopupMenu(activity, groupSelector);
        for (int i = 0; i < availableGroups.size(); i++) {
            TagGroups.Group g = availableGroups.get(i);
            menu.getMenu().add(0, i, i, g.name);
        }
        int allItemId = availableGroups.size();
        menu.getMenu().add(0, allItemId, allItemId, R.string.viewer_tag_all_tags);
        menu.setOnMenuItemClickListener(item -> {
            int itemId = item.getItemId();
            if (itemId == allItemId) {
                selectedGroupId = TagGroups.ALL;
            } else if (itemId >= 0 && itemId < availableGroups.size()) {
                selectedGroupId = availableGroups.get(itemId).id;
            } else {
                return false;
            }
            prefs.edit().putLong(PREF_SELECTED_GROUP, selectedGroupId).apply();
            updateGroupSelectorLabel();
            int token = ++bindGeneration;
            List<Models.Tag> tags = TagCatalogCache.tagsForGroup(db, activeSnapshot, selectedGroupId);
            bindCatalogRows(tags, activeSnapshot, selectedGroupId, token);
            if (chipList != null) chipList.scrollToPosition(0);
            return true;
        });
        menu.show();
    }

    private Set<Long> readAppliedTagIds(long mediaId) {
        // A writer may commit and remove its entry while SQLite is returning an older
        // snapshot. Capture the latest intent first, without holding the lock across I/O.
        Map<Long, PendingMutation> pending;
        synchronized (pendingLock) {
            Map<Long, PendingMutation> live = pendingMutations.get(mediaId);
            pending = live == null ? null : new HashMap<>(live);
        }
        Set<Long> ids = db.getTagIdsForMedia(mediaId);
        if (pending != null) {
            for (Map.Entry<Long, PendingMutation> entry : pending.entrySet()) {
                if (entry.getValue().applied) ids.add(entry.getKey());
                else ids.remove(entry.getKey());
            }
        }
        return ids;
    }

    private void applyAppliedTagDiff(Set<Long> nextApplied) {
        if (chipAdapter == null) {
            appliedTagIds.clear();
            appliedTagIds.addAll(nextApplied);
            return;
        }
        Set<Integer> affectedRows = new HashSet<>();
        for (Long id : appliedTagIds) {
            if (!nextApplied.contains(id)) {
                Integer row = tagRowIndex.get(id);
                if (row != null) affectedRows.add(row);
            }
        }
        for (Long id : nextApplied) {
            if (!appliedTagIds.contains(id)) {
                Integer row = tagRowIndex.get(id);
                if (row != null) affectedRows.add(row);
            }
        }
        appliedTagIds.clear();
        appliedTagIds.addAll(nextApplied);
        for (int rowIndex : affectedRows) {
            rebindRow(rowIndex);
        }
    }

    private void rebindRow(int rowIndex) {
        if (chipList == null || chipAdapter == null || rowIndex < 0 || rowIndex >= chipAdapter.getItemCount()) {
            return;
        }
        RecyclerView.ViewHolder holder = chipList.findViewHolderForAdapterPosition(rowIndex);
        if (holder instanceof ChipRowViewHolder) {
            chipAdapter.bindRow((ChipRowViewHolder) holder, rowIndex);
        } else {
            chipAdapter.notifyItemChanged(rowIndex);
        }
    }

    private void updateHeader() {
        if (counterView != null) {
            counterView.setText((currentIndex + 1) + " / " + Math.max(1, currentTotal));
        }
        if (prevBtn != null) {
            boolean hasPrev = currentIndex > 0;
            prevBtn.setEnabled(hasPrev);
            prevBtn.setAlpha(hasPrev ? 1f : 0.35f);
        }
        if (nextBtn != null) {
            boolean hasNext = currentIndex + 1 < currentTotal;
            nextBtn.setEnabled(hasNext);
            nextBtn.setAlpha(hasNext ? 1f : 0.35f);
        }
    }

    private int resolveAvailableChipWidth() {
        if (chipList != null && chipList.getWidth() > 0) {
            return Math.max(Ui.dp(activity, 120),
                    chipList.getWidth() - chipList.getPaddingLeft() - chipList.getPaddingRight());
        }
        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int w = screenW > 0 ? screenW : Ui.dp(activity, 360);
        return Math.max(Ui.dp(activity, 120), w - chipStyle.listPadH * 2);
    }

    private void showEmptyState() {
        if (chipList != null) chipList.setVisibility(View.GONE);
        if (emptyView != null) emptyView.setVisibility(View.VISIBLE);
    }

    private void showChipList() {
        if (emptyView != null) emptyView.setVisibility(View.GONE);
        if (chipList != null) chipList.setVisibility(View.VISIBLE);
    }

    private void bindCatalogRows(List<Models.Tag> tags, TagCatalogCache.Snapshot snap, long groupId, int token) {
        if (chipAdapter == null || chipStyle == null) return;
        visibleTags = tags;
        int availWidth = resolveAvailableChipWidth();
        if (packedSnapshot != snap || packedWidth != availWidth) {
            packedByGroup.clear();
        }

        if (tags.isEmpty()) {
            packedRows = Collections.emptyList();
            tagRowIndex = Collections.emptyMap();
            packedGroupId = groupId;
            packedWidth = availWidth;
            packedSnapshot = snap;
            packedComplete = true;
            chipAdapter.setRows(Collections.emptyList());
            showEmptyState();
            return;
        }

        showChipList();
        boolean cacheable = !TagCatalogCache.hasDynamicShortcuts(snap, groupId);
        if (cacheable) {
            PackedRows cachedPack = packedByGroup.get(groupId);
            if (cachedPack != null) {
                packedRows = cachedPack.rows;
                tagRowIndex = cachedPack.tagRowIndex;
                packedGroupId = groupId;
                packedWidth = availWidth;
                packedSnapshot = snap;
                packedComplete = true;
                chipAdapter.setRows(packedRows);
                return;
            }
        }

        if (tags.size() <= SYNC_PACK_THRESHOLD) {
            PackedRows packed = packRows(tags, availWidth, chipStyle.measurePaint,
                    chipStyle.chipPadH, chipStyle.boldSlopPx, chipStyle.minChipWidthPx, chipStyle.hGap);
            packedRows = packed.rows;
            tagRowIndex = packed.tagRowIndex;
            packedGroupId = groupId;
            packedWidth = availWidth;
            packedSnapshot = snap;
            packedComplete = true;
            if (cacheable) packedByGroup.put(groupId, packed);
            chipAdapter.setRows(packedRows);
            return;
        }

        // Progressive two-stage packing for large tag catalogs:
        // Stage 1 packs the visible viewport slice synchronously (< 0.5ms) so frame 0 renders chips immediately.
        List<Models.Tag> initialSlice = tags.subList(0, INITIAL_PACK_SLICE);
        PackedRows initialPacked = packRows(initialSlice, availWidth, chipStyle.measurePaint,
                chipStyle.chipPadH, chipStyle.boldSlopPx, chipStyle.minChipWidthPx, chipStyle.hGap);
        packedRows = initialPacked.rows;
        tagRowIndex = initialPacked.tagRowIndex;
        packedGroupId = groupId;
        packedWidth = availWidth;
        packedSnapshot = snap;
        packedComplete = false;
        chipAdapter.setRows(packedRows);

        // Stage 2 packs the complete catalog off the main thread and appends the remaining rows seamlessly.
        final int prefixCount = initialPacked.rows.size();
        final TextPaint bgPaint = chipStyle.copyMeasurePaint();
        final int padH = chipStyle.chipPadH;
        final int boldSlop = chipStyle.boldSlopPx;
        final int minChipW = chipStyle.minChipWidthPx;
        final int hGap = chipStyle.hGap;
        TaskUi.presentationWorker.execute(() -> {
            PackedRows full = packRows(tags, availWidth, bgPaint, padH, boldSlop, minChipW, hGap);
            mainHandler.post(() -> {
                if (token != bindGeneration || !isShowing() || selectedGroupId != groupId) return;
                packedRows = full.rows;
                tagRowIndex = full.tagRowIndex;
                packedGroupId = groupId;
                packedWidth = availWidth;
                packedSnapshot = snap;
                packedComplete = true;
                if (cacheable) packedByGroup.put(groupId, full);
                chipAdapter.replaceRowsFromPrefix(full.rows, prefixCount);
            });
        });
    }

    private static PackedRows packRows(List<Models.Tag> tags,
                                       int availableWidth,
                                       TextPaint paint,
                                       int chipPadH,
                                       int boldSlopPx,
                                       int minChipWidthPx,
                                       int hGap) {
        int tagCount = tags.size();
        List<ChipRow> rows = new ArrayList<>(Math.max(8, tagCount / 4));
        Map<Long, Integer> rowIndex = new HashMap<>(Math.max(16, (int) (tagCount / 0.75f) + 1));
        List<Models.Tag> currentTags = new ArrayList<>(8);
        int[] currentWidths = new int[8];
        int currentSize = 0;
        int usedWidth = 0;

        for (int i = 0; i < tagCount; i++) {
            Models.Tag tag = tags.get(i);
            String label = tag.name == null ? "" : tag.name;
            float measured = paint.measureText(label);
            int chipW = Math.min(availableWidth,
                    Math.max(minChipWidthPx, (int) Math.ceil(measured) + chipPadH * 2 + boldSlopPx));

            if (currentSize > 0 && usedWidth + chipW > availableWidth) {
                int rIdx = rows.size();
                rows.add(new ChipRow(currentTags, trimIntArray(currentWidths, currentSize)));
                for (int j = 0; j < currentSize; j++) {
                    rowIndex.put(currentTags.get(j).id, rIdx);
                }
                currentTags = new ArrayList<>(8);
                currentWidths = new int[8];
                currentSize = 0;
                usedWidth = 0;
            }
            if (currentSize == currentWidths.length) {
                int[] expanded = new int[currentWidths.length * 2];
                System.arraycopy(currentWidths, 0, expanded, 0, currentSize);
                currentWidths = expanded;
            }
            currentTags.add(tag);
            currentWidths[currentSize++] = chipW;
            usedWidth += chipW + hGap;
        }
        if (currentSize > 0) {
            int rIdx = rows.size();
            rows.add(new ChipRow(currentTags, trimIntArray(currentWidths, currentSize)));
            for (int j = 0; j < currentSize; j++) {
                rowIndex.put(currentTags.get(j).id, rIdx);
            }
        }
        return new PackedRows(rows, rowIndex);
    }

    private static int[] trimIntArray(int[] src, int len) {
        if (src.length == len) return src;
        int[] out = new int[len];
        System.arraycopy(src, 0, out, 0, len);
        return out;
    }

    private void toggleTag(Models.Tag tag, TextView chipView) {
        if (!isShowing() || activeSnapshot == null || currentMedia == null || tag == null) return;
        if (activity instanceof ViewerActivity owner && owner.shuffle!=null
                && (!owner.viewing(currentMedia.id) || owner.blockedViewerAction())) return;
        selectionGeneration++;
        final long mediaId = currentMedia.id;
        final long tagId = tag.id;
        final boolean adding = !appliedTagIds.contains(tagId);
        if (adding) {
            appliedTagIds.add(tagId);
        } else {
            appliedTagIds.remove(tagId);
        }

        // Optimistic immediate UI update (zero drawable allocations, zero layout pass).
        if (chipView != null && chipStyle != null) {
            chipStyle.apply(chipView, tag, adding);
        } else {
            Integer row = tagRowIndex.get(tagId);
            if (row != null) rebindRow(row);
        }

        // Update ViewerChrome tag strip directly from memory without querying SQLite on main thread.
        if (onTagsMutated != null) {
            List<String> names = TagCatalogCache.resolveTagNames(db, activeSnapshot, appliedTagIds);
            onTagsMutated.accept(mediaId, names);
        }

        // Record pending mutation for read-your-own-writes consistency and commit in one background transaction.
        final long seq;
        synchronized (pendingLock) {
            seq = ++mutationSeq;
            pendingMutations.computeIfAbsent(mediaId, k -> new HashMap<>())
                    .put(tagId, new PendingMutation(adding, seq));
        }
        final long now = System.currentTimeMillis();
        TaskUi.quickWriteWorker.execute(() -> {
            try {
                db.toggleTagInTransaction(mediaId, tagId, adding, now);
            } finally {
                synchronized (pendingLock) {
                    Map<Long, PendingMutation> map = pendingMutations.get(mediaId);
                    if (map != null) {
                        PendingMutation current = map.get(tagId);
                        if (current != null && current.seq == seq) {
                            map.remove(tagId);
                            if (map.isEmpty()) pendingMutations.remove(mediaId);
                        }
                    }
                }
            }
        });
        scheduleMetadataFlush();

        if (adding && autoAdvanceSwitch != null && autoAdvanceSwitch.isChecked()
                && currentIndex + 1 < currentTotal && onNavigate != null) {
            cancelPendingAdvance();
            pendingAdvance = () -> {
                pendingAdvance = null;
                if (isShowing() && currentIndex + 1 < currentTotal) {
                    onNavigate.accept(1);
                }
            };
            mainHandler.postDelayed(pendingAdvance, AUTO_ADVANCE_DELAY_MS);
        }
    }

    private GradientDrawable pillDrawable(int fill, int stroke, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        d.setStroke(Ui.dp(activity, 1), stroke);
        return d;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    // ------------------------------------------------------------
    // Precomputed style cache & zero-allocation chip styling
    // ------------------------------------------------------------

    private static final class ChipVisual {
        final int fill;
        final int stroke;
        final int textColor;

        ChipVisual(int fill, int stroke, int textColor) {
            this.fill = fill;
            this.stroke = stroke;
            this.textColor = textColor;
        }
    }

    private static final class ChipStyleCache {
        final int textColor;
        final int fillAlpha;
        final int strokeAlpha;
        final int selectedStrokeColor;
        final int radiusPx;
        final int strokePx;
        final int hGap;
        final int vGap;
        final int chipPadH;
        final int chipPadV;
        final int chipMinH;
        final int listPadH;
        final int listPadTop;
        final int listPadBottom;
        final int boldSlopPx;
        final int minChipWidthPx;
        final Typeface normalTypeface;
        final Typeface boldTypeface;
        final TextPaint measurePaint;
        private final Map<Long, ChipVisual> visuals = new HashMap<>(64);

        ChipStyleCache(Context context) {
            int surfaceColor = context.getColor(R.color.surface);
            boolean lightSurface = Color.luminance(surfaceColor) > 0.5f;
            this.textColor = context.getColor(R.color.text);
            this.fillAlpha = lightSurface ? 22 : 34;
            this.strokeAlpha = lightSurface ? 160 : 150;
            this.selectedStrokeColor = withAlpha(Color.WHITE, 120);
            this.radiusPx = Ui.dp(context, 4);
            this.strokePx = Ui.dp(context, 1);
            this.hGap = Ui.dp(context, 6);
            this.vGap = Ui.dp(context, 6);
            this.chipPadH = Ui.dp(context, 8);
            this.chipPadV = Ui.dp(context, 4);
            this.chipMinH = Ui.dp(context, 30);
            this.listPadH = Ui.dp(context, 14);
            this.listPadTop = Ui.dp(context, 8);
            this.listPadBottom = Ui.dp(context, 12);
            this.boldSlopPx = Ui.dp(context, 3);
            this.minChipWidthPx = chipPadH * 2 + Ui.dp(context, 16);
            this.normalTypeface = Typeface.create(TagChipStyle.TYPEFACE, Typeface.NORMAL);
            this.boldTypeface = Typeface.create(TagChipStyle.TYPEFACE, Typeface.BOLD);

            DisplayMetrics dm = context.getResources().getDisplayMetrics();
            this.measurePaint = new TextPaint();
            this.measurePaint.setAntiAlias(true);
            this.measurePaint.setTypeface(boldTypeface);
            this.measurePaint.setTextSize(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, TagChipAdapter.COMPACT_TEXT_SIZE, dm));
        }

        TextPaint copyMeasurePaint() {
            TextPaint copy = new TextPaint(measurePaint);
            copy.setTypeface(boldTypeface);
            copy.setTextSize(measurePaint.getTextSize());
            return copy;
        }

        private ChipVisual visualFor(int baseColor, boolean selected) {
            long key = (((long) baseColor) << 1) | (selected ? 1L : 0L);
            ChipVisual cached = visuals.get(key);
            if (cached != null) return cached;
            ChipVisual fresh;
            if (selected) {
                int fg = Color.luminance(baseColor) > 0.35f ? 0xFF141824 : Color.WHITE;
                fresh = new ChipVisual(baseColor, selectedStrokeColor, fg);
            } else {
                fresh = new ChipVisual(withAlpha(baseColor, fillAlpha),
                        withAlpha(baseColor, strokeAlpha), textColor);
            }
            visuals.put(key, fresh);
            return fresh;
        }

        void apply(TextView chip, Models.Tag tag, boolean selected) {
            int baseColor = TagColors.resolvedColor(tag.id, tag.color);
            long key = (((long) baseColor) << 1) | (selected ? 1L : 0L);
            chip.setSelected(selected);
            if (!TextUtils.equals(chip.getText(), tag.name)) {
                chip.setText(tag.name);
            }
            Object prevKey = chip.getTag(R.id.tagSheetScroll);
            if (!(prevKey instanceof Long) || ((Long) prevKey) != key) {
                ChipVisual visual = visualFor(baseColor, selected);
                GradientDrawable bg = (GradientDrawable) chip.getBackground();
                if (bg == null) {
                    bg = new GradientDrawable();
                    bg.setCornerRadius(radiusPx);
                    chip.setBackground(bg);
                }
                bg.setColor(visual.fill);
                bg.setStroke(strokePx, visual.stroke);
                chip.setTextColor(visual.textColor);
                chip.setTypeface(selected ? boldTypeface : normalTypeface);
                chip.setTag(R.id.tagSheetScroll, key);
            }
            chip.setContentDescription(tag.name + (selected ? "，已选中" : "，未选中"));
        }
    }

    // ------------------------------------------------------------
    // Virtualized RecyclerView Adapter & ViewHolder
    // ------------------------------------------------------------

    private final class ChipRowViewHolder extends RecyclerView.ViewHolder {
        final LinearLayout rowLayout;
        final List<TextView> chips = new ArrayList<>(6);

        ChipRowViewHolder(LinearLayout rowLayout) {
            super(rowLayout);
            this.rowLayout = rowLayout;
        }

        TextView obtainChip(int index) {
            while (chips.size() <= index) {
                TextView chip = new TextView(activity);
                chip.setTextSize(TagChipAdapter.COMPACT_TEXT_SIZE);
                chip.setSingleLine(true);
                chip.setEllipsize(TextUtils.TruncateAt.END);
                chip.setGravity(Gravity.CENTER);
                chip.setMinHeight(chipStyle.chipMinH);
                chip.setPadding(chipStyle.chipPadH, chipStyle.chipPadV, chipStyle.chipPadH, chipStyle.chipPadV);
                chip.setClickable(true);
                chip.setFocusable(true);
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(chipStyle.radiusPx);
                chip.setBackground(bg);
                chip.setOnClickListener(v -> {
                    Object bound = v.getTag(R.id.tagSheetChips);
                    if (bound instanceof Models.Tag) {
                        toggleTag((Models.Tag) bound, (TextView) v);
                    }
                });
                chip.setLongClickable(true);
                chip.setOnLongClickListener(v -> {
                    Object bound = v.getTag(R.id.tagSheetChips);
                    if (bound instanceof Models.Tag tag && tag.id > 0) {
                        TagUi.openTagGallery(activity, v, tag.id, tag.name);
                        return true;
                    }
                    return false;
                });
                chips.add(chip);
                rowLayout.addView(chip, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            return chips.get(index);
        }
    }

    private final class ChipRowAdapter extends RecyclerView.Adapter<ChipRowViewHolder> {
        private List<ChipRow> rows = Collections.emptyList();

        @SuppressLint("NotifyDataSetChanged")
        void setRows(List<ChipRow> next) {
            rows = next == null ? Collections.emptyList() : next;
            notifyDataSetChanged();
        }

        @SuppressLint("NotifyDataSetChanged")
        void replaceRowsFromPrefix(List<ChipRow> full, int previousPrefixCount) {
            rows = full == null ? Collections.emptyList() : full;
            int total = rows.size();
            if (previousPrefixCount > 0 && total >= previousPrefixCount) {
                notifyItemChanged(previousPrefixCount - 1);
                if (total > previousPrefixCount) {
                    notifyItemRangeInserted(previousPrefixCount, total - previousPrefixCount);
                }
            } else {
                notifyDataSetChanged();
            }
        }

        @NonNull
        @Override
        public ChipRowViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LinearLayout row = new LinearLayout(parent.getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, 0, 0, chipStyle.vGap);
            row.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new ChipRowViewHolder(row);
        }

        @Override
        public void onBindViewHolder(@NonNull ChipRowViewHolder holder, int position) {
            bindRow(holder, position);
        }

        void bindRow(ChipRowViewHolder holder, int position) {
            ChipRow row = rows.get(position);
            int count = row.tags.size();
            for (int i = 0; i < count; i++) {
                Models.Tag tag = row.tags.get(i);
                TextView view = holder.obtainChip(i);
                view.setVisibility(View.VISIBLE);
                view.setTag(tag.id);
                view.setTag(R.id.tagSheetChips, tag);
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) view.getLayoutParams();
                int targetWidth = row.widths[i];
                int targetRightMargin = (i + 1 < count) ? chipStyle.hGap : 0;
                if (lp.width != targetWidth || lp.rightMargin != targetRightMargin) {
                    lp.width = targetWidth;
                    lp.rightMargin = targetRightMargin;
                    view.setLayoutParams(lp);
                }
                chipStyle.apply(view, tag, appliedTagIds.contains(tag.id));
            }
            for (int i = count; i < holder.chips.size(); i++) {
                holder.chips.get(i).setVisibility(View.GONE);
            }
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }
    }

    // ------------------------------------------------------------
    // Test helpers (package-private)
    // ------------------------------------------------------------

    void awaitPendingWorkForTest() throws Exception {
        flushMetadataQueue();
        TaskUi.interactionWorker.submit(() -> {}).get(10, TimeUnit.SECONDS);
        TaskUi.presentationWorker.submit(() -> {}).get(10, TimeUnit.SECONDS);
        TaskUi.quickWriteWorker.submit(() -> {}).get(10, TimeUnit.SECONDS);
    }

    RecyclerView chipRecyclerViewForTest() {
        return chipList;
    }

    FrameLayout overlayForTest() {
        return overlay;
    }

    int rowCountForTest() {
        return chipAdapter == null ? 0 : chipAdapter.getItemCount();
    }

    /** Lightweight wrapping flow layout for dense, colorful tag chips (shared with MediaDetails). */
    static final class ChipFlowLayout extends ViewGroup {
        private final int hGap;
        private final int vGap;

        ChipFlowLayout(Context context) {
            this(context, Ui.dp(context, 8), Ui.dp(context, 8));
        }

        ChipFlowLayout(Context context, int hGap, int vGap) {
            super(context);
            this.hGap = hGap;
            this.vGap = vGap;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int maxWidth = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                    ? Integer.MAX_VALUE : MeasureSpec.getSize(widthMeasureSpec);
            int availWidth = Math.max(0, maxWidth - getPaddingLeft() - getPaddingRight());
            int x = 0;
            int y = getPaddingTop();
            int rowHeight = 0;
            int usedWidth = 0;

            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int childWSpec = MeasureSpec.makeMeasureSpec(availWidth,
                        maxWidth == Integer.MAX_VALUE ? MeasureSpec.UNSPECIFIED : MeasureSpec.AT_MOST);
                int childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                child.measure(childWSpec, childHSpec);
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > 0 && x + cw > availWidth) {
                    y += rowHeight + vGap;
                    x = 0;
                    rowHeight = 0;
                }
                x += cw;
                usedWidth = Math.max(usedWidth, x);
                x += hGap;
                rowHeight = Math.max(rowHeight, ch);
            }
            int totalHeight = y + rowHeight + getPaddingBottom();
            int resolvedW = resolveSize(usedWidth + getPaddingLeft() + getPaddingRight(), widthMeasureSpec);
            int resolvedH = resolveSize(totalHeight, heightMeasureSpec);
            setMeasuredDimension(resolvedW, resolvedH);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int availWidth = Math.max(0, (r - l) - getPaddingLeft() - getPaddingRight());
            int x = getPaddingLeft();
            int y = getPaddingTop();
            int rowHeight = 0;

            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > getPaddingLeft() && (x - getPaddingLeft()) + cw > availWidth) {
                    y += rowHeight + vGap;
                    x = getPaddingLeft();
                    rowHeight = 0;
                }
                child.layout(x, y, x + cw, y + ch);
                x += cw + hGap;
                rowHeight = Math.max(rowHeight, ch);
            }
        }
    }
}
