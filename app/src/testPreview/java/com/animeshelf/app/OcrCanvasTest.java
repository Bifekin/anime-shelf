package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static android.view.MotionEvent.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
public class OcrCanvasTest {
    private final Bitmap preview = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888);
    private OcrCanvas canvas;
    private final long start = SystemClock.uptimeMillis();
    private int changes;

    @Before public void setUp() {
        canvas = new OcrCanvas(RuntimeEnvironment.getApplication());
        canvas.layout(0, 0, 400, 400);
        canvas.show(preview, 4000, 2000, true);
        canvas.onChange(() -> changes++);
    }

    private void send(int action, float... points) {
        int count = points.length / 2;
        PointerProperties[] props = new PointerProperties[count];
        PointerCoords[] coords = new PointerCoords[count];
        for (int i = 0; i < count; i++) {
            props[i] = new PointerProperties();
            props[i].id = i;
            props[i].toolType = TOOL_TYPE_FINGER;
            coords[i] = new PointerCoords();
            coords[i].x = points[i * 2];
            coords[i].y = points[i * 2 + 1];
        }
        MotionEvent event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, count,
                props, coords, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { assertTrue(canvas.onTouchEvent(event)); } finally { event.recycle(); }
    }

    private void drag(float left, float top, float right, float bottom) {
        send(ACTION_DOWN, left, top);
        send(ACTION_MOVE, right, bottom);
        assertNull(canvas.selection());
        send(ACTION_UP, right, bottom);
    }

    private void expect(float left, float top, float right, float bottom) {
        RectF region = canvas.selection();
        assertNotNull(region);
        assertEquals(left, region.left, .0001f);
        assertEquals(top, region.top, .0001f);
        assertEquals(right, region.right, .0001f);
        assertEquals(bottom, region.bottom, .0001f);
    }

    @Test public void rejectsBarsAndTinyAreasButRetainsSmallOriginalSignatures() {
        drag(50, 40, 290, 200);
        assertNull(canvas.selection());
        drag(200, 220, 200.25f, 220.25f);
        assertNull(canvas.selection());
        drag(399, 298, 396, 296);
        expect(.99f, .98f, .9975f, .99f);
        assertEquals(4, changes);
        canvas.selection().setEmpty();
        expect(.99f, .98f, .9975f, .99f);
    }

    @Test public void reverseDragClipsAtImageEdgesAndCornerCanBeReadjusted() {
        drag(300, 250, -10, 40);
        expect(0, 0, .75f, .75f);
        drag(301, 251, 350, 290);
        expect(0, 0, .875f, .95f);
        canvas.layout(0, 0, 320, 480);
        expect(0, 0, .875f, .95f);
        canvas.reset();
        assertNull(canvas.selection());
    }

    @Test public void pinchAndTrailingFingerNeverReplaceSelectionAndCoordinatesFollowZoom() {
        drag(80, 130, 160, 170);
        send(ACTION_DOWN, 150, 200);
        send(ACTION_POINTER_DOWN | (1 << ACTION_POINTER_INDEX_SHIFT), 150, 200, 250, 200);
        send(ACTION_MOVE, 100, 200, 300, 200);
        send(ACTION_POINTER_UP | (1 << ACTION_POINTER_INDEX_SHIFT), 100, 200, 300, 200);
        send(ACTION_MOVE, 350, 250);
        send(ACTION_UP, 350, 250);
        expect(.2f, .15f, .4f, .35f);
        drag(200, 200, 360, 300);
        expect(.5f, .5f, .7f, .75f);
    }

    @Test public void mouseWheelZoomKeepsThePointUnderTheCursor() {
        PointerProperties pointer = new PointerProperties();
        pointer.id = 0;
        pointer.toolType = TOOL_TYPE_MOUSE;
        PointerCoords at = new PointerCoords();
        at.x = 100;
        at.y = 200;
        at.setAxisValue(AXIS_VSCROLL, 1);
        MotionEvent event = MotionEvent.obtain(start, start, ACTION_SCROLL, 1,
                new PointerProperties[]{pointer}, new PointerCoords[]{at}, 0, 0, 1, 1, 0,
                0, InputDevice.SOURCE_MOUSE, 0);
        try { assertTrue(canvas.onGenericMotionEvent(event)); } finally { event.recycle(); }
        drag(100, 200, 225, 262.5f);
        expect(.25f, .5f, .5f, .75f);
    }

    @Test public void interruptedDragRestoresPreviousBoxAndClearDoesNotOwnBitmap() {
        drag(100, 150, 300, 250);
        send(ACTION_DOWN, 125, 160);
        send(ACTION_MOVE, 245, 229);
        canvas.draw(new Canvas(Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)));
        send(ACTION_CANCEL, 245, 229);
        expect(.25f, .25f, .75f, .75f);
        canvas.clear();
        assertFalse(preview.isRecycled());
        assertNull(canvas.selection());
        assertFalse(canvas.performClick());
        assertFalse(canvas.isSaveEnabled());
    }

    @Test public void keyboardAdjustmentsAndResultHighlightsStaySeparate() {
        assertTrue(canvas.performClick());
        RectF original = canvas.selection();
        assertTrue(canvas.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT,
                new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)));
        assertEquals(original.left + 8f / 4000, canvas.selection().left, .0001f);
        canvas.show(preview, 4000, 2000, false);
        canvas.highlight(new RectF(.9f, .9f, 1.05f, 1.05f));
        canvas.draw(new Canvas(Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)));
        drag(350, 222, 120, 160);
        assertNull(canvas.selection());
        canvas.show(preview, 4000, 2000, true);
        assertNull(canvas.selection());
    }
}
