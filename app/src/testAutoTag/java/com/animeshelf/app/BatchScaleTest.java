package com.animeshelf.app;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import com.animeshelf.app.imagesearch.SimilarImageClusters;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class BatchScaleTest {
    /** Same media, group boundaries and indexed distinct hashes. Only duplicate checking changes. */
    @Test public void compareStackModesOnSameSizeFiles() throws Exception {
        new ActivitySmokeTest().setup();
        var store=new BatchStore(RuntimeEnvironment.getApplication());
        var sql=store.sql;
        int count=Boolean.getBoolean("quickFullScale")?100000:1000;
        sql.execSQL("INSERT INTO similar_image_state VALUES(1,'ab',?)",new Object[]{count});
        sql.execSQL("WITH RECURSIVE data(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM data WHERE i<?)"
                +" INSERT INTO media(id,uri,name,folder_key,relative_path,size,date_modified)"
                +" SELECT i,'content://synthetic/'||i,i||'.jpg','A','A/',4096,i FROM data",new Object[]{count});
        sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,sscd)"
                +" SELECT id,?,uri,size,date_modified,width,height,printf('%064x',id),X'00',zeroblob(?) FROM media",
                new Object[]{ImageSearchIndex.VERSION,ImageSearchIndex.SSCD_DIMS});
        sql.execSQL("INSERT INTO similar_image_members SELECT 'ab',id,id-((id-1)%10) FROM media");
        var query=SimilarImageClusters.gridQuery();
        query.similarState=1;
        for(boolean checkCopies:new boolean[]{true,false,false,true}){
            long start=System.nanoTime();
            var op=new QuickStack(store,query,"ab",null,null,t->{});
            op.chooseBatchMode(checkCopies);
            long prepared=System.nanoTime();
            assertNull(op.advance(null));
            op.finish(0);
            long done=System.nanoTime();
            assertEquals(count/10,op.stacked);
            assertEquals(0,op.skipped);
            assertEquals(0,op.trashed);
            assertEquals(count,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media_stack_items",null));
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media_stack_items i"
                    +" JOIN media_stacks s ON s.id=i.stack_id WHERE s.cover_media_id<>i.media_id-((i.media_id-1)%10)"
                    +" OR i.sort_order<>(i.media_id-1)%10",null));
            System.out.println("STACK_AB rows="+count+" check="+checkCopies+" scope_ms="+(prepared-start)/1000000
                    +" process_ms="+(done-prepared)/1000000+" total_ms="+(done-start)/1000000);
            // Reset only stack membership, outside timing. Retain files, search features and candidate groups.
            sql.execSQL("UPDATE media SET stack_id=0 WHERE stack_id<>0");
            sql.execSQL("DELETE FROM media_stacks");
            LibrarySchema.bumpStackRevision(sql);
            assertEquals(count,query.count(store.db));
        }
    }

    @Test public void frozenScopesArePagedWithoutMaterializingImages()throws Exception{

        new ActivitySmokeTest().setup();
        var store=new BatchStore(RuntimeEnvironment.getApplication());
        SQLiteDatabase sql=store.sql;
        sql.execSQL("INSERT INTO similar_image_state VALUES(1,'scale',100000)");
        int previous=0;
        for(int n:new int[]{10500,50000,100000}){
            sql.beginTransaction();
            try{
                sql.execSQL("WITH RECURSIVE data(i) AS (SELECT "+(previous+1)+" UNION ALL SELECT i+1 FROM data WHERE i<"+n+") "
                        +"INSERT INTO media(id,uri,name,folder_key,relative_path,date_modified) SELECT i,'content://mock/'||i,i||'.jpg','A','A/',i FROM data");
                sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,sscd) "
                        +"SELECT id,?,uri,size,date_modified,width,height,NULL,X'00',zeroblob(?) FROM media WHERE id>?",
                        new Object[]{ImageSearchIndex.VERSION,ImageSearchIndex.SSCD_DIMS,previous});
                sql.execSQL("INSERT INTO similar_image_members SELECT 'scale',id,id-((id-1)%10) FROM media WHERE id>"+previous);
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            previous=n;
            long start=System.nanoTime();
            String batch=store.freeze(SimilarImageClusters.gridQuery(),null,null,"scale",false);
            long elapsed=(System.nanoTime()-start)/1000000;
            long groups=DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM review_group WHERE batch=?",new String[]{batch});
            assertEquals(n/10,groups);
            assertEquals(10,store.members(store.group(batch,1)).size());
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_group WHERE batch=? AND [plan] IS NOT NULL",new String[]{batch}));
            var quick=new QuickStack(store,SimilarImageClusters.gridQuery(),"scale",null,null,t->{});
            long frozen=System.nanoTime();
            quick.stop=true;
            assertNull(quick.advance(null));
            quick.finish(0);
            assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media_stacks",null));
            System.out.println("QUICK113 rows="+n+" groups="+groups+" scope_ms="+elapsed+" cancel_ms="+((System.nanoTime()-frozen)/1000000));
        }
        // Regular runs cover several pages. Release validation processes all 10,000 groups.
        int limit=Boolean.getBoolean("quickFullScale")?100000:1500;
        java.util.List<Long> picked=limit==100000?null:new java.util.ArrayList<>();
        if(picked!=null)for(long id=1;id<=limit;id++)picked.add(id);
        var pending=SimilarImageClusters.gridQuery();
        pending.similarState=1;
        var leaders=new java.util.ArrayList<Long>();
        var selected=new java.util.ArrayList<Long>();
        for(long id=1;id<=limit;id++){
            if(id%10==1)leaders.add(id);
            selected.add(id);
        }
        var review=new SimilarReview(store.context);
        long ignoreStart=System.nanoTime();
        var receipt=review.ignoreSelection(leaders,selected,pending,"scale",store.epoch);
        long ignoreMs=(System.nanoTime()-ignoreStart)/1000000;
        assertEquals(limit/10,receipt.size());
        assertEquals(100000-limit,pending.count(store.db));
        long undoStart=System.nanoTime();
        review.undoIgnore(receipt);
        System.out.println("QUICK113 ignored="+receipt.size()+" ignore_ms="+ignoreMs+" undo_ms="+(System.nanoTime()-undoStart)/1000000);
        assertEquals(0,review.ignoredCount());
        Runtime vm=Runtime.getRuntime();
        long baseline=vm.totalMemory()-vm.freeMemory();
        long[] peak={baseline};
        int[] finished={0};
        long started=System.nanoTime();
        var execution=new QuickStack(store,pending,"scale",null,picked,
                point->{
                    assertTrue(point.completed()>=finished[0]);
                    assertEquals(limit/10,point.total());
                    finished[0]=point.completed();
                    peak[0]=Math.max(peak[0],vm.totalMemory()-vm.freeMemory());
                });
        assertEquals(limit,execution.members);
        execution.chooseBatchMode(false);
        assertNull(execution.advance(null));
        execution.finish(0);
        assertEquals(limit/10,finished[0]);
        assertEquals(execution.summary(),limit/10,execution.stacked);
        assertEquals(0,execution.skipped);
        assertEquals(limit,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media_stack_items",null));
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM review_action",null));
        System.out.println("QUICK113 local_rows="+limit+" stacks="+execution.stacked+" elapsed_ms="+(System.nanoTime()-started)/1000000
                +" heap_start_MiB="+(baseline>>20)+" heap_sample_max_MiB="+(peak[0]>>20));
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media_stack_items i "
                +"JOIN media_stacks s ON s.id=i.stack_id WHERE s.cover_media_id<>i.media_id-((i.media_id-1)%10)"
                +" OR i.sort_order<>(i.media_id-1)%10",null));
        assertEquals(100000-limit,pending.count(store.db));
        var stacked=SimilarImageClusters.gridQuery();
        stacked.similarState=2;
        assertEquals(limit,stacked.count(store.db));
        sql.execSQL("UPDATE similar_image_members SET leader=1 WHERE run='scale'");
        var oversized=new QuickStack(store,SimilarImageClusters.gridQuery(),"scale",1L,null,t->{});
        assertNull(oversized.advance(null));
        oversized.finish(0);
        assertEquals(1,oversized.skipped);
        assertNotNull(oversized.error);
        assertTrue(oversized.error,oversized.error.contains("999"));
        assertEquals(0,oversized.trashed);
        assertEquals(0,DatabaseUtils.longForQuery(sql,"SELECT count(*) FROM review_action",null));
    }
}
