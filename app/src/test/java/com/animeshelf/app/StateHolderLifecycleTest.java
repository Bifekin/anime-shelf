package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import java.lang.reflect.Field;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
public class StateHolderLifecycleTest {
    @Before
    public void setup() throws Exception {
        new ActivitySmokeTest().setup();
    }

    @Test
    public void vaultStateHolderHasNoActivityViewOrContextReferences() {
        for (Field field : VaultStateHolder.class.getDeclaredFields()) {
            Class<?> type = field.getType();
            assertFalse("VaultStateHolder must not hold Activity: " + field.getName(),
                    Activity.class.isAssignableFrom(type));
            assertFalse("VaultStateHolder must not hold View: " + field.getName(),
                    View.class.isAssignableFrom(type));
            assertFalse("VaultStateHolder must not hold Context: " + field.getName(),
                    Context.class.isAssignableFrom(type));
        }
    }

    @Test
    public void vaultStateHolderRoundTripsThroughBundleForDontKeepActivities() {
        VaultStateHolder original = new VaultStateHolder();
        original.gallerySelection = "sel-token";
        original.picker = 3;
        original.resumeMove = "move-42";
        original.shownMove = "move-42";
        original.archiveUri = Uri.parse("content://example/vault.bin");
        original.filename = "sakura";
        original.searchExpanded = true;
        original.selected.addAll(Set.of("item-1", "item-2"));

        Bundle saved = new Bundle();
        original.saveTo(saved);

        VaultStateHolder restored = new VaultStateHolder();
        restored.restoreFrom(saved, new Intent());
        assertEquals("sel-token", restored.gallerySelection);
        assertEquals(3, restored.picker);
        assertEquals("move-42", restored.resumeMove);
        assertEquals("move-42", restored.shownMove);
        assertEquals(Uri.parse("content://example/vault.bin"), restored.archiveUri);
        assertEquals("sakura", restored.filename);
        assertTrue(restored.searchExpanded);
        assertEquals(Set.of("item-1", "item-2"), restored.selected);
    }

    @Test
    public void vaultActivityPreservesStateAcrossRotationAndDontKeepActivities() {
        Intent intent = new Intent();
        intent.putExtra("selection", "gallery-sel");
        try (ActivityController<VaultActivity> first = Robolectric.buildActivity(VaultActivity.class, intent).setup()) {
            VaultActivity activity = first.get();
            activity.state.filename = "miku";
            activity.state.searchExpanded = true;
            activity.state.selected.add("id-99");

            Object retained = activity.onRetainNonConfigurationInstance();
            assertSame("Rotation should retain the same VaultStateHolder instance", activity.state, retained);

            Bundle saved = new Bundle();
            first.saveInstanceState(saved);
            first.pause().stop().destroy();

            try (ActivityController<VaultActivity> recreated =
                         Robolectric.buildActivity(VaultActivity.class, intent).create(saved).start().resume()) {
                VaultActivity next = recreated.get();
                assertNotSame(activity, next);
                assertEquals("gallery-sel", next.state.gallerySelection);
                assertEquals("miku", next.state.filename);
                assertTrue(next.state.searchExpanded);
                assertTrue(next.state.selected.contains("id-99"));
            }
        }
    }
}
