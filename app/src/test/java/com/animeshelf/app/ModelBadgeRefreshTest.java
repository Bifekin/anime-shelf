package com.animeshelf.app;

import android.content.Intent;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.time.Duration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34})
public class ModelBadgeRefreshTest {
    public static class CountingGallery extends BaseGalleryActivity {
        int modelRefreshes;
        int fileRefreshes;

        @Override protected void onModelStateChanged() { modelRefreshes++; }
        @Override protected void onFilesChanged() { fileRefreshes++; }
    }

    @Test public void modelChipSupportsThumbnailRenderingAndAlpha(){
        var chip=new MediaSymbols("modelRead",true,true);
        chip.setBounds(0,0,48,48);
        var canvas=new android.graphics.Canvas(android.graphics.Bitmap.createBitmap(48,48,android.graphics.Bitmap.Config.ARGB_8888));
        chip.draw(canvas);
        chip.setAlpha(128);
        chip.draw(canvas);
        assertEquals(128,chip.alpha);
    }

    @Test public void recognitionCommitOnlyRefreshesVisibleMediaOnce(){
        try(var controller=Robolectric.buildActivity(CountingGallery.class).setup()){
            CountingGallery activity=controller.get();
            var main=Shadows.shadowOf(Looper.getMainLooper());
            send(activity,ModelTasks.ASSIST);
            main.idleFor(Duration.ofMillis(300));
            activity.sendBroadcast(new Intent(activity.getPackageName()+".FILES_CHANGED").setPackage(activity.getPackageName()));
            main.idleFor(Duration.ofSeconds(1));
            assertEquals(1,activity.fileRefreshes);
            assertEquals(0,activity.modelRefreshes);
            send(activity,ModelTasks.ASSIST);
            main.idleFor(Duration.ofSeconds(1));
            assertEquals(1,activity.modelRefreshes);
        }
    }
    @Test public void coalescesRecognitionEventsAndIgnoresImageIndexEvents() {

        try (var controller = Robolectric.buildActivity(CountingGallery.class).setup()) {
            CountingGallery activity = controller.get();
            var main = Shadows.shadowOf(Looper.getMainLooper());

            send(activity, ModelTasks.IMAGE_SEARCH);
            main.idleFor(Duration.ofSeconds(1));
            assertEquals(0, activity.modelRefreshes);

            send(activity, ModelTasks.ASSIST);
            main.idleFor(Duration.ofMillis(400));
            send(activity, "models");
            main.idleFor(Duration.ofMillis(399));
            assertEquals(0, activity.modelRefreshes);
            main.idleFor(Duration.ofMillis(1));
            assertEquals(1, activity.modelRefreshes);

            activity.sendBroadcast(new Intent(activity.getPackageName() + ".FILES_CHANGED")
                    .setPackage(activity.getPackageName()));
            main.idle();
            assertEquals(1, activity.fileRefreshes);

            send(activity, null);
            main.idleFor(Duration.ofMillis(400));
            send(activity, "tasks");
            main.idleFor(Duration.ofMillis(400));
            assertEquals(2, activity.modelRefreshes);

            send(activity, ModelTasks.ASSIST);
            main.idle();
            controller.pause().stop();
            main.idleFor(Duration.ofSeconds(1));
            assertEquals(2, activity.modelRefreshes);
        }
    }

    private static void send(CountingGallery activity, String source) {
        Intent intent = new Intent(activity.getPackageName() + ModelTasks.CHANGED)
                .setPackage(activity.getPackageName());
        if (source != null) intent.putExtra(ModelTasks.EXTRA_SOURCE, source);
        activity.sendBroadcast(intent);
    }
}
