package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;
import org.json.JSONObject;

/** Owns vault data filtering/sorting, thumbnail decoding, selection state, and grid adapter. */
final class VaultController {
    private static final long MEMORY_PREVIEW_LIMIT = 16L * 1024 * 1024;
    private static final int ASYNC_VIEW_THRESHOLD = 200;

    private record SortEntry(JSONObject asset, String id, String name, long added, long modified, long size) {}

    private static final class WipeableByteArrayOutputStream extends ByteArrayOutputStream {
        WipeableByteArrayOutputStream(int size) { super(size); }
        byte[] rawBuffer() { return buf; }
        int rawCount() { return count; }
        void wipe() {
            Arrays.fill(buf, (byte) 0);
            count = 0;
        }
    }

    private final VaultActivity activity;
    private final VaultStateHolder state;
    final ThreadPoolExecutor previews = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(24), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final ExecutorService viewSorter = Executors.newSingleThreadExecutor();
    private volatile long viewGeneration;

    List<JSONObject> assets = Collections.emptyList();
    List<JSONObject> rows = Collections.emptyList();
    List<MediaSections.Row> gridRows = Collections.emptyList();
    List<String> rowIds = Collections.emptyList();
    boolean groupedByAdded;

    VaultGrid grid;
    private TextView emptyView;
    private TextView titleView;
    private ImageButton backView;
    private View sortView;
    private MediaBrowseUi browseView;

    VaultController(VaultActivity activity, VaultStateHolder state) {
        this.activity = activity;
        this.state = state;
    }

    void bindToolbar(TextView title, ImageButton back) {
        this.titleView = title;
        this.backView = back;
        this.sortView = null;
        this.browseView = null;
        this.grid = null;
        this.emptyView = null;
    }

    void bindUnlockedControls(View sort, MediaBrowseUi browse, TextView empty) {
        this.sortView = sort;
        this.browseView = browse;
        this.emptyView = empty;
    }

    VaultGrid createGrid(IntConsumer onPreviewClick) {
        VaultGrid list = new VaultGrid(activity);
        list.setItemsCanFocus(true);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setAdapter(new VaultAdapter(onPreviewClick));
        this.grid = list;
        return list;
    }

    void clearUnlocked() {
        viewGeneration++;
        assets = Collections.emptyList();
        rows = Collections.emptyList();
        gridRows = Collections.emptyList();
        rowIds = Collections.emptyList();
        previews.getQueue().clear();
    }

    void shutdown() {
        previews.shutdownNow();
        viewSorter.shutdownNow();
    }

    void refreshAssets(VaultRepository vault) {
        try { assets = vault == null ? Collections.emptyList() : vault.assetsView(); }
        catch (Exception unavailable) { assets = Collections.emptyList(); }
    }

    List<JSONObject> selectedAssets() {
        return rows.stream().filter(row -> state.selected.contains(row.optString("id")))
                .collect(Collectors.toList());
    }

    void toggle(int position) {
        String id = rowIds.get(position);
        if (grid != null) grid.anchor = id;
        if (!state.selected.add(id)) state.selected.remove(id);
        updateSelection(activity.isBusy());
    }

    void clearSelection() {
        state.selected.clear();
        if (grid != null) grid.anchor = null;
        updateSelection(activity.isBusy());
    }

    void toggleAll() {
        if (state.selected.size() == rows.size()) state.selected.clear();
        else for (JSONObject row : rows) state.selected.add(row.optString("id"));
        updateSelection(activity.isBusy());
    }

    void updateSelection(boolean busy) {
        if (titleView == null || backView == null) return;
        boolean active = !state.selected.isEmpty();
        if (active) SelectionUi.count(titleView, state.selected.size(), rows.size());
        else {
            titleView.setText("加密保险箱");
            titleView.setContentDescription(null);
        }
        titleView.setOnClickListener(active && !busy ? v -> toggleAll() : null);
        titleView.setClickable(active && !busy);
        if (active) {
            SelectionUi.applyCloseButton(backView, "退出选择", null);
        } else {
            backView.setImageDrawable(new ToolbarIcons.Icon("back", Color.WHITE));
            backView.setContentDescription("返回");
            backView.setTooltipText("返回");
        }
        if (browseView != null) browseView.selecting(active);
        if (sortView != null) sortView.setVisibility(active ? View.GONE : View.VISIBLE);
        if (grid == null) return;
        for (int i = 0; i < grid.getChildCount(); i++) {
            if (!(grid.getChildAt(i) instanceof LinearLayout row) || row instanceof MediaGroupHeader) continue;
            for (int column = 0; column < row.getChildCount(); column++) {
                View tile = row.getChildAt(column);
                updateChecked(tile, state.selected.contains(tile.getTag()));
            }
        }
    }

