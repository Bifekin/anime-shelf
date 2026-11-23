package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.ListView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class SimilarImagePairsTest {
    Context context;
    AppDatabase db;
    ImageSearchIndex index;
    SimilarImagePairs pairs;

    @Before public void setup()throws Exception{
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context);
        index=new ImageSearchIndex(db);
        pairs=new SimilarImagePairs(context);
    }

    @Test public void resultsAreIndependentPairsWithAThresholdAndNoTransitiveMatch()throws Exception{
        long a=add(1,100,0),b=add(2,88,48),c=add(3,54,84),weak=add(4,0,0);
        scan();
        var page=pairs.page(0);
        assertEquals(2,page.count());
        assertEquals(Set.of(a+":"+b,b+":"+c),page.rows().stream()
                .map(pair->pair.left().id+":"+pair.right().id).collect(Collectors.toSet()));
        assertEquals(4,page.compared());
        assertTrue(page.rows().stream().noneMatch(pair->pair.right().id==weak));
    }

    @Test public void completedBatchesSurviveStoppingAndReturnEveryMatchBeyondOnePage()throws Exception{
        for(int i=1;i<=130;i++)add(i,i<=65?100:0,0);
        AtomicBoolean stop=new AtomicBoolean();
        assertThrows(InterruptedException.class,()->pairs.refresh(stop::get,()->stop.set(true)));
        assertEquals(128,pairs.compared());
        assertEquals(65L*64/2,new SimilarImagePairs(context).page(0).count());
        scan();
        assertEquals(130,pairs.compared());
        long seen=0;
        for(int page=0;page*SimilarImagePairs.PAGE_SIZE<65L*64/2;page++)seen+=pairs.page(page).rows().size();
        assertEquals(65L*64/2,seen);
        pairs.refresh(()->false,()->fail("An unchanged library should not repeat completed comparisons"));
    }

    @Test public void hidesOfflineAndStalePairsThenRefreshesOnlyTheNewRevision()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        scan();
        assertEquals(1,pairs.page(0).count());
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{b});
        long c=add(3,100,0);
        scan();
        assertEquals(1,pairs.page(0).count());
        db.getWritableDatabase().execSQL("UPDATE media SET offline=0,date_modified=date_modified+1 WHERE id=?",new Object[]{a});
        assertEquals(0,pairs.page(0).count());
        db.getWritableDatabase().execSQL("UPDATE media SET offline=0 WHERE id=?",new Object[]{b});
        assertEquals(1,pairs.page(0).count());
        assertTrue(index.save(db.getMedia(a),features(51,0,100)));
        assertEquals(2,pairs.compared());
        scan();
        var row=pairs.page(0).rows().get(0);
        assertEquals(b,row.left().id);
        assertEquals(c,row.right().id);
        assertEquals(1,pairs.page(0).count());
        assertEquals(3,pairs.compared());
    }

    @Test public void opensSavedPairsFromSettingsAndEitherThumbnailOpensTheViewer()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        scan();
        Intent launched;
        try(var tools=Robolectric.buildActivity(ToolsActivity.class).setup()){
            View label=ActivitySmokeTest.text(tools.get().findViewById(android.R.id.content),"查找相似图像");
            assertNotNull(label);
            assertTrue(((View)label.getParent()).performClick());
            launched=Shadows.shadowOf(tools.get()).getNextStartedActivity();
            assertEquals(SimilarImagesActivity.class.getName(),launched.getComponent().getClassName());
        }
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class,launched).setup().visible()){
            SimilarImagesActivity activity=host.get();
            ExecutorService reader=ReflectionHelpers.getField(activity,"reader");
            reader.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            ListView list=ReflectionHelpers.getField(activity,"list");
            assertEquals(1,list.getCount());
            View pair=list.getAdapter().getView(0,null,list);
            View right=ReflectionHelpers.getField(pair,"right");
            assertTrue(right.performClick());
            Intent viewer=Shadows.shadowOf(activity).getNextStartedActivity();
            assertEquals(ViewerActivity.class.getName(),viewer.getComponent().getClassName());
            assertArrayEquals(new long[]{a,b},viewer.getLongArrayExtra("ids"));
            assertEquals(1,viewer.getIntExtra("index",-1));
        }
    }

    private void scan()throws Exception{pairs.refresh(()->false,()->{});}

    private long add(int n,int x,int y){
        Models.MediaItem image=new Models.MediaItem();
        image.uri="content://similar-test/"+n;
        image.name="图片 "+n+".png";
        image.relativePath="Pictures/Test/";
        image.dateModified=100;
        image.size=100;
        image.width=100;
        image.height=100;
        long id=db.upsertMedia(image);
        assertTrue(index.save(db.getMedia(id),features(n,x,y)));
        return id;
    }

    private static ImageSearchIndex.Features features(int n,int x,int y){
        byte[] header=new byte[144],dino=new byte[6*ImageSearchIndex.DINO_DIMS];
        header[0]=(byte)n;
        dino[0]=(byte)x;dino[1]=(byte)y;
        return new ImageSearchIndex.Features("image-"+n,header,new byte[0],dino,new byte[ImageSearchIndex.SSCD_DIMS]);
    }
}
