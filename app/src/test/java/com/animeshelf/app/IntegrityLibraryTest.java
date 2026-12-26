package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

import com.animeshelf.app.Integrity.*;
import com.animeshelf.app.hidden.HiddenPrefs;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import java.io.File;
import java.util.*;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class IntegrityLibraryTest {
    private final LibraryDatabaseTest f = new LibraryDatabaseTest();
    private final CancellationSignal stop = new CancellationSignal();
    private SQLiteDatabase sql;
    private IntegrityLibrary lib;

    @Before public void setup() throws Exception {
        f.setup();
        sql = f.db.getWritableDatabase();
        lib = new IntegrityLibrary(f.context, new Control() {
            public CancellationSignal signal() { return stop; }
            public void check() { stop.throwIfCanceled(); }
        });
    }

    @After public void close() { f.close(); }

    // These originals deliberately do not exist. Scope selection and quick review use no file probes.
    private long add(String folder, String name) {
        File file = new File(new File(f.directory, folder), name);
        ContentValues v = new ContentValues();
        v.put("uri", file.toURI().toASCIIString());
        v.put("path", file.getAbsolutePath());
        v.put("name", name);
        v.put("relative_path", folder + "/");
        v.put("folder_key", folder);
        v.put("sidecar_key", LibrarySchema.key("primary", folder, name));
        return sql.insertOrThrow("media", null, v);
    }

    private static Scope album(long id) {
        return new Scope(Kind.ALBUM, Long.toString(id), false, null, "相册");
    }

    private static Scope picks(long... ids) {
        return new Scope(Kind.PICKS, "", false, ids, "选区");
    }

    private List<String> issues(Scope scope) {
        var result = new ArrayList<String>();
        lib.relations(scope, (id, message) -> result.add(message));
        return result;
    }

    @Test public void scopeIsPrivateEvenWhenGalleryShowsHiddenAndOfflineIsCountedSeparately() throws Exception {
        var flag = HiddenPrefs.class.getDeclaredField("showHidden");
        flag.setAccessible(true);
        boolean old = flag.getBoolean(null);
        flag.setBoolean(null, true);
        try {
            long a = add("共同","visible.jpg"), b=add("共同","hidden.jpg"), c=add("藏","only.jpg");
            long d = add("离线","offline.jpg"), e=add("共同","excluded.jpg"), g=add("共同","trash.jpg");
            long h = add("等待隐藏","transition.png");
            sql.execSQL("UPDATE media SET hidden=1 WHERE id IN (?,?)", new Object[]{b,c});
            sql.execSQL("UPDATE media SET offline=1 WHERE id=?", new Object[]{d});
            sql.execSQL("UPDATE media SET excluded=1 WHERE id=?", new Object[]{e});
            sql.execSQL("UPDATE media SET deleted=1 WHERE id=?", new Object[]{g});
            sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                    + "hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(?,'','','','','','','',1,0,'')",
                    new Object[]{h});
            long[] all = lib.freeze(Scope.all());
            assertArrayEquals(new long[]{a,d}, all);
            assertEquals(2, lib.rows(new long[]{a,b,c,d,e,g,h}).size());
            assertTrue(lib.rows(all).get(d).offline());
            List<Choice> folders = lib.choices(Kind.FOLDER, "", 0);
            assertEquals(1,folders.size());
            assertEquals("primary|共同",folders.get(0).key());
            assertEquals(1,lib.choices(Kind.PICKS, "", 0).size());
            assertEquals(Set.of(a),lib.tags(new long[]{a,b,c,d,e,g,h}).keySet());
            assertTrue(issues(Scope.all()).isEmpty());
        } finally { flag.setBoolean(null, old); }
    }

    @Test public void parentFolderSelectionDoesNotIncludeSiblingsOrEscapeVolume() {
        long a=add("画集_%","a.png"), b=add("画集_%/作品/差分","b.png");
        add("画集_%2","c.png");
        add("画集XX","d.png");
        long other=add("画集_%","other.png");
        sql.execSQL("UPDATE media SET volume='other' WHERE id=?", new Object[]{other});
        assertArrayEquals(new long[]{a},lib.freeze(new Scope(Kind.FOLDER,"primary|画集_%",false,null,"")));
        long[] nested=lib.freeze(new Scope(Kind.FOLDER,"primary|画集_%",true,null,""));
        Arrays.sort(nested);
        assertArrayEquals(new long[]{a,b},nested);
        assertTrue(lib.choices(Kind.FOLDER,"作品",0).stream().anyMatch(it->it.key().equals("primary|画集_%/作品")));
        assertArrayEquals(new long[]{b},lib.freeze(new Scope(Kind.FOLDER,"primary|画集_%/作品",true,null,"")));
    }

    @Test public void boundedChoicesAndManyPickedDirectoriesAreReadOnlyAndDeduplicated() {
        long[] ids = new long[520];
        sql.beginTransaction();
        try {
            for(int i=0;i<513;i++) ids[i]=add("插画/"+(i%13), i+".png");
            for(int i=513;i<ids.length;i++) ids[i]=ids[0];
            sql.setTransactionSuccessful();
        } finally { sql.endTransaction(); }
        int before=f.scalar("SELECT total_changes()");
        assertEquals(14,lib.choices(Kind.FOLDER,"",0).size());
        var page0=lib.choices(Kind.PICKS,"",0);
        var page1=lib.choices(Kind.PICKS,"",1);
        assertEquals(101,page0.size());
        assertEquals(page0.get(100),page1.get(0));
        assertEquals(13,lib.choices(Kind.PICKS,"",5).size());
        long[] freeze=lib.freeze(picks(ids));
        assertEquals(513,freeze.length);
        assertEquals(513,lib.rows(freeze).size());
        assertEquals(513,lib.tags(freeze).size());
        assertTrue(issues(Scope.all()).isEmpty());
        assertEquals(before,f.scalar("SELECT total_changes()"));
        assertEquals(0,f.scalar("SELECT count(*) FROM scope_roots"));
        assertEquals(0,f.scalar("SELECT count(*) FROM scope_definitions"));
        assertEquals(0,f.scalar("SELECT count(*) FROM folder_stats_cache"));
        stop.cancel();
        assertThrows(OperationCanceledException.class,()->lib.freeze(Scope.all()));
    }

    @Test public void legalZeroResultsAndUnresolvedReferencesStayDistinct() {
        long visible=add("A","file.png");
        long ordinary=f.db.createAlbum("普通",null,false,null);
        long smart=f.db.createAlbum("仅收藏",null,true,"{\"favorite\":true}");
        assertEquals(0,lib.freeze(album(ordinary)).length);
        assertEquals(0,lib.freeze(album(smart)).length);
        assertTrue(issues(Scope.all()).isEmpty());
        f.db.setFavorite(visible,true);
        assertArrayEquals(new long[]{visible},lib.freeze(album(smart)));
        sql.execSQL("UPDATE albums SET rule_json=? WHERE id=?", new Object[]{
                "{\"conditions\":[{\"field\":\"albumRef\",\"op\":\"eq\",\"value\":\""+smart+"\"}]}",smart});
        assertFalse(issues(album(smart)).isEmpty());
        assertThrows(IllegalArgumentException.class,()->lib.freeze(album(smart)));
        sql.execSQL("UPDATE albums SET rule_json=? WHERE id=?",new Object[]{"{\"tagId\":98765}",smart});
        assertFalse(issues(Scope.all()).isEmpty());
        assertTrue(issues(picks(visible)).isEmpty());
        sql.execSQL("UPDATE albums SET cover_media_id=123456 WHERE id=?",new Object[]{ordinary});
        assertFalse(issues(album(ordinary)).isEmpty());
    }

    @Test public void oneVisibleMemberOrderGapsAndPendingReconciliationDoNotRepairOrFlagValidStacks() {
        long first=add("stack","a.png"), second=add("stack","b.png");
        sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,?,1,1)",new Object[]{first});
        sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(?,1,9),(?,1,29)",
                new Object[]{first,second});
        sql.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{first});
        assertEquals("", f.state(second));
        assertEquals("",lib.rows(new long[]{second}).get(second).relation());
        assertTrue(issues(Scope.all()).isEmpty());
        sql.execSQL("INSERT INTO stack_reconcile(stack_id) VALUES(1)");
        assertEquals("",lib.rows(new long[]{second}).get(second).relation());
        assertEquals(1,f.scalar("SELECT count(*) FROM stack_reconcile"));
        sql.execSQL("DELETE FROM stack_reconcile");
        sql.execSQL("UPDATE media SET stack_id=0 WHERE id=?",new Object[]{second});
        assertFalse(lib.rows(new long[]{second}).get(second).relation().isEmpty());
        assertEquals(2,f.scalar("SELECT count(*) FROM media_stack_items"));
    }

    @Test public void busyGuardsAndTagCountsAreReadWithoutChangingJobOrRepairingCounts() {
        long a=add("a","a.jpg"),b=add("a","b.jpg"),c=add("a","c.jpg"),d=add("a","d.jpg");
        f.db.addTagToMedia(a,"标题","MANUAL",1);
        assertEquals(Set.of("标题"),lib.tags(new long[]{a}).get(a));
        long rev=lib.rows(new long[]{a}).get(a).revision();
        long epoch=lib.epoch();
        f.db.setFavorite(a,true);
        assertEquals(epoch,lib.epoch());
        sql.execSQL("UPDATE media SET tag_count=0 WHERE id=?",new Object[]{a});
        sql.execSQL("INSERT INTO file_journal(media_id,status,operation) VALUES(?,'STAGING','MOVE')",new Object[]{b});
        sql.execSQL("INSERT INTO sidecar_receipts(media_id,revision,expected_hash,target) VALUES(?,0,'h','t')",new Object[]{c});
        sql.execSQL("INSERT INTO metadata_save_runs(id,status,epoch,total,processed,updated_at) VALUES(1,'PAUSED',?,1,0,1)",new Object[]{epoch});
        sql.execSQL("INSERT INTO metadata_save_items(run_id,media_id,volume,folder) VALUES(1,?,'primary','a')",new Object[]{d});
        var rows=lib.rows(lib.freeze(Scope.all()));
        assertFalse(rows.get(a).relation().isEmpty());
        assertTrue(rows.get(a).revision()>rev);
        assertTrue(rows.get(b).busy());
        assertTrue(rows.get(c).busy());
        assertTrue(rows.get(d).busy());
        assertEquals("PENDING",f.state(a));
        assertEquals(1,f.scalar("SELECT count(*) FROM sidecar_receipts"));
        assertEquals(0,f.scalar("SELECT tag_count FROM media WHERE id="+a));
    }

    @Test public void quickPageMatchesFullEvidenceAndKeepsRepeatedFoldersTogether() {
        long plain = add("A", "x.png"), pending = add("B", "y.png"), missing = add("A", "z.png");
        long busy = add("B", "w.png"), relation = add("C", "bad.jpg"), unconfirmed = add("C", "other.jpg");
        f.db.setRating(pending, 4);
        sql.execSQL("INSERT INTO sidecar_receipts(media_id,revision,expected_hash,target) VALUES(?,0,'h','t')",
                new Object[]{busy});
        sql.execSQL("UPDATE media SET tag_count=2 WHERE id=?",new Object[]{relation});
        f.db.setFavorite(unconfirmed, true);
        sql.execSQL("DELETE FROM sidecar_jobs WHERE media_id=?", new Object[]{unconfirmed});
        long[] frozen = lib.freeze(Scope.all(),false);
        assertArrayEquals(new long[]{plain,missing,pending,busy,relation,unconfirmed}, frozen);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?", new Object[]{missing});
        var quick = lib.quickRows(frozen);
        var full = lib.rows(frozen);
        assertFalse(quick.containsKey(plain));
        assertTrue(quick.containsKey(missing));
        assertNull(quick.get(missing));
        for (long id : new long[]{pending,busy,relation,unconfirmed}) {
            assertNotNull(full.get(id));
            assertEquals(full.get(id),quick.get(id));
        }
    }

    @Test public void quickAndStandardPageQueriesUsePrimaryKeysWithoutPlannerStatistics() {
        var args=new String[IntegrityLibrary.BATCH];
        for (int i=0;i<args.length;i++) args[i]=String.valueOf(i+1);
        String sqlPage=" LEFT JOIN sidecar_jobs j ON j.media_id=m.id WHERE m.id IN ("
                + BulkMetadataEdit.marks(args.length) + ") AND " + IntegrityLibrary.VISIBLE;
        for (String hint : List.of("", " NOT INDEXED")) {
            StringBuilder plan=new StringBuilder();
            try (Cursor c=sql.rawQuery("EXPLAIN QUERY PLAN SELECT m.id,m.uri," + IntegrityLibrary.BUSY
                    + "," + IntegrityRelations.CHECKS + " FROM media m" + hint + sqlPage,args)) {
                while(c.moveToNext()) plan.append(c.getString(3)).append('\n');
            }
            String detail=plan.toString();
            System.out.println("Integrity page lookup " + hint + " " + detail.split("\n")[0]);
            if (!hint.isEmpty()) {
                assertFalse(detail,detail.contains("idx_media_hidden_state"));
                assertTrue(detail,detail.contains("INTEGER PRIMARY KEY"));
            }
        }
    }

    @Test public void journalAndBatchChecksUsePointLookupsEvenWithLargeTaskHistory() {
        sql.execSQL("WITH RECURSIVE n(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM n WHERE id<1024)"
                + " INSERT INTO metadata_save_runs(id,status,epoch,updated_at) SELECT id,'DONE',1,1 FROM n");
        sql.execSQL("INSERT INTO metadata_save_items(run_id,media_id,volume,folder)"
                + " SELECT id,id,'primary','Images' FROM metadata_save_runs");
        StringBuilder plan = new StringBuilder();
        try (Cursor c=sql.rawQuery("EXPLAIN QUERY PLAN SELECT " + IntegrityLibrary.BUSY
                + " FROM media m WHERE m.id IN (1,2,3)",null)) {
            while (c.moveToNext()) plan.append(c.getString(3)).append('\n');
        }
        String detail=plan.toString();
        assertTrue(detail,detail.contains("idx_file_journal_media"));
        assertTrue(detail,detail.contains("run_id=? AND media_id=?"));
        assertFalse(detail,detail.contains("SCAN metadata_save_items"));
    }

    @Test @Config(shadows=TrashDeletionTest.PermissionEnvironment.class)
    public void selectedGrantChecksActualProviderIdsOnEveryPageAndEachMediaKind() {
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        var app=Shadows.shadowOf((Application)f.context);
        app.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
        app.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        var media = new ContentProvider() {
            String selected="10";
            Runnable beforeReturn;
            int queries;
            @Override public boolean onCreate(){ return true; }
            @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){
                queries++;
                if(selected==null)return null;
                var result=new MatrixCursor(new String[]{"_id"});
                if(uri.getPath().contains("images"))result.addRow(new Object[]{selected});
                if (beforeReturn!=null) {
                    Runnable next=beforeReturn;
                    beforeReturn=null;
                    next.run();
                }
                return result;
            }
            @Override public String getType(Uri uri){return null;}
            @Override public Uri insert(Uri uri, ContentValues values){throw new AssertionError();}
            @Override public int delete(Uri uri,String where,String[] args){throw new AssertionError();}
            @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new AssertionError();}
        };
        ShadowContentResolver.registerProviderInternal("media",media);
        long a=add("a","a.jpg"),b=add("b","b.jpg"),c=add("c","c.mp4");
        sql.execSQL("UPDATE media SET uri='content://media/external_primary/images/media/10' WHERE id=?",new Object[]{a});
        sql.execSQL("UPDATE media SET uri='content://media/external_primary/images/media/11' WHERE id=?",new Object[]{b});
        sql.execSQL("UPDATE media SET uri='content://media/external_primary/video/media/10',is_video=1 WHERE id=?",new Object[]{c});
        long[] ids=lib.freeze(Scope.all());
        assertEquals(Set.of(a),lib.rows(ids).keySet());
        assertEquals(2,media.queries);
        media.selected="11";
        assertEquals(Set.of(b),lib.rows(ids).keySet());
        var quick = lib.quickRows(ids);
        assertFalse(quick.containsKey(b));
        assertEquals(Set.of(a,c),quick.keySet());
        assertNull(quick.get(a));
        assertNull(quick.get(c));
        assertEquals(Set.of(b),lib.tags(ids).keySet());
        assertEquals("primary|b",lib.choices(Kind.FOLDER,"",0).get(0).key());
        media.beforeReturn=()->sql.execSQL(
                "UPDATE media SET uri='content://media/external_primary/images/media/12' WHERE id=?",new Object[]{b});
        assertFalse(lib.tags(ids).containsKey(b));
        media.selected=null;
        assertTrue(lib.rows(ids).isEmpty());
        app.grantPermissions(Manifest.permission.READ_MEDIA_VIDEO);
        assertEquals(Set.of(c),lib.rows(ids).keySet());
    }
}
