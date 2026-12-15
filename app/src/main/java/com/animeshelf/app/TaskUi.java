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
        ProgressDialog dialog=ProgressDialog.show(a,title,"正在读取…",true,false);
        executor.execute(()->{
            try{T value=task.run();a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed()){dialog.dismiss();result.accept(value);}});}
            catch(Exception e){a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed()){dialog.dismiss();new GalleryDialogBuilder(a).setTitle(title).setMessage(SidecarManager.message(e)).setPositiveButton("关闭",null).show();}});}
        });
    }
    public static final ExecutorService worker=serial("LibraryTasks");
    static final ExecutorService interactionWorker=serial("LibraryReads");
    static final ExecutorService quickWriteWorker=serial("QuickTagWrites");
    static final ExecutorService recommendationWorker=serial("ModelRecommendations");
    static final ExecutorService associationWorker=serial("ModelAssociations");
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
    static void notice(Activity a,String title,Work work,Runnable refresh){worker.execute(()->{try{
        String result=work.run(new Progress(null,null));a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed()&&refresh!=null)refresh.run();Ui.toast(a.getApplicationContext(),result);});
    }catch(Exception e){a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed())android.widget.Toast.makeText(a,title+"失败："+SidecarManager.message(e),android.widget.Toast.LENGTH_LONG).show();});}});}
    public interface Work{String run(Progress p)throws Exception;}
    public interface ResultWork<T>{T run(Progress p)throws Exception;}
    public static <T> void result(Activity a,String title,ResultWork<T> work,java.util.function.Consumer<T> completed){
        ProgressDialog dialog=new ProgressDialog(a);dialog.setTitle(title);dialog.setMessage("正在准备…");dialog.setCancelable(false);dialog.setButton(-2,"安全停止",(d,w)->{});dialog.show();ActionStyle.dialog(dialog,false);Progress p=new Progress(a,dialog);dialog.getButton(-2).setOnClickListener(v->{p.cancelled=true;dialog.setMessage("正在停止，已完成部分保留…");});
        worker.execute(()->{try{T value=work.run(p);a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed()){dialog.dismiss();completed.accept(value);}});}catch(Exception e){a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed()){dialog.dismiss();new GalleryDialogBuilder(a).setTitle(title).setMessage(SidecarManager.message(e)).setPositiveButton("关闭",null).show();}});}});
    }
    public static final class Progress {
        public volatile boolean cancelled;
        final Activity activity;final ProgressDialog dialog;
        private final java.util.function.Consumer<String> listener;
        Progress(Activity a,ProgressDialog d){activity=a;dialog=d;listener=null;}
        Progress(java.util.function.Consumer<String> listener){this.listener=listener;activity=null;dialog=null;}
        public void check()throws Exception{if(cancelled)throw new Exception("操作已取消，已完成的部分已保留");}
        public void set(String text){if(listener!=null)listener.accept(text);else if(activity!=null)activity.runOnUiThread(()->{if(!activity.isFinishing()&&dialog!=null&&dialog.isShowing())dialog.setMessage(text);});}
    }
    public static void run(Activity a,String title,Work work,Runnable refresh){
        run(a,title,work,refresh,null);
    }
    public static void run(Activity a,String title,Work work,Runnable refresh,Runnable closed){
        ProgressDialog dialog=new ProgressDialog(a);dialog.setTitle(title);dialog.setMessage("正在准备…");
        dialog.setCancelable(false);dialog.setButton(-2,"取消",(d,w)->{});dialog.show();ActionStyle.dialog(dialog,false);
        Progress p=new Progress(a,dialog);dialog.getButton(-2).setOnClickListener(v->{p.cancelled=true;dialog.setMessage("正在安全停止…");});
        worker.execute(()->{
            String result;
            try{result=work.run(p);}catch(Exception e){result=SidecarManager.message(e);}
            String finalResult=result;
            a.runOnUiThread(()->{
                if(a.isFinishing()||a.isDestroyed())return;
                dialog.dismiss();if(refresh!=null)refresh.run();
                AlertDialog resultDialog=new GalleryDialogBuilder(a).setTitle(title).setMessage(finalResult).setPositiveButton("关闭",null).create();
                if(closed!=null)resultDialog.setOnDismissListener(d->closed.run());resultDialog.show();
            });
        });
    }
}
