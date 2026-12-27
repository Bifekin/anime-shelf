package com.animeshelf.app;

import android.os.*;
import android.view.*;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.*;

public final class SelectionDrag implements MediaRecyclerView.DragSelectHandler {
    /** The same pointer/edge-scroll gesture can target a grid with its own ordered index. */
    interface Positions {
        boolean begin(int position,long previous);
        boolean extend(int position);
        void finish();
    }
    static final int EDGE_ZONE_DP = 96;
    static final float MIN_SPEED_DP_PER_SEC = 180f;
    static final float MAX_SPEED_DP_PER_SEC = 1720f;
    private static final float OVER_EDGE_SCALE = 1.15f;
    private static final float DEFAULT_FRAME_DT = 1f / 60f;
    private static final float MIN_FRAME_DT = 1f / 240f;
    private static final float MAX_FRAME_DT = 0.05f;

    final MediaRecyclerView grid;
    final MediaAdapter adapter;
    final Runnable changed;
    private final Positions positions;
    final Handler handler = new Handler(Looper.getMainLooper());
    RangeSelection<Long> range;
    private PagedGrid.IndexedRange indexedRange;
    long anchor = -1;
    private long lastId = -1;
    boolean active;
    float x, y;
    private boolean scrollScheduled;
    private long lastFrameNanos;
    private float scrollRemainderPx;

    public SelectionDrag(MediaRecyclerView view, MediaAdapter data, Runnable onChange) {
        this(view,data,onChange,null);
    }

