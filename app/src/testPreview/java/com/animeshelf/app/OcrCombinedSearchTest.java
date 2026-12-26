package com.animeshelf.app;

import android.net.Uri;
import android.os.CancellationSignal;
import java.io.File;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static com.animeshelf.app.GlobalSearch.Category.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows=OcrAccessTest.Stat.class,instrumentedPackages="com.animeshelf.app")
public class OcrCombinedSearchTest {
    @Rule public TemporaryFolder files=new TemporaryFolder();
    private final FeatureSearchTest f=new FeatureSearchTest();
    private final CancellationSignal stop=f.stop;
    private static final String WORD="蓝发";
    private AppDatabase db;
    private OcrIndex index;
    private Models.MediaItem text,overlap,later;

    @Before public void setup() throws Exception {
        f.start();
        db=f.fixture.db;
        OcrIndex.clearAll(f.fixture.context);
        OcrAccessTest.Stat.inode=73;
        f.media(3);
        f.sql.execSQL("UPDATE media SET is_video=1,mime='video/mp4',name='clip.mp4' WHERE id=2");
        text=image("text.jpg");
        overlap=image("overlap.jpg");
        later=image("later.jpg");
        long tag=db.createTag(WORD);
        for(long id:new long[]{2,3,overlap.id})db.addTagToMedia(id,tag,"MANUAL",1);
        f.recognize(1,1,61);
        f.recognize(3,3,61);
        f.recognize((int)overlap.id,(int)overlap.id,61);
        index=OcrIndex.get(f.fixture.context);
        recognize(text);
        recognize(overlap);
    }

    @After public void close(){
        OcrAccessTest.Stat.opened=null;
        f.close();
        if(db!=null)OcrIndexTest.closeApp(org.robolectric.RuntimeEnvironment.getApplication());
    }

    private Models.MediaItem image(String name) throws Exception{
        File file=files.newFile(name).getCanonicalFile();
        Files.write(file.toPath(),new byte[]{1,2,3});
        var item=new Models.MediaItem();
        item.name=name;item.uri=Uri.fromFile(file).toString();item.path=file.getPath();
        item.mime="image/jpeg";item.size=file.length();item.dateModified=file.lastModified();
        item.id=db.upsertMedia(item);
        return item;
    }

    private void recognize(Models.MediaItem item) throws Exception{
        OcrAccessTest.Stat.opened=new File(item.path);
        String stamp=OcrAccess.check(f.fixture.context,item).stamp();
        index.put(item,stamp,false,false,List.of(new OcrSession.Line(0,"海报 · 蓝发 #00123",null)));
    }

    private SearchSpec all(){return f.request(WORD,IMAGE_TEXT,TAGS,MODEL_FEATURES);}

    @Test public void sevenUnionsDeduplicateBeforeApplyingSharedFiltersAndRetainTaggedVideo(){
        f.expect(f.request(WORD,IMAGE_TEXT),text.id,overlap.id);
        f.expect(f.request(WORD,TAGS),2L,3L,overlap.id);
        f.expect(f.request(WORD,MODEL_FEATURES),1L,3L,overlap.id);
        f.expect(f.request(WORD,IMAGE_TEXT,TAGS),2L,3L,text.id,overlap.id);
        f.expect(f.request(WORD,IMAGE_TEXT,MODEL_FEATURES),1L,3L,text.id,overlap.id);
        f.expect(f.request(WORD,TAGS,MODEL_FEATURES),1L,2L,3L,overlap.id);
        var q=all();
        f.expect(q,1L,2L,3L,text.id,overlap.id);
        f.sql.execSQL("UPDATE media SET rating=5 WHERE id IN (1,2,?)",new Object[]{text.id});
        f.sql.execSQL("UPDATE media SET favorite=1 WHERE id IN (2,?,?)",new Object[]{text.id,overlap.id});
        q.filters.put("rating","5");
        f.expect(q,1L,2L,text.id);
        q.filters.put("favorite","1");
        f.expect(q,2L,text.id);
        q.filters.put("untagged","1");
        f.expect(q,text.id);
    }

