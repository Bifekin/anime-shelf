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
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Macrobenchmark suite measuring cold startup and real 10k-library gallery scroll frame timing.
 *
 * <p>Prerequisites for repeatable P95 frame duration &amp; jank baselines:
 * <ol>
 *   <li>Seed a repeatable 10,000-image test library on the target device:
 *       {@code python scripts/seed_benchmark_library.py --count 10000}</li>
 *   <li>Run: {@code ./gradlew :benchmark:connectedBenchmarkAndroidTest}</li>
 * </ol>
 *
 * <p>Every scroll benchmark fails fast if the All tab ({@code navTabAll}), content container
 * ({@code content}), or visible media tiles ({@code mediaTile}) are missing, and asserts that
 * the first visible media item identifier strictly changes after every scroll gesture.
 */
@RunWith(AndroidJUnit4.class)
public class StartupAndScrollBenchmark {
    private static final String TARGET_PACKAGE = "com.animeshelf.app.benchmark";
    private static final long UI_TIMEOUT_MS = 5_000L;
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
                    scope.startActivityAndWait();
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
                    scope.startActivityAndWait();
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
                    scope.startActivityAndWait();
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
                    scope.startActivityAndWait();
                    UiObject2 content = openAllGalleryAndRequireContent(scope);
                    UiDevice device = scope.getDevice();
                    String currentId = requireFirstVisibleMediaId(device, "setup before pre-scroll");
                    for (int step = 1; step <= CONTINUOUS_FLING_STEPS; step++) {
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

    private static UiObject2 openAllGalleryAndRequireContent(MacrobenchmarkScope scope) {
        UiDevice device = scope.getDevice();
        UiObject2 allTab = device.wait(Until.findObject(By.res(TARGET_PACKAGE, "navTabAll")), UI_TIMEOUT_MS);
        assertNotNull(
                "Missing All tab (com.animeshelf.app.benchmark:id/navTabAll). Verify app launched past permission/lock prompts.",
                allTab
        );
        allTab.click();
        device.waitForIdle();
        UiObject2 content = requireContentContainer(device);
        UiObject2 anyTile = device.wait(Until.findObject(By.res(TARGET_PACKAGE, "mediaTile")), UI_TIMEOUT_MS);
        assertNotNull(
                "No visible media tiles (com.animeshelf.app.benchmark:id/mediaTile) in All gallery. "
                        + "Seed the 10k benchmark library first (scripts/seed_benchmark_library.py).",
                anyTile
        );
        return content;
    }

    private static UiObject2 requireContentContainer(UiDevice device) {
        UiObject2 content = device.wait(Until.findObject(By.res(TARGET_PACKAGE, "content")), UI_TIMEOUT_MS);
        assertNotNull("Missing gallery content container (com.animeshelf.app.benchmark:id/content).", content);
        content.setGestureMargin(Math.max(24, device.getDisplayWidth() / 8));
        return content;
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
        content.fling(direction);
        device.waitForIdle();
        String afterId = requireFirstVisibleMediaId(device, stepLabel);
        assertNotEquals(
                stepLabel + " did not change the first visible media item (remained '" + previousId
                        + "'). Ensure the 10k benchmark library is seeded and the grid is scrollable.",
                previousId,
                afterId
        );
        return afterId;
    }
}
