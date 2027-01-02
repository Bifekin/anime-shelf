package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.provider.DocumentsContract;
import com.animeshelf.app.hidden.HiddenPrefs;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.util.ReflectionHelpers;
import static com.animeshelf.app.LibraryInsights.Bucket.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows=TrashDeletionTest.PermissionEnvironment.class)
public class LibraryInsightsTest {
    static final Instant NOW=Instant.parse("2027-01-05T00:00:00Z");
    static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private final LibraryDatabaseTest library=new LibraryDatabaseTest();
    private AppDatabase db;
    private SQLiteDatabase sql;
    private Application app;

    @Before public void setup() throws Exception {
        library.setup();db=library.db;sql=db.getWritableDatabase();app=(Application)library.context;
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
    }

    @After public void close(){
        if(HiddenPrefs.showHiddenInApp())toggleHidden();
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        library.close();
    }

    static void toggleHidden(){ReflectionHelpers.callStaticMethod(HiddenPrefs.class,"toggle");}

    private void add(long id,boolean video,long bytes,long date){
        String uri="content://media/external_primary/"+(video?"video":"images")+"/media/"+id;
        sql.execSQL("INSERT INTO media(id,uri,name,is_video,size,date_collected,folder_key) VALUES(?,?,?,?,?,?,'A')",
                new Object[]{id,uri,"sample"+id+(video?".mp4":".png"),video?1:0,bytes,date});
    }

    private LibraryInsights.Snapshot read(){
        return LibraryInsights.read(db,NOW,ZONE,new CancellationSignal());
    }

    private void matches(LibraryInsights.Snapshot data,LibraryInsights.Bucket key,Long... ids){
        LibraryQuery query=LibraryQuery.parse(data.query(key).json());
        query.foldStacks=true;
        assertFalse(query.canFoldStacks());
        assertEquals(key.name(),ids.length,data.count(key));
        assertEquals(key.name(),ids.length,query.count(db));
        assertEquals(key.name(),Set.of(ids),new HashSet<>(query.ids(db)));
    }

    @Test public void countsFilesOnceAcrossTagsAlbumsAndOverlappingStatus() {
        add(1,false,5_000_000_000L,0);
        add(2,true,700,0);
        add(3,false,0,0);
        add(4,false,-1,0);
        add(5,false,700,0);
        add(6,false,600,0);
        for(int star=1;star<6;star++)db.setRating(star+1,star);
        db.setFavorite(2,true);
        db.addTagToMedia(1,"青空","MANUAL",1);
        db.addTagToMedia(1,"风景","MANUAL",1);
        db.addTagToMedia(2,"风景","MANUAL",1);
        db.addToAlbum(db.createAlbum("甲",null,false,null),List.of(1L,2L));
        db.addToAlbum(db.createAlbum("乙",null,false,null),List.of(1L,2L));
        sql.execSQL("UPDATE media SET analyzed=1 WHERE id=3");
        sql.execSQL("UPDATE sidecar_jobs SET status=CASE media_id WHEN 1 THEN 'FAILED' WHEN 2 THEN 'CONFLICT'"
                +" WHEN 3 THEN 'WAITING_FILE' WHEN 4 THEN 'PENDING' ELSE 'SAVED' END");
        var data=read();
        matches(data,ALL,1L,2L,3L,4L,5L,6L);
        matches(data,IMAGES,1L,3L,4L,5L,6L);
        matches(data,VIDEOS,2L);
        matches(data,SIZE_UNKNOWN,3L,4L);
        assertEquals(5_000_001_300L,data.imageBytes);
        assertEquals(700,data.videoBytes);
        assertEquals(5_000_002_000L,data.bytes());
        matches(data,TAGGED,1L,2L);
        matches(data,UNTAGGED,3L,4L,5L,6L);
        matches(data,FAVORITES,2L);
        matches(data,UNRATED,1L);
        matches(data,ONE,2L);matches(data,TWO,3L);matches(data,THREE,4L);
        matches(data,FOUR,5L);matches(data,FIVE,6L);
        matches(data,UNSAVED,1L,2L,3L,4L);
        matches(data,FAILED,1L);matches(data,CONFLICT,2L);matches(data,PENDING,3L,4L);
    }

    @Test public void cachedModelCandidatesAloneDoNotTagTheFileOrCreateXmpWork() throws Exception {
        var photo=library.media("candidate.png");
        var store=new AssistStore(db);
        store.start("insight-check","selection");
        assertTrue(store.cache(photo,"digest",new byte[]{1},new byte[]{2},"insight-check"));
        assertEquals(1,library.scalar("SELECT COUNT(*) FROM "+AssistEngine.HARUKA.table+"_candidates"));
        var data=read();
        matches(data,UNTAGGED,photo.id);
        matches(data,TAGGED);
        matches(data,UNSAVED);
        assertTrue(db.getTagsForMedia(photo.id).isEmpty());
    }

