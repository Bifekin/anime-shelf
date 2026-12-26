package com.animeshelf.app;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.RectF;
import android.os.Build;
import android.os.PersistableBundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.*;

import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockManager;
import java.util.List;

/** The scoped dialog owns all result views. No saved state, viewer gestures or persistent results. */
final class OcrDialog implements OcrSession.Listener {
    private final ViewerActivity owner;
    private final Models.MediaItem item;
    private final SearchStyle ui;
    private final Dialog dialog;
    private final TextView heading, hint;
    private final Button chinese, japanese;
    private final OcrCanvas canvas;
    private final ListView list;
    private final LinearLayout body;
    private final SearchWrap footer;
    private final ProgressBar spinner;
    private final OcrSession session;
    private final Runnable invalidate;
    private final Lines rows = new Lines();
    private List<OcrSession.Line> lines = List.of();
    private RectF area;
    private Button recognize;
    private String pendingCopy;
    private boolean selecting, useJapanese, closed, loading;
    private int active = -1;
    private final OcrIndex.Entry saved;
    private final int focus;
    private final String term;
    private final long revision;

    OcrDialog(ViewerActivity viewer, Models.MediaItem source) {
        this(viewer, source, null, -1, "");
    }
    OcrDialog(ViewerActivity viewer, Models.MediaItem source, OcrIndex.Entry saved, int focus, String term) {
        this.saved = saved;
        this.focus = focus;
        this.term = term;
        revision = OcrLookup.revision();
        owner = viewer;
        item = source;
        ui = new SearchStyle(viewer);
        session = new OcrSession(viewer, source, this, saved);
        dialog = new Dialog(owner);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window window = dialog.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        window.setBackgroundDrawableResource(R.drawable.bg_dialog_panel);
        window.setGravity(Gravity.CENTER);
        invalidate = () -> owner.runOnUiThread(this::close);

        var root = TagUi.column(viewer);
        root.setPadding(ui.side, ui.dp(10), ui.side, ui.dp(10));
        root.setSaveFromParentEnabled(false);
        root.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (Build.VERSION.SDK_INT >= 30)
            root.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        var top = ui.row();
        heading = ui.text("图片文字", 17, ui.ink, true);
        top.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        chinese = ui.action(top, "中文", () -> language(false));
        japanese = ui.action(top, "日文", () -> language(true));
        languages();
        if (saved != null) {
            chinese.setVisibility(View.GONE);
            japanese.setVisibility(View.GONE);
        }
        root.addView(top);
        hint = ui.text("", 13, ui.muted, false);
        hint.setPadding(0, ui.dp(6), 0, ui.dp(8));
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(hint);
        body = TagUi.column(viewer);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        canvas = new OcrCanvas(viewer);
        canvas.onChange(this::selectionChanged);
        list = new ListView(owner);
        list.setSaveEnabled(false);
        list.setDivider(null);
        list.setItemsCanFocus(true);
        spinner = new ProgressBar(owner);
        footer = new SearchWrap(viewer, Gravity.END, 6);
        footer.setPadding(0, ui.dp(10), 0, 0);
        root.addView(footer);
        dialog.setContentView(root);
        dialog.setOnDismissListener(d -> close());
    }

    void open(boolean region) {
        if (AppLockManager.needsUnlock(owner)) { close(); return; }
        dialog.show();
        owner.setImageTool(invalidate);
        AppLockManager.observeLock(invalidate, true);
        HiddenPrefs.observeVisibility(invalidate, true);
        if (saved != null) OcrLookup.observe(invalidate, true);
        request(null, region);
    }

    private boolean current() {
        if (!closed && dialog.isShowing() && OcrAccess.sameVersion(owner.currentImage(item.id), item)
                && (saved == null || revision == OcrLookup.revision()) && !AppLockManager.needsUnlock(owner)) return true;
        close();
        return false;
    }

    private void close() {
        if (closed) return;
        closed = true;
        AppLockManager.observeLock(invalidate, false);
        HiddenPrefs.observeVisibility(invalidate, false);
        if (saved != null) OcrLookup.observe(invalidate, false);
        session.close();
        clear();
        dialog.dismiss();
        owner.clearImageTool(invalidate);
    }

    private void clear() {
        recognize = null;
        active = -1;
        pendingCopy = null;
        canvas.clear();
        lines = List.of();
        list.setAdapter(null);
        footer.removeAllViews();
        body.removeAllViews();
    }

