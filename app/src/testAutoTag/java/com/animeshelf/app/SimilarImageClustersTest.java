package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class SimilarImageClustersTest {
    Context context;
    AppDatabase db;
    ImageSearchIndex index;
    SimilarImageClusters clusters;

    @Before public void setup()throws Exception{
        org.junit.Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();
        db=AppDatabase.get(context);
        index=new ImageSearchIndex(db);
        clusters=new SimilarImageClusters(context);
    }

    @Test public void anImageJoinsItsClosestGroupAndSingletonsAreHidden()throws Exception{
        long a=add(1,100,0),b=add(2,50,87),closestToB=add(3,83,56),closestToA=add(4,95,31);
        add(5,0,0);
        scan();
        var page=clusters.page(0);
        assertEquals(2,page.count());
        assertEquals(5,page.compared());
        assertEquals(List.of(a,closestToA),group(a));
        assertEquals(List.of(b,closestToB),group(b));
    }

    @Test public void manyMatchesUseOneMembershipPerImageAndSurviveReopening()throws Exception{
        for(int i=1;i<=150;i++)add(i,100,0);
        scan();
        var page=new SimilarImageClusters(context).page(0);
        assertEquals(1,page.count());
        assertEquals(150,page.groups().get(0).count());
        assertEquals(3,page.groups().get(0).previews().size());
        assertEquals(150,group(page.groups().get(0).leader()).size());
    }

    @Test public void stoppingPreservesPreviousGroupsAndRefreshHidesStaleImages()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        scan();
        assertEquals(List.of(a,b),group(a));
        add(3,100,0);
        AtomicBoolean stop=new AtomicBoolean();
        assertThrows(InterruptedException.class,()->clusters.refresh(stop::get,progress->{
            if(progress.compared()>0)stop.set(true);
        }));
        assertEquals(List.of(a,b),group(a));
        db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{b});
        assertEquals(0,clusters.page(0).count());
        scan();
        assertEquals(1,clusters.page(0).count());
        assertEquals(2,group(a).size());
    }

    @Test public void settingsOpensSavedGroupsAndAThumbnailOpensItsImage()throws Exception{
        long a=add(1,100,0),b=add(2,100,0);
        scan();
        Intent launched;
        try(var tools=Robolectric.buildActivity(ToolsActivity.class).setup()){
            View label=ActivitySmokeTest.text(tools.get().findViewById(android.R.id.content),"查找相似图像");
            assertTrue(((View)label.getParent()).performClick());
            launched=Shadows.shadowOf(tools.get()).getNextStartedActivity();
        }
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class,launched).setup().visible()){
            SimilarImagesActivity activity=host.get();
            ExecutorService reader=ReflectionHelpers.getField(activity,"reader");
            reader.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            ListView list=ReflectionHelpers.getField(activity,"list");
            assertEquals(1,list.getCount());
            View card=list.getAdapter().getView(0,null,list);
            View[] tiles=ReflectionHelpers.getField(card,"tiles");
            assertTrue(tiles[1].performClick());
            Intent viewer=Shadows.shadowOf(activity).getNextStartedActivity();
            assertEquals(ViewerActivity.class.getName(),viewer.getComponent().getClassName());
            assertEquals(b,viewer.getLongExtra("selectedId",-1));
            assertEquals(a,LibraryQuery.parse(viewer.getStringExtra("query")).id);
            View open=ReflectionHelpers.getField(card,"open");
            assertTrue(open.performClick());
            Intent gallery=Shadows.shadowOf(activity).getNextStartedActivity();
            assertEquals(GalleryActivity.class.getName(),gallery.getComponent().getClassName());
            assertEquals(List.of(a,b),LibraryQuery.parse(gallery.getStringExtra("query")).ids(db).stream().sorted().toList());
        }
    }

    @Test public void shortlistRemainsBoundedAndFindsCopiesInALargeFeatureSet()throws Exception{
        int seeds=1600;
        Random random=new Random(8213);
        File file=File.createTempFile("cluster-benchmark-",".bin",context.getCacheDir());
        var originals=new SimilarImageMatcher.Image[seeds];
        int matched=0;
        try(var matcher=new SimilarImageMatcher(file)){
            for(int i=0;i<seeds;i++){
                byte[] dino=new byte[ImageSearchIndex.DINO_DIMS],copy=new byte[ImageSearchIndex.SSCD_DIMS];
                random.nextBytes(dino);random.nextBytes(copy);
                originals[i]=image(i+1,dino,copy);
                assertEquals(i+1,matcher.classify(originals[i]).id());
            }
            for(int i=0;i<seeds;i++){
                var original=originals[i];
                byte[] dino=original.semantic().clone(),copy=original.copy().clone();
                for(byte[] vector:new byte[][]{dino,copy})for(int j=0;j<vector.length;j++)
                    vector[j]=(byte)Math.max(-128,Math.min(127,vector[j]+random.nextInt(17)-8));
                if(matcher.classify(image(seeds+i+1,dino,copy)).id()==original.id())matched++;
            }
            assertTrue("matched "+matched,matched>=seeds*0.99);
            assertTrue(matcher.verifiedCandidates()<=2L*seeds*SimilarImageMatcher.SHORTLIST);
        }finally{file.delete();}
    }

    @Test public void progressAndStopButtonsRespondWithoutWaitingForTheWorker()throws Exception{
        add(1,100,0);
        ExecutorService worker=ReflectionHelpers.getStaticField(SimilarImagesActivity.class,"searchWorker");
        CountDownLatch release=new CountDownLatch(1);
        worker.submit(()->{release.await();return null;});
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            SimilarImagesActivity activity=host.get();
            ExecutorService reader=ReflectionHelpers.getField(activity,"reader");
            reader.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            Button refresh=ReflectionHelpers.getField(activity,"refreshButton");
            TextView status=ReflectionHelpers.getField(activity,"status");
            assertTrue(refresh.isEnabled());
            assertTrue(refresh.performClick());
            assertTrue(status.getText().toString().contains("正在准备查找"));
            assertEquals("停止查找",refresh.getText().toString());
            assertTrue(refresh.performClick());
            assertTrue(status.getText().toString().contains("正在停止查找"));
            assertFalse(refresh.isEnabled());
            release.countDown();
            worker.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertTrue(status.getText().toString().contains("查找已停止"));
        }finally{release.countDown();}
    }

    private static SimilarImageMatcher.Image image(int n,byte[] dino,byte[] copy){
        byte[] header=new byte[SimilarImageMatcher.HEADER];
        ByteBuffer.wrap(header).putInt(n);
        return new SimilarImageMatcher.Image(n,"digest-"+n,header,dino,copy);
    }

    private void scan()throws Exception{clusters.refresh(()->false,progress->{});}
    private List<Long> group(long leader){return SimilarImageClusters.groupQuery(leader).ids(db).stream().sorted().toList();}

    private long add(int n,int x,int y){
        Models.MediaItem media=new Models.MediaItem();
        media.uri="content://similar-test/"+n;
        media.name="图片 "+n+".png";
        media.relativePath="Pictures/Test/";
        media.dateModified=n;
        media.size=100;
        media.width=100;
        media.height=100;
        long id=db.upsertMedia(media);
        byte[] dino=new byte[6*ImageSearchIndex.DINO_DIMS];
        dino[0]=(byte)x;dino[1]=(byte)y;
        var image=image(n,dino,new byte[ImageSearchIndex.SSCD_DIMS]);
        assertTrue(index.save(db.getMedia(id),new ImageSearchIndex.Features(image.digest(),image.header(),new byte[0],dino,image.copy())));
        return id;
    }
}
