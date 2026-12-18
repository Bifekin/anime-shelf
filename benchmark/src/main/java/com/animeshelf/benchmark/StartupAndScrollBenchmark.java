package com.animeshelf.benchmark;

import android.graphics.Rect;
import androidx.benchmark.macro.CompilationMode;
import androidx.benchmark.macro.FrameTimingMetric;
import androidx.benchmark.macro.MacrobenchmarkScope;
import androidx.benchmark.macro.StartupMode;
import androidx.benchmark.macro.StartupTimingMetric;
import androidx.benchmark.macro.junit4.MacrobenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.Direction;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import java.util.Collections;
import java.util.List;
import kotlin.Unit;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Cold/warm startup and gallery frame timing on the isolated synthetic benchmark app.
 *
 * <p>Prerequisites for repeatable P95 frame duration &amp; jank baselines:
 * <ol>
 *   <li>Run the benchmark-only SyntheticLibrary instrumentation for the chosen scale.</li>
 *   <li>Run: {@code ./gradlew :benchmark:connectedBenchmarkAndroidTest}</li>
 * </ol>
 *
 * <p>Every scroll benchmark fails fast if the All tab ({@code navTabAll}), content container
 * ({@code content}), or visible media tiles ({@code mediaTile}) are missing, and asserts that
 * the first visible media item identifier changes after each paced gesture or uninterrupted burst.
 */
@RunWith(AndroidJUnit4.class)
public class StartupAndScrollBenchmark {
    private static final String TARGET_PACKAGE = "com.animeshelf.app.benchmark";
    private static final long UI_TIMEOUT_MS = 15_000L;
    private final java.util.ArrayList<Long> tapToTileMs = new java.util.ArrayList<>();

    @After public void reportEntryWait() {
        if (tapToTileMs.isEmpty()) return;
        android.os.Bundle stats = new android.os.Bundle();
        stats.putString("stream", "tapToObservedTileMs=" + tapToTileMs + "\n");
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendStatus(2, stats);
    }
    private static final int CONTINUOUS_FLING_STEPS = 4;

    @Rule
    public final MacrobenchmarkRule benchmarkRule = new MacrobenchmarkRule();

    @Test
    public void coldStartupWithBaselineProfile() {
        benchmarkRule.measureRepeated(
                TARGET_PACKAGE,
                Collections.singletonList(new StartupTimingMetric()),
                CompilationMode.DEFAULT,
                StartupMode.COLD,
                5,
                scope -> {
                    scope.pressHome();
                    return Unit.INSTANCE;
                },
                scope -> {
                    startGallery(scope);
                    return Unit.INSTANCE;
                }
        );
    }

    /**
     * Measures initial entry into the All-media gallery (P95 frame time &amp; overrun/jank).
     */
    @Test
    public void allGalleryInitialEntryFrameTiming() {
        benchmarkRule.measureRepeated(
                TARGET_PACKAGE,
                Collections.singletonList(new FrameTimingMetric()),
                CompilationMode.DEFAULT,
                StartupMode.WARM,
                5,
                scope -> {
                    scope.pressHome();
                    startGallery(scope);
                    return Unit.INSTANCE;
                },
                scope -> {
                    openAllGalleryAndRequireContent(scope);
                    String firstId = requireFirstVisibleMediaId(scope.getDevice(), "initial All gallery entry");
                    assertFalse("First visible media ID must be non-empty", firstId.trim().isEmpty());
                    return Unit.INSTANCE;
                }
        );
    }

    /**
     * Measures continuous fast downward flings through the gallery, asserting that every fling
     * advances the first visible media item ID.
     */
    @Test
    public void galleryContinuousFastScrollDownFrameTiming() {
        benchmarkRule.measureRepeated(
                TARGET_PACKAGE,
                Collections.singletonList(new FrameTimingMetric()),
                CompilationMode.DEFAULT,
                StartupMode.WARM,
                5,
                scope -> {
                    scope.pressHome();
                    startGallery(scope);
                    openAllGalleryAndRequireContent(scope);
                    requireFirstVisibleMediaId(scope.getDevice(), "setup before downward scroll");
                    return Unit.INSTANCE;
                },
                scope -> {
                    UiDevice device = scope.getDevice();
                    UiObject2 content = requireContentContainer(device);
                    String currentId = requireFirstVisibleMediaId(device, "before downward fling #1");
                    for (int step = 1; step <= CONTINUOUS_FLING_STEPS; step++) {
                        currentId = flingAndAssertMoved(
                                device,
                                content,
                                Direction.DOWN,
                                currentId,
                                "downward fling #" + step
                        );
                    }
                    return Unit.INSTANCE;
                }
        );
    }