    private static void updateChecked(View tile, boolean checked) {
        tile.setActivated(checked);
        View overlay = tile.findViewById(R.id.selectionOverlay);
        if (overlay != null) overlay.setVisibility(checked ? View.VISIBLE : View.GONE);
    }

    int columns() {
        return Math.max(2, Math.min(6, activity.getSharedPreferences("display", 0).getInt("columns", 3)));
    }

    static List<MediaSections.Row> sections(List<JSONObject> assets, String sort, int columns, TimeZone zone) {
        List<Models.MediaItem> display = new ArrayList<>(assets.size());
        for (JSONObject asset : assets) {
            Models.MediaItem item = new Models.MediaItem();
            item.name = asset.optString("name");
            item.dateModified = asset.optLong("added".equals(sort) ? "added" : "modified");
            item.size = asset.optJSONObject("primary").optLong("length");
            display.add(item);
        }
        String groupingSort = "name".equals(sort) || "size".equals(sort) ? sort : "modified";
        return MediaSections.rows(display, columns, "day", groupingSort, 1, Collections.emptyMap(), zone);
    }

    void applyView(VaultRepository current) {
        if (grid == null) return;
        grid.finishRange();
        SharedPreferences prefs = activity.getSharedPreferences("display", 0);
        String sort = prefs.getString("vaultSort", "added");
        boolean ascending = prefs.getBoolean("vaultAscending", false);
        int cols = columns();
        TimeZone zone = TimeZone.getDefault();
        String query = state.filename;
        List<JSONObject> snapshot = assets;
        long generation = ++viewGeneration;
        if (snapshot.size() <= ASYNC_VIEW_THRESHOLD) {
            List<JSONObject> sorted = filterAndSort(snapshot, query, sort, ascending);
            List<String> ids = new ArrayList<>(sorted.size());
            for (JSONObject asset : sorted) ids.add(asset.optString("id"));
            List<MediaSections.Row> builtRows = sections(sorted, sort, cols, zone);
            commitView(generation, current, snapshot, sort, sorted, ids, builtRows);
            return;
        }
        if (viewSorter.isShutdown() || activity.isDestroyed()) return;
        List<SortEntry> entries = new ArrayList<>(snapshot.size());
        for (JSONObject asset : snapshot) {
            JSONObject primary = asset.optJSONObject("primary");
            entries.add(new SortEntry(
                    asset,
                    asset.optString("id"),
                    asset.optString("name"),
                    asset.optLong("added"),
                    asset.optLong("modified"),
                    primary == null ? 0L : primary.optLong("length")));
        }
        viewSorter.execute(() -> {
            if (generation != viewGeneration) return;
            List<SortEntry> ordered = filterAndSortEntries(entries, query, sort, ascending);
            if (generation != viewGeneration) return;
            List<JSONObject> sorted = new ArrayList<>(ordered.size());
            List<String> ids = new ArrayList<>(ordered.size());
            List<Models.MediaItem> display = new ArrayList<>(ordered.size());
            boolean byAdded = "added".equals(sort);
            for (SortEntry entry : ordered) {
                sorted.add(entry.asset);
                ids.add(entry.id);
                Models.MediaItem item = new Models.MediaItem();
                item.name = entry.name;
                item.dateModified = byAdded ? entry.added : entry.modified;
                item.size = entry.size;
                display.add(item);
            }
            String groupingSort = "name".equals(sort) || "size".equals(sort) ? sort : "modified";
            List<MediaSections.Row> builtRows = MediaSections.rows(display, cols, "day", groupingSort, 1, Collections.emptyMap(), zone);
            if (generation != viewGeneration) return;
            activity.runOnUiThread(() -> commitView(generation, current, snapshot, sort, sorted, ids, builtRows));
        });
    }

