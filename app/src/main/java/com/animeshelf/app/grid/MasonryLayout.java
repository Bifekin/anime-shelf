package com.animeshelf.app.grid;

import android.graphics.PointF;
import android.view.View;
import android.view.ViewGroup;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.recyclerview.widget.RecyclerView;
import java.util.Arrays;
import java.util.List;

/**
 * Only the published adapter window has coordinates. Keep common columns across a
 * slide, so removing a page never seeds a different shortest-column sequence.
 * Scrolling reuses attached children, and never measures offscreen media.
 */
final class MasonryLayout extends RecyclerView.LayoutManager
        implements RecyclerView.SmoothScroller.ScrollVectorProvider {
    private final int columns;
    private final int[] lines;
    private final int gap;
    private Window window;
    private int scroll;
    private int requestedEdge;
    private int target = RecyclerView.NO_POSITION, offset;

    private final MediaRecyclerAdapter adapter;

    MasonryLayout(MediaRecyclerAdapter adapter, int columns, int gap) {
        this.adapter = adapter;
        this.columns = columns;
        this.gap = gap;
        lines = new int[columns];
    }

    @Override public RecyclerView.LayoutParams generateDefaultLayoutParams() {
        return new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    @Override public boolean canScrollVertically() { return true; }

    @Override public void onDetachedFromWindow(RecyclerView view, RecyclerView.Recycler recycler) {
        super.onDetachedFromWindow(view, recycler);
        // Match the grid's recycle-on-detach policy. Keep the window and scroll offset
        // so the same gallery can be reattached without choosing new column positions.
        removeAndRecycleAllViews(recycler);
        recycler.clear();
    }

    @Override public void onAttachedToWindow(RecyclerView view) {
        super.onAttachedToWindow(view);
        if (window != null) requestLayout();
    }

    @Override public void onItemsUpdated(RecyclerView view, int start, int count, Object payload) {
        // A review-mode change also resizes headings that are not attached. Ordinary
        // checkmarks and badge payloads need no change to the column plan.
        if (window != null && window.reviewing != adapter.isGroupReviewActive()) requestLayout();
    }

    @Override public int getColumnCountForAccessibility(RecyclerView.Recycler recycler, RecyclerView.State state) {
        return columns;
    }

    @Override public void onInitializeAccessibilityNodeInfoForItem(RecyclerView.Recycler recycler,
            RecyclerView.State state, View child, AccessibilityNodeInfoCompat info) {
        super.onInitializeAccessibilityNodeInfoForItem(recycler, state, child, info);
        int pos = getPosition(child);
        if (window == null || pos < 0 || pos >= window.size) return;
        int lane = window.lane[pos];
        // There are no shared rows. Keep logical reading order but announce the real
        // column and let headings and folder prefixes occupy the entire collection.
        info.setCollectionItemInfo(AccessibilityNodeInfoCompat.CollectionItemInfoCompat.obtain(
                pos, 1, Math.max(0, lane), lane < 0 ? columns : 1,
                window.entries.get(pos).header || child.isAccessibilityHeading(), child.isSelected()));
    }

    @Override public PointF computeScrollVectorForPosition(int position) {
        // A short tile may be above the viewport while a preceding portrait is still visible.
        if (window != null && position >= 0 && position < window.size)
            return new PointF(0, window.top[position] < scroll ? -1 : 1);
        int first = getChildCount() == 0 ? 0 : getPosition(getChildAt(0));
        return new PointF(0, position < first ? -1 : 1);
    }

    void scrollToPositionWithOffset(int position, int y) {
        requestedEdge = 0;
        target = position;
        offset = y;
        requestLayout();
    }

    @Override public void scrollToPosition(int position) { scrollToPositionWithOffset(position, 0); }

    void scrollToEdge(boolean end) {
        requestedEdge = end ? 1 : -1;
        target = RecyclerView.NO_POSITION;
        requestLayout();
    }

    void inheritTarget(MasonryLayout previous) {
        if (previous == null) return;
        target = previous.target;
        offset = previous.offset;
        requestedEdge = previous.requestedEdge;
    }

    private int viewport() { return Math.max(1, getHeight() - getPaddingTop() - getPaddingBottom()); }

    private final class Window {
        final List<MediaRecyclerAdapter.Entry> entries;
        final int[] top, height, maxBottom, minTop;
        final byte[] lane;
        final int size, side;
        final boolean reviewing;

        Window(MediaRecyclerAdapter adapter, Window old, int anchor) {
            entries = adapter.getCurrentList();
            size = entries.size();
            side = adapter.cellSide();
            top = new int[size];
            height = new int[size];
            lane = new byte[size];
            maxBottom = new int[size];
            minTop = new int[size];
            reviewing = adapter.isGroupReviewActive();
            int header = adapter.groupHeaderHeight();
            for (int i = 0; i < size; i++) {
                var e = entries.get(i);
                // Only a variable-height folder/album prefix needs a provisional size.
                height[i] = e.isMedia() ? MediaRecyclerAdapter.cellHeightFor(e.media, side,
                        MediaRecyclerView.LAYOUT_MASONRY) : e.header ? header : Math.max(1, side / 3);
            }
            if (old == null || old.side != side || !retain(old, anchor)) {
                Arrays.fill(lines, 0);
                for (int i = 0; i < size; i++) place(i, true);
            }
            index();
        }

        private boolean matches(int i, Window old, int j) {
            if (j < 0 || j >= old.size) return false;
            var a = entries.get(i);
            var b = old.entries.get(j);
            if (a.isMedia()) return b.isMedia() && a.media.id == b.media.id && height[i] == old.height[j];
            if (a.header) return b.header && java.util.Objects.equals(a.key,b.key);
            return b.isPrefix() && a.prefixIndex == b.prefixIndex && a.prefixToken == b.prefixToken;
        }

        private boolean retain(Window old, int anchor) {
            // An inline stack inserts or removes cards inside a paged window. Its prefix
            // may start midway down several columns, not at a common baseline. Preserve
            // those coordinates up to the splice, then lay out only the changed suffix.
            int common = 0;
            boolean hasMedia = false;
            while (common < size && matches(common, old, common)) {
                hasMedia |= entries.get(common).isMedia();
                common++;
            }
            if (hasMedia) {
                reuse(old, 0, common, 0);
                return true;
            }

            if (anchor < 0 || anchor >= size || !entries.get(anchor).isMedia()) return false;
            int prior = 0;
            while (prior < old.size && !matches(anchor, old, prior)) prior++;
            if (prior == old.size) return false;
            int delta = prior - anchor, lo = anchor, hi = anchor + 1;
            while (lo > 0 && matches(lo - 1, old, lo - 1 + delta)) lo--;
            while (hi < size && matches(hi, old, hi + delta)) hi++;
            // A slide can add or drop a folder prefix and split the first group header.
            if (hi - lo < columns || (lo != 0 && lo + delta != 0
                    && entries.get(0).isMedia() && old.entries.get(0).isMedia())
                    || (hi != size && hi + delta != old.size)) return false;
            reuse(old, lo, hi, delta);
            return true;
        }

        private void reuse(Window old, int lo, int hi, int delta) {
            System.arraycopy(old.lane, lo + delta, lane, lo, hi - lo);
            System.arraycopy(old.top, lo + delta, top, lo, hi - lo);
            // Measured prefix heights are reusable. The fixed heading height, however,
            // changes for every group together when toggling quick review.
            for (int i = lo; i < hi && entries.get(i).isPrefix(); i++) height[i] = old.height[i + delta];
            if (reviewing != old.reviewing) {
                int shift = 0;
                for (int i = lo; i < hi; i++) {
                    top[i] += shift;
                    if (entries.get(i).header) shift += height[i] - old.height[i + delta];
                }
            }
            if (hi < size) {
                Arrays.fill(lines, top[lo]);
                for (int i = lo; i < hi; i++) updateLine(i, top[i] + height[i] + gap);
                for (int i = hi; i < size; i++) place(i, true);
            }
            if (lo > 0) {
                // A short overlap may contain no tile in one lane. If both ends changed,
                // its backward and forward fills must begin at the same dividing line.
                Arrays.fill(lines, hi < size ? top[lo] : top[hi - 1] + height[hi - 1]);
                for (int i = hi - 1; i >= lo; i--) updateLine(i, top[i]);
                for (int i = lo - 1; i >= 0; i--) place(i, false);
            }
            // Keep coordinates bounded even after thousands of window slides.
            int start = top[0];
            for (int i = 1; i < size; i++) start = Math.min(start, top[i]);
            for (int i = 0; i < size; i++) top[i] -= start;
        }

        private void updateLine(int i, int y) {
            if (lane[i] < 0) Arrays.fill(lines, y);
            else lines[lane[i]] = y;
        }

        private void place(int i, boolean forward) {
            boolean media = entries.get(i).isMedia();
            int best = 0;
            for (int col = 1; col < columns; col++) {
                boolean closer = forward == media ? lines[col] < lines[best] : lines[col] > lines[best];
                // Prepending visits IDs in reverse order. Fill equal-height lanes right to
                // left so a horizontal run still reads in increasing adapter order.
                if (closer || (!forward && media && lines[col] == lines[best])) best = col;
            }
            lane[i] = media ? (byte)best : -1;
            top[i] = forward ? lines[best] : lines[best] - gap - height[i];
            updateLine(i, forward ? top[i] + height[i] + gap : top[i]);
        }

        // Prefix maxima and suffix minima allow binary search even when a neighbouring
        // portrait intersects several short tiles, including above a prepended page.
        private void index() {
            int bottom = 0, start = Integer.MAX_VALUE;
            for (int i = 0; i < size; i++) {
                maxBottom[i] = bottom = Math.max(bottom, top[i] + height[i]);
                int j = size - i - 1;
                minTop[j] = start = Math.min(start, top[j]);
            }
        }

        int clamp(int y) { return Math.max(0, Math.min(y, maxBottom[size - 1] - viewport())); }

        int first() { return upperBound(maxBottom, scroll); }
        int end() { return upperBound(minTop, scroll + viewport() - 1); }
        int upperBound(int[] values, int y) {
            int low = 0, high = size;
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (values[mid] <= y) low = mid + 1;
                else high = mid;
            }
            return low;
        }

        void resizeHeader(int i, int measured, int anchor) {
            int change = measured - height[i];
            height[i] = measured;
            for (int n = i + 1; n < size; n++) top[n] += change;
            if (i < anchor) scroll += change;
            index();
        }
    }

    @Override public void onLayoutChildren(RecyclerView.Recycler recycler, RecyclerView.State state) {
        if (state.isPreLayout()) return;
        if (state.getItemCount() == 0) {
            removeAndRecycleAllViews(recycler);
            window = null;
            target = RecyclerView.NO_POSITION;
            requestedEdge = 0;
            scroll = 0;
            return;
        }
        int focus = target;
        int y = offset;
        target = RecyclerView.NO_POSITION;
        boolean headingChange = window != null && window.reviewing != adapter.isGroupReviewActive();
        if (focus < 0 && getChildCount() > 0) {
            View child = getChildAt(0);
            if (headingChange && scroll > 0) {
                for (int i = 0; i < getChildCount(); i++) {
                    View card = getChildAt(i);
                    if (card.getTag() instanceof Long && getPosition(card) >= 0 && intersects(card)) {
                        child = card;
                        break;
                    }
                }
            }
            focus = getPosition(child);
            y = child.getTop() - getPaddingTop();
        }
        if (focus >= state.getItemCount()) focus = RecyclerView.NO_POSITION;
        if (window == null || headingChange || window.entries != adapter.getCurrentList() || window.side != adapter.cellSide())
            window = new Window(adapter, window, focus);
        if (requestedEdge != 0) scroll = requestedEdge < 0 ? 0 : Integer.MAX_VALUE;
        else if (focus >= 0) {
            if (y <= -window.height[focus] || y >= viewport()) y = 0;
            scroll = window.top[focus] - y;
        }
        scroll = window.clamp(scroll);
        detachAndScrapAttachedViews(recycler);
        fill(recycler, requestedEdge < 0 ? 0 : focus);
        requestedEdge = 0;
    }

    @Override public int scrollVerticallyBy(int dy, RecyclerView.Recycler recycler, RecyclerView.State state) {
        if (window == null || window.size != state.getItemCount() || dy == 0) return 0;
        int moved = window.clamp(scroll + dy) - scroll;
        if (moved == 0) return 0;
        int anchor = window.first();
        scroll += moved;
        offsetChildrenVertical(-moved);
        fill(recycler, anchor);
        return moved;
    }

    private void fill(RecyclerView.Recycler recycler, int anchor) {
        // A freshly measured full-width header can shift the visible interval. Only
        // that boundary can require a second pass. No view objects are kept in the plan.
        boolean changed;
        do {
            int first = window.first(), end = window.end();
            for (int i = getChildCount() - 1; i >= 0; i--) {
                int p = getPosition(getChildAt(i));
                if (p < first || p >= end || !onScreen(p)) removeAndRecycleViewAt(i, recycler);
            }
            changed = false;
            int slot = 0;
            for (int i = first; i < end; i++) {
                // A long illustration can straddle multiple already off-screen neighbours.
                if (!onScreen(i)) continue;
                View existing = getChildAt(slot);
                if (existing != null && getPosition(existing) == i) {
                    slot++;
                    continue;
                }
                View child = recycler.getViewForPosition(i);
                addView(child, slot++);
                int column = window.lane[i];
                int width = getWidth() - getPaddingLeft() - getPaddingRight();
                int step = width + gap;
                int left = getPaddingLeft() + (column < 0 ? 0 : column * step / columns);
                int right = getPaddingLeft() + (column < 0 ? width : (column + 1) * step / columns - gap);
                measureChildWithMargins(child, width - (right - left), 0);
                int measured = getDecoratedMeasuredHeight(child);
                if (column < 0 && window.height[i] != measured) {
                    window.resizeHeader(i, measured, anchor);
                    changed = true;
                }
                int top = getPaddingTop() + window.top[i] - scroll;
                layoutDecoratedWithMargins(child, left, top, right, top + window.height[i]);
            }
            if (changed) {
                scroll = window.clamp(requestedEdge > 0 ? Integer.MAX_VALUE : scroll);
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    child.offsetTopAndBottom(getPaddingTop() + window.top[getPosition(child)] - scroll - child.getTop());
                }
            }
        } while (changed);
    }

    @Override public int computeVerticalScrollOffset(RecyclerView.State state) { return scroll; }
    @Override public int computeVerticalScrollExtent(RecyclerView.State state) { return viewport(); }
    @Override public int computeVerticalScrollRange(RecyclerView.State state) {
        return window == null ? 0 : window.maxBottom[window.size - 1];
    }
    private boolean onScreen(int i) {
        return window.top[i] < scroll + viewport() && window.top[i] + window.height[i] > scroll;
    }

    boolean intersects(View child) {
        return child.getBottom() > getPaddingTop() && child.getTop() < getHeight() - getPaddingBottom()
                && child.getRight() > getPaddingLeft() && child.getLeft() < getWidth() - getPaddingRight();
    }

    // fill() inserts visible children by increasing index. Disappearing animation views
    // are hidden from LayoutManager. Only a pending list replacement needs a full scan.
    int edge(boolean first, boolean mediaOnly) {
        boolean ordered = window != null && window.entries == adapter.getCurrentList();
        int found = RecyclerView.NO_POSITION;
        int count = getChildCount();
        for (int i = 0; i < count; i++) {
            View child = getChildAt(first ? i : count - 1 - i);
            if (child == null || !intersects(child)) continue;
            if (mediaOnly && !(child.getTag() instanceof Long)) continue;
            int pos = getPosition(child);
            if (pos < 0) continue;
            if (ordered) return pos;
            if (found < 0 || (first ? pos < found : pos > found)) found = pos;
        }
        return found;
    }

    int nearest(float x, float y) {
        int best = RecyclerView.NO_POSITION;
        float column = Float.MAX_VALUE, distance = Float.MAX_VALUE;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child == null || !(child.getTag() instanceof Long) || !intersects(child)) continue;
            int pos = getPosition(child);
            if (pos < 0) continue;
            float dx = Math.max(0, Math.max(child.getLeft() - x, x - child.getRight()));
            float dy = Math.max(0, Math.max(child.getTop() - y, y - child.getBottom()));
            if (dx < column || (dx == column && dy < distance)) {
                column = dx;
                distance = dy;
                best = pos;
            }
        }
        return best;
    }
}
