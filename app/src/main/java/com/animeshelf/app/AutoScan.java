package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Foreground-only, event-driven checks against the last successful scan. */
final class AutoScan {
    private static final long QUIET_MS=2500, MIN_SCAN_INTERVAL_MS=60_000;
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final Executor worker=Executors.newSingleThreadExecutor();
    private static Activity foreground;
    private static boolean checking, pending, notified;
    private static long lastAutomatic=-MIN_SCAN_INTERVAL_MS;
    private static final Runnable check=AutoScan::check;
    private static final ContentObserver changes=new ContentObserver(main){
        @Override public void onChange(boolean selfChange){mediaChanged();}
        @Override public void onChange(boolean selfChange,Uri uri){
            if(uri==null){mediaChanged();return;}
            List<String> path=uri.getPathSegments();
            if(path.size()<2||"images".equals(path.get(1))||"video".equals(path.get(1)))mediaChanged();
        }
        private void mediaChanged(){
            if(foreground==null)return;
            pending=true;
            notified=true;
            schedule(QUIET_MS);
        }
    };

    static void resume(Activity activity){
        if(foreground!=null)pause(foreground);
        if(!MediaScanner.canRead(activity,false)&&!MediaScanner.canRead(activity,true))return;
        foreground=activity;
        activity.getContentResolver().registerContentObserver(MediaStore.AUTHORITY_URI,true,changes);
        pending=true;
        schedule(400);
    }

    static void pause(Activity activity){
        if(foreground!=activity)return;
        foreground=null;
        activity.getContentResolver().unregisterContentObserver(changes);
        main.removeCallbacks(check);
    }

    static void scanFinished(){
        if(pending)schedule(QUIET_MS);
    }

    private static void schedule(long delay){
        main.removeCallbacks(check);
        if(foreground!=null)main.postDelayed(check,delay);
    }

    private static void check(){
        if(foreground==null||checking||!pending||ScanService.libraryRunning())return;
        long wait=MIN_SCAN_INTERVAL_MS-(SystemClock.elapsedRealtime()-lastAutomatic);
        if(wait>0){schedule(wait);return;}
        checking=true;
        pending=false;
        boolean observed=notified;
        notified=false;
        Context app=foreground.getApplicationContext();
        worker.execute(()->{
            boolean needed=false;
            try{needed=new MediaScanner(app,AppDatabase.get(app)).needsScan(observed);}
            catch(Exception error){android.util.Log.w("AutoScan","Cannot check media changes",error);}
            boolean shouldScan=needed;
            main.post(()->{
                checking=false;
                if(foreground==null){pending|=shouldScan;notified|=observed&&shouldScan;return;}
                if(shouldScan){
                    if(ScanService.libraryRunning()){
                        pending=true;
                        notified|=observed;
                        return;
                    }
                    if(ScanService.request(foreground))lastAutomatic=SystemClock.elapsedRealtime();
                }
                if(pending)schedule(QUIET_MS);
            });
        });
    }
}