    private void commitView(long generation, VaultRepository current, List<JSONObject> snapshot, String sort,
                            List<JSONObject> sorted, List<String> ids, List<MediaSections.Row> builtRows) {
        if (generation != viewGeneration || grid == null || activity.currentVault() != current
                || activity.isDestroyed() || activity.isFinishing()) return;
        rows = sorted;
        rowIds = ids;
        groupedByAdded = "added".equals(sort);
        gridRows = builtRows;
        if (!state.selected.isEmpty()) {
            Set<String> present = new HashSet<>(ids);
            state.selected.retainAll(present);
        }
        if (emptyView != null) {
            emptyView.setText(snapshot.isEmpty() ? "" : "没有匹配的媒体");
            emptyView.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        }
        ((BaseAdapter) grid.getAdapter()).notifyDataSetChanged();
        updateSelection(activity.isBusy());
    }

    private static List<SortEntry> filterAndSortEntries(List<SortEntry> entries, String filename, String field, boolean ascending) {
        String search = filename.trim().toLowerCase(Locale.ROOT);
        List<SortEntry> result = new ArrayList<>();
        Map<SortEntry, String> names = new IdentityHashMap<>();
        for (SortEntry entry : entries) {
            if (entry.name.toLowerCase(Locale.ROOT).contains(search)) {
                result.add(entry);
                names.put(entry, NaturalNames.key(entry.name));
            }
        }
        Comparator<SortEntry> name = Comparator.comparing(names::get);
        Comparator<SortEntry> order;
        switch (field) {
            case "added": order = Comparator.comparingLong(entry -> entry.added); break;
            case "name": order = Comparator.<SortEntry, String>comparing(entry -> MediaSections.prefix(entry.name, 1)).thenComparing(name); break;
            case "size": order = Comparator.comparingLong(entry -> entry.size); break;
            default: order = Comparator.comparingLong(entry -> entry.modified); break;
        }
        if (!ascending) order = order.reversed();
        if ("modified".equals(field) || "added".equals(field)) {
            boolean byAdded = "added".equals(field);
            order = Comparator.<SortEntry, Boolean>comparing(entry -> (byAdded ? entry.added : entry.modified) <= 0).thenComparing(order);
        }
        result.sort(order.thenComparing(name).thenComparing(entry -> entry.id));
        return result;
    }

    static List<JSONObject> filterAndSort(List<JSONObject> assets, String filename, String field, boolean ascending) {
        String search = filename.trim().toLowerCase(Locale.ROOT);
        List<JSONObject> result = new ArrayList<>();
        Map<JSONObject, String> names = new IdentityHashMap<>();
        for (JSONObject asset : assets) {
            String name = asset.optString("name");
            if (name.toLowerCase(Locale.ROOT).contains(search)) {
                result.add(asset);
                names.put(asset, NaturalNames.key(name));
            }
        }
        Comparator<JSONObject> name = Comparator.comparing(names::get);
        Comparator<JSONObject> order;
        switch (field) {
            case "added": order = Comparator.comparingLong(asset -> asset.optLong("added")); break;
            case "name": order = Comparator.<JSONObject, String>comparing(asset -> MediaSections.prefix(asset.optString("name"), 1)).thenComparing(name); break;
            case "size": order = Comparator.comparingLong(asset -> asset.optJSONObject("primary").optLong("length")); break;
            default: order = Comparator.comparingLong(asset -> asset.optLong("modified")); break;
        }
        if (!ascending) order = order.reversed();
        if ("modified".equals(field) || "added".equals(field))
            order = Comparator.<JSONObject, Boolean>comparing(asset -> asset.optLong(field) <= 0).thenComparing(order);
        result.sort(order.thenComparing(name).thenComparing(asset -> asset.optString("id")));
        return result;
    }

    static String stateLabel(String value) {
        return switch (value) {
            case "LINKED" -> "含 XMP";
            case "ABSENT" -> "无 XMP";
            case "ORPHAN" -> "孤立 XMP";
            case "UNLINKED" -> "未关联 XMP";
            default -> "XMP 未检查";
        };
    }

