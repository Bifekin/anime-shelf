package com.animeshelf.app;

import android.app.Activity;
import android.view.*;
import android.widget.*;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.List;

/** Child albums scroll away with media, including inside smart albums. */
final class AlbumPrefix implements MediaRecyclerView.Prefix {
    final Activity activity;
    final MediaRecyclerView grid;
    final List<Models.Album> albums;
    final Runnable changed;
    final AlbumSelection selection;

    AlbumPrefix(Activity a, MediaRecyclerView grid, List<Models.Album> albums, Runnable changed) {
        activity = a;
        this.grid = grid;
        this.albums = albums;
        this.changed = changed;
        selection = ((GalleryActivity) a).albumSelection(albums);
    }

    public int count() {
        return 1 + (albums.size() + grid.collectionColumns() - 1) / grid.collectionColumns();
    }

    public View view(int position, View recycled, ViewGroup parent) {
        if (position == 0) {
            TextView heading = recycled instanceof TextView ? (TextView) recycled : new TextView(activity);
            heading.setText("相册 · " + albums.size());
            heading.setTextSize(16);
            if (heading != recycled) {
                int surface = GalleryPalette.toolbar(activity);
                heading.setTextColor(android.graphics.Color.WHITE);
                Ui.themePanel(heading, surface);
                Ui.themeText(heading, surface);
            }
            heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.setPadding(Ui.dp(activity, 10), 0, Ui.dp(activity, 10), 0);
            heading.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 36)));
            return heading;
        }
        LinearLayout row = recycled instanceof LinearLayout ? (LinearLayout) recycled : new LinearLayout(activity);
        int columns = grid.collectionColumns();
        int gap = Ui.dp(activity, 2);
        int width = grid.getWidth() > 0 ? grid.getWidth() : activity.getResources().getDisplayMetrics().widthPixels;
        int side = Math.max(Ui.dp(activity, 40), (width - grid.getPaddingLeft() - grid.getPaddingRight() - gap * (columns - 1)) / columns);
        row.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, side));
        if (row.getChildCount() != columns) row.removeAllViews();
        for (int col = 0; col < columns; col++) {
            int index = (position - 1) * columns + col;
            View old = row.getChildCount() > col ? row.getChildAt(col) : null;
            View cell;
            if (index < albums.size()) {
                Models.Album album = albums.get(index);
                cell = CoverCards.album(activity, old, row, CategoryView.GRID, album, columns);
                cell.setVisibility(View.VISIBLE);
                AlbumSelection.mark(cell, selection.selected.contains(album.id));
                cell.setOnClickListener(v -> {
                    if (selection.active()) selection.toggle(album);
                    else AlbumUi.open(activity, album);
                });
                cell.setOnLongClickListener(v -> {
                    ((GalleryActivity) activity).selectAlbum(album);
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
