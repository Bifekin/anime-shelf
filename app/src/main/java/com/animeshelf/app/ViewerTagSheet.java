package com.animeshelf.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * Immersive half-screen bottom tag sheet for rapid single-image tagging directly inside ViewerActivity.
 * Keeps the upper half of the image live and visible, maximizes chip space (no title text, no search
 * input, no redundant applied-tags strip), remembers the active tag group, saves immediately on tap,
 * and supports zero-flicker continuous tagging with optional auto-advance.
 */
final class ViewerTagSheet {
    static final String PREF_AUTO_ADVANCE = "autoAdvanceQuickTag";
    static final String PREF_SELECTED_GROUP = "viewerTagSheetGroup";
    private static final long AUTO_ADVANCE_DELAY_MS = 120L;
    private static final int ANIM_SHOW_MS = 180;
    private static final int ANIM_HIDE_MS = 150;

    private final Activity activity;
    private final AppDatabase db;
    private final TagGroups tagGroups;
    private final SharedPreferences prefs;
    private final IntConsumer onNavigate;
    private final Runnable onOpenFullEditor;
    private final Runnable onTagsMutated;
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
    private ChipFlowLayout chipContainer;

    private Models.MediaItem currentMedia;
    private int currentIndex;
    private int currentTotal;
    private long selectedGroupId = Long.MIN_VALUE;
    private List<TagGroups.Group> availableGroups = new ArrayList<>();
    private final List<Models.Tag> visibleTags = new ArrayList<>();
    private final Map<Long, TextView> chipViews = new LinkedHashMap<>();
    private final Set<Long> appliedTagIds = new HashSet<>();
    private boolean showing;
    private boolean dismissing;
    private Runnable pendingAdvance;

    ViewerTagSheet(Activity activity,
                   AppDatabase db,
                   IntConsumer onNavigate,
                   Runnable onOpenFullEditor,
                   Runnable onTagsMutated,
                   Runnable onDismissed) {
        this.activity = activity;
        this.db = db;
        this.tagGroups = new TagGroups(db);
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
        dismissing = false;
        showing = true;
        buildViews();
        host.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        currentMedia = media;
        currentIndex = index;
        currentTotal = total;
        autoAdvanceSwitch.setChecked(prefs.getBoolean(PREF_AUTO_ADVANCE, false));
        loadGroupsAndResolveSelection();
        loadAppliedTags();
        updateHeader();
        rebuildChips();

        animateOpen();
    }

    void bindMedia(Models.MediaItem media, int index, int total) {
        if (!isShowing() || media == null) return;
        cancelPendingAdvance();
        currentMedia = media;
        currentIndex = index;
        currentTotal = total;
        loadAppliedTags();
        updateHeader();
        refreshChipStatesInPlace();
    }

    void reloadCatalog() {
        if (!isShowing() || currentMedia == null) return;
        loadGroupsAndResolveSelection();
        loadAppliedTags();
        updateHeader();
        rebuildChips();
    }

    void dismiss() {
        dismiss(true);
    }