    Bitmap decode(VaultRepository current, JSONObject asset, int bound) {
        File file = null;
        WipeableByteArrayOutputStream memoryBuffer = null;
        try {
            JSONObject reference = asset.getJSONObject("primary");
            long length = reference.getLong("length");
            if ("ORPHAN".equals(asset.optString("status")) || length > 96L * 1024 * 1024) return null;
            if (length <= MEMORY_PREVIEW_LIMIT) {
                memoryBuffer = new WipeableByteArrayOutputStream((int) Math.max(0L, length));
                current.readObject(asset.getString("id"), "primary", reference, memoryBuffer);
                byte[] plain = memoryBuffer.rawBuffer();
                int plainLen = memoryBuffer.rawCount();
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(plain, 0, plainLen, options);
                if (options.outWidth <= 0 || options.outHeight <= 0) return null;
                options.inSampleSize = 1;
                while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > bound * 2) options.inSampleSize *= 2;
                options.inJustDecodeBounds = false;
                return BitmapFactory.decodeByteArray(plain, 0, plainLen, options);
            }
            file = File.createTempFile("vault-preview-", ".tmp", activity.getCacheDir());
            try (OutputStream out = new FileOutputStream(file)) {
                current.readObject(asset.getString("id"), "primary", reference, out);
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), options);
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > bound * 2) options.inSampleSize *= 2;
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeFile(file.getPath(), options);
        } catch (Exception | OutOfMemoryError unavailable) {
            return null;
        } finally {
            if (memoryBuffer != null) memoryBuffer.wipe();
            if (file != null) file.delete();
        }
    }

    final class VaultGrid extends ListView {
        String anchor;
        private RangeSelection<String> range;
        private boolean touching;
        private float x, y;
        private int last = -1;
        private final Runnable edgeScroll = new Runnable() {
            @Override public void run() {
                if (range == null) return;
                int edge = Math.min(Ui.dp(activity, 56), Math.max(1, getHeight() / 3));
                int direction = y < edge ? -1 : y > getHeight() - edge ? 1 : 0;
                if (direction != 0) {
                    smoothScrollBy(direction * Ui.dp(activity, 22), 32);
                    int at = tileAt();
                    extend(at >= 0 ? at : edgeTile(direction));
                }
                postDelayed(this, 40);
            }
        };

        VaultGrid(Context context) { super(context); }

        void begin(int position) {
            int start = state.selected.isEmpty() ? -1 : rowIds.indexOf(anchor);
            if (start < 0) start = position;
            range = new RangeSelection<>(rowIds, state.selected, start, !state.selected.contains(rowIds.get(position)));
            extend(position);
            if (!touching) { finishRange(); return; }
            requestDisallowInterceptTouchEvent(true);
            post(edgeScroll);
        }

        void extend(int position) {
            if (range == null || position < 0 || position >= rowIds.size()) return;
            last = position;
            state.selected.clear();
            state.selected.addAll(range.at(position));
            updateSelection(activity.isBusy());
        }

        void finishRange() {
            if (range != null && last >= 0 && last < rowIds.size()) anchor = rowIds.get(last);
            range = null;
            last = -1;
            removeCallbacks(edgeScroll);
            requestDisallowInterceptTouchEvent(false);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            x = event.getX();
            y = event.getY();
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                finishRange();
                touching = true;
            }
            if (range != null && action != MotionEvent.ACTION_DOWN) {
                if (action == MotionEvent.ACTION_MOVE) extend(tileAt());
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    finishRange();
                    touching = false;
                }
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) touching = false;
            return super.dispatchTouchEvent(event);
        }

        private int tileAt() {
            int position = pointToPosition((int) x, (int) y);
            if (position < 0 || position >= gridRows.size() || gridRows.get(position).header) return -1;
            View child = getChildAt(position - getFirstVisiblePosition());
            if (!(child instanceof LinearLayout line)) return -1;
            MediaSections.Row row = gridRows.get(position);
            for (int column = 0; column < row.end - row.start; column++) {
                View tile = line.getChildAt(column);
                int left = line.getLeft() + tile.getLeft(), top = line.getTop() + tile.getTop();
                if (x >= left && x < left + tile.getWidth() && y >= top && y < top + tile.getHeight())
                    return row.start + column;
            }
            return -1;
        }

        private int edgeTile(int direction) {
            int first = getFirstVisiblePosition(), end = Math.min(gridRows.size(), first + getChildCount());
            for (int at = direction < 0 ? first : end - 1; at >= first && at < end; at -= direction) {
                MediaSections.Row row = gridRows.get(at);
                if (!row.header) return direction < 0 ? row.start : row.end - 1;
            }
            return -1;
        }

        @Override protected void onDetachedFromWindow() {
            finishRange();
            touching = false;
            super.onDetachedFromWindow();
        }
    }

    private final class VaultAdapter extends BaseAdapter {
        private final IntConsumer onPreviewClick;
        VaultAdapter(IntConsumer onPreviewClick) { this.onPreviewClick = onPreviewClick; }

        @Override public int getCount() { return gridRows.size(); }
        @Override public MediaSections.Row getItem(int position) { return gridRows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) { return getItem(position).header ? 0 : 1; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) { return false; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            MediaSections.Row entry = getItem(position);
            if (entry.header) {
                MediaGroupHeader header = recycled instanceof MediaGroupHeader
                        ? (MediaGroupHeader) recycled : new MediaGroupHeader(activity);
                String label = groupedByAdded && entry.key.isEmpty() ? "加入日期未知" : entry.label;
                header.bind(label, entry.count, "");
                return header;
            }
            LinearLayout line = recycled instanceof LinearLayout
                    ? (LinearLayout) recycled : new LinearLayout(activity);
            int cols = columns(), gap = Ui.dp(activity, 2);
            int width = parent.getWidth() > 0 ? parent.getWidth() : activity.getResources().getDisplayMetrics().widthPixels;
            int side = Math.max(64, (width - gap * (cols - 1)) / cols);
            if (line.getChildCount() != cols) line.removeAllViews();
            for (int column = 0; column < cols; column++) {
                int index = entry.start + column;
                FrameLayout tile = (FrameLayout) line.getChildAt(column);
                if (index < entry.end) {
                    tile = bindTile(index, tile);
                    tile.setVisibility(View.VISIBLE);
                    tile.setOnClickListener(v -> {
                        if (state.selected.isEmpty()) onPreviewClick.accept(index);
                        else toggle(index);
                    });
                    tile.setOnLongClickListener(v -> { grid.begin(index); return true; });
                } else {
                    if (tile == null) tile = new FrameLayout(activity);
                    tile.setVisibility(View.INVISIBLE);
                    tile.setOnClickListener(null);
                    tile.setOnLongClickListener(null);
                }
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, side, 1);
                if (column > 0) size.setMarginStart(gap);
                size.bottomMargin = gap;
                if (tile.getParent() == null) line.addView(tile, column, size);
                else tile.setLayoutParams(size);
            }
            return line;
        }

        private FrameLayout bindTile(int position, FrameLayout recycled) {
            FrameLayout tile = recycled == null ? new FrameLayout(activity) : recycled;
            if (tile.getChildCount() == 0) {
                ImageView preview = new ImageView(activity);
                preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
                tile.addView(preview, new FrameLayout.LayoutParams(-1, -1));
                TextView name = new TextView(activity);
                name.setTextColor(Color.WHITE);
                name.setBackgroundColor(0xa0000000);
                name.setMaxLines(2);
                tile.addView(name, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
                SelectionOverlay overlay = new SelectionOverlay(activity, null);
                overlay.setId(R.id.selectionOverlay);
                tile.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
            }
            JSONObject asset = rows.get(position);
            String id = asset.optString("id");
            ((TextView) tile.getChildAt(1)).setText(asset.optString("name"));
            tile.setTag(id);
            updateChecked(tile, state.selected.contains(id));
            tile.setContentDescription(asset.optString("name") + " · " + stateLabel(asset.optString("status")));
            ImageView image = (ImageView) tile.getChildAt(0);
            VaultRepository current = activity.currentVault();
            String key = current.id + ":" + id;
            image.setTag(key);
            Bitmap existing = state.thumbnails.get(key);
            image.setImageBitmap(existing);
            if (existing == null && !"ORPHAN".equals(asset.optString("status"))) previews.execute(() -> {
                Bitmap bitmap = decode(current, asset, 220);
                activity.runOnUiThread(() -> {
                    if (activity.currentVault() != current || bitmap == null) return;
                    state.thumbnails.put(key, bitmap);
                    if (key.equals(image.getTag())) image.setImageBitmap(bitmap);
                });
            });
            return tile;
        }
    }
}
