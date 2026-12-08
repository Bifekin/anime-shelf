package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Batch tag rename dialog supporting composable rules:
 * removePrefix -> removeSuffix -> find/replace -> addPrefix -> addSuffix -> cleanSpaces,
 * with live preview, conflict blocking, and single-transaction atomic commit.
 */
final class TagBatchRenameDialog {
    private static final String TEMP_PREFIX = "\u0000tbr_";

    static final class Target {
        final long id;
        final String name;

        Target(long id, String name) {
            this.id = id;
            this.name = name == null ? "" : name;
        }
    }

    static final class Spec {
        final String addPrefix;
        final String addSuffix;
        final String removePrefix;
        final String removeSuffix;
        final String find;
        final String replace;
        final boolean ignoreCase;
        final boolean cleanSpaces;

        Spec(String addPrefix, String addSuffix, String removePrefix, String removeSuffix,
             String find, String replace, boolean ignoreCase, boolean cleanSpaces) {
            this.addPrefix = nonNull(addPrefix);
            this.addSuffix = nonNull(addSuffix);
            this.removePrefix = nonNull(removePrefix);
            this.removeSuffix = nonNull(removeSuffix);
            this.find = nonNull(find);
            this.replace = nonNull(replace);
            this.ignoreCase = ignoreCase;
            this.cleanSpaces = cleanSpaces;
        }

        private static String nonNull(String s) {
            return s == null ? "" : s;
        }

        /** Rule order: removePrefix -> removeSuffix -> find/replace -> addPrefix -> addSuffix -> cleanSpaces. */
        String apply(String original) {
            String s = original == null ? "" : original;
            if (!removePrefix.isEmpty() && s.length() >= removePrefix.length()) {
                if (ignoreCase
                        ? s.regionMatches(true, 0, removePrefix, 0, removePrefix.length())
                        : s.startsWith(removePrefix)) {
                    s = s.substring(removePrefix.length());
                }
            }
            if (!removeSuffix.isEmpty() && s.length() >= removeSuffix.length()) {
                int start = s.length() - removeSuffix.length();
                if (ignoreCase
                        ? s.regionMatches(true, start, removeSuffix, 0, removeSuffix.length())
                        : s.endsWith(removeSuffix)) {
                    s = s.substring(0, start);
                }
            }
            if (!find.isEmpty()) {
                if (ignoreCase) {
                    Pattern p = Pattern.compile(Pattern.quote(find),
                            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                    s = p.matcher(s).replaceAll(Matcher.quoteReplacement(replace));
                } else {
                    s = s.replace(find, replace);
                }
            }
            if (!addPrefix.isEmpty()) {
                s = addPrefix + s;
            }
            if (!addSuffix.isEmpty()) {
                s = s + addSuffix;
            }
            if (cleanSpaces) {
                s = s.trim().replaceAll("\\s+", " ");
            }
            return s;
        }
    }

    static final class PreviewItem {
        final long id;
        final String oldName;
        final String newName;
        final boolean changed;
        final String error;

        PreviewItem(long id, String oldName, String newName, boolean changed, String error) {
            this.id = id;
            this.oldName = oldName;
            this.newName = newName;
            this.changed = changed;
            this.error = error;
        }
    }

    static final class Plan {
        final List<PreviewItem> items;
        final int changedCount;
        final int errorCount;

        Plan(List<PreviewItem> items, int changedCount, int errorCount) {
            this.items = items;
            this.changedCount = changedCount;
            this.errorCount = errorCount;
        }

        boolean canApply() {
            return changedCount > 0 && errorCount == 0;
        }
    }

    static final class Snapshot {
        final Map<String, Long> existingTags;
        final Map<String, Long> existingAliases;

        Snapshot(Map<String, Long> existingTags, Map<String, Long> existingAliases) {
            this.existingTags = existingTags;
            this.existingAliases = existingAliases;
        }

        static Snapshot read(SQLiteDatabase sql) {
            Map<String, Long> tags = new HashMap<>();
            try (Cursor c = sql.rawQuery("SELECT id,name FROM tags", null)) {
                while (c.moveToNext()) tags.put(c.getString(1), c.getLong(0));
            }
            Map<String, Long> aliases = new HashMap<>();
            try (Cursor c = sql.rawQuery("SELECT alias,tag_id FROM tag_aliases", null)) {
                while (c.moveToNext()) aliases.put(c.getString(0), c.getLong(1));
            }
            return new Snapshot(tags, aliases);
        }
    }

