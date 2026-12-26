package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.ParcelFileDescriptor;
import com.animeshelf.app.Models.MediaItem;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, shadows=OcrAccessTest.Stat.class, instrumentedPackages="com.animeshelf.app")
public class OcrAccess335Test {
    @Rule public TemporaryFolder files = new TemporaryFolder();
    private Application app;
    private AppDatabase library;
    private OcrIndex index;

    @Before public void setUp() throws Exception {
        app = OcrIndexTest.cleanApp();
        library = AppDatabase.get(app);
        index = OcrIndex.get(app);
        OcrAccessTest.Stat.inode = 135;
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
    }

    @After public void close() {
        OcrAccessTest.Stat.opened = null;
        OcrIndexTest.closeApp(app);
    }

    private MediaItem image(int providerId, Photos provider) throws Exception {
        var file = files.newFile(providerId+".jpg").getCanonicalFile();
        Files.write(file.toPath(),new byte[]{1,2,3});
        var item = new MediaItem();
        item.name = file.getName();
        item.path = file.getPath();
        item.relativePath = "Pictures/";
        item.uri = provider==null ? Uri.fromFile(file).toString()
                : "content://media/external_primary/images/media/"+providerId;
        item.size = file.length();
        item.dateModified = file.lastModified();
        item.mime = "image/jpeg";
        item.id = library.upsertMedia(item);
        if (provider!=null) provider.files.put(""+providerId,file);
        return item;
    }

    private OcrIndex.Entry cache(MediaItem item) throws IOException {
        String stamp = OcrAccess.check(app,item).stamp();
        index.put(item,stamp,false,false,List.of(OcrIndexTest.line("签名")));
        return index.entry(item.id);
    }

    private OcrMatches find() {
        return OcrLookup.search(library,"签名",null,false,new CancellationSignal(),null);
    }

    private void clean() {
        OcrBatchFiles.update(app,OcrBatchFiles.Action.INVALID,null,null);
    }

    @Test public void unavailableDirectFileCannotShowOrCopyButReturnsWithoutNewRecognition() throws Exception {
        var item=image(1,null);
        var saved=cache(item);
        var access=OcrAccess.check(app,item);
        File original=new File(item.path), moved=new File(files.getRoot(),"unavailable.jpg");
        assertTrue(original.renameTo(moved));
        assertThrows(IOException.class,()->access.recheck(app));
        assertEquals(0,find().ids.length);
        OcrBatchFiles.audit(app,new CancellationSignal());
        clean();
        assertEquals(saved,index.entry(item.id));
        assertTrue(moved.renameTo(original));
        assertArrayEquals(new long[]{item.id},find().ids);
        OcrAccessTest.Stat.inode++;
        assertEquals(0,find().ids.length);
        clean();
        assertNull(index.entry(item.id));
    }

    @Test public void pendingTransferAndOfflineAreTemporaryButHiddenIsARevocation() throws Exception {
        var item=image(1,null);
        var saved=cache(item);
        var sql=library.getWritableDatabase();
        sql.execSQL("INSERT INTO file_journal(media_id,status,operation) VALUES(?,'STAGING','MOVE')",new Object[]{item.id});
        clean();
        assertEquals(saved,index.entry(item.id));
        assertEquals(0,find().ids.length);
        sql.execSQL("DELETE FROM file_journal");
        sql.execSQL("UPDATE media SET offline=1");
        clean();
        assertEquals(saved,index.entry(item.id));
        sql.execSQL("UPDATE media SET offline=0");
        assertEquals(1,find().ids.length);
        sql.execSQL("UPDATE media SET hidden=1");
        sql.execSQL("UPDATE media SET hidden=0");
        assertEquals(0,find().ids.length);
        var cancelled=new CancellationSignal();
        cancelled.cancel();
        assertThrows(OperationCanceledException.class,()->OcrLookup.drain(app,cancelled));
        assertTrue(OcrLookup.revoked(library,item.id));
        OcrLookup.drain(app);
        assertFalse(OcrLookup.revoked(library,item.id));
        assertNull(index.entry(item.id));
    }

