package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowContentResolver;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ManualRestoreTest {
    private final LibraryDatabaseTest library=new LibraryDatabaseTest();
    private AppDatabase db;

    @Before public void setUp() throws Exception {
        library.setup();
        db=library.db;
    }

    private Models.MediaItem annotated(String name) throws Exception {
        var m=library.media(name);
        db.addTagToMedia(m.id,"草稿","MANUAL",1);
        db.setRating(m.id,5);
        db.setFavorite(m.id,true);
        return m;
    }

    private void manual(List<Long> ids,boolean confirm) {
        try(var controller=Robolectric.buildActivity(Activity.class).setup().visible()){
            AtomicBoolean refreshed=new AtomicBoolean();
            SelectionActions.metadata(controller.get(),ids,true,()->refreshed.set(true));
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(Shadows.shadowOf(dialog).getMessage().toString().contains("清空"));
            dialog.getButton(confirm?AlertDialog.BUTTON_POSITIVE:AlertDialog.BUTTON_NEGATIVE).performClick();
            ActionBarsTest.settle();
            assertEquals(confirm,refreshed.get());
        }
    }

    private void unchanged(long id) {
        assertEquals("草稿",db.getTagsForMedia(id).get(0).name);
        assertEquals(5,db.getMedia(id).rating);
        assertTrue(db.getMedia(id).favorite);
        assertEquals("PENDING",library.state(id));
    }

    private void cleared(long id) {
        assertTrue(db.getTagsForMedia(id).isEmpty());
        assertEquals(0,db.getMedia(id).rating);
        assertFalse(db.getMedia(id).favorite);
        assertEquals(1,library.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE media_id="+id
                +" AND status='SAVED' AND baseline_hash IS NULL AND file_modified=0 AND file_size=0 AND saved_at>0 AND error IS NULL"));
        assertEquals(0,library.scalar("SELECT COUNT(*) FROM sidecar_receipts WHERE media_id="+id));
    }

    @Test public void manualRestoreWithoutAnyPreviousXmpIsExplicitScopedAndDurable() throws Exception {
        var m=annotated("never-saved.jpg");
        var other=annotated("other.jpg");
        File source=new File(m.path);
        byte[] original=Files.readAllBytes(source.toPath());
        long album=db.createAlbum("测试相册",null,false,null);
        db.addToAlbum(album,List.of(m.id));
        SidecarManager manager=new SidecarManager(library.context,db);
        assertEquals(SidecarManager.ScanImport.NO_FILE,manager.importForScan(m));
        manual(List.of(m.id),false);
        unchanged(m.id);
        manual(List.of(m.id),true);
        cleared(m.id);
        unchanged(other.id);
        assertEquals(1,library.scalar("SELECT COUNT(*) FROM album_items WHERE media_id="+m.id));
        assertFalse(new File(library.directory,"never-saved.xmp").exists());
        assertArrayEquals(original,Files.readAllBytes(source.toPath()));
        var embedded=new XmpCodec.Data();
        embedded.tagsPresent=true;
        embedded.tags.add("内嵌");
        embedded.rating=4;
        EmbeddedMetadata.apply(library.context,m,embedded);
        cleared(m.id);
        db.setRating(m.id,2);
        assertEquals("PENDING",library.state(m.id));
    }

    @Test public void deletedSidecarAndValidLegacyRestoreEvenAfterAnUnreadableItem() throws Exception {
        var invalid=annotated("broken.png");
        Files.write(new File(library.directory,"broken.xmp").toPath(),"<broken>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var deleted=annotated("removed.png");
        var manager=new SidecarManager(library.context,db);
        assertTrue(manager.exportById(deleted.id));
        Files.delete(new File(library.directory,"removed.xmp").toPath());
        db.setRating(deleted.id,3);
        db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO sidecar_receipts(media_id,revision,expected_hash,target) VALUES(?,?,?,?)",
                new Object[]{deleted.id,manager.job(deleted.id).revision,"old","old"});
        var legacy=annotated("full.png");
        File xmp=new File(library.directory,"full.png.XMP");
        byte[] bytes=XmpCodec.write(null,List.of("磁盘"),2,false);
        Files.write(xmp.toPath(),bytes);
        manual(List.of(invalid.id,deleted.id,legacy.id),true);
        unchanged(invalid.id);
        cleared(deleted.id);
        assertEquals("SAVED",library.state(legacy.id));
        assertEquals("磁盘",db.getTagsForMedia(legacy.id).get(0).name);
        assertEquals(2,db.getMedia(legacy.id).rating);
        assertFalse(db.getMedia(legacy.id).favorite);
        assertArrayEquals(bytes,Files.readAllBytes(xmp.toPath()));
    }

    @Test public void unavailableMediaAndConflictingNamesNeverCountAsEmpty() throws Exception {
        var offline=annotated("offline.jpg");
        var missing=annotated("missing.jpg");
        var both=annotated("dual.jpg");
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{offline.id});
        Files.delete(new File(missing.path).toPath());
        Files.write(new File(library.directory,"dual.xmp").toPath(),XmpCodec.write(null,List.of("A"),2,false));
        Files.write(new File(library.directory,"dual.jpg.xmp").toPath(),XmpCodec.write(null,List.of("B"),1,true));
        manual(List.of(offline.id,missing.id,both.id),true);
        unchanged(offline.id);
        unchanged(missing.id);
        unchanged(both.id);
    }

    @Test public void incompleteDocumentListingCannotProveThatTheSidecarIsMissing() throws Exception {
        Bundle extras=new Bundle();
        ShadowContentResolver.registerProviderInternal("restore.test",new ContentProvider(){
            @Override public boolean onCreate(){return true;}
            @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String sort){
                MatrixCursor cursor=new MatrixCursor(columns);
                cursor.addRow(new Object[]{"root/a","photo.jpg",1L,3L});
                cursor.setExtras(extras);
                return cursor;
            }
            @Override public String getType(Uri uri){return null;}
            @Override public Uri insert(Uri uri,ContentValues values){return null;}
            @Override public int delete(Uri uri,String where,String[] args){return 0;}
            @Override public int update(Uri uri,ContentValues values,String where,String[] args){return 0;}
        });
        StorageAccess access=new StorageAccess(library.context);
        var dir=new StorageAccess.Ref(Uri.parse("content://restore.test/tree/root/document/root"),null);
        extras.putBoolean(DocumentsContract.EXTRA_LOADING,true);
        assertThrows(IOException.class,()->access.listForRestore(dir,"photo.jpg"));
        extras.clear();
        extras.putString(DocumentsContract.EXTRA_ERROR,"unavailable");
        assertThrows(IOException.class,()->access.listForRestore(dir,"photo.jpg"));
        extras.clear();
        assertThrows(IOException.class,()->access.listForRestore(dir,"missing.jpg"));
        assertTrue(access.listForRestore(dir,"photo.jpg").containsKey("photo.jpg"));
    }
}
