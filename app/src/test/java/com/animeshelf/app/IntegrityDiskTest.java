package com.animeshelf.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.provider.DocumentsContract;

import com.animeshelf.app.Integrity.Control;
import com.animeshelf.app.Integrity.Result;
import com.animeshelf.app.Integrity.Row;
import com.animeshelf.app.Integrity.State;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class IntegrityDiskTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final Control control=new Control() {
        final CancellationSignal signal=new CancellationSignal();
        public CancellationSignal signal() { return signal; }
        public void check() { signal.throwIfCanceled(); }
    };
    private byte[] saved;
    private String hash;

    @Before public void before() throws Exception {
        f.setup();
        saved=XmpCodec.write(null,Set.of("测试"),3,true);
        hash=StorageAccess.hash(saved);
    }

    @After public void after() { f.db.close(); }

    private Row row(Models.MediaItem m,String status,String base) {
        File file=new File(m.path);
        return new Row(m.id,m.volume,m.relativePath,m.name,m.path,m.uri,"",false,false,3,true,1,
                status,base,0,0,1,"",file.length(),file.lastModified());
    }

    private File write(String name,byte[] raw) throws Exception {
        File file=new File(f.directory,name);
        Files.write(file.toPath(),raw);
        return file;
    }

    private IntegrityDisk open() { return new IntegrityDisk(f.context,control,id->true); }
    private Result inspect(Row row) {
        try (var disk=open()) {
            Result[] results={disk.inspect(row,()->Set.of("测试"))};
            disk.verifyPage(new long[]{row.id()},java.util.Map.of(row.id(),row),results);
            return results[0];
        }
    }

    @Test public void missingIsDifferentFromNoHistoryAndNoAnnotation() throws Exception {
        var m=f.media("photo.png");
        var empty=new Row(m.id,m.volume,m.relativePath,m.name,m.path,m.uri,"",false,false,0,false,0,
                "","",0,0,0,"",m.size,0);
        try (var disk=open()) {
            assertEquals(State.NORMAL,disk.inspect(empty,Set::of).state());
            assertEquals(State.UNKNOWN,disk.inspect(row(m,"",""),Set::of).state());
            assertEquals(State.PENDING,disk.inspect(row(m,"PENDING",""),Set::of).state());
            assertEquals("原有 XMP 缺失",disk.inspect(row(m,"SAVED",hash),Set::of).code());
            assertEquals(1,disk.listings());
            assertEquals(0,disk.reads());
        }
    }

    @Test public void coarseDirectoryClockCannotProveMissingAfterANewFileAppears() throws Exception {
        var first=f.media("a.jpg");
        var second=f.media("b.jpg");
        var time=Files.getLastModifiedTime(f.directory.toPath());
        try (var disk=open()) {
            assertEquals(State.UNKNOWN,disk.inspect(row(first,"",""),Set::of).state());
            write("b.jpg.xmp",saved);
            Files.setLastModifiedTime(f.directory.toPath(),time);
            assertEquals(State.BLOCKED,disk.inspect(row(second,"SAVED",hash),Set::of).state());
        }
        assertEquals("旧命名 XMP",inspect(row(second,"SAVED",hash)).code());
    }

    @Test public void stableEvidenceSkipsBodiesAndTagsAndPreservesPartFile() throws Exception {
        var m=f.media("a.png");
        File log=new File(f.context.getFilesDir(),"sidecar-journal");
        boolean existed=log.exists();
        File side=write("a.xmp",saved);
        File leftover=write(".animeshelf-synthetic.xmp.part",saved);
        var row=new Row(m.id,m.volume,m.relativePath,m.name,m.path,m.uri,"",false,false,3,true,1,
                "SAVED",hash,side.length(),side.lastModified(),1,"",m.size,0);
        try (var disk=open()) {
            assertEquals(State.UNCHANGED,disk.inspect(row,()->{throw new AssertionError("tag query");}).state());
            assertEquals(1,disk.files());
            assertEquals(0,disk.reads());
        }
        assertArrayEquals(saved,Files.readAllBytes(leftover.toPath()));
        assertEquals(existed,log.exists());
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_jobs"));
    }

    @Test public void sharedBodiesAreReadOnceAndUnknownOwnersAreProtected() throws Exception {
        var a=f.media("A.jpg");
        var b=f.media("A.png");
        write("A.xmp",saved);
        var first=row(a,"SAVED",hash);
        var second=row(b,"SAVED",hash);
        try (var disk=open()) {
            assertEquals(State.VERIFIED,disk.inspect(first,()->Set.of("测试")).state());
            assertEquals("共享 XMP 差异",disk.inspect(second,()->Set.of("不同")).code());
            assertEquals(1,disk.files());
            assertEquals(1,disk.reads());
        }
        try (var disk=new IntegrityDisk(f.context,control,id->id==a.id)) {
            assertEquals(State.BLOCKED,disk.inspect(first,Set::of).state());
            assertEquals(0,disk.reads());
        }
        f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{b.id});
        assertEquals(State.BLOCKED,inspect(first).state());
        f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=0,offline=1 WHERE id=?",new Object[]{b.id});
        Files.delete(new File(b.path).toPath());
        assertEquals(State.BLOCKED,inspect(first).state());
        f.db.getWritableDatabase().delete("media","id=?",new String[]{Long.toString(b.id)});
        write("A.unindexed",new byte[]{1});
        assertEquals(State.BLOCKED,inspect(first).state());
    }

    @Test public void sharedImpactOnlyCountsAuthorizedOwnersAndNeverEnablesWrites() throws Exception {
        var first=f.media("same.jpg");
        f.media("same.png");
        var last=f.media("same.webp");
        write("same.xmp",saved);
        var row=row(first,"SAVED",hash);
        try (var disk=open()) {
            disk.mode(true,true);
            var result=disk.inspect(row,()->Set.of("测试"));
            assertTrue(result.detail(),result.detail().startsWith("涉及 1 份 XMP · 影响 3 张图片"));
            assertEquals(1,disk.reads());
            assertFalse(disk.exclusive());
        }
        try (var disk=new IntegrityDisk(f.context,control,id->id!=last.id)) {
            disk.mode(true,true);
            Result result=disk.inspect(row,Set::of);
            assertEquals(State.BLOCKED,result.state());
            assertFalse(result.detail().contains("影响"));
            assertEquals(0,disk.reads());
        }
        f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{last.id});
        try (var disk=open()) {
            disk.mode(true,true);
            Result result=disk.inspect(row,Set::of);
            assertEquals(State.BLOCKED,result.state());
            assertFalse(result.detail().contains("影响"));
            assertTrue(disk.documents().isEmpty());
        }
    }

    @Test public void sharedDualImpactCountsOverlappingOriginalOnceAndIncludesVideo() throws Exception {
        var first=f.media("version.jpg");
        f.media("version.png");
        var clip=f.media("version.jpg.mp4");
        f.db.getWritableDatabase().execSQL("UPDATE media SET is_video=1 WHERE id=?",new Object[]{clip.id});
        write("version.xmp",saved);
        write("version.jpg.xmp",saved);
        try (var disk=open()) {
            disk.mode(true,true);
            Result result=disk.inspect(row(first,"SAVED",hash),()->Set.of("测试"));
            assertEquals(Integrity.Flag.DUAL|Integrity.Flag.SHARED,
                    result.flags()&(Integrity.Flag.DUAL|Integrity.Flag.SHARED));
            assertTrue(result.detail(),result.detail().startsWith("涉及 2 份 XMP · 影响 3 项媒体"));
            assertEquals(2,disk.reads());
            assertFalse(disk.exclusive());
        }
    }

    @Test public void resumedSharedFileIsRevalidatedWithoutDoubleCounting() throws Exception {
        var a=f.media("pair.jpg");
        var b=f.media("pair.png");
        write("pair.xmp",saved);
        var coverage=new IntegrityDisk.Coverage();
        try (var first=new IntegrityDisk(f.context,control,id->true,coverage)) {
            assertEquals(State.VERIFIED,first.inspect(row(a,"SAVED",hash),()->Set.of("测试")).state());
            first.finishPage();
            assertEquals(1,first.files());
        }
        write("pair.xmp",XmpCodec.write(null,Set.of("已更改"),3,true));
        try (var second=new IntegrityDisk(f.context,control,id->true,coverage)) {
            assertEquals(State.REVIEW,second.inspect(row(b,"SAVED",hash),()->Set.of("测试")).state());
            assertEquals(0,second.files());
            assertEquals(1,second.reads());
        }
    }

    @Test public void oldNameAndAnOverlappingCanonicalOwnerCannotBeConfused() throws Exception {
        var m=f.media("Mita.jpg");
        write("Mita.jpg.xmp",saved);
        var image=row(m,"SAVED",hash);
        assertEquals("旧命名 XMP",inspect(image).code());
        write("Mita.jpg.png",new byte[]{4});
        assertEquals("归属待核实",inspect(image).code());
    }

    @Test public void dualAndBrokenFilesNeverChooseAWinner() throws Exception {
        var m=f.media("Mita.jpg");
        Row image=row(m,"SAVED",hash);
        write("Mita.xmp",saved);
        write("Mita.jpg.xmp",saved);
        try (var disk=open()) {
            assertEquals("双份 XMP 内容相同",disk.inspect(image,Set::of).code());
            assertEquals(2,disk.files());
            assertEquals(2,disk.reads());
        }
        write("Mita.jpg.xmp",XmpCodec.write(null,Set.of(),5,true));
        assertEquals("双份 XMP 内容不同",inspect(image).code());
        write("Mita.jpg.xmp",new byte[0]);
        assertEquals("XMP 为空",inspect(image).code());
        write("Mita.jpg.xmp","<!DOCTYPE xmp>".getBytes(StandardCharsets.UTF_8));
        assertEquals("XMP 无法解析",inspect(image).code());
        assertArrayEquals(saved,Files.readAllBytes(new File(f.directory,"Mita.xmp").toPath()));
    }

    @Test public void missingFieldsAreNotEqualToEmptyFields() throws Exception {
        var m=f.media("a.jpg");
        byte[] external=("<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                +"<rdf:Description xmlns:test=\"urn:unrelated\" test:custom=\"secret\"/></rdf:RDF>")
                .getBytes(StandardCharsets.UTF_8);
        write("a.xmp",external);
        Result partial=inspect(row(m,"SAVED",StorageAccess.hash(external)));
        assertEquals(State.UNKNOWN,partial.state());
        for (String s:Set.of("标签未提供","评分未提供","收藏未提供")) assertTrue(partial.detail().contains(s));
        assertFalse(partial.detail().contains("secret"));
        var image=row(m,"SAVED",hash);
        write("a.xmp",XmpCodec.write(null,Set.of(),0,false));
        Result empty=inspect(image);
        assertEquals(State.REVIEW,empty.state());
        assertTrue(empty.detail().contains("明确为空"));
        assertTrue(empty.detail().contains("评分不同"));
        assertTrue(empty.detail().contains("收藏不同"));
        assertEquals("两边均有变化",inspect(row(m,"PENDING",hash)).code());
        write("a.xmp",saved);
        assertEquals(State.PENDING,inspect(row(m,"PENDING",hash)).state());
        assertEquals("外部 XMP 未确认",inspect(row(m,"","")).code());
        try (var disk=open()) {
            assertEquals(State.BLOCKED,disk.inspect(image,()->null).state());
        }
    }

    @Test public void pendingRecoveryAndReplacedOriginalBlockTheCheck() throws Exception {
        var m=f.media("new.webp");
        Row image=row(m,"SAVED",hash);
        File xmp=write("new.xmp",saved);
        var dir=new StorageAccess.Ref(null,f.directory);
        String key=StorageAccess.hash((dir.token()+"/new.xmp").getBytes(StandardCharsets.UTF_8));
        File log=new File(new StorageAccess(f.context).journalDir(),key+".json");
        Files.write(log.toPath(),new byte[]{42});
        try (var disk=open()) {
            assertEquals("写入记录待核实",disk.inspect(image,Set::of).code());
            assertEquals(0,disk.reads());
        }
        assertArrayEquals(new byte[]{42},Files.readAllBytes(log.toPath()));
        assertArrayEquals(saved,Files.readAllBytes(xmp.toPath()));
        write(m.name,new byte[]{42});
        assertEquals("图片身份变化",inspect(image).code());
        control.signal().cancel();
        assertThrows(OperationCanceledException.class,()->inspect(image));
    }

    @Test public void rejectOversizeAndDoNotFollowPrivateOrUnavailableLocations() throws Exception {
        var m=f.media("poster.jpg");
        var image=row(m,"SAVED",hash);
        File side=new File(f.directory,"poster.xmp");
        try (var file=new java.io.RandomAccessFile(side,"rw")) { file.setLength(16*1024*1024+1); }
        try (var disk=open()) {
            assertEquals("XMP 超出读取上限",disk.inspect(image,Set::of).code());
            assertEquals(0,disk.reads());
        }
        Files.delete(side.toPath());
        write(".nomedia",new byte[0]);
        assertEquals(State.BLOCKED,inspect(image).state());
        Files.delete(new File(f.directory,".nomedia").toPath());
        write(VaultRepository.HEADER,new byte[]{1});
        assertEquals(State.BLOCKED,inspect(image).state());
        Files.delete(new File(f.directory,VaultRepository.HEADER).toPath());
        Files.delete(new File(m.path).toPath());
        assertEquals("原图位置待核实",inspect(image).code());
    }

    @Test public void sameTimeAndLengthRequireDeepReadAndDetailsHaveFreshEvidence() throws Exception {
        var media=f.media("poster.png");
        byte[] changed=XmpCodec.write(null,Set.of("不同"),3,true);
        assertEquals(saved.length,changed.length);
        File file=write("poster.xmp",saved);
        var time=Files.getLastModifiedTime(file.toPath());
        Row current=new Row(media.id,media.volume,media.relativePath,media.name,media.path,media.uri,"",
                false,false,3,true,1,"SAVED",hash,file.length(),file.lastModified(),1,"",
                media.size,new File(media.path).lastModified());
        write("poster.xmp",changed);
        Files.setLastModifiedTime(file.toPath(),time);
        assertEquals(State.UNCHANGED,inspect(current).state());
        try (var disk=open()) {
            disk.mode(true,false);
            Result actual=disk.inspect(current,()->Set.of("测试"));
            assertEquals(State.REVIEW,actual.state());
            assertTrue((actual.flags()&Integrity.Flag.DIFFERENT)!=0);
            assertTrue((actual.flags()&Integrity.Flag.CHANGED)!=0);
            assertEquals(1,disk.reads());
            assertTrue(disk.documents().isEmpty());
            assertFalse(disk.exclusive());
        }
        String token;
        try (var disk=open()) {
            disk.mode(false,true);
            assertEquals(State.REVIEW,disk.inspect(current,()->Set.of("测试")).state());
            assertTrue(disk.exclusive());
            assertNotNull(disk.originalToken());
            var doc=disk.documents().get(0);
            token=doc.token();
            assertFalse(token.contains("poster"));
            assertEquals(StorageAccess.hash(changed),doc.hash());
            assertEquals(Set.of("不同"),doc.data().tags);
            assertEquals(Integer.valueOf(3),doc.data().rating);
            assertEquals(Boolean.TRUE,doc.data().favorite);
        }
        Files.setLastModifiedTime(file.toPath(),java.nio.file.attribute.FileTime.fromMillis(file.lastModified()+3000));
        try (var disk=open()) {
            disk.mode(true,true);
            disk.inspect(current,()->Set.of("测试"));
            assertNotEquals(token,disk.documents().get(0).token());
        }
    }

    @Test public void partialAndDualEvidenceDoesNotDropIndependentFlagsOrEnableProcessing() throws Exception {
        var media=f.media("A.jpg");
        byte[] partial=("<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                +"<rdf:Description xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\" xmp:Rating=\"1\"/></rdf:RDF>")
                .getBytes(StandardCharsets.UTF_8);
        write("A.xmp",partial);
        int flags=Integrity.Flag.PARTIAL|Integrity.Flag.DIFFERENT;
        for (String status:Set.of("CONFLICT","FAILED","")) {
            assertEquals(flags,inspect(row(media,status,"")).flags()&flags);
        }
        write("A.jpg.xmp",new byte[0]);
        try (var disk=open()) {
            disk.mode(true,true);
            Result result=disk.inspect(row(media,"CONFLICT",hash),()->Set.of("测试"));
            flags|=Integrity.Flag.DUAL|Integrity.Flag.INVALID|Integrity.Flag.LEGACY;
            assertEquals(flags,result.flags()&flags);
            assertFalse(disk.exclusive());
            assertEquals(2,disk.documents().size());
            assertEquals(Integer.valueOf(1),disk.documents().get(0).data().rating);
            assertFalse(disk.documents().get(0).data().updatesTags());
            assertTrue(disk.documents().get(1).legacy());
            assertNull(disk.documents().get(1).data());
        }
    }

    @Test public void sharedDocumentsAreOptionalAndNotEditableEvenIfMissing() throws Exception {
        var a=f.media("shared.jpg");
        var b=f.media("shared.png");
        File file=write("shared.xmp",saved);
        try (var disk=open()) {
            disk.mode(true,false);
            for (var media:java.util.List.of(a,b)) {
                var result=disk.inspect(row(media,"SAVED",hash),()->Set.of("测试"));
                assertEquals(State.VERIFIED,result.state());
                assertEquals("共享 XMP",result.code());
            }
            assertEquals(1,disk.reads());
        }
        try (var disk=open()) {
            disk.mode(true,true);
            disk.inspect(row(a,"SAVED",hash),()->Set.of("测试"));
            assertTrue(disk.documents().get(0).shared());
            assertFalse(disk.exclusive());
        }
        Files.delete(file.toPath());
        try (var disk=open()) {
            disk.mode(true,true);
            assertEquals("原有 XMP 缺失",disk.inspect(row(a,"SAVED",hash),Set::of).code());
            assertFalse(disk.exclusive());
        }
    }

    @Test public void deepLimitIsRespectedForAnApparentlyStableLargeFile() throws Exception {
        var m=f.media("huge.png");
        File side=new File(f.directory,"huge.xmp");
        try (var file=new java.io.RandomAccessFile(side,"rw")) { file.setLength(16*1024*1024+1); }
        var image=new Row(m.id,m.volume,m.relativePath,m.name,m.path,m.uri,"",false,false,3,true,1,
                "SAVED",hash,side.length(),side.lastModified(),1,"",m.size,new File(m.path).lastModified());
        try (var disk=open()) {
            disk.mode(true,true);
            var result=disk.inspect(image,()->Set.of("测试"));
            assertEquals(State.BLOCKED,result.state());
            assertEquals(0,disk.reads());
            assertTrue(disk.documents().isEmpty());
            assertFalse(disk.exclusive());
        }
    }

    @Test public void orphanDiscoverySkipsAllKnownOrPossibleOwnersAndCanReadOnlyOne() throws Exception {
        Row anchor=row(f.media("visible.jpg"),"","");
        write("visible.xmp",saved);
        write("visible.jpg.xmp",saved);
        write("multi.jpg.xmp",saved);
        write("unknown.some-format",new byte[]{1});
        write("unknown.xmp",saved);
        write(".hidden.xmp",saved);
        write("hidden.asxmp",saved);
        write("first.xmp",saved);
        write("second.xmp",new byte[0]);
        var results=new java.util.ArrayList<Integrity.Orphan>();
        IntegrityOrphans.inspect(f.context,control,anchor,false,results::add);
        assertEquals(2,results.size());
        assertNull(results.get(0).data());
        String id=results.get(0).key();
        assertFalse(id.contains("first"));
        assertEquals("first.xmp",results.get(0).name());
        results.clear();
        IntegrityOrphans.inspect(f.context,control,anchor,true,id::equals,results::add);
        assertEquals(1,results.size());
        assertEquals(Set.of("测试"),results.get(0).data().tags);
        results.clear();
        IntegrityOrphans.inspect(f.context,control,anchor,true,results::add);
        assertNull(results.get(1).data());
        assertTrue(results.get(1).detail().contains("为空"));
        assertEquals(1,f.scalar("SELECT COUNT(*) FROM media"));
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM media_tags"));
        assertArrayEquals(saved,Files.readAllBytes(new File(f.directory,"first.xmp").toPath()));
    }

    @Test public void unconfirmedDirectoryAndPendingOrphanWriteFailClosed() throws Exception {
        Row anchor=row(f.media("visible.jpg"),"","");
        File file=write("lonely.xmp",saved);
        String dir=new StorageAccess.Ref(null,f.directory).token();
        String key=StorageAccess.hash((dir+"/lonely.xmp").getBytes(StandardCharsets.UTF_8));
        File log=new File(new StorageAccess(f.context).journalDir(),key+".json");
        Files.write(log.toPath(),new byte[]{42});
        var results=new java.util.ArrayList<Integrity.Orphan>();
        assertThrows(IllegalStateException.class,()->IntegrityOrphans.inspect(f.context,control,anchor,true,results::add));
        assertTrue(results.isEmpty());
        assertTrue(log.exists());
        Files.delete(log.toPath());
        write(".nomedia",new byte[0]);
        assertThrows(IllegalStateException.class,()->IntegrityOrphans.inspect(f.context,control,anchor,true,results::add));
        assertTrue(results.isEmpty());
        assertArrayEquals(saved,Files.readAllBytes(file.toPath()));
    }

    @Test public void safRecheckIsOneQueryForThePageAndInvalidatesChangedIdentity() {
        Uri tree=DocumentsContract.buildTreeDocumentUri("grouped.test","primary:Folder");
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Folder");
        int[] queries={0};
        ShadowContentResolver.registerProviderInternal("grouped.test",new ContentProvider(){
            @Override public boolean onCreate(){return true;}
            @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String sort){
                queries[0]++;
                MatrixCursor cursor=new MatrixCursor(columns);
                for (int i=1;i<=256;i++) {
                    cursor.addRow(new Object[]{"primary:Folder/"+i+".jpg",i+".jpg",32L,17L,"image/jpeg"});
                    cursor.addRow(new Object[]{"primary:Folder/"+i+".xmp",i+".xmp",saved.length,
                            queries[0]>2 && i==121?111L:101L,"application/rdf+xml"});
                }
                return cursor;
            }
            @Override public String getType(Uri uri){return null;}
            @Override public Uri insert(Uri uri,ContentValues values){throw new AssertionError();}
            @Override public int delete(Uri uri,String where,String[] args){throw new AssertionError();}
            @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new AssertionError();}
        });
        var resolver=f.context.getContentResolver();
        resolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try (var disk=open()) {
            long[] ids=new long[256];
            var rows=new java.util.HashMap<Long,Row>();
            var results=new Result[ids.length];
            for(int i=1;i<=ids.length;i++) {
                ids[i-1]=i;
                Uri photo=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Folder/"+i+".jpg");
                var image=new Row(i,"primary","Folder/",i+".jpg","",photo.toString(),parent.toString(),
                        false,false,3,true,1,"SAVED",hash,saved.length,101,1,"",32,17);
                rows.put((long)i,image);
                results[i-1]=disk.inspect(image,Set::of);
            }
            disk.verifyPage(ids,rows,results);
            assertEquals(2,queries[0]);
            for (Result result:results) assertEquals(State.UNCHANGED,result.state());
            disk.finishPage();
            for (int i=0;i<ids.length;i++) results[i]=disk.inspect(rows.get(ids[i]),Set::of);
            disk.verifyPage(ids,rows,results);
            assertEquals(3,queries[0]);
            assertEquals(State.BLOCKED,results[120].state());
            assertEquals(0,disk.reads());
        } finally {
            resolver.releasePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
    }

    @Test public void safCreationAfterListingCannotBeReportedMissing() throws Exception {
        assertChangedListingBlocked(false);
    }

    @Test public void safReplacementAfterListingCannotBeReportedUnchanged() throws Exception {
        assertChangedListingBlocked(true);
    }

    private void assertChangedListingBlocked(boolean existing) throws Exception {
        Uri tree=DocumentsContract.buildTreeDocumentUri("recheck.test","primary:Test");
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Test");
        Uri photo=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Test/a.jpg");
        int[] queries={0};
        ShadowContentResolver.registerProviderInternal("recheck.test",new ContentProvider(){
            @Override public boolean onCreate(){return true;}
            @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String sort){
                MatrixCursor cursor=new MatrixCursor(columns);
                cursor.addRow(new Object[]{DocumentsContract.getDocumentId(photo),"a.jpg",32L,17L,"image/jpeg"});
                if (++queries[0]>1 || existing) {
                    String doc=queries[0]==1 ? "primary:Test/old" : "primary:Test/new";
                    cursor.addRow(new Object[]{doc,"a.xmp",saved.length,101L,"application/rdf+xml"});
                }
                return cursor;
            }
            @Override public String getType(Uri uri){return null;}
            @Override public Uri insert(Uri uri,ContentValues values){throw new AssertionError();}
            @Override public int delete(Uri uri,String where,String[] args){throw new AssertionError();}
            @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new AssertionError();}
        });
        var resolver=f.context.getContentResolver();
        resolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            var image=new Row(1,"primary","Test/","a.jpg","",photo.toString(),parent.toString(),
                    false,false,3,true,1,"SAVED",hash,saved.length,101,1,"",32,17);
            Result result=inspect(image);
            assertEquals(result.toString(),State.BLOCKED,result.state());
            assertEquals(2,queries[0]);
        } finally {
            resolver.releasePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
    }

    @Test public void readOnlySafRetainsUnknownLengthAndDuplicateNamesAndRejectsPartialListings() throws Exception {
        Bundle extras=new Bundle();
        Uri tree=DocumentsContract.buildTreeDocumentUri("check.test","primary:Album");
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Album");
        Uri photo=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Album/photo.jpg");
        Uri side=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Album/photo.xmp");
        int[] count={0};
        ShadowContentResolver.registerProviderInternal("check.test",new ContentProvider(){
            @Override public boolean onCreate(){return true;}
            @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String sort){
                MatrixCursor cursor=new MatrixCursor(columns);
                cursor.addRow(new Object[]{DocumentsContract.getDocumentId(photo),"photo.jpg",32L,17L,"image/jpeg"});
                if (count[0]>0) cursor.addRow(new Object[]{DocumentsContract.getDocumentId(side),"photo.xmp",null,null,"application/rdf+xml"});
                if (count[0]>1) cursor.addRow(new Object[]{"primary:Album/other","photo.xmp",32L,17L,"application/rdf+xml"});
                cursor.setExtras(extras);
                return cursor;
            }
            @Override public String getType(Uri uri){return null;}
            @Override public Uri insert(Uri uri,ContentValues values){throw new AssertionError();}
            @Override public int delete(Uri uri,String where,String[] args){throw new AssertionError();}
            @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new AssertionError();}
        });
        var resolver=f.context.getContentResolver();
        resolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Shadows.shadowOf(resolver).registerInputStreamSupplier(side,()->new ByteArrayInputStream(saved));
        var image=new Row(10,"primary","Album/","photo.jpg","",photo.toString(),parent.toString(),
                false,false,3,true,1,"SAVED",hash,0,0,1,"",32,17);
        extras.putBoolean(DocumentsContract.EXTRA_LOADING,true);
        assertEquals(State.BLOCKED,inspect(image).state());
        extras.clear();
        extras.putString(DocumentsContract.EXTRA_ERROR,"secret");
        assertEquals(State.BLOCKED,inspect(image).state());
        extras.clear();
        assertEquals("原有 XMP 缺失",inspect(image).code());
        count[0]=1;
        try (var disk=open()) {
            Result result=disk.inspect(image,()->Set.of("测试"));
            assertEquals(result.toString(),State.VERIFIED,result.state());
            assertEquals(1,disk.reads());
        }
        count[0]=2;
        assertEquals("XMP 命名歧义",inspect(image).code());
        resolver.releasePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        assertEquals(State.BLOCKED,inspect(image).state());
    }
}
