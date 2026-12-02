package com.animeshelf.app;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityManager;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

public final class TaskFeedback {
    private final Context app;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final List<Message> waiting=new ArrayList<>();
    private Message current;
    private Toast shown;
    private final Runnable showNext=this::showNext;

    private record Message(String task,String text,boolean progress,int duration){}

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

    public static void post(Context context,String task,int id,Notification notification) {
        if (!allowed(context)) return;
        try {
            context.getSystemService(NotificationManager.class).notify(task,id,notification);
        } catch (SecurityException denied) {
            android.util.Log.d("AnimeShelf","Task notification permission changed",denied);
        }
    }

    public static void toast(Context context,String message) {
        finished(context,null,message);
    }

    public static void started(Context context,String task,String message) {
        queue(context).submit(new Message(task,message,true,Toast.LENGTH_SHORT));
    }

    public static void finished(Context context,String task,String message) {
        finished(context,task,message,Toast.LENGTH_SHORT);
    }

    public static void finished(Context context,String task,String message,int duration) {
        queue(context).submit(new Message(task,message,false,duration));
    }

    private static TaskFeedback queue(Context context){
        return ((GalleryApplication)context.getApplicationContext()).taskFeedback;
    }

    private void submit(Message message) {
        if(Looper.myLooper()==main.getLooper())enqueue(message);
        else main.post(()->enqueue(message));
    }

    private static boolean matchesProgress(Message candidate,String task) {
        return candidate!=null&&candidate.progress&&task!=null&&task.equals(candidate.task);
    }

    private void enqueue(Message message) {
        if(matchesProgress(current,message.task)){
            if(message.progress)return;
            main.removeCallbacks(showNext);
            shown.cancel();
            show(message);
            return;
        }
        for(int i=0;i<waiting.size();i++){
            if(matchesProgress(waiting.get(i),message.task)){
                if(!message.progress)waiting.set(i,message);
                return;
            }
        }
        if(current==null)show(message);
        else waiting.add(message);
    }

    private void showNext() {
        current=null;
        shown=null;
        if(!waiting.isEmpty())show(waiting.remove(0));
    }

    private void show(Message message) {
        current=message;
        shown=Toast.makeText(app,message.text,message.duration);
        shown.show();
        int displayTime=message.duration==Toast.LENGTH_LONG?3500:2000;
        AccessibilityManager accessibility=app.getSystemService(AccessibilityManager.class);
        if(accessibility!=null)displayTime=accessibility.getRecommendedTimeoutMillis(displayTime,AccessibilityManager.FLAG_CONTENT_TEXT);
        main.postDelayed(showNext,displayTime);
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