    @Test public void annualCountsRespectLocalNewYearVisibilityAndTheRefreshInstant(){
        long jan=Instant.parse("2026-12-31T16:00:00Z").toEpochMilli();
        long earliest=Instant.parse("2017-12-31T16:00:00Z").toEpochMilli();
        long[] dates={earliest-1,earliest,jan-1,jan,NOW.toEpochMilli(),NOW.toEpochMilli()+1,0,jan};
        for(int i=0;i<dates.length;i++)add(i+1,false,1,dates[i]);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=8");
        for(var span:LibraryInsights.Span.values()){
            if(!span.annual())continue;
            var report=LibraryInsights.read(db,NOW,ZONE,new CancellationSignal(),span);
            assertEquals(span.bins,report.periods.size());
            for(var entry:report.periods){
                Set<Long> expected=switch(entry.month().getYear()){
                    case 2018 -> Set.of(2L);
                    case 2026 -> Set.of(3L);
                    case 2027 -> Set.of(4L,5L);
                    default -> Set.of();
                };
                assertEquals(expected.size(),entry.count());
                assertEquals(expected,new HashSet<>(LibraryQuery.parse(report.query(entry).json()).ids(db)));
            }
            matches(report,TIME_UNKNOWN,7L);
        }
        var west=LibraryInsights.read(db,NOW,ZoneId.of("America/Los_Angeles"),new CancellationSignal(),LibraryInsights.Span.THREE);
        assertEquals(2,west.periods.get(1).count());
        assertEquals(1,west.periods.get(2).count());
    }

    @Test public void twelveLocalMonthsAreHalfOpenAndNeverClampHistoryOrFuture(){
        long jan=Instant.parse("2026-12-31T16:00:00Z").toEpochMilli();
        long start=Instant.parse("2026-01-31T16:00:00Z").toEpochMilli();
        long now=NOW.toEpochMilli();
        long[] dates={start-1,start,jan-1,jan,now,now+1,now+40L*86400000,0,-1,LibrarySchema.MAX_MEDIA_TIME+1};
        for(int i=0;i<dates.length;i++)add(i+1,false,1,dates[i]);
        var data=read();
        assertEquals(12,data.periods.size());
        assertEquals(YearMonth.of(2026,2),data.periods.get(0).month());
        assertEquals(YearMonth.of(2027,1),data.periods.get(11).month());
        for(int i=0;i<12;i++){
            var m=data.periods.get(i);
            Set<Long> expected=switch(i){
                case 0->Set.of(2L);case 10->Set.of(3L);case 11->Set.of(4L,5L);default->Set.of();
            };
            assertEquals(expected.size(),m.count());
            assertEquals(expected,new HashSet<>(LibraryQuery.parse(data.query(m).json()).ids(db)));
        }
        matches(data,TIME_UNKNOWN,8L,9L,10L);
        assertEquals(10,data.count(ALL));
        var west=LibraryInsights.read(db,NOW,ZoneId.of("America/Los_Angeles"),new CancellationSignal());
        assertEquals(1,west.periods.get(11).count());
        assertEquals(2,west.periods.get(10).count());
        assertEquals(Set.of(3L,4L),new HashSet<>(west.query(west.periods.get(10)).ids(db)));
    }

