package com.animeshelf.app;
import android.app.*;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.*;

public final class TaskUi {
    public interface Load<T>{T run()throws Exception;}
    public static <T> void load(Activity a,String title,Load<T> task,java.util.function.Consumer<T> result){
        loadOn(worker,a,title,task,result);
    }
    static <T> void loadRead(Activity a,String title,Load<T> task,java.util.function.Consumer<T> result){
        loadOn(interactionWorker,a,title,task,result);
    }
    private static <T> void loadOn(ExecutorService executor,Activity a,String title,Load<T> task,
                                   java.util.function.Consumer<T> result){
        ProgressDialog dialog=loading(a,title,"正在读取…",null);
        executor.execute(()->{
            try{T value=task.run();a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed()){dialog.dismiss();result.accept(value);}});}
            catch(Exception e){a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed()){dialog.dismiss();new GalleryDialogBuilder(a).setTitle(title).setMessage(SidecarManager.message(e)).setPositiveButton("关闭",null).show();}});}
        });
    }
    public static final ExecutorService worker=serial("LibraryTasks");
    static final ExecutorService interactionWorker=serial("LibraryReads");
    static final ExecutorService quickWriteWorker=serial("QuickTagWrites");
    static final ExecutorService recommendationWorker=serial("ModelRecommendations");
    static final ExecutorService annotationWorker=serial("ModelAnnotations");
    static final ExecutorService presentationWorker=serial("ListUpdates");
    static final ThreadPoolExecutor albumReadWorker=createAlbumReadWorker();

    private static ThreadPoolExecutor createAlbumReadWorker(){
        int threads=Math.min(3,Math.max(2,Runtime.getRuntime().availableProcessors()/2));
        java.util.concurrent.atomic.AtomicInteger seq=new java.util.concurrent.atomic.AtomicInteger(1);
        ThreadPoolExecutor pool=new ThreadPoolExecutor(
                threads,threads,30L,TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                task->new Thread(()->{
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    task.run();
                },"AnimeShelf-AlbumReads-"+seq.getAndIncrement()));
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    static void drainAlbumReads()throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while(System.nanoTime()<deadline){
            if(albumReadWorker.getActiveCount()==0&&albumReadWorker.getQueue().isEmpty()){
                albumReadWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
                if(albumReadWorker.getActiveCount()==0&&albumReadWorker.getQueue().isEmpty())return;
            }
            Thread.sleep(5);
        }
    }

    static ExecutorService serial(String name){
        return Executors.newSingleThreadExecutor(task->new Thread(task,"AnimeShelf-"+name));
    }
    // For edits whose result is already visible on the refreshed row, only surface errors.
    static void update(Activity a,String title,Runnable work,Runnable refresh){
        notice(a,title,p->{work.run();return null;},refresh);
    }

    static void notice(Activity a,String title,Work work,Runnable refresh){
        worker.execute(()->{
            try{
                String result=work.run(new Progress(null,null));
                a.runOnUiThread(()->{
                    if(!a.isFinishing()&&!a.isDestroyed()&&refresh!=null)refresh.run();
                    if(result!=null)TaskFeedback.confirmation(a,result);
                });
            }catch(Exception e){
                TaskFeedback.toast(a,title+"失败："+SidecarManager.message(e),android.widget.Toast.LENGTH_LONG);
            }
        });
    }
    public interface Work{String run(Progress p)throws Exception;}
    public interface ResultWork<T>{T run(Progress p)throws Exception;}
    public static <T> void result(Activity a,String title,ResultWork<T> work,java.util.function.Consumer<T> completed){
        Progress p=stoppable(a,title,"安全停止","正在停止，已完成部分保留…");
        ProgressDialog dialog=p.dialog;
        worker.execute(()->{try{T value=work.run(p);a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed()){dialog.dismiss();completed.accept(value);}});}catch(Exception e){a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed()){dialog.dismiss();new GalleryDialogBuilder(a).setTitle(title).setMessage(SidecarManager.message(e)).setPositiveButton("关闭",null).show();}});}});
    }
    private static ProgressDialog loading(Activity a,String title,String message,String stop){
        ProgressDialog dialog=new ProgressDialog(a);
        dialog.setTitle(title);
        dialog.setMessage(message);
        dialog.setIndeterminate(true);
        dialog.setCancelable(false);
        if(stop!=null)dialog.setButton(AlertDialog.BUTTON_NEGATIVE,stop,(d,w)->{});
        dialog.show();
        if(stop!=null)ActionStyle.dialog(dialog,false);
        // Spinner layouts can share android.R.id.message with a hidden AlertDialog placeholder.
        var matches=new java.util.ArrayList<android.view.View>();
        dialog.getWindow().getDecorView().findViewsWithText(matches,message,android.view.View.FIND_VIEWS_WITH_TEXT);
        for(var view:matches)if(view instanceof android.widget.TextView detail&&detail.isShown()
                &&message.contentEquals(detail.getText())){
            detail.setTextSize(14);
            detail.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        }
        return dialog;
    }

    private static Progress stoppable(Activity a,String title,String stop,String stopping){
        var dialog=loading(a,title,"正在准备…",stop);
        Progress progress=new Progress(a,dialog);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->{
            v.setEnabled(false);
            progress.cancelled=true;
            dialog.setMessage(stopping);
        });
        return progress;
    }

    public static final class Progress {
        public volatile boolean cancelled;
        final Activity activity;final ProgressDialog dialog;
        private final java.util.function.Consumer<String> listener;
        Progress(Activity a,ProgressDialog d){activity=a;dialog=d;listener=null;}
        Progress(java.util.function.Consumer<String> listener){this.listener=listener;activity=null;dialog=null;}
        public void check()throws Exception{if(cancelled)throw new Exception("操作已取消，已完成的部分已保留");}
        // Coalesce UI work only. Listeners may also track cancellation or committed units.
        private String latest;
        private boolean posted;
        public void set(String text){
            if(listener!=null){listener.accept(text);return;}
            if(activity==null||dialog==null||cancelled)return;
            synchronized(this){
                if(java.util.Objects.equals(text,latest))return;
                latest=text;
                if(posted)return;
                posted=true;
            }
            activity.runOnUiThread(()->{
                String value;
                synchronized(this){value=latest;posted=false;}
                if(!cancelled&&!activity.isFinishing()&&!activity.isDestroyed()&&dialog.isShowing())dialog.setMessage(value);
            });
        }
    }
    public static void run(Activity a,String title,Work work,Runnable refresh){
        run(a,title,work,refresh,null);
    }
    public static void run(Activity a,String title,Work work,Runnable refresh,Runnable closed){
        run(a,title,work,refresh,closed,false);
    }

    static void runBrief(Activity a,String title,Work work,Runnable refresh){
        run(a,title,work,refresh,null,true);
    }

    private static void run(Activity a,String title,Work work,Runnable refresh,Runnable closed,boolean briefSuccess){
        Progress p=stoppable(a,title,"取消","正在安全停止…");
        ProgressDialog dialog=p.dialog;
        worker.execute(()->{
            String result;
            boolean success;
            try{result=work.run(p);success=true;}catch(Exception e){result=SidecarManager.message(e);success=false;}
            String finalResult=result;
            boolean brief=briefSuccess&&success;
            a.runOnUiThread(()->{
                if(a.isFinishing()||a.isDestroyed())return;
                dialog.dismiss();if(refresh!=null)refresh.run();
                if(brief){TaskFeedback.confirmation(a,finalResult);return;}
                AlertDialog resultDialog=new GalleryDialogBuilder(a).setTitle(title).setMessage(finalResult).setPositiveButton("关闭",null).create();
                if(closed!=null)resultDialog.setOnDismissListener(d->closed.run());resultDialog.show();
            });
        });
    }
}
