package com.animeshelf.benchmark;

import androidx.benchmark.macro.junit4.BaselineProfileRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import kotlin.Unit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

/**
 * Captures a seeded, isolated gallery, including search and viewer work. The checked-in
 * human-readable rules must always use pre-shrink app names, never the benchmark APK's aliases.
 */
@RunWith(AndroidJUnit4.class)
public class BaselineProfileGenerator {
    private static final String TARGET_PACKAGE = "com.animeshelf.app.benchmark";

    @Rule
    public final BaselineProfileRule baselineProfileRule = new BaselineProfileRule();

    @Test
    public void generateStartupProfile() {
        // Only this journey contributes to primary-dex startup ordering.
        baselineProfileRule.collect(
                TARGET_PACKAGE, 4, 2, null, true,
                scope -> {
                    scope.pressHome();
                    StartupAndScrollBenchmark.startGallery(scope,true);
                    require(scope.getDevice(),"mediaTile");
                    return Unit.INSTANCE;
                });
    }

    @Test
    public void generateBaselineProfile() {
        baselineProfileRule.collect(
                TARGET_PACKAGE,
                5,
                2,
                null,
                false,
                scope -> {
                    scope.pressHome();
                    StartupAndScrollBenchmark.startGallery(scope);

                    exercise(scope.getDevice());
                    return Unit.INSTANCE;
                }
        );
    }

    private static final long TIMEOUT = 15_000L;

    private static UiObject2 require(UiDevice device, String id) {
        var item=device.wait(Until.findObject(By.res(TARGET_PACKAGE,id)),TIMEOUT);
        assertNotNull("Missing " + id + ". Seed the synthetic benchmark package first.",item);
        return item;
    }

    private static void exercise(UiDevice device) {
        for (String tab:new String[]{"navTabAll","navTabFolders","navTabAlbums","navTabTags","navTabAll"}) {
            var action=device.wait(Until.findObject(By.res(TARGET_PACKAGE,tab).enabled(true)),TIMEOUT);
            assertNotNull("Tab missing: "+tab,action);
            action.click();
            if ("navTabAll".equals(tab)) require(device,"mediaTile");
            device.waitForIdle();
        }
        var bounds=require(device,"content").getVisibleBounds();
        StartupAndScrollBenchmark.swipeViewport(device,bounds,true);
        device.waitForIdle();
        StartupAndScrollBenchmark.swipeViewport(device,bounds,false);
        device.waitForIdle();

        require(device,"btnSearch").longClick();
        var input=device.wait(Until.findObject(By.clazz("android.widget.EditText").pkg(TARGET_PACKAGE)),TIMEOUT);
        assertNotNull("Missing global search",input);
        input.click();
        input.clear();
        // Exercise Android key events including the '-' and '.' in the actual filename.
        try {
            device.executeShellCommand("input text pic-1000.jpg");
        } catch (java.io.IOException failure) {
            throw new AssertionError("Unable to type the seeded file name",failure);
        }
        assertTrue("Search field did not receive the full name",
                device.wait(Until.hasObject(By.clazz("android.widget.EditText").pkg(TARGET_PACKAGE)
                        .text("pic-1000.jpg")),TIMEOUT));
        var match=device.wait(Until.findObject(By.res(TARGET_PACKAGE,"mediaTile").descContains("pic-1000.jpg")),TIMEOUT);
        assertNotNull("Expected the seeded file in global search",match);
        match.click();
        require(device,"btnBack").click();
        assertTrue("Viewer did not return to results",
                device.wait(Until.hasObject(By.res(TARGET_PACKAGE,"mediaTile").descContains("pic-1000.jpg")),TIMEOUT));
    }
}
