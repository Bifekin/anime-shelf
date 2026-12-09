package com.animeshelf.app;

import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Long-press range selection / deselection and continuous drag-select controller for RecyclerView,
 * sharing the 72dp edge auto-scroll formula and RangeSelection<K> semantics across folder, album,
 * and tag browsers.
 */
final class RecyclerSelectionDrag<K> implements RecyclerView.OnItemTouchListener {
    static final int EDGE_ZONE_DP = AbsListViewSelectionDrag.EDGE_ZONE_DP;
    static final float MIN_SPEED_DP_PER_SEC = AbsListViewSelectionDrag.MIN_SPEED_DP_PER_SEC;
    static final float MAX_SPEED_DP_PER_SEC = AbsListViewSelectionDrag.MAX_SPEED_DP_PER_SEC;
    private static final float DEFAULT_FRAME_DT = 1f / 60f;
    private static final float MIN_FRAME_DT = 1f / 240f;
    private static final float MAX_FRAME_DT = 0.05f;

    interface Host<K> {
        int itemCount();
        K itemKeyAt(int position);
        boolean isSelectionMode();
        Set<K> selectedKeys();
        void enterSelectionMode();
        void onSelectionUpdated();
        void exitSelectionMode();
    }

    final RecyclerView recyclerView;
    final Host<K> host;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private RangeSelection<K> range;
    private Map<K, Integer> keyToRangeIndex;
    K anchorKey;
    private K lastKey;
    boolean active;
    float x;
    float y;
    private boolean scrollScheduled;
    private long lastFrameNanos;
    private float scrollRemainderPx;

