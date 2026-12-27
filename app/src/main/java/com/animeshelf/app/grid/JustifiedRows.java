package com.animeshelf.app.grid;

import androidx.recyclerview.widget.GridLayoutManager;
import com.animeshelf.app.Models;
import com.animeshelf.app.grid.MediaRecyclerAdapter.Entry;

import java.util.Arrays;
import java.util.List;

/**
 * Pixel spans for just the active adapter window. The trailing inset of the last
 * tile consumes any unused width, so headers and the next row always start at zero.
 * Lookup during scrolling, including reverse layout and accessibility, is O(1).
 */
final class JustifiedRows extends GridLayoutManager.SpanSizeLookup {
    private static final int MAX_ITEMS = 32;
    final int width, gap, target;
    private final int minimum;
    private int[] x = {}, w = {}, h = {}, group = {};
    private int[] previous = {};
    private int previousStart;
    private int size, groups, media, widest;
    private long occupied;
    private int planned;

    JustifiedRows(int width, int gap, int target, int minimum) {
        this.width = Math.max(1, width);
        this.gap = Math.max(0, gap);
        this.target = Math.max(1, target);
        this.minimum = Math.min(this.width, Math.max(1, minimum));
    }

    private void reserve(int count) {
        if (count <= x.length) return;
        int capacity = Math.max(count, x.length + x.length / 2);
        x = Arrays.copyOf(x, capacity);
        w = Arrays.copyOf(w, capacity);
        h = Arrays.copyOf(h, capacity);
        group = Arrays.copyOf(group, capacity);
    }

    @Override public int getSpanSize(int position) {
        if (position < 0 || position >= size) return width;
        return (position + 1 < size && x[position + 1] != 0 ? x[position + 1] : width) - x[position];
    }

    @Override public int getSpanIndex(int position, int spanCount) {
        return position >= 0 && position < size ? x[position] : 0;
    }

    @Override public int getSpanGroupIndex(int position, int spanCount) {
        return position >= 0 && position < size ? group[position] : 0;
    }

    int itemWidth(int p) { return w[p]; }
    int itemHeight(int p) { return h[p]; }
    int endInset(int p) { return p >= 0 && p < size ? getSpanSize(p) - w[p] : 0; }
    boolean startsRow(int p) { return x[p] == 0; }
    int widestRow() { return Math.max(1, widest); }
    int plannedItems() { return planned; }

    // The old window is overwritten in place. Preserve only the measurements required
    // for rebinding, not media references or a second layout. Appends touch one row.
    private void remember(int from) {
        previousStart = from;
        int count = (size - from) * 3;
        if (previous.length < count) previous = new int[count];
        for (int i = from, k = 0; i < size; i++) {
            previous[k++] = w[i];
            previous[k++] = h[i];
            previous[k++] = endInset(i);
        }
    }

    boolean changed(int oldPosition, int position) {
        int k = (oldPosition - previousStart) * 3;
        return previous[k] != w[position] || previous[k + 1] != h[position]
                || previous[k + 2] != endInset(position);
    }

    int start(int p) {
        while (p > 0 && x[p] != 0) p--;
        return p;
    }

    int estimate(int viewport) {
        if (occupied == 0) return 0;
        return Math.max(1, (int) Math.ceil((double) Math.max(1, viewport) * media / occupied));
    }

    /** Reopen only the provisional final row. Completed rows retain their pixel widths. */
    int append(List<Entry> next) {
        int from = size;
        if (size > 0 && h[size - 1] > 0 && next.get(size).isMedia()) {
            from = start(size - 1);
            media -= size - from;
            occupied -= h[from] + gap;
            groups--;
        }
        planned = 0;
        remember(from);
        reserve(next.size());
        size = next.size();
        layout(next, from, size);
        return from;
    }