    SelectionDrag(MediaRecyclerView view,MediaAdapter data,Runnable onChange,Positions positions) {
        this.positions=positions;
        grid = view;
        adapter = data;
        changed = onChange;
        view.setDragSelectHandler(this);
        grid.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) { finishDrag(); }
        });
    }

    /** Explicitly enabled by browsing pages. Pickers and live search keep their own gestures. */
    public void bindContextMenu(Runnable reload) {
        grid.setOnMediaContextRequest((tile, position) -> {
            PagedGrid pager = pagedGrid();
            if (grid.dragSelectHandler() != this || pager == null || !pager.ready()
                    || pager.adapter != adapter || pager.activity.isFinishing()
                    || pager.activity.isDestroyed()) return;
            long id = adapter.getItem(position).id;
            tapped(position);
            if (!adapter.isSelectionMode() || !adapter.isSelected(id)) {
                adapter.getSelected().clear();
                adapter.getSelected().add(id);
                adapter.setSelectionMode(true);
                changed.run();
            }
            if (!grid.recyclerAdapter().isGroupReviewActive() && !"trash".equals(pager.query.filter))
                SelectionUi.menu(pager.activity, tile, adapter.getSelectedList(), pager.query, reload);
        });
    }

    @Override
    public boolean isActive() {
        return active;
    }

    @Override
    public boolean onTouch(MotionEvent event) {
        return touch(event);
    }

    boolean touch(MotionEvent event) {
        x = event.getX();
        y = event.getY();
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            finishDrag();
            return false;
        }
        if (!active) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            move(position());
            updateAutoScrollState();
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            if (lastId > 0) anchor = lastId;
            finishDrag();
            if (positions==null && adapter.getSelected().isEmpty()) {
                adapter.setSelectionMode(false);
                changed.run();
            }
        }
        return true;
    }

    private void finishDrag() {
        if (active && positions!=null) positions.finish();
        if (active && grid.getParent() != null) grid.getParent().requestDisallowInterceptTouchEvent(false);
        if (active) grid.setPressed(false);
        active = false;
        range = null;
        indexedRange = null;
        stopAutoScroll();
    }

    private void stopAutoScroll() {
        scrollScheduled = false;
        lastFrameNanos = 0L;
        scrollRemainderPx = 0f;
        grid.removeCallbacks(scroll);
        handler.removeCallbacks(scroll);
    }

    private void updateAutoScrollState() {
        if (!active) {
            stopAutoScroll();
            return;
        }
        float velocity = autoScrollVelocityDpPerSec(y, grid.getHeight(), edgeZonePx());
        if (velocity == 0f) {
            stopAutoScroll();
        } else if (!scrollScheduled) {
            scrollScheduled = true;
            lastFrameNanos = 0L;
            grid.postOnAnimation(scroll);
        }
    }

    private PagedGrid pagedGrid() {
        Object host = grid.pagedHost();
        return host instanceof PagedGrid ? (PagedGrid) host : null;
    }

    List<Long> ids() {
        List<Long> ids = new ArrayList<>();
        for (Models.MediaItem m : adapter.getItems()) ids.add(m.id);
        return ids;
    }

    @Override
    public void begin(int position) {
        if (position < 0 || position >= adapter.getCount()) return;
        long id = adapter.getItem(position).id;
        long previous = adapter.isSelectionMode() && (positions!=null||!adapter.getSelected().isEmpty()) ? anchor : -1;
        if(positions!=null){
            if(!positions.begin(position,previous))return;
            startDrag();
            move(position);
            return;
        }
        boolean select = !adapter.isSelected(id);
        PagedGrid pager = pagedGrid();
        indexedRange = pager == null ? null : pager.startRange(id, previous, adapter.getSelected(), select);
        if (indexedRange == null) {
            List<Long> visible = ids();
            int start = visible.indexOf(previous);
            range = new RangeSelection<>(visible, adapter.getSelected(), start < 0 ? position : start, select);
        }
        adapter.setSelectionMode(true);
        startDrag();
        move(position);
    }

    private void startDrag(){
        active = true;
        lastId = -1;
        stopAutoScroll();
        if (grid.getParent() != null) grid.getParent().requestDisallowInterceptTouchEvent(true);
        Haptics.perform(grid, HapticFeedbackConstants.LONG_PRESS);
    }

    public void tapped(int position) {
        if (position >= 0 && position < adapter.getCount()) anchor = adapter.getItem(position).id;
    }

    public void resetAnchor() {
        anchor = -1;
        lastId = -1;
    }

    int edgeZonePx() {
        int height = grid.getHeight();
        if (height <= 0) return Ui.dp(grid.getContext(), EDGE_ZONE_DP);
        return Math.min(Ui.dp(grid.getContext(), EDGE_ZONE_DP), Math.max(1, height / 4));
    }

    static float autoScrollVelocityDpPerSec(float touchY, int heightPx, int edgePx) {
        return autoScrollVelocityDpPerSec(touchY, heightPx, edgePx, MIN_SPEED_DP_PER_SEC, MAX_SPEED_DP_PER_SEC);
    }

    static float autoScrollVelocityDpPerSec(float touchY, int heightPx, int edgePx,
                                            float minSpeedDpPerSec, float maxSpeedDpPerSec) {
        if (heightPx <= 0 || edgePx <= 0) return 0f;
        float depth;
        float sign;
        if (touchY < edgePx) {
            depth = edgePx - touchY;
            sign = -1f;
        } else if (touchY > heightPx - edgePx) {
            depth = touchY - (heightPx - edgePx);
            sign = 1f;
        } else {
            return 0f;
        }
        float normalized = Math.max(0f, Math.min(1f, depth / (edgePx * OVER_EDGE_SCALE)));
        float speed = minSpeedDpPerSec + (maxSpeedDpPerSec - minSpeedDpPerSec) * (normalized * normalized);
        return sign * speed;
    }

    int position() {
        int touchX = (int) Math.max(0, Math.min(grid.getWidth() - 1, x));
        int touchY = (int) Math.max(0, Math.min(grid.getHeight() - 1, y));
        int target = grid.mediaPositionAt(touchX, touchY);
        int edge = edgeZonePx();
        if (target < 0 && grid.isMasonry()) {
            // A full-width heading isn't a range endpoint. In a gutter or at the
            // scroll edge, stay near the finger's column instead of crossing the grid.
            if (y >= edge && y <= grid.getHeight() - edge && grid.findChildViewUnder(touchX, touchY) != null)
                return -1;
            return grid.nearestMediaPosition(touchX, touchY);
        }
        if (target < 0 && y < edge) target = grid.firstMediaPosition();
        else if (target < 0 && y > grid.getHeight() - edge) target = grid.lastMediaPosition();
        return target;
    }

    void move(int position) {
        if (position < 0 || position >= adapter.getCount()) return;
        long id = adapter.getItem(position).id;
        if (id == lastId && lastId > 0) return;
        if(positions!=null){
            if(!positions.extend(position)){ finishDrag();return; }
            lastId=id;
            changed.run();
            return;
        }
        if (indexedRange != null) {
            PagedGrid pager = pagedGrid();
            if (pager == null || !pager.currentRange(indexedRange, lastId)) {
                finishDrag();
                return;
            }
            if (!indexedRange.move(adapter.getSelected(), id)) return;
            lastId = id;
            grid.recyclerAdapter().patchSelection(adapter.getSelected(),indexedRange.changes);
            changed.run();
            return;
        }
        if (range == null) return;
        range.extend(ids());
        lastId = id;
        Set<Long> selected = range.at(position);
        if (!selected.equals(adapter.getSelected())) {
            adapter.getSelected().clear();
            adapter.getSelected().addAll(selected);
            adapter.notifyDataSetChanged();
            changed.run();
        }
    }

    int stepAutoScroll(float dtSec) {
        if (!active) return 0;
        float velocityDp = autoScrollVelocityDpPerSec(y, grid.getHeight(), edgeZonePx());
        if (velocityDp == 0f) {
            scrollRemainderPx = 0f;
            return 0;
        }
        float density = grid.getResources().getDisplayMetrics().density;
        float deltaPx = velocityDp * density * dtSec + scrollRemainderPx;
        int stepPx = (int) deltaPx;
        scrollRemainderPx = deltaPx - stepPx;
        if (stepPx == 0) return 0;
        int dir = stepPx > 0 ? 1 : -1;
        if (grid.canScrollVertically(dir)) {
            grid.scrollBy(0, stepPx);
            move(position());
            return stepPx;
        }
        scrollRemainderPx = 0f;
        move(grid.isMasonry() ? position() : dir > 0 ? grid.lastMediaPosition() : grid.firstMediaPosition());
        return 0;
    }

    final Runnable scroll = new Runnable() {
        public void run() {
            scrollScheduled = false;
            if (!active) {
                lastFrameNanos = 0L;
                scrollRemainderPx = 0f;
                return;
            }
            float velocityDp = autoScrollVelocityDpPerSec(y, grid.getHeight(), edgeZonePx());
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
            if (active && autoScrollVelocityDpPerSec(y, grid.getHeight(), edgeZonePx()) != 0f) {
                scrollScheduled = true;
                grid.postOnAnimation(this);
            } else {
                lastFrameNanos = 0L;
                scrollRemainderPx = 0f;
            }
        }
    };
}
