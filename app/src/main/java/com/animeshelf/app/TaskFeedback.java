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

final class TaskFeedback {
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

    static void post(Context context,String task,int id,Notification notification) {
        if (!allowed(context)) return;
        try {
            context.getSystemService(NotificationManager.class).notify(task,id,notification);
        } catch (SecurityException denied) {
            android.util.Log.d("AnimeShelf","Task notification permission changed",denied);
        }
    }

    static void toast(Context context,String message) {
        Context app=context.getApplicationContext();
        new Handler(Looper.getMainLooper()).post(()->Ui.toast(app,message));
    }

    static String modelOutcome(String task,String state) {
        return switch(state) {
            case "DONE" -> task+"完成";
            case "PARTIAL" -> task+"部分完成";
            case "PAUSED" -> task+"已暂停";
            default -> task+"失败";
        };
    }
}
