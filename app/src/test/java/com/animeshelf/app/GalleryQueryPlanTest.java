package com.animeshelf.app;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
public class GalleryQueryPlanTest {
    private final StackRepositoryTest library=new StackRepositoryTest();
    private AppDatabase db;
    private SQLiteDatabase sql;

    @Before public void prepare() throws Exception {
        library.prepare();
        db=library.db;
        sql=db.getWritableDatabase();
    }

    private long add(String name,long date) {
        return library.image(name+".jpg","A/",date,4,5,7).id;
    }

    private List<String> rows(String query,String[] args) {
        List<String> result=new ArrayList<>();
        try(IndexWindow index=IndexWindow.open(db,query,args,new CancellationSignal())) {
            CursorRows c=new CursorRows(index.rows);
            while(c.moveToNext())result.add(c.getLong(0)+"/"+c.getString(1)+"/"+c.getLong(2)+"/"+c.getInt(3));
        }
        return result;
    }

    @Test public void cursorFallbackAndSqliteRowsAgreeOnNullsAndLongs() {
        try (var cursor=new android.database.MatrixCursor(new String[]{"id","date","name"})) {
            cursor.addRow(new Object[]{Long.MAX_VALUE,null,"动漫"});
            cursor.addRow(new Object[]{2L,0L,null});
            CursorRows rows=new CursorRows(cursor);
            assertFalse(rows.singleWindow());
            assertRows(rows);
        }
        try(Cursor c=sql.rawQuery("SELECT 9223372036854775807,NULL,'动漫' UNION ALL SELECT 2,0,NULL",null)) {
            assertRows(new CursorRows(c));
        }
    }

    private static void assertRows(CursorRows rows) {
        assertEquals(2,rows.count);
        assertTrue(rows.moveToNext());
        assertEquals(Long.MAX_VALUE,rows.getLong(0));
        assertTrue(rows.isNull(1));
        assertEquals("动漫",rows.getString(2));
        assertTrue(rows.moveToNext());
        assertFalse(rows.isNull(1));
        assertEquals(0,rows.getLong(1));
        assertNull(rows.getString(2));
        assertFalse(rows.moveToNext());
    }

    private List<String> compare(LibraryQuery q,boolean split) {
        var where=q.where(db);
        var source=q.browse(where,true);
        String projection="m.id,m.date_modified,m.stack_id,cards.visible_count";
        String expected=source.select(projection)+" ORDER BY "+q.order();
        String actual=q.orderedIndexSql(where,source,projection);
        if(split)assertNotEquals(expected,actual);else assertEquals(expected,actual);
        String[] args=where.args.toArray(new String[0]);
        List<String> optimized=rows(actual,args);
        assertEquals(rows(expected,args),optimized);
        return optimized;
    }

