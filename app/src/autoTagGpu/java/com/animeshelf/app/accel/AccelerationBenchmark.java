package com.animeshelf.app.accel;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import com.animeshelf.app.AssistModel;
import com.animeshelf.app.ModelGate;
import com.animeshelf.app.DisplayOptions;
import com.animeshelf.app.GalleryDialogBuilder;
import com.animeshelf.app.PerformanceBudget;
import com.animeshelf.app.TagInference;
import com.animeshelf.app.Ui;
import com.animeshelf.app.imagesearch.ImageSearchModel;
import com.animeshelf.app.imagesearch.ImageSearchService;
import com.animeshelf.app.accel.AcceleratedTagModel.Comparison;
import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** User-initiated calibration only. Never opens the library or creates an identification task. */
final class AccelerationBenchmark implements Runnable {
    private static final AtomicBoolean running=new AtomicBoolean();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Context context;
    private final AccelerationPolicy policy;
    private final WeakReference<AlertDialog> dialog;
    private volatile boolean cancelled;
    private volatile AcceleratedTagModel active;

    static boolean running(){return running.get();}
    private static final String SLOT="haruka-benchmark";
    static boolean reserve(){
        if(ImageSearchService.modelBusy()||!ModelGate.acquire(SLOT))return false;
        if(running.compareAndSet(false,true))return true;
        ModelGate.release(SLOT);
        return false;
    }

    static void offer(Activity a,AccelerationPolicy policy){
        if(policy.mode==3){Ui.toast(a,"仅使用 CPU 时无需测速");return;}
        if(!AccelerationPolicy.elite()){Ui.toast(a,"当前设备使用 CPU，无需测速");return;}
        if(!AssistModel.installed(a,policy.engine)){Ui.toast(a,"请先导入 Haruka 模型");return;}
        DisplayOptions.plain(new GalleryDialogBuilder(a).setTitle("Haruka 独立测速")
                .setMessage("使用两张内存合成样本，不读取个人图片，不写入识别记录。测量包含推理和输出处理，不含文件读取。首次编译可能需要数分钟，请保持前台。")
                .setPositiveButton("开始测速",(d,w)->start(a,policy))
                .setNegativeButton("取消",null).show());
    }

    private static void start(Activity a,AccelerationPolicy policy){
        if(!reserve()){
            Ui.toast(a,"请先暂停正在运行的模型任务");return;
        }
        try{
            AlertDialog progress=new GalleryDialogBuilder(a).setTitle("Haruka 独立测速")
                    .setMessage("正在检查设备状态…").setNegativeButton("取消测速",null).create();
            progress.setCanceledOnTouchOutside(false);
            AccelerationBenchmark job=new AccelerationBenchmark(a,policy,progress);
            Application.ActivityLifecycleCallbacks lifecycle=new Application.ActivityLifecycleCallbacks(){
                @Override public void onActivityStopped(Activity owner){job.cancel();progress.dismiss();}
                @Override public void onActivityDestroyed(Activity owner){progress.dismiss();}
                @Override public void onActivityCreated(Activity owner,Bundle state){}
                @Override public void onActivityStarted(Activity owner){}
                @Override public void onActivityResumed(Activity owner){}
                @Override public void onActivityPaused(Activity owner){}
                @Override public void onActivitySaveInstanceState(Activity owner,Bundle state){}
            };
            progress.setOnCancelListener(d->job.cancel());
            progress.setOnDismissListener(d->{
                a.unregisterActivityLifecycleCallbacks(lifecycle);
                job.cancel();
            });
            progress.show();
            progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->{job.cancel();progress.dismiss();});
            DisplayOptions.plain(progress);
            a.registerActivityLifecycleCallbacks(lifecycle);
            try{new Thread(job,"HarukaBenchmark").start();}
            catch(RuntimeException|OutOfMemoryError error){progress.dismiss();throw error;}
        }catch(RuntimeException|OutOfMemoryError error){
            running.set(false);
            ModelGate.release(SLOT);
            Ui.toast(a,"设备资源不足，暂时无法启动测速");
        }
    }

    AccelerationBenchmark(Activity owner,AccelerationPolicy policy,AlertDialog progress){
        context=owner.getApplicationContext();
        this.policy=policy;
        dialog=new WeakReference<>(progress);
    }

    void cancel(){
        cancelled=true;
        AcceleratedTagModel model=active;
        if(model!=null)model.cancel();
    }

    private void update(String text){
        main.post(()->{
            AlertDialog view=dialog.get();
            if(!cancelled&&view!=null&&view.isShowing())view.setMessage(text);
        });
    }

    // Publish and change the button in a single main-thread event. A cancellation or
    // dismissal queued ahead of this event always preserves the previous selection.
    void finish(Comparison result){
        main.post(()->{
            try{
                AlertDialog view=dialog.get();
                if(cancelled||result==null||view==null||!view.isShowing())return;
                if(result.backend()!=null)policy.publish(result.backend(),result.report());
                view.setMessage(result.report());
                view.getButton(AlertDialog.BUTTON_NEGATIVE).setText("关闭");
            }finally{running.set(false);ModelGate.release(SLOT);}
        });
    }

    @Override public void run(){
        Comparison result=null;
        try(var budget=PerformanceBudget.batch(context)){
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            if(cancelled)return;
            if(AccelerationPolicy.constrained(context)){
                result=new Comparison("省电、低电量、温度偏高或内存紧张时暂缓测速。原有选择已保留。");return;
            }
            if(!ImageSearchModel.releaseIdle()){
                result=new Comparison("正在以图搜图，请稍后再测速。原有选择已保留。");return;
            }
            if(cancelled)return;
            update("正在准备 CPU 基准…");
            try(AcceleratedTagModel model=AcceleratedTagModel.forBenchmark(context,policy,this::update)){
                active=model;
                result=model.benchmark(()->cancelled);
            }
        }catch(Exception|LinkageError|OutOfMemoryError error){
            result=new Comparison("未完成测速。"+AccelerationPolicy.message(error));
        }finally{
            active=null;
            finish(result);
        }
    }

    // Fixed synthetic fixtures are generated locally in both processes. IPC carries only the
    // sample number and the same packed result used for normal recognition.
    static TagInference.Result inferSample(AssistModel model,Context context,int sample,BooleanSupplier stop)throws Exception{
        if(stop.getAsBoolean())return null;
        return model.inferPrepared(context,pixels(sample),null,stop);
    }

    static int[] pixels(int sample){
        if(sample<0||sample>1)throw new IllegalArgumentException("无效测速样本");
        final int edge=448;
        int[] out=new int[edge*edge];
        for(int y=0;y<edge;y++)for(int x=0;x<edge;x++){
            int r=x*255/(edge-1),g=y*255/(edge-1);
            int blue=sample==0?(r+g)/2:((x/11+y/17)%2==0?224:32);
            out[y*edge+x]=0xff000000|r<<16|g<<8|blue;
        }
        return out;
    }
}
