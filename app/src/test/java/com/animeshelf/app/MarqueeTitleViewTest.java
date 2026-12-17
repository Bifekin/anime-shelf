package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Looper;
import android.provider.Settings;
import android.view.ViewGroup;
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

    @Test
    public void shortTitleStaysIdleWithoutCallbacks() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            MarqueeTitleView view = attachAndLayout(activity, 240, "壁纸");

            assertFalse(view.isOverflowing());
            assertEquals(MarqueeTitleView.State.IDLE, view.state());
            assertEquals(0f, view.offsetPx(), 0.001f);
            assertFalse(view.hasPendingCallbacks());
            assertEquals(0f, view.getLeftFadingEdgeStrength(), 0.001f);
            assertEquals(0f, view.getRightFadingEdgeStrength(), 0.001f);
        }
    }

    @Test
    public void longTitleHolds1800msThenScrollsWithScaledGapAndPauses1200msOnLoop() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            MarqueeTitleView view = attachAndLayout(activity, 140,
                    "超长标题用于精确验证走马灯驻留时间间距与循环停顿效果");

            assertTrue(view.isOverflowing());
            assertEquals(4 * view.getTextSize(), view.gapPx(), 0.5f);
            assertEquals(MarqueeTitleView.State.HOLD_INITIAL, view.state());
            assertEquals(0f, view.offsetPx(), 0.001f);
            assertEquals(0f, view.getLeftFadingEdgeStrength(), 0.001f);
            assertEquals(1f, view.getRightFadingEdgeStrength(), 0.001f);

            // Before 1800ms: remains stationary at offset 0
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1700, TimeUnit.MILLISECONDS);
            assertEquals(MarqueeTitleView.State.HOLD_INITIAL, view.state());
            assertEquals(0f, view.offsetPx(), 0.001f);

            // After 1800ms: transitions to SCROLLING, then Choreographer frame advances offset
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS);
            assertEquals(MarqueeTitleView.State.SCROLLING, view.state());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS);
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

            // Continue stepping until full cycle completes -> HOLD_LOOP with offset reset to 0
            int loopSteps = 0;
            while (view.state() == MarqueeTitleView.State.SCROLLING && loopSteps < 400) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS);
                loopSteps++;
            }
            assertEquals(MarqueeTitleView.State.HOLD_LOOP, view.state());
            assertEquals(0f, view.offsetPx(), 0.001f);

            // Before 1200ms loop pause finishes: stays paused
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1100, TimeUnit.MILLISECONDS);
            assertEquals(MarqueeTitleView.State.HOLD_LOOP, view.state());
            assertEquals(0f, view.offsetPx(), 0.001f);

            // After 1200ms: resumes scrolling
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS);
            assertEquals(MarqueeTitleView.State.SCROLLING, view.state());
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
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1850, TimeUnit.MILLISECONDS);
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
            title.performClick();
            assertTrue(clicked[0]);
            parent.setVisibility(ViewGroup.GONE);
            assertFalse(title.hasPendingCallbacks());
            parent.setVisibility(ViewGroup.VISIBLE);
            assertEquals(MarqueeTitleView.State.HOLD_INITIAL, title.state());
        }
    }

    @Test
    public void sharedToolbarGapScalesWithFontAndStopsWhenTextFits() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity a = host.get();
            String name = "角色参考图与不同服装_illustration_20261217_version_2.webp";
            android.widget.LinearLayout bar = Ui.toolbar(a, name, null, null);
            a.setContentView(bar);
            MarqueeTitleView title = (MarqueeTitleView) bar.getChildAt(1);
            for (int size : new int[]{12, 18, 28}) {
                title.setTextSize(size);
                GalleryInteractionTest.layout(bar, 280, 56);
                assertTrue(title.isMarqueeActive());
                assertTrue(title.gapPx() >= Math.max(56, title.getTextSize() * 4));
                assertEquals(name, title.getText().toString());
            }
            title.setText("相册");
            GalleryInteractionTest.layout(bar, 280, 56);
            assertFalse(title.hasPendingCallbacks());
            assertEquals(0f, title.offsetPx(), 0.01f);
        }
    }

    @Test
    public void resetRestartsInitialHoldAndDetachClearsCallbacks() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            MarqueeTitleView view = attachAndLayout(activity, 140,
                    "非常长的图片文件名_2026_12_08_illustration_final_highres.png");

            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1850, TimeUnit.MILLISECONDS);
            assertEquals(MarqueeTitleView.State.SCROLLING, view.state());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS);
            assertTrue(view.offsetPx() > 0f);

            // Reset immediately returns to offset 0 and restarts 1.8s initial hold
            MarqueeTitleUi.reset(view);
            assertEquals(MarqueeTitleView.State.HOLD_INITIAL, view.state());
            assertEquals(0f, view.offsetPx(), 0.001f);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1700, TimeUnit.MILLISECONDS);
            assertEquals(MarqueeTitleView.State.HOLD_INITIAL, view.state());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS);
            assertEquals(MarqueeTitleView.State.SCROLLING, view.state());

            // Detaching clears all pending callbacks and returns to IDLE
            ((ViewGroup) view.getParent()).removeView(view);
            assertEquals(MarqueeTitleView.State.IDLE, view.state());
            assertEquals(0f, view.offsetPx(), 0.001f);
            assertFalse(view.hasPendingCallbacks());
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
                assertEquals(MarqueeTitleView.State.IDLE, view.state());
                assertEquals(0f, view.offsetPx(), 0.001f);
                assertFalse(view.hasPendingCallbacks());
            } finally {
                Settings.Global.putFloat(activity.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            }
        }
    }
}
