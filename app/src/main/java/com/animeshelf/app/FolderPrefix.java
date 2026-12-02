package com.animeshelf.app;

import android.view.*;
import android.widget.*;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.List;

/** Recycled directory rows in the same scrolling adapter as sibling media. */
final class FolderPrefix implements MediaRecyclerView.Prefix {
    final GalleryActivity activity;
    final MediaRecyclerView grid;
    final List<Models.FolderNode> folders;
    final FolderSelection selection;

    FolderPrefix(GalleryActivity a, MediaRecyclerView grid, List<Models.FolderNode> folders) {
        activity = a;
        this.grid = grid;
        this.folders = folders;
        selection = a.folderSelection(folders);
    }

    public int count() {
        return 1 + (folders.size() + grid.mediaColumns() - 1) / grid.mediaColumns();
    }

    public View view(int position, View recycled, ViewGroup parent) {
        if (position == 0) {
            TextView heading = recycled instanceof TextView ? (TextView) recycled : new TextView(activity);
            heading.setText("文件夹 · " + folders.size());
            heading.setTextSize(16);
            heading.setTextColor(android.graphics.Color.WHITE);
            heading.setBackgroundColor(activity.getColor(R.color.toolbar));
            heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.setPadding(Ui.dp(activity, 10), 0, Ui.dp(activity, 10), 0);
            heading.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 36)));
            return heading;
        }
        LinearLayout row = recycled instanceof LinearLayout ? (LinearLayout) recycled : new LinearLayout(activity);
        int columns = grid.mediaColumns();
        int gap = Ui.dp(activity, 2);
        int width = grid.getWidth() > 0 ? grid.getWidth() : activity.getResources().getDisplayMetrics().widthPixels;
        int side = Math.max(Ui.dp(activity, 40), (width - grid.getPaddingLeft() - grid.getPaddingRight() - gap * (columns - 1)) / columns);
        row.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, side));
        if (row.getChildCount() != columns) row.removeAllViews();
        for (int col = 0; col < columns; col++) {
            int index = (position - 1) * columns + col;
            View old = row.getChildCount() > col ? row.getChildAt(col) : null;
            View cell;
            if (index < folders.size()) {
                Models.FolderNode folder = folders.get(index);
                cell = CoverCards.collection(activity, old, row, CategoryView.GRID, folder.name, folder.totalCount, "", folder.coverUri, columns);
                cell.setVisibility(View.VISIBLE);
                AlbumSelection.mark(cell, selection.selected.contains(folder.path));
                cell.setOnClickListener(v -> {
                    if (selection.active()) activity.selectFolder(folder);
                    else activity.navigateFolder(folder.path);
                });
                cell.setOnLongClickListener(v -> {
                    activity.selectFolder(folder);
                    return true;
                });
            } else {
                cell = old == null ? new View(activity) : old;
                cell.setVisibility(View.INVISIBLE);
                cell.setOnClickListener(null);
                cell.setOnLongClickListener(null);
            }
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, side, 1);
            if (col + 1 < columns) p.rightMargin = gap;
            cell.setLayoutParams(p);
            if (cell != old) {
                if (old != null) row.removeViewAt(col);
                row.addView(cell, col);
            }
        }
        return row;
    }
}