    private void languages() {
        ui.tool(chinese, null, !useJapanese);
        ui.tool(japanese, null, useJapanese);
    }

    private void language(boolean japanese) {
        if (useJapanese == japanese || !current()) return;
        useJapanese = japanese;
        languages();
        if (!selecting) request(area, false);
    }

    private Button action(String text, boolean primary, Runnable click) {
        Button button = ui.action(footer, text, click);
        ui.tool(button, null, false);
        if (primary) {
            ActionStyle.primary(button);
            // Keep the palette's full contrast on platforms that tint a ripple's initial state.
            button.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Ui.alpha(ui.onFill, 42)),
                    ui.shape(ui.fill, 4, 0), null));
        }
        return button;
    }

    private void request(RectF box, boolean select) {
        if (!current()) return;
        clear();
        loading = true;
        area = box;
        selecting = select;
        heading.setText(select ? "框选识别" : box == null ? "整图识别" : "选区识别");
        hint.setText(select ? "正在读取原图…" : "正在本机识别…");
        if (saved != null) {
            heading.setText(saved.japanese() ? "已识别文字 · 日文" : "已识别文字 · 中文");
            hint.setText("正在核对原图…");
        }
        body.setGravity(Gravity.CENTER);
        body.addView(spinner, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));
        action("取消", false, this::close);
        if (dialog.getWindow().getAttributes().height < 0) resize(null, false);
        session.submit(box, useJapanese, select);
    }

    // Measure the actual controls, including wrapped footer actions. Reserve only as
    // much vertical space as short results need, then let a long list scroll.
    private void resize(OcrDecoder.Frame frame, boolean split) {
        var cfg = owner.getResources().getConfiguration();
        int w = cfg.screenWidthDp, h = cfg.screenHeightDp;
        int width = ui.dp(Math.min(split || selecting ? 880 : 620, w - (w < 380 ? 20 : 32)));
        int limit = ui.dp(Math.min(840, h - (h < 500 ? 32 : 72)));
        int contentWidth = width - 2 * ui.side;
        int chrome = ui.dp(20);
        for (View child : new View[]{(View)heading.getParent(), hint, footer}) {
            child.measure(View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            chrome += child.getMeasuredHeight();
        }
        int content = ui.dp(90);
        if (frame != null) {
            int fit = Math.round((float)contentWidth * frame.bitmap.getHeight() / frame.bitmap.getWidth());
            int visibleRows = Math.min(7, lines.size());
            int rowsHeight = 0;
            for (int i = 0; i < visibleRows; i++) {
                View row = rows.getView(i, null, list);
                row.measure(View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                rowsHeight += row.getMeasuredHeight();
            }
            int picture = Math.max(ui.dp(selecting ? 300 : 148), fit);
            if (split) content = Math.min(ui.dp(580), Math.max(ui.dp(268), Math.max(fit / 2, rowsHeight)));
            else if (lines.isEmpty()) content = picture;
            else {
                int available = Math.max(1, limit - chrome - ui.dp(8));
                rowsHeight = Math.min(rowsHeight, Math.round(.55f * available));
                picture = Math.min(picture, available - rowsHeight);
                canvas.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, Math.max(1, picture)));
                var params = new LinearLayout.LayoutParams(-1, 0, Math.max(1, rowsHeight));
                params.topMargin = ui.dp(8);
                list.setLayoutParams(params);
                content = picture + rowsHeight + params.topMargin;
            }
        }
        dialog.getWindow().setLayout(width, Math.min(limit, chrome + content));
    }

    @Override public void display(OcrDecoder.Frame frame, List<OcrSession.Line> result) {
        if (!current()) { frame.recycle(); return; }
        loading = false;
        clear();
        lines = result;
        boolean hasText = !lines.isEmpty();
        var cfg = owner.getResources().getConfiguration();
        boolean split = hasText && cfg.screenWidthDp >= 560 && cfg.screenWidthDp > cfg.screenHeightDp;
        body.setOrientation(split ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        body.setGravity(Gravity.START);
        body.addView(canvas, split ? new LinearLayout.LayoutParams(0, -1, 1)
                : new LinearLayout.LayoutParams(-1, 0, 1));
        if (selecting) {
            canvas.show(frame.bitmap, frame.width, frame.height, true);
            hint.setText("单指拖动画框，双指缩放或移动");
            action("取消", false, this::close);
            action("重置", false, canvas::reset);
            action("整图识别", false, () -> request(null, false));
            recognize = action("识别选区", true, () -> {
                RectF selection = canvas.selection();
                if (selection != null) request(selection, false);
            });
            selectionChanged();
            resize(frame, false);
            return;
        }
        canvas.show(frame.bitmap, frame.bitmap.getWidth(), frame.bitmap.getHeight(), false);
        if (hasText) {
            hint.setText(owner.getString(R.string.ocr_lines, lines.size()));
            var params = split ? new LinearLayout.LayoutParams(0, -1, 1)
                    : new LinearLayout.LayoutParams(-1, 0, .9f);
            if (split) params.leftMargin = ui.dp(10);
            else params.topMargin = ui.dp(8);
            body.addView(list, params);
            list.setAdapter(rows);
            if (focus >= 0 && focus < result.size()) {
                active = focus;
                canvas.highlight(result.get(focus).box());
            }
            list.setSelection(Math.max(0, active));
        } else hint.setText("未识别到文字，可框选签名或对白再试");
        if (area != null) action("整图识别", false, () -> request(null, false));
        if (saved == null) action(area == null ? "框选识别" : "重新框选", !hasText, () -> request(null, true));
        if (hasText) action("复制全部", false, () -> copy(OcrSession.original(lines)));
        action("完成", hasText, this::close);
        resize(frame, split);
    }

    private void selectionChanged() {
        if (recognize == null) return;
        boolean enabled = canvas.selection() != null;
        recognize.setEnabled(enabled);
        recognize.setAlpha(enabled ? 1f : .45f);
    }

    @Override public void failed(String message) {
        if (!current()) return;
        loading = false;
        clear();
        hint.setText(message);
        action("关闭", false, this::close);
        if (saved == null && !selecting) action("框选识别", false, () -> request(null, true));
        action("重试", true, () -> request(area, selecting));
        resize(null, false);
    }

    private void copy(String value) {
        if (!current() || loading || pendingCopy != null || value.isEmpty()) return;
        pendingCopy = value;
        session.verifyCopy();
    }

    @Override public void copyVerified() {
        if (!current() || pendingCopy == null) return;
        String value = pendingCopy;
        pendingCopy = null;
        try {
            var clip = ClipData.newPlainText("图片文字", value);
            if (Build.VERSION.SDK_INT >= 33) {
                var flags = new PersistableBundle();
                flags.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true);
                clip.getDescription().setExtras(flags);
            }
            owner.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
            Ui.toast(owner, "已复制图片文字");
        } catch (RuntimeException unavailable) {
            Ui.toast(owner, "无法复制，请尝试逐行复制");
        }
    }

    private final class Lines extends BaseAdapter {
        @Override public int getCount() { return lines.size(); }
        @Override public OcrSession.Line getItem(int i) { return lines.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View recycled, ViewGroup parent) {
            LinearLayout row = (LinearLayout) recycled;
            if (row == null) {
                row = ui.row();
                row.setFocusable(true);
                row.setMinimumHeight(ui.dp(46));
                var label = ui.text("", 16, ui.ink, false);
                label.setPadding(ui.dp(9), ui.dp(7), ui.dp(6), ui.dp(7));
                label.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
                row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                var copy = ui.action(row, "复制", () -> {});
                ui.tool(copy, null, false);
                copy.setTextSize(13);
            }
            var line = getItem(i);
            TextView label = (TextView) row.getChildAt(0);
            label.setText(term.isEmpty() ? line.text() : OcrSaved.mark(line.text(), term, ui.accent));
            boolean first = i == 0 || line.block() != getItem(i - 1).block();
            row.setPadding(0, ui.dp(first ? 6 : 1), 0, ui.dp(1));
            ui.surface(row, i == active ? ui.tint : owner.getColor(R.color.dialog_panel), 4, i == active ? ui.accent : 0);
            row.setSelected(i == active);
            row.setOnClickListener(v -> {
                if (!current() || i >= lines.size() || lines.get(i) != line) return;
                active = active == i ? -1 : i;
                canvas.highlight(active < 0 ? null : line.box());
                notifyDataSetChanged();
            });
            row.setOnLongClickListener(v -> { copy(line.text()); return true; });
            row.getChildAt(1).setOnClickListener(v -> copy(line.text()));
            return row;
        }
    }
}
