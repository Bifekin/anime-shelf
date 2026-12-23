package com.animeshelf.app;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.concurrent.atomic.AtomicReference;

/**
 * One already-confirmed backup operation across configuration changes. This object
 * is retained in memory only. No URI or restored Bundle is treated as permission
 * to start another operation.
 */
final class SettingsTransfer {
    private final Handler main=new Handler(Looper.getMainLooper());
    private ToolsActivity host;
    private ProgressDialog dialog;
    private Job current;

    boolean busy(){return current!=null;}

    void attach(ToolsActivity activity){
        if(host!=activity)detach();
        host=activity;
        present();
    }

    void detach(){
        host=null;
        dismissProgress();
    }

    private void dismissProgress(){
        if(dialog!=null){
            dialog.dismiss();
            dialog=null;
        }
    }

    void export(Context context,Uri uri,LibraryBackup.Options options){
        Context app=context.getApplicationContext();
        start("导出备份",false,progress->{
            LibraryBackup.export(app,uri,options,progress);
            return "备份已导出；原图片和 XMP 不包含在包内，请另外保留。";
        });
    }

    void restore(Context context,Uri selected,boolean migration){
        Context app=context.getApplicationContext();
        start("还原图库",true,progress->LibraryBackup.restoreFromArchive(app,selected,migration,progress));
    }

    void prepare(Context context){
        Context app=context.getApplicationContext();
        start("准备文件夹",false,progress->FolderMigration.prepare(app,progress));
    }

    private void start(String title,boolean restoring,TaskUi.ResultWork<?> action){
        if(busy())return;
        Job job=new Job(title,restoring);
        current=job;
        present();
        TaskUi.worker.execute(()->{
            try{
                job.progress.check();
                Object result=action.run(job.progress);
                main.post(()->job.complete(result));
            }catch(Exception error){
                String reason=SidecarManager.message(error);
                main.post(()->job.complete(reason));
            }
        });
    }

    /** The worker reports only the newest sample. All window state stays on the main thread. */
    private final class Job {
        final String title;
        final boolean restoring;
        final AtomicReference<String> latest=new AtomicReference<>();
        final TaskUi.Progress progress=new TaskUi.Progress(message->{
            if(latest.getAndSet(message)==null)main.postDelayed(this::update,100);
        });
        String message="正在准备…";
        Object result;

        Job(String title,boolean restoring){
            this.title=title;
            this.restoring=restoring;
        }

        void update(){
            String text=latest.getAndSet(null);
            if(current!=this||progress.cancelled||text==null||text.equals(message))return;
            message=text;
            if(dialog!=null)dialog.setMessage(text);
        }

        void stop(){
            if(current!=this||progress.cancelled)return;
            progress.cancelled=true;
            message=restoring?"正在停止，已完成部分保留…":"正在安全停止…";
            if(dialog!=null){
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                dialog.setMessage(message);
            }
        }

        void complete(Object result){
            if(current!=this)return;
            this.result=result;
            present();
        }
    }

    private void present(){
        Job job=current;
        if(job==null||host==null||host.isFinishing()||host.isDestroyed()||host.isChangingConfigurations())return;
        if(job.result!=null){
            current=null;
            dismissProgress();
            if(job.result instanceof JSONObject backup)host.restored(backup);
            else new GalleryDialogBuilder(host).setTitle(job.title).setMessage(job.result.toString())
                    .setPositiveButton("关闭",null).show();
            return;
        }
        if(dialog!=null)return;
        dialog=new ProgressDialog(host);
        dialog.setTitle(job.title);
        dialog.setMessage(job.message);
        dialog.setIndeterminate(true);
        dialog.setCancelable(false);
        dialog.setButton(AlertDialog.BUTTON_NEGATIVE,job.restoring?"安全停止":"取消",(d,w)->{});
        dialog.show();
        ActionStyle.dialog(dialog,false);
        var stop=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        stop.setEnabled(!job.progress.cancelled);
        stop.setOnClickListener(v->job.stop());
    }
}
