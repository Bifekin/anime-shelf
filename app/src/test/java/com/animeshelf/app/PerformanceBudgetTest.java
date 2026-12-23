package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.os.PowerManager;
import android.view.*;
import android.widget.RadioGroup;
import java.time.Duration;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowSystemClock;
import static com.animeshelf.app.PerformanceBudget.Mode.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
public class PerformanceBudgetTest {
    Context app;
    @Before public void start() {
        app=RuntimeEnvironment.getApplication();
        app.getSharedPreferences("display",0).edit().remove("performanceMode").commit();
        // Robolectric resets the emulated clock but may reuse the class loader.
        PerformanceBudget.startProcess();
        PerformanceBudget.bind(app);
    }

    @Test public void aFreshProcessDropsOldPressureButKeepsTheStoredChoice() {
        PerformanceBudget.choose(app,PROCESS);
        PerformanceBudget.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL);
        assertEquals(0,PerformanceBudget.prefetchRows());
        PerformanceBudget.startProcess();
        assertEquals(PROCESS,PerformanceBudget.bind(app));
        assertEquals(2,PerformanceBudget.prefetchRows());
    }

    @Test public void balancedByDefaultAndShortBurstsNeverRestartInference() {
        assertEquals(BALANCED,PerformanceBudget.bind(app));
        assertEquals(2,PerformanceBudget.prepWorkers(2));
        assertEquals(2,PerformanceBudget.prefetchRows());
        PerformanceBudget.interaction();
        assertEquals(1,PerformanceBudget.prepWorkers(2));
        assertEquals(4,PerformanceBudget.inferenceThreads(4));
        assertFalse(PerformanceBudget.allowWarmup());
        ShadowSystemClock.advanceBy(Duration.ofMillis(650));
        assertEquals(2,PerformanceBudget.prepWorkers(2));
        assertTrue(PerformanceBudget.allowWarmup());
        assertEquals(BALANCED,PerformanceBudget.Mode.parse("invalid"));
    }

    @Test public void throughputOnlyReducesSpeculationWhileOneOrMoreJobsAreRunning() {
        PerformanceBudget.choose(app,PROCESS);
        assertEquals(7,PerformanceBudget.previews(7));
        try (var first=PerformanceBudget.batch(app)) {
            try (var second=PerformanceBudget.batch(app)) {
                PerformanceBudget.interaction();
                assertEquals(1,PerformanceBudget.prefetchRows());
                assertEquals(3,PerformanceBudget.previews(7));
                assertEquals(0,PerformanceBudget.yieldMillis(true));
                assertEquals(2,PerformanceBudget.prepWorkers(2));
            }
            assertEquals(1,PerformanceBudget.prefetchRows());
            assertEquals(1,PerformanceBudget.previews(1));
        }
        assertEquals(2,PerformanceBudget.prefetchRows());
        assertEquals(7,PerformanceBudget.previews(7));
        assertEquals(PROCESS,PerformanceBudget.bind(app));
    }

    @Test public void browsePrioritizesFramesAndCanChangeMidBatch() {
        try (var batch=PerformanceBudget.batch(app)) {
            PerformanceBudget.choose(app,BROWSE);
            assertEquals(1,PerformanceBudget.prepWorkers(3));
            assertEquals(2,PerformanceBudget.inferenceThreads(4));
            assertEquals(1,PerformanceBudget.inferenceThreads(1));
            PerformanceBudget.interaction();
            assertEquals(16,PerformanceBudget.yieldMillis(false));
            PerformanceBudget.choose(app,PROCESS);
            assertEquals(0,PerformanceBudget.yieldMillis(false));
            assertEquals(1,PerformanceBudget.prefetchRows());
        }
    }

    @Test public void pressureOverridesThroughputAndThenReleases() {
        PerformanceBudget.choose(app,PROCESS);
        PerformanceBudget.trim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
        assertEquals(2,PerformanceBudget.prefetchRows());
        PerformanceBudget.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
        assertEquals(0,PerformanceBudget.prefetchRows());
        assertEquals(2,PerformanceBudget.previews(9));
        assertEquals(1,PerformanceBudget.prepWorkers(3));
        assertEquals(16,PerformanceBudget.yieldMillis(false));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(16));
        assertEquals(2,PerformanceBudget.prefetchRows());
        var power=Shadows.shadowOf(app.getSystemService(PowerManager.class));
        power.setIsPowerSaveMode(true);
        assertTrue(PerformanceBudget.refresh(app));
        assertEquals(1,PerformanceBudget.prepWorkers(3));
        power.setIsPowerSaveMode(false);
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
        assertFalse(PerformanceBudget.refresh(app));
        assertEquals(3,PerformanceBudget.prepWorkers(3));
    }

    @Test @Config(sdk={29,34}) public void settingIsExclusivePersistsAndRequiresApply() throws Exception {
        new ActivitySmokeTest().setup();
        try (var host=Robolectric.buildActivity(ToolsActivity.class).setup()) {
            ToolsActivity a=host.get();
            var row=SettingsLayoutTest.action(a,"性能模式");
            row.performClick();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            row.performClick();
            assertSame(dialog,ShadowAlertDialog.getLatestAlertDialog());
            RadioGroup group=find(dialog.getWindow().getDecorView());
            assertNotNull(group);
            assertEquals(group.getChildAt(0).getId(),group.getCheckedRadioButtonId());
            group.getChildAt(2).performClick();
            assertEquals(group.getChildAt(2).getId(),group.getCheckedRadioButtonId());
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            SettingsLayoutTest.settle();
            assertEquals(BALANCED,PerformanceBudget.bind(a));
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            row.performClick();
            AlertDialog previous=dialog;
            dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(previous,dialog);
            group=find(dialog.getWindow().getDecorView());
            group.getChildAt(1).performClick();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            SettingsLayoutTest.settle();
            assertEquals(BROWSE,PerformanceBudget.bind(app));
            assertEquals(ToolsActivity.Page.HOME,a.page);
            assertNotNull(SettingsLayoutTest.text(a.body,"浏览优先"));
        }
    }

    private static RadioGroup find(View view) {
        if (view instanceof RadioGroup group) return group;
        if (view instanceof ViewGroup parent) {
            for (int i=0;i<parent.getChildCount();i++) {
                var item=find(parent.getChildAt(i));
                if (item!=null) return item;
            }
        }
        return null;
    }
}
