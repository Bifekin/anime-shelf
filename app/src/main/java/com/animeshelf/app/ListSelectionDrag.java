package com.animeshelf.app;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ListView;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Long-press range selection / deselection and continuous drag-select controller for ListView,
 * mirroring gallery SelectionDrag semantics with 72dp edge auto-scroll and RangeSelection<Long>.
 */
final class ListSelectionDrag {
    static final int EDGE_ZONE_DP = 72;
    static final float MIN_SPEED_DP_PER_SEC = 160f;
    static final float MAX_SPEED_DP_PER_SEC = 1400f;
    private static final float DEFAULT_FRAME_DT = 1f / 60f;
    private static final float MIN_FRAME_DT = 1f / 240f;
    private static final float MAX_FRAME_DT = 0.05f;

    interface Host {
        int itemCount();
        long itemIdAt(int position);
        boolean isSelectionMode();
        Set<Long> selectedIds();
        void enterSelectionMode();
        void onSelectionUpdated();
        void exitSelectionMode();
    }

    final ListView list;
    final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private RangeSelection<Long> range;
    long anchorId = -1L;
    private long lastId = -1L;
    boolean active;
    float x;
    float y;
    private boolean scrollScheduled;
    private long lastFrameNanos;
    private float scrollRemainderPx;

    @SuppressLint("ClickableViewAccessibility")
    ListSelectionDrag(ListView listView, Host host) {
        this.list = listView;
        this.host = host;
        if (listView instanceof SafeFastScrollListView safe) {
            safe.setDragTouchHandler(this::onTouch);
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

    long anchorId() {
        return anchorId;
    }

    void tapped(long id) {
        if (active) finishDrag();
        anchorId = id;
    }

    void resetAnchor() {
        if (active) finishDrag();
        anchorId = -1L;
    }

    void begin(int position) {
        int count = host.itemCount();
        if (position < 0 || position >= count) return;
        if (active) {
            if (lastId > 0) anchorId = lastId;
            finishDrag();
        }
        long id = host.itemIdAt(position);
        List<Long> visibleIds = collectVisibleIds(count);
        boolean select = !host.selectedIds().contains(id);
        int start = (host.isSelectionMode() && !host.selectedIds().isEmpty() && anchorId > 0)
                ? visibleIds.indexOf(anchorId)
                : -1;
        if (start < 0) start = position;

        range = new RangeSelection<>(visibleIds, host.selectedIds(), start, select);
        if (!host.isSelectionMode()) {
            host.enterSelectionMode();
        }
        active = true;
        lastId = -1L;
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
                if (lastId > 0) anchorId = lastId;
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
            if (lastId > 0) anchorId = lastId;
            finishDrag();
            if (host.selectedIds().isEmpty()) {
                anchorId = -1L;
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
        stopAutoScroll();
    }

    private void stopAutoScroll() {
        scrollScheduled = false;
        lastFrameNanos = 0L;
        scrollRemainderPx = 0f;
        list.removeCallbacks(scrollRunnable);
        handler.removeCallbacks(scrollRunnable);
    }

    private List<Long> collectVisibleIds(int count) {
        List<Long> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ids.add(host.itemIdAt(i));
        }
        return ids;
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

        if (pos == AdapterView.INVALID_POSITION) {
            int divider = Math.max(1, list.getDividerHeight());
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
                int bestDist = Integer.MAX_VALUE;
                for (int i = 0, n = list.getChildCount(); i < n; i++) {
                    View child = list.getChildAt(i);
                    if (child == null) continue;
                    int mid = (child.getTop() + child.getBottom()) / 2;
                    int dist = Math.abs(clampedY - mid);
                    if (dist < bestDist) {
                        bestDist = dist;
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
        if (position < 0 || position >= count || range == null) return;
        long id = host.itemIdAt(position);
        if (id == lastId && lastId > 0) return;
        lastId = id;

        Set<Long> next = range.at(position);
        Set<Long> current = host.selectedIds();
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
