package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;

/** Shared tree for single-scope image search and multi-directory stack analysis. */
public final class ImageSearchScopePicker {
    private final boolean folders;
    private final List<Row> rows = new ArrayList<>();

    private static final class Row {
        final Row parent;
        final int depth, pathLength;
        final String name, searchName, folder;
        final Models.Album album;
        boolean branch, collapsed;

        Row(Row parent, String name, String folder, Models.Album album) {
            this.parent = parent;
            if (parent != null) parent.branch = true;
            depth = parent == null ? 0 : parent.depth + 1;
            this.name = name;
            searchName = name.toLowerCase(Locale.ROOT);
            pathLength = searchName.length() + (parent == null ? 0 : parent.pathLength + 1);
            this.folder = folder;
            this.album = album;
        }

        // Only materialize breadcrumbs for visible rows, not every prefix of a deep tree.
        String path() {
            if (folder != null) return SmartValues.folderLabel(folder);
            ArrayDeque<String> names = new ArrayDeque<>();
            for (Row row = this; row != null; row = row.parent) names.addFirst(row.name);
            return String.join(" / ", names);
        }

        String label(Context context) {
            if (folder != null) return context.getString(R.string.image_search_scope_descendants, path());
            return album.smart ? context.getString(R.string.image_search_scope_smart_album, path()) : path();
        }

        boolean selected(LibraryQuery current) {
            if (folder != null) return "folder".equals(current.mode) && current.descendants && folder.equals(current.folder);
            return ("album".equals(current.mode) || "smart".equals(current.mode)) && current.id == album.id;
        }

        boolean covered(Set<String> picks) {
            for (Row p = parent; p != null; p = p.parent)
                if (picks.contains(p.folder)) return true;
            return false;
        }

        LibraryQuery query() {
            LibraryQuery next = new LibraryQuery();
            if (folder != null) {
                next.mode = "folder";
                next.folder = folder;
                next.descendants = true;
            } else {
                next.mode = album.smart ? "smart" : "album";
                next.id = album.id;
                next.rule = album.ruleJson == null ? "" : album.ruleJson;
            }
            return next;
        }
    }

    public ImageSearchScopePicker(AppDatabase library, boolean folders) {
        this.folders = folders;
        if (folders) {
            for (Models.FolderNode root : library.getFolderTreeDefinitions()) addFolder(root, null);
        } else {
            List<Row> parents = new ArrayList<>();
            for (Models.Album album : Models.flattenAlbums(AlbumRules.definitions(library))) {
                while (parents.size() > album.depth) parents.remove(parents.size() - 1);
                Row parent = parents.isEmpty() ? null : parents.get(parents.size() - 1);
                Row row = new Row(parent, album.name, null, album);
                rows.add(row);
                parents.add(row);
            }
        }
    }

    private void addFolder(Models.FolderNode node, Row parent) {
        Row row = new Row(parent, parent == null ? SmartValues.folderLabel(node.path) : node.name, node.path, null);
        rows.add(row);
        for (Models.FolderNode child : node.children) addFolder(child, row);
    }

    public AlertDialog show(Activity owner, LibraryQuery current, BiConsumer<LibraryQuery, String> selected) {
        return show(owner, current, selected, null, null);
    }

    AlertDialog chooseFolders(Activity owner, Set<String> draft, Runnable accept) {
        if (!folders) throw new IllegalStateException();
        return show(owner, null, null, draft, accept);
    }

