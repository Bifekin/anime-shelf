package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.imagesearch.SimilarImageClusters;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class SimilarIgnoreStateTest {
    private AppDatabase db;
    private SQLiteDatabase sql;
    private SimilarReview review;
    private final LibraryQuery ignored=SimilarImageClusters.gridQuery();
    private long epoch;
    private final long[] ids={1,2,3,4,5,6};
    private final long[] leaders={1,1,3,3,5,5};

    @Before public void setup()throws Exception{
        new ActivitySmokeTest().setup();
        db=AppDatabase.get(RuntimeEnvironment.getApplication());
        sql=db.getWritableDatabase();
        review=new SimilarReview(db.context());
        epoch=FileJobs.epoch(db.context());
        ignored.similarState=3;
        for(long id:ids){
            sql.execSQL("INSERT INTO media(id,uri,name) VALUES(?,?,?)",new Object[]{id,"content://test/"+id,id+".jpg"});
            sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,summary,sscd)"
                    +" SELECT id,?,uri,size,date_modified,width,height,X'00',zeroblob(?) FROM media WHERE id=?",
                    new Object[]{ImageSearchIndex.VERSION,ImageSearchIndex.SSCD_DIMS,id});
        }
        sql.execSQL("INSERT INTO similar_image_members SELECT 'run',id,id-((id-1)%2) FROM media");
        sql.execSQL("INSERT INTO similar_image_state VALUES(1,'run',6)");
        sql.execSQL("INSERT INTO similar_ignored_groups VALUES('1,2',10),('1,2,3,4',20),('1,2,5,6',30),('3,4',40)");
        var initial=SimilarIgnoreState.prepare(sql,"run",ids,leaders,ids.length,()->false);
        sql.beginTransactionNonExclusive();
        try{
            assertTrue(SimilarIgnoreState.publish(sql,initial,()->false));
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    @Test public void measureSqliteHistoryWithOneHundredThousandFinalMemberships()throws Exception{
        review.resetIgnored();
        long[] media=new long[100_000],groups=new long[media.length];
        for(int i=0;i<media.length;i++){
            media[i]=3_000_000_001L+i;
            groups[i]=media[i-i%10];
        }
        // Synthetic matcher output, real SQLite receipt cursor and publication. Each receipt
        // also includes one member from another group. No missing IDs need a media lookup.
        sql.execSQL("WITH RECURSIVE source(i) AS (SELECT 3000000001 UNION ALL SELECT i+10 FROM source WHERE i<3000099991)"
                +" INSERT INTO similar_ignored_groups(signature,created_at) SELECT i||','||(i+1)||','||(i+2)||','||(i+3)"
                +"||','||(i+4)||','||(i+5)||','||(i+6)||','||(i+7)||','||(i+8)||','||(i+9)"
                +"||CASE WHEN i<3000099991 THEN ','||(i+10) ELSE '' END,11 FROM source");
        long[] scan=new long[3],publish=new long[3];
        for(int i=0;i<scan.length;i++){
            String target="scale-"+i;
            long start=System.nanoTime();
            var next=SimilarIgnoreState.prepare(sql,target,media,groups,media.length,()->false);
            long end=System.nanoTime();
            scan[i]=(end-start)/1000;
            sql.beginTransactionNonExclusive();
            try{
                assertTrue(SimilarIgnoreState.publish(sql,next,()->false));
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
            publish[i]=(System.nanoTime()-end)/1000;
            assertEquals(10_000,android.database.DatabaseUtils.longForQuery(sql,
                    "SELECT COUNT(*) FROM similar_inherited WHERE run=?",new String[]{target}));
            sql.delete("similar_inherited","run=?",new String[]{target});
        }
        java.util.Arrays.sort(scan);
        java.util.Arrays.sort(publish);
        System.out.println("IGNORE_SQLITE n=100000 receipts=10000 refs=109999 scan_us="
                +java.util.Arrays.toString(scan)+" publish_us="+java.util.Arrays.toString(publish));
    }

    @Test public void allParentsCancelOnceAndIndependentCoverageSurvives()throws Exception{
        assertEquals(0,SimilarReview.pendingGroupCount(db));
        assertEquals(6,ignored.count(db));
        var removal=review.previewUnignore(List.of(1L),null,ignored,"run",epoch);
        assertTrue(removal.needsConfirmation());
        assertEquals(1,removal.groups());
        assertEquals(3,removal.sources());
        assertEquals(6,removal.media());
        assertEquals(4,review.ignoredCount());
        assertThrows(IOException.class,()->review.unignoreSelection(List.of(1L),null,ignored,"run",epoch));
        review.changeIgnore(removal,false);
        assertEquals(1,review.ignoredCount());
        assertEquals(2,SimilarReview.pendingGroupCount(db));
        assertEquals(Set.of(3L,4L),Set.copyOf(ignored.ids(db)));
        review.changeIgnore(removal,true);
        assertEquals(4,review.ignoredCount());
        assertEquals(0,SimilarReview.pendingGroupCount(db));
        assertEquals(20,android.database.DatabaseUtils.longForQuery(sql,
                "SELECT created_at FROM similar_ignored_groups WHERE signature='1,2,3,4'",null));
    }

    @Test public void staleDialogResetAndPublicationCannotResurrectAnIgnore()throws Exception{
        var pending=SimilarIgnoreState.prepare(sql,"future",ids,leaders,ids.length,()->false);
        var preview=review.previewUnignore(List.of(1L,5L),null,ignored,"run",epoch);
        assertEquals(2,preview.groups());
        assertEquals(3,preview.sources());
        review.changeIgnore(preview,false);
        assertFalse(SimilarIgnoreState.publish(sql,pending,()->false));
        review.resetIgnored();
        assertThrows(IOException.class,()->review.changeIgnore(preview,true));
        assertThrows(IOException.class,()->review.changeIgnore(preview,false));
        assertEquals(0,ignored.count(db));
        assertEquals(3,SimilarReview.pendingGroupCount(db));
        assertThrows(InterruptedException.class,()->SimilarIgnoreState.prepare(sql,"x",ids,leaders,6,()->true));
    }

    @Test public void roundTripScopeChangeInvalidatesOldPromptEvenIfRunIsReused()throws Exception{
        ImageScope.saveStack(db,new LibraryQuery());
        var preview=review.previewUnignore(List.of(5L),null,ignored,"run",epoch);
        ImageScope.saveStack(db,ImageScope.stack(true,List.of("primary|Camera")));
        ImageScope.saveStack(db,new LibraryQuery());
        assertThrows(IOException.class,()->review.changeIgnore(preview,false));
        assertEquals(4,review.ignoredCount());
    }

    @Test public void filteredSelectionsCannotInventReceiptsOrCancelSiblings()throws Exception{
        var removal=review.previewUnignore(List.of(1L),List.of(1L),ignored,"run",epoch);
        assertEquals(0,removal.groups());
        ignored.filename="1.jpg";
        assertEquals(0,review.previewUnignore(List.of(1L),null,ignored,"run",epoch).groups());
        assertEquals(4,review.ignoredCount());
        LibraryQuery all=SimilarImageClusters.gridQuery();
        assertTrue(review.ignoreSelection(List.of(5L),null,all,"run",epoch).isEmpty());
        var inherited=review.forLeaders(List.of(5L),all).get(0);
        assertTrue(inherited.ignored());
        assertThrows(IOException.class,()->review.stack(inherited,all));
        review.resetIgnored();
        all.filename="5.jpg";
        assertTrue(review.ignoreSelection(List.of(5L),null,all,"run",epoch).isEmpty());
        assertEquals(0,review.ignoredCount());
    }

    @Test public void projectionAndUndoDoNotReviveChangedReceipts()throws Exception{
        var p=review.previewUnignore(List.of(5L),null,ignored,"run",epoch);
        sql.execSQL("UPDATE similar_ignored_groups SET created_at=99 WHERE signature='1,2,5,6'");
        assertThrows(IOException.class,()->review.changeIgnore(p,false));
        review.undoIgnore(Map.of("1,2,5,6",30L));
        assertEquals(6,ignored.count(db));
        review.undoIgnore(Map.of("1,2,5,6",99L));
        assertEquals(Set.of(1L,2L,3L,4L),Set.copyOf(ignored.ids(db)));
        assertEquals(1,SimilarReview.pendingGroupCount(db));
    }
}