    /**
     * Measures reverse upward flings back toward the top from a scrolled-down position, asserting
     * that every upward fling changes the first visible media item ID.
     */
    @Test
    public void galleryReverseScrollUpFrameTiming() {
        benchmarkRule.measureRepeated(
                TARGET_PACKAGE,
                Collections.singletonList(new FrameTimingMetric()),
                CompilationMode.DEFAULT,
                StartupMode.WARM,
                5,
                scope -> {
                    scope.pressHome();
                    startGallery(scope);
                    UiObject2 content = openAllGalleryAndRequireContent(scope);
                    UiDevice device = scope.getDevice();
                    String currentId = requireFirstVisibleMediaId(device, "setup before pre-scroll");
                    // Leave enough room for variable fling inertia before a four-gesture reversal.
                    for (int step = 1; step <= CONTINUOUS_FLING_STEPS + 2; step++) {
                        currentId = flingAndAssertMoved(
                                device,
                                content,
                                Direction.DOWN,
                                currentId,
                                "setup pre-scroll downward fling #" + step
                        );
                    }
                    return Unit.INSTANCE;
                },
                scope -> {
                    UiDevice device = scope.getDevice();
                    UiObject2 content = requireContentContainer(device);
                    String currentId = requireFirstVisibleMediaId(device, "before reverse upward fling #1");
                    for (int step = 1; step <= CONTINUOUS_FLING_STEPS; step++) {
                        currentId = flingAndAssertMoved(
                                device,
                                content,
                                Direction.UP,
                                currentId,
                                "reverse upward fling #" + step
                        );
                    }
                    return Unit.INSTANCE;
                }
        );
    }

    private UiObject2 openAllGalleryAndRequireContent(MacrobenchmarkScope scope) {
        UiDevice device = scope.getDevice();
        UiObject2 allTab = device.wait(Until.findObject(By.res(TARGET_PACKAGE, "navTabAll").enabled(true)), UI_TIMEOUT_MS);
        assertNotNull(
                "Missing All tab (com.animeshelf.app.benchmark:id/navTabAll). Verify app launched past permission/lock prompts.",
                allTab
        );
        long start = android.os.SystemClock.elapsedRealtime();
        allTab.click();
        UiObject2 anyTile = device.wait(Until.findObject(By.res(TARGET_PACKAGE, "mediaTile")), UI_TIMEOUT_MS);
        long observed = android.os.SystemClock.elapsedRealtime() - start;
        assertNotNull(
                "No visible media tiles (com.animeshelf.app.benchmark:id/mediaTile) in All gallery. "
                        + "Run SyntheticLibrary on the benchmark app first.",
                anyTile
        );
        tapToTileMs.add(observed);
        device.waitForIdle();
        return requireContentContainer(device);
    }

    // Newer system images can omit the launch marker expected by the older gfxinfo parser.
    // Wait for ActivityManager and the actual target UI, without retrying inside a measured run.
    static void startGallery(MacrobenchmarkScope scope) { startGallery(scope,false); }

    private static void startGallery(MacrobenchmarkScope scope,boolean all) {
        if (android.os.Build.VERSION.SDK_INT<36) {
            if (all) scope.startActivityAndWait(new android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                    .setClassName(TARGET_PACKAGE,"com.animeshelf.app.MainActivity").putExtra("section",0));
            else scope.startActivityAndWait();
            return;
        }
        UiDevice device=scope.getDevice();
        try {
            String result=device.executeShellCommand("am start -W -f 0x10008000 -a android.intent.action.MAIN"
                    +" -c android.intent.category.LAUNCHER -n "+TARGET_PACKAGE+"/com.animeshelf.app.MainActivity"
                    +(all?" --ei section 0":""));
            assertTrue("Target failed to start: "+result,result.contains("Status: ok"));
        } catch (java.io.IOException failure) {
            throw new AssertionError("Failed to start benchmark gallery",failure);
        }
        assertTrue("Target gallery never drew navigation",
                device.wait(Until.hasObject(By.res(TARGET_PACKAGE,"navTabAll").enabled(true)),UI_TIMEOUT_MS));
    }