    RecyclerSelectionDrag(RecyclerView recyclerView, Host<K> host) {
        this.recyclerView = recyclerView;
        this.host = host;
        recyclerView.addOnItemTouchListener(this);
        recyclerView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { finishDrag(); }
        });
    }

    boolean isActive() {
        return active;
    }

    K anchorKey() {
        return anchorKey;
    }

    void tapped(K key) {
        if (active) finishDrag();
        anchorKey = key;
    }

    void resetAnchor() {
        if (active) finishDrag();
        anchorKey = null;
    }

    void begin(int position) {
        int count = host.itemCount();
        if (position < 0 || position >= count) return;
        if (active) {
            if (lastKey != null) anchorKey = lastKey;
            finishDrag();
        }
        K key = host.itemKeyAt(position);
        if (key == null) return;

        List<K> visibleKeys = new ArrayList<>(count);
        Map<K, Integer> indexMap = new HashMap<>(count * 2 + 2);
        for (int i = 0; i < count; i++) {
            K k = host.itemKeyAt(i);
            if (k != null && !indexMap.containsKey(k)) {
                indexMap.put(k, visibleKeys.size());
                visibleKeys.add(k);
            }
        }
        Integer targetIdx = indexMap.get(key);
        if (targetIdx == null) return;

        boolean select = !host.selectedKeys().contains(key);
        Integer anchorIdx = (host.isSelectionMode() && !host.selectedKeys().isEmpty() && anchorKey != null)
                ? indexMap.get(anchorKey)
                : null;
        int start = anchorIdx != null ? anchorIdx : targetIdx;

        range = new RangeSelection<>(visibleKeys, host.selectedKeys(), start, select);
        keyToRangeIndex = indexMap;
        if (!host.isSelectionMode()) {
            host.enterSelectionMode();
        }
        active = true;
        lastKey = null;
        stopAutoScroll();
        if (recyclerView.getParent() != null) {
            recyclerView.getParent().requestDisallowInterceptTouchEvent(true);
        }
        Haptics.perform(recyclerView, HapticFeedbackConstants.LONG_PRESS);
        move(position);
    }

    @Override
    public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent ev) {
        x = ev.getX();
        y = ev.getY();
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (active) {
                if (lastKey != null) anchorKey = lastKey;
                finishDrag();
            }
            return false;
        }
        if (!active) return false;
        handleActiveMotion(ev);
        return true;
    }

    @Override
    public void onTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent ev) {
        x = ev.getX();
        y = ev.getY();
        if (!active) return;
        handleActiveMotion(ev);
    }

    @Override
    public void onRequestDisallowInterceptTouchEvent(boolean disallowIntercept) {
        if (disallowIntercept && active) {
            if (lastKey != null) anchorKey = lastKey;
            finishDrag();
        }
    }

    private void handleActiveMotion(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_MOVE) {
            move(positionAt(x, y));
            updateAutoScrollState();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (lastKey != null) anchorKey = lastKey;
            finishDrag();
            if (host.selectedKeys().isEmpty()) {
                anchorKey = null;
                host.exitSelectionMode();
            }
        }
    }

    void finishDrag() {
        if (active && recyclerView.getParent() != null) {
            recyclerView.getParent().requestDisallowInterceptTouchEvent(false);
        }
        if (active) {
            recyclerView.setPressed(false);
        }
        active = false;
        range = null;
        keyToRangeIndex = null;
        stopAutoScroll();
    }

    private void stopAutoScroll() {
        scrollScheduled = false;
        lastFrameNanos = 0L;
        scrollRemainderPx = 0f;
        recyclerView.removeCallbacks(scrollRunnable);
        handler.removeCallbacks(scrollRunnable);
    }

    int edgeZonePx() {
        int height = recyclerView.getHeight();
        int edge = Ui.dp(recyclerView.getContext(), EDGE_ZONE_DP);
        if (height <= 0) return edge;
        return Math.min(edge, Math.max(1, height / 4));
    }

    static float autoScrollVelocityDpPerSec(float touchY, int heightPx, int edgePx) {
        return SelectionDrag.autoScrollVelocityDpPerSec(
                touchY, heightPx, edgePx, MIN_SPEED_DP_PER_SEC, MAX_SPEED_DP_PER_SEC);
    }

    int positionAt(float touchX, float touchY) {
        int count = host.itemCount();
        if (count <= 0) return -1;
        int width = recyclerView.getWidth();
        int height = recyclerView.getHeight();
        if (width <= 0 || height <= 0) return -1;

        float clampedX = Math.max(0f, Math.min(width - 1f, touchX));
        float clampedY = Math.max(0f, Math.min(height - 1f, touchY));
        View child = recyclerView.findChildViewUnder(clampedX, clampedY);
        int pos = child != null ? recyclerView.getChildAdapterPosition(child) : RecyclerView.NO_POSITION;

        if (pos == RecyclerView.NO_POSITION) {
            int edge = edgeZonePx();
            if (touchY < edge) {
                pos = firstVisiblePosition();
            } else if (touchY > height - edge) {
                pos = lastVisiblePosition();
            } else if (recyclerView.getChildCount() > 0) {
                int bestPos = RecyclerView.NO_POSITION;
                long bestDistSq = Long.MAX_VALUE;
                for (int i = 0, n = recyclerView.getChildCount(); i < n; i++) {
                    View c = recyclerView.getChildAt(i);
                    if (c == null) continue;
                    int p = recyclerView.getChildAdapterPosition(c);
                    if (p == RecyclerView.NO_POSITION) continue;
                    long dx = (long) clampedX - (c.getLeft() + c.getRight()) / 2L;
                    long dy = (long) clampedY - (c.getTop() + c.getBottom()) / 2L;
                    long distSq = dx * dx + dy * dy;
                    if (distSq < bestDistSq) {
                        bestDistSq = distSq;
                        bestPos = p;
                    }
                }
                pos = bestPos;
            }
        }
        return (pos >= 0 && pos < count) ? pos : -1;
    }

    private int firstVisiblePosition() {
        RecyclerView.LayoutManager lm = recyclerView.getLayoutManager();
        if (lm instanceof LinearLayoutManager llm) {
            int first = llm.findFirstVisibleItemPosition();
            if (first != RecyclerView.NO_POSITION) return first;
        }
        int min = Integer.MAX_VALUE;
        for (int i = 0, n = recyclerView.getChildCount(); i < n; i++) {
            int p = recyclerView.getChildAdapterPosition(recyclerView.getChildAt(i));
            if (p != RecyclerView.NO_POSITION && p < min) min = p;
        }
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    private int lastVisiblePosition() {
        RecyclerView.LayoutManager lm = recyclerView.getLayoutManager();
        if (lm instanceof LinearLayoutManager llm) {
            int last = llm.findLastVisibleItemPosition();
            if (last != RecyclerView.NO_POSITION) return last;
        }
        int max = -1;
        for (int i = 0, n = recyclerView.getChildCount(); i < n; i++) {
            int p = recyclerView.getChildAdapterPosition(recyclerView.getChildAt(i));
            if (p > max) max = p;
        }
        return max >= 0 ? max : Math.max(0, host.itemCount() - 1);
    }

    void move(int position) {
        int count = host.itemCount();
        if (position < 0 || position >= count || range == null || keyToRangeIndex == null) return;
        K key = host.itemKeyAt(position);
        if (key == null || Objects.equals(key, lastKey)) return;
        Integer idx = keyToRangeIndex.get(key);
        if (idx == null) return;
        lastKey = key;

        Set<K> next = range.at(idx);
        Set<K> current = host.selectedKeys();
        if (!next.equals(current)) {
            current.clear();
            current.addAll(next);
            host.onSelectionUpdated();
        }
    }

    private void updateAutoScrollState() {
        if (!active) {
            stopAutoScroll();
            return;
        }
        float velocity = autoScrollVelocityDpPerSec(y, recyclerView.getHeight(), edgeZonePx());
        if (velocity == 0f) {
            stopAutoScroll();
        } else if (!scrollScheduled) {
            scrollScheduled = true;
            lastFrameNanos = 0L;
            recyclerView.postOnAnimation(scrollRunnable);
        }
    }

    int stepAutoScroll(float dtSec) {
        if (!active) return 0;
        float velocityDp = autoScrollVelocityDpPerSec(y, recyclerView.getHeight(), edgeZonePx());
        if (velocityDp == 0f) {
            scrollRemainderPx = 0f;
            return 0;
        }
        float density = recyclerView.getResources().getDisplayMetrics().density;
        float deltaPx = velocityDp * density * dtSec + scrollRemainderPx;
        int stepPx = (int) deltaPx;
        scrollRemainderPx = deltaPx - stepPx;
        if (stepPx == 0) return 0;

        int dir = stepPx > 0 ? 1 : -1;
        if (recyclerView.canScrollVertically(dir)) {
            recyclerView.scrollBy(0, stepPx);
            move(positionAt(x, y));
            return stepPx;
        }
        scrollRemainderPx = 0f;
        int boundary = dir > 0 ? lastVisiblePosition() : firstVisiblePosition();
        move(boundary);
        return 0;
    }

    final Runnable scrollRunnable = new Runnable() {
        @Override
        public void run() {
            scrollScheduled = false;
            if (!active) {
                lastFrameNanos = 0L;
                scrollRemainderPx = 0f;
                return;
            }
            float velocityDp = autoScrollVelocityDpPerSec(y, recyclerView.getHeight(), edgeZonePx());
            if (velocityDp == 0f) {
                lastFrameNanos = 0L;
                scrollRemainderPx = 0f;
                return;
            }
            long now = System.nanoTime();
            float dtSec;
            if (lastFrameNanos == 0L || now <= lastFrameNanos) {
                dtSec = DEFAULT_FRAME_DT;
            } else {
                dtSec = Math.max(MIN_FRAME_DT, Math.min(MAX_FRAME_DT, (now - lastFrameNanos) / 1_000_000_000f));
            }
            lastFrameNanos = now;
            stepAutoScroll(dtSec);
            if (active && autoScrollVelocityDpPerSec(y, recyclerView.getHeight(), edgeZonePx()) != 0f) {
                scrollScheduled = true;
                recyclerView.postOnAnimation(this);
            } else {
                lastFrameNanos = 0L;
                scrollRemainderPx = 0f;
            }
        }
    };
}
