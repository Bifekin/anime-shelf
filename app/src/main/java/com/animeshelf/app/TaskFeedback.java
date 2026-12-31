package com.animeshelf.app;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityManager;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

public final class TaskFeedback {
    // A detail page may consume a result only for the actual task it is displaying.
    public interface Detail { boolean showingTask(String tag,boolean needsReview); }

    /** Owned by one run. Check before building a notification, never throttle the task or its result. */
    public static final class Updates {
        private long next;
        private String last;
        public boolean due(String text) {
            long now=SystemClock.elapsedRealtime();
            if(now<next||text.equals(last))return false;
            last=text;
            next=now+750;
            return true;
        }
    }

    private record Key(String tag,int id){}
    private record Result(Key key,Notification notice,boolean review,PendingIntent reviewAction,long bannerDeadline){}
    private record Message(String task,String text,boolean progress,int duration,Result result){}
    private record Receipt(String attempt,int summaryHash,int detailHash,boolean review){}

    private final Context app;
    private final Handler main=new Handler(Looper.getMainLooper());
    private static final int MAX_WAITING_RESULTS=8;
    private final List<Message> waiting=new ArrayList<>();
    private int earlier,earlierReview;
    private final LinkedHashMap<Key,Receipt> recent=new LinkedHashMap<>();
    // Only optional notices from in-app dialogs. Foreground services keep their own IDs.
    private final LinkedHashMap<Key,Notification> dialogs=new LinkedHashMap<>();
    private WeakReference<Activity> host=new WeakReference<>(null);
    private boolean switching;
    private Message current;
    private Toast shown;
    private final Runnable showNext=this::showNext;
    private final Runnable checkBanner=this::drain;
    private String lastHint;
    private final Runnable forgetHint=()->lastHint=null;

    TaskFeedback(Context app){this.app=app;}