    @Test public void sourceRowsAndManagementSnapshotsOnlyShrinkAfterARecheck() throws Exception{
        var q=all();
        var prepared=FeatureSearch.prepare(db,q,stop,null);
        assertFalse(prepared.incomplete());
        assertArrayEquals(new long[]{text.id,overlap.id},prepared.ocrIds());
        assertEquals(Set.of(1L),prepared.exclusive(stop));
        var report=new SearchEvidence(db,q,BrowseIndexCache.revision(db),prepared,5);
        var summary=report.summary(stop,row->{});
        assertTrue(summary.overlap());
        assertEquals(3,summary.rows().size());
        var row=summary.rows().stream().filter(r->r.field()==IMAGE_TEXT).findFirst().orElseThrow();
        assertEquals(2,row.size());
        assertEquals("图片内文字",report.explain(text.id,stop));
        assertFalse(report.explain(overlap.id,stop).contains("00123"));
        recognize(later);
        OcrLookup.changed(f.fixture.context,false);
        var current=prepared.recheck(q,stop);
        assertFalse(current.raw(stop).contains(later.id));
        LibraryQuery all=GlobalSearch.snapshotSubset(db,current.raw(stop),stop,current.exclusive(stop),current);
        LibraryQuery ocr=report.open(row,stop);
        try{
            assertTrue(FeatureSearch.fixed(all));
            assertEquals(Set.of(text.id,overlap.id),new HashSet<>(ocr.ids(db)));
            assertEquals(Set.of(1L,2L,3L,text.id,overlap.id),new HashSet<>(all.ids(db)));
            index.remove(text.id);
            recognize(overlap); // Same ID and same text, different OCR revision.
            assertThrows(IllegalStateException.class,()->prepared.recheck(q,stop));
            FeatureSearch.prune(db,all.rule,stop);
            FeatureSearch.prune(db,ocr.rule,stop);
            assertTrue(ocr.ids(db).isEmpty());
            assertEquals(Set.of(1L,2L,3L,overlap.id),new HashSet<>(all.ids(db)));
            recognize(text);
            FeatureSearch.prune(db,all.rule,stop);
            assertEquals(Set.of(1L,2L,3L,overlap.id),new HashSet<>(all.ids(db)));
            assertTrue(q.raw(db,stop).containsAll(List.of(text.id,later.id)));
        }finally{
            GlobalSearch.discardSnapshot(db,all.rule);
            GlobalSearch.discardSnapshot(db,ocr.rule);
            report.release();
        }
    }

    @Test public void aNonMatchingStackCoverDoesNotBorrowTheMembersText(){
        f.sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,?,0,0)",
                new Object[]{later.id});
        f.sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(?,1,0),(?,1,1)",
                new Object[]{later.id,text.id});
        var q=f.request(WORD,IMAGE_TEXT);
        var hit=FeatureSearch.prepare(db,q,stop,null);
        var report=new SearchEvidence(db,q,BrowseIndexCache.revision(db),hit,2);
        assertEquals(SearchEvidence.STACK_SIBLING,report.explain(later.id,stop));
        assertEquals("图片内文字",report.explain(text.id,stop));
        assertEquals(Set.of(text.id,overlap.id),new HashSet<>(q.query().ids(db)));
        report.release();
        f.sql.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{text.id});
        f.expect(q,overlap.id);
        f.sql.execSQL("UPDATE media SET hidden=0 WHERE id=?",new Object[]{text.id});
        f.expect(q,overlap.id);
    }

    @Test public void replacedFileIsNotAnOcrHitAndCannotAuthorizeAnIncompleteSelection() throws Exception{
        Files.write(new File(text.path).toPath(),new byte[]{1,2,3,4});
        var q=all();
        var prepared=FeatureSearch.prepare(db,q,stop,null);
        assertTrue(prepared.incomplete());
        assertFalse(prepared.ocrNotice().isEmpty());
        assertArrayEquals(new long[]{overlap.id},prepared.ocrIds());
        assertEquals(Set.of(1L,2L,3L,overlap.id),new HashSet<>(prepared.raw(stop)));
        assertThrows(IllegalStateException.class,()->prepared.recheck(q,stop));
    }
}
