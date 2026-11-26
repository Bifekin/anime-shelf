package com.animeshelf.app;
import android.app.Activity;
import android.content.Context;
import android.os.*;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** Confirm background submission separately from the eventual file result. */
final class FileWorkUi {
    private static final Set<Activity> submitting=Collections.newSetFromMap(new WeakHashMap<>());

    static void submit(Activity a,String label,TaskUi.Load<String> create,Runnable accepted){
        if(!submitting.add(a))return;
        Context app=a.getApplicationContext();
        WeakReference<Activity> owner=new WeakReference<>(a);
        Handler main=new Handler(Looper.getMainLooper());
        Toast preparing=Toast.makeText(app,"正在"+label,Toast.LENGTH_SHORT);
        Runnable showPreparing=preparing::show;
        main.postDelayed(showPreparing,300);
        Runnable finishSubmitting=()->{
            main.removeCallbacks(showPreparing);
            preparing.cancel();
            Activity activity=owner.get();if(activity!=null)submitting.remove(activity);
        };
        TaskUi.worker.execute(()->{
            try{
                String id=create.run();
                main.post(()->{
                    finishSubmitting.run();
                    try{FileJobService.start(app,id);}
                    catch(Exception error){
                        TaskUi.worker.execute(()->{
                            String reason=SidecarManager.message(error);
                            FileJobs.get(app).startFailed(id,reason);
                            FileJobService.resultNotice(app,id,reason);
                        });
                        return;
                    }
                    Activity activity=owner.get();
                    Ui.toast(app,"正在"+label);
                    if(activity!=null&&!activity.isFinishing()&&!activity.isDestroyed()&&accepted!=null)accepted.run();
                });
            }catch(Exception error){
                main.post(()->{
                    finishSubmitting.run();
                    Toast.makeText(app,label+"任务创建失败："+SidecarManager.message(error),Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    static void restart(Activity a,String task,boolean numberConflicts){
        try{FileJobService.start(a,task,numberConflicts);Ui.toast(a,"正在重试");}
        catch(RuntimeException error){TaskUi.worker.execute(()->FileJobService.resultNotice(a,task,SidecarManager.message(error)));}
    }
}
