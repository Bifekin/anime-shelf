package com.animeshelf.app;

import android.content.*;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class LibraryHandoffTest {
    Feedback49Test f;
    Context target;
    File root;
    static final byte[] IMAGE={4,2,8,1};

    @Before public void setup() throws Exception {
        f=new Feedback49Test();
        f.setup();
        root=new File(f.c.getDataDir(),"dst");
        assertTrue(root.mkdir());
        target=new ContextWrapper(f.c) {
            @Override public File getDatabasePath(String name) { return new File(new File(root,"db"),name); }
            @Override public File getNoBackupFilesDir() { return new File(root,"private"); }
            @Override public File getFilesDir() { return new File(root,"files"); }
            @Override public SharedPreferences getSharedPreferences(String name,int mode) {
                return super.getSharedPreferences(root.getName()+name,mode);
            }
        };
    }

    byte[] send() throws IOException {
        var stream=new ByteArrayOutputStream();
        HandoffStore.send(f.c,stream);
        return stream.toByteArray();
    }
    void prepare(byte[] stream) throws IOException {
        HandoffStore.prepare(target,new ByteArrayInputStream(stream),f.c.getFilesDir(),n -> {});
    }
    SQLiteDatabase open(String name) {
        return SQLiteDatabase.openDatabase(target.getDatabasePath(name).getPath(),null,SQLiteDatabase.OPEN_READONLY);
    }

    @Test @Config(sdk={29,34}) public void completeLibraryRetainsIdentityPendingEditsStacksPrivateFilesAndTasks() throws Exception {
        var a=f.media("artist.jpg");
        var b=f.media("artist-2.jpg");
        var removed=f.media("差分 3.jpg");
        Files.write(f.xmp(a).toPath(),IMAGE);
        f.db.getWritableDatabase().execSQL("UPDATE media SET path='' WHERE id=?",new Object[]{a.id});
        f.db.addTagToMedia(a.id,"手动标注","MANUAL",1);
        long album=f.db.createAlbum("同人",null,false,null);
        f.db.addToAlbum(album,List.of(a.id,b.id));
        long stack=new StackRepository(f.db).group(List.of(a.id,b.id),null);
        var db=f.db.getWritableDatabase();
        var bucket=new File(TrashPurger.root(f.c),removed.id+"-12345");
        assertTrue(bucket.mkdirs());
        var file=new File(bucket,removed.name);
        Files.write(file.toPath(),IMAGE);
        Files.write(new File(bucket,"差分 3.xmp").toPath(),new byte[]{8,3});
        String uri=Uri.fromFile(file).toString();
        db.execSQL("UPDATE media SET deleted=1,path=?,uri=? WHERE id=?",new Object[]{file.getPath(),uri,removed.id});
        var engine=AssistEngine.HARUKA;
        db.execSQL("INSERT INTO "+engine.table+" VALUES(?,?,?,4,0,0,0,NULL,?)",new Object[]{removed.id,engine.id,uri,IMAGE});
        FileJobs.get(f.c).getWritableDatabase().execSQL("INSERT INTO tasks(id,operation,status,epoch,created,updated)"
                +" VALUES('paused','MOVE','FAILED',7,1,2)");
        File model=new File(f.c.getFilesDir(),engine.id+".onnx");
        Files.write(model.toPath(),IMAGE);
        File drafts=new File(f.c.getFilesDir(),"assist-review-drafts");
        assertTrue(drafts.mkdirs()||drafts.isDirectory());
        Files.write(new File(drafts,"session").toPath(),IMAGE);
        LibraryMaintenanceWorker.setTrashRetentionDays(f.c,30);
        f.c.getSharedPreferences("app_lock",0).edit().putBoolean("biometric",true).putString("pin_hash","synthetic").commit();
        f.c.getSharedPreferences("vault",0).edit().putString("deviceSlot","TEST-KEY").putString("tree","content://test/tree/demo").commit();
        f.c.getSharedPreferences("display",0).edit().putInt("columns",5).putBoolean("hint",true)
                .putStringSet("names",Set.of("A","B")).putFloat("ratio",1.5f).putLong("last",Long.MAX_VALUE).commit();
        byte[] snapshot=send();
        assertFalse(new String(snapshot,java.nio.charset.StandardCharsets.ISO_8859_1).contains("TEST-KEY"));
        prepare(snapshot);
        assertTrue(HandoffStore.pending(target));
        assertFalse(target.getDatabasePath(AppDatabase.DB_NAME).exists());
        String stats=HandoffStore.finish(target);
        assertTrue(stats,stats.contains("回收站 1"));
        assertFalse(HandoffStore.pending(target));
        assertArrayEquals(IMAGE, Files.readAllBytes(new File(target.getFilesDir(),model.getName()).toPath()));
        assertArrayEquals(IMAGE, Files.readAllBytes(new File(target.getFilesDir(),"assist-review-drafts/session").toPath()));
        assertTrue(HandoffAccess.holdTrash(target));
        target.getSharedPreferences(LibraryHandoff.PREFS,0).edit().putBoolean("verified",true).commit();
        assertFalse(HandoffAccess.holdTrash(target));
        var prefs=target.getSharedPreferences("display",0);
        assertEquals(5,prefs.getInt("columns",0));
        assertEquals(1.5f,prefs.getFloat("ratio",0f),0);
        assertTrue(prefs.getBoolean("hint",false));
        assertEquals(Long.MAX_VALUE,prefs.getLong("last",0));
        assertEquals(Set.of("A","B"),prefs.getStringSet("names",null));
        assertTrue(target.getSharedPreferences("vault",0).getAll().isEmpty());
        assertEquals("synthetic",target.getSharedPreferences("app_lock",0).getString("pin_hash",null));
        assertFalse(target.getSharedPreferences("app_lock",0).contains("biometric"));
        File moved=new File(new File(TrashPurger.root(target),bucket.getName()),removed.name);
        assertArrayEquals(IMAGE,Files.readAllBytes(moved.toPath()));
        assertArrayEquals(new byte[]{8,3},Files.readAllBytes(new File(moved.getParentFile(),"差分 3.xmp").toPath()));
        try (var fresh=open(AppDatabase.DB_NAME);var tasks=open(FileJobs.DB_NAME)) {
            String migratedPath=DatabaseUtils.stringForQuery(fresh,"SELECT path FROM media WHERE id="+a.id,null);
            File migrated=new File(migratedPath);
            assertTrue(migrated.getPath(),migrated.toPath().startsWith(target.getFilesDir().toPath()));
            assertArrayEquals(IMAGE,Files.readAllBytes(migrated.toPath()));
            assertArrayEquals(IMAGE,Files.readAllBytes(new File(migrated.getParentFile(),"artist.xmp").toPath()));
            assertEquals(2,DatabaseUtils.queryNumEntries(fresh,"media","stack_id="+stack));
            assertEquals(2,DatabaseUtils.queryNumEntries(fresh,"album_items","album_id="+album));
            assertEquals(1,DatabaseUtils.queryNumEntries(fresh,"media_tags","media_id="+a.id));
            assertEquals(1,DatabaseUtils.queryNumEntries(fresh,"sidecar_jobs","media_id="+a.id));
            assertEquals(1,DatabaseUtils.queryNumEntries(tasks,"tasks","id='paused' AND status='FAILED'"));
            assertEquals(Uri.fromFile(moved).toString(),DatabaseUtils.stringForQuery(fresh,
                    "SELECT uri FROM media WHERE id="+removed.id,null));
            assertTrue(AssistStore.hasScoresAt(fresh,removed.id,Uri.fromFile(moved).toString()));
        }
        assertThrows(IOException.class,()->prepare(snapshot));
        assertEquals(uri,f.db.getMedia(removed.id).uri);
        assertArrayEquals(IMAGE,Files.readAllBytes(file.toPath()));
    }

    @Test public void uriOnlyPrivateMediaCarrySharedAndLegacyXmpButNoUnrelatedFiles() throws Exception {
        var a=f.media("春·空.jpg");
        var b=f.media("春·空.png");
        Files.write(f.xmp(a).toPath(),IMAGE);
        Files.write(new File(f.dir,b.name+".XMP").toPath(),new byte[]{2,3});
        Files.write(new File(f.dir,"not-indexed.jpg").toPath(),IMAGE);
        Files.write(new File(f.dir,"secret.txt").toPath(),IMAGE);
        f.db.getWritableDatabase().execSQL("UPDATE media SET path=NULL");
        prepare(send());
        HandoffStore.finish(target);
        try (var db=open(AppDatabase.DB_NAME)) {
            File copy=new File(DatabaseUtils.stringForQuery(db,"SELECT path FROM media WHERE id="+b.id,null));
            File parent=copy.getParentFile();
            assertTrue(copy.isFile());
            assertArrayEquals(IMAGE,Files.readAllBytes(new File(parent,a.name).toPath()));
            assertArrayEquals(IMAGE,Files.readAllBytes(new File(parent,"春·空.xmp").toPath()));
            assertArrayEquals(new byte[]{2,3},Files.readAllBytes(new File(parent,b.name+".XMP").toPath()));
            assertFalse(new File(parent,"secret.txt").exists());
            assertFalse(new File(parent,"not-indexed.jpg").exists());
        }
    }

    @Test public void truncatedCorruptCancelledAndWrongSourceNeverPublish() throws Exception {
        f.media("test.jpg");
        byte[] bytes=send();
        assertThrows(IOException.class,()->prepare(Arrays.copyOf(bytes,bytes.length-37)));
        bytes[bytes.length-1]^=1;
        assertThrows(IOException.class,()->prepare(bytes));
        bytes[bytes.length-1]^=1;
        assertThrows(IOException.class,()->HandoffStore.prepare(target,new ByteArrayInputStream(bytes),root,n->{}));
        assertThrows(InterruptedIOException.class,()->HandoffStore.prepare(target,new ByteArrayInputStream(bytes),
                f.c.getFilesDir(),n -> { if (n>0) throw new InterruptedIOException(); }));
        assertFalse(HandoffStore.stage(target).exists());
        assertFalse(target.getDatabasePath(AppDatabase.DB_NAME).exists());
        prepare(bytes);
        assertTrue(HandoffStore.pending(target));
    }

    @Test public void readyInstallRestartsAfterTaskDatabaseMovedAndRefusesCollisions() throws Exception {
        f.media("test.jpg");
        prepare(send());
        File jobs=target.getDatabasePath(FileJobs.DB_NAME);
        assertTrue(jobs.getParentFile().mkdirs());
        Files.move(new File(HandoffStore.stage(target),HandoffDatabase.TASKS).toPath(),jobs.toPath());
        File unexpected=target.getDatabasePath(AppDatabase.DB_NAME);
        Files.write(unexpected.toPath(),IMAGE);
        assertThrows(IOException.class,()->HandoffStore.finish(target));
        assertArrayEquals(IMAGE,Files.readAllBytes(unexpected.toPath()));
        assertTrue(HandoffStore.pending(target));
        Files.delete(unexpected.toPath());
        HandoffStore.finish(target);
        assertFalse(HandoffStore.pending(target));
        assertThrows(IOException.class,()->HandoffStore.finish(target));
        try (var db=open(AppDatabase.DB_NAME)) { assertEquals(1,DatabaseUtils.queryNumEntries(db,"media")); }
    }

    @Test public void unfinishedHiddenMoveBlocksSnapshotButCompletedHiddenRecordIsRetained() throws Exception {
        var media=f.media("temporary.jpg");
        var db=f.db.getWritableDatabase();
        db.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                +"hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(?,'u','p','a','n','h','h.xmp','primary',0,0,'k')",
                new Object[]{media.id});
        assertThrows(IOException.class,this::send);
        db.execSQL("UPDATE hidden_records SET state=2 WHERE media_id="+media.id);
        assertThrows(IOException.class,this::send);
        db.execSQL("UPDATE hidden_records SET state=1 WHERE media_id="+media.id);
        db.execSQL("UPDATE media SET hidden=1,path='/unavailable/h',uri='file:///unavailable/h' WHERE id="+media.id);
        prepare(send());
        HandoffStore.finish(target);
        try(var next=open(AppDatabase.DB_NAME)){
            assertEquals(1,DatabaseUtils.queryNumEntries(next,"hidden_records","state=1 AND media_id="+media.id));
            assertEquals(1,DatabaseUtils.queryNumEntries(next,"media","hidden=1 AND id="+media.id));
        }
    }

    @Test public void activeJournalAndExistingTargetAreRejected() throws Exception {
        f.media("old.jpg");
        byte[] bytes=send();
        f.db.getWritableDatabase().execSQL("INSERT INTO file_journal(status) VALUES('STAGING')");
        assertThrows(IOException.class,this::send);
        File file=target.getDatabasePath(AppDatabase.DB_NAME);
        assertTrue(file.getParentFile().mkdirs());
        Files.write(file.toPath(),IMAGE);
        assertThrows(IOException.class,()->prepare(bytes));
        assertArrayEquals(IMAGE,Files.readAllBytes(file.toPath()));
    }

    @Test public void tokenIsOpaqueSingleUseAndExpires() {
        Uri uri=LibraryHandoff.issue();
        assertTrue(LibraryHandoff.valid(uri));
        assertFalse(LibraryHandoff.consume(uri.buildUpon().appendQueryParameter("path","x").build()));
        assertFalse(LibraryHandoff.consume(Uri.parse(uri.toString().replace(".transfer/",".other/"))));
        assertTrue(LibraryHandoff.consume(uri));
        assertFalse(LibraryHandoff.consume(uri));
        Uri expired=LibraryHandoff.issue();
        ShadowSystemClock.advanceBy(Duration.ofMinutes(11));
        assertFalse(LibraryHandoff.consume(expired));
        assertFalse(LibraryHandoff.checkPair(f.c));
        assertFalse(LibraryHandoff.signed(f.c,"android"));
    }

    @Test public void onlyRecognisedRelativeNamesAreAllowed() {
        for (String path:List.of("../old.db","db/a.db","db/anime_shelf.db-wal","files/crashes/pin.log",
                "files/vault/key","files/migrated-media/../app_lock.xml","files/migrated-media/password.txt","files/model-selections/..","files/model-selections/../../x",
                "files/.animeshelf-trash/1-3/x/y","files/.animeshelf-trash/1-3/..","files/assist-review-drafts/x\\y"))
            assertFalse(path,HandoffStore.permitted(path));
        assertTrue(HandoffStore.permitted("files/.animeshelf-trash/1-300/差分.jpg"));
    }
}