    @Test public void filtersEveryMemberBeforeCountingStacksAndNeverRevealsPrivateItems(){
        for(int i=1;i<=11;i++)add(i,false,i,0);
        sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,1,0,0),(2,4,0,0),(3,6,0,0),(4,10,0,0)");
        sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id) VALUES(1,1),(2,1),(3,1),(4,2),(5,2),(6,3),(7,3),(10,4),(11,4)");
        sql.execSQL("UPDATE media SET hidden=1 WHERE id IN(2,6)");
        sql.execSQL("UPDATE media SET deleted=1 WHERE id=8");
        sql.execSQL("UPDATE media SET excluded=1 WHERE id=5");
        sql.execSQL("UPDATE media SET offline=1 WHERE id=7");
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                +"hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(9,'','','','','','','',1,0,'')");
        sql.execSQL("INSERT INTO stack_reconcile VALUES(4)");
        var clean=read();
        assertEquals(2,clean.stacks);
        matches(clean,STACKED,1L,3L,4L);
        matches(clean,ALL,1L,3L,4L,10L,11L);
        assertEquals(29,clean.bytes());
        LibraryQuery before=clean.query(ALL);
        toggleHidden();
        assertFalse(clean.gate.current(db));
        assertEquals(5,before.count(db));
        var shown=read();
        matches(shown,ALL,1L,2L,3L,4L,6L,10L,11L);
        matches(shown,STACKED,1L,2L,3L,4L,6L);
        assertEquals(3,shown.stacks);
        toggleHidden();
        assertFalse(shown.gate.current(db));
        assertEquals(5,shown.query(ALL).count(db));
    }

    @Test public void rechecksImageAndVideoGrantsAndRejectsInvalidUris() throws Exception {
        add(1,false,10,0);add(2,true,20,0);
        add(3,false,30,0);add(4,false,40,0);add(5,false,50,0);
        sql.execSQL("UPDATE media SET uri=uri||'?other=1' WHERE id=3");
        sql.execSQL("UPDATE media SET uri='file:///storage/emulated/0/A.png' WHERE id=4");
        sql.execSQL("UPDATE media SET uri='content://else/tree/root/document/root%2Fa' WHERE id=5");
        var local=library.media("private.png");
        var data=read();
        matches(data,ALL,1L,2L,local.id);
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        assertFalse(data.gate.current(db));
        matches(read(),ALL,2L,local.id);
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_VIDEO);
        matches(read(),ALL,local.id);
        TrashDeletionTest.PermissionEnvironment.allowed=true;
        matches(read(),ALL,1L,2L,4L,local.id);
    }

    @Test public void onlyReadableTreeDocumentsContributeAndTheGrantCanBeRevoked(){
        Uri tree=DocumentsContract.buildTreeDocumentUri("photos","primary:Art");
        Uri other=DocumentsContract.buildTreeDocumentUri("other","primary:Art");
        for(int id=1;id<=5;id++)add(id,false,100,0);
        String[] documents={"primary:Art/a.png","primary:Artist/b.png","primary:Art/c.png","primary:Art/../secret.png"};
        for(int i=0;i<4;i++){
            Uri doc=DocumentsContract.buildDocumentUriUsingTree(i==2?other:tree,documents[i]);
            sql.execSQL("UPDATE media SET uri=? WHERE id=?",new Object[]{doc.toString(),i+1});
        }
        var resolver=app.getContentResolver();
        resolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        var allowed=read();
        matches(allowed,ALL,1L,5L);
        assertEquals(200,allowed.bytes());
        resolver.releasePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        matches(read(),ALL,5L);
        assertEquals(List.of(5L),allowed.query(ALL).ids(db));
    }

    static final class Selection extends ContentProvider {
        int queries;
        int first=2;
        boolean unavailable,evensOnly;
        Runnable beforeReply;
        @Override public boolean onCreate(){return true;}
        @Override public Cursor query(Uri uri,String[] projection,String where,String[] args,String sort){
            assertTrue(args.length<=256);queries++;
            if(unavailable)return null;
            if(beforeReply!=null){
                var edit=beforeReply;beforeReply=null;edit.run();
            }
            MatrixCursor result=new MatrixCursor(new String[]{"_id"});
            for(String key:args){
                int id=Integer.parseInt(key);
                if(evensOnly?id%2==0:(id==first||id==260||id==519))result.addRow(new Object[]{id});
            }
            return result;
        }
        @Override public String getType(Uri uri){return null;}
        @Override public Uri insert(Uri uri,ContentValues row){throw new AssertionError();}
        @Override public int delete(Uri uri,String where,String[] args){throw new AssertionError();}
        @Override public int update(Uri uri,ContentValues row,String where,String[] args){throw new AssertionError();}
    }

    static Selection select(Application app){
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        Selection media=new Selection();
        ShadowContentResolver.registerProviderInternal("media",media);
        return media;
    }

    @Test public void samePermissionFlagsWithDifferentSelectedIdsAndOneProviderCallPerPage(){
        for(int i=1;i<=520;i++)add(i,i==520,10,0);
        var media=select(app);
        var data=read();
        assertEquals(4,media.queries);
        matches(data,ALL,2L,260L,519L);
        assertEquals(30,data.bytes());
        var old=data.query(ALL);
        media.first=3;
        assertEquals(Set.of(3L,260L,519L),new HashSet<>(old.ids(db)));
        matches(read(),ALL,3L,260L,519L);
        assertFalse(LibraryInsights.readablePage(db,List.of(db.getMedia(2)),new CancellationSignal()));
        assertTrue(new StackRepository(db).selected(List.of(2L),old).isEmpty());
    }

    @Test public void selectedPhotosCrossThePageBoundaryWithoutDuplicateOrExpandedResults(){
        sql.beginTransaction();
        try{
            for(int i=1;i<=600;i++)add(i,false,i,1000);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        var media=select(app);media.evensOnly=true;
        var data=read();
        assertEquals(300,data.count(ALL));
        assertEquals(3,media.queries);
        assertEquals(90300,data.bytes());
        LibraryQuery scope=LibraryQuery.parse(data.query(ALL).json());
        var first=scope.page(db,0,240);
        var second=scope.pageAfter(db,scope.cursorFor(first.get(239)),240);
        assertEquals(240,first.size());
        assertEquals(60,second.size());
        for(int i=0;i<300;i++)
            assertEquals(600-2L*i,(i<240?first.get(i):second.get(i-240)).id);
        scope.filename="sample60";
        assertEquals(Set.of(60L,600L),new HashSet<>(scope.ids(db)));
    }

    @Test public void retryRechecksReplacedRowsAndDropsResultsAfterHiddenToggle(){
        add(2,false,300,1);
        var selection=select(app);
        selection.beforeReply=()->sql.execSQL("UPDATE media SET uri='content://media/external_primary/images/media/33' WHERE id=2");
        matches(read(),ALL);
        selection.beforeReply=LibraryInsightsTest::toggleHidden;
        assertThrows(IllegalStateException.class,this::read);
    }

    @Test public void stackActionsNeverPullInAnUnselectedFileFromAnotherBucket()throws Exception{
        var a=library.media("one.png");var b=library.media("outside.png");var c=library.media("two.png");
        var repo=new StackRepository(db);
        long stack=repo.group(List.of(a.id,b.id),null);
        db.setFavorite(a.id,true);
        db.setFavorite(c.id,true);
        var scope=read().query(FAVORITES);
        var visible=List.of(a.id,c.id);
        assertEquals(Set.copyOf(visible),new HashSet<>(scope.ids(db)));
        assertThrows(java.io.IOException.class,()->repo.group(visible,scope));
        var partial=assertThrows(java.io.IOException.class,()->StackConvergeCoordinator.plan(app,visible,scope));
        assertTrue(partial.getMessage(),partial.getMessage().contains("未完整选中"));
        assertEquals(2,StackRepository.memberCount(sql,stack));
        assertEquals(0,db.getMedia(c.id).stackId);
        assertEquals(2,repo.selected(List.of(a.id,b.id,c.id),scope).size());
        var target=new StackRepository.MemberTarget(stack,0,null,2,FileJobs.epoch(app),HiddenPrefs.visibilityRevision());
        assertThrows(java.io.IOException.class,()->repo.removeMembers(List.of(a.id),scope,target));
        assertEquals(2,StackRepository.memberCount(sql,stack));
        db.setFavorite(b.id,true);
        scope.filename="one";
        assertEquals(List.of(a.id),repo.selected(List.of(a.id,b.id,c.id),scope).stream().map(m->m.id).toList());
        scope.filename="";
        assertTrue(repo.group(List.of(a.id,b.id,c.id),scope)>0);
        matches(read(),STACKED,a.id,b.id,c.id);
        var after=new StackRepository.MemberTarget(db.getMedia(a.id).stackId,0,null,3,FileJobs.epoch(app),HiddenPrefs.visibilityRevision());
        repo.removeMembers(List.of(a.id),scope,after);
        matches(read(),STACKED,b.id,c.id);
    }

    @Test public void emptyAndEditsRereadCurrentRowsAndCancellationStops(){
        var empty=read();
        assertEquals(0,empty.count(ALL));
        assertEquals(0,empty.bytes());
        assertEquals(12,empty.periods.size());
        add(1,false,300,0);
        matches(read(),UNTAGGED,1L);
        db.addTagToMedia(1,"sea","MANUAL",1);
        db.setFavorite(1,true);
        matches(read(),FAVORITES,1L);matches(read(),UNTAGGED);
        sql.execSQL("DELETE FROM media WHERE id=1");
        matches(read(),ALL);
        var cancel=new CancellationSignal();cancel.cancel();
        assertThrows(OperationCanceledException.class,()->LibraryInsights.read(db,NOW,ZONE,cancel));
        assertThrows(IllegalArgumentException.class,()->LibraryInsights.condition("public:bad"));
        assertThrows(IllegalArgumentException.class,()->LibraryInsights.condition("visible:month:1:2 OR 1"));
    }
}
