package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class OfflineChecksTest {
    private LibraryDatabaseTest f;
    private SQLiteDatabase sql;
    private final TaskUi.Progress progress=new TaskUi.Progress(null,null);

    @Before public void setup()throws Exception{
        f=new LibraryDatabaseTest();f.setup();
        sql=f.db.getWritableDatabase();
    }
    @After public void close(){f.close();}

    private Models.MediaItem offline(String name,boolean proof)throws Exception{
        var m=f.media(name);
        File file=new File(m.path).getCanonicalFile();
        m.dateModified=file.lastModified();
        m.uri=Uri.fromFile(file).toString();
        sql.execSQL("UPDATE media SET uri=?,path=?,date_modified=?,hash=?,offline=1 WHERE id=?",
                new Object[]{m.uri,file.getPath(),m.dateModified,proof?StorageAccess.hash(Files.readAllBytes(file.toPath())):null,m.id});
        return f.db.getMedia(m.id);
    }

    @Test public void datedCopyReturnsThroughEitherPathWithoutLosingExif()throws Exception{
        for(boolean targeted:new boolean[]{false,true}){
            var m=offline("recheck-"+targeted+".png",true);
            long id=m.id;
            f.db.setRating(id,5);
            sql.execSQL("UPDATE media SET date_taken=987654321,width=888,height=1234,metadata_done=1 WHERE id="+id);
            File file=new File(m.path);
            assertTrue(file.setLastModified(m.dateModified-60000));
            if(targeted)assertEquals(1,OfflineMedia.run(f.context,false,List.of(id),progress,null).restored);
            else{
                m.dateModified=file.lastModified();m.dateTaken=0;m.width=0;m.height=0;
                assertEquals(id,f.db.upsertMedia(m));
            }
            var restored=f.db.getMedia(id);
            assertFalse(restored.offline);assertEquals(1000,restored.dateCollected);
            assertEquals(file.lastModified(),restored.dateModified);assertEquals(987654321,restored.dateTaken);
            assertEquals(888,restored.width);assertEquals(1234,restored.height);
            assertEquals(5,restored.rating);
            assertEquals(987654321,f.scalar("SELECT effective_time FROM media WHERE id="+id));
        }
    }

    @Test public void changedDateWithoutDigestRemainsOffline()throws Exception{
        var m=offline("unverified.png",false);
        assertTrue(new File(m.path).setLastModified(m.dateModified-60000));
        assertEquals(0,OfflineMedia.run(f.context,false,null,progress,null).restored);
        assertTrue(f.db.getMedia(m.id).offline);
    }

    @Test public void manyOfflineRowsStillVerifyAndReuseTheRightOwner()throws Exception{
        sql.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<1025)"
                +" INSERT INTO media(uri,name,offline) SELECT 'offline:missing/'||n,'missing-'||n,1 FROM seq");
        var m=offline("many.png",true);
        long before=m.id;
        assertTrue(new File(m.path).setLastModified(m.dateModified-60000));
        var scanner=new MediaScanner(f.context,f.db);
        assertEquals(1,scanner.indexBatch(List.of(m),123,null,false));
        assertEquals(before,m.id);assertFalse(f.db.getMedia(before).offline);
        assertEquals(1025,f.scalar("SELECT count(*) FROM media WHERE offline=1"));
    }

    @Test public void failedOrShortProviderReadKeepsIdentityAndRetryDoesNotDuplicate()throws Exception{
        var m=offline("timeout.png",true);
        long id=m.id;
        byte[] bytes=Files.readAllBytes(new File(m.path).toPath());
        m.uri="content://media/external_primary/images/media/102";
        sql.execSQL("UPDATE media SET uri=?,rating=4 WHERE id=?",new Object[]{m.uri,id});
        var scanner=new MediaScanner(f.context,f.db);
        var resolver=org.robolectric.Shadows.shadowOf(f.context.getContentResolver());
        for(int n=0;n<3;n++){
            int attempt=n;
            resolver.registerInputStreamSupplier(Uri.parse(m.uri),()->{
                assertFalse(sql.inTransaction());assertFalse(Thread.holdsLock(SidecarManager.LOCK));
                if(attempt==0)throw new IllegalStateException("temporary");
                return new ByteArrayInputStream(attempt==1?new byte[]{1}:bytes);
            });
            assertEquals(n==2?1:0,scanner.indexBatch(List.of(m),123,null,false));
            assertEquals(1,f.scalar("SELECT COUNT(*) FROM media"));
            var saved=f.db.getMedia(id);
            assertEquals(n!=2,saved.offline);assertEquals(m.uri,saved.uri);assertEquals(4,saved.rating);
        }
    }

    @Test public void staleProofAndCancelledReadCannotChangeTheRow()throws Exception{
        var m=offline("stale.png",true);
        var proof=OfflineIdentity.preflight(f.context,sql,m,()->false);
        assertEquals(OfflineIdentity.Result.RETRY,OfflineIdentity.preflight(f.context,sql,m,()->true).result());
        var scanner=new MediaScanner(f.context,f.db);
        sql.beginTransaction();
        try{
            sql.execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id="+m.id);
            assertFalse(scanner.writeScanned(sql,m,0,proof));
        }finally{sql.endTransaction();}
        assertTrue(new File(m.path).setLastModified(m.dateModified-60000));
        sql.beginTransaction();
        try{assertFalse(scanner.writeScanned(sql,m,0,proof));}finally{sql.endTransaction();}
        assertTrue(f.db.getMedia(m.id).offline);
    }

    @Test public void sparseChecksUsePartialIndexOnly()throws Exception{
        String query=OfflineMedia.pageSql("offline=1 AND id>? AND id<=?",true);
        StringBuilder plan=new StringBuilder();
        try(var c=sql.rawQuery("EXPLAIN QUERY PLAN "+query,new String[]{"0","100000"})){
            while(c.moveToNext())plan.append(c.getString(3));
        }
        assertTrue(plan.toString(),plan.toString().contains("idx_media_offline_id"));
        assertFalse(plan.toString().contains("TEMP B-TREE"));
        assertFalse(OfflineMedia.pageSql("id>? AND id<=?",false).contains("idx_media_offline_id"));
    }

    @Test public void sameUriReplacementIsNewAndOriginalKeepsMetadata()throws Exception{
        var m=offline("replaced.png",false);
        f.db.setRating(m.id,5);f.db.addTagToMedia(m.id,"角色","MANUAL",1);
        long album=f.db.createAlbum("收藏",null,false,null);
        f.db.addToAlbum(album,Collections.singletonList(m.id));
        File file=new File(m.path);
        Files.write(file.toPath(),new byte[]{8,7,6});
        m.size=file.length();m.dateModified=file.lastModified();
        long id=f.db.upsertMedia(m);
        assertNotEquals(m.id,id);
        var old=f.db.getMedia(m.id);
        assertTrue(old.offline);assertEquals(1000,old.dateCollected);
        assertEquals(5,old.rating);assertEquals(1,f.db.getTagsForMedia(m.id).size());
        assertEquals(1,f.scalar("SELECT COUNT(*) FROM album_items WHERE media_id="+m.id));
        var fresh=f.db.getMedia(id);
        assertFalse(fresh.offline);assertEquals(0,fresh.rating);assertTrue(f.db.getTagsForMedia(id).isEmpty());
        assertEquals(m.dateModified,fresh.dateCollected);
        assertEquals(id,f.db.upsertMedia(m));
    }

    @Test public void localDirectoryScanCannotReclaimChangedOfflineFile()throws Exception{
        var m=offline("replace-local.png",false);
        File root=f.directory.getParentFile();
        String folder=f.directory.getName();
        sql.execSQL("UPDATE media SET folder_key=?,relative_path=? WHERE id=?",
                new Object[]{FolderUtils.normalize(folder),folder+"/",m.id});
        var scanner=new MediaScanner(f.context,f.db);
        scanner.storageRoots.put("primary",root);
        Files.write(new File(m.path).toPath(),new byte[]{9});
        var local=ScanDirectories.class.getDeclaredMethod("local",ScanFolder.class,boolean.class,int.class,boolean.class);
        local.setAccessible(true);
        assertEquals(1,local.invoke(new ScanDirectories(scanner),new ScanFolder("primary",folder),false,0,false));
        assertTrue(f.db.getMedia(m.id).offline);
        assertEquals(1,f.scalar("SELECT COUNT(*) FROM media WHERE offline=0 AND size=1"));
    }

    @Test public void mediaStoreUriReuseDoesNotInheritFavorite()throws Exception{
        var m=offline("provider.png",false);
        m.uri="content://media/external_primary/images/media/95";
        sql.execSQL("UPDATE media SET favorite=1,uri=? WHERE id=?",new Object[]{m.uri,m.id});
        long before=m.id;m.size++;
        var scanner=new MediaScanner(f.context,f.db);
        assertEquals(1,scanner.indexBatch(List.of(m),99,null,false));
        assertNotEquals(before,m.id);
        assertTrue(f.db.getMedia(before).offline);assertFalse(f.db.getMedia(m.id).favorite);
    }

    @Test public void matchingSizeAndTimeCannotOverrideDigest()throws Exception{
        var m=offline("changed.png",true);
        File file=new File(m.path);
        Files.write(file.toPath(),new byte[(int)m.size]);assertTrue(file.setLastModified(m.dateModified));
        assertEquals(0,OfflineMedia.run(f.context,false,null,progress,null).restored);
        assertNotEquals(m.id,f.db.upsertMedia(m));assertTrue(f.db.getMedia(m.id).offline);
    }

    @Test public void uniqueDigestAndUniqueUnhashedCanReturnWithoutProbingOtherItems()throws Exception{
        var first=offline("first.png",true);var second=offline("second.png",false);
        var lost=f.media("lost.png");assertTrue(new File(lost.path).delete());
        assertNotNull(OfflineIdentity.candidate(sql,first));
        assertEquals(OfflineIdentity.Result.SAME,OfflineIdentity.preflight(f.context,sql,first,()->false).result());
        assertEquals(new File(first.path).lastModified(),first.dateModified);
        assertNotNull("available",new OfflineProbe(f.context).returned(first,progress,null));
        var selected=OfflineMedia.run(f.context,false,List.of(first.id),progress,null);
        assertEquals(selected.summary(),1,selected.restored);
        assertTrue(f.db.getMedia(second.id).offline);assertFalse(f.db.getMedia(lost.id).offline);
        assertEquals(1,OfflineMedia.run(f.context,false,null,progress,null).restored);
        assertEquals(1,OfflineMedia.run(f.context,true,null,progress,null).missing);
        assertFalse(f.db.getMedia(first.id).offline);assertTrue(f.db.getMedia(lost.id).offline);
    }

    @Test public void ambiguousFilesCannotClaimEitherRecord()throws Exception{
        var m=offline("ambiguous.png",false);var other=offline("other.png",false);
        sql.execSQL("UPDATE media SET name=?,size=?,date_modified=?,uri='offline:other' WHERE id=?",
                new Object[]{m.name,m.size,m.dateModified,other.id});
        assertEquals(0,OfflineMedia.run(f.context,false,null,progress,null).restored);
        long fresh=f.db.upsertMedia(m);
        assertNotEquals(m.id,fresh);assertNotEquals(other.id,fresh);
        assertTrue(f.db.getMedia(m.id).offline);assertTrue(f.db.getMedia(other.id).offline);
    }

    @Test public void authorizationMustProveDocumentBytesNotLocalNamesake()throws Exception{
        var old=offline("document.png",true);
        String parent="content://com.android.externalstorage.documents/tree/primary%3ATest";
        old.uri=parent+"/document/primary%3ATest%2Fdocument.png";
        old.documentParent=parent;
        org.robolectric.Shadows.shadowOf(f.context.getContentResolver()).registerInputStreamSupplier(Uri.parse(old.uri),
                ()->new ByteArrayInputStream(new byte[(int)old.size]));
        var scanner=new MediaScanner(f.context,f.db);
        var method=MediaScanner.class.getDeclaredMethod("indexSafBatch",String.class,String.class,String.class,List.class);
        method.setAccessible(true);
        long id=old.id;
        assertEquals(1,method.invoke(scanner,parent,old.volume,old.relativePath,List.of(old)));
        assertNotEquals(id,old.id);assertTrue(f.db.getMedia(id).offline);
    }

    @Test public void newTreeGrantRebuildsOnlyInScopeDocumentLocations()throws Exception{
        var m=offline("doc.png",true);
        Uri root=Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ATest");
        assertEquals("primary:Test/doc.png",android.provider.DocumentsContract.getDocumentId(Uri.parse(OfflineProbe.location(m,root))));
        m.relativePath="Other/";
        assertEquals(m.uri,OfflineProbe.location(m,root));
    }

    @Test public void scannerCannotCommitStaleMissingVersions()throws Exception{
        var scanner=new MediaScanner(f.context,f.db);
        var versions=new ArrayList<OfflineMedia.Version>();
        for(String field:List.of("path=path||'moved'","uri='content://new/location'","size=size+1","date_modified=date_modified+1","rating=2")){
            var m=f.media(versions.size()+".png");versions.add(OfflineMedia.Version.of(m));
            sql.execSQL("UPDATE media SET "+field+" WHERE id="+m.id);
        }
        sql.beginTransaction();
        try{scanner.batchUpdateOffline(sql,versions);sql.setTransactionSuccessful();}finally{sql.endTransaction();}
        assertEquals(1,f.scalar("SELECT COUNT(*) FROM media WHERE offline=1"));
        assertEquals(1,f.scalar("SELECT COUNT(*) FROM media WHERE offline=1 AND rating=2"));
    }

    @Test public void oneBrokenProviderDoesNotBlockNextOrMarkUnknownMissing()throws Exception{
        var first=f.media("a.png");var second=f.media("b.png");
        var result=OfflineMedia.run(f.context,false,null,progress,m->{
            if(m.id==first.id)throw new java.net.SocketTimeoutException("provider");return false;
        });
        assertEquals(1,result.failed);assertEquals(1,result.missing);
        assertFalse(f.db.getMedia(first.id).offline);assertTrue(f.db.getMedia(second.id).offline);
    }

    @Test public void cancellationDiscardsUncommittedPage()throws Exception{
        var m=f.media("cancel.png");
        var result=OfflineMedia.run(f.context,false,null,progress,row->{progress.cancelled=true;return false;});
        assertTrue(result.cancelled);assertEquals(0,result.missing);assertFalse(f.db.getMedia(m.id).offline);
    }

    @Test public void removalCountsReconnectedAndProtectedRowsAcrossPages()throws Exception{
        var m=offline("keep-file.png",false);f.db.addTagToMedia(m.id,"蓝天","MANUAL",1);
        List<Long> ids=new ArrayList<>();ids.add(m.id);
        for(int i=0;i<402;i++){
            sql.execSQL("INSERT INTO media(uri,name,offline) VALUES('offline:"+i+"','x',1)");
            ids.add((long)f.scalar("SELECT MAX(id) FROM media"));
        }
        var stats=TrashUi.inspectOffline(f.db,ids);
        assertEquals(403,stats.ids().size());assertEquals(1,stats.tagged());assertEquals(1,stats.pending());
        sql.execSQL("UPDATE media SET offline=0 WHERE id="+ids.get(401));
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+ids.get(402));
        String message=TrashUi.removeOffline(f.db,stats.ids(),progress);
        assertTrue(message,message.contains("已移除 401 条记录，已恢复在线 1 张，其他跳过 1 项"));
        assertEquals(2,f.scalar("SELECT COUNT(*) FROM media"));assertTrue(new File(m.path).isFile());
    }
}
