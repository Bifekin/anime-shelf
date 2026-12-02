package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.WindowManager;
import com.animeshelf.app.rename.BatchRenameActivity;
import com.animeshelf.app.rename.RenameSpec;
import com.animeshelf.app.security.AppLockActivity;
import com.animeshelf.app.security.AppLockManager;
import java.time.Duration;
import java.util.Collections;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowSystemClock;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class BatchRenameAndAppLockTest {
    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        AppLockManager.disable(context);
        AppLockManager.setSecureScreenEnabled(context, false);
        AppLockManager.setTimeoutMs(context, 0L);
        AppLockManager.resetProcessStateForTest();
    }

    @After
    public void tearDown() {
        AppLockManager.disable(context);
        AppLockManager.setSecureScreenEnabled(context, false);
        AppLockManager.resetProcessStateForTest();
    }

    @Test
    public void renameSpecSupportsRegexChainedReplaceCaseModesAndExt() {
        Models.MediaItem item = new Models.MediaItem();
        item.name = "IMG_2026_miku_draft.PNG";
        item.relativePath = "Pictures/Vocaloid/";

        RenameSpec spec = new RenameSpec();
        spec.pattern = "{name}_{ext}";
        spec.find = "^IMG_(\\d{4})_(.*)$";
        spec.replace = "$1-$2";
        spec.useRegex = true;
        spec.chain.add(new RenameSpec.Transform("_draft", "", false, true));
        spec.caseMode = RenameSpec.CASE_TITLE;
        assertEquals("2026-Miku_Png.PNG", spec.name(item, 0));

        RenameSpec lower = new RenameSpec();
        lower.pattern = "{name}";
        lower.find = "DRAFT";
        lower.replace = "final";
        lower.ignoreCase = true;
        lower.caseMode = RenameSpec.CASE_LOWER;
        assertEquals("img_2026_miku_final.PNG", lower.name(item, 0));

        RenameSpec upper = new RenameSpec();
        upper.pattern = "{name}";
        upper.caseMode = RenameSpec.CASE_UPPER;
        assertEquals("IMG_2026_MIKU_DRAFT.PNG", upper.name(item, 0));
    }

    @Test
    public void renameSpecRejectsInvalidRegexAndBrokenBackreference() {
        Models.MediaItem item = new Models.MediaItem();
        item.name = "sample.png";

        RenameSpec badRegex = new RenameSpec();
        badRegex.find = "([unclosed";
        badRegex.useRegex = true;
        IllegalArgumentException err1 = assertThrows(IllegalArgumentException.class, () -> badRegex.name(item, 0));
        assertTrue(err1.getMessage().contains("正则"));

        RenameSpec badGroup = new RenameSpec();
        badGroup.find = "(sample)";
        badGroup.replace = "$9";
        badGroup.useRegex = true;
        IllegalArgumentException err2 = assertThrows(IllegalArgumentException.class, () -> badGroup.name(item, 0));
        assertTrue(err2.getMessage().contains("替换"));
    }

    @Test
    public void batchRenameActivityLivePreviewUpdatesAndSavesState() throws Exception {
        LibraryDatabaseTest fixture = new LibraryDatabaseTest();
        fixture.setup();
        Models.MediaItem item = fixture.media("raw_001_sketch.png");
        Intent intent = new Intent(context, BatchRenameActivity.class)
                .putExtra("selection", SelectionStore.save(context, Collections.singletonList(item.id)));
        Bundle saved = new Bundle();
        try (ActivityController<BatchRenameActivity> host = Robolectric.buildActivity(BatchRenameActivity.class, intent).setup()) {
            BatchRenameActivity a = host.get();
            SettingsLayoutTest.settle();
            a.find.setText("_sketch");
            a.replace.setText("_clean");
            a.caseSpinner.setSelection(2); // UPPER
            a.updateLivePreview();
            String previewText = a.livePreview.getText().toString();
            assertTrue("Expected transformed preview in: " + previewText, previewText.contains("RAW_001_CLEAN.png"));
            host.saveInstanceState(saved);
        }
        try (ActivityController<BatchRenameActivity> restored = Robolectric.buildActivity(BatchRenameActivity.class, intent).create(saved).start().resume()) {
            BatchRenameActivity a = restored.get();
            assertEquals("_sketch", a.find.getText().toString());
            assertEquals("_clean", a.replace.getText().toString());
            assertEquals(2, a.caseSpinner.getSelectedItemPosition());
        }
    }

    @Test
    public void appLockPinUsesSaltedPbkdf2AndEnforcesCooldown() {
        assertThrows(IllegalArgumentException.class, () -> AppLockManager.enablePin(context, "123"));
        assertThrows(IllegalArgumentException.class, () -> AppLockManager.enablePin(context, "12ab"));

        AppLockManager.enablePin(context, "2580");
        assertTrue(AppLockManager.isEnabled(context));

        SharedPreferences raw = context.getSharedPreferences("app_lock", 0);
        for (Object value : raw.getAll().values()) {
            assertFalse("PIN must never be stored in plaintext", "2580".equals(String.valueOf(value)));
        }

        assertTrue(AppLockManager.verifyPin(context, "2580"));
        for (int i = 0; i < 5; i++) {
            assertFalse(AppLockManager.verifyPin(context, "0000"));
        }
        assertTrue("5 consecutive failures must trigger cooldown", AppLockManager.remainingCooldownMs() > 0L);
        assertFalse("Valid PIN must be blocked during cooldown", AppLockManager.verifyPin(context, "2580"));

        ShadowSystemClock.advanceBy(Duration.ofSeconds(31));
        assertEquals(0L, AppLockManager.remainingCooldownMs());
        assertTrue(AppLockManager.verifyPin(context, "2580"));
    }

    @Test
    public void appLockAutoLocksAfterBackgroundTimeoutAndLaunchesUnlockScreen() {
        AppLockManager.enablePin(context, "1357");
        AppLockManager.setTimeoutMs(context, 30_000L);
        AppLockManager.setSecureScreenEnabled(context, true);
        AppLockManager.resetProcessStateForTest();
        AppLockManager.markUnlocked();

        try (ActivityController<ToolsActivity> host = Robolectric.buildActivity(ToolsActivity.class).create().start().resume()) {
            ToolsActivity a = host.get();
            int flags = a.getWindow().getAttributes().flags;
            assertTrue("FLAG_SECURE must be set when screen protection is enabled",
                    (flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());

            host.pause().stop();
            ShadowSystemClock.advanceBy(Duration.ofSeconds(31));
            host.start().resume();

            Intent next = Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull("Returning past timeout must launch AppLockActivity", next);
            assertEquals(AppLockActivity.class.getName(), next.getComponent().getClassName());
        }
    }

    @Test
    public void appLockActivityUnlocksWithCorrectPinInLightAndDarkModes() {
        for (String theme : new String[]{"light", "dark"}) {
            context.getSharedPreferences("display", 0).edit().putString("theme", theme).commit();
            AppLockManager.enablePin(context, "4242");
            AppLockManager.lockNow();
            try (ActivityController<AppLockActivity> host = Robolectric.buildActivity(AppLockActivity.class).setup()) {
                AppLockActivity lock = host.get();
                assertTrue((lock.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
                lock.pinInput.setText("9999");
                lock.unlockButton.performClick();
                assertFalse(lock.isFinishing());
                assertTrue(lock.feedback.getText().toString().contains("不正确"));

                lock.pinInput.setText("4242");
                lock.unlockButton.performClick();
                assertTrue(lock.isFinishing());
                assertFalse(AppLockManager.needsUnlock(context));
            }
        }
    }
}