    void dismiss(boolean animate) {
        cancelPendingAdvance();
        if (overlay == null) {
            showing = false;
            dismissing = false;
            return;
        }
        if (dismissing) return;
        dismissing = true;
        showing = false;
        View targetOverlay = overlay;
        View targetCard = card;
        View targetScrim = scrim;
        Runnable finishRemove = () -> {
            if (targetOverlay.getParent() instanceof ViewGroup) {
                ((ViewGroup) targetOverlay.getParent()).removeView(targetOverlay);
            }
            if (overlay == targetOverlay) {
                overlay = null;
                scrim = null;
                card = null;
                chipViews.clear();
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

    private void cancelPendingAdvance() {
        if (pendingAdvance != null) {
            mainHandler.removeCallbacks(pendingAdvance);
            pendingAdvance = null;
        }
    }

    private int computeSheetHeight() {
        int rawHeight = activity.getResources().getDisplayMetrics().heightPixels;
        int screenH = rawHeight > 0 ? rawHeight : Ui.dp(activity, 800);
        int desired = Math.round(screenH * 0.50f);
        int minH = Ui.dp(activity, 260);
        int maxH = Math.max(minH, Math.min(Ui.dp(activity, 480), Math.round(screenH * 0.56f)));
        return Math.max(minH, Math.min(desired, maxH));
    }

    private void buildViews() {
        int sheetHeight = computeSheetHeight();
        int hPad = Ui.dp(activity, 14);

        overlay = new FrameLayout(activity);
        overlay.setId(R.id.tagSheetOverlay);
        overlay.setClickable(true);

        scrim = new View(activity);
        scrim.setId(R.id.tagSheetScrim);
        scrim.setBackgroundColor(0x4D000000);
        scrim.setContentDescription(activity.getString(R.string.viewer_tag_sheet_scrim_desc));
        scrim.setOnClickListener(v -> dismiss(true));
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
        fullEditorBtn.setTextColor(activity.getColor(R.color.accent));
        fullEditorBtn.setTextSize(12);
        fullEditorBtn.setTypeface(null, Typeface.BOLD);
        fullEditorBtn.setGravity(Gravity.CENTER);
        fullEditorBtn.setMinHeight(Ui.dp(activity, 34));
        fullEditorBtn.setPadding(Ui.dp(activity, 10), Ui.dp(activity, 4), Ui.dp(activity, 10), Ui.dp(activity, 4));
        fullEditorBtn.setBackground(pillDrawable(withAlpha(activity.getColor(R.color.accent), 28),
                withAlpha(activity.getColor(R.color.accent), 90), Ui.dp(activity, 17)));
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

        // Remaining height dedicated exclusively to colorful tag chips
        ScrollView chipScroll = new ScrollView(activity);
        chipScroll.setId(R.id.tagSheetScroll);
        chipScroll.setFillViewport(true);
        chipScroll.setClipToPadding(false);
        chipContainer = new ChipFlowLayout(activity, Ui.dp(activity, 6), Ui.dp(activity, 6));
        chipContainer.setId(R.id.tagSheetChips);
        chipContainer.setPadding(hPad, Ui.dp(activity, 8), hPad, Ui.dp(activity, 12));
        chipScroll.addView(chipContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(chipScroll, new LinearLayout.LayoutParams(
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

    private void loadGroupsAndResolveSelection() {
        availableGroups = tagGroups.groups();
        if (prefs.contains(PREF_SELECTED_GROUP)) {
            long saved = prefs.getLong(PREF_SELECTED_GROUP, TagGroups.ALL);
            if (saved == TagGroups.ALL || findGroup(saved) != null) {
                selectedGroupId = saved;
            } else {
                selectedGroupId = availableGroups.isEmpty() ? TagGroups.ALL : availableGroups.get(0).id;
            }
        } else {
            selectedGroupId = availableGroups.isEmpty() ? TagGroups.ALL : availableGroups.get(0).id;
        }
        updateGroupSelectorLabel();
    }

    private TagGroups.Group findGroup(long id) {
        for (TagGroups.Group g : availableGroups) {
            if (g.id == id) return g;
        }
        return null;
    }

    private void updateGroupSelectorLabel() {
        if (groupSelector == null) return;
        TagGroups.Group active = selectedGroupId == TagGroups.ALL ? null : findGroup(selectedGroupId);
        String name = active != null ? active.name : activity.getString(R.string.viewer_tag_all_tags);
        groupSelector.setText(name + " ▾");
    }

    private void showGroupMenu() {
        availableGroups = tagGroups.groups();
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
            rebuildChips();
            return true;
        });
        menu.show();
    }

    private void loadAppliedTags() {
        appliedTagIds.clear();
        if (currentMedia == null) return;
        for (Models.Tag t : db.getTagsForMedia(currentMedia.id)) {
            appliedTagIds.add(t.id);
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

    private List<Models.Tag> loadTagsForActiveGroup() {
        if (selectedGroupId == TagGroups.ALL) {
            return tagGroups.tags(TagGroups.ALL, "", 0);
        }
        List<Long> orderedIds = tagGroups.shortcuts(selectedGroupId);
        if (orderedIds.isEmpty()) return new ArrayList<>();
        List<Models.Tag> all = tagGroups.tags(TagGroups.ALL, "", 0);
        Map<Long, Models.Tag> byId = new HashMap<>(all.size() * 2);
        for (Models.Tag t : all) byId.put(t.id, t);
        List<Models.Tag> resolved = new ArrayList<>(orderedIds.size());
        for (long id : orderedIds) {
            Models.Tag t = byId.get(id);
            if (t != null) resolved.add(t);
        }
        return resolved;
    }

    private void rebuildChips() {
        if (chipContainer == null) return;
        chipContainer.removeAllViews();
        chipViews.clear();
        visibleTags.clear();
        visibleTags.addAll(loadTagsForActiveGroup());

        if (visibleTags.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText(R.string.viewer_tag_empty_group);
            empty.setTextColor(activity.getColor(R.color.muted));
            empty.setTextSize(13);
            empty.setPadding(Ui.dp(activity, 4), Ui.dp(activity, 16), Ui.dp(activity, 4), Ui.dp(activity, 16));
            chipContainer.addView(empty, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }

        for (Models.Tag tag : visibleTags) {
            TextView chip = createChipView(tag);
            chipViews.put(tag.id, chip);
            chipContainer.addView(chip, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private TextView createChipView(Models.Tag tag) {
        TextView chip = new TextView(activity);
        chip.setTag(tag.id);
        chip.setTextSize(TagChipAdapter.COMPACT_TEXT_SIZE);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setGravity(Gravity.CENTER);
        chip.setMinHeight(Ui.dp(activity, 30));
        chip.setPadding(Ui.dp(activity, 8), Ui.dp(activity, 4), Ui.dp(activity, 8), Ui.dp(activity, 4));
        chip.setClickable(true);
        chip.setFocusable(true);
        styleChip(chip, tag, appliedTagIds.contains(tag.id));
        chip.setOnClickListener(v -> toggleTag(tag, chip));
        return chip;
    }

    private void refreshChipStatesInPlace() {
        for (Models.Tag tag : visibleTags) {
            TextView chip = chipViews.get(tag.id);
            if (chip != null) {
                styleChip(chip, tag, appliedTagIds.contains(tag.id));
            }
        }
    }

    private void styleChip(TextView chip, Models.Tag tag, boolean selected) {
        int baseColor = TagColors.resolvedColor(tag.id, tag.color);
        int radius = Ui.dp(activity, 4);
        chip.setSelected(selected);
        chip.setText(tag.name);
        if (selected) {
            chip.setBackground(pillDrawable(baseColor, withAlpha(Color.WHITE, 120), radius));
            int fg = Color.luminance(baseColor) > 0.35f ? 0xFF141824 : Color.WHITE;
            chip.setTextColor(fg);
            chip.setTypeface(TagChipStyle.TYPEFACE, Typeface.BOLD);
        } else {
            boolean lightSurface = Color.luminance(activity.getColor(R.color.surface)) > 0.5f;
            int fillAlpha = lightSurface ? 22 : 34;
            int strokeAlpha = lightSurface ? 160 : 150;
            chip.setBackground(pillDrawable(withAlpha(baseColor, fillAlpha),
                    withAlpha(baseColor, strokeAlpha), radius));
            chip.setTextColor(activity.getColor(R.color.text));
            chip.setTypeface(TagChipStyle.TYPEFACE, Typeface.NORMAL);
        }
        chip.setContentDescription(tag.name + (selected ? "，已选中" : "，未选中"));
    }

    private void toggleTag(Models.Tag tag, TextView chip) {
        if (currentMedia == null) return;
        boolean adding = !appliedTagIds.contains(tag.id);
        if (adding) {
            db.addTagToMedia(currentMedia.id, tag.id, "MANUAL", 1.0);
            TagGroups.recordUse(db, tag.id, System.currentTimeMillis());
            appliedTagIds.add(tag.id);
        } else {
            db.removeTagFromMedia(currentMedia.id, tag.id);
            appliedTagIds.remove(tag.id);
        }
        MetadataQueue.changed(activity);
        styleChip(chip, tag, adding);
        if (onTagsMutated != null) onTagsMutated.run();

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

    /** Lightweight wrapping flow layout for dense, colorful tag chips. */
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
