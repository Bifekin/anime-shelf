package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.*;
import android.content.pm.ServiceInfo;
import java.util.*;
import java.util.concurrent.*;

/** File work outlives its screen. After process death it resumes only on user request. */
public final class FileJobService extends Service {
    private static final String CHANNEL="files";
    private static final int PROGRESS_NOTIFICATION=29;
    static final int RESULT_NOTIFICATION=30;
    final ExecutorService worker=Executors.newSingleThreadExecutor();final Set<String> queued=new HashSet<>();
    static final ExecutorService controlWorker=Executors.newSingleThreadExecutor();
    private boolean stopping;
    private Future<?> stopCommands;
    private int latestStart;
    static void start(Context c,String task,boolean numberConflicts,String feedback){
        ComponentName service=c.startForegroundService(new Intent(c,FileJobService.class).putExtra("task",task)
                .putExtra("numberConflicts",numberConflicts).putExtra("feedback",feedback));
        if(service==null)throw new IllegalStateException("无法启动文件任务，请在文件任务中重试");
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        String task=intent==null?null:intent.getStringExtra("task");
        if(task==null){
            synchronized(queued){
                latestStart=startId;
                if(queued.isEmpty())stopSelf(startId);
            }
            return START_NOT_STICKY;
        }
        boolean numberConflicts=intent.getBooleanExtra("numberConflicts",false);
        String[] selectedArray=intent.getStringArrayExtra("selectedItems");
        Set<String> selectedItems=selectedArray==null||selectedArray.length==0?null:new HashSet<>(Arrays.asList(selectedArray));
        String feedback=intent.getStringExtra("feedback");
        boolean vault=VaultMoveJobs.session(task)!=null;
        FileJobs jobs=FileJobs.get(this);
        Future<?> prepared;
        synchronized(queued){
            latestStart=startId;
            if(queued.contains(task))return START_NOT_STICKY;
            if(stopping){
                if(!vault)controlWorker.execute(()->{
                    String reason="文件任务服务正在停止，请在文件任务中重试";
                    jobs.startFailed(task,reason);
                    resultNotice(this,task,feedback,reason);
                });
                return START_NOT_STICKY;
            }
            if(!vault&&!jobs.schedule(task)){
                if(queued.isEmpty())stopSelf(startId);
                return START_NOT_STICKY;
            }
            queued.add(task);
            try{
                if(queued.size()==1){
                    createChannel(getSystemService(NotificationManager.class));
                    Notification initial=vault?notification(task,"正在准备文件任务"):ordinaryNotification(task,"正在准备文件任务");
                    startForeground(PROGRESS_NOTIFICATION,initial,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                }
                prepared=vault?null:controlWorker.submit(()->jobs.prepareStart(task));
            }catch(RuntimeException error){
                if(!vault)jobs.unschedule(task);
                queued.remove(task);
                throw error;
            }
        }
        worker.execute(()->{
            var updates=new TaskFeedback.Updates();
            try{
                if(prepared!=null)prepared.get();
                Future<?> pendingStop;
                synchronized(queued){pendingStop=stopCommands;}
                if(pendingStop!=null){
                    pendingStop.get();
                    return;
                }
                FileJobs.Summary queuedTask=jobs.summary(task);
                // A quick-stack request is resumed in the foreground by its owning batch.
                if(queuedTask==null||queuedTask.epoch!=FileJobs.epoch(this)||queuedTask.batchProtected)return;
                String action=FileJobs.action(queuedTask.operation);
                progressNotice(task,"正在"+action,vault);
                jobs.runQueued(task,text->{
                    if(updates.due(text))progressNotice(task,action+" · "+text,vault);
                },numberConflicts,selectedItems);
                MetadataQueue.changed(this);
            }catch(Exception error){
                FileJobs.Summary failed=jobs.summary(task);
                if(failed!=null&&"RUNNING".equals(failed.status))jobs.state(task,"PARTIAL");
                android.util.Log.w("AnimeShelf","File task stopped",error);
            }finally{
                try{
                    VaultMoveJobs.release(task);
                    resultNotice(this,task,feedback,null);
                }finally{
                    synchronized(queued){
                        if(!vault)jobs.unschedule(task);
                        queued.remove(task);
                        if(queued.isEmpty()){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(latestStart);}
                    }
                    sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()).putExtra("finishedFileTask",task));
                }
            }
        });
        return START_NOT_STICKY;
    }

    static void cancelAsync(Context context,String task,java.util.function.Consumer<Exception> complete){
        FileJobs jobs=FileJobs.get(context);
        jobs.requestStop(task);
        controlWorker.execute(()->{
            Exception failure=null;
            try{jobs.cancel(task);}
            catch(Exception error){failure=error;}
            Exception result=failure;
            new Handler(Looper.getMainLooper()).post(()->complete.accept(result));
        });
    }
    private static void createChannel(NotificationManager manager){
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"文件任务",NotificationManager.IMPORTANCE_LOW));
    }
    private void progressNotice(String task,String text,boolean vault){
        TaskFeedback.post(this,null,PROGRESS_NOTIFICATION,vault?notification(task,text):ordinaryNotification(task,text));
    }
    private Notification ordinaryNotification(String task,String text){
        return taskNotice(this,task,PROGRESS_NOTIFICATION,text).setOngoing(true).build();
    }
    private static Notification.Builder taskNotice(Context context,String task,int request,String text){
        Intent detail=new Intent(context,FileJobsActivity.class).setIdentifier(task).putExtra("task",task);
        PendingIntent open=PendingIntent.getActivity(context,request,detail,PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentTitle("次元相册 · 文件任务").setContentText(text).setContentIntent(open).setOnlyAlertOnce(true);
    }
    Notification notification(String task,String text){
        Notification.Builder notice=taskNotice(this,task,PROGRESS_NOTIFICATION,text).setOngoing(true);
        FileJobs.Summary summary=FileJobs.get(this).summary(task);
        if(summary!=null&&VaultMoveJobs.OPERATION.equals(summary.operation))
            notice.setProgress(summary.total,summary.done+summary.failed,false);
        return notice.build();
    }
    static String resultMessage(FileJobs jobs, FileJobs.Summary result, String startError) {
        String label=FileJobs.action(result.operation);
        if(startError!=null)return label+"未启动";
        if("LIBRARY_CHANGED".equals(result.status))return "图库已更换，任务已停用";
        if(result.retryStack())return "文件已移动，堆叠待重试";
        if(result.allSkipped()){
            String reason=jobs.skipReason(result.id);
            if("已在目标目录".equals(reason)||"目标已有相同文件".equals(reason))
                return reason+"，无需"+label+" · "+result.skippedMessage();
            return label+" · "+result.skippedMessage();
        }
        if(result.skipped>0){
            return label+("PAUSED".equals(result.status)?"已暂停":"")+" · "+result.skippedMessage();
        }
        return switch(result.status){
            case "COMPLETE" -> result.total>0&&result.done==result.total?label+"成功":"没有待"+label+"的项目";
            case "PAUSED" -> label+"已暂停";
            default -> result.done>0?label+"部分完成":label+"失败";
        };
    }

    static void resultNotice(Context context,String task,String feedback,String startError){
        FileJobs jobs=FileJobs.get(context);
        FileJobs.Summary result=jobs.summary(task);
        if(result==null||result.epoch!=FileJobs.epoch(context))return;
        String message=resultMessage(jobs,result,startError);
        String count=result.skipped>0||result.total==0?"":"（"+result.done+"/"+result.total+"）";
        if(startError==null&&"COMPLETE".equals(result.status)&&result.postResult!=null){
            message=result.postResult+(result.skipped>0?" · 已跳过 "+result.skipped+" 项":"");
        }
        boolean review=startError!=null||!"COMPLETE".equals(result.status)||result.failed>0;
        String details=message+count+(startError==null?"":" · "+startError);
        String brief=startError!=null?details:message+(review&&result.done>0?count:"");
        if(startError!=null)createChannel(context.getSystemService(NotificationManager.class));
        Notification notice=taskNotice(context,task,RESULT_NOTIFICATION,details)
                .setStyle(new Notification.BigTextStyle().bigText(details)).setAutoCancel(true).build();
        TaskFeedback.result(context,feedback,task,RESULT_NOTIFICATION,brief,notice,review);
    }
    static void retrying(Context context,String task){
        TaskFeedback.retry(context,task,RESULT_NOTIFICATION);
    }
    static void recoveryProgress(Context context,String task,String text){
        createChannel(context.getSystemService(NotificationManager.class));
        TaskFeedback.dialogProgress(context,task,31,taskNotice(context,null,31,text).setOngoing(true).build());
    }
    static void recoveryNotice(Context context,String task,String details,boolean review){
        Notification notice=taskNotice(context,null,31,details)
                .setStyle(new Notification.BigTextStyle().bigText(details)).setAutoCancel(true).build();
        TaskFeedback.result(context,task,task,31,details,notice,review);
    }
    private void stopWork(){
        synchronized(queued){
            if(stopping)return;
            stopping=true;
            if(!queued.isEmpty()){
                FileJobs jobs=FileJobs.get(this);
                List<String> ordinary=new ArrayList<>();
                for(String task:queued){
                    if(jobs.requestStop(task))ordinary.add(task);
                    else jobs.cancel(task);
                }
                if(!ordinary.isEmpty())stopCommands=controlWorker.submit(()->{
                    for(String task:ordinary)jobs.cancel(task);
                });
            }
        }
        worker.shutdown();
    }
    @Override public void onDestroy(){stopWork();super.onDestroy();}
    @Override public void onTimeout(int startId,int type){stopWork();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
}
