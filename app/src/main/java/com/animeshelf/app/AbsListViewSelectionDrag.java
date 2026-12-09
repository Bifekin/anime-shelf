package com.animeshelf.app;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.ListView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Long-press range selection / deselection and continuous drag-select controller for any AbsListView
 * (ListView, SafeFastScrollListView, GridView), mirroring gallery SelectionDrag semantics with
 * 72dp edge auto-scroll and generic RangeSelection<K>.
 */
final class AbsListViewSelectionDrag<K> {
    static final int EDGE_ZONE_DP = 72;
    static final float MIN_SPEED_DP_PER_SEC = 160f;
    static final float MAX_SPEED_DP_PER_SEC = 1400f;
    private static final float DEFAULT_FRAME_DT = 1f / 60f;
    private static final float MIN_FRAME_DT = 1f / 240f;
    private static final float MAX_FRAME_DT = 0.05f;

    interface TouchHost {
        void setDragTouchHandler(SafeFastScrollListView.DragTouchHandler handler);
    }

    interface Host<K> {
        int itemCount();
        K itemKeyAt(int position);
        boolean isSelectionMode();
        Set<K> selectedKeys();
        void enterSelectionMode();
        void onSelectionUpdated();
        void exitSelectionMode();
    }

    final AbsListView list;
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

    @SuppressLint("ClickableViewAccessibility")
    AbsListViewSelectionDrag(AbsListView listView, Host<K> host) {
        this.list = listView;
        this.host = host;
        if (listView instanceof SafeFastScrollListView safe) {
            safe.setDragTouchHandler(this::onTouch);
        } else if (listView instanceof TouchHost touchHost) {
            touchHost.setDragTouchHandler(this::onTouch);
        } else {
            listView.setOnTouchListener((v, ev) -> onTouch(ev));
        }
        listView.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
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
        if (list.getParent() != null) {
            list.getParent().requestDisallowInterceptTouchEvent(true);
        }
        Haptics.perform(list, HapticFeedbackConstants.LONG_PRESS);
        move(position);
    }

    boolean onTouch(MotionEvent event) {
        x = event.getX();
        y = event.getY();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (active) {
                if (lastKey != null) anchorKey = lastKey;
                finishDrag();
            }
            return false;
        }
        if (!active) return false;
        if (action == MotionEvent.ACTION_MOVE) {
            move(positionAt(x, y));
            updateAutoScrollState();
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (lastKey != null) anchorKey = lastKey;
            finishDrag();
            if (host.selectedKeys().isEmpty()) {
                anchorKey = null;
                host.exitSelectionMode();
            }
            return true;
        }
        return true;
    }

    void finishDrag() {
        if (active && list.getParent() != null) {
            list.getParent().requestDisallowInterceptTouchEvent(false);
        }
        if (active) {
            list.setPressed(false);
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
        list.removeCallbacks(scrollRunnable);
        handler.removeCallbacks(scrollRunnable);
    }

    int edgeZonePx() {
        int height = list.getHeight();
        int edge = Ui.dp(list.getContext(), EDGE_ZONE_DP);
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
        int width = list.getWidth();
        int height = list.getHeight();
        if (width <= 0 || height <= 0) return -1;

        int clampedX = (int) Math.max(0, Math.min(width - 1, touchX));
        int clampedY = (int) Math.max(0, Math.min(height - 1, touchY));
        int pos = list.pointToPosition(clampedX, clampedY);

        if (pos == AdapterView.INVALID_POSITION && list instanceof ListView lv) {
            int divider = Math.max(1, lv.getDividerHeight());
            pos = list.pointToPosition(clampedX, Math.max(0, clampedY - divider - 1));
        }
        if (pos == AdapterView.INVALID_POSITION) {
            int edge = edgeZonePx();
            if (touchY < edge) {
                pos = list.getFirstVisiblePosition();
            } else if (touchY > height - edge) {
                pos = list.getLastVisiblePosition();
            } else if (list.getChildCount() > 0) {
                int first = list.getFirstVisiblePosition();
                int bestPos = first;
                long bestDistSq = Long.MAX_VALUE;
                for (int i = 0, n = list.getChildCount(); i < n; i++) {
                    View child = list.getChildAt(i);
                    if (child == null) continue;
                    long dx = clampedX - (child.getLeft() + child.getRight()) / 2L;
                    long dy = clampedY - (child.getTop() + child.getBottom()) / 2L;
                    long distSq = dx * dx + dy * dy;
                    if (distSq < bestDistSq) {
                        bestDistSq = distSq;
                        bestPos = first + i;
                    }
                }
                pos = bestPos;
            }
        }
        return (pos >= 0 && pos < count) ? pos : -1;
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
        float velocity = autoScrollVelocityDpPerSec(y, list.getHeight(), edgeZonePx());
        if (velocity == 0f) {
            stopAutoScroll();
        } else if (!scrollScheduled) {
            scrollScheduled = true;
            lastFrameNanos = 0L;
            list.postOnAnimation(scrollRunnable);
        }
    }

    int stepAutoScroll(float dtSec) {
        if (!active) return 0;
        float velocityDp = autoScrollVelocityDpPerSec(y, list.getHeight(), edgeZonePx());
        if (velocityDp == 0f) {
            scrollRemainderPx = 0f;
            return 0;
        }
        float density = list.getResources().getDisplayMetrics().density;
        float deltaPx = velocityDp * density * dtSec + scrollRemainderPx;
        int stepPx = (int) deltaPx;
        scrollRemainderPx = deltaPx - stepPx;
        if (stepPx == 0) return 0;

        int dir = stepPx > 0 ? 1 : -1;
        if (list.canScrollVertically(dir)) {
            list.scrollListBy(stepPx);
            move(positionAt(x, y));
            return stepPx;
        }
        scrollRemainderPx = 0f;
        int boundary = dir > 0 ? list.getLastVisiblePosition() : list.getFirstVisiblePosition();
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
            float velocityDp = autoScrollVelocityDpPerSec(y, list.getHeight(), edgeZonePx());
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
            if (active && autoScrollVelocityDpPerSec(y, list.getHeight(), edgeZonePx()) != 0f) {
                scrollScheduled = true;
                list.postOnAnimation(this);
            } else {
                lastFrameNanos = 0L;
                scrollRemainderPx = 0f;
            }
        }
    };
}
