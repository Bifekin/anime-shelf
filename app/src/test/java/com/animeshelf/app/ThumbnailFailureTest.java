package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.OperationCanceledException;
import android.widget.ImageView;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ThumbnailFailureTest {
    private final ThumbnailLoaderScaleTest fixture = new ThumbnailLoaderScaleTest();
    private ThumbnailLoader loader;
    private List<ThreadPoolExecutor> pools;
    private final AtomicReference<Throwable> uncaught = new AtomicReference<>();

    @Before public void setup() throws Exception {
        fixture.setUp();
        loader = ThumbnailLoader.get(RuntimeEnvironment.getApplication());
        pools = List.of(loader.workers,loader.diskWorkers,loader.diskWriteWorkers,loader.videoWorkers);
        for (var pool : pools) {
            var original = pool.getThreadFactory();
            pool.setThreadFactory(work -> {
                var t = original.newThread(work);
                t.setUncaughtExceptionHandler((thread,error) -> uncaught.compareAndSet(null,error));
                return t;
            });
        }
        idle();
    }

    @After public void close(){fixture.tearDown();}

    private void idle() throws Exception {
        for(int i=0;i<3000;i++){
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            boolean work = pools.stream().anyMatch(p -> p.getActiveCount()!=0 || !p.getQueue().isEmpty());
            synchronized(loader.requests){
                if(!work && loader.requests.isEmpty() && loader.pendingDeliveries.isEmpty() && !loader.deliveryDrainScheduled){
                    assertNull(uncaught.get());
                    return;
                }
            }
            Thread.sleep(5);
        }
        fail("Thumbnail requests or pending deliveries did not drain");
    }

    @Test public void missingCorruptDeniedAndCancelledInputsReleaseAndRebind() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            var view=new ImageView(a);
            a.setContentView(view);
            File valid=File.createTempFile("original",".jpg",a.getFilesDir());
            Bitmap image=Bitmap.createBitmap(1200,800,Bitmap.Config.ARGB_8888);
            try(var out=new FileOutputStream(valid)){
                assertTrue(image.compress(Bitmap.CompressFormat.JPEG,94,out));
            }finally{image.recycle();}
            File malformed=File.createTempFile("broken",".jpg",a.getFilesDir());
            Files.write(malformed.toPath(),new byte[]{1,2,3,4});
            String bad=Uri.fromFile(malformed).toString();
            Uri denied=Uri.parse("content://thumb-denied/test.jpg");
            AtomicInteger attempts=new AtomicInteger();
            Shadows.shadowOf(a.getContentResolver()).registerInputStreamSupplier(denied,()->{
                attempts.incrementAndGet();
                throw new SecurityException("test permission revoked");
            });
            var cancelled=new CancellationSignal();
            cancelled.cancel();
            assertThrows(OperationCanceledException.class,()->loader.decode(denied.toString(),256,cancelled,false));
            assertEquals(0,attempts.get());
            for(String uri:List.of(Uri.fromFile(new File(a.getFilesDir(),"missing.jpg")).toString(),bad,denied.toString())){
                loader.loadUri(uri,false,view,256);
                idle();
                assertFalse(view.getDrawable() instanceof BitmapDrawable);
            }
            assertTrue("the provider was contacted",attempts.get()>0);
            for(int i=0;i<40;i++){
                loader.loadUri(bad,false,view,256);
                loader.cancel(view);
            }
            loader.loadUri(Uri.fromFile(valid).toString(),false,view,256);
            idle();
            assertTrue(view.getDrawable() instanceof BitmapDrawable);
            Bitmap result=((BitmapDrawable)view.getDrawable()).getBitmap();
            assertEquals(256,result.getWidth());
            assertEquals(171,result.getHeight());
            loader.loadUri(null,false,view,256);
            assertNull(view.getTag());
            assertFalse(view.getDrawable() instanceof BitmapDrawable);
            idle();
        }
    }

    @Test public void noExecutorLeavesNoRegisteredRequest() throws Exception {
        var view=new ImageView(RuntimeEnvironment.getApplication());
        for (var pool:pools) pool.shutdown();
        loader.loadUri("content://stopped/new",false,view,256);
        synchronized(loader.requests){assertTrue(loader.requests.isEmpty());}
        idle();
    }
}