    public static final class Photos extends ContentProvider {
        final Map<String,File> files=new HashMap<>();
        int points,pages,opens;
        boolean offline,noDescriptor,rejectBatch,changed;
        CancellationSignal cancel;
        Runnable afterRead;
        @Override public boolean onCreate(){return true;}
        @Override public Cursor query(Uri uri,String[] fields,String where,String[] args,String sort){
            if (offline) return null;
            boolean multiple=where!=null;
            if (multiple) {
                pages++;
                if (cancel!=null) cancel.cancel();
                if (rejectBatch) return null;
            } else {
                points++;
                args=new String[]{uri.getLastPathSegment()};
            }
            var result=new MatrixCursor(fields);
            for (String id : args) {
                var file=files.get(id);
                if (file==null) continue;
                var row=result.newRow();
                for (String field : fields) row.add(switch(field) {
                    case "_id" -> id;
                    case "relative_path" -> "Pictures/";
                    case "_display_name" -> file.getName();
                    case "generation_modified" -> changed ? 6 : 5;
                    default -> 0;
                });
            }
            return result;
        }
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
            opens++;
            if (noDescriptor) throw new FileNotFoundException("transient fixture failure");
            File file=files.get(uri.getLastPathSegment());
            OcrAccessTest.Stat.opened=file;
            if (afterRead!=null) {
                Runnable callback=afterRead;
                afterRead=null;
                callback.run();
            }
            return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public String getType(Uri uri){return "image/jpeg";}
        @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
        @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new UnsupportedOperationException();}
        @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException();}
    }

    @Test public void failedProviderOrDescriptorIsNotProofOfReplacement() throws Exception {
        var photos=Robolectric.setupContentProvider(Photos.class,"media");
        var item=image(51,photos);
        var saved=cache(item);
        photos.offline=true;
        var temporarilyMissing=find();
        assertTrue(temporarilyMissing.failed);
        assertTrue(temporarilyMissing.notice.contains("文件与权限"));
        assertFalse(temporarilyMissing.notice.contains("重新识别"));
        assertEquals(0,temporarilyMissing.ids.length);
        clean();
        assertEquals(saved,index.entry(item.id));
        photos.offline=false;
        photos.noDescriptor=true;
        assertThrows(IOException.class,()->OcrAccess.check(app,item));
        clean();
        assertEquals(saved,index.entry(item.id));
        photos.noDescriptor=false;
        assertArrayEquals(new long[]{item.id},find().ids);
        photos.changed=true;
        var replaced=find();
        assertTrue(replaced.failed);
        assertTrue(replaced.notice.contains("重新识别"));
        assertEquals(0,replaced.ids.length);
        clean();
        assertNull(index.entry(item.id));
    }

    @Test public void pointAndPageMetadataAgreeAndEveryDescriptorIsStillVerified() throws Exception {
        var photos=Robolectric.setupContentProvider(Photos.class,"media");
        final int count=24;
        long[] ids=new long[count];
        for(int i=0;i<count;i++){
            var item=image(300+i,photos);
            cache(item);
            ids[i]=item.id;
        }
        photos.points=photos.opens=0;
        assertArrayEquals(ids,find().ids);
        assertEquals(1,photos.pages);
        assertEquals(0,photos.points);
        assertEquals(count,photos.opens);
        photos.rejectBatch=true;
        assertArrayEquals(ids,find().ids);
        assertEquals(count,photos.points);
        assertEquals(count*2,photos.opens);
        photos.rejectBatch=false;
        photos.cancel=new CancellationSignal();
        assertThrows(OperationCanceledException.class,
                ()->OcrLookup.search(library,"签名",null,false,photos.cancel,null));
        assertEquals(count*2,photos.opens);
        photos.cancel=null;
        OcrAccessTest.Stat.inode++;
        assertEquals(0,find().ids.length);
    }

    @Test public void revokedDuringProviderIoCannotLeaveVisibleResults() throws Exception {
        var photos=Robolectric.setupContentProvider(Photos.class,"media");
        var first=image(101,photos);
        var other=image(103,photos);
        cache(first);
        cache(other);
        photos.afterRead=()->library.getWritableDatabase().execSQL(
                "UPDATE media SET hidden=1 WHERE id=?",new Object[]{first.id});
        assertArrayEquals(new long[]{other.id},find().ids);
        clean();
        assertNull(index.entry(first.id));
        assertNotNull(index.entry(other.id));
    }

    @Test public void mixedUnverifiedResultsKeepValidHitsButDoNotGrantManagement() throws Exception {
        var valid=image(1,null);
        var missing=image(2,null);
        var changed=image(3,null);
        cache(valid);
        cache(missing);
        cache(changed);
        assertTrue(new File(missing.path).delete());
        Files.write(new File(changed.path).toPath(),new byte[]{1,2,3,4});
        var results=find();
        assertArrayEquals(new long[]{valid.id},results.ids);
        assertTrue(results.failed);
        assertTrue(results.notice.contains("文件与权限"));
        assertTrue(results.notice.contains("重新识别"));
        clean();
        assertNotNull(index.entry(valid.id));
        assertNotNull(index.entry(missing.id));
        assertNull(index.entry(changed.id));
    }
}
