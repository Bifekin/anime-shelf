package com.animeshelf.app;

import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.GridView;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CustomOrderActivityTest {

    private static final class HardwareRejectingDrawable extends Drawable {
        final AtomicInteger drawCalls;
        final AtomicInteger cloneCalls;
        final boolean hasConstantState;

        HardwareRejectingDrawable(AtomicInteger drawCalls, AtomicInteger cloneCalls, boolean hasConstantState) {
            this.drawCalls = drawCalls;
            this.cloneCalls = cloneCalls;
            this.hasConstantState = hasConstantState;
        }

        @Override
        public void draw(Canvas canvas) {
            drawCalls.incrementAndGet();
            if (!canvas.isHardwareAccelerated()) {
                throw new IllegalStateException("Software rendering doesn't support hardware bitmaps");
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }

        @Override
        public ConstantState getConstantState() {
            if (!hasConstantState) return null;
            return new ConstantState() {
                @NonNull
                @Override
                public Drawable newDrawable() {
                    cloneCalls.incrementAndGet();
                    return new HardwareRejectingDrawable(drawCalls, cloneCalls, true);
                }

                @NonNull
                @Override
                public Drawable newDrawable(Resources res) {
                    return newDrawable();
                }

                @Override
                public int getChangingConfigurations() {
                    return 0;
                }
            };
        }
    }

    private static void touch(GridView grid, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(1, 2, action, x, y, 0);
        try {
            grid.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    @Test
    public void hardwareBitmapDrawableDoesNotCrashWhenDraggingOrderHandle() throws Exception {
        MediaBrowseTest fixture = new MediaBrowseTest();
        fixture.setup();
        try (ActivityController<CustomOrderActivity> host =
                     Robolectric.buildActivity(CustomOrderActivity.class).setup()) {
            CustomOrderActivity activity = host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(activity.getWindow().getDecorView(), 360, 800);

            GridView grid = activity.grid;
            long first = activity.draft.order.get(0);
            long second = activity.draft.order.get(1);
            ViewGroup firstCell = (ViewGroup) grid.getChildAt(0);
            ImageView srcImage = firstCell.findViewById(R.id.image);
            AtomicInteger drawCalls = new AtomicInteger();
            AtomicInteger cloneCalls = new AtomicInteger();
            HardwareRejectingDrawable hardwareDrawable = new HardwareRejectingDrawable(drawCalls, cloneCalls, true);
            srcImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
            srcImage.setImageDrawable(hardwareDrawable);

            View handle = firstCell.findViewById(R.id.orderHandle);
            View next = grid.getChildAt(1);
            float y = firstCell.getTop() + handle.getTop() + handle.getHeight() / 2f;
            float startX = firstCell.getLeft() + handle.getLeft() + handle.getWidth() / 2f;

            touch(grid, MotionEvent.ACTION_DOWN, startX, y);
            assertTrue(activity.dragging);
            assertEquals(0, drawCalls.get());
            assertEquals(1, cloneCalls.get());
            assertNotNull(activity.ghost);
            assertNotSame(hardwareDrawable, activity.ghost.getDrawable());
            assertTrue(activity.ghost.getDrawable() instanceof HardwareRejectingDrawable);
            assertEquals(ImageView.ScaleType.CENTER_CROP, activity.ghost.getScaleType());

            ImageView capturedGhost = activity.ghost;
            Drawable ghostDrawable = capturedGhost.getDrawable();
            // Simulating GridView tile recycling during edge auto-scroll must not disturb ghost drawable
            srcImage.setImageDrawable(null);
            assertSame(ghostDrawable, capturedGhost.getDrawable());

            touch(grid, MotionEvent.ACTION_MOVE, next.getLeft() + next.getWidth() * .65f, y);
            assertEquals(Arrays.asList(second, first), activity.draft.order);

            touch(grid, MotionEvent.ACTION_UP, next.getLeft() + next.getWidth() * .65f, y);
            assertFalse(activity.dragging);
            assertNull(activity.ghost);
            assertTrue(activity.draft.dirty);
            assertEquals(Arrays.asList(second, first), activity.draft.order);

            SettingsLayoutTest.settle();
            assertEquals(0, drawCalls.get());
            assertNull(capturedGhost.getParent());
            assertNull(capturedGhost.getDrawable());
        }
    }

    @Test
    public void cancelDragAndNullConstantStateOrNullDrawableWorkSafely() throws Exception {
        MediaBrowseTest fixture = new MediaBrowseTest();
        fixture.setup();
        try (ActivityController<CustomOrderActivity> host =
                     Robolectric.buildActivity(CustomOrderActivity.class).setup()) {
            CustomOrderActivity activity = host.get();
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(activity.getWindow().getDecorView(), 360, 800);

            GridView grid = activity.grid;
            long first = activity.draft.order.get(0);
            long second = activity.draft.order.get(1);
            ViewGroup firstCell = (ViewGroup) grid.getChildAt(0);
            ImageView srcImage = firstCell.findViewById(R.id.image);
            AtomicInteger drawCalls = new AtomicInteger();
            AtomicInteger cloneCalls = new AtomicInteger();
            HardwareRejectingDrawable iconDrawable = new HardwareRejectingDrawable(drawCalls, cloneCalls, false);
            srcImage.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            srcImage.setImageDrawable(iconDrawable);

            View handle = firstCell.findViewById(R.id.orderHandle);
            View next = grid.getChildAt(1);
            float y = firstCell.getTop() + handle.getTop() + handle.getHeight() / 2f;
            float startX = firstCell.getLeft() + handle.getLeft() + handle.getWidth() / 2f;

            // Drag with null ConstantState drawable and cancel mid-drag
            touch(grid, MotionEvent.ACTION_DOWN, startX, y);
            assertTrue(activity.dragging);
            assertEquals(0, drawCalls.get());
            assertEquals(0, cloneCalls.get());
            assertNotNull(activity.ghost);
            assertSame(iconDrawable, activity.ghost.getDrawable());
            assertEquals(ImageView.ScaleType.CENTER_INSIDE, activity.ghost.getScaleType());

            touch(grid, MotionEvent.ACTION_MOVE, next.getLeft() + next.getWidth() * .65f, y);
            assertEquals(Arrays.asList(second, first), activity.draft.order);

            touch(grid, MotionEvent.ACTION_CANCEL, next.getLeft() + next.getWidth() * .65f, y);
            assertFalse(activity.dragging);
            assertFalse(activity.draft.dirty);
            assertEquals(Arrays.asList(first, second), activity.draft.order);
            SettingsLayoutTest.settle();

            // Drag when tile image drawable is null
            GalleryInteractionTest.layout(activity.getWindow().getDecorView(), 360, 800);
            ViewGroup nullDrawableCell = (ViewGroup) grid.getChildAt(0);
            ImageView nullDrawableImage = nullDrawableCell.findViewById(R.id.image);
            nullDrawableImage.setImageDrawable(null);
            View nullDrawableHandle = nullDrawableCell.findViewById(R.id.orderHandle);
            float nullY = nullDrawableCell.getTop() + nullDrawableHandle.getTop() + nullDrawableHandle.getHeight() / 2f;
            float nullStartX = nullDrawableCell.getLeft() + nullDrawableHandle.getLeft() + nullDrawableHandle.getWidth() / 2f;

            touch(grid, MotionEvent.ACTION_DOWN, nullStartX, nullY);
            assertTrue(activity.dragging);
            assertNotNull(activity.ghost);
            assertNull(activity.ghost.getDrawable());
            touch(grid, MotionEvent.ACTION_UP, nullStartX, nullY);
            assertFalse(activity.dragging);
            SettingsLayoutTest.settle();
            assertEquals(0, drawCalls.get());
        }
    }
}
