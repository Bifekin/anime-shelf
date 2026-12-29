package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowChoreographer;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MarqueeTitleViewTest {

    @After
    public void tearDownChoreographer() {
        ShadowChoreographer.setPaused(false);
    }

    private static final class RecordingCanvas extends Canvas {
        final List<Float> drawnX = new ArrayList<>();

        @Override
        public void drawText(CharSequence text, int start, int end, float x, float y, Paint paint) {
            drawnX.add(x);
        }
    }

    private MarqueeTitleView attachAndLayout(Activity activity, int widthPx, String text) {
        FrameLayout container = new FrameLayout(activity);
        activity.setContentView(container);
        MarqueeTitleView view = new MarqueeTitleView(activity);
        view.setTextSize(18);
        view.setText(text);
        container.addView(view, new FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT));
        GalleryInteractionTest.layout(container, widthPx, 56);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        return view;
    }

    private static float ellipsisX(MarqueeTitleView view) {
        assertEquals(TextUtils.TruncateAt.END, view.getEllipsize());
        assertTrue(view.getLayout().getEllipsisCount(0) > 0);
        return view.getCompoundPaddingLeft() - view.getScrollX() +
                view.getLayout().getPrimaryHorizontal(view.getLayout().getEllipsisStart(0))
                + view.getPaint().measureText("…") / 2;
    }

    private static void touch(MarqueeTitleView view, int action, float x) {
        assertTrue(GalleryInteractionTest.touch(view, action, x, view.getHeight() / 2f, SystemClock.uptimeMillis()));
    }

    private static void tap(MarqueeTitleView view, float x) {
        touch(view, MotionEvent.ACTION_DOWN, x);
        touch(view, MotionEvent.ACTION_UP, x);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static void assertStatic(MarqueeTitleView view) {
        assertEquals(MarqueeTitleView.State.IDLE, view.state());
        assertEquals(0f, view.offsetPx(), 0.001f);
        assertFalse(view.hasPendingCallbacks());
        assertEquals(0f, view.getLeftFadingEdgeStrength(), 0.001f);
        assertEquals(0f, view.getRightFadingEdgeStrength(), 0.001f);
    }

    @Test
    public void shortTitleStaysIdleWithoutCallbacks() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            MarqueeTitleView view = attachAndLayout(activity, 240, "壁纸");

            assertFalse(view.isOverflowing());
            assertFalse(view.isClickable());
            view.performClick();
            assertStatic(view);
        }
    }

    @Test
    public void ellipsisTapStartsOnePassThenRestoresTheSameStaticFrame() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            MarqueeTitleView view = attachAndLayout(activity, 140,
                    "超长标题用于精确验证走马灯仅在点击后显示一次并回到开头");

            assertTrue(view.isOverflowing());
            assertEquals(4 * view.getTextSize(), view.gapPx(), 0.5f);
            assertStatic(view);
            float end = ellipsisX(view);
            Bitmap before = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
            view.draw(new Canvas(before));
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(8, TimeUnit.SECONDS);
            assertStatic(view);
            tap(view, 9);
            assertStatic(view);
            tap(view, end);
            assertEquals(MarqueeTitleView.State.SCROLLING, view.state());
            assertEquals(1f, view.getRightFadingEdgeStrength(), 0.001f);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(80, TimeUnit.MILLISECONDS);
            assertTrue(view.offsetPx() > 0f);
            assertEquals(1f, view.getLeftFadingEdgeStrength(), 0.001f);

            // Wait until both copies are visible and measure the actual separation.
            int steps = 0;
            boolean verifiedDualCopy = false;
            while (view.state() == MarqueeTitleView.State.SCROLLING && steps < 400) {
                RecordingCanvas canvas = new RecordingCanvas();
                view.onDraw(canvas);
                if (canvas.drawnX.size() == 2) {
                    float gapBetweenStarts = canvas.drawnX.get(1) - canvas.drawnX.get(0);
                    assertEquals(view.textWidth() + view.gapPx(), gapBetweenStarts, 0.05f);
                    verifiedDualCopy = true;
                    break;
                }
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS);
                steps++;
            }
            assertTrue("The next copy must follow the blank gap", verifiedDualCopy);

            float position = view.offsetPx();
            tap(view, end);
            assertTrue("A second tap must not restart playback", view.offsetPx() >= position);
            int loopSteps = 0;
            while (view.state() == MarqueeTitleView.State.SCROLLING && loopSteps < 400) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS);
                loopSteps++;
            }
            assertStatic(view);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(8, TimeUnit.SECONDS);
            assertStatic(view);
            Bitmap after = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
            view.draw(new Canvas(after));
            assertTrue(before.sameAs(after));
            tap(view, end);
            assertTrue(view.isMarqueeActive());
        }
    }

    private static int inkColumns(Bitmap frame, int first, int end) {
        int count = 0;
        for (int x = first; x < end; x++) {
            for (int y = 0; y < frame.getHeight(); y++) {
                if ((frame.getPixel(x, y) >>> 24) > 0) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    @Test
    public void tagGroupKeepsBlankPixelsBetweenCopiesAndPinsThePickerArrow() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            FrameLayout parent = new FrameLayout(a);
            a.setContentView(parent);
            boolean[] clicked = {false};
            TagGroupTitle title = new TagGroupTitle(a);
            title.setOnClickListener(v -> clicked[0] = true);
            String label = "# 角色设定集 · 春日部_キャラクター vol.2026_END";
            title.setText(label);
            parent.addView(title, new FrameLayout.LayoutParams(232, 48));
            GalleryInteractionTest.layout(parent, 232, 48);
            ShadowChoreographer.setPaused(true);
            assertStatic(title);
            tap(title, ellipsisX(title));
            assertFalse(clicked[0]);
            assertEquals(MarqueeTitleView.State.SCROLLING, title.state());
            // Move the seam to the middle of the visible title. Check the pixels, not just the origins.
            title.advanceScroll(Math.round((title.textWidth() - title.offsetPx() - 60) * 25));
            int tail = Math.round(title.textWidth() - title.offsetPx());
            int next = Math.round(tail + title.gapPx());
            int arrow = title.getWidth() - title.getPaddingRight() - Ui.dp(a, 14);
            Bitmap frame = Bitmap.createBitmap(title.getWidth(), title.getHeight(), Bitmap.Config.ARGB_8888);
            title.onDraw(new Canvas(frame));
            assertTrue(inkColumns(frame, 0, tail) > 0);
            assertEquals(0, inkColumns(frame, tail + 1, next - 1));
            assertTrue(inkColumns(frame, next, arrow - 4) > 0);
            assertTrue(inkColumns(frame, arrow, title.getWidth()) > 0);
            assertEquals(label, title.getText().toString());
            tap(title, arrow + 7);
            assertTrue(clicked[0]);
            clicked[0] = false;
            tap(title, 12);
            assertTrue(clicked[0]);
            clicked[0] = false;
            title.performClick();
            assertTrue(clicked[0]);
            parent.setVisibility(ViewGroup.GONE);
            assertFalse(title.hasPendingCallbacks());
            parent.setVisibility(ViewGroup.VISIBLE);
            assertStatic(title);
        }
    }

    @Test
    public void sharedToolbarGapScalesWithFontAndStopsWhenTextFits() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            String name = "角色参考图与不同服装_illustration_20261217_version_2.webp";
            android.widget.LinearLayout bar = Ui.toolbar(a, name, null, null);
            FrameLayout parent = new FrameLayout(a);
            a.setContentView(parent);
            parent.addView(bar, new FrameLayout.LayoutParams(280, 56));
            ShadowChoreographer.setPaused(true);
            MarqueeTitleView title = (MarqueeTitleView) bar.getChildAt(1);
            for (int size : new int[]{12, 18, 28}) {
                title.setTextSize(size);
                GalleryInteractionTest.layout(parent, 360, 56);
                // Let the paused window deliver its traversal before the next touch.
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS);
                assertEquals(280, bar.getWidth());
                assertStatic(title);
                tap(title, ellipsisX(title));
                assertTrue(title.isMarqueeActive());
                assertTrue(title.gapPx() >= Math.max(56, title.getTextSize() * 4));
                assertEquals(name, title.getText().toString());
            }
            title.setText("相册");
            GalleryInteractionTest.layout(parent, 360, 56);
            assertFalse(title.hasPendingCallbacks());
            assertEquals(0f, title.offsetPx(), 0.01f);
        }
    }

    @Test
    public void resetFocusLossTitleChangeAndDetachDoNotAutomaticallyResume() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            MarqueeTitleView view = attachAndLayout(activity, 140,
                    "非常长的图片文件名_2026_12_08_illustration_final_highres.png");

            tap(view, ellipsisX(view));
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(80, TimeUnit.MILLISECONDS);
            assertTrue(view.offsetPx() > 0f);
            MarqueeTitleUi.enable(view);
            view.setText(view.getText().toString());
            assertTrue(view.isMarqueeActive());
            MarqueeTitleUi.reset(view);
            assertStatic(view);
            assertTrue(view.performClick()); // keyboard or accessibility
            assertTrue(view.isMarqueeActive());
            view.onWindowFocusChanged(false);
            view.onWindowFocusChanged(true);
            assertStatic(view);
            tap(view, ellipsisX(view));
            assertTrue(view.isMarqueeActive());
            view.setText("另一张图片的文件名_第二个很长的文件名.jpg");
            GalleryInteractionTest.layout((ViewGroup) view.getParent(), 140, 56);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS);
            assertStatic(view);
            tap(view, ellipsisX(view));
            assertTrue(view.isMarqueeActive());

            // Detaching clears all pending callbacks and returns to IDLE
            ((ViewGroup) view.getParent()).removeView(view);
            assertEquals(MarqueeTitleView.State.IDLE, view.state());
            assertEquals(0f, view.offsetPx(), 0.001f);
            assertFalse(view.hasPendingCallbacks());
        }
    }

    @Test
    public void cancelledTouchesLongPressAndSelectionKeepTheirOriginalMeaning() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            MarqueeTitleView view = attachAndLayout(host.get(), 120, "这是长标题，点击末尾省略号可以显示一次");
            float x = ellipsisX(view);
            touch(view, MotionEvent.ACTION_DOWN, x);
            touch(view, MotionEvent.ACTION_CANCEL, x);
            assertStatic(view);
            touch(view, MotionEvent.ACTION_DOWN, x);
            touch(view, MotionEvent.ACTION_UP, 4);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertStatic(view);

            int[] actions = {0};
            view.setOnLongClickListener(v -> { actions[0]++; return true; });
            touch(view, MotionEvent.ACTION_DOWN, x);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            touch(view, MotionEvent.ACTION_UP, x);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, actions[0]);
            assertStatic(view);

            view.setOnClickListener(v -> actions[0]++);
            tap(view, x);
            assertTrue(view.isMarqueeActive());
            MarqueeTitleUi.disable(view);
            tap(view, x);
            assertEquals(2, actions[0]);
            assertStatic(view);
            MarqueeTitleUi.enable(view);
            assertStatic(view);
        }
    }

    @Test
    public void accessibilityCanPlayOnceWithoutReplacingExistingMenuClick() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            MarqueeTitleView view = attachAndLayout(host.get(), 120, "较长的分组名称，点击查看标签组列表");
            assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
            assertTrue(view.isMarqueeActive());
            view.resetMarquee();
            int[] menus = {0};
            view.setOnClickListener(v -> menus[0]++);
            AccessibilityNodeInfo info = view.createAccessibilityNodeInfo();
            assertTrue(info.getActionList().stream().anyMatch(action -> action.getId() == R.id.playTitleOnce
                    && "滚动查看完整标题".contentEquals(action.getLabel())));
            assertTrue(view.performAccessibilityAction(R.id.playTitleOnce, null));
            assertTrue(view.isMarqueeActive());
            assertEquals(0, menus[0]);
            assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
            assertEquals(1, menus[0]);
            MarqueeTitleUi.disable(view);
            assertFalse(view.createAccessibilityNodeInfo().getActionList().stream()
                    .anyMatch(action -> action.getId() == R.id.playTitleOnce));
            assertFalse(view.performAccessibilityAction(R.id.playTitleOnce, null));
            assertStatic(view);
        }
    }

    @Test
    public void changingMediaBeforeReleaseCannotPlayTheNextNameOrInvokeItsAction() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            MarqueeTitleView view = attachAndLayout(host.get(), 120, "插画集分组_全身立绘_第一张.png");
            int[] actions = {0};
            view.setOnClickListener(v -> actions[0]++);
            float x = ellipsisX(view);
            touch(view, MotionEvent.ACTION_DOWN, x);
            view.setText("插画集分组_全身立绘_第二张.png");
            touch(view, MotionEvent.ACTION_UP, x);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS);
            assertStatic(view);
            assertEquals(0, actions[0]);

            touch(view, MotionEvent.ACTION_DOWN, ellipsisX(view));
            MarqueeTitleUi.disable(view);
            view.setText("1 / 2 ▾");
            touch(view, MotionEvent.ACTION_UP, x);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS);
            assertStatic(view);
            assertEquals(0, actions[0]);
            tap(view, 12);
            assertEquals(1, actions[0]);
        }
    }

    @Test
    public void resizingStopsThePassAndNarrowingDoesNotScheduleAnother() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            MarqueeTitleView view = attachAndLayout(host.get(), 110, "这是长标题，点按显示完整文件名.jpg");
            tap(view, ellipsisX(view));
            assertTrue(view.isMarqueeActive());
            ViewGroup frame = (ViewGroup) view.getParent();
            for (int width : new int[]{180, 600, 110}) {
                view.setLayoutParams(new FrameLayout.LayoutParams(width, 48));
                GalleryInteractionTest.layout(frame, 360, 56);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS);
                assertEquals(width, view.getWidth());
                assertStatic(view);
            }
            tap(view, ellipsisX(view));
            assertTrue(view.isMarqueeActive());
        }
    }

    @Test
    public void systemAnimatorScaleZeroFallsBackToStaticIdle() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            Settings.Global.putFloat(activity.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
            try {
                MarqueeTitleView view = attachAndLayout(activity, 140,
                        "关闭系统动画时长标题应保持静态省略不启动走马灯回调");
                assertTrue(view.isOverflowing());
                tap(view, ellipsisX(view));
                assertStatic(view);
            } finally {
                Settings.Global.putFloat(activity.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            }
        }
    }
}
