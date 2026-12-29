package com.animeshelf.app;
import android.content.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class AlbumMemberPickerTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
    Intent intent(boolean remove){return new Intent(f.c,AlbumMemberPickerActivity.class).putExtra("albumId",f.album).putExtra("remove",remove);}
    void settle(AlbumMemberPickerActivity a)throws Exception{a.browse.input.setCursorVisible(false);a.browse.input.clearFocus();ActivitySmokeTest.drain();f.drain(a.pager);}
    @Test public void membershipBatchIsAtomicAndUndoRestoresPositionsWithoutMetadataWrites()throws Exception{
        long queueRevision=f.db.getReadableDatabase().compileStatement("SELECT COALESCE(SUM(revision),0) FROM sidecar_jobs").simpleQueryForLong();Models.MediaItem before=f.db.getMedia(f.first);LibraryQuery q=new LibraryQuery();q.mode="album";q.id=f.album;q.sort="manual";List<Long> original=q.ids(f.db);assertEquals(2,AlbumMembers.change(f.c,f.album,original,true));assertTrue(q.ids(f.db).isEmpty());AlbumMembers.change(f.c,f.album,original,false);assertEquals(original,q.ids(f.db));f.db.removeFromAlbum(f.album,Collections.singletonList(f.second));try{AlbumMembers.change(f.c,f.album,Arrays.asList(f.second,999999L),false);fail();}catch(IllegalArgumentException expected){}assertEquals(Collections.singletonList(f.first),q.ids(f.db));assertEquals(1,AlbumMembers.change(f.c,f.album,Arrays.asList(f.second,f.second),false));assertEquals(0,AlbumMembers.change(f.c,f.album,Collections.singletonList(f.second),false));assertEquals(before.dateModified,f.db.getMedia(f.first).dateModified);assertEquals(before.favorite,f.db.getMedia(f.first).favorite);assertEquals(1,f.db.getTagsForMedia(f.first).size());assertEquals(queueRevision,f.db.getReadableDatabase().compileStatement("SELECT COALESCE(SUM(revision),0) FROM sidecar_jobs").simpleQueryForLong());
    }
    @Test public void filterAndRecreationKeepChosenPicturesEvenWhenResultsAreEmpty()throws Exception{
        Bundle saved=new Bundle();try(ActivityController<AlbumMemberPickerActivity> h=Robolectric.buildActivity(AlbumMemberPickerActivity.class,intent(true)).setup()){
            AlbumMemberPickerActivity a=h.get();settle(a);a.chosen.add(f.first);a.renderSelection();a.browse.input.setText("no-result");settle(a);assertEquals(0,a.pager.total);assertEquals(Collections.singleton(f.first),a.chosen);assertFalse(a.isFinishing());assertTrue(a.adapter.isSelectionMode());h.saveInstanceState(saved);
        }
        try(ActivityController<AlbumMemberPickerActivity> h=Robolectric.buildActivity(AlbumMemberPickerActivity.class,intent(true)).create(saved).start().resume().visible()){
            AlbumMemberPickerActivity a=h.get();settle(a);assertEquals(Collections.singleton(f.first),a.chosen);assertEquals("no-result",a.filename);assertEquals(0,a.pager.total);assertTrue(a.apply.isEnabled());a.save();ActivitySmokeTest.drain();assertTrue(a.isFinishing());LibraryQuery q=new LibraryQuery();q.mode="album";q.id=f.album;assertEquals(Collections.singletonList(f.second),q.ids(f.db));
        }
    }
    @Test public void countTogglesAllCurrentResultsAndKeepsZeroSelectionOpen()throws Exception{
        try(ActivityController<AlbumMemberPickerActivity> h=Robolectric.buildActivity(AlbumMemberPickerActivity.class,intent(false)).setup()){
            AlbumMemberPickerActivity a=h.get();settle(a);a.title.performClick();settle(a);assertEquals(2,a.chosen.size());a.browse.input.setText("other");settle(a);a.title.performClick();settle(a);assertEquals(Collections.singleton(f.first),a.chosen);a.browse.input.setText("");settle(a);a.chosen.clear();a.renderSelection();assertFalse(a.adapter.isSelectionMode());assertEquals("选择图片",a.title.getText().toString());assertFalse(a.apply.isEnabled());assertFalse(a.isFinishing());GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);assertEquals(View.VISIBLE,a.grid.getVisibility());
        }
    }
    @Test public void changedTargetFailsClearlyAndRetainsSelectionForRetry()throws Exception{
        try(ActivityController<AlbumMemberPickerActivity> h=Robolectric.buildActivity(AlbumMemberPickerActivity.class,intent(false)).setup()){
            AlbumMemberPickerActivity a=h.get();settle(a);a.chosen.add(f.first);a.renderSelection();SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("favorite","eq","1"));f.db.updateSmartAlbum(f.album,"已变更",r.toJson());a.save();ActivitySmokeTest.drain();assertFalse(a.isFinishing());assertFalse(a.job.busy);assertFalse(a.job.done);assertTrue(a.status.getText().toString().contains("智能相册"));assertEquals(Collections.singleton(f.first),a.chosen);assertTrue(a.apply.isEnabled());
        }
    }
    @Test public void delayedToggleCannotCommitOrUndoManualAdjustment()throws Exception{
        try(var h=Robolectric.buildActivity(AlbumMemberPickerActivity.class,intent(true)).setup()){
            var a=h.get();settle(a);a.chosen.add(f.first);a.renderSelection();
            CountDownLatch gate=new CountDownLatch(1);
            TaskUi.worker.execute(()->{try{gate.await(8,TimeUnit.SECONDS);}catch(Exception ignored){}});
            try{
                a.toggleAll();
                assertFalse(a.apply.isEnabled());
                a.save();assertFalse(a.job.busy);
                a.drag.begin(0);
            }finally{gate.countDown();}
            var adjusted=new java.util.LinkedHashSet<>(a.chosen);
            settle(a);assertEquals(adjusted,a.chosen);
            assertFalse(a.isFinishing());
        }
    }
    @Test public void cutOverSearchShowsCumulativeAndCurrentCounts()throws Exception{
        try(var h=Robolectric.buildActivity(AlbumMemberPickerActivity.class,intent(true)).setup()){
            var a=h.get();settle(a);a.toggleAll();settle(a);
            a.toggleAll();a.browse.input.setText("other");settle(a);
            assertEquals(2,a.chosen.size());
            assertTrue(a.status.getText().toString(),a.status.getText().toString().contains("累计 2 张 · 当前 1/1"));
            a.toggleAll();settle(a);a.save();ActivitySmokeTest.drain();
            assertEquals(1,a.job.count);
        }
    }
    @Test public void inFlightSaveSurvivesRotationAndDoesNotSubmitTwice()throws Exception{
        f.db.removeFromAlbum(f.album,Collections.singletonList(f.first));try(ActivityController<AlbumMemberPickerActivity> h=Robolectric.buildActivity(AlbumMemberPickerActivity.class,intent(false)).setup()){
            AlbumMemberPickerActivity a=h.get();settle(a);a.chosen.add(f.first);a.renderSelection();CountDownLatch release=new CountDownLatch(1);TaskUi.worker.execute(()->{try{release.await(10,TimeUnit.SECONDS);}catch(Exception ignored){}});a.save();AlbumMemberPickerActivity.MemberJob job=a.job;h.recreate();AlbumMemberPickerActivity recreated=h.get();assertSame(job,recreated.job);assertTrue(recreated.job.busy);assertFalse(recreated.apply.isEnabled());release.countDown();ActivitySmokeTest.drain();assertTrue(recreated.job.done);assertEquals(1,recreated.job.count);assertTrue(recreated.isFinishing());assertEquals(1,f.db.getReadableDatabase().compileStatement("SELECT COUNT(*) FROM album_items WHERE album_id="+f.album+" AND media_id="+f.first).simpleQueryForLong());
        }
    }
}
