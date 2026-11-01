package com.animeshelf.app;
import android.app.Activity;
import android.content.Context;
import android.os.*;
import android.widget.Toast;
import java.lang.ref.WeakReference;

/** Submit durable file work without starting or finishing any screen. */
final class FileWorkUi {
    static void submit(Activity a,String label,TaskUi.Load<String> create,Runnable accepted){
        submitTracked(a,label,create,id->{if(accepted!=null)accepted.run();});
    }
    static void submitTracked(Activity a,String label,TaskUi.Load<String> create,java.util.function.Consumer<String> accepted){
        Context app=a.getApplicationContext();WeakReference<Activity> owner=new WeakReference<>(a);Handler main=new Handler(Looper.getMainLooper());
        TaskUi.worker.execute(()->{try{String id=create.run();main.post(()->{
            try{FileJobService.start(app,id);notifyAccepted(owner,()->accepted.accept(id));}catch(Exception error){TaskUi.worker.execute(()->{
                FileJobs.get(app).startFailed(id,SidecarManager.message(error));FileJobService.resultNotice(app,id);main.post(()->notifyAccepted(owner,()->accepted.accept(id)));
            });}
        });}catch(Exception error){main.post(()->Toast.makeText(app,label+"失败："+SidecarManager.message(error),Toast.LENGTH_LONG).show());}});
    }
    static void notifyAccepted(WeakReference<Activity> owner,Runnable accepted){Activity a=owner.get();if(a!=null&&!a.isFinishing()&&!a.isDestroyed()&&accepted!=null)accepted.run();}
}
