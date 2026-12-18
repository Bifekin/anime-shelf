package com.animeshelf.app;

import android.content.Context;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class StackRepositoryTest {
    Context context;
    AppDatabase db;
    StackRepository stacks;

    @Before public void prepare() throws Exception {
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context);
        stacks=new StackRepository(db);
    }

    Models.MediaItem image(String name,String folder,long date,int width,int height,long bytes) {
        Models.MediaItem item=new Models.MediaItem();
        item.name=name;
        item.path=new java.io.File(context.getFilesDir(),folder+name).getPath();
        item.uri=android.net.Uri.fromFile(new java.io.File(item.path)).toString();
        item.volume="primary";
        item.relativePath=folder;
        item.mime=name.endsWith(".png")?"image/png":"image/jpeg";
        item.dateModified=date;
        item.width=width;
        item.height=height;
        item.size=bytes;
        return db.getMedia(db.upsertMedia(item));
    }

    @Test public void earliestThenLosslessPixelsAndSizeChooseCover() throws Exception {
        Models.MediaItem older=image("older.png","A/",10,90,90,900);
        Models.MediaItem latest=image("latest.jpg","A/",30,8,8,2);
        Models.MediaItem second=image("second.png","A/",20,5,5,10);
        Models.MediaItem pixels=image("pixels.png","A/",20,9,9,11);
        Models.MediaItem bytes=image("bytes.png","A/",20,9,9,12);
        long group=stacks.group(List.of(older.id,latest.id,second.id,pixels.id,bytes.id),null);
        assertEquals(older.id,stacks.groups(List.of(group),null).get(0).cover());
        db.softDelete(older.id);
        assertEquals(bytes.id,stacks.groups(List.of(group),null).get(0).cover());
        stacks.remove(List.of(bytes.id),null);
        assertEquals(pixels.id,stacks.groups(List.of(group),null).get(0).cover());
        db.getWritableDatabase().delete("media","id=?",StackRepository.args(List.of(pixels.id)));
        assertEquals(second.id,stacks.groups(List.of(group),null).get(0).cover());
        stacks.remove(List.of(second.id),null);
        assertEquals(0,db.getMedia(latest.id).stackId);
        assertFalse(StackRepository.hasStacks(db));
    }

    @Test public void moveOnePrimaryKeepsOthersAndWholeMoveKeepsIdentity() throws Exception {
        Models.MediaItem a=image("a.jpg","A/",20,50,50,10);
        Models.MediaItem b=image("b.png","A/",30,50,50,10);
        Models.MediaItem c=image("c.jpg","A/",10,50,50,10);
        Models.MediaItem other=image("other.jpg","X/",5,50,50,10);
        assertThrows(java.io.IOException.class,()->stacks.group(List.of(a.id,other.id),null));
        stacks.group(List.of(a.id,b.id,c.id),null);
        move(b.id,"B");
        stacks.reconcile();
        long group=db.getMedia(a.id).stackId;
        assertTrue(group>0);
        assertEquals(0,db.getMedia(b.id).stackId);
        assertEquals(c.id,stacks.groups(List.of(group),null).get(0).cover());
        move(a.id,"C");
        move(c.id,"C");
        stacks.reconcile();
        assertEquals(group,db.getMedia(a.id).stackId);
        assertEquals(group,db.getMedia(c.id).stackId);
    }

    @Test public void sameNameScanGroupsOnlyDifferentFormatsInOneFolder() throws Exception {
        Models.MediaItem a=image("one.JPG","A/",20,50,50,10);
        Models.MediaItem b=image("ONE.png","A/",30,50,50,10);
        Models.MediaItem c=image("one.png","B/",10,50,50,10);
        var matches=stacks.sameNameCandidates();
        assertEquals(1,matches.size());
        assertEquals(1,stacks.groupCandidates(matches,null));
        assertEquals(db.getMedia(a.id).stackId,db.getMedia(b.id).stackId);
        assertTrue(db.getMedia(a.id).stackId>0);
        assertEquals(0,db.getMedia(c.id).stackId);
        assertTrue(stacks.sameNameCandidates().isEmpty());
    }

    @Test public void incrementalPairingRestrictsVolumeFolderAndExactStemOverPageBoundary()throws Exception{
        var scan=new StackRepository.ScanNames(new TransferVisibility(db),()->false);
        var a=image("new.1.JPG","A/",1,1,1,5);
        var b=image("NEW.1.png","A/",2,1,1,6);
        var elsewhere=image("new.1.jpg","B/",1,1,1,5);
        image("new.1.png","B/",2,1,1,6);
        var otherName=image("new.2.png","A/",2,1,1,6);
        image("new.2.jpg","A/",1,1,1,5);
        var sql=db.getWritableDatabase();
        for(String ext:List.of(".png",".jpg")){
            var other=image("new.1"+ext,"Card/",3,1,1,7);
            sql.execSQL("UPDATE media SET volume='card',folder_key='A',relative_path='A/',sidecar_key=? WHERE id=?",
                    new Object[]{LibrarySchema.key("card","A/",other.name),other.id});
        }
        for(int i=0;i<StackRepository.PAGE+1;i++)scan.add("primary","A/",null,null,"missing"+i+".jpg");
        scan.add(a);scan.add(b);
        assertEquals(1,stacks.groupChangedNames(scan));
        assertTrue(db.getMedia(a.id).stackId>0);
        assertEquals(db.getMedia(a.id).stackId,db.getMedia(b.id).stackId);
        assertEquals(0,db.getMedia(elsewhere.id).stackId);
        assertEquals(0,db.getMedia(otherName.id).stackId);
        assertEquals(0,stacks.groupChangedNames(scan));
    }

    @Test public void incrementalPairingSkipsHiddenOfflineExcludedAndPartialOldStacks()throws Exception{
        var scan=new StackRepository.ScanNames(new TransferVisibility(db),()->false);
        for(String flag:List.of("hidden","offline","excluded","is_video")){
            var first=image(flag+".png","A/",1,1,1,5);
            var second=image(flag+".jpg","A/",2,1,1,5);
            db.getWritableDatabase().execSQL("UPDATE media SET "+flag+"=1 WHERE id="+second.id);
            scan.add(first);
        }
        var a=image("version.png","A/",1,1,1,5);
        var unrelated=image("expression.jpg","A/",2,1,1,7);
        var latest=image("version.jpg","A/",3,1,1,7);
        long original=stacks.group(List.of(a.id,unrelated.id),null);
        scan.add(latest);
        assertEquals(0,stacks.groupChangedNames(scan));
        assertEquals(original,db.getMedia(a.id).stackId);
        assertEquals(original,db.getMedia(unrelated.id).stackId);
        assertEquals(0,db.getMedia(latest.id).stackId);
    }

    @Test public void backupRoundTripPreservesMembershipAndExplicitCover() throws Exception {
        Models.MediaItem a=image("a.jpg","A/",20,50,50,10);
        Models.MediaItem b=image("b.png","A/",30,50,50,10);
        long group=stacks.group(List.of(a.id,b.id),null);
        stacks.covers(java.util.Map.of(group,a.id),null);
        java.io.File archive=new java.io.File(context.getCacheDir(),"stack-test.zip");
        android.net.Uri uri=android.net.Uri.fromFile(archive);
        LibraryBackup.export(context,uri,new LibraryBackup.Options(false,false,false),null);
        org.json.JSONObject stage=LibraryBackup.inspect(context,uri);
        try {
            stacks.remove(List.of(a.id,b.id),null);
            assertFalse(StackRepository.hasStacks(db));
            LibraryBackup.restore(context,stage);
            assertEquals(group,db.getMedia(a.id).stackId);
            assertEquals(group,db.getMedia(b.id).stackId);
            try(var cursor=db.getReadableDatabase().rawQuery("SELECT cover_media_id FROM media_stacks WHERE id=?",
                    StackRepository.args(List.of(group)))){
                assertTrue(cursor.moveToFirst());
                assertEquals(a.id,cursor.getLong(0));
            }
        } finally {LibraryBackup.discardStage(context,stage);}
    }

    private void move(long id,String folder) {
        db.getWritableDatabase().execSQL("UPDATE media SET folder_key=?,relative_path=? WHERE id=?",
                new Object[]{folder,folder+"/",id});
    }
}
