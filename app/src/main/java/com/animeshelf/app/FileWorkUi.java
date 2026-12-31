package com.animeshelf.app;
import android.app.Activity;
import android.content.Context;
import android.os.*;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/** Confirm background submission separately from the eventual file result. */
public final class FileWorkUi {
    private static final Set<Activity> submitting=Collections.newSetFromMap(new WeakHashMap<>());
    enum StartNotice { PREPARING, SUBMITTED, NONE }

    public static void submit(Activity a,String label,TaskUi.Load<String> create,Runnable accepted){
        submit(a,label,StartNotice.PREPARING,create,accepted);
    }

    /** The workbench locks each group separately. TaskUi.worker serializes independent requests. */
    public static void submit(Activity a,String label,boolean numberConflicts,TaskUi.Load<String> create,
                              Runnable accepted,Runnable failed){
        submit(a,label,StartNotice.PREPARING,numberConflicts,create,accepted,failed,true);
    }

    static void submit(Activity a,String label,StartNotice notice,TaskUi.Load<String> create,Runnable accepted){
        submit(a,label,notice,false,create,accepted,null,false);
    }

    static void submit(Activity a,String label,boolean numberConflicts,TaskUi.Load<String> create,Runnable accepted){
        submit(a,label,StartNotice.PREPARING,numberConflicts,create,accepted,null,false);
    }

    private static void submit(Activity a,String label,StartNotice notice,boolean numberConflicts,
                               TaskUi.Load<String> create,Runnable accepted,Runnable failed,boolean workbench){
        if(!workbench&&!submitting.add(a))return;
        Context app=a.getApplicationContext();
        WeakReference<Activity> owner=new WeakReference<>(a);
        Handler main=new Handler(Looper.getMainLooper());
        String feedback=UUID.randomUUID().toString();
        Runnable showStart=()->{
            Activity current=owner.get();
            if(current!=null&&!current.isFinishing()&&!current.isDestroyed())
                TaskFeedback.started(app,feedback,"正在"+label);
        };
        if(notice==StartNotice.PREPARING)main.postDelayed(showStart,300);
        Runnable finishSubmitting=()->{
            main.removeCallbacks(showStart);
            Activity activity=owner.get();
            if(!workbench&&activity!=null)submitting.remove(activity);
        };
        Runnable reportFailure=()->{
            Activity activity=owner.get();
            if(failed!=null&&activity!=null&&!activity.isFinishing()&&!activity.isDestroyed())failed.run();
        };
        TaskUi.worker.execute(()->{
            try{
                String id=create.run();
                main.post(()->{
                    finishSubmitting.run();
                    try{FileJobService.start(app,id,numberConflicts,feedback);}
                    catch(Exception error){
                        TaskUi.worker.execute(()->{
                            String reason=SidecarManager.message(error);
                            FileJobs.get(app).startFailed(id,reason);
                            FileJobService.resultNotice(app,id,feedback,reason);
                        });
                        reportFailure.run();
                        return;
                    }
                    Activity activity=owner.get();
                    if(activity!=null&&!activity.isFinishing()&&!activity.isDestroyed()){
                        if(accepted!=null)accepted.run();
                        if(FileTaskBanner.supported(activity)){
                            android.view.View root=((android.view.ViewGroup)activity.findViewById(android.R.id.content)).getChildAt(0);
                            if(root instanceof android.view.ViewGroup)FileTaskBanner.refresh(activity,(android.view.ViewGroup)root,1);
                        }else if(notice==StartNotice.SUBMITTED)showStart.run();
                    }
                });
            }catch(Exception error){
                main.post(()->{
                    finishSubmitting.run();
                    TaskFeedback.finished(app,feedback,label+"任务创建失败："+SidecarManager.message(error),Toast.LENGTH_LONG);
                    reportFailure.run();
                });
            }
        });
    }

    static void restart(Activity a,String task,boolean numberConflicts){
        restart(a,task,numberConflicts,null);
    }

    static void restart(Activity a,String task,boolean numberConflicts,java.util.Collection<String> selectedItemIds){
        String feedback=UUID.randomUUID().toString();
        try{
            android.content.Intent intent=new android.content.Intent(a,FileJobService.class)
                    .putExtra("task",task)
                    .putExtra("numberConflicts",numberConflicts)
                    .putExtra("feedback",feedback);
            if(selectedItemIds!=null&&!selectedItemIds.isEmpty()){
                intent.putExtra("selectedItems",selectedItemIds.toArray(new String[0]));
            }
            if(a.startForegroundService(intent)==null)throw new IllegalStateException("无法启动文件任务");
            FileJobService.retrying(a,task);
            if(!(a instanceof FileJobsActivity))TaskFeedback.started(a,feedback,"正在重试");
        }
        catch(RuntimeException error){
            // A refused retry has no new task state to display. Keep the existing receipt intact.
            TaskFeedback.toast(a,"文件任务重试未启动 · "+SidecarManager.message(error),Toast.LENGTH_LONG);
        }
    }
}
