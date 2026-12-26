package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CategoryCoversTest {
    Context context;AppDatabase db;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();context=RuntimeEnvironment.getApplication();db=AppDatabase.get(context);}
    Models.MediaItem image(String name,String folder){Models.MediaItem m=new Models.MediaItem();m.name=name;m.uri="content://covers/"+name;m.relativePath=folder+"/";m.path="/storage/emulated/0/"+folder+"/"+name;m.width=800;m.height=1200;m.dateModified=123456;m.id=db.upsertMedia(m);return db.getMedia(m.id);}
    String folderCover(String key){return find(db.getFolderTree(),key);}
    String find(List<Models.FolderNode> rows,String key){for(Models.FolderNode n:rows){if(n.path.equals(key))return n.coverUri;String found=find(n.children,key);if(found!=null)return found;}return null;}
    long scalar(String sql){try(Cursor c=db.getReadableDatabase().rawQuery(sql,null)){c.moveToFirst();return c.getLong(0);}}
    @Test public void defaultCoversFollowMediaSortWhileExplicitCoversSurvive(){
        Models.MediaItem a=image("a.jpg","Pictures/Test"),b=image("b.mp4","Pictures/Test");
        db.getWritableDatabase().execSQL("UPDATE media SET is_video=1 WHERE id=?",new Object[]{b.id});
        long album=db.createAlbum("相册",null,false,null);
        long tag=db.createTag("标签");
        db.addToAlbum(album,Arrays.asList(a.id,b.id));
        for(long id:new long[]{a.id,b.id}){db.addTagToMedia(id,tag,"MANUAL",1);db.setRating(id,4);}
        String folder="primary|Pictures/Test";
        android.content.SharedPreferences preferences=context.getSharedPreferences("display",0);
        preferences.edit().putString("sort","name").putBoolean("sortAscending",false).commit();
        assertEquals(b.uri,db.getAlbumCoverUri(album));
        assertEquals(b.uri,folderCover(folder));
        assertEquals(b.uri,TagCatalog.load(db,TagGroups.ALL,"标签","name",true,false).get(0).coverUri);
        assertEquals(b.uri,CategoryCovers.ratingCover(db,4));
        assertNull(folderCover("primary|Pictures"));
        CategoryCovers.album(db,album,a.id);CategoryCovers.folder(db,folder,a.id);
        TagCatalog.cover(db,tag,a.id);CategoryCovers.rating(db,4,a.id);
        preferences.edit().putString("sort","modified").commit();
        assertEquals(a.uri,db.getAlbumCoverUri(album));
        assertEquals(a.uri,folderCover(folder));
        assertEquals(a.uri,TagCatalog.load(db,TagGroups.ALL,"标签","name",true,false).get(0).coverUri);
        assertEquals(a.uri,CategoryCovers.ratingCover(db,4));
        CategoryCovers.album(db,album,0);CategoryCovers.folder(db,folder,0);
        TagCatalog.cover(db,tag,0);CategoryCovers.rating(db,4,0);
        assertEquals(b.uri,db.getAlbumCoverUri(album));
        assertEquals(b.uri,folderCover(folder));
        assertEquals(b.uri,TagCatalog.load(db,TagGroups.ALL,"标签","name",true,false).get(0).coverUri);
        assertEquals(b.uri,CategoryCovers.ratingCover(db,4));
    }
    @Test public void folderCoverScopesChildrenAndStorageVolumesAndCanReset(){
        Models.MediaItem first=image("first.jpg","Pictures/Test"),child=image("child.jpg","Pictures/Test/Sub"),other=image("other.jpg","Pictures/Other");
        String parentAutomatic=folderCover("primary|Pictures");try{CategoryCovers.folder(db,"primary|Pictures/Test",child.id);fail();}catch(IllegalArgumentException expected){}CategoryCovers.folder(db,"primary|Pictures/Test",first.id);assertEquals(first.uri,folderCover("primary|Pictures/Test"));
        assertEquals(parentAutomatic,folderCover("primary|Pictures"));
        try{CategoryCovers.folder(db,"primary|Pictures/Test",other.id);fail();}catch(IllegalArgumentException expected){}
        try{CategoryCovers.folder(db,"sdcard|Pictures/Test",child.id);fail();}catch(IllegalArgumentException expected){}
        CategoryCovers.folder(db,"primary|Pictures/Test",0);assertEquals(first.uri,folderCover("primary|Pictures/Test"));
    }
    @Test public void batchedTagCoversFollowTheirOwnMediaOrderAndFallback(){
        Models.MediaItem a=image("a.jpg","Pictures/Test"),b=image("b.jpg","Pictures/Test");
        long custom=db.createTag("自定义"),fallback=db.createTag("默认");
        for(long tag:new long[]{custom,fallback})for(long media:new long[]{a.id,b.id})db.addTagToMedia(media,tag,"MANUAL",1);
        LibraryQuery scope=new LibraryQuery();
        scope.mode="tag";scope.id=custom;
        CustomOrder.save(db,scope,List.of(b.id,a.id));
        context.getSharedPreferences("display",0).edit().putString("sort","custom").putBoolean("sortAscending",true).apply();
        Map<Long,String> covers=new HashMap<>();
        for(Models.Tag tag:TagCatalog.load(db,TagGroups.ALL,"","name",true,false))covers.put(tag.id,tag.coverUri);
        assertEquals(b.uri,covers.get(custom));
        assertEquals(b.uri,covers.get(fallback));
        // Persist sticky covers via readCatalog, then add newer media & change sort -> TagCatalog.load keeps sticky cover
        TagCatalog.readCatalog(db,TagGroups.ALL,false);
        TagCatalog.flushPendingCacheWrites();
        Models.MediaItem c=image("c.jpg","Pictures/Test");
        db.addTagToMedia(c.id,fallback,"MANUAL",1);
        context.getSharedPreferences("display",0).edit().putString("sort","name").putBoolean("sortAscending",true).apply();
        covers.clear();
        for(Models.Tag tag:TagCatalog.load(db,TagGroups.ALL,"","name",true,false))covers.put(tag.id,tag.coverUri);
        assertEquals(b.uri,covers.get(fallback));
    }
    @Test public void deletedOfflineAndMovedCoversFallBackWithoutWritingMetadata(){
        Models.MediaItem first=image("a.jpg","Pictures/Test"),chosen=image("b.jpg","Pictures/Test");long album=db.createAlbum("相册",null,false,null);db.addToAlbum(album,Arrays.asList(first.id,chosen.id));
        long tag=db.createTag("标签");db.addTagToMedia(first.id,tag,"MANUAL",1);db.addTagToMedia(chosen.id,tag,"MANUAL",1);
        CategoryCovers.folder(db,"primary|Pictures/Test",chosen.id);CategoryCovers.album(db,album,chosen.id);TagCatalog.cover(db,tag,chosen.id);
        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED'");
        for(String field:new String[]{"deleted","offline","excluded"}){
            db.getWritableDatabase().execSQL("UPDATE media SET "+field+"=1 WHERE id=?",new Object[]{chosen.id});
            assertEquals(first.uri,folderCover("primary|Pictures/Test"));assertEquals(first.uri,db.getAlbumCoverUri(album));assertEquals(first.uri,TagCatalog.load(db,TagGroups.ALL,"标签","name",true,false).get(0).coverUri);
            try{CategoryCovers.album(db,album,chosen.id);fail();}catch(IllegalArgumentException expected){}
            db.getWritableDatabase().execSQL("UPDATE media SET "+field+"=0 WHERE id=?",new Object[]{chosen.id});
        }
        db.getWritableDatabase().execSQL("UPDATE media SET uri='content://covers/renamed',name='renamed.jpg' WHERE id=?",new Object[]{chosen.id});assertEquals("content://covers/renamed",folderCover("primary|Pictures/Test"));
        db.getWritableDatabase().execSQL("UPDATE media SET folder_key='Pictures/Elsewhere' WHERE id=?",new Object[]{chosen.id});assertEquals(first.uri,folderCover("primary|Pictures/Test"));
        assertEquals(0,scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE status<>'SAVED'"));assertEquals(123456,db.getMedia(chosen.id).dateModified);
        db.getWritableDatabase().delete("media","id=?",new String[]{""+chosen.id});assertEquals(0,scalar("SELECT COUNT(*) FROM folder_covers"));
    }
    @Test public void choosesVideoCoversForEveryOrdinaryCategory(){
        Models.MediaItem video = image("recording.mkv","Pictures/Clips");
        db.getWritableDatabase().execSQL("UPDATE media SET is_video=1 WHERE id=?", new Object[]{video.id});
        long album = db.createAlbum("视频相册",null,false,null);
        long tag = db.createTag("视频标签");
        db.addToAlbum(album,List.of(video.id));
        db.addTagToMedia(video.id,tag,"MANUAL",1);
        db.setRating(video.id,4);
        String folder = "primary|Pictures/Clips";
        CategoryCovers.folder(db,folder,video.id);
        CategoryCovers.album(db,album,video.id);
        TagCatalog.cover(db,tag,video.id);
        CategoryCovers.rating(db,4,video.id);
        assertEquals(video.uri,folderCover(folder));
        assertEquals(video.uri,db.getAlbumCoverUri(album));
        assertEquals(video.uri,TagCatalog.load(db,TagGroups.ALL,"视频标签","name",true,false).get(0).coverUri);
        assertEquals(video.uri,CategoryCovers.ratingCover(db,4));
        assertEquals(video.uri,CategoryCovers.loadRatingStats(db).get(4).coverUri);
        assertTrue(ThumbnailLoader.isLikelyVideoUri("file:///clips/clip.m2ts"));
        assertTrue(ThumbnailLoader.isLikelyVideoUri("file:///clips/clip.rmvb"));

        db.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{video.id});
        assertFalse(CategoryCovers.available(db,video.id));
        assertThrows(IllegalArgumentException.class,()->CategoryCovers.folder(db,folder,video.id));
        assertThrows(IllegalArgumentException.class,()->CategoryCovers.rating(db,4,video.id));
        assertNull(CategoryCovers.ratingCover(db,4));
    }

    @Test public void albumAndSmartAlbumCoversCanBeChosenAndRestored(){
        Models.MediaItem first=image("album.jpg","Pictures/Test"),external=image("outside.jpg","Pictures/Other");long album=db.createAlbum("相册",null,false,null);db.addToAlbum(album,Collections.singletonList(first.id));
        CategoryCovers.album(db,album,external.id);assertEquals(external.uri,db.getAlbumCoverUri(album));assertEquals(1,db.getAlbum(album).count);
        CategoryCovers.album(db,album,0);assertEquals(first.uri,db.getAlbumCoverUri(album));
        SmartRule rule=new SmartRule();rule.conditions.add(new SmartRule.Condition("name","contains","album"));long smart=db.createAlbum("智能",null,true,rule.toJson());assertEquals(first.uri,db.getAlbumCoverUri(smart));CategoryCovers.album(db,smart,external.id);assertEquals(external.uri,db.getAlbumCoverUri(smart));CategoryCovers.album(db,smart,0);assertEquals(first.uri,db.getAlbumCoverUri(smart));
    }
    @Test public void folderCoversRoundTripThroughLibraryBackupAndOldBackupsRemainReadable()throws Exception{
        Models.MediaItem m=image("backup.jpg","Pictures/Test");CategoryCovers.folder(db,"primary|Pictures/Test",m.id);ByteArrayOutputStream bytes=new ByteArrayOutputStream();LibraryBackup.write(db.getReadableDatabase(),bytes);File file=new File(context.getCacheDir(),"cover-backup.zip");Files.write(file.toPath(),bytes.toByteArray());
        CategoryCovers.folder(db,"primary|Pictures/Test",0);LibraryBackup.restore(context,LibraryBackup.inspect(context,Uri.fromFile(file)));assertEquals(1,scalar("SELECT COUNT(*) FROM folder_covers"));
        db.getWritableDatabase().execSQL("UPDATE media SET offline=0");assertEquals(m.uri,folderCover("primary|Pictures/Test"));
    }
    @Test public void versionEightUpgradePreservesExistingAlbumAndTagCovers()throws Exception{
        Models.MediaItem m=image("upgrade.jpg","Pictures/Test");long album=db.createAlbum("相册",null,false,null),tag=db.createTag("标签");db.addTagToMedia(m.id,tag,"MANUAL",1);CategoryCovers.album(db,album,m.id);TagCatalog.cover(db,tag,m.id);
        db.getWritableDatabase().execSQL("DROP TABLE folder_covers");db.getWritableDatabase().setVersion(8);db.close();java.lang.reflect.Field singleton=AppDatabase.class.getDeclaredField("INSTANCE");singleton.setAccessible(true);singleton.set(null,null);db=AppDatabase.get(context);
        assertEquals(AppDatabase.DB_VERSION,db.getReadableDatabase().getVersion());assertEquals(m.uri,db.getAlbumCoverUri(album));assertEquals(m.uri,TagCatalog.load(db,TagGroups.ALL,"标签","name",true,false).get(0).coverUri);CategoryCovers.folder(db,"primary|Pictures/Test",m.id);assertEquals(m.uri,folderCover("primary|Pictures/Test"));
        File[] oldBackups=new File(context.getFilesDir(),"migration-backups").listFiles((dir,name)->name.startsWith("schema-8-"));assertNotNull(oldBackups);assertTrue(oldBackups.length>0);
    }
    void waitFor(CoverPicker picker)throws Exception{for(int n=0;n<100;n++){Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();if(!picker.loading)return;Thread.sleep(20);}fail("picker did not finish");}
    @Test public void selectionMenuLabelAndClickFollowTheActiveCategory(){
        Models.MediaItem a=image("menu-a.jpg","Pictures/Test"),b=image("menu-b.jpg","Pictures/Test");long album=db.createAlbum("相册",null,false,null),tag=db.createTag("标签");db.addTagToMedia(b.id,tag,"MANUAL",1);CategoryCovers.folder(db,"primary|Pictures/Test",a.id);CategoryCovers.album(db,album,a.id);
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            android.widget.Button anchor=new android.widget.Button(host.get());host.get().setContentView(anchor);LibraryQuery q=new LibraryQuery();q.mode="tag";q.id=tag;
            android.widget.PopupMenu menu=SelectionActions.show(host.get(),anchor,Collections.singletonList(b.id),q,()->{});assertEquals("设置为标签的缩略图",menu.getMenu().findItem(6).getTitle());assertEquals("隐藏所选媒体",menu.getMenu().findItem(12).getTitle());assertEquals(host.get().getString(R.string.origin_set),menu.getMenu().findItem(48).getTitle());
            boolean preview = "preview".equals(BuildConfig.BUILD_TYPE);
            var ocr = menu.getMenu().findItem(51);
            if (preview) {
                assertNotNull(ocr);
                assertEquals("识别图片文字", ocr.getTitle());
                assertTrue(ocr.isEnabled());
            } else {
                assertNull(ocr);
            }
            assertEquals(preview ? 15 : 14, menu.getMenu().size());
            menu.getMenu().performIdentifierAction(6,0);menu.dismiss();assertEquals(b.uri,TagCatalog.load(db,TagGroups.ALL,"标签","name",true,false).get(0).coverUri);assertEquals(a.uri,folderCover("primary|Pictures/Test"));assertEquals(a.uri,db.getAlbumCoverUri(album));
            q.mode="album";q.id=album;menu=SelectionActions.show(host.get(),anchor,Collections.singletonList(b.id),q,()->{});assertEquals("设置为相册的缩略图",menu.getMenu().findItem(6).getTitle());menu.getMenu().performIdentifierAction(6,0);menu.dismiss();assertEquals(b.uri,db.getAlbumCoverUri(album));assertEquals(a.uri,folderCover("primary|Pictures/Test"));
            q=CategoryCovers.folderQuery("primary|Pictures/Test");menu=SelectionActions.show(host.get(),anchor,Collections.singletonList(b.id),q,()->{});assertEquals("设置为文件夹的缩略图",menu.getMenu().findItem(6).getTitle());menu.getMenu().performIdentifierAction(6,0);menu.dismiss();assertEquals(b.uri,folderCover("primary|Pictures/Test"));
            q.mode="smart";q.id=album;assertEquals("设置为相册的缩略图",SelectionActions.coverLabel(q));
            for(String mode:Arrays.asList("filter","folder","tag")){q=new LibraryQuery();q.mode=mode;q.folder="primary|Pictures/Test";q.id=tag;if(mode.equals("folder"))q.categoryCover=false;if(mode.equals("tag"))q.filter="pending";menu=SelectionActions.show(host.get(),anchor,Collections.singletonList(b.id),q,()->{});if(mode.equals("folder")){assertNotNull(menu.getMenu().findItem(6));assertTrue(menu.getMenu().findItem(6).isEnabled());}else{assertNull(menu.getMenu().findItem(6));}menu.dismiss();}
            q=CategoryCovers.folderQuery("primary|Pictures/Test");String originalScope=CustomOrder.scope(q);q.categoryCover=false;assertFalse(LibraryQuery.parse(q.json()).categoryCover);assertEquals(originalScope,CustomOrder.scope(q));
        }
    }
    @Test public void pictureActionsTargetOnlyTheCurrentCategory(){
        Models.MediaItem m=image("current.jpg","Pictures/Test");long album=db.createAlbum("相册",null,false,null),tag=db.createTag("标签");db.addTagToMedia(m.id,tag,"MANUAL",1);
        LibraryQuery q=new LibraryQuery();assertNull(CategoryCovers.currentAction(q));q.mode="smart";assertNull(CategoryCovers.currentAction(q));
        try(ActivityController<Activity> c=Robolectric.buildActivity(Activity.class).setup()){
            q=CategoryCovers.folderQuery("primary|Pictures/Test");assertEquals("设为当前文件夹缩略图",CategoryCovers.currentAction(q));CategoryCovers.current(c.get(),q,m.id,()->{});assertEquals(m.uri,folderCover(q.folder));assertEquals(0,db.getAlbum(album).coverMediaId);
            q.mode="tag";q.id=tag;assertEquals("设为当前标签缩略图",CategoryCovers.currentAction(q));CategoryCovers.current(c.get(),q,m.id,()->{});assertEquals(m.uri,TagCatalog.load(db,TagGroups.ALL,"标签","name",true,false).get(0).coverUri);
            q.mode="album";q.id=album;assertEquals("设为当前相册缩略图",CategoryCovers.currentAction(q));CategoryCovers.current(c.get(),q,m.id,()->{});assertEquals(m.uri,db.getAlbumCoverUri(album));assertEquals(0,db.getAlbum(album).count);
        }
    }
    @Test public void thumbnailPickerPagesPastTwoHundredAndIgnoresDismissedRequests()throws Exception{
        for(int n=0;n<205;n++)image(String.format(Locale.ROOT,"image-%03d.jpg",n),"Pictures/Test");
        Models.MediaItem video=image("video.mp4","Pictures/Test");db.getWritableDatabase().execSQL("UPDATE media SET is_video=1 WHERE id=?",new Object[]{video.id});
        try(ActivityController<Activity> c=Robolectric.buildActivity(Activity.class).setup()){
            List<Long> selected=new ArrayList<>();CoverPicker picker=new CoverPicker(c.get(),CategoryCovers.folderQuery("primary|Pictures/Test"),m->selected.add(m.id));picker.show();waitFor(picker);assertEquals(60,picker.items.size());assertTrue(picker.hasNext);
            picker.load(3);waitFor(picker);assertEquals(26,picker.items.size());assertFalse(picker.hasNext);assertTrue(picker.previous.isEnabled());
            picker.search.setText("image-204");Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(200,TimeUnit.MILLISECONDS);waitFor(picker);assertEquals(1,picker.items.size());assertEquals(0,picker.page);assertEquals("image-204.jpg",picker.items.get(0).name);
            picker.grid.performItemClick(null,0,picker.items.get(0).id);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();assertEquals(1,selected.size());assertTrue(picker.closed);
            CoverPicker cancelled=new CoverPicker(c.get(),new LibraryQuery(),m->fail());cancelled.show();cancelled.dialog.dismiss();Thread.sleep(50);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();assertTrue(cancelled.items.isEmpty());
        }
    }
}
