package com.animeshelf.benchmark;

import androidx.benchmark.macro.CompilationMode;
import androidx.benchmark.macro.FrameTimingMetric;
import androidx.benchmark.macro.StartupMode;
import androidx.benchmark.macro.StartupTimingMetric;
import androidx.benchmark.macro.junit4.MacrobenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.Direction;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import java.util.Collections;
import kotlin.Unit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Commercial Macrobenchmark suite measuring:
 * 1) Cold startup latency (target < 350ms on mid-range & flagship devices with Baseline Profile)
 * 2) 120Hz RecyclerView gallery scroll frame timing (target < 1% jank / P95 frame < 8.3ms)
 */
@RunWith(AndroidJUnit4.class)
public class StartupAndScrollBenchmark {
    private static final String TARGET_PACKAGE = "com.animeshelf.app";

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

    @Test
    public void galleryScrollFrameTiming() {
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
                    UiObject2 allTab = scope.getDevice().wait(Until.findObject(By.res(TARGET_PACKAGE, "navTabAll")), 3_000L);
                    if (allTab != null) allTab.click();
                    UiObject2 content = scope.getDevice().wait(Until.findObject(By.res(TARGET_PACKAGE, "content")), 3_000L);
                    if (content != null) {
                        content.setGestureMargin(scope.getDevice().getDisplayWidth() / 8);
                        content.fling(Direction.DOWN);
                        scope.getDevice().waitForIdle();
                        content.fling(Direction.UP);
                        scope.getDevice().waitForIdle();
                    }
                    return Unit.INSTANCE;
                }
        );
    }
}
