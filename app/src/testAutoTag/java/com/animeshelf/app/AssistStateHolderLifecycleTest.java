package com.animeshelf.app;

import static com.animeshelf.app.AssistRecyclerTestUi.*;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import java.lang.reflect.Field;
import java.util.Set;
import org.junit.After;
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
public class AssistStateHolderLifecycleTest {
    private AssistReviewTest fixture;

    @Before
    public void setup() throws Exception {
        fixture = new AssistReviewTest();
        fixture.setup();
    }

    @After
    public void tearDown() {
        fixture.stop();
    }

    @Test
    public void assistStateHolderHasNoActivityViewOrContextReferences() {
        for (Field field : AssistStateHolder.class.getDeclaredFields()) {
            Class<?> type = field.getType();
            assertFalse("AssistStateHolder must not hold Activity: " + field.getName(),
                    Activity.class.isAssignableFrom(type));
            assertFalse("AssistStateHolder must not hold View: " + field.getName(),
                    View.class.isAssignableFrom(type));
            assertFalse("AssistStateHolder must not hold Context: " + field.getName(),
                    Context.class.isAssignableFrom(type));
        }
    }

    @Test
    public void assistStateHolderRoundTripsThroughBundleForDontKeepActivities() {
        AssistStateHolder original = new AssistStateHolder();
        original.showRecommendations = false;
        original.discovery = true;
        original.showCharacters = true;
        original.showArtists = true;
        original.showRatings = true;
        original.showRejected = true;
        original.showLocalIgnored = true;
        original.showGlobalIgnored = true;
        original.pendingImport = "model";
        original.sessionTaskToken = "tok-7";
        original.reviewSession = "sess-99";
        original.reviewingKey = "f:kimono";
        original.reviewDrafts.putLongArray("f:kimono", new long[]{11L, 22L});
        original.createdTags.add(55L);
        original.libraryChanged = true;

        Bundle saved = new Bundle();
        original.saveTo(saved);

        AssistStateHolder restored = new AssistStateHolder();
        restored.restoreFrom(saved);
        assertFalse(restored.showRecommendations);
        assertTrue(restored.discovery);
        assertTrue(restored.showCharacters);
        assertTrue(restored.showArtists);
        assertTrue(restored.showRatings);
        assertTrue(restored.showRejected);
        assertTrue(restored.showLocalIgnored);
        assertTrue(restored.showGlobalIgnored);
        assertEquals("model", restored.pendingImport);
        assertEquals("tok-7", restored.sessionTaskToken);
        assertEquals("sess-99", restored.reviewSession);
        assertEquals("f:kimono", restored.reviewingKey);
        assertArrayEquals(new long[]{11L, 22L}, restored.reviewDrafts.getLongArray("f:kimono"));
        assertEquals(Set.of(55L), restored.createdTags);
        assertTrue(restored.libraryChanged);
    }

    @Test
    public void restoredActivityRecoversStagedImagesThatStillMatchTheDraft() throws Exception {
        long tag=fixture.db.createTag("和服");
        fixture.store.link("kimono", tag);
        Models.MediaItem same=fixture.image("kept", "kimono=240");
        Models.MediaItem changed=fixture.image("changed", "kimono=240");
        Bundle saved=new Bundle();
        android.content.Intent intent;
        try(ActivityController<AssistActivity> first=fixture.open()){
            AssistActivity activity=first.get();
            intent=activity.getIntent();
            Rows rows=recommendationRows(activity.findViewById(android.R.id.content));
            AssistReviewTest.row(rows,"和服 · ");
            AssistReviewTest.settle();
            AssistReviewTest.action("加入本批");
            assertEquals(2,activity.state.staged.get("t"+tag).images.size());
            first.saveInstanceState(saved);
        }
        fixture.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",
                new Object[]{changed.id});
        try(ActivityController<AssistActivity> reopened=Robolectric.buildActivity(AssistActivity.class,intent)
                .create(saved).start().resume()){
            AssistReviewTest.settle();
            AssistActivity activity=reopened.get();
            var confirmation=activity.state.staged.get("t"+tag);
            assertNotNull(confirmation);
            assertEquals(java.util.List.of(same.id),confirmation.images.stream().map(image->image.id).toList());
            activity.onBackPressed();
            AssistReviewTest.dialog().getButton(-1).performClick();
            AssistReviewTest.settle();
            assertTrue(AssistReviewDraft.read(activity,activity.state.reviewSession,fixture.selection,fixture.store,
                    java.util.List.of(same)).isEmpty());
        }
    }

    @Test
    public void assistActivityRetainsStateAcrossRotationAndRecreatesCleanlyFromBundle() throws Exception {
        Models.MediaItem img = fixture.image("a", "kimono=240");
        try (ActivityController<AssistActivity> first = fixture.open()) {
            AssistActivity activity = first.get();
            AssistStateHolder holder = activity.state;
            holder.discovery = true;
            holder.showRatings = true;
            holder.reviewDrafts.putLongArray("f:kimono", new long[]{img.id});
            holder.staged.put("f:kimono", new AssistStore.Confirmation(1L, "kimono", "和服", java.util.List.of(img)));

            Object retained = activity.onRetainNonConfigurationInstance();
            assertSame("Rotation should retain AssistStateHolder without leaking Activity", holder, retained);

            Bundle saved = new Bundle();
            first.saveInstanceState(saved);
            first.pause().stop().destroy();

            try (ActivityController<AssistActivity> recreated =
                         Robolectric.buildActivity(AssistActivity.class, activity.getIntent())
                                 .create(saved).start().resume()) {
                AssistReviewTest.settle();
                AssistActivity next = recreated.get();
                assertNotSame(activity, next);
                assertTrue(next.state.discovery);
                assertTrue(next.state.showRatings);
                assertArrayEquals(new long[]{img.id}, next.state.reviewDrafts.getLongArray("f:kimono"));
            }
        }
    }
}