    @Test public void splitPreservesTieBreakersTemporaryCoversReconciliationAndPrivacy() throws Exception {
        long a=add("a",20),b=add("b",10),c=add("c",20);
        long group=library.stacks.group(List.of(a,b,c),null);
        long hidden=add("hidden",100);
        long blocked=add("blocked",30);
        long missing=add("null",1);
        add("zero",0);add("earlier",-100);add("tie",20);
        sql.execSQL("UPDATE media SET date_modified=NULL WHERE id="+missing);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id IN("+b+","+hidden+")");
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                +"hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(?,'u','p','a','n','h','h.xmp','primary',0,0,'k')",new Object[]{blocked});
        LibraryQuery q=new LibraryQuery();q.foldStacks=true;
        for(String sort:List.of("date","oldest","modified"))for(boolean ascending:List.of(false,true)){
            q.sort=sort;q.ascending=ascending;
            var visible=compare(q,true);
            assertEquals(5,visible.size());
            assertTrue(visible.contains(a+"/20/"+group+"/2"));
            assertFalse(visible.stream().anyMatch(s->s.startsWith(blocked+"/")||s.startsWith(hidden+"/")));
        }
        sql.execSQL("INSERT OR IGNORE INTO stack_reconcile(stack_id) VALUES("+group+")");
        assertEquals(6,compare(q,true).size());
        q.mode="folder";q.folder="A";
        compare(q,false);
    }

    @Test public void directCoverProjectionUsesOnlyTheWinningRowsIncludingNullAndNegativeDates() throws Exception {
        var q=new LibraryQuery();
        q.foldStacks=true;
        for (int i=0;i<16;i++) {
            long a=add("a"+i,101), b=add("b"+i,102), c=add("c"+i,103);
            long group=library.stacks.group(List.of(a,b,c),null);
            sql.execSQL("UPDATE media_stacks SET cover_media_id=? WHERE id=?",new Object[]{c,group});
            sql.execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{
                    switch(i%4){case 0->null;case 1->Long.MIN_VALUE;case 2->0L;default->Long.MAX_VALUE;},a});
            sql.execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{i%4==2?-1:101,b});
            sql.execSQL("UPDATE media SET hidden=? WHERE id=?",new Object[]{i%2==0?1:0,c});
            if(i>=12) sql.execSQL("INSERT OR IGNORE INTO stack_reconcile(stack_id) VALUES(?)",new Object[]{group});
        }
        for(boolean ascending:List.of(false,true)) {
            q.ascending=ascending;
            assertFalse(compare(q,true).isEmpty());
        }
        var where=q.where(db);
        var plan=q.orderedIndexSql(where,q.browse(where,true),"m.id,m.date_modified,m.stack_id,cards.visible_count");
        assertTrue(plan.contains("representative_time"));
        assertFalse(plan.contains("CROSS JOIN media m"));
    }

    @Test public void sparsePlanPreservesScopeAfterEditsWithoutMaterializingCandidateIds() {
        long a=add("a",1),b=add("b",2),c=add("c",3);
        long common=db.createTag("发色"),rare=db.createTag("角色"),excluded=db.createTag("不展示");
        for(long id:List.of(a,b,c))db.addTagToMedia(id,common,"MANUAL",1);
        db.addTagToMedia(c,rare,"MANUAL",1);
        db.addTagToMedia(a,excluded,"MANUAL",1);
        var spec=new SearchSpec();spec.fold=false;
        spec.filters.put("tag:"+common,"发色");
        spec.filters.put("tag:"+rare,"角色");
        spec.filters.put("exclude:"+excluded,"不展示");
        var query=spec.query();
        var plan=query.where(db);
        assertTrue(plan instanceof GlobalSearch.IdFilter);
        assertTrue(plan.where,plan.where.contains("mt.media_id=m.id"));
        assertEquals(List.of(c),query.ids(db));
        db.addTagToMedia(a,rare,"MANUAL",1);
        db.addTagToMedia(b,rare,"MANUAL",1);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+c);
        try(Cursor matches=sql.rawQuery("SELECT m.id FROM "+GlobalSearch.mediaSource(plan)+" WHERE "+plan.where,
                plan.args.toArray(new String[0]))) {
            assertEquals(1,matches.getCount());assertTrue(matches.moveToFirst());assertEquals(b,matches.getLong(0));
        }
        var album=new LibraryQuery();
        album.mode="smart";album.rule=spec.rule(db,true).toJson();
        assertEquals(query.ids(db),album.ids(db));
        assertEquals(List.of(b),album.ids(db));
        assertTrue(album.where(db) instanceof GlobalSearch.IdFilter);
        spec.filters.put("any","1");
        assertFalse(spec.query().where(db) instanceof GlobalSearch.IdFilter);
    }

    @Test public void compoundTreeKeepsNegationGroupingAndMissingReferences() {
        long a=add("a",1),b=add("b",2),c=add("c",3);
        long x=db.createTag("x"),y=db.createTag("y");
        db.addTagToMedia(b,x,"MANUAL",1);
        db.addTagToMedia(b,y,"MANUAL",1);
        db.addTagToMedia(a,y,"MANUAL",1);
        var tree=new SmartRule();
        tree.conditions.add(new SmartRule.Condition("tagId","eq",""+y));
        tree.conditions.add(new SmartRule.Condition("tagId","eq",""+x));
        var spec=new SearchSpec();spec.fold=false;spec.advanced=tree.toJson();
        assertEquals(List.of(b),spec.query().ids(db));
        tree.not=true;
        spec.advanced=tree.toJson();
        assertFalse(spec.query().where(db) instanceof GlobalSearch.IdFilter);
        assertEquals(List.of(c,a),spec.query().ids(db));
        tree.not=false;tree.match="any";
        spec.advanced=tree.toJson();
        assertEquals(List.of(b,a),spec.query().ids(db));
        db.deleteTag(x);
        assertThrows(IllegalArgumentException.class,()->spec.query().ids(db));
    }

    @Test public void denseTagsKeepTheIndexedPlanAndBindingOrder() {
        long x=db.createTag("x"),y=db.createTag("y");
        sql.execSQL("WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<2100)"
                +" INSERT INTO media(id,uri,name,date_modified) SELECT i,'content://dense/'||i,'a'||i,i FROM n");
        sql.execSQL("INSERT INTO media_tags(media_id,tag_id) SELECT id,"+x+" FROM media");
        sql.execSQL("INSERT INTO media_tags(media_id,tag_id) SELECT id,"+y+" FROM media WHERE id<2100");
        var spec=new SearchSpec();spec.fold=false;
        spec.filters.put("tag:"+x,"x");spec.filters.put("tag:"+y,"y");
        var plan=spec.query().where(db);
        assertFalse(plan instanceof GlobalSearch.IdFilter);
        assertTrue(plan.where.contains("HAVING COUNT(*)=2"));
        assertEquals(List.of(""+x,""+y),plan.args);
        List<Long> expected=java.util.stream.LongStream.range(1,2100).map(i->2100-i).boxed().toList();
        assertEquals(expected,spec.query().ids(db));
        SmartRule repeated=new SmartRule();
        repeated.conditions.add(new SmartRule.Condition("tagId","eq",""+x));
        repeated.conditions.add(new SmartRule.Condition("tagId","eq",""+x));
        repeated.conditions.add(new SmartRule.Condition("tagId","eq",""+y));
        spec.filters.clear();spec.advanced=repeated.toJson();
        assertEquals(List.of(""+x,""+x,""+y),spec.query().where(db).args);
        assertEquals(expected,spec.query().ids(db));
        var many=new SmartRule.Condition("tag","allTags",SmartTagRules.value(List.of(1L,2L,3L,4L,5L,6L,7L,8L,9L)));
        assertTrue(SmartTagRules.sql(many).where.contains("HAVING COUNT(*)=9"));
    }

    @Test public void leadingWindowUsesAllMembersAndNeverSubstitutesTheFirstVisibleRow() throws Exception {
        long old=add("outside",10);
        for (int n=1;n<=12;n++)add("single"+n,100+n);
        long a=add("a",500),b=add("b",500),c=add("c",600);
        long group=library.stacks.group(List.of(old,a,b,c),null);
        var spec=new SearchSpec();spec.filters.put("type","image");
        LibraryQuery query=spec.query();
        var plan=(SearchPrefix)query.indexScope(db,true);
        var prefix=plan.read(db,query,true,2);
        assertNotNull(prefix);
        List<Models.MediaItem> truth=query.page(db,0,2);
        assertEquals(2,truth.size());
        assertArrayEquals(truth.stream().mapToLong(m->m.id).toArray(),prefix.ids());
        assertTrue(prefix.cards().isEmpty());
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+old);
        prefix=plan.read(db,query,true,2);
        assertArrayEquals(query.page(db,0,2).stream().mapToLong(m->m.id).toArray(),prefix.ids());
        assertEquals(new StackSelection.Card(group,3),prefix.cards().get(a));
        assertNull(plan.read(db,query,true,40));
        query.ascending=true;
        assertArrayEquals(query.page(db,0,2).stream().mapToLong(m->m.id).toArray(),plan.read(db,query,true,2).ids());
        query.searchSignal=new CancellationSignal();
        query.searchSignal.cancel();
        assertThrows(OperationCanceledException.class,()->plan.read(db,query,true,2));
    }

    @Test public void broadPositiveTagProbesStopAtTheStackLimit() {
        long tag=db.createTag("常用");
        sql.execSQL("WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<2100)"
                +" INSERT INTO media(id,uri,name,date_modified) SELECT i,'content://dense/'||i,'a'||i,i FROM n");
        sql.execSQL("INSERT INTO media_tags(media_id,tag_id) SELECT id,"+tag+" FROM media");
        var spec=new SearchSpec();spec.filters.put("tag:"+tag,"常用");
        LibraryQuery query=spec.query();
        var plan=(SearchPrefix)query.indexScope(db,true);
        assertArrayEquals(new long[]{2100L,2099L},plan.read(db,query,false,2).ids());
        sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,1,0,0)");
        sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) SELECT id,1,id FROM media");
        assertNull(plan.read(db,query,true,1));
        assertEquals(List.of(1L),query.ids(db));
    }

    @Test public void pendingBadgeOnlyCountsMembersOfThePendingGallery() {
        LibraryQuery pending=new LibraryQuery();pending.filter="pending";
        assertEquals(0L,LibraryQuery.pendingHomeCount(db));
        for(int i=1;i<=7;i++){
            long id=add("photo"+i,i);
            sql.execSQL("INSERT OR REPLACE INTO sidecar_jobs(media_id,status) VALUES(?,?)",
                    new Object[]{id,i==7?"SAVED":i==6?"CONFLICT":"PENDING"});
            if(i<=4)sql.execSQL("UPDATE media SET "+List.of("hidden","offline","excluded","deleted").get(i-1)+"=1 WHERE id="+id);
        }
        assertEquals(2,pending.count(db));
        assertEquals(pending.count(db),LibraryQuery.pendingHomeCount(db));
    }

    @Test public void indexUpgradeIsIdempotentAndCancellationDoesNotPoisonOtherReads() {
        long id=add("keep",2);
        sql.execSQL("DROP INDEX idx_media_live_modified");
        sql.execSQL("CREATE INDEX idx_media_live_modified ON media(deleted,excluded,offline,date_modified DESC,id DESC)");
        sql.execSQL("DROP INDEX idx_media_stack");
        sql.execSQL("CREATE INDEX idx_media_stack ON media(stack_id) WHERE stack_id>0");
        LibrarySchema.ensureBrowseIndexes(sql);
        List<String> columns=new ArrayList<>();
        try (Cursor c=sql.rawQuery("PRAGMA index_info(idx_media_live_modified)",null)) {
            while(c.moveToNext())columns.add(c.getString(2));
        }
        assertEquals(List.of("deleted","excluded","offline","date_modified","id","hidden"),columns);
        columns.clear();
        try (Cursor c=sql.rawQuery("PRAGMA index_info(idx_media_stack)",null)) {
            while(c.moveToNext())columns.add(c.getString(2));
        }
        assertEquals(List.of("stack_id","deleted","excluded","offline","hidden","date_modified"),columns);
        long version=DatabaseUtils.longForQuery(sql,"PRAGMA schema_version",null);
        LibrarySchema.ensureBrowseIndexes(sql);
        assertEquals(version,DatabaseUtils.longForQuery(sql,"PRAGMA schema_version",null));
        CancellationSignal stop=new CancellationSignal();stop.cancel();
        assertThrows(OperationCanceledException.class,()->{
            try(IndexWindow scan=IndexWindow.open(db,"SELECT id FROM media",null,stop)){scan.rows.getCount();}
        });
        assertEquals(List.of(id),new LibraryQuery().ids(db));
    }
}