    private AlertDialog show(Activity owner, LibraryQuery current, BiConsumer<LibraryQuery, String> selected,
                             Set<String> draft, Runnable accept) {
        boolean multiple = draft != null;
        if (rows.isEmpty()) {
            Ui.toast(owner, owner.getString(folders ? R.string.image_search_scope_no_folders
                    : R.string.image_search_scope_no_albums));
            return null;
        }
        LinearLayout body = TagUi.column(owner);
        SearchStyle ui = new SearchStyle(owner);
        int pad = Ui.dp(owner, 12);
        body.setPadding(pad, 0, pad, 0);
        EditText filter = TagUi.field(owner, owner.getString(R.string.image_search_scope_filter));
        ui.searchField(filter);
        filter.setId(android.R.id.edit);
        body.addView(filter);
        TextView scopeHint = Ui.muted(owner, multiple ? "已选 " + draft.size() + " 个文件夹，含全部子目录"
                : owner.getString(R.string.image_search_scope_folder_hint));
        scopeHint.setPadding(0, ui.dp(6), 0, 0);
        if (folders) body.addView(scopeHint);
        FrameLayout area = new FrameLayout(owner);
        int height = Math.max(120, Math.min(440, owner.getResources().getConfiguration().screenHeightDp - 256));
        body.addView(area, new LinearLayout.LayoutParams(-1, Ui.dp(owner, height)));
        ListView list = new ListView(owner);
        list.setId(android.R.id.list);
        list.setDivider(null);
        area.addView(list);
        TextView empty = Ui.muted(owner, owner.getString(R.string.image_search_scope_no_match));
        empty.setGravity(Gravity.CENTER);
        area.addView(empty);
        list.setEmptyView(empty);

        class TreeAdapter extends BaseAdapter {
            final List<Row> visible = new ArrayList<>(rows);
            boolean searching;

            void render(String term) {
                String query = term.trim().toLowerCase(Locale.ROOT).replace(" / ", "/");
                searching = !query.isEmpty();
                visible.clear();
                int collapsedDepth = Integer.MAX_VALUE;
                StringBuilder path = query.contains("/") ? new StringBuilder() : null;
                for (Row row : rows) {
                    if (path != null) {
                        // Reuse the common prefix and inspect only matches ending in this component.
                        int prefix = row.parent == null ? 0 : row.parent.pathLength;
                        path.setLength(prefix);
                        if (row.parent != null) path.append('/');
                        path.append(row.searchName);
                        if (path.indexOf(query, Math.max(0, prefix - query.length() + 1)) < 0) continue;
                    } else if (searching) {
                        if (!row.searchName.contains(query)) continue;
                    } else {
                        if (row.depth > collapsedDepth) continue;
                        collapsedDepth = row.collapsed ? row.depth : Integer.MAX_VALUE;
                    }
                    visible.add(row);
                }
                notifyDataSetChanged();
            }

            @Override public int getCount() { return visible.size(); }
            @Override public Row getItem(int i) { return visible.get(i); }
            @Override public long getItemId(int i) { return folders ? i : getItem(i).album.id; }
            @Override public View getView(int i, View recycled, ViewGroup parent) {
                Row row = getItem(i);
                String title = !folders && row.album.smart
                        ? owner.getString(R.string.image_search_scope_smart_album, row.name) : row.name;
                String hint = row.parent == null ? "" : row.parent.path();
                boolean covered = multiple && row.covered(draft);
                if (covered) hint = "已由上级目录覆盖 · " + hint;
                boolean checked = multiple ? covered || draft.contains(row.folder) : row.selected(current);
                View view = TagUi.choiceRow(owner, new TagUi.Choice(getItemId(i), title, hint), checked, multiple, recycled);
                TagUi.ChoiceViews labels = (TagUi.ChoiceViews) view.getTag();
                labels.hint.setSingleLine(true);
                labels.hint.setEllipsize(covered ? TextUtils.TruncateAt.END : TextUtils.TruncateAt.START);
                labels.check.setEnabled(!covered);
                view.setAlpha(covered ? .64f : 1f);
                FolderRulePicker.bindBranch(owner, view, title, searching ? 0 : row.depth,
                        !searching && row.branch, row.collapsed, () -> {
                            row.collapsed = !row.collapsed;
                            render("");
                        });
                String label = row.label(owner);
                view.setContentDescription(covered ? "已由上级目录覆盖 · " + label :
                        checked ? owner.getString(R.string.image_search_scope_selected, label) : label);
                return view;
            }
        }

        TreeAdapter adapter = new TreeAdapter();
        list.setAdapter(adapter);
        var builder = new GalleryDialogBuilder(owner)
                .setTitle(folders ? R.string.image_search_scope_pick_folder : R.string.image_search_scope_pick_album)
                .setView(body).setNegativeButton(android.R.string.cancel, null);
        if (multiple) builder.setPositiveButton("完成", (d, w) -> accept.run()).setNeutralButton("清除", null);
        AlertDialog dialog = builder.create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            Row row = adapter.getItem(position);
            if (multiple) {
                if (row.covered(draft)) {
                    Ui.toast(owner, "此目录已包含在上级目录中");
                    return;
                }
                if (!draft.remove(row.folder)) {
                    String prefix = row.folder.indexOf('|') == row.folder.length()-1 ? row.folder : row.folder + "/";
                    draft.removeIf(key -> key.startsWith(prefix));
                    draft.add(row.folder);
                }
                scopeHint.setText("已选 " + draft.size() + " 个文件夹，含全部子目录");
                adapter.notifyDataSetChanged();
                return;
            }
            dialog.dismiss();
            selected.accept(row.query(), row.label(owner));
        });
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable s) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                adapter.render(s.toString());
                list.setSelection(0);
            }
        });
        dialog.show();
        ui.dialog(dialog);
        if (multiple) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            draft.clear();
            scopeHint.setText("已选 0 个文件夹，含全部子目录");
            adapter.notifyDataSetChanged();
        });
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        for (int i = 0; i < rows.size(); i++) {
            if (multiple ? draft.contains(rows.get(i).folder) : rows.get(i).selected(current)) {
                list.setSelection(Math.max(0, i - 1));
                break;
            }
        }
        return dialog;
    }
}
