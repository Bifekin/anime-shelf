package com.animeshelf.app;
import android.app.Application;
public class GalleryApplication extends Application {
    final TaskFeedback taskFeedback=new TaskFeedback(this);
    @Override public void onTrimMemory(int level){super.onTrimMemory(level);if(level>=TRIM_MEMORY_RUNNING_LOW)ThumbnailLoader.trim();}
    @Override public void onLowMemory(){super.onLowMemory();ThumbnailLoader.trim();}
}