    static Plan preview(List<Target> targets, Spec spec,
                        Map<String, Long> existingTags, Map<String, Long> existingAliases) {
        int n = targets.size();
        Set<Long> selectedIds = new HashSet<>(n * 2);
        String[] proposed = new String[n];
        Map<String, Integer> proposedCounts = new HashMap<>(n * 2);
        for (int i = 0; i < n; i++) {
            Target t = targets.get(i);
            selectedIds.add(t.id);
            String next = spec.apply(t.name);
            proposed[i] = next;
            if (!next.trim().isEmpty()) {
                proposedCounts.put(next, proposedCounts.getOrDefault(next, 0) + 1);
            }
        }

        List<PreviewItem> items = new ArrayList<>(n);
        int changedCount = 0;
        int errorCount = 0;
        for (int i = 0; i < n; i++) {
            Target t = targets.get(i);
            String next = proposed[i];
            boolean changed = !next.equals(t.name);
            String error = null;
            if (next.trim().isEmpty()) {
                error = "新名称不能为空";
            } else if (Integer.valueOf(1).compareTo(proposedCounts.getOrDefault(next, 0)) < 0) {
                error = "批次内重名";
            } else if (changed) {
                Long existingTagId = existingTags != null ? existingTags.get(next) : null;
                if (existingTagId != null && !selectedIds.contains(existingTagId)) {
                    error = "与已有标签重名";
                } else {
                    Long aliasTagId = existingAliases != null ? existingAliases.get(next) : null;
                    if (aliasTagId != null && aliasTagId != t.id) {
                        error = "与已有别名重名";
                    }
                }
            }
            if (error != null) errorCount++;
            else if (changed) changedCount++;
            items.add(new PreviewItem(t.id, t.name, next, changed, error));
        }
        return new Plan(items, changedCount, errorCount);
    }

    /** Atomically commits validated tag renames in a single SQLite transaction. */
    static int commit(AppDatabase db, List<PreviewItem> items) {
        List<PreviewItem> changed = new ArrayList<>();
        List<Target> targets = new ArrayList<>(items.size());
        for (PreviewItem item : items) {
            targets.add(new Target(item.id, item.oldName));
            if (item.error != null) {
                throw new IllegalArgumentException(item.oldName + "：" + item.error);
            }
            if (item.changed) {
                changed.add(item);
            }
        }
        if (changed.isEmpty()) return 0;

        SQLiteDatabase sql = db.getWritableDatabase();
        sql.beginTransaction();
        try {
            Snapshot live = Snapshot.read(sql);
            Set<Long> batchIds = new HashSet<>();
            for (Target t : targets) batchIds.add(t.id);
            Map<Long, String> liveNames = new HashMap<>();
            for (Map.Entry<String, Long> e : live.existingTags.entrySet()) {
                liveNames.put(e.getValue(), e.getKey());
            }

            Set<String> seenNew = new HashSet<>();
            Set<String> vacatedOldNames = new HashSet<>();
            for (PreviewItem item : changed) {
                String currentDbName = liveNames.get(item.id);
                if (currentDbName == null) {
                    throw new IllegalArgumentException("所选标签已变化，请刷新后重试");
                }
                if (item.newName.trim().isEmpty()) {
                    throw new IllegalArgumentException("新名称不能为空");
                }
                if (!seenNew.add(item.newName)) {
                    throw new IllegalArgumentException("批次内重名：" + item.newName);
                }
                Long conflictTag = live.existingTags.get(item.newName);
                if (conflictTag != null && !batchIds.contains(conflictTag)) {
                    throw new IllegalArgumentException("与已有标签重名：" + item.newName);
                }
                Long conflictAlias = live.existingAliases.get(item.newName);
                if (conflictAlias != null && conflictAlias != item.id) {
                    throw new IllegalArgumentException("与已有别名重名：" + item.newName);
                }
                vacatedOldNames.add(currentDbName);
            }

            // Two-phase update when any target newName currently occupies another changed row's oldName.
            List<PreviewItem> needTemp = new ArrayList<>();
            for (PreviewItem item : changed) {
                if (vacatedOldNames.contains(item.newName)) {
                    needTemp.add(item);
                }
            }
            long stamp = System.nanoTime();
            int step = 0;
            for (PreviewItem item : changed) {
                if (!needTemp.isEmpty() && vacatedOldNames.contains(item.oldName)) {
                    ContentValues tmp = new ContentValues();
                    tmp.put("name", TEMP_PREFIX + item.id + "_" + stamp + "_" + (++step));
                    sql.update("tags", tmp, "id=?", new String[]{Long.toString(item.id)});
                }
            }

            for (PreviewItem item : changed) {
                ContentValues v = new ContentValues();
                v.put("name", item.newName);
                int updated = sql.update("tags", v, "id=?", new String[]{Long.toString(item.id)});
                if (updated != 1) {
                    throw new IllegalArgumentException("标签已不存在，请刷新后重试");
                }
                sql.execSQL("UPDATE sidecar_jobs SET error=NULL "
                                + "WHERE media_id IN(SELECT media_id FROM media_tags WHERE tag_id=?) "
                                + "AND status='PENDING'",
                        new Object[]{item.id});
            }

            if (!needTemp.isEmpty()) {
                sql.delete("tag_aliases", "alias LIKE ?", new String[]{TEMP_PREFIX + "%"});
                for (PreviewItem item : changed) {
                    sql.delete("tag_aliases", "alias=? AND tag_id<>?",
                            new String[]{item.newName, Long.toString(item.id)});
                    if (!vacatedOldNames.contains(item.oldName) || !seenNew.contains(item.oldName)) {
                        ContentValues alias = new ContentValues();
                        alias.put("alias", item.oldName);
                        alias.put("tag_id", item.id);
                        sql.insertWithOnConflict("tag_aliases", null, alias, SQLiteDatabase.CONFLICT_IGNORE);
                    }
                }
            }

            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
        TagSearchIndex.invalidate();
        TagCatalogCache.invalidate();
        return changed.size();
    }

    static void open(Activity activity, AppDatabase db, List<Target> targets, Runnable onApplied) {
        if (targets == null || targets.isEmpty()) return;
        TaskUi.loadRead(activity, "读取标签信息",
                () -> Snapshot.read(db.getReadableDatabase()),
                snap -> show(activity, db, targets, snap.existingTags, snap.existingAliases, onApplied));
    }

    final AlertDialog dialog;
    final EditText addPrefix, addSuffix, removePrefix, removeSuffix, find, replace;
    final CheckBox ignoreCase, cleanSpaces;
    final TextView summary;
    final ListView previewList;
    final PreviewAdapter previewAdapter;
    Plan currentPlan;

    private TagBatchRenameDialog(Activity activity, AppDatabase db, List<Target> targets,
                                 Map<String, Long> existingTags, Map<String, Long> existingAliases,
                                 Runnable onApplied) {
        LinearLayout body = TagUi.column(activity);
        body.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 6), Ui.dp(activity, 14), Ui.dp(activity, 4));