    /**
     * Keep complete rows in the overlapping run when advancing or prepending pages.
     * A new seek with no overlap lays out only its own window. A partial boundary,
     * group change, or changed dimensions end reuse at a safe row boundary.
     */
    void replace(List<Entry> old, List<Entry> next) {
        if (!old.isEmpty() && !next.isEmpty()) remember(0);
        int a = firstMedia(old), b = firstMedia(next), keep = 0;
        if (size == old.size() && a < size && b < next.size()) {
            long first = next.get(b).media.id;
            int at = locate(old, a, first);
            if (at != -1) a = at;
            else b = locate(next, b, old.get(a).media.id);
            if (b != -1) {
                while (a < size && !startsRow(a)) { a++; b++; }
                while (a + keep < size && b + keep < next.size()
                        && sameShape(old.get(a + keep), next.get(b + keep))) keep++;
                // The decision to end a row depends on the following item, even when that
                // item was a header. Removing a grouping must reopen a former short tail.
                if (keep > 0 && (a + keep != size || b + keep != next.size())) {
                    keep = start(a + keep - 1) - a;
                }
            }
        }
        reserve(next.size());
        if (keep > 0) {
            System.arraycopy(x, a, x, b, keep);
            System.arraycopy(w, a, w, b, keep);
            System.arraycopy(h, a, h, b, keep);
        }
        groups = media = planned = widest = 0;
        occupied = 0;
        size = next.size();
        if (keep == 0) {
            layout(next, 0, size);
            return;
        }
        layout(next, 0, b);
        int row = b;
        for (int i = b; i < b + keep; i++) {
            if (startsRow(i)) {
                row = i;
                groups++;
                if (h[i] > 0) occupied += h[i] + gap;
            }
            group[i] = groups - 1;
            if (h[i] > 0) media++;
            widest = Math.max(widest, i - row + 1);
        }
        layout(next, b + keep, size);
    }

    private static int firstMedia(List<Entry> rows) {
        int i = 0;
        while (i < rows.size() && !rows.get(i).isMedia()) i++;
        return i;
    }

    private static int locate(List<Entry> entries, int from, long id) {
        for (int i = from; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.isMedia() && entry.media.id == id) return i;
        }
        return -1;
    }

    private static boolean sameShape(Entry a, Entry b) {
        return MediaRecyclerAdapter.areEntriesSameItem(a, b)
                && (!a.isMedia() || a.media.width == b.media.width && a.media.height == b.media.height);
    }

    private static double aspect(Models.MediaItem m) {
        // Bound the box for panoramas and scrolls, never the image itself (FIT_CENTER).
        if (m.width <= 0 || m.height <= 0) return 1;
        return Math.max(.45, Math.min(2.5, (double) m.width / m.height));
    }

    private void layout(List<Entry> entries, int from, int end) {
        planned += end - from;
        for (int i = from; i < end; ) {
            if (!entries.get(i).isMedia()) {
                x[i] = h[i] = 0;
                w[i] = width;
                group[i++] = groups++;
                continue;
            }
            int stop = i;
            double sum = 0, best = 0, narrowest = 2.5;
            while (stop < end && stop - i < MAX_ITEMS && entries.get(stop).isMedia()) {
                double ratio = aspect(entries.get(stop).media);
                double trial = (width - gap * (stop - i)) / (sum + ratio);
                narrowest = Math.min(narrowest, ratio);
                if (stop > i && (trial * narrowest < minimum || trial < minimum
                        || Math.abs(trial - target) > Math.abs(best - target))) break;
                sum += ratio;
                best = trial;
                stop++;
                if (best <= target) break;
            }
            int count = stop - i;
            boolean tail = stop == entries.size() || !entries.get(stop).isMedia();
            double height = Math.min(best, tail ? target : target * 1.5);
            int rowHeight = Math.max(1, (int) Math.round(height));
            int pixels = width - (count - 1) * gap;
            int used = Math.min(pixels, Math.max(count * minimum, (int) Math.round(height * sum)));
            int left = 0;
            double cumulative = 0;
            for (int j = i; j < stop; j++) {
                cumulative += aspect(entries.get(j).media);
                int edge = j + 1 == stop ? used : (int) Math.round(used * cumulative / sum);
                edge = Math.min(used - (stop - j - 1) * minimum, Math.max(left + minimum, edge));
                x[j] = left + (j - i) * gap;
                w[j] = edge - left;
                h[j] = rowHeight;
                group[j] = groups;
                left = edge;
            }
            occupied += rowHeight + gap;
            media += count;
            widest = Math.max(widest, count);
            groups++;
            i = stop;
        }
    }
}
