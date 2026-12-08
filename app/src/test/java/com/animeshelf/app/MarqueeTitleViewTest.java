package com.animeshelf.app;

import android.app.Activity;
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
    public void longTitleHolds1800msThenScrollsWith56dpGapAndPauses1200msOnLoop() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            MarqueeTitleView view = attachAndLayout(activity, 140,
                    "超长标题用于精确验证走马灯驻留时间间距与循环停顿效果");

            assertTrue(view.isOverflowing());
            assertEquals(Ui.dp(activity, 56), view.gapPx(), 0.5f);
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

            // Step until second copy enters the 140px viewport and verify exact 56dp gap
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
            assertTrue("Second copy should appear separated by textWidth + 56dp", verifiedDualCopy);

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
