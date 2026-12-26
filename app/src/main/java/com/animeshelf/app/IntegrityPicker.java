package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.animeshelf.app.Integrity.*;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Consumer;

/** The normal gallery can scan on resume. This picker asks for a read-only page instead. */
final class IntegrityPicker extends BaseAdapter {
    private final Activity owner;
    private final IntegritySession session;
    private final Kind kind;
    private final Scope current;
    private final SearchStyle ui;
    private final LinkedHashSet<Long> selected = new LinkedHashSet<>();
    private final TextView hint, empty;
    private final SearchWrap navigation;
    private final ListView list;
    private final EditText input;
    private final AlertDialog dialog;
    private final Handler main = new Handler(Looper.getMainLooper());
    private List<Choice> rows = List.of();
    private int page, generation;

    static AlertDialog show(Activity owner, IntegritySession session, Kind kind,
                            Scope current, Consumer<Scope> accept, Runnable closed) {
        return new IntegrityPicker(owner, session, kind, current, accept, closed).dialog;
    }

    private IntegrityPicker(Activity owner, IntegritySession session, Kind kind,
                            Scope current, Consumer<Scope> accept, Runnable closed) {
        this.owner = owner;
        this.session = session;
        this.kind = kind;
        this.current = current;
        ui = new SearchStyle(owner);
        boolean multiple = kind == Kind.PICKS;
        if (multiple && current.kind() == kind)
            for (long id : current.ids()) selected.add(id);
        String title = kind == Kind.ALBUM ? "相册" : multiple ? "图片" : "文件夹";
        var body = TagUi.column(owner);
        body.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        input = new EditText(owner);
        ui.searchField(input);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
        input.setHint(multiple ? "搜索图片名称" : "搜索" + title);
        body.addView(input);

        hint = ui.text("", 13, ui.muted, false);
        hint.setPadding(ui.dp(4), ui.dp(6), 0, 0);
        if (multiple) body.addView(hint);
        FrameLayout frame = new FrameLayout(owner);
        int height = owner.getResources().getConfiguration().screenHeightDp;
        body.addView(frame, new LinearLayout.LayoutParams(-1, ui.dp(Math.max(96, Math.min(420, height - 300))), 1));
        list = new ListView(owner);
        list.setSaveEnabled(false);
        list.setDivider(null);
        list.setAdapter(this);
        empty = ui.text("", 14, ui.muted, false);
        empty.setGravity(Gravity.CENTER);
        frame.addView(list);
        frame.addView(empty);
        list.setEmptyView(empty);
        navigation = new SearchWrap(owner, Gravity.END);
        body.addView(navigation);
        var builder = new GalleryDialogBuilder(owner).setTitle("选择" + title).setView(body)
                .setNegativeButton("取消", null);
        if (multiple) {
            builder.setNeutralButton("清除", null).setPositiveButton("完成", (d, w) -> {
                long[] ids = selected.stream().mapToLong(Long::longValue).toArray();
                accept.accept(new Scope(kind, "", false, ids, "已选 " + Ui.integer(ids.length) + " 张"));
            });
        }
        dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            ++generation;
            main.removeCallbacksAndMessages(null);
            rows = List.of();
            closed.run();
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            Choice item = getItem(position);
            if (multiple) {
                long key = Long.parseLong(item.key());
                if (!selected.remove(key)) selected.add(key);
                selectionCount();
                notifyDataSetChanged();
            } else {
                dialog.dismiss();
                boolean descendants = kind == Kind.FOLDER && current.kind() == kind
                        && current.key().equals(item.key()) && current.recursive();
                String label = kind == Kind.FOLDER ? item.subtitle() : item.subtitle() + " / " + item.label();
                accept.accept(new Scope(kind, item.key(), descendants, null, label, false, false, item.album()));
            }
        });
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable text) { load(0, 220); }
        });
        dialog.show();
        if (multiple) IntegrityActivity.stylePrimary(ui,dialog.getButton(AlertDialog.BUTTON_POSITIVE));
        ui.centeredPanel(dialog);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        if (multiple) {
            dialog.getButton(-3).setOnClickListener(v -> {
                selected.clear();
                selectionCount();
                notifyDataSetChanged();
            });
            selectionCount();
        }
        load(0, 0);
    }

    private void selectionCount() {
        hint.setText(owner.getString(R.string.integrity_selected,Ui.integer(selected.size())));
        dialog.getButton(-1).setEnabled(!selected.isEmpty());
        dialog.getButton(-3).setEnabled(!selected.isEmpty());
    }

    private void load(int position, int delay) {
        int ticket = ++generation;
        main.removeCallbacksAndMessages(null);
        page = position;
        navigation.removeAllViews();
        empty.setText("正在读取…");
        rows = List.of();
        notifyDataSetChanged();
        main.postDelayed(() -> {
            if (generation != ticket || !dialog.isShowing()) return;
            session.choices(kind, input.getText().toString().trim(), page, choices -> {
                if (generation != ticket || !dialog.isShowing() || owner.isDestroyed()) return;
                boolean more = choices.size() > 100;
                rows = more ? choices.subList(0, 100) : choices;
                empty.setText("没有符合条件的项目");
                notifyDataSetChanged();
                list.setSelection(0);
                if (page > 0) ui.action(navigation, "上一页", () -> load(page - 1, 0));
                if (more || page > 0)
                    navigation.addView(ui.text("第 " + (page + 1) + " 页", 13, ui.muted, false));
                if (more) ui.action(navigation, "下一页", () -> load(page + 1, 0));
            });
        }, delay);
    }

    @Override public int getCount() { return rows.size(); }
    @Override public Choice getItem(int index) { return rows.get(index); }
    @Override public long getItemId(int index) { return index; }
    @Override public View getView(int index, View old, ViewGroup parent) {
        Choice c = getItem(index);
        boolean multiple = kind == Kind.PICKS;
        boolean active = multiple ? selected.contains(Long.parseLong(c.key()))
                : current.kind() == kind && current.key().equals(c.key());
        View view = TagUi.choiceRow(owner, new TagUi.Choice(index, c.label(), c.subtitle()), active, multiple, old);
        var h = (TagUi.ChoiceViews) view.getTag();
        h.name.setMaxLines(2);
        h.name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        h.hint.setSingleLine(true);
        h.hint.setEllipsize(TextUtils.TruncateAt.START);
        return view;
    }
}
