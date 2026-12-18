package com.animeshelf.app.accel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Looper;
import com.animeshelf.app.ActivitySmokeTest;
import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.Models;
import com.animeshelf.app.VisualFingerprint;
import com.animeshelf.app.imagesearch.ImageSearchEngine;
import com.animeshelf.app.imagesearch.ImageSearchModel;
import com.animeshelf.app.imagesearch.ImageSearchService;
import java.io.IOException;
import java.io.RandomAccessFile;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@LooperMode(LooperMode.Mode.PAUSED)
public class AccelerationBenchmarkTest {
    private ActivityController<Activity> host;
    private Context context;
    private AlertDialog dialog;
    private AccelerationPolicy policy;
    private AccelerationBenchmark job;

    @Before public void setUp(){
        host=Robolectric.buildActivity(Activity.class).setup().visible();
        context=host.get().getApplicationContext();
        policy=new AccelerationPolicy(context);
        policy.save("NPU","previous");
        dialog=new AlertDialog.Builder(host.get()).setNegativeButton("取消测速",null).show();
        job=new AccelerationBenchmark(host.get(),policy,dialog);
        assertTrue(AccelerationBenchmark.reserve());
    }

    @After public void close(){
        if(AccelerationBenchmark.running())job.finish(null);
        drain();
        dialog.dismiss();
        host.close();
    }

    private void drain(){Shadows.shadowOf(Looper.getMainLooper()).idle();}

    @Test public void cancelBeforeQueuedCompletionPreservesValidatedResult(){
        job.finish(new AcceleratedTagModel.Comparison("GPU","candidate"));
        assertTrue(ImageSearchService.modelBusy());
        assertFalse(AccelerationBenchmark.reserve());
        job.cancel();
        drain();
        assertFalse(AccelerationBenchmark.running());
        assertEquals("NPU",policy.saved());
        assertEquals("previous",policy.summary());
    }

    @Test public void successfulPublicationAndCloseButtonShareOneEvent(){
        job.finish(new AcceleratedTagModel.Comparison("GPU","verified"));
        assertEquals("NPU",policy.saved());
        assertEquals("取消测速",dialog.getButton(AlertDialog.BUTTON_NEGATIVE).getText().toString());
        drain();
        assertEquals("GPU",policy.saved());
        assertEquals("verified",policy.summary());
        assertEquals("关闭",dialog.getButton(AlertDialog.BUTTON_NEGATIVE).getText().toString());
        assertFalse(AccelerationBenchmark.running());
    }

    @Test public void liveImageEncoderAndBenchmarkExcludeEachOther()throws Exception{
        for(var kind:ImageSearchModel.Kind.values()){
            try(var file=new RandomAccessFile(kind.file(context),"rw")){file.setLength(kind.bytes);}
        }
        try(var encoder=new ImageSearchModel(context)){
            assertFalse(ImageSearchModel.releaseIdle());
            Bitmap sample=Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888);
            IOException busy=assertThrows(IOException.class,()->encoder.encode(sample,false));
            assertTrue(busy.getMessage().contains("测速"));
        }
        assertTrue(ImageSearchModel.releaseIdle());
    }

    @Test public void indexedQueryStillWorksDuringBenchmark()throws Exception{
        new ActivitySmokeTest().setup();
        var db=AppDatabase.get(context);
        var index=new ImageSearchIndex(db);
        var fp=new VisualFingerprint(new VisualFingerprint.Frame(80,80,new int[80*80]));
        byte[] dino=new byte[ImageSearchModel.DIMS*ImageSearchModel.BLOCKS];
        dino[0]=127;
        var features=new ImageSearchIndex.Features("same",fp.summary(),fp.local(),dino,new byte[ImageSearchIndex.SSCD_DIMS]);
        Models.MediaItem first=null;
        for(int i=0;i<2;i++){
            var row=new Models.MediaItem();
            row.name=i+".png";row.uri="content://cached-query/"+row.name;
            row.relativePath="Pictures/A/";row.dateModified=88;row.size=100;
            row.width=row.height=200;
            var saved=db.getMedia(db.upsertMedia(row));
            if(i==0)first=saved;
            assertTrue(index.save(saved,features));
        }
        assertNotNull(first);
        var hits=new ImageSearchEngine(context).search(Uri.parse(first.uri),first.id,null,new LibraryQuery(),()->false);
        assertEquals(1,hits.size());
        assertTrue(hits.get(0).same());
        assertTrue(AccelerationBenchmark.running());
    }
}
