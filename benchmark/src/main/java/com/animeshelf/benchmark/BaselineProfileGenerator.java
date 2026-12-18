package com.animeshelf.benchmark;

import androidx.benchmark.macro.junit4.BaselineProfileRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import kotlin.Unit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Generates an on-device ART Baseline Profile covering cold launch, bottom-nav tab switches,
 * and high-velocity gallery scrolling.
 */
@RunWith(AndroidJUnit4.class)
public class BaselineProfileGenerator {
    private static final String TARGET_PACKAGE = "com.animeshelf.app.benchmark";

    @Rule
    public final BaselineProfileRule baselineProfileRule = new BaselineProfileRule();

    @Test
    public void generateBaselineProfile() {
        baselineProfileRule.collect(
                TARGET_PACKAGE,
                3,
                1,
                null,
                true,
                scope -> {
                    scope.pressHome();
                    StartupAndScrollBenchmark.startGallery(scope);

                    String[] tabs = {"navTabAll", "navTabFolders", "navTabAlbums", "navTabTags"};
                    for (String tabId : tabs) {
                        UiObject2 tab = scope.getDevice().wait(Until.findObject(By.res(TARGET_PACKAGE, tabId).enabled(true)), 5_000L);
                        if (tab != null) {
                            tab.click();
                            scope.getDevice().waitForIdle();
                        }
                    }

                    UiObject2 allTab = scope.getDevice().findObject(By.res(TARGET_PACKAGE, "navTabAll"));
                    if (allTab != null) allTab.click();
                    UiObject2 content = scope.getDevice().wait(Until.findObject(By.res(TARGET_PACKAGE, "content")), 2_000L);
                    if (content != null) {
                        StartupAndScrollBenchmark.swipeViewport(scope.getDevice(), content.getVisibleBounds(), true);
                        scope.getDevice().waitForIdle();
                        StartupAndScrollBenchmark.swipeViewport(scope.getDevice(), content.getVisibleBounds(), false);
                        scope.getDevice().waitForIdle();
                    }
                    return Unit.INSTANCE;
                }
        );
    }
}