    /** Include asynchronous index work in the trace. Initial-display time alone omits the first grid. */
    @Test public void coldAllGallery() {
        benchmarkRule.measureRepeated(TARGET_PACKAGE,Collections.singletonList(new StartupTimingMetric()),
                CompilationMode.DEFAULT,StartupMode.COLD,5,
                scope->{ scope.pressHome(); return Unit.INSTANCE; },
                scope->{
                    long start=android.os.SystemClock.elapsedRealtime();
                    startGallery(scope,true);
                    UiDevice device=scope.getDevice();
                    assertTrue("Cold All gallery did not publish media",
                            device.wait(Until.hasObject(By.res(TARGET_PACKAGE,"mediaTile")),UI_TIMEOUT_MS));
                    String id=requireFirstVisibleMediaId(device,"cold All gallery");
                    android.os.Bundle stats=new android.os.Bundle();
                    stats.putString("stream","coldToObservedTileMs="+(android.os.SystemClock.elapsedRealtime()-start)
                            +" first="+id+"\n");
                    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendStatus(2,stats);
                    return Unit.INSTANCE;
                });
    }

    @Test public void warmStartup() {
        benchmarkRule.measureRepeated(TARGET_PACKAGE,Collections.singletonList(new StartupTimingMetric()),
                CompilationMode.DEFAULT,StartupMode.WARM,5,
                scope -> { scope.pressHome(); return Unit.INSTANCE; },
                scope -> { startGallery(scope); return Unit.INSTANCE; });
    }

    @Test public void galleryBurstWithoutIdle() {
        burst(new boolean[]{true,true,true,true,true,true,true,true});
    }

    @Test public void galleryRapidReversals() {
        burst(new boolean[]{true,true,false,true,false,true,true,false,true,true});
    }

    /** Synchronous injection finishes on ACTION_UP. Never query accessibility or idle between gestures. */
    private void burst(boolean[] down) {
        Rect viewport=new Rect();
        String[] first={null};
        benchmarkRule.measureRepeated(TARGET_PACKAGE,Collections.singletonList(new FrameTimingMetric()),
                CompilationMode.DEFAULT,StartupMode.WARM,5,
                scope -> {
                    scope.pressHome();
                    startGallery(scope);
                    UiObject2 content=openAllGalleryAndRequireContent(scope);
                    viewport.set(content.getVisibleBounds());
                    first[0]=requireFirstVisibleMediaId(scope.getDevice(),"burst start");
                    return Unit.INSTANCE;
                }, scope -> {
                    UiDevice device=scope.getDevice();
                    for (boolean forward:down) swipeViewport(device,viewport,forward);
                    device.waitForIdle(UI_TIMEOUT_MS);
                    assertNotEquals("Burst did not move any visible media",first[0],requireFirstVisibleMediaId(device,"burst end"));
                    return Unit.INSTANCE;
                });
    }

    private static UiObject2 requireContentContainer(UiDevice device) {
        UiObject2 content = device.wait(Until.findObject(By.res(TARGET_PACKAGE, "content")), UI_TIMEOUT_MS);
        assertNotNull("Missing gallery content container (com.animeshelf.app.benchmark:id/content).", content);
        return content;
    }

    static void swipeViewport(UiDevice device, Rect viewport, boolean forward) {
        // Avoid UiObject2.fling() on a parent that does not itself own the RecyclerView scroll.
        int top = viewport.top + viewport.height() / 4;
        int bottom = viewport.bottom - viewport.height() / 4;
        int x = viewport.centerX();
        assertTrue("Gesture injection failed",
                device.swipe(x, forward ? bottom : top, x, forward ? top : bottom, 16));
    }

    private static String requireFirstVisibleMediaId(UiDevice device, String phase) {
        List<UiObject2> tiles = device.findObjects(By.res(TARGET_PACKAGE, "mediaTile"));
        assertTrue("Expected visible media tiles during " + phase + " but found none.", !tiles.isEmpty());
        UiObject2 first = null;
        Rect firstBounds = null;
        for (UiObject2 tile : tiles) {
            Rect bounds = tile.getVisibleBounds();
            String desc = tile.getContentDescription();
            if (bounds.width() <= 0 || bounds.height() <= 0) continue;
            if (desc == null || desc.trim().isEmpty()) continue;
            if (firstBounds == null
                    || bounds.top < firstBounds.top
                    || (bounds.top == firstBounds.top && bounds.left < firstBounds.left)) {
                first = tile;
                firstBounds = bounds;
            }
        }
        assertNotNull("No media tile with non-empty identifier found during " + phase, first);
        return first.getContentDescription();
    }

    private static String flingAndAssertMoved(
            UiDevice device,
            UiObject2 content,
            Direction direction,
            String previousId,
            String stepLabel) {
        swipeViewport(device, content.getVisibleBounds(), direction == Direction.DOWN);
        device.waitForIdle();
        String afterId = requireFirstVisibleMediaId(device, stepLabel);
        assertNotEquals(
                stepLabel + " did not change the first visible media item (remained '" + previousId
                        + "'). Ensure the benchmark library is seeded and the grid is scrollable.",
                previousId,
                afterId
        );
        return afterId;
    }
}