    static void requestNotifications(Activity activity) {
        if (allowed(activity)) return;
        SharedPreferences display=activity.getSharedPreferences("display",0);
        if (display.getBoolean("askedTaskNotifications",false)) return;
        display.edit().putBoolean("askedTaskNotifications",true).apply();
        activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},508);
    }

    private static boolean allowed(Context context) {
        return Build.VERSION.SDK_INT<33
                || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED;
    }

    public static boolean post(Context context,String task,int id,Notification notification) {
        if (!allowed(context)) return false;
        try {
            NotificationManager manager=context.getSystemService(NotificationManager.class);
            if((notification.flags&Notification.FLAG_ONGOING_EVENT)==0) {
                if(!manager.areNotificationsEnabled())return false;
                var channel=manager.getNotificationChannel(notification.getChannelId());
                if(channel!=null&&channel.getImportance()==NotificationManager.IMPORTANCE_NONE)return false;
            }
            manager.notify(task,id,notification);
            return true;
        } catch (SecurityException denied) {
            android.util.Log.d("AnimeShelf","Task notification permission changed",denied);
            return false;
        }
    }

    /** Direct UI hints stay immediate. Do not queue a second copy behind the first one. */
    public static void toast(Context context,String text) {
        toast(context,text,Toast.LENGTH_SHORT);
    }

    public static void toast(Context context,String text,int duration) {
        if(text==null||text.trim().isEmpty())return;
        var queue=queue(context);
        queue.onMain(()->{
            if(text.equals(queue.lastHint))return;
            queue.lastHint=text;
            Toast.makeText(queue.app,text,duration).show();
            queue.main.removeCallbacks(queue.forgetHint);
            queue.main.postDelayed(queue.forgetHint,queue.displayTime(duration));
        });
    }

    // An ordinary success must not cover an existing Undo button, even for non-service edits.
    static void confirmation(Context context,String text) {
        var queue=queue(context);
        queue.onMain(()->{
            Activity activity=queue.host.get();
            if(activity!=null&&ActionSnackbar.active(activity)){
                if(queue.waiting.stream().noneMatch(m->m.task==null&&text.equals(m.text)))
                    queue.enqueue(new Message(null,text,false,Toast.LENGTH_SHORT,null));
            }else toast(context,text);
        });
    }

    public static void started(Context context,String task,String message) {
        queue(context).submit(new Message(task,message,true,Toast.LENGTH_SHORT,null));
    }

    public static void finished(Context context,String task,String message,int duration) {
        queue(context).submit(new Message(task,message,false,duration,null));
    }

    public static void finished(Context context,String task,String message) {
        finished(context,task,message,Toast.LENGTH_SHORT);
    }

    /** The attempt pairs a start and its result. The tag identifies the resumable task. */
    public static void result(Context context,String attempt,String tag,int id,String message,
                              Notification notice,boolean review) {
        result(context,attempt,tag,id,message,notice,review,review?notice.contentIntent:null);
    }

    // An issue keeps its place in the queue even when there is no detail page to open.
    static void result(Context context,String attempt,String tag,int id,String message,
                       Notification notice,boolean review,PendingIntent reviewAction) {
        long deadline=review&&id==FileJobService.RESULT_NOTIFICATION?SystemClock.uptimeMillis()+350:0;
        var result=new Result(new Key(tag,id),notice,review,reviewAction,deadline);
        queue(context).submit(new Message(attempt==null?tag:attempt,message,false,Toast.LENGTH_SHORT,result));
    }

    static void dialogProgress(Context context,String tag,int id,Notification notice) {
        var queue=queue(context);
        queue.onMain(()->{
            queue.dialogs.put(new Key(tag,id),notice);
            if(queue.host.get()==null&&!queue.switching)post(queue.app,tag,id,notice);
        });
    }

    private void cancel(Key key) {
        try { app.getSystemService(NotificationManager.class).cancel(key.tag,key.id); }
        catch(SecurityException denied){android.util.Log.d("AnimeShelf","Task notification permission changed",denied);}
    }

    // A retry supersedes only its own previous receipt, including a deferred one.
    static void retry(Context context,String tag,int id) {
        var queue=queue(context);
        queue.onMain(()->{
            Key key=new Key(tag,id);
            queue.recent.remove(key);
            queue.waiting.removeIf(m->m.result!=null&&m.result.key.equals(key));
            queue.cancel(key);
        });
    }

    private static TaskFeedback queue(Context context){
        return ((GalleryApplication)context.getApplicationContext()).taskFeedback;
    }

    void resume(Activity activity) {
        if(activity instanceof com.animeshelf.app.security.AppLockActivity
                ||com.animeshelf.app.security.AppLockManager.needsUnlock(activity)) {
            background();
            return;
        }
        if(!switching&&host.get()==null)dialogs.keySet().forEach(this::cancel);
        host=new WeakReference<>(activity);
        switching=false;
        drain();
    }

    void pause(Activity activity) {
        if(host.get()!=activity)return;
        host.clear();
        // Wait for the next resume or a real background transition, including across rotation.
        switching=true;
    }

    void background() {
        switching=false;
        host.clear();
        main.removeCallbacks(checkBanner);
        dialogs.forEach((key,notice)->post(app,key.tag,key.id,notice));
        waiting.removeIf(m->m.progress||publish(m));
        if(current!=null&&current.progress)cancelProgress();
    }

    private void onMain(Runnable action) {
        if(Looper.myLooper()==main.getLooper())action.run();
        else main.post(action);
    }

    private void submit(Message message) {
        onMain(()->enqueue(message));
    }

    private boolean publish(Message m) {
        if(m.result==null)return false;
        Key key=m.result.key;
        return post(app,key.tag,key.id,m.result.notice);
    }

    private static boolean matchesProgress(Message candidate,String task) {
        return candidate!=null&&candidate.progress&&task!=null&&task.equals(candidate.task);
    }

    private void cancelProgress() {
        main.removeCallbacks(showNext);
        shown.cancel();
        current=null;
        shown=null;
    }

    private void enqueue(Message message) {
        if(message.progress&&host.get()==null)return;
        Result result=message.result;
        if(result!=null){
            dialogs.remove(result.key);
            // No replay after a host change. Keep only a bounded signature, not intents or paths.
            CharSequence text=result.notice.extras.getCharSequence(Notification.EXTRA_TEXT);
            Receipt receipt=new Receipt(message.task,Objects.hashCode(message.text),
                    Objects.hashCode(text==null?null:text.toString()),result.review);
            if(receipt.equals(recent.put(result.key,receipt)))return;
            if(recent.size()>32)recent.remove(recent.keySet().iterator().next());
            waiting.removeIf(m->m.result!=null&&result.key.equals(m.result.key));
        }
        if(matchesProgress(current,message.task)){
            if(message.progress)return;
            cancelProgress();
        }
        for(int i=0;i<waiting.size();i++){
            if(matchesProgress(waiting.get(i),message.task)){
                if(message.progress)return;
                waiting.remove(i);
                break;
            }
        }
        if(result!=null&&host.get()==null&&!switching&&publish(message))return;
        // Notification permission may stay off for a long time. Prefer results needing review
        // and summarize overflow instead of retaining an unbounded list of PendingIntents.
        if(result!=null&&waiting.size()>=MAX_WAITING_RESULTS){
            Message oldest=null;
            for(Message item:waiting){
                if(item.result==null)continue;
                if(oldest==null)oldest=item;
                if(!item.result.review){oldest=item;break;}
            }
            if(oldest!=null){
                earlier++;
                if(oldest.result.review&&!result.review)return;
                waiting.remove(oldest);
                if(oldest.result.review)earlierReview++;
            }
        }
        waiting.add(message);
        drain();
    }

    private void showNext() {
        current=null;
        shown=null;
        drain();
    }

    void drain() {
        main.removeCallbacks(checkBanner);
        if(waiting.isEmpty()&&earlier==0)return;
        Activity activity=host.get();
        if(activity==null||activity.isFinishing()||activity.isDestroyed())return;
        // A visible detail is already the receipt, even while an unrelated Undo is on screen.
        if(activity instanceof Detail detail)
            waiting.removeIf(m->m.result!=null&&detail.showingTask(m.result.key.tag,m.result.review));
        if(current!=null||ActionSnackbar.active(activity))return;
        while(!waiting.isEmpty()){
            Message next=waiting.get(0);
            if(next.result!=null){
                if(next.result.bannerDeadline>0&&FileTaskBanner.supported(activity)){
                    // The existing file-change broadcast refreshes the gallery's conflict banner.
                    // Give it one chance, then fall back to the actionable receipt without querying again.
                    if(FileTaskBanner.showingFailure(activity,next.result.key.tag)){
                        waiting.remove(0);
                        continue;
                    }
                    if(SystemClock.uptimeMillis()<next.result.bannerDeadline){
                        main.postAtTime(checkBanner,next.result.bannerDeadline);
                        return;
                    }
                }
                PendingIntent open=next.result.reviewAction;
                if(open!=null){
                    waiting.remove(0);
                    ActionSnackbar.show(activity,next.text,"查看",ActionSnackbar.DEFAULT_DURATION_MS,()->{
                        try{open.send();}
                        catch(PendingIntent.CanceledException e){Ui.toast(activity,"任务入口已失效，请从菜单打开任务详情");}
                    });
                    return;
                }
            }
            current=waiting.remove(0);
            shown=Toast.makeText(app,current.text,current.duration);
            shown.show();
            main.postDelayed(showNext,displayTime(current.duration));
            return;
        }
        if(earlier>0){
            String summary="另有 "+earlier+" 项任务已结束"+(earlierReview==0?"":"，其中 "+earlierReview+" 项需核对");
            earlier=earlierReview=0;
            toast(app,summary);
        }
    }

    private int displayTime(int duration) {
        int millis=duration==Toast.LENGTH_LONG?3500:2000;
        AccessibilityManager accessibility=app.getSystemService(AccessibilityManager.class);
        return accessibility==null?millis:accessibility.getRecommendedTimeoutMillis(millis,AccessibilityManager.FLAG_CONTENT_TEXT);
    }

    public static String modelOutcome(String task,String state) {
        return switch(state) {
            case "DONE" -> task+"完成";
            case "PARTIAL" -> task+"部分完成";
            case "PAUSED" -> task+"已暂停";
            default -> task+"失败";
        };
    }
}
