package com.animeshelf.app;

import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.*;

/** Recycled directory rows in the same scrolling adapter as sibling media, with partial cover updates. */
final class FolderPrefix implements MediaRecyclerView.Prefix {
    final GalleryActivity activity;
    final MediaRecyclerView grid;
    final List<Models.FolderNode> folders;
    final FolderSelection selection;
    private final Map<String, Integer> pathToIndex;

    FolderPrefix(GalleryActivity a, MediaRecyclerView grid, List<Models.FolderNode> folders) {
        activity = a;
        this.grid = grid;
        this.folders = folders;
        selection = a.folderSelection(folders);
        pathToIndex = new HashMap<>(folders.size() * 2 + 4);
        for (int i = 0, n = folders.size(); i < n; i++) {
            pathToIndex.put(folders.get(i).path, i);
        }
    }

    public int count() {
        return 1 + (folders.size() + grid.collectionColumns() - 1) / grid.collectionColumns();
    }

    void updateCover(String folderPath, String coverUri) {
        if (folderPath == null) return;
        Integer index = pathToIndex.get(folderPath);
        if (index == null || index < 0 || index >= folders.size()) return;
        Models.FolderNode folder = folders.get(index);
        boolean changed = !Objects.equals(folder.coverUri, coverUri);
        folder.coverUri = coverUri;
        updateVisibleCellCover(index, folderPath, coverUri, !changed);
    }

    void updateCovers(Map<String, String> covers) {
        if (covers == null || covers.isEmpty()) return;
        for (Map.Entry<String, String> entry : covers.entrySet()) {
            updateCover(entry.getKey(), entry.getValue());
        }
    }

    private void updateVisibleCellCover(int index, String folderPath, String coverUri, boolean onlyIfUnbound) {
        int columns = Math.max(1, grid.collectionColumns());
        int rowPos = 1 + index / columns;
        int col = index % columns;
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(rowPos);
        if (vh == null || !(vh.itemView instanceof ViewGroup)) return;
        ViewGroup container = (ViewGroup) vh.itemView;
        if (container.getChildCount() == 0) return;
        View child = container.getChildAt(0);
        if (!(child instanceof LinearLayout)) return;
        LinearLayout row = (LinearLayout) child;
        if (col >= row.getChildCount()) return;
        View cell = row.getChildAt(col);
        CoverCards.Holder holder = cell.getTag() instanceof CoverCards.Holder ? (CoverCards.Holder) cell.getTag() : null;
        if (holder != null && folderPath.equals(holder.itemKey)) {
            if (!onlyIfUnbound || (coverUri != null && holder.image.getTag() == null)) {
                CoverCards.updateCover(activity, cell, coverUri);
            }
        }
    }

    public View view(int position, View recycled, ViewGroup parent) {
        if (position == 0) {
            TextView heading = recycled instanceof TextView ? (TextView) recycled : new TextView(activity);
            heading.setText("文件夹 · " + folders.size());
            heading.setTextSize(16);
            if (heading != recycled) {
                int surface = GalleryPalette.toolbar(activity);
                heading.setTextColor(android.graphics.Color.WHITE);
                Ui.themePanel(heading, surface);
                Ui.themeText(heading, surface);
            }
            heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.setPadding(Ui.dp(activity, 10), 0, Ui.dp(activity, 10), 0);
            int headerHeight = Ui.dp(activity, 36);
            ViewGroup.LayoutParams hlp = heading.getLayoutParams();
            if (hlp == null || hlp.width != ViewGroup.LayoutParams.MATCH_PARENT || hlp.height != headerHeight) {
                heading.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerHeight));
            }
            return heading;
        }
        LinearLayout row = recycled instanceof LinearLayout ? (LinearLayout) recycled : new LinearLayout(activity);
        int columns = grid.collectionColumns();
        int gap = Ui.dp(activity, 2);
        int width = grid.getWidth() > 0 ? grid.getWidth() : activity.getResources().getDisplayMetrics().widthPixels;
        int side = Math.max(Ui.dp(activity, 40), (width - grid.getPaddingLeft() - grid.getPaddingRight() - gap * (columns - 1)) / columns);
        ViewGroup.LayoutParams rlp = row.getLayoutParams();
        if (rlp == null || rlp.width != ViewGroup.LayoutParams.MATCH_PARENT || rlp.height != side) {
            row.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, side));
        }
        if (row.getChildCount() != columns) row.removeAllViews();
        for (int col = 0; col < columns; col++) {
            int index = (position - 1) * columns + col;
            View old = row.getChildCount() > col ? row.getChildAt(col) : null;
            View cell;
            if (index < folders.size()) {
                Models.FolderNode folder = folders.get(index);
                cell = CoverCards.collection(activity, old, row, CategoryView.GRID, folder.name, folder.totalCount, "", folder.coverUri, columns);
                if (cell.getTag() instanceof CoverCards.Holder) {
                    ((CoverCards.Holder) cell.getTag()).itemKey = folder.path;
                }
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
                if (cell.getTag() instanceof CoverCards.Holder) {
                    ((CoverCards.Holder) cell.getTag()).itemKey = null;
                }
                cell.setVisibility(View.INVISIBLE);
                cell.setOnClickListener(null);
                cell.setOnLongClickListener(null);
            }
            int marginRight = col + 1 < columns ? gap : 0;
            ViewGroup.LayoutParams existingLp = cell.getLayoutParams();
            if (existingLp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) existingLp;
                if (p.width != 0 || p.height != side || p.weight != 1f || p.rightMargin != marginRight) {
                    p.width = 0;
                    p.height = side;
                    p.weight = 1f;
                    p.rightMargin = marginRight;
                    cell.setLayoutParams(p);
                }
            } else {
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, side, 1f);
                p.rightMargin = marginRight;
                cell.setLayoutParams(p);
            }
            if (cell != old) {
                if (old != null) row.removeViewAt(col);
                row.addView(cell, col);
            }
        }
        return row;
    }
}
