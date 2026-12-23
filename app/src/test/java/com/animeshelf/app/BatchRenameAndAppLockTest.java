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
    public void appLockActivityUnlocksWithCorrectPinInLightAndDarkModes() throws Exception {
        for (String theme : new String[]{"light", "dark"}) {
            context.getSharedPreferences("display", 0).edit().putString("theme", theme).commit();
            AppLockManager.enablePin(context, "4242");
            AppLockManager.lockNow();
            try (ActivityController<AppLockActivity> host = Robolectric.buildActivity(AppLockActivity.class).setup()) {
                AppLockActivity lock = host.get();
                assertTrue((lock.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
                lock.pinInput.setText("9999");
                lock.unlockButton.performClick();
                awaitPinWorker();
                assertFalse(lock.isFinishing());
                assertTrue(lock.feedback.getText().toString().contains("不正确"));

                lock.pinInput.setText("4242");
                lock.unlockButton.performClick();
                awaitPinWorker();
                assertTrue(lock.isFinishing());
                assertFalse(AppLockManager.needsUnlock(context));
            }
        }
    }

    @Test public void settingsDisableAppLockWithPinAndApplyScreenProtectionIndependently()throws Exception{
        AppLockManager.enablePin(context,"2468");
        AppLockManager.setSecureScreenEnabled(context,true);
        try(ActivityController<ToolsActivity> host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity settings=host.get();
            SettingsLayoutTest.enter(settings,"安全与隐私",ToolsActivity.Page.PRIVACY);
            assertTrue(settings.themeArtRestricted());
            assertNotNull(SettingsLayoutTest.text(settings.findViewById(android.R.id.content),"安全与隐私"));
            assertTrue((settings.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0);
            SettingsLayoutTest.action(settings,settings.getString(R.string.settings_app_lock)).performClick();
            android.app.AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("关闭应用锁",org.robolectric.Shadows.shadowOf(dialog).getTitle());
            android.widget.EditText pin=findPinField(dialog.getWindow().getDecorView());
            assertNotNull(pin);
            pin.setText("2468");
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            awaitPinWorker();
            assertFalse(AppLockManager.isEnabled(context));
            AppLockManager.resetProcessStateForTest();
            assertFalse(AppLockManager.needsUnlock(context));
            assertTrue((settings.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0);
            assertEquals(ToolsActivity.Page.PRIVACY,settings.page);
            assertTrue(settings.themeArtRestricted());
            SettingsLayoutTest.action(settings,settings.getString(R.string.settings_screen_protection)).performClick();
            assertEquals(ToolsActivity.Page.PRIVACY,settings.page);
            assertFalse(AppLockManager.isSecureScreenEnabled(context));
            assertEquals(0,settings.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    @Test public void appLockPinFormClosesWhenSettingsGoesToBackground(){
        AppLockManager.enablePin(context,"2468");
        try(ActivityController<ToolsActivity> host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity settings=host.get();
            SettingsLayoutTest.enter(settings,"安全与隐私",ToolsActivity.Page.PRIVACY);
            SettingsLayoutTest.action(settings,settings.getString(R.string.settings_app_lock)).performClick();
            android.app.AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());

            host.pause().stop();

            assertFalse(dialog.isShowing());
            assertTrue(AppLockManager.isEnabled(context));
        }
    }

    private static android.widget.EditText findPinField(android.view.View view){
        if(view instanceof android.widget.EditText edit)return edit;
        if(view instanceof android.view.ViewGroup group){
            for(int i=0;i<group.getChildCount();i++){
                android.widget.EditText edit=findPinField(group.getChildAt(i));
                if(edit!=null)return edit;
            }
        }
        return null;
    }

    private static void awaitPinWorker() throws Exception {
        java.util.concurrent.ExecutorService worker=org.robolectric.util.ReflectionHelpers.getStaticField(
                AppLockManager.class,"PIN_WORKER");
        worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }

    @Test
    public void renamePreviewDefaultsToChangedItemsSupportsFilteringHighlightsDiffAndDisablesZeroChange() throws Exception {
        LibraryDatabaseTest fixture = new LibraryDatabaseTest();
        fixture.setup();
        java.util.List<Long> ids = new java.util.ArrayList<>(100);
        for (int i = 1; i <= 100; i++) {
            boolean willChange = (i == 12 || i == 47 || i == 89);
            String name = willChange
                    ? String.format("commission_2026_very_long_series_title_draft_%03d.png", i)
                    : String.format("commission_2026_very_long_series_title_clean_%03d.png", i);
            ids.add(fixture.media(name).id);
        }
        RenameSpec spec = new RenameSpec();
        spec.pattern = "{name}";
        spec.find = "_draft_";
        spec.replace = "_final_";
        com.animeshelf.app.rename.RenamePlan plan = com.animeshelf.app.rename.RenamePlan.preview(context, ids, spec);

        Intent intent = new Intent(context, BatchRenameActivity.class)
                .putExtra("selection", SelectionStore.save(context, ids));
        try (ActivityController<BatchRenameActivity> host = Robolectric.buildActivity(BatchRenameActivity.class, intent).setup()) {
            BatchRenameActivity activity = host.get();
            SettingsLayoutTest.settle();

            android.app.AlertDialog dialog = activity.showPreviewDialog(plan);
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            android.view.View decor = dialog.getWindow().getDecorView();

            android.widget.ListView list = findListView(decor);
            assertNotNull(list);
            assertEquals("Preview must default to showing only the 3 changed items", 3, list.getAdapter().getCount());

            // Verify original indices (#12, #47, #89) and highlighted diff spans on long filenames
            android.view.View firstRow = list.getAdapter().getView(0, null, list);
            assertNotNull(ActivitySmokeTest.text(firstRow, "#12"));
            android.widget.TextView afterTv = findTextContaining(firstRow, "新：");
            assertNotNull(afterTv);
            assertTrue("Changed filename must highlight differing segment with spans",
                    afterTv.getText() instanceof android.text.Spanned);
            android.text.Spanned spanned = (android.text.Spanned) afterTv.getText();
            android.text.style.BackgroundColorSpan[] bgSpans = spanned.getSpans(0, spanned.length(), android.text.style.BackgroundColorSpan.class);
            assertEquals(1, bgSpans.length);
            assertEquals("final", spanned.subSequence(spanned.getSpanStart(bgSpans[0]), spanned.getSpanEnd(bgSpans[0])).toString());

            // Confirm button must be enabled when changedCount > 0
            assertTrue(dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled());

            // Switching to "全部 100" reveals all 100 items
            android.view.View allChip = ActivitySmokeTest.text(decor, "全部 100");
            assertNotNull(allChip);
            allChip.performClick();
            assertEquals(100, list.getAdapter().getCount());

            // Switching to "不变 97" shows the 97 unchanged items
            android.view.View unchangedChip = ActivitySmokeTest.text(decor, "不变 97");
            assertNotNull(unchangedChip);
            unchangedChip.performClick();
            assertEquals(97, list.getAdapter().getCount());
            dialog.dismiss();

            // Zero-change plan must disable the confirm button
            RenameSpec noOpSpec = new RenameSpec();
            noOpSpec.pattern = "{name}";
            noOpSpec.find = "NON_EXISTENT_TOKEN";
            noOpSpec.replace = "X";
            com.animeshelf.app.rename.RenamePlan zeroPlan = com.animeshelf.app.rename.RenamePlan.preview(context, ids.subList(0, 10), noOpSpec);
            android.app.AlertDialog zeroDialog = activity.showPreviewDialog(zeroPlan);
            assertFalse("Confirm button must be disabled when changed count is zero",
                    zeroDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled());
            android.view.View zeroDecor = zeroDialog.getWindow().getDecorView();
            assertNotNull(ActivitySmokeTest.text(zeroDecor, "当前规则下没有需要修改的文件"));
            zeroDialog.dismiss();
        }
    }

    private static android.widget.ListView findListView(android.view.View root) {
        if (root instanceof android.widget.ListView) return (android.widget.ListView) root;
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.widget.ListView found = findListView(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static android.widget.TextView findTextContaining(android.view.View root, String token) {
        if (root instanceof android.widget.TextView) {
            CharSequence text = ((android.widget.TextView) root).getText();
            if (text != null && text.toString().contains(token)) return (android.widget.TextView) root;
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.widget.TextView found = findTextContaining(g.getChildAt(i), token);
                if (found != null) return found;
            }
        }
        return null;
    }
}
