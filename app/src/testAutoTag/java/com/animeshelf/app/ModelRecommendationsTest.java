package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.GridView;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
public class ModelRecommendationsTest {
    private Context context;
    private AppDatabase db;

    @Before public void setup()throws Exception{
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context);
    }

    @Test public void collectionOpensModelScopedGalleryAndDetailsAlignScores()throws Exception{
        Models.MediaItem both=picture("both",1),stale=picture("stale",2);
        score(both,AssistEngine.HARUKA,"blue_sky",240,"rating_g",200);
        score(both,AssistEngine.PIXAI,"blue_sky",220,"short_hair",210);
        score(stale,AssistEngine.PIXAI,"blue_sky",220);
        db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{stale.id});

        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity activity=host.get();
            activity.findViewById(R.id.btnNavigation).performClick();
            android.app.Dialog menu=org.robolectric.shadows.ShadowDialog.getLatestDialog();
            View favorites=menu.findViewById(R.id.navigationFavorites);
            ViewGroup browse=(ViewGroup)favorites.getParent();
            assertSame(menu.findViewById(R.id.navigationAll),browse.getChildAt(0));
            assertSame(favorites,browse.getChildAt(1));
            if(browse.getChildCount()==3)assertSame(menu.findViewById(R.id.navigationPending),browse.getChildAt(2));
            menu.findViewById(R.id.navigationModelRecommendations).performClick();
            ActivitySmokeTest.drain();
            GridView cards=(GridView)((ViewGroup)activity.findViewById(R.id.content)).getChildAt(0);
            assertEquals(2,cards.getCount());
            cards.performItemClick(null,0,cards.getAdapter().getItemId(0));
            Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();
            assertEquals(GalleryActivity.class.getName(),opened.getComponent().getClassName());
            LibraryQuery query=LibraryQuery.parse(opened.getStringExtra("query"));
            assertEquals(AssistEngine.HARUKA.id,query.rule);
            assertEquals(List.of(both.id),query.ids(db));
        }
        ModelRecommendationDetails.Comparison comparison=ModelRecommendationDetails.read(context,both.id);
        ModelRecommendationDetails.Row sky=comparison.rows().stream().filter(row->row.label().equals("blue sky")).findFirst().orElseThrow();
        assertEquals(Integer.valueOf(240),sky.score(AssistEngine.HARUKA));assertEquals(Integer.valueOf(220),sky.score(AssistEngine.PIXAI));
        ModelRecommendationDetails.Row hair=comparison.rows().stream().filter(row->row.label().equals("short hair")).findFirst().orElseThrow();
        assertNull(hair.score(AssistEngine.HARUKA));assertEquals(Integer.valueOf(210),hair.score(AssistEngine.PIXAI));
        assertEquals(Integer.valueOf(200),comparison.rows().stream().filter(row->row.label().equals("普通（G）"))
                .findFirst().orElseThrow().score(AssistEngine.HARUKA));
        assertTrue(ModelRecommendationDetails.read(context,stale.id).rows().isEmpty());
        assertTrue(db.getTagsForMedia(both.id).isEmpty());
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            MediaDetails.show(host.get(),both.id);
            ActivitySmokeTest.drain();
            View dialog=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            View tab=ActivitySmokeTest.text(dialog,"推荐标签");
            assertNotNull(tab);assertTrue(((View)tab.getParent()).performClick());
            ActivitySmokeTest.drain();
            assertNotNull(ActivitySmokeTest.text(dialog,"Haruka Base"));
            assertNotNull(ActivitySmokeTest.text(dialog,"PixAI"));
            assertNotNull(ActivitySmokeTest.text(dialog,"short hair"));
        }
    }

    @Test public void optionalArchiveRestoresBothModelsOnlyToMatchingImageContents()throws Exception{
        Models.MediaItem same=picture("same",1),changed=picture("changed",2);
        score(same,AssistEngine.HARUKA,"blue_sky",240,"rating_g",200);
        score(same,AssistEngine.PIXAI,"short_hair",210);
        score(changed,AssistEngine.HARUKA,"blue_sky",240,"rating_g",200);
        db.addTagToMedia(same.id,"手工标签","MANUAL",1);
        Uri full=archive(true),plain=archive(false);
        assertTrue(ModelRecommendationArchive.advertised(context,full));
        assertFalse(ModelRecommendationArchive.advertised(context,plain));
        restore(plain,true,0);
        assertNull(new AssistStore(db).cachedScore(same.id));
        restore(full,false,0);
        assertEquals(0,countScores());

        restore(full,true,3);
        assertEquals(3,countScores());
        assertNull(new AssistStore(db).cachedScore(same.id));
        File moved=new File(context.getCacheDir(),"moved.jpg");
        Files.move(new File(same.path).toPath(),moved.toPath());
        Files.write(new File(changed.path).toPath(),new byte[]{99,3,4});
        db.getWritableDatabase().execSQL("UPDATE media SET uri=?,offline=0 WHERE id=?",
                new Object[]{mediaUri("moved",moved).toString(),same.id});
        db.getWritableDatabase().execSQL("UPDATE media SET uri=?,offline=0 WHERE id=?",
                new Object[]{mediaUri("changed",new File(changed.path)).toString(),changed.id});
        ModelRecommendationArchive.reconnect(context,db,()->false);
        assertEquals(List.of(same.id),ModelRecommendationBrowser.query(AssistEngine.HARUKA).ids(db));
        assertEquals(List.of(same.id),ModelRecommendationBrowser.query(AssistEngine.PIXAI).ids(db));
        assertEquals(2,countScores());
        assertEquals("手工标签",db.getTagsForMedia(same.id).get(0).name);
        assertFalse(new File(context.getCacheDir(),"moved.xmp").exists());
    }

    @Test public void thumbnailShowsEitherModelAndClearsTheBadgeWhenRecycled()throws Exception{
        picture("blank",1);
        Models.MediaItem wd=picture("wd",2),pixai=picture("pixai",3),stale=picture("stale",4);
        score(wd,AssistEngine.HARUKA); // Even if no feature passes the recommendation threshold.
        score(pixai,AssistEngine.PIXAI,"short_hair",210);
        score(stale,AssistEngine.HARUKA,"blue_sky",240,"rating_g",200);
        db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{stale.id});
        LibraryQuery query=new LibraryQuery();query.sort="name";
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            MediaAdapter adapter=new MediaAdapter(host.get());adapter.setItems(query.page(db,0,10));
            GridView grid=new GridView(host.get());View tile=null;
            for(int i=0;i<adapter.getCount();i++){
                Models.MediaItem image=adapter.getItem(i);tile=adapter.getView(i,tile,grid);
                View badge=tile.findViewById(R.id.badgeModelRead);
                assertSame(tile.findViewById(R.id.badgeStateRow),badge.getParent());
                assertEquals(image.name,image.id==wd.id||image.id==pixai.id?View.VISIBLE:View.GONE,badge.getVisibility());
            }
            assertEquals(4,adapter.getCount());
        }
    }

    @Test public void trashHidesBothModelsUntilRestoreAndPurgeRemovesTheirScores()throws Exception{
        Models.MediaItem image=picture("trash",1);
        score(image,AssistEngine.HARUKA,"blue_sky",240,"rating_g",200);
        score(image,AssistEngine.PIXAI,"short_hair",210);
        FileOperations files=new FileOperations(context);
        files.trash(image,null);
        LibraryQuery trash=new LibraryQuery();trash.filter="trash";
        assertTrue(trash.page(db,0,1).get(0).modelRead);
        assertEquals(2,countScores());
        for(AssistEngine engine:AssistEngine.values()){
            LibraryQuery collection=ModelRecommendationBrowser.query(engine);
            assertEquals(0,collection.count(db));
            collection.filter="trash";assertEquals(0,collection.count(db));
            assertNotNull(new AssistStore(db,engine).cachedScore(image.id));
        }
        files.restore(image,null);
        for(AssistEngine engine:AssistEngine.values()){
            assertEquals(List.of(image.id),ModelRecommendationBrowser.query(engine).ids(db));
        }
        assertTrue(new File(image.path).isFile());
        files.trash(image,null);
        new TrashPurger(context).purge(image.id,null);
        assertEquals(0,countScores());assertNull(db.getMedia(image.id));
    }

    @Test public void fastRestoreKeepsCurrentScoresAtTheRestoredAddress()throws Exception{
        Models.MediaItem original=picture("fast-restore",1);
        score(original,AssistEngine.HARUKA,"blue_sky",240);
        score(original,AssistEngine.PIXAI,"short_hair",210);
        Models.MediaItem trashed=db.getMedia(original.id);
        trashed.uri="file:///trash/fast-restore.jpg";
        android.database.sqlite.SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            AssistStore.relocateTrashScores(sql,original,trashed,original.dateModified,null,null);
            assertTrue(AssistStore.hasScoresAt(sql,original.id,trashed.uri));
            AssistStore.relocateTrashScores(sql,trashed,original,trashed.dateModified,null,original.uri);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}

        for(AssistEngine engine:AssistEngine.values())
            assertNotNull(new AssistStore(db,engine).cachedScore(original.id));
    }

    @Test public void restoresTrialNineScoresOnlyWhenTheTrashFileStillMatches()throws Exception{
        Models.MediaItem same=picture("same-old",1),changed=picture("changed-old",2);
        FileOperations files=new FileOperations(context){
            @Override boolean nativeMovesAvailable(){return true;}
            @Override LocalFileMove.Outcome moveLocalOutcome(File from,File to)throws java.io.IOException{
                Files.move(from.toPath(),to.toPath());
                return LocalFileMove.Outcome.MOVED;
            }
        };
        for(Models.MediaItem image:List.of(same,changed)){
            score(image,AssistEngine.HARUKA,"blue_sky",240,"rating_g",200);
            files.trash(image,null);
            db.getWritableDatabase().execSQL("UPDATE assist_haruka_scores SET uri=?,modified=? WHERE media_id=?",
                    new Object[]{image.uri,image.dateModified,image.id});
        }
        File edited=new File(db.getMedia(changed.id).path);
        Files.write(edited.toPath(),new byte[]{99,3,4});
        assertTrue(edited.setLastModified(changed.dateModified));
        files.restore(same,null);files.restore(changed,null);
        assertEquals(List.of(same.id),ModelRecommendationBrowser.query(AssistEngine.HARUKA).ids(db));
        assertNull(new AssistStore(db).cachedScore(changed.id));
        assertArrayEquals(new byte[]{99,3,4},Files.readAllBytes(new File(changed.path).toPath()));
    }

    @Test public void restoringEitherArchiveUsesOnlyTheFolderMigrationChoice()throws Exception{
        score(picture("archived",1),AssistEngine.HARUKA,"blue_sky",240,"rating_g",200);
        Uri full=archive(true),plain=archive(false);
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            ToolsActivity activity=host.get();
            activity.showRestore();
            activity.selectedBackup(plain);
            ActivitySmokeTest.drain();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            CheckBox migration=(CheckBox)ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"执行文件夹迁移");
            assertNotNull(migration);
            migration.setChecked(true);
            assertNull(ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"还原模型推荐标签数据"));
            activity.selectedBackup(full);
            ActivitySmokeTest.drain();
            assertNull(ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"还原模型推荐标签数据"));
            host.recreate();
            ActivitySmokeTest.drain();
            AlertDialog recreated=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(((CheckBox)ActivitySmokeTest.text(recreated.getWindow().getDecorView(),"执行文件夹迁移")).isChecked());
            assertNull(ActivitySmokeTest.text(recreated.getWindow().getDecorView(),"还原模型推荐标签数据"));
        }
    }

    @Test public void libraryArchivesRestoreAssistRulesWithoutTheOptionalScores()throws Exception{
        Models.MediaItem media=picture("rules",1);
        long linked=db.createTag("蓝天空"),ignored=db.createTag("不要推荐");
        AssistStore store=new AssistStore(db);
        AssistStore.Ignore ignoreTag=new AssistStore.Ignore(ignored,null,"不要推荐");
        AssistStore.Ignore ignoreFeature=new AssistStore.Ignore(0,"outdoors","户外");
        store.link("blue_sky",linked);
        store.ignore(ignoreTag,true);
        store.ignore(ignoreFeature,true);
        store.reject("kimono",0,List.of(media),false);
        store.reject(null,linked,List.of(media),false);
        var sql=db.getWritableDatabase();
        Uri current=archive(false),legacy;
        sql.setVersion(AppDatabase.DB_VERSION-1);
        try{legacy=archive(false);}finally{sql.setVersion(AppDatabase.DB_VERSION);}
        for(Uri backup:List.of(current,legacy)){
            for(String table:List.of("assist_mapping","assist_ignore_tags","assist_ignore_features","assist_rejected","autotag_excluded")){
                sql.delete(table,null,null);
            }
            restore(backup,false,0);
            assertEquals(Long.valueOf(linked),store.mappings().get("blue_sky"));
            assertTrue(store.ignores().containsAll(List.of(ignoreTag,ignoreFeature)));
            assertEquals(1,NavigationMenu.scalar(db,"SELECT COUNT(*) FROM assist_rejected WHERE feature='kimono' AND media_id="+media.id));
            assertEquals(1,NavigationMenu.scalar(db,"SELECT COUNT(*) FROM autotag_excluded WHERE tag_id="+linked+" AND media_id="+media.id));
        }
    }

    private int countScores(){
        return NavigationMenu.scalar(db,"SELECT (SELECT count(*) FROM assist_pixai_scores)+(SELECT count(*) FROM assist_haruka_scores)");
    }
    private Uri archive(boolean models)throws Exception{
        File file=File.createTempFile("recommendations-",".zip",context.getCacheDir());
        LibraryBackup.export(context,Uri.fromFile(file),false,models);
        return mediaUri(file.getName(),file);
    }
    private Uri mediaUri(String name,File file){
        Uri uri=Uri.parse("content://recommendation-test/"+name);
        Shadows.shadowOf(context.getContentResolver()).registerInputStreamSupplier(uri,()->{
            try{return new FileInputStream(file);}catch(FileNotFoundException error){throw new UncheckedIOException(error);}
        });
        return uri;
    }
    private void restore(Uri uri,boolean models,int expected)throws Exception{
        JSONObject archive=LibraryBackup.inspect(context,uri,models);
        try{
            assertEquals(expected,archive.getInt("modelRecommendationCount"));
            LibraryBackup.restore(context,archive);
        }finally{LibraryBackup.discardStage(context,archive);}
    }
    private Models.MediaItem picture(String name,int value)throws Exception{
        File file=new File(context.getCacheDir(),name+".jpg");
        Files.write(file.toPath(),new byte[]{(byte)value,3,4});
        Models.MediaItem item=new Models.MediaItem();
        item.name=file.getName();item.path=file.getPath();item.uri=Uri.fromFile(file).toString();
        item.relativePath="Pictures/";item.volume="primary";item.mime="image/jpeg";
        assertTrue(file.setLastModified(1701234567000L));
        item.size=file.length();item.dateModified=file.lastModified();item.width=64;item.height=64;
        return db.getMedia(db.upsertMedia(item));
    }
    private void score(Models.MediaItem image,AssistEngine engine,Object... features)throws Exception{
        byte[] raw=new byte[engine.outputs];
        List<AssistRank.Feature> vocabulary=AssistRank.load(context,engine);
        for(int i=0;i<features.length;i+=2){
            String name=(String)features[i];
            AssistRank.Feature feature=vocabulary.stream().filter(f->f.key.equals(name)).findFirst().orElseThrow();
            raw[feature.id]=((Integer)features[i+1]).byteValue();
        }
        AssistStore store=new AssistStore(db,engine);
        String token=engine.name()+"-"+image.id;
        store.start(token,engine.request("test"));
        assertTrue(store.cache(image,StorageAccess.hash(Files.readAllBytes(new File(image.path).toPath())),
                AssistStore.pack(raw),token));
        store.finish(token,"DONE","");
    }
}
