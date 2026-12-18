package com.animeshelf.app;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.widget.TextView;

import com.animeshelf.app.imagesearch.SimilarImageClusters;
import com.animeshelf.app.imagesearch.SimilarImagesActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ImageStackNavigationTest {
    private Context context;
    private AppDatabase db;

    @Before public void setup()throws Exception{

        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context);
        assertEquals(0,SimilarReview.pendingGroupCount(db));
        var sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE ids(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM ids WHERE n<56)"
                +" INSERT INTO media(id,uri,name,relative_path,folder_key,mime,date_modified)"
                +" SELECT n,'content://stacks/'||n,'pic-'||n||'.jpg','Pictures/Test/','Pictures/Test',"
                +"'image/jpeg',1700000000000+n FROM ids");
        sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,summary,sscd)"
                +" SELECT id,?,uri,size,date_modified,width,height,X'00',zeroblob(?) FROM media",
                new Object[]{ImageSearchIndex.VERSION,ImageSearchIndex.SSCD_DIMS});
        sql.execSQL("INSERT INTO similar_image_state VALUES(1,'published',56)");
        sql.execSQL("INSERT INTO similar_image_members SELECT 'published',id,id-(id-1)%8 FROM media");
    }

    private void checkCount(int expected){
        LibraryQuery q=SimilarImageClusters.gridQuery();
        q.similarState=1;
        assertEquals(expected,MediaSections.counts(db,q).size());
        assertEquals(expected,NavigationMenu.counts(db).get(NavigationMenu.IMAGE_STACKS).intValue());
    }

    @Test public void cachedDrawerReusesOnlyUnchangedVisibleCounts() throws Exception {
        var first=db.menuCounts.read(db,()->false);
        assertFalse(first.containsKey(NavigationMenu.BOOKMARKS));
        assertFalse(first.containsKey(NavigationMenu.UNTAGGED));
        assertSame(first,db.menuCounts.read(db,()->false));
        db.setFavorite(1L,true);
        var next=db.menuCounts.read(db,()->false);
        assertEquals(Integer.valueOf(first.get(NavigationMenu.FAVORITES)+1),next.get(NavigationMenu.FAVORITES));
        assertEquals(first.get(NavigationMenu.ALL),next.get(NavigationMenu.ALL));
        assertEquals(Integer.valueOf((int)LibraryQuery.pendingHomeCount(db)),next.get(NavigationMenu.PENDING));
        db.getWritableDatabase().delete("sidecar_jobs","media_id=1",null);
        var saved=db.menuCounts.read(db,()->false);
        assertEquals(Integer.valueOf((int)LibraryQuery.pendingHomeCount(db)),saved.get(NavigationMenu.PENDING));
        assertSame(saved,db.menuCounts.read(db,()->false));
        assertTrue(db.menuCounts.read(db,()->true).isEmpty());
    }

    @Test public void pendingCountsGroupsOnceAndIgnoresUnpublishedRows()throws Exception{
        var sql=db.getWritableDatabase();
        sql.execSQL("INSERT INTO similar_image_members SELECT 'building',id,1 FROM media");
        checkCount(7);
        new StackRepository(db).groupSimilar(List.of(1L,2L,3L,4L,5L,6L,7L),1);
        checkCount(7);
        new StackRepository(db).groupSimilar(List.of(9L,10L,11L,12L,13L,14L,15L,16L),9);
        checkCount(6);
        var review=new SimilarReview(context);
        var receipt=review.ignore(review.forLeaders(List.of(17L),SimilarImageClusters.gridQuery()));
        checkCount(5);
        sql.execSQL("UPDATE media SET excluded=1 WHERE id BETWEEN 25 AND 31");
        checkCount(4);
        sql.execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id BETWEEN 33 AND 39");
        checkCount(3);
        review.undoIgnore(receipt);
        checkCount(4);
    }

    private void verifyMenu(String theme)throws Exception{
        var settings=context.getSharedPreferences("display",0);
        String old=settings.getString("theme",null);
        settings.edit().putString("theme",theme).commit();
        // The drawer overlays a real gallery. Supply decodable thumbnails for its test URIs.
        Bitmap thumb=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888);
        var encoded=new java.io.ByteArrayOutputStream();
        thumb.compress(Bitmap.CompressFormat.PNG,100,encoded);
        thumb.recycle();
        byte[] bytes=encoded.toByteArray();
        for(int id=1;id<=56;id++){
            Shadows.shadowOf(context.getContentResolver()).registerInputStreamSupplier(
                    android.net.Uri.parse("content://stacks/"+id),()->new java.io.ByteArrayInputStream(bytes));
        }
        try(var host=Robolectric.buildActivity(MainActivity.class).setup().visible()){
            var main=host.get();
            SettingsLayoutTest.settle();
            assertTrue(main.findViewById(R.id.btnNavigation).performClick());
            Dialog dialog=ShadowDialog.getLatestDialog();
            View root=dialog.getWindow().getDecorView();
            GalleryInteractionTest.layout(root,316,844);
            SettingsLayoutTest.settle();
            GalleryInteractionTest.layout(root,316,844);
            View tile=dialog.findViewById(R.id.navigationImageStacks);
            assertNotNull(tile);
            assertSame(dialog.findViewById(R.id.navigationImageSearch).getParent(),tile.getParent());
            assertNotNull(SettingsLayoutTest.text(tile,"图片堆叠"));
            TextView badge=(TextView)SettingsLayoutTest.text(tile,"7");
            assertNotNull(badge);
            assertEquals("图片堆叠，待处理 7 组",tile.getContentDescription().toString());
            String dir=System.getProperty("batchScreens");
            if(dir!=null){
                Bitmap bitmap=Bitmap.createBitmap(316,844,Bitmap.Config.ARGB_8888);
                root.draw(new Canvas(bitmap));
                File file=new File(dir,"menu-"+theme+".png");
                assertTrue(file.getParentFile().isDirectory()||file.getParentFile().mkdirs());
                try(var out=new FileOutputStream(file)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));}
                finally{bitmap.recycle();}
            }
            var review=new SimilarReview(context);
            var receipt=review.ignore(review.forLeaders(List.of(1L),SimilarImageClusters.gridQuery()));
            StackRepository.changed(context);
            SettingsLayoutTest.settle();
            assertEquals("6",badge.getText().toString());
            review.undoIgnore(receipt);
            context.sendBroadcast(new Intent(context.getPackageName()+SimilarReview.CHANGED).setPackage(context.getPackageName()));
            SettingsLayoutTest.settle();
            assertEquals("7",badge.getText().toString());
            assertTrue(tile.performClick());
            assertFalse(dialog.isShowing());
            assertEquals(SimilarImagesActivity.class.getName(),
                    Shadows.shadowOf(main).getNextStartedActivity().getComponent().getClassName());
        }finally{settings.edit().putString("theme",old).commit();}
    }

    @Test public void darkMenuOpensStackBrowser()throws Exception{verifyMenu("dark");}
    @Test public void lightMenuOpensStackBrowser()throws Exception{verifyMenu("light");}
}