        addPrefix = compactField(activity, "添加前缀");
        addSuffix = compactField(activity, "添加后缀");
        body.addView(pairRow(activity, addPrefix, addSuffix));

        removePrefix = compactField(activity, "删除前缀");
        removeSuffix = compactField(activity, "删除后缀");
        body.addView(pairRow(activity, removePrefix, removeSuffix));

        find = compactField(activity, "查找内容");
        replace = compactField(activity, "替换为");
        body.addView(pairRow(activity, find, replace));

        LinearLayout flags = new LinearLayout(activity);
        flags.setOrientation(LinearLayout.HORIZONTAL);
        flags.setGravity(Gravity.CENTER_VERTICAL);
        flags.setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 4));
        ignoreCase = new CheckBox(activity);
        ignoreCase.setText("忽略大小写");
        ignoreCase.setTextColor(activity.getColor(R.color.text));
        ignoreCase.setTextSize(13);
        flags.addView(ignoreCase, new LinearLayout.LayoutParams(0, -2, 1));
        cleanSpaces = new CheckBox(activity);
        cleanSpaces.setText("清理空格");
        cleanSpaces.setTextColor(activity.getColor(R.color.text));
        cleanSpaces.setTextSize(13);
        flags.addView(cleanSpaces, new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(flags);

        summary = Ui.muted(activity, "");
        summary.setTextSize(13);
        summary.setPadding(Ui.dp(activity, 2), Ui.dp(activity, 4), Ui.dp(activity, 2), Ui.dp(activity, 4));
        body.addView(summary);

        previewList = new ListView(activity);
        previewList.setDivider(new android.graphics.drawable.ColorDrawable(activity.getColor(R.color.line)));
        previewList.setDividerHeight(Ui.dp(activity, 1));
        previewAdapter = new PreviewAdapter(activity);
        previewList.setAdapter(previewAdapter);
        int listHeight = Ui.dp(activity, Math.max(120, Math.min(220,
                activity.getResources().getConfiguration().screenHeightDp - 420)));
        body.addView(previewList, new LinearLayout.LayoutParams(-1, listHeight));

        dialog = new AlertDialog.Builder(activity)
                .setTitle("批量重命名（" + targets.size() + " 个标签）")
                .setView(body)
                .setNegativeButton("取消", null)
                .setPositiveButton("应用", null)
                .create();

        Runnable refresh = () -> {
            Spec spec = new Spec(
                    addPrefix.getText().toString(),
                    addSuffix.getText().toString(),
                    removePrefix.getText().toString(),
                    removeSuffix.getText().toString(),
                    find.getText().toString(),
                    replace.getText().toString(),
                    ignoreCase.isChecked(),
                    cleanSpaces.isChecked());
            currentPlan = preview(targets, spec, existingTags, existingAliases);
            previewAdapter.setItems(currentPlan.items);
            if (currentPlan.errorCount > 0) {
                summary.setText("存在 " + currentPlan.errorCount + " 项冲突或无效名称，请先修正");
                summary.setTextColor(activity.getColor(R.color.semantic_danger));
            } else if (currentPlan.changedCount == 0) {
                summary.setText("共 " + targets.size() + " 个标签，当前规则无变化");
                summary.setTextColor(activity.getColor(R.color.muted));
            } else {
                summary.setText("将修改 " + currentPlan.changedCount + " / " + targets.size() + " 个标签");
                summary.setTextColor(activity.getColor(R.color.accent));
            }
            Button apply = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (apply != null) apply.setEnabled(currentPlan.canApply());
        };

        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refresh.run(); }
        };
        for (EditText field : new EditText[]{addPrefix, addSuffix, removePrefix, removeSuffix, find, replace}) {
            field.addTextChangedListener(watcher);
        }
        ignoreCase.setOnCheckedChangeListener((b, c) -> refresh.run());
        cleanSpaces.setOnCheckedChangeListener((b, c) -> refresh.run());

        dialog.setOnShowListener(d -> {
            refresh.run();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (currentPlan == null || !currentPlan.canApply()) return;
                List<PreviewItem> planItems = new ArrayList<>(currentPlan.items);
                dialog.dismiss();
                TaskUi.notice(activity, "批量重命名标签", progress -> {
                    int updated = commit(db, planItems);
                    return "已重命名 " + updated + " 个标签";
                }, onApplied);
            });
        });
        refresh.run();
    }

    static TagBatchRenameDialog show(Activity activity, AppDatabase db, List<Target> targets,
                                     Map<String, Long> existingTags, Map<String, Long> existingAliases,
                                     Runnable onApplied) {
        TagBatchRenameDialog instance = new TagBatchRenameDialog(
                activity, db, targets, existingTags, existingAliases, onApplied);
        instance.dialog.show();
        if (instance.dialog.getWindow() != null) {
            instance.dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        return instance;
    }

    private static EditText compactField(Activity a, String hint) {
        EditText field = TagUi.field(a, hint);
        field.setTextSize(14);
        field.setMinimumHeight(Ui.dp(a, 42));
        return field;
    }

    private static LinearLayout pairRow(Activity a, EditText left, EditText right) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1);
        lp1.rightMargin = Ui.dp(a, 6);
        row.addView(left, lp1);
        row.addView(right, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    static final class PreviewAdapter extends BaseAdapter {
        private final Activity activity;
        private List<PreviewItem> items = new ArrayList<>();

        PreviewAdapter(Activity activity) {
            this.activity = activity;
        }

        void setItems(List<PreviewItem> next) {
            items = next == null ? new ArrayList<>() : next;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return items.size(); }
        @Override public PreviewItem getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return items.get(position).id; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder h = convertView != null ? (Holder) convertView.getTag() : null;
            if (h == null) {
                h = new Holder();
                h.root = TagUi.column(activity);
                h.root.setPadding(Ui.dp(activity, 4), Ui.dp(activity, 6), Ui.dp(activity, 4), Ui.dp(activity, 6));
                h.line = new TextView(activity);
                h.line.setTextSize(13);
                h.line.setSingleLine(true);
                h.line.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                h.root.addView(h.line);
                h.error = new TextView(activity);
                h.error.setTextSize(11);
                h.error.setTextColor(activity.getColor(R.color.semantic_danger));
                h.root.addView(h.error);
                h.root.setTag(h);
            }
            PreviewItem item = getItem(position);
            String arrowText = item.oldName + " → " + (item.newName.isEmpty() ? "（空）" : item.newName);
            h.line.setText(arrowText);
            if (item.error != null) {
                h.line.setTextColor(activity.getColor(R.color.semantic_danger));
                h.line.setTypeface(null, Typeface.BOLD);
                h.error.setText(item.error);
                h.error.setVisibility(View.VISIBLE);
            } else if (item.changed) {
                h.line.setTextColor(activity.getColor(R.color.text));
                h.line.setTypeface(null, Typeface.BOLD);
                h.error.setVisibility(View.GONE);
            } else {
                h.line.setTextColor(activity.getColor(R.color.muted));
                h.line.setTypeface(null, Typeface.NORMAL);
                h.error.setVisibility(View.GONE);
            }
            return h.root;
        }

        private static final class Holder {
            LinearLayout root;
            TextView line, error;
        }
    }
}
