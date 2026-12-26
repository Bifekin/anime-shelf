package com.animeshelf.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockManager;
import java.util.Arrays;

/** Only confirmed displays enter this process-local, newest-first list. No file names or URIs. */
final class ShuffleHistory {
    private static final long[] images=new long[64], stacks=new long[64];
    private static Long epoch;
    private static long visibility,lock;
    private static int count,grant;
    static {
        AppLockManager.observeLock(ShuffleHistory::invalidate,true);
        HiddenPrefs.observeVisibility(ShuffleHistory::invalidate,true);
    }
    record Recent(long[] ids,long[] stacks) {}
    static synchronized void invalidate() {
        Arrays.fill(images,0);
        Arrays.fill(stacks,0);
        count=0;
        lock++;
    }

    static synchronized long generation(Context app) {
        Long now=AppDatabase.get(app).cachedFileEpoch();
        long visible=HiddenPrefs.visibilityRevision();
        int permission=StorageAccess.allFilesAccess()?2:app.checkSelfPermission(Build.VERSION.SDK_INT>=33?
                Manifest.permission.READ_MEDIA_IMAGES:Manifest.permission.READ_EXTERNAL_STORAGE)
                ==PackageManager.PERMISSION_GRANTED?1:Build.VERSION.SDK_INT>=34 &&
                app.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                ==PackageManager.PERMISSION_GRANTED?3:0;
        if (epoch!=null && !epoch.equals(now) || visibility!=visible || grant!=permission || AppLockManager.needsUnlock(app)) {
            invalidate();
            visibility=visible;
            grant=permission;
        }
        epoch=now;
        return lock;
    }
    static synchronized Recent snapshot() {
        return new Recent(Arrays.copyOf(images,count),Arrays.copyOf(stacks,count));
    }
    static synchronized void record(long generation,long id,long stack) {
        if (generation!=lock || id<=0) return;
        int at=0;
        while (at<count && images[at]!=id) at++;
        int shift=Math.min(at,images.length-1);
        if (at==count && count<images.length) count++;
        System.arraycopy(images,0,images,1,shift);
        System.arraycopy(stacks,0,stacks,1,shift);
        images[0]=id;
        stacks[0]=stack;
    }

    // Under selected-photo access a changed set need not change any permission bit.
    static synchronized void background() {
        if (grant==3) {
            count=0;
            Arrays.fill(images,0);
            Arrays.fill(stacks,0);
        }
    }
}
