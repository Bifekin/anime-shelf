package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockManager;
import java.io.IOException;
import java.util.List;

/** Load only the visible member, never a stack's combined text. */
final class OcrSaved {
    private OcrSaved() {}
    record Result(OcrIndex.Entry saved, String term, List<OcrSession.Line> lines, long sibling) {}

    static void attach(ViewerActivity viewer, MediaItem item, LinearLayout pane, AlertDialog details) {
        var evidence = SearchEvidence.get(viewer.getIntent());
        long revision = OcrLookup.revision();
        TaskUi.interactionWorker.execute(() -> {
            try {
                var result = resolve(viewer.getApplicationContext(), item, evidence);
                if (result == null) return;
                viewer.runOnUiThread(() -> {
                    if (!details.isShowing() || !OcrAccess.sameVersion(viewer.currentImage(item.id), item)
                            || AppLockManager.needsUnlock(viewer) || revision != OcrLookup.revision()
                            || evidence != null && !evidence.active()) return;
                    show(viewer, item, pane, details, result);
                });
            } catch (RuntimeException | IOException ignored) {
                // A stale hit or an unreadable cache must never block ordinary image details.
            }
        });
    }

    static Result resolve(Context app, MediaItem item, SearchEvidence evidence) throws IOException {
        if (!OcrIndex.exists(app)) return null;
        var index = OcrIndex.existing(app);
        var saved = index.entry(item.id);
        var hits = evidence == null || evidence.features == null ? null : evidence.features.ocr;
        if (hits != null) {
            // Unrelated gallery changes can invalidate the result count while this
            // member is open. Only the pinned OCR version may supply a snippet.
            if (!evidence.active()) return null;
            OcrLookup.check(AppDatabase.get(app), hits);
            if (!hits.generation.equals(index.generation())) return null;
            if (hits.version(item.id) >= 0) {
                if (saved == null || saved.version() != hits.version(item.id)) return null;
            } else if (item.stackId > 0) {
                var db = AppDatabase.get(app);
                try (var rows = db.getReadableDatabase().rawQuery(
                        "SELECT id FROM media WHERE stack_id>0 AND stack_id=? AND hidden=0 AND deleted=0 AND excluded=0 AND offline=0 ORDER BY id",
                        new String[]{Long.toString(item.stackId)})) {
                    while (rows.moveToNext()) {
                        long id = rows.getLong(0);
                        if (hits.version(id) < 0) continue;
                        var entry = index.entry(id);
                        var sibling = db.getMedia(id);
                        if (entry != null && entry.version() == hits.version(id) && sibling != null
                                && sibling.stackId == item.stackId && valid(app, sibling, entry))
                            return new Result(null, "", List.of(), id);
                    }
                }
            }
        }
        if (saved == null || !valid(app, item, saved)) return null;
        String term = hits != null && hits.version(item.id) >= 0 ? evidence.spec.term.trim() : "";
        var lines = term.isEmpty() ? List.<OcrSession.Line>of() : index.lines(saved);
        if (!lines.isEmpty() && !valid(app, item, saved)) return null;
        return new Result(saved, term, lines, 0);
    }

    private static boolean valid(Context app, MediaItem item, OcrIndex.Entry entry) throws IOException {
        return entry.key().equals(OcrIndex.key(item)) && entry.stamp().equals(OcrAccess.check(app, item).stamp());
    }

    private static void show(ViewerActivity viewer, MediaItem item, LinearLayout pane, AlertDialog details, Result data) {
        var ui = new SearchStyle(viewer);
        var box = TagUi.column(viewer);
        var window = details.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        box.setSaveFromParentEnabled(false);
        box.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (android.os.Build.VERSION.SDK_INT >= 30)
            box.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        Runnable invalidate = () -> viewer.runOnUiThread(details::dismiss);
        viewer.setImageTool(invalidate);
        OcrLookup.observe(invalidate,true);
        AppLockManager.observeLock(invalidate,true);
        HiddenPrefs.observeVisibility(invalidate,true);
        window.getDecorView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) {
                viewer.clearImageTool(invalidate);
                OcrLookup.observe(invalidate,false);
                AppLockManager.observeLock(invalidate,false);
                HiddenPrefs.observeVisibility(invalidate,false);
                v.removeOnAttachStateChangeListener(this);
            }
        });
        if (data.sibling != 0) {
            ui.tool(ui.action(box, "同叠其他图片命中 · 查看", () -> {
                details.dismiss();
                viewer.openTextMember(item.id, data.sibling);
            }),null,false);
        } else if (data.saved.empty()) {
            box.addView(ui.text("已识别 · 未发现文字", 13, ui.muted, false));
        } else {
            if (!data.lines.isEmpty()) box.addView(ui.text("图片内文字 · 命中原文", 13, ui.muted, true));
            int count = 0;
            for (int i = 0; i < data.lines.size() && count < 2; i++) {
                String line = data.lines.get(i).text();
                int[] range = OcrIndex.match(line,data.term);
                if (range == null) continue;
                int position = i;
                var row = ui.text("",14,ui.ink,false);
                int left = line.offsetByCodePoints(range[0],-Math.min(12,line.codePointCount(0,range[0])));
                int right = line.offsetByCodePoints(range[1],Math.min(18,line.codePointCount(range[1],line.length())));
                String snippet = (left > 0 ? "…" : "") + line.substring(left,right) + (right < line.length() ? "…" : "");
                row.setText(mark(snippet,data.term,ui.accent));
                row.setMaxLines(2);
                row.setPadding(0,ui.dp(7),0,ui.dp(7));
                row.setOnClickListener(v -> open(viewer,item,details,data,position));
                box.addView(row);
                count++;
            }
            ui.tool(ui.action(box, "查看已识别文字", () -> open(viewer,item,details,data,-1)),null,false);
        }
        box.setPadding(0,0,0,ui.dp(10));
        pane.addView(box,0);
    }

    static CharSequence mark(String line,String term,int color) {
        int[] range = OcrIndex.match(line, term);
        if (range == null) return line;
        var span = new SpannableString(line);
        span.setSpan(new ForegroundColorSpan(color),range[0],range[1],Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return span;
    }

    private static void open(ViewerActivity viewer,MediaItem item,AlertDialog details,Result data,int position) {
        if (!details.isShowing() || !OcrAccess.sameVersion(viewer.currentImage(item.id),item)) return;
        details.dismiss();
        new OcrDialog(viewer,item,data.saved,position,data.term).open(false);
    }
}
