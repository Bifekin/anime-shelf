package com.animeshelf.app;

import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.imagesearch.SimilarImageClusters;
import com.animeshelf.app.imagesearch.SimilarImagesActivity;
import java.util.*;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
public class SimilarSessionTest {
    private AppDatabase db;
    private SQLiteDatabase sql;
    @Before public void setup() throws Exception {

        new ActivitySmokeTest().setup();
        db=AppDatabase.get(RuntimeEnvironment.getApplication());
        sql=db.getWritableDatabase();
        sql.execSQL("INSERT INTO similar_image_state VALUES(1,'order',20000)");
    }
    private void add(long id,long leader,String folder,String name,long date,String digest){
        sql.execSQL("INSERT INTO media(id,uri,name,folder_key,relative_path,date_modified) VALUES(?,?,?,?,?,?)",
                new Object[]{id,"content://group/"+id,name,folder,folder+"/",date});
        sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,sscd)"
                +" SELECT id,?,uri,size,date_modified,width,height,?,X'00',zeroblob(?) FROM media WHERE id=?",
                new Object[]{ImageSearchIndex.VERSION,digest,ImageSearchIndex.SSCD_DIMS,id});
        sql.execSQL("INSERT INTO similar_image_members VALUES('order',?,?)",new Object[]{id,leader});
    }
    private static void settleViewer(ViewerActivity viewer) throws Exception{
        java.util.concurrent.ExecutorService io=ReflectionHelpers.getField(viewer,"io");
        io.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        android.view.View content=viewer.findViewById(android.R.id.content);
        GalleryInteractionTest.layout(content,360,800);
        GalleryInteractionTest.layout(content,360,800);
    }

    private static void checkCenter(ViewerActivity viewer,int at,int total){
        ViewerFilmstrip strip=viewer.findViewById(R.id.viewerFilmstrip);
        var holder=strip.findViewHolderForAdapterPosition(at);
        assertNotNull("Missing tile "+at,holder);
        android.view.View tile=holder.itemView;
        assertTrue(tile.isSelected());
        assertTrue(tile.getGlobalVisibleRect(new android.graphics.Rect()));
        assertEquals(strip.getWidth()/2f,(tile.getLeft()+tile.getRight())/2f,2f);
        assertEquals((at+1)+" / "+total,((android.widget.TextView)viewer.findViewById(R.id.counter)).getText().toString());
    }

    @Test public void stackStripUsesStackOrderWithoutChangingComparisonOrder() throws Exception{
        for(int i=1;i<=4;i++)add(i,1,"Art","page"+i+".jpg",i+10,null);
        var repository=new StackRepository(db);
        long stack=repository.group(List.of(4L,2L,1L),null);
        repository.covers(Map.of(stack,2L),null);
        var query=SimilarImageClusters.groupQuery(1);
        Intent launch=new Intent(db.context(),ViewerActivity.class).putExtra("query",query.json()).putExtra("selectedId",1L);
        try(var host=Robolectric.buildActivity(ViewerActivity.class,launch).setup().visible()){
            var viewer=host.get();
            settleViewer(viewer);
            TaskUi.interactionWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            settleViewer(viewer);
            ViewerRenderingTest.checkBottomRows(viewer);
            ViewerStackStrip strip=ReflectionHelpers.getField(viewer,"stackStrip");
            StackRepository.VersionGroup group=ReflectionHelpers.getField(strip,"current");
            assertArrayEquals(new long[]{2,1,4},group.images().stream().mapToLong(m->m.id).toArray());
            assertArrayEquals(new long[]{1,2,3,4},(long[])ReflectionHelpers.getField(viewer,"ids"));
            ReflectionHelpers.<android.view.View>getField(strip,"next").performClick();
            settleViewer(viewer);
            assertTrue(viewer.viewing(4));
            checkCenter(viewer,3,4);
        }
    }

    @Test public void realViewerCentersBothEndsAndRestoresById() throws Exception{
        for(int n=0;n<8;n++)add(1+n,1,"Art","page"+n+".jpg",n+10,null);
        var query=SimilarImageClusters.groupQuery(1);
        Intent launch=new Intent(db.context(),ViewerActivity.class).putExtra("query",query.json()).putExtra("selectedId",1L);
        android.os.Bundle saved=new android.os.Bundle();
        try(var host=Robolectric.buildActivity(ViewerActivity.class,launch).setup().visible()){
            ViewerActivity viewer=host.get();
            settleViewer(viewer);
            checkCenter(viewer,0,8);
            viewer.jumpTo(7);
            settleViewer(viewer);
            checkCenter(viewer,7,8);
            for(int n=0;n<20;n++)viewer.jumpTo(n%2==0?0:4);
            settleViewer(viewer);
            checkCenter(viewer,4,8);
            assertTrue(viewer.viewing(5));
            host.saveInstanceState(saved);
        }
        sql.execSQL("UPDATE media SET offline=1 WHERE id=2");
        try(var host=Robolectric.buildActivity(ViewerActivity.class,launch).create(saved).start().resume().visible()){
            ViewerActivity viewer=host.get();
            settleViewer(viewer);
            assertTrue(viewer.viewing(5));
            checkCenter(viewer,3,7);
            sql.execSQL("UPDATE media SET deleted=1 WHERE id=5");
            viewer.onFilesChanged();
            java.util.concurrent.ExecutorService files=ReflectionHelpers.getField(viewer,"filesWorker");
            files.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            settleViewer(viewer);
            assertTrue(viewer.viewing(6));
            checkCenter(viewer,3,6);
        }
    }

    @Test public void latePreviewCannotReplaceTheLastRequestedImage() throws Exception {
        for(int n=1;n<=8;n++)add(n,1,"Set","image"+n+".jpg",n,null);
        Intent launch=new Intent(db.context(),ViewerActivity.class)
                .putExtra("query",SimilarImageClusters.groupQuery(1).json()).putExtra("selectedId",1L);
        var slow=new java.util.concurrent.CountDownLatch(1);
        var started=new java.util.concurrent.CountDownLatch(1);
        var latest=new java.util.concurrent.CountDownLatch(1);
        try(var host=Robolectric.buildActivity(ViewerActivity.class,launch).setup().visible()){
            ViewerActivity viewer=host.get();
            settleViewer(viewer);
            ViewerPreviews initial=ReflectionHelpers.getField(viewer,"previews");
            initial.close();
            var original=android.graphics.Bitmap.createBitmap(80,100,android.graphics.Bitmap.Config.ARGB_8888);
            var result=android.graphics.Bitmap.createBitmap(80,100,android.graphics.Bitmap.Config.ARGB_8888);
            ZoomImageView image=viewer.findViewById(R.id.image);
            image.setImageBitmap(original);
            ViewerPreviews previews=new ViewerPreviews(viewer,viewer::updatePreviews,item->{
                if(item.id==3){
                    started.countDown();
                    try{slow.await(10,java.util.concurrent.TimeUnit.SECONDS);}
                    catch(InterruptedException ignored){slow.await(10,java.util.concurrent.TimeUnit.SECONDS);}
                }
                if(item.id==8){latest.countDown();return result;}
                return original;
            });
            ReflectionHelpers.setField(viewer,"previews",previews);
            viewer.jumpTo(2);
            assertTrue(started.await(10,java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(viewer.viewing(1));
            assertEquals("1 / 8",((android.widget.TextView)viewer.findViewById(R.id.counter)).getText());
            var main=Shadows.shadowOf(android.os.Looper.getMainLooper());
            main.idleFor(java.time.Duration.ofMillis(349));
            assertEquals(android.view.View.GONE,viewer.findViewById(R.id.progress).getVisibility());
            main.idleFor(java.time.Duration.ofMillis(1));
            assertEquals(android.view.View.VISIBLE,viewer.findViewById(R.id.progress).getVisibility());
            viewer.jumpTo(7);
            assertTrue(latest.await(10,java.util.concurrent.TimeUnit.SECONDS));
            long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while(!viewer.viewing(8)&&System.nanoTime()<deadline){
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                Thread.yield();
            }
            assertTrue(viewer.viewing(8));
            assertEquals(android.view.View.GONE,viewer.findViewById(R.id.progress).getVisibility());
            slow.countDown();
            settleViewer(viewer);
            checkCenter(viewer,7,8);
            assertSame(result,((android.graphics.drawable.BitmapDrawable)image.getDrawable()).getBitmap());
        }finally{slow.countDown();}
    }

    @Test public void displayedOrderIsAlsoTheViewerOrder() throws Exception {
        add(7,7,"A","a.jpg",20,null);
        add(42,7,"A","z.jpg",10,null);
        add(105,7,"A","m.jpg",30,null);
        add(3,3,"B","c.jpg",40,null);
        add(4,3,"B","b.jpg",40,null);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var owner=host.get();
            settle(owner);
            LibraryQuery scope=ReflectionHelpers.callInstanceMethod(owner,"currentQuery");
            List<Long> displayed=MediaSections.groupIds(db,scope,"7");
            assertEquals(List.of(42L,7L,105L),displayed);
            for(long id:displayed){
                var item=db.getMedia(id);
                item.similarLeader=7;
                ReflectionHelpers.callInstanceMethod(owner,"openImage",ReflectionHelpers.ClassParameter.from(Models.MediaItem.class,item));
                Intent launch=Shadows.shadowOf(owner).getNextStartedActivity();
                assertNotNull(launch);
                assertEquals(id,launch.getLongExtra("selectedId",0));
                var opened=LibraryQuery.parse(launch.getStringExtra("query")).ids(db);
                assertEquals(displayed,opened);
            }
        }
    }

    @Test public void twelveCombinationsKeepCompleteGroups() throws Exception {
        String a="a".repeat(64),b="b".repeat(64);
        add(1,1,"A","a.jpg",20,a);add(2,1,"A","b.jpg",21,a);
        add(3,3,"A","a.jpg",30,a);add(4,3,"B","a.jpg",31,b);
        add(5,5,"A","a.jpg",40,a);add(6,5,"B","A.JPG",41,a);
        add(7,7,"A","a.png",50,a);add(8,7,"A","a.jpg",51,b);
        add(9,9,"A","a.jpg",60,a);add(10,9,"B","a.jpg",61,a);add(11,9,"C","b.jpg",62,b);
        add(12,12,"A","a.jpg",70,a);add(13,12,"A","b.jpg",71,null);
        add(14,14,"Same","a.jpg",80,a);add(15,14,"Same","b.jpg",81,a);
        sql.execSQL("UPDATE media SET volume='external' WHERE id=15");
        Map<Long,Integer> expected=Map.of(1L,10,3L,5,5L,13,7L,2,9L,5,12L,2,14L,9);
        for(int dir:new int[]{0,1,2})for(int flags:new int[]{0,4,8,12}){
            int mask=dir|flags;
            LibraryQuery q=SimilarImageClusters.gridQuery();
            q.groupFilters(mask);
            q=LibraryQuery.parse(q.json());
            assertEquals(mask,q.groupFilters());
            List<Long> ids=new ArrayList<>();
            for(long leader:List.of(14L,12L,9L,7L,5L,3L,1L)){
                if((expected.get(leader)&mask)!=mask)continue;
                ids.add(leader);ids.add(leader+1);
                if(leader==9)ids.add(11L);
            }
            assertEquals("mask="+mask,ids,q.ids(db));
            assertEquals(ids.size(),q.count(db));
            assertEquals(ids.size(),MediaSections.counts(db,q).values().stream().mapToInt(Integer::intValue).sum());
            for(int state=0;state<4;state++){
                q.similarState=state;
                LibraryQuery saved=LibraryQuery.parse(q.json());
                assertEquals(state,saved.similarState);
                List<Long> matches=state<2?ids:List.of();
                assertEquals(matches,saved.ids(db));
                assertEquals(matches.size(),saved.count(db));
                assertEquals(matches.stream().limit(2).toList(),saved.page(db,0,2).stream().map(m->m.id).toList());
                if(!matches.isEmpty()){
                    var store=new BatchStore(db.context());
                    String batch=store.freeze(saved,null,null,"order");
                    assertEquals(matches.size(),android.database.DatabaseUtils.longForQuery(sql,
                            "SELECT count(*) FROM review_scope WHERE batch=?",new String[]{batch}));
                }
            }
            q.similarState=0;
            for(int offset=0;offset<ids.size();offset+=2){
                assertEquals(ids.subList(offset,Math.min(offset+2,ids.size())),
                        q.page(db,offset,2).stream().map(m->m.id).toList());
            }
        }
        LibraryQuery q=SimilarImageClusters.gridQuery();
        q.groupFilters(13);
        assertEquals(List.of(5L,6L),q.ids(db));
        assertFalse(new SimilarReview(db.context()).forSelection(List.of(5L),q).get(0).identical());
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=6");
        assertTrue(q.ids(db).isEmpty());
        sql.execSQL("UPDATE media SET hidden=0,hash=? WHERE id=6",new Object[]{b});
        assertTrue(q.ids(db).isEmpty());
        sql.execSQL("UPDATE media SET hash=NULL,date_modified=date_modified+1 WHERE id=6");
        assertTrue(q.ids(db).isEmpty());
    }

    @Test public void reverseTiesAndFileSearchStayWithinTheClickedGroup(){
        add(1,1,"A","Z-1.jpg",50,null);
        add(2,1,"A","Z-2.jpg",50,null);
        add(3,1,"A","A.jpg",100,null);
        LibraryQuery grid=SimilarImageClusters.gridQuery();
        grid.filename="Z-";grid.ascending=true;
        LibraryQuery viewer=LibraryQuery.parse(grid.json());
        viewer.mode="similarImages";viewer.id=1;viewer.rule="order";
        assertEquals(List.of(2L,1L),MediaSections.groupIds(db,grid,"1"));
        assertEquals(grid.ids(db),viewer.ids(db));
        sql.execSQL("UPDATE similar_image_state SET active_run='new' WHERE id=1");
        assertTrue(viewer.ids(db).isEmpty());
    }

    private static void settle(SimilarImagesActivity a) throws Exception {
        PagedGrid grid=ReflectionHelpers.getField(a,"pager");
        java.util.concurrent.ExecutorService reader=ReflectionHelpers.getField(a,"reader");
        for(int i=0;i<3;i++){
            reader.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            grid.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }

    @Test public void filterDraftCancelClearAndSelectionScope() throws Exception {
        add(1,1,"A","a.jpg",10,null);add(2,1,"B","a.jpg",20,null);
        add(3,3,"A","b.jpg",30,null);add(4,3,"A","c.jpg",40,null);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var a=host.get();
            settle(a);
            android.widget.Button button=ReflectionHelpers.getField(a,"crossFilter");
            PagedGrid grid=ReflectionHelpers.getField(a,"pager");
            int before=ReflectionHelpers.getField(grid,"generation");
            assertTrue(button.performClick());
            var panel=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            var content=panel.getWindow().getDecorView();
            ActivitySmokeTest.text(content,"同名").performClick();
            panel.getButton(-3).performClick();
            assertEquals(before,(int)ReflectionHelpers.getField(grid,"generation"));
            panel.cancel();
            assertEquals(1,grid.query.similarState);
            assertTrue(button.performLongClick());settle(a);
            assertEquals(before+1,(int)ReflectionHelpers.getField(grid,"generation"));
            assertEquals(0,grid.query.similarState);
            before=ReflectionHelpers.getField(grid,"generation");
            grid.selectAll();
            assertTrue(button.performClick());
            panel=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            ActivitySmokeTest.text(panel.getWindow().getDecorView(),"仅跨目录").performClick();
            panel.getButton(-1).performClick();
            settle(a);
            assertEquals(4,grid.adapter.getSelected().size());
            org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();
            settle(a);
            assertEquals(before+1,(int)ReflectionHelpers.getField(grid,"generation"));
            assertEquals(2,grid.total);
            assertEquals(Set.of(1L,2L),grid.adapter.getSelected());
            assertTrue(button.performLongClick());
            settle(a);
            assertEquals(4,grid.total);
            assertEquals(Set.of(1L,2L),grid.adapter.getSelected());
            assertEquals(before+2,(int)ReflectionHelpers.getField(grid,"generation"));
        }
    }

    @Test public void appendAndNewStackFiltersUseWholeVisibleGroupsAndFreezeOnlyPicks()throws Exception{
        for(int i=1;i<=10;i++){
            int group=i<=3?1:i<=5?4:6;
            add(i,group,i==3?"B":"A",i+".jpg",i,null);
        }
        var stacks=new StackRepository(db);
        stacks.groupSimilar(List.of(1L,2L),1);
        stacks.groupSimilar(List.of(6L,7L),6);
        stacks.groupSimilar(List.of(8L,9L),6);
        var review=new SimilarReview(db.context());
        var q=SimilarImageClusters.gridQuery();
        q.similarState=1;
        q.groupFilters(LibraryQuery.NEW_STACK);
        assertEquals(List.of(4L,5L),q.ids(db));
        assertEquals(4L,review.forLeaders(List.of(1L,4L,6L),q).get(0).leader());
        q.groupFilters(LibraryQuery.APPEND_STACK);
        q=LibraryQuery.parse(q.json());
        assertEquals(LibraryQuery.APPEND_STACK,q.groupFilters());
        assertEquals(List.of(1L,2L,3L),q.ids(db));
        assertEquals(2,q.outsideSelection(db,Set.of(1L,4L,6L)));
        assertEquals(2,q.page(db,2,1).get(0).similarExisting);
        assertEquals(1,review.forLeaders(List.of(1L,4L,6L),q).size());
        q.groupFilters(LibraryQuery.APPEND_STACK|LibraryQuery.CROSS);
        var batchStore=new BatchStore(db.context());
        String batch=batchStore.freeze(q,List.of(1L,3L),null,"order");
        assertEquals(List.of(1L,3L),batchStore.members(batchStore.group(batch,1)));
        q.filename="3.jpg";
        assertEquals(List.of(3L),q.ids(db));
        assertEquals(0,q.page(db,0,1).get(0).similarExisting);
        q.filename="";
        var receipt=review.ignoreSelection(List.of(1L,4L),null,q,"order",batchStore.epoch);
        assertEquals(Set.of("1,2,3"),receipt.keySet());
        assertEquals(0,q.count(db));
        q.similarState=3;
        assertEquals(List.of(1L,2L,3L),q.ids(db));
        q.similarState=2;
        assertEquals(List.of(1L,2L),q.ids(db));
        assertEquals(0,q.page(db,0,1).get(0).similarExisting);
        q.similarState=0;
        q.groupFilters(LibraryQuery.APPEND_STACK);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=3");
        assertTrue(q.ids(db).isEmpty());
        assertTrue(review.forLeaders(List.of(1L),q).isEmpty());
    }

    @Test public void appendFilterDraftSurvivesRotationAndCountsFiveConditions()throws Exception{
        add(1,1,"A","a.jpg",1,"a".repeat(64));
        add(2,1,"A","b.jpg",2,"a".repeat(64));
        add(3,1,"B","a.jpg",3,"a".repeat(64));
        new StackRepository(db).groupSimilar(List.of(1L,2L),1);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var owner=host.get();settle(owner);
            android.widget.Button filter=ReflectionHelpers.getField(owner,"crossFilter");
            filter.performClick();
            var panel=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            var content=panel.getWindow().getDecorView();
            for(String label:List.of("新建堆叠","补充已有堆叠","仅跨目录","同名","完全同图"))
                ActivitySmokeTest.text(content,label).performClick();
            assertFalse(((android.widget.RadioButton)ActivitySmokeTest.text(content,"新建堆叠")).isChecked());
            panel.getButton(-1).performClick();
            settle(owner);
            assertTrue(filter.getText().toString().contains("⑤"));
            assertTrue(filter.getContentDescription().toString().contains("补充已有堆叠"));
            host.recreate();settle(host.get());
            PagedGrid grid=ReflectionHelpers.getField(host.get(),"pager");
            assertEquals(LibraryQuery.CROSS|LibraryQuery.NAMED|LibraryQuery.EXACT|LibraryQuery.APPEND_STACK,
                    grid.query.groupFilters());
            assertEquals(3,grid.total);
        }
    }

    @Test public void partialStacksAreVisibleBeforeAndAfterWholeGroupIgnore()throws Exception{
        for(int i=1;i<=6;i++)add(i,1,"A",i+".jpg",i,null);
        var stacks=new StackRepository(db);
        List<Long> all=List.of(1L,2L,3L,4L,5L,6L),five=all.subList(0,5);
        stacks.groupSimilar(five,1);
        var q=SimilarImageClusters.gridQuery();
        q.similarState=1;
        assertEquals(all,q.ids(db));
        q.similarState=2;
        assertEquals(five,q.ids(db));
        assertEquals(Map.of("1",5),MediaSections.counts(db,q));
        assertEquals(five,MediaSections.groupIds(db,q,"1"));
        assertEquals(1,q.outsideSelection(db,Set.copyOf(all)));
        var viewer=LibraryQuery.parse(q.json());
        viewer.mode="similarImages";viewer.id=1;viewer.rule="order";
        assertEquals(five,viewer.ids(db));
        var s=new BatchStore(db.context());
        String batch=s.freeze(q,null,1L,"order");
        assertEquals(five,s.members(s.group(batch,1)));
        var review=new SimilarReview(db.context());
        assertTrue(review.ignoreSelection(List.of(1L),five,q,"order",s.epoch).isEmpty());
        q.similarState=1;
        var receipt=review.ignoreSelection(List.of(1L),null,q,"order",s.epoch);
        assertEquals(1,receipt.size());
        assertTrue(q.ids(db).isEmpty());
        q.similarState=2;
        assertEquals(five,q.ids(db));
        q.similarState=3;
        assertEquals(all,q.ids(db));
        review.undoIgnore(receipt);
        assertTrue(q.ids(db).isEmpty());
        q.similarState=1;
        assertEquals(all,q.ids(db));
    }

    @Test public void separateStacksCoverOneGroupWithoutForcingAMerge()throws Exception{
        for(int i=1;i<=6;i++)add(i,1,"A",i+".jpg",i,null);
        var repo=new StackRepository(db);
        long left=repo.groupSimilar(List.of(1L,2L,3L),1);
        long right=repo.groupSimilar(List.of(4L,5L,6L),1);
        assertNotEquals(left,right);
        var q=SimilarImageClusters.gridQuery();
        q.similarState=1;
        assertEquals(0,q.count(db));
        q.similarState=2;
        assertEquals(6,q.count(db));
        assertEquals(Map.of("1",6),MediaSections.counts(db,q));
        assertEquals(Set.of(left,right),q.page(db,0,10).stream().map(m->m.stackId).collect(java.util.stream.Collectors.toSet()));
        repo.remove(List.of(4L),null);
        assertEquals(List.of(1L,2L,3L,5L,6L),q.ids(db));
        q.similarState=1;
        assertEquals(6,q.count(db));
        var legacy=LibraryQuery.parse("{\"mode\":\"similarClusters\",\"onlyPendingSimilar\":true}");
        assertEquals(q.ids(db),legacy.ids(db));
    }

    @Test public void ignoreUndoExcludesEarlierRecordsAndIncompletePicks()throws Exception{
        for(int i=1;i<=6;i++)add(i,i-(i+1)%2,"A",i+".jpg",i,null);
        var review=new SimilarReview(db.context());
        var q=SimilarImageClusters.gridQuery();
        long epoch=FileJobs.epoch(db.context());
        var original=review.ignoreSelection(List.of(1L),null,q,"order",epoch);
        var batch=review.ignoreSelection(List.of(1L,3L,5L),List.of(1L,2L,3L,4L,5L),q,"order",epoch);
        assertEquals(Set.of("3,4"),batch.keySet());
        review.undoIgnore(batch);
        q.similarState=3;
        assertEquals(List.of(1L,2L),q.ids(db));
        review.undoIgnore(original);
        assertTrue(q.ids(db).isEmpty());
    }

    @Test public void restoreIgnoredOnlyTouchesCompleteVisibleGroups()throws Exception{
        for(int i=1;i<=6;i++)add(i,i%2==1?i:i-1,"A",i+".jpg",i,null);
        var store=new SimilarReview(db.context());
        var scope=SimilarImageClusters.gridQuery();
        long epoch=FileJobs.epoch(db.context());
        var leaders=List.of(1L,3L,5L);
        var receipt=store.ignoreSelection(leaders,null,scope,"order",epoch);
        assertEquals(3,receipt.size());
        scope.similarState=3;
        assertEquals(2,store.unignoreSelection(leaders,List.of(1L,2L,3L,5L,6L),scope,"order",epoch));
        assertEquals(List.of(3L,4L),scope.ids(db));
        scope.filename="3.jpg";
        assertEquals(0,store.unignoreSelection(List.of(3L),null,scope,"order",epoch));
        scope.filename="";
        assertThrows(java.io.IOException.class,()->store.unignoreSelection(leaders,null,scope,"stale",epoch));
        assertEquals(1,store.unignoreSelection(List.of(3L),null,scope,"order",epoch));
        assertTrue(scope.ids(db).isEmpty());
        assertEquals(0,store.ignoredCount());
        scope.similarState=1;
        assertEquals(6,scope.count(db));
    }

    @Test public void sharedStateSurvivesSwitchAndRotationButNotFreshEntry()throws Exception{
        for(int i=1;i<=3;i++)add(i,1,"A",i+".jpg",i,null);
        new StackRepository(db).groupSimilar(List.of(1L,2L),1);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var a=host.get();settle(a);
            PagedGrid grid=ReflectionHelpers.getField(a,"pager");
            assertEquals(1,grid.query.similarState);
            assertEquals(3,grid.total);
            android.widget.Button button=ReflectionHelpers.getField(a,"crossFilter");
            button.performClick();
            var panel=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            var content=panel.getWindow().getDecorView();
            ActivitySmokeTest.text(content,"已堆叠").performClick();
            panel.getButton(-1).performClick();
            settle(a);
            assertEquals(2,grid.total);
            assertEquals(2,grid.query.similarState);
            android.widget.Button quick=ReflectionHelpers.getField(a,"quick");
            for(int pass=0;pass<2;pass++){
                var menu=a.showMenu();
                assertNull(menu.getMenu().findItem(40));
                assertNull(menu.getMenu().findItem(41));
                assertNull(menu.getMenu().findItem(53));
                menu.dismiss();
                assertEquals(pass==0?"快速整理":"退出整理",quick.getText().toString());
                assertTrue(quick.performClick());
                settle(a);
                assertEquals(pass==0?"退出整理":"快速整理",quick.getText().toString());
                assertEquals(2,grid.query.similarState);
                assertEquals(2,grid.total);
            }
            host.recreate();settle(host.get());
            grid=ReflectionHelpers.getField(host.get(),"pager");
            assertEquals(2,grid.query.similarState);
            button=ReflectionHelpers.getField(host.get(),"crossFilter");
            button.performLongClick();settle(host.get());
            assertEquals(0,grid.query.similarState);
            assertEquals(3,grid.total);
        }
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            settle(host.get());
            PagedGrid grid=ReflectionHelpers.getField(host.get(),"pager");
            assertEquals(1,grid.query.similarState);
        }
    }

    private void seed(){
        sql.beginTransaction();
        try{
            sql.execSQL("WITH RECURSIVE s(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM s WHERE n<20000)"
                    +" INSERT INTO media(id,uri,name,folder_key,relative_path,date_modified)"
                    +" SELECT n,'content://groups/'||n,CASE WHEN n%200=0 OR n%200=199 THEN 'same.jpg' ELSE n||'.jpg' END,"
                    +" CASE WHEN n%2=0 THEN 'B' ELSE 'A' END,CASE WHEN n%2=0 THEN 'B/' ELSE 'A/' END,1700000000000+n FROM s");
            sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,sscd)"
                    +" SELECT id,?,uri,size,date_modified,width,height,printf('%064d',(id+1)/2),X'00',zeroblob(?) FROM media",
                    new Object[]{ImageSearchIndex.VERSION,ImageSearchIndex.SSCD_DIMS});
            sql.execSQL("INSERT INTO similar_image_members SELECT 'order',id,id-(id+1)%2 FROM media");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    private void cost(String label,LibraryQuery q,int expected){
        long[] times=new long[30],pageTime=new long[30];
        for(int i=-2;i<times.length;i++){
            long start=System.nanoTime();
            var index=q.indexBrowse(q.where(db),false);
            Set<Long> leaders=new HashSet<>();
            List<Long> page=new ArrayList<>();
            try(var c=sql.rawQuery(index.select("m.id,g.leader")+" ORDER BY "+q.order(),index.args().toArray(new String[0]))){
                assertEquals(expected,c.getCount());
                if(i>=0)times[i]=System.nanoTime()-start;
                while(page.size()<240&&c.moveToNext()){
                    page.add(c.getLong(0));
                    leaders.add(c.getLong(1));
                }
            }
            var data=db.rawMedia("SELECT "+q.mediaColumns()+" FROM "+q.from(leaders)
                    +" WHERE ("+index.where()+") AND m.id IN("+StackRepository.marks(page.size())+")",
                    StackRepository.args(page));
            assertEquals(page.size(),data.size());
            if(i>=0)pageTime[i]=System.nanoTime()-start;
        }
        Arrays.sort(times);
        System.out.println("PLAN46 "+label+" index_ms p50="+(times[14]+times[15])/2e6+" p95="+times[28]/1e6);
        Arrays.sort(pageTime);
        System.out.println("PLAN46 "+label+" index_and_page_ms p50="+(pageTime[14]+pageTime[15])/2e6+" p95="+pageTime[28]/1e6);
    }
    @Test public void tenThousandGroups(){
        seed();
        LibraryQuery q=SimilarImageClusters.gridQuery();
        cost("all",q,20000);
        q.groupFilters(LibraryQuery.NAMED);
        cost("name",q,200);
        q.groupFilters(LibraryQuery.EXACT);
        cost("exact",q,20000);
    }
}
