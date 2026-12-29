package com.animeshelf.app;

import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;
import com.animeshelf.app.imagesearch.*;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenRepository;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class SimilarImageClustersTest {
    Context context;
    AppDatabase db;
    ImageSearchIndex index;
    SimilarImageClusters clusters;

    @Before public void setup()throws Exception{

        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context);
        index=new ImageSearchIndex(db);
        clusters=new SimilarImageClusters(context);
        ReflectionHelpers.setStaticField(SimilarImagesActivity.class,"message",null);
    }

    private String activeRun(){
        return android.database.DatabaseUtils.stringForQuery(db.getReadableDatabase(),
                "SELECT active_run FROM similar_image_state WHERE id=1",null);
    }

    private String legacyRun(long leader,long last){
        return legacyRun(leader,last,"similar_series_v1");
    }

    // Keep the previous rule's feature and stack revisions. Rows after the old
    // group are deliberately ungrouped, so only a change of rules forces a scan.
    private String legacyRun(long leader,long last,String key){
        String run=activeRun();
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE similar_image_members SET leader=CASE WHEN media_id<=? THEN ? ELSE media_id END WHERE run=?",
                new Object[]{last,leader,run});
        sql.execSQL("UPDATE library_settings SET key=? WHERE key='similar_series_v4'",new Object[]{key});
        assertEquals(1,android.database.DatabaseUtils.longForQuery(sql,
                "SELECT COUNT(*) FROM library_settings WHERE key=?",new String[]{key}));
        return run;
    }

    @Test public void rulesUpgradeRebuildsGroupsOnceAndKeepsFeaturesAndCancelledRun()throws Exception{
        long a=add(1,100,0),b=add(2,100,0),c=add(3,0,100),d=add(4,0,100);
        scan();
        String old=legacyRun(a,d);
        long revision=index.revisionNumber();
        AtomicBoolean stopped=new AtomicBoolean();
        assertThrows(InterruptedException.class,()->clusters.refresh(stopped::get,p->{
            if(p.saving())stopped.set(true);
        }));
        assertEquals(old,activeRun());
        assertEquals(List.of(a,b,c,d),group(a));

        scan();
        String updated=activeRun();
        assertNotEquals(old,updated);
        assertEquals(List.of(a,b),group(a));
        assertEquals(List.of(c,d),group(c));
        assertEquals(revision,index.revisionNumber());
        assertEquals(4,index.coverage(new LibraryQuery()).ready());
        scan();
        assertEquals(updated,activeRun());
    }

    @Test public void pureUpgradeSplitInheritsOneUndoableReceiptWithoutRejoining()throws Exception{
        assertPureSplitIgnore("similar_series_v1");
    }

    @Test public void ignoredLooseGroupFromV2StillKeepsItsUndoReceipt()throws Exception{
        assertPureSplitIgnore("similar_series_v2");
    }

    private void assertPureSplitIgnore(String key)throws Exception{
        long a=add(1,100,0),b=add(2,100,0),c=add(3,0,100),d=add(4,0,100);
        scan();
        String old=legacyRun(a,d,key);
        SimilarReview review=new SimilarReview(context);
        LibraryQuery all=SimilarImageClusters.gridQuery();
        LibraryQuery pending=SimilarImageClusters.gridQuery();
        pending.onlyPendingSimilar=true;
        var receipt=review.ignore(review.forLeaders(List.of(a),all));
        assertEquals(1,receipt.size());
        scan();
        assertNotEquals(old,activeRun());
        assertEquals(1,review.ignoredCount());
        assertTrue(pending.ids(db).isEmpty());
        assertEquals(List.of(a,b),group(a));
        assertEquals(List.of(c,d),group(c));
        assertTrue(review.forLeaders(List.of(a,c),all).stream().allMatch(SimilarReview.Group::ignored));
        clusters.refresh(()->false,p->{},false);
        assertEquals(List.of(a,b),group(a));
        assertEquals(List.of(c,d),group(c));
        assertTrue(pending.ids(db).isEmpty());
        review.undoIgnore(receipt);
        assertEquals(0,review.ignoredCount());
        assertEquals(4,pending.ids(db).size());
        clusters.refresh(()->false,p->{},false);
        assertEquals(List.of(a,b),group(a));
        assertEquals(List.of(c,d),group(c));
        assertEquals(4,pending.ids(db).size());
    }

    @Test public void upgradeCannotUseAnIgnoredV2GroupToReattachAWeakSupplement()throws Exception{
        long cover=add(1,100,0),alternate=add(2,0,100),weak=add(3,82,57);
        long stack=new StackRepository(db).group(List.of(cover,alternate),null);
        scan();
        String old=legacyRun(cover,weak,"similar_series_v2");
        long revision=index.revisionNumber();
        var review=new SimilarReview(context);
        var receipt=review.ignore(review.forLeaders(List.of(cover),SimilarImageClusters.gridQuery()));
        assertEquals(1,receipt.size());

        scan();
        String fresh=activeRun();
        assertNotEquals(old,fresh);
        assertEquals(List.of(cover,alternate),group(cover));
        assertEquals(revision,index.revisionNumber());
        assertEquals(0,db.getMedia(weak).stackId);
        assertEquals(stack,db.getMedia(cover).stackId);
        assertEquals(stack,db.getMedia(alternate).stackId);
        assertEquals(1,review.ignoredCount());
        scan();
        assertEquals(fresh,activeRun());
        review.undoIgnore(receipt);
        assertEquals(0,review.ignoredCount());

        long strong=add(4,2,100);
        scan();
        assertEquals(List.of(cover,alternate,strong),group(cover));
        assertEquals(0,db.getMedia(strong).stackId);
        clusters.refresh(()->false,p->{},false);
        assertEquals(List.of(cover,alternate,strong),group(cover));
    }

    @Test public void newlyIndexedWeakSingleMatchStaysOutOnAppendAndFullRefresh()throws Exception{
        long cover=add(1,100,0),alternate=add(2,0,100);
        long stack=new StackRepository(db).group(List.of(cover,alternate),null);
        scan();
        long weak=add(3,82,57);
        scan();
        assertEquals(List.of(cover,alternate),group(cover));
        clusters.refresh(()->false,p->{},false);
        assertEquals(List.of(cover,alternate),group(cover));
        assertEquals(stack,db.getMedia(alternate).stackId);
        assertEquals(0,db.getMedia(weak).stackId);
    }

    @Test public void twoCleanChildrenInheritButMixedChildReopens()throws Exception{
        long a=add(1,100,0),b=add(2,100,0),c=add(3,0,100),d=add(4,0,100);
        byte[] third=new byte[6*ImageSearchIndex.DINO_DIMS];
        third[2]=100;
        long e=addCustom(5,third,new byte[ImageSearchIndex.SSCD_DIMS]);
        long outside=addCustom(6,third,new byte[ImageSearchIndex.SSCD_DIMS]);
        scan();
        legacyRun(a,e);
        SimilarReview review=new SimilarReview(context);
        review.ignore(review.forLeaders(List.of(a),SimilarImageClusters.gridQuery()));
        scan();
        assertEquals(List.of(a,b),group(a));
        assertEquals(List.of(c,d),group(c));
        assertEquals(List.of(e,outside),group(e));
        LibraryQuery pending=SimilarImageClusters.gridQuery();
        pending.onlyPendingSimilar=true;
        assertEquals(java.util.Set.of(e,outside),java.util.Set.copyOf(pending.ids(db)));
        var ignored=SimilarImageClusters.gridQuery();
        ignored.similarState=3;
        assertEquals(java.util.Set.of(a,b,c,d),java.util.Set.copyOf(ignored.ids(db)));
        assertEquals(1,review.ignoredCount());
    }

    @Test public void changedFeatureRevisionCannotCarryAnOldIgnoredGroupingAcrossUpgrade()throws Exception{
        long a=add(1,100,0),b=add(2,100,0),c=add(3,0,100),d=add(4,0,100);
        scan();
        legacyRun(a,d);
        SimilarReview review=new SimilarReview(context);
        review.ignore(review.forLeaders(List.of(a),SimilarImageClusters.gridQuery()));
        assertTrue(index.save(db.getMedia(d),index.cached(d)));
        scan();
        assertEquals(List.of(a,b),group(a));
        assertEquals(List.of(c,d),group(c));
        assertEquals(1,review.ignoredCount());
        assertEquals(0,SimilarReview.pendingGroupCount(db));
    }

    @Test public void mixedGroupIsPublishedAsFourCompleteSetsWithoutStackingOrLosingImages()throws Exception{
        long[] ids=new long[33];
        for(int i=0;i<ids.length;i++){
            byte[] dino=new byte[6*ImageSearchIndex.DINO_DIMS];
            dino[0]=86;
            if(i>0)dino[1+(i-1)%4]=51;
            dino[32+i]=3;
            ids[i]=addCustom(i+1,dino,new byte[ImageSearchIndex.SSCD_DIMS]);
        }
        long revision=index.revisionNumber();
        scan();
        assertEquals(4,groupCounts().size());
        assertEquals(33,SimilarImageClusters.gridQuery().ids(db).size());
        for(int i=1;i<=4;i++){
            var family=new java.util.ArrayList<Long>();
            for(int j=i;j<=32;j+=4)family.add(ids[j]);
            assertTrue(group(i==1?ids[0]:ids[i]).containsAll(family));
        }
        assertEquals(0,android.database.DatabaseUtils.longForQuery(db.getReadableDatabase(),
                "SELECT COUNT(*) FROM media WHERE stack_id<>0",null));
        String saved=activeRun();
        scan();
        assertEquals(saved,activeRun());
        assertEquals(revision,index.revisionNumber());
    }

    @Test public void newVariationCanMatchOnlyTheNonCoverWithoutChangingTheStack()throws Exception{
        long original=add(1,100,0),alternate=add(2,0,100);
        long oldStack=new StackRepository(db).group(List.of(original,alternate),null);
        scan();
        String initial=activeRun();
        scan();
        assertEquals("An unchanged refresh must keep the published run",initial,activeRun());
        new StackRepository(db).covers(java.util.Map.of(oldStack,alternate),null);
        scan();
        assertEquals("Cover changes do not alter series membership",initial,activeRun());
        long incoming=add(3,2,100);
        assertEquals(List.of(original,alternate),group(original));
        scan();
        assertNotEquals(initial,activeRun());
        assertEquals(List.of(original,alternate,incoming),group(original));
        assertEquals(oldStack,db.getMedia(alternate).stackId);
        assertEquals(0,db.getMedia(incoming).stackId);
        clusters.refresh(()->false,p->{},false);
        assertEquals(List.of(original,alternate,incoming),group(original));
        long appended=new StackRepository(db).groupSimilar(List.of(original,alternate,incoming),original);
        assertEquals(oldStack,appended);
        String afterSearch=activeRun();
        scan();
        assertNotEquals(afterSearch,activeRun());
        assertEquals(oldStack,db.getMedia(incoming).stackId);
        assertEquals(0,new SimilarReview(context).forLeaders(List.of(original),SimilarImageClusters.gridQuery())
                .get(0).members().stream().filter(id->db.getMedia(id).stackId==0).count());
    }

    @Test public void competingUserStacksStaySeparateAndAChangingStackRetriesPublication()throws Exception{
        long one=add(1,100,0),two=add(2,100,0),three=add(3,100,0),four=add(4,100,0);
        StackRepository repo=new StackRepository(db);
        long left=repo.group(List.of(one,two),null);
        AtomicBoolean changed=new AtomicBoolean();
        clusters.refresh(()->false,p->{
            if(p.saving()&&changed.compareAndSet(false,true)){
                try{repo.group(List.of(three,four),null);}
                catch(Exception error){throw new AssertionError(error);}
            }
        });
        assertTrue(changed.get());
        assertEquals(List.of(one,two),group(one));
        assertEquals(List.of(three,four),group(three));
        assertEquals(left,db.getMedia(one).stackId);
        assertNotEquals(left,db.getMedia(three).stackId);
        long ambiguous=add(5,100,0);
        scan();
        assertFalse(group(one).contains(ambiguous));
        assertFalse(group(three).contains(ambiguous));
    }

    @Test public void replacementOfAnIndexedRowAtConstantCountDoesNotReuseItsOldDecision()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        scan();
        assertEquals(List.of(a,b),group(a));
        byte[] replacement=new byte[6*ImageSearchIndex.DINO_DIMS];
        replacement[1]=100;
        var feature=index.cached(b);
        assertTrue(index.save(db.getMedia(b),new ImageSearchIndex.Features("changed",feature.summary(),
                feature.local(),replacement,feature.sscd())));
        scan();
        assertTrue(groupCounts().isEmpty());
    }

    @Test public void purgeAndReindexSamePathCannotReviveOldMemberships()throws Exception{
        long keep=add(1,100,0),old=add(2,100,0);
        scan();
        assertEquals(List.of(keep,old),group(keep));
        long before=index.revisionNumber();
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{old});
        sql.delete("media","id=?",new String[]{Long.toString(old)});
        ImageSearchVectorCache.resetInMemoryForTest();
        long copy=add(2,100,0);
        assertNotEquals(old,copy);
        assertEquals(2,index.coverage(new LibraryQuery()).ready());
        scan();
        assertEquals(List.of(keep,copy),group(keep));
        assertTrue(index.revisionNumber()>before);
        try(var check=sql.rawQuery("PRAGMA foreign_key_check",null)){
            assertFalse(check.moveToFirst());
        }
    }

    @Test public void replaceAndDeltaWritesAlwaysAdvanceTheIndexRevision(){
        long first=add(1,100,0);
        long initial=index.revisionNumber();
        add(2,100,0);
        long next=index.revisionNumber();
        assertTrue("before="+initial+" after="+next,next>initial);
        assertTrue(index.save(db.getMedia(first),index.cached(first)));
        assertTrue(index.revisionNumber()>next);
    }

    @Test public void upgradeRetiresOldCacheOnceWithoutDroppingIndexedPictures()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        scan();
        var sql=db.getWritableDatabase();
        String oldId=index.databaseId();
        String previous=ImageSearchVectorCache.currentBuiltPathForTest();
        sql.execSQL("DROP TRIGGER img_feat_rev_ai_v2");
        sql.execSQL("CREATE TRIGGER img_feat_rev_ai AFTER INSERT ON image_search_features BEGIN "
                +"INSERT OR IGNORE INTO library_settings(key,value) VALUES('image_search_rev','0');"
                +"UPDATE library_settings SET value=value+1 WHERE key='image_search_rev'; END");
        ImageSearchVectorCache.resetInMemoryForTest();
        ImageSearchIndex.install(sql);
        String migrated=index.databaseId();
        assertNotEquals(oldId,migrated);
        assertEquals(2,index.coverage(new LibraryQuery()).ready());
        assertEquals(List.of(a,b),group(a));
        ImageSearchIndex.install(sql);
        assertEquals(migrated,index.databaseId());
        scan();
        assertNotEquals(previous,ImageSearchVectorCache.currentBuiltPathForTest());
        long before=index.revisionNumber();
        add(3,100,0);
        assertTrue(index.revisionNumber()>before);
    }

    @Test public void deletedLeaderDuringPublishRetriesFromLiveRows()throws Exception{
        long old=add(1,100,0),b=add(2,100,0),c=add(3,100,0);
        AtomicBoolean once=new AtomicBoolean();
        clusters.refresh(()->false,p->{
            if(p.saving()&&once.compareAndSet(false,true))
                db.getWritableDatabase().delete("media","id=?",new String[]{Long.toString(old)});
        });
        assertTrue(once.get());
        assertEquals(List.of(b,c),group(b));
        assertEquals(2,clusters.status().compared());
    }

    @Test public void repeatedChangesDoNotPublishPartialResultsOrRetryForever()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        scan();
        int[] attempts={0};
        assertThrows(java.io.IOException.class,()->clusters.refresh(()->false,p->{
            if(p.saving())add(3+attempts[0]++,100,0);
        }));
        assertEquals(2,attempts[0]);
        assertEquals(List.of(a,b),group(a));
        scan();
        assertEquals(4,group(a).size());
    }

    @Test public void staleMappedLeaderCannotSuppressSurvivingGroup()throws Exception{
        long old=add(1,100,0),b=add(2,100,0),c=add(3,100,0);
        scan();
        long staleRevision=index.revisionNumber();
        var sql=db.getWritableDatabase();
        sql.delete("media","id=?",new String[]{Long.toString(old)});
        // Simulate a legacy snapshot with the same revision as the current database.
        sql.execSQL("UPDATE library_settings SET value=? WHERE key='image_search_rev'",new Object[]{staleRevision});
        ImageSearchVectorCache.resetInMemoryForTest();
        scan();
        assertEquals(List.of(b,c),group(b));
        assertEquals(2,clusters.status().compared());
    }

    @Test public void anImageJoinsItsClosestGroupAndSingletonsAreHidden()throws Exception{
        long a=add(1,100,0),b=add(2,50,87),closestToB=add(3,83,56),closestToA=add(4,95,31);
        add(5,0,0);
        scan();
        assertEquals(java.util.Set.of(Long.toString(a),Long.toString(b)),groupCounts().keySet());
        assertEquals(List.of(a,closestToA,b,closestToB),SimilarImageClusters.gridQuery().ids(db));
        assertEquals(5,clusters.status().compared());
        assertEquals(List.of(a,closestToA),group(a));
        assertEquals(List.of(b,closestToB),group(b));
    }

    @Test public void manyMatchesUseOneMembershipPerImageAndSurviveReopening()throws Exception{
        long first=add(1,100,0),last=first;
        for(int i=2;i<=275;i++)last=add(i,100,0);
        scan();
        assertEquals(275,new SimilarImageClusters(context).status().compared());
        assertEquals(java.util.Map.of(Long.toString(first),275),groupCounts());
        List<Long> ids=SimilarImageClusters.gridQuery().ids(db);
        assertEquals(275,ids.size());
        assertEquals(first,ids.get(0).longValue());
        assertEquals(last,ids.get(274).longValue());
        assertEquals(275,group(first).size());
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            drain(host.get());
            PagedGrid pager=ReflectionHelpers.getField(host.get(),"pager");
            assertEquals(275,pager.total);
            assertTrue(pager.adapter.getCount()<pager.total);
            pager.seek(274);
            new MediaBrowseTest().drain(pager);
            assertTrue(pager.adapter.getItems().stream().anyMatch(item->item.id==ids.get(274)));
        }
    }

    @Test public void hiddenAndPendingAreExcludedBeforeMatchingAndVisibilityRequiresRefresh()throws Exception{
        long hidden=add(1,100,0), a=add(2,100,0), b=add(3,100,0);
        assertNotNull(ImageSearchVectorCache.openSnapshot(context,index,()->false));
        long pending=add(4,100,0);
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{hidden});
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,"
                +"hidden_path,hidden_sidecar_path,volume_key,hidden_at,state,image_key)"
                +" VALUES(?,'uri','path','dir','name','hidden','sidecar','primary',0,0,'key')",new Object[]{pending});
        boolean before=HiddenPrefs.showHiddenInApp();
        try{
            if(before)HiddenRepository.toggleInAppVisibility();
            for(boolean mmap:new boolean[]{false,true}){
                assertArrayEquals(new long[]{hidden,pending},index.hiddenSearchIds());
                clusters.refresh(()->false,progress->{
                    assertEquals(2,progress.total());
                    assertTrue(progress.compared()<=2);
                    if(progress.saving())assertEquals(2,progress.compared());
                },mmap);
                assertEquals(2,clusters.status().compared());
                assertTrue(group(hidden).isEmpty());
                assertEquals(List.of(a,b),group(a));

                // Retain descriptors but do not mix runs built with different visible inputs.
                HiddenRepository.toggleInAppVisibility();
                assertArrayEquals(new long[]{pending},index.hiddenSearchIds());
                assertEquals(0,clusters.status().compared());
                clusters.refresh(()->false,p->{},mmap);
                assertEquals(3,clusters.status().compared());
                assertEquals(List.of(hidden,a,b),group(hidden));
                HiddenRepository.toggleInAppVisibility();
            }
            sql.execSQL("DELETE FROM hidden_records WHERE media_id=?",new Object[]{pending});
            scan();
            assertEquals(3,clusters.status().compared());
            assertEquals(List.of(a,b,pending),group(a));
        }finally{
            if(before!=HiddenPrefs.showHiddenInApp())HiddenRepository.toggleInAppVisibility();
        }
    }

    @Test public void stoppingPreservesPreviousGroupsAndRefreshHidesStaleImages()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        scan();
        assertEquals(List.of(a,b),group(a));
        add(3,100,0);
        AtomicBoolean stop=new AtomicBoolean();
        assertThrows(InterruptedException.class,()->clusters.refresh(stop::get,progress->{
            if(progress.compared()>0)stop.set(true);
        }));
        assertEquals(List.of(a,b),group(a));
        db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{b});
        assertEquals(0,groupCounts().size());
        scan();
        assertEquals(1,groupCounts().size());
        assertEquals(2,group(a).size());
    }

    @Test public void settingsOpensSavedGroupsAndAThumbnailOpensItsImage()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        scan();
        Intent launched;
        try(var tools=Robolectric.buildActivity(ToolsActivity.class).setup()){
            SettingsLayoutTest.enter(tools.get(),"文件整理",ToolsActivity.Page.ORGANIZE);
            assertTrue(SettingsLayoutTest.action(tools.get(),"图片堆叠").performClick());
            launched=Shadows.shadowOf(tools.get()).getNextStartedActivity();
            assertEquals(SimilarImagesActivity.class.getName(),launched.getComponent().getClassName());
        }
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class,launched).setup().visible()){
            SimilarImagesActivity activity=host.get();
            drain(activity);
            MediaRecyclerView grid=ReflectionHelpers.getField(activity,"grid");
            TextView status=ReflectionHelpers.getField(activity,"status");
            assertEquals("已索引 2 / 2 张 · 待处理 1 组",status.getText().toString());
            assertEquals(3,grid.recyclerAdapter().getItemCount());
            GalleryInteractionTest.layout(grid,360,540);
            ViewGroup header=(ViewGroup)grid.getChildAt(0);
            ViewGroup left=(ViewGroup)header.getChildAt(0);
            TextView heading=(TextView)left.getChildAt(0),count=(TextView)left.getChildAt(1);
            var date=new java.text.SimpleDateFormat("yyyy年M月d日",java.util.Locale.getDefault());
            assertEquals(date.format(new java.util.Date(2)),heading.getText().toString());
            assertEquals("2",count.getText().toString());
            assertEquals(0xd9ffffff,count.getCurrentTextColor());
            assertEquals(12*activity.getResources().getDisplayMetrics().scaledDensity,count.getTextSize(),0.01f);
            assertEquals(Ui.dp(activity,34),header.getHeight());
            assertEquals(left.getWidth(),count.getRight());
            assertFalse(header.isClickable());
            assertTrue(header.isLongClickable());
            assertTrue(header.performLongClick());
            drain(activity);
            PagedGrid normal=ReflectionHelpers.getField(activity,"pager");
            assertEquals(java.util.Set.of(a,b),normal.adapter.getSelected());
            GalleryInteractionTest.layout(grid,360,540);
            assertTrue(grid.getChildAt(0).performLongClick());
            drain(activity);
            assertFalse(normal.adapter.isSelectionMode());
            GalleryInteractionTest.layout(grid,360,540);
            View tile=firstTile(grid);
            assertEquals(View.GONE,tile.findViewById(R.id.mediaFilename).getVisibility());
            assertTrue(tile.performClick());
            Intent viewer=Shadows.shadowOf(activity).getNextStartedActivity();
            assertEquals(ViewerActivity.class.getName(),viewer.getComponent().getClassName());
            assertEquals(a,viewer.getLongExtra("selectedId",-1));
            assertEquals(a,LibraryQuery.parse(viewer.getStringExtra("query")).id);
            var menu=activity.showMenu();
            assertNull(menu.getMenu().findItem(40));
            menu.dismiss();
            assertTrue(ActivitySmokeTest.text(activity.findViewById(android.R.id.content),"快速整理").performClick());
            drain(activity);
            GalleryInteractionTest.layout(grid,360,540);
            header=(ViewGroup)grid.getChildAt(0);
            left=(ViewGroup)header.getChildAt(0);
            assertFalse(left.performClick());
            assertFalse(header.performClick());
            assertTrue(header.performLongClick());
            drain(activity);
            PagedGrid pager=ReflectionHelpers.getField(activity,"pager");
            assertTrue(pager.adapter.isSelectionMode());
            assertEquals(java.util.Set.of(a,b),pager.adapter.getSelected());
            GalleryInteractionTest.layout(grid,360,540);
            assertTrue(grid.getChildAt(0).performLongClick());
            drain(activity);
            assertFalse(pager.adapter.isSelectionMode());
            GalleryInteractionTest.layout(grid,360,540);
            assertTrue(grid.getChildAt(0).performLongClick());
            drain(activity);
            assertEquals(java.util.Set.of(a,b),pager.adapter.getSelected());
            android.widget.Button quick=ReflectionHelpers.getField(activity,"quick");
            assertEquals(View.GONE,quick.getVisibility());
            activity.onBackPressed();
            assertFalse(pager.adapter.isSelectionMode());
            assertEquals("退出整理",quick.getText().toString());
            assertEquals(View.VISIBLE,quick.getVisibility());
            menu=activity.showMenu();
            assertNull(menu.getMenu().findItem(40));
            menu.dismiss();
            activity.onBackPressed();
            drain(activity);
            assertFalse((boolean)ReflectionHelpers.getField(activity,"similarReviewMode"));

            menu=activity.showMenu();
            assertNull(menu.getMenu().findItem(2));
            assertEquals("更改视图",menu.getMenu().getItem(0).getTitle().toString());
            assertNull(menu.getMenu().findItem(1));
            assertEquals("切换文件短路径可见",menu.getMenu().getItem(1).getTitle().toString());
            assertFalse(menu.getMenu().findItem(12).isCheckable());
            assertTrue(menu.getMenu().performIdentifierAction(12,0));
            menu.dismiss();
            assertEquals("Pictures/Test/图片 1.png",caption(grid).getText().toString());
            // A wide tile has room for a separate path and filename even under large font metrics.
            MediaPresentation.saveColumns(activity, 2);
            grid.refreshPresentation();
            GalleryInteractionTest.layout(grid,Ui.dp(activity,412),Ui.dp(activity,540));
            assertEquals(View.VISIBLE,caption(grid).getVisibility());
            menu=activity.showMenu();
            assertTrue(menu.getMenu().performIdentifierAction(0,0));
            menu.dismiss();
            var views=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            views.getWindow().getDecorView().<View>findViewWithTag("row:captions").performClick();
            ActivitySmokeTest.text(views.getWindow().getDecorView(),"文件名").performClick();
            assertTrue(views.isShowing());
            views.dismiss();
            assertEquals("Pictures/Test/\n图片 1.png",caption(grid).getText().toString());
            menu=activity.showMenu();
            assertTrue(menu.getMenu().performIdentifierAction(12,0));
            menu.dismiss();
            assertEquals("图片 1.png",caption(grid).getText().toString());
        }
    }

    @Test public void ignoreFollowsPermanentRemovalButDoesNotForgetOfflineMembersOrHideNewLinks()throws Exception{
        long a=add(1,100,0),b=add(2,100,0),c=add(3,100,0);
        scan();
        SimilarReview review=new SimilarReview(context);
        LibraryQuery all=SimilarImageClusters.gridQuery();
        LibraryQuery pending=SimilarImageClusters.gridQuery();
        pending.onlyPendingSimilar=true;
        review.ignore(review.forLeaders(List.of(a),all));
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{b});
        scan();
        assertEquals(a+","+b+","+c,android.database.DatabaseUtils.stringForQuery(sql,
                "SELECT signature FROM similar_ignored_groups",null));
        sql.delete("media","id=?",new String[]{String.valueOf(b)});
        scan();
        assertTrue(pending.ids(db).isEmpty());
        assertEquals(a+","+c,android.database.DatabaseUtils.stringForQuery(sql,
                "SELECT signature FROM similar_ignored_groups",null));
        long d=add(4,100,0);
        scan();
        assertEquals(List.of(a,c,d),pending.ids(db));
    }

    @Test public void ignoreSurvivesLeaderChangesAndNewMembersReopenGroup()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        scan();
        LibraryQuery all=SimilarImageClusters.gridQuery();
        LibraryQuery pending=LibraryQuery.parse(all.json());pending.onlyPendingSimilar=true;
        SimilarReview review=new SimilarReview(context);
        var group=review.forLeaders(List.of(a),all).get(0);
        var receipt=review.ignore(List.of(group));
        assertEquals(a+","+b,group.signature());
        assertTrue(pending.ids(db).isEmpty());
        db.getWritableDatabase().execSQL("UPDATE similar_image_members SET leader=? WHERE leader=?",new Object[]{b,a});
        assertTrue(pending.ids(db).isEmpty());
        long c=add(3,100,0);
        scan();
        assertEquals(List.of(a,b,c),pending.ids(db));
        review.undoIgnore(receipt);
        assertEquals(0,review.ignoredCount());
    }

    @Test public void representativeSortAndStackingKeepIndependentGroupBoundaries()throws Exception{
        long a=add(1,100,0),b=add(2,50,87),c=add(3,83,56),d=add(4,95,31);
        scan();
        LibraryQuery all=SimilarImageClusters.gridQuery();
        all.sort="name";
        assertEquals(List.of(b,c,a,d),all.ids(db));
        assertEquals("图片 3.png",all.page(db,0,10).get(0).similarName);
        all.ascending=false;
        assertEquals(List.of(a,d,b,c),all.ids(db));
        SimilarReview review=new SimilarReview(context);
        var selected=review.forSelection(List.of(a,b,c,d),all);
        assertEquals(2,selected.size());
        for(var group:selected)assertTrue(review.stack(group,all).newStack()>0);
        assertEquals(db.getMedia(a).stackId,db.getMedia(d).stackId);
        assertEquals(db.getMedia(b).stackId,db.getMedia(c).stackId);
        assertNotEquals(db.getMedia(a).stackId,db.getMedia(b).stackId);
        all.onlyPendingSimilar=true;
        assertTrue(all.ids(db).isEmpty());
        var first=review.forLeaders(List.of(a),all).get(0);
        assertEquals(0,review.stack(first,all).newStack());
    }

    @Test public void shortlistRemainsBoundedAndFindsCopiesInALargeFeatureSet()throws Exception{
        int seeds=1600;
        Random random=new Random(8213);
        File file=File.createTempFile("cluster-benchmark-",".bin",context.getCacheDir());
        var originals=new SimilarImageMatcher.Image[seeds];
        int matched=0;
        try(var matcher=new SimilarImageMatcher(file)){
            for(int i=0;i<seeds;i++){
                byte[] dino=new byte[ImageSearchIndex.DINO_DIMS],copy=new byte[ImageSearchIndex.SSCD_DIMS];
                random.nextBytes(dino);random.nextBytes(copy);
                originals[i]=image(i+1,dino,copy);
                assertEquals(i+1,matcher.classify(originals[i]).id());
            }
            for(int i=0;i<seeds;i++){
                var original=originals[i];
                byte[] dino=original.semantic().clone(),copy=original.copy().clone();
                for(byte[] vector:new byte[][]{dino,copy})for(int j=0;j<vector.length;j++)
                    vector[j]=(byte)Math.max(-128,Math.min(127,vector[j]+random.nextInt(17)-8));
                if(matcher.classify(image(seeds+i+1,dino,copy)).id()==original.id())matched++;
            }
            assertTrue("matched "+matched,matched>=seeds*0.99);
            assertTrue(matcher.verifiedCandidates()<=2L*seeds*SimilarImageMatcher.SHORTLIST);
        }finally{file.delete();}
    }

    @Test public void progressAndStopButtonsRespondWithoutWaitingForTheWorker()throws Exception{
        add(1,100,0);
        ExecutorService worker=ReflectionHelpers.getStaticField(SimilarImagesActivity.class,"searchWorker");
        CountDownLatch release=new CountDownLatch(1);
        worker.submit(()->{release.await();return null;});
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            SimilarImagesActivity activity=host.get();
            drain(activity);
            TextView status=ReflectionHelpers.getField(activity,"status");
            var menu=activity.showMenu();
            assertTrue(menu.getMenu().findItem(3).isEnabled());
            assertTrue(menu.getMenu().performIdentifierAction(3,0));
            menu.dismiss();
            assertTrue(status.getText().toString().contains("正在准备查找"));
            menu=activity.showMenu();
            assertEquals("停止查找",menu.getMenu().findItem(3).getTitle().toString());
            assertTrue(menu.getMenu().performIdentifierAction(3,0));
            menu.dismiss();
            assertTrue(status.getText().toString().contains("正在停止查找"));
            menu=activity.showMenu();
            assertFalse(menu.getMenu().findItem(3).isEnabled());
            menu.dismiss();
            release.countDown();
            worker.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertTrue(status.getText().toString().contains("查找已停止"));
        }finally{release.countDown();}
    }

    private static SimilarImageMatcher.Image image(int n,byte[] dino,byte[] copy){
        byte[] header=new byte[SimilarImageMatcher.HEADER];
        ByteBuffer.wrap(header).putInt(n);
        return new SimilarImageMatcher.Image(n,"digest-"+n,header,dino,copy);
    }

    @Test public void scopeSwitchUsesActualIdsAndKeepsOriginalIgnoreWithoutTouchingFeatures()throws Exception{
        long a=add(1,100,0), b=add(2,100,0), c=add(3,100,0), d=add(4,100,0);
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET volume='primary',folder_key='Art',relative_path='Art/'");
        sql.execSQL("UPDATE media SET folder_key='Art2',relative_path='Art2/' WHERE id>=?",new Object[]{c});
        scan();
        long revision=index.revisionNumber();
        var review=new SimilarReview(context);
        var all=SimilarImageClusters.gridQuery();
        var pending=SimilarImageClusters.gridQuery();
        pending.similarState=1;
        assertEquals(1,review.ignore(review.forLeaders(List.of(a),all)).size());
        var first=ImageScope.stack(false,List.of("primary|Art","primary|Art/Sub"));
        ImageScope.saveStack(db,first);
        assertFalse(ImageScope.current(sql));
        assertTrue(all.ids(db).isEmpty());
        assertEquals(2,index.coverage(first).ready());
        assertTrue(index.pending(first,0,index.ceiling()).isEmpty());
        scan();
        assertEquals(List.of(a,b),group(a));
        assertTrue(pending.ids(db).isEmpty());
        String old=activeRun();
        ImageScope.saveStack(db,ImageScope.stack(true,List.of("primary|Art")));
        assertTrue(all.ids(db).isEmpty());
        scan();
        assertNotEquals(old,activeRun());
        assertEquals(List.of(c,d),group(c));
        assertTrue(pending.ids(db).isEmpty());
        ImageScope.saveStack(db,new LibraryQuery());
        scan();
        assertEquals(List.of(a,b,c,d),group(a));
        assertEquals(1,review.ignoredCount());
        assertEquals(revision,index.revisionNumber());
        long e=add(5,100,0);
        scan();
        assertEquals(5,pending.ids(db).size());
        assertTrue(pending.ids(db).contains(e));
    }

    @Test public void renameAndMoveChangeInputsButRatingsAndFavoritesDoNot()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        var sql=db.getWritableDatabase();
        sql.execSQL("UPDATE media SET volume='primary'");
        ImageScope.saveStack(db,ImageScope.stack(false,List.of("primary|Pictures")));
        scan();
        String run=activeRun();
        sql.execSQL("UPDATE media SET rating=4,favorite=1");
        scan();
        assertEquals(run,activeRun());
        sql.execSQL("UPDATE media SET name='series_01.png' WHERE id="+a);
        scan();
        assertNotEquals(run,activeRun());
        assertEquals(List.of(a,b),group(a));
        sql.execSQL("UPDATE media SET folder_key='Other',relative_path='Other/' WHERE id="+b);
        assertFalse(ImageScope.current(sql));
        assertTrue(group(a).isEmpty());
        scan();
        assertEquals(1,clusters.status().compared());
    }

    @Test public void changingScopeDuringPublicationCannotPublishTheOldTask()throws Exception{
        add(1,100,0);add(2,100,0);scan();
        String before=activeRun();
        add(3,100,0);
        assertThrows(java.io.IOException.class,()->clusters.refresh(()->false,p->{
            if(p.saving())ImageScope.saveStack(db,ImageScope.stack(false,List.of("primary|Other")));
        }));
        assertEquals(before,activeRun());
        assertFalse(ImageScope.current(db.getReadableDatabase()));
        scan();
        assertEquals(0,clusters.status().compared());
    }

    @Test public void twentyScopeChangesAndCancellationNeverAuthorizeAPartialOldStack()throws Exception{
        long a=add(1,100,0),b=add(2,100,0),c=add(3,100,0),extra=add(4,100,0);
        var sql=db.getWritableDatabase();
        var stacks=new StackRepository(db);
        long stack=stacks.group(List.of(a,b,c),null);
        sql.execSQL("UPDATE media SET volume='primary',folder_key='Art',relative_path='Art/'");
        sql.execSQL("UPDATE media SET folder_key='Art2',relative_path='Art2/' WHERE id="+c);
        var inside=ImageScope.stack(true,List.of("primary|Art2"));
        var whole=ImageScope.stack(false,List.of("primary|Art2","primary|Art"));
        long revision=index.revisionNumber();
        for(int i=0;i<20;i++){
            boolean partial=(i&1)==0;
            ImageScope.saveStack(db,partial?inside:whole);
            if(i>0){
                String saved=activeRun();
                assertTrue(SimilarImageClusters.gridQuery().ids(db).isEmpty());
                assertThrows(InterruptedException.class,()->clusters.refresh(()->true,p->{}));
                assertEquals(saved,activeRun());
            }
            scan();
            assertEquals(partial?3:4,clusters.status().compared());
            if(partial){
                assertTrue(group(c).isEmpty());
                assertThrows(java.io.IOException.class,()->stacks.verifySimilarBoundary(sql,
                        List.of(db.getMedia(a),db.getMedia(b),db.getMedia(extra)),a));
            }
        }
        assertEquals(stack,db.getMedia(c).stackId);
        assertEquals(0,db.getMedia(extra).stackId);
        assertEquals(revision,index.revisionNumber());
    }

    private void scan()throws Exception{clusters.refresh(()->false,progress->{});}
    private List<Long> group(long leader){return SimilarImageClusters.groupQuery(leader).ids(db).stream().sorted().toList();}
    private java.util.Map<String,Integer> groupCounts(){
        return MediaSections.counts(db,SimilarImageClusters.gridQuery());
    }
    private void drain(SimilarImagesActivity activity)throws Exception{
        ExecutorService reader=ReflectionHelpers.getField(activity,"reader");
        reader.submit(()->{}).get(5,TimeUnit.SECONDS);
        new MediaBrowseTest().drain(ReflectionHelpers.getField(activity,"pager"));
    }
    private static View firstTile(MediaRecyclerView grid){
        MediaRecyclerAdapter a=grid.recyclerAdapter();
        androidx.recyclerview.widget.RecyclerView.ViewHolder vh=a.onCreateViewHolder(grid,MediaRecyclerAdapter.TYPE_MEDIA);
        a.onBindViewHolder(vh,1);
        return vh.itemView;
    }
    private static TextView caption(MediaRecyclerView grid){return firstTile(grid).findViewById(R.id.mediaFilename);}

    @Test public void cosineWithNormsMatchesScalarReferenceAcrossRandomInt8Vectors() {
        Random random=new Random(202618L);
        for(int trial=0;trial<64;trial++){
            int dims=(trial%2==0)?ImageSearchIndex.DINO_DIMS:ImageSearchIndex.SSCD_DIMS;
            byte[] a=new byte[dims], b=new byte[dims];
            random.nextBytes(a);
            random.nextBytes(b);
            double dot=0, normA=0, normB=0;
            for(int i=0;i<dims;i++){
                int av=a[i], bv=b[i];
                dot+=av*bv;
                normA+=av*av;
                normB+=bv*bv;
            }
            float expected=(normA==0||normB==0)?0f:(float)(dot/Math.sqrt(normA*normB));
            float actual=SimilarImageMatcher.cosineWithNorms(
                    a,0,VectorSimd.inverseL2Norm(a,0,dims),
                    b,0,VectorSimd.inverseL2Norm(b,0,dims),dims);
            assertEquals("Mismatch on trial "+trial,expected,actual,1e-4f);
        }
    }

    @Test public void mmapSnapshotRefreshMatchesSqliteFallbackAndParallelPrepareMatchesSequential()throws Exception{
        Random random=new Random(7331L);
        int seeds=20, copiesPerSeed=7; // 140 images (>= 64 so parallel prepareBatch kicks in)
        byte[][] seedDinos=new byte[seeds][];
        byte[][] seedCopies=new byte[seeds][];
        int seq=1;
        for(int s=0;s<seeds;s++){
            seedDinos[s]=new byte[6*ImageSearchIndex.DINO_DIMS];
            seedCopies[s]=new byte[ImageSearchIndex.SSCD_DIMS];
            random.nextBytes(seedDinos[s]);
            random.nextBytes(seedCopies[s]);
            for(int c=0;c<copiesPerSeed;c++){
                byte[] dino=seedDinos[s].clone();
                byte[] copy=seedCopies[s].clone();
                if(c>0){
                    for(int j=0;j<ImageSearchIndex.DINO_DIMS;j++)
                        dino[j]=(byte)Math.max(-128,Math.min(127,dino[j]+random.nextInt(9)-4));
                    for(int j=0;j<copy.length;j++)
                        copy[j]=(byte)Math.max(-128,Math.min(127,copy[j]+random.nextInt(9)-4));
                }
                addCustom(seq++,dino,copy);
            }
        }
        // Build ASV3 snapshot and also append one incremental delta image so merge path is exercised.
        assertNotNull(ImageSearchVectorCache.openSnapshot(context,index,()->false));
        addCustom(seq++,seedDinos[0].clone(),seedCopies[0].clone());

        // 1) Compare ASV3 mmap path vs SQLite fallback path.
        clusters.refresh(()->false,progress->{},false);
        java.util.Map<String,Integer> sqliteCounts=new java.util.LinkedHashMap<>(groupCounts());
        List<Long> sqliteGrid=SimilarImageClusters.gridQuery().ids(db);
        assertEquals(seeds,sqliteCounts.size());

        clusters.refresh(()->false,progress->{},true);
        java.util.Map<String,Integer> mmapCounts=new java.util.LinkedHashMap<>(groupCounts());
        List<Long> mmapGrid=SimilarImageClusters.gridQuery().ids(db);
        assertEquals("Mmap group counts must match SQLite fallback",sqliteCounts,mmapCounts);
        assertEquals("Mmap grid ordering must match SQLite fallback",sqliteGrid,mmapGrid);

        // 2) Verify parallel prepareBatch yields 100% identical clustering to sequential classify.
        List<SimilarImageMatcher.Image> batch=new java.util.ArrayList<>();
        for(int s=0;s<seeds;s++){
            for(int c=0;c<copiesPerSeed;c++){
                int id=s*copiesPerSeed+c+1;
                byte[] dino=seedDinos[s].clone(), copy=seedCopies[s].clone();
                if(c>0){
                    for(int j=0;j<16;j++)dino[j]=(byte)Math.max(-128,Math.min(127,dino[j]+(c-3)));
                }
                batch.add(image(id,dino,copy));
            }
        }
        File spoolSeq=File.createTempFile("cluster-seq-",".bin",context.getCacheDir());
        File spoolPar=File.createTempFile("cluster-par-",".bin",context.getCacheDir());
        ExecutorService pool=java.util.concurrent.Executors.newFixedThreadPool(4);
        try(var mSeq=new SimilarImageMatcher(spoolSeq); var mPar=new SimilarImageMatcher(spoolPar)){
            SimilarImageMatcher.Prepared[] prepared=SimilarImageMatcher.prepareBatch(batch,pool);
            for(int i=0;i<batch.size();i++){
                SimilarImageMatcher.Leader a=mSeq.classify(batch.get(i));
                SimilarImageMatcher.Leader b=mPar.classifyPrepared(prepared[i]);
                assertEquals("Leader mismatch at "+i,a.id(),b.id());
            }
        }finally{
            pool.shutdownNow();
            spoolSeq.delete();
            spoolPar.delete();
        }
    }

    @Test public void representativeAndIgnoredSignaturesMatchAcrossLargePublishedIndex()throws Exception{
        int groupCount=2050,ignoredCount=501;
        var sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            sql.execSQL("WITH RECURSIVE ids(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM ids WHERE n<"
                    +(groupCount*2)+") INSERT INTO media(id,uri,name,date_modified)"
                    +" SELECT 3000000000+n,'content://bulk/'||n,'file-'||n,CASE WHEN ((n-1)/2)%5=0 THEN 0"
                    +" WHEN ((n-1)/2)%5=1 THEN 9876543210000+n%2 ELSE 1234567890000+(n-1)/2 END FROM ids");
            sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,summary,sscd)"
                    +" SELECT id,"+ImageSearchIndex.VERSION+",uri,size,date_modified,width,height,X'00',"
                    +"zeroblob("+ImageSearchIndex.SSCD_DIMS+") FROM media");
            sql.execSQL("INSERT INTO similar_image_state VALUES(1,'bulk',"+(groupCount*2)+")");
            sql.execSQL("INSERT INTO similar_image_members(run,media_id,leader)"
                    +" SELECT 'bulk',id,id-(id+1)%2 FROM media");
            sql.execSQL("INSERT INTO similar_ignored_groups(signature,created_at)"
                    +" SELECT leader||','||(leader+1),1 FROM similar_image_members WHERE media_id=leader ORDER BY leader LIMIT "
                    +ignoredCount);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}

        List<Long> leaders=new java.util.ArrayList<>();
        String original="SELECT g.leader,(SELECT p.media_id FROM similar_image_members p JOIN media m ON m.id=p.media_id"
                +" WHERE p.run=g.run AND p.leader=g.leader ORDER BY m.date_modified DESC,m.id DESC LIMIT 1)"
                +" FROM similar_image_members g WHERE g.media_id=g.leader ORDER BY g.leader";
        String optimized=SimilarReview.clusterSql("all",List.of(),true);
        try(var before=sql.rawQuery(original,null);
            var after=sql.rawQuery("SELECT leader,representative,pending FROM ("+optimized+") ORDER BY leader",null)){
            while(before.moveToNext()){
                assertTrue(after.moveToNext());
                assertEquals(before.getLong(0),after.getLong(0));
                assertEquals(before.getLong(1),after.getLong(1));
                assertEquals(leaders.size()>=ignoredCount?1:0,after.getInt(2));
                leaders.add(after.getLong(0));
            }
            assertFalse(after.moveToNext());
        }
        assertEquals(groupCount,leaders.size());
        SimilarReview review=new SimilarReview(context);
        LibraryQuery pending=SimilarImageClusters.gridQuery();
        pending.onlyPendingSimilar=true;
        var groups=review.forLeaders(leaders,pending);
        assertEquals(groupCount,groups.size());
        assertEquals(ignoredCount,groups.stream().filter(SimilarReview.Group::ignored).count());
        assertEquals((groupCount-ignoredCount)*2,pending.count(db));

        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            drain(host.get());
            PagedGrid pager=ReflectionHelpers.getField(host.get(),"pager");
            MediaRecyclerView grid=ReflectionHelpers.getField(host.get(),"grid");
            pager.filter(pending);
            new MediaBrowseTest().drain(pager);
            assertEquals(groupCount-ignoredCount,grid.sectionCount());
            assertEquals((groupCount-ignoredCount)*2,pager.total);
            pending.filename="file-2000";
            pager.filter(pending);
            new MediaBrowseTest().drain(pager);
            assertEquals(1,grid.sectionCount());
            assertEquals(1,pager.total);
        }
    }

    private long add(int n,int x,int y){
        byte[] dino=new byte[6*ImageSearchIndex.DINO_DIMS];
        dino[0]=(byte)x;dino[1]=(byte)y;
        return addCustom(n,dino,new byte[ImageSearchIndex.SSCD_DIMS]);
    }

    private long addCustom(int n,byte[] dino,byte[] copy){
        Models.MediaItem media=new Models.MediaItem();
        media.uri="content://similar-test/"+n;
        media.name="图片 "+n+".png";
        media.relativePath="Pictures/Test/";
        media.path="/storage/emulated/10/Pictures/Test/"+media.name;
        media.dateModified=n;
        media.size=100;
        media.width=100;
        media.height=100;
        long id=db.upsertMedia(media);
        var image=image(n,dino,copy);
        assertTrue(index.save(db.getMedia(id),new ImageSearchIndex.Features(image.digest(),image.header(),new byte[0],dino,image.copy())));
        return id;
    }
}
