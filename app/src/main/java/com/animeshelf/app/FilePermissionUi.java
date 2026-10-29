package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/** Optional, user initiated broad local-file access; folder grants remain available. */
final class FilePermissionUi {
    static final int REQUEST=7294;
    static Intent settings(Activity activity){
        return new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+activity.getPackageName()));
    }
    static boolean open(Activity activity){
        try{activity.startActivityForResult(settings(activity),REQUEST);return true;}
        catch(ActivityNotFoundException unavailable){
            try{activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),REQUEST);return true;}
            catch(ActivityNotFoundException missing){Ui.toast(activity,"系统没有提供统一文件授权入口，请改为授权上级文件夹");return false;}
        }
    }
    static void explain(Activity activity,Runnable folder){
        AlertDialog.Builder dialog=new AlertDialog.Builder(activity).setTitle("统一文件授权")
            .setMessage("开启后可管理本机共享存储中的图片和 XMP，删除、移动和保存标注无需逐个文件夹授权。请在系统页面开启“允许管理所有文件”。也可以只授权包含图片的上级文件夹。");
        if(Build.VERSION.SDK_INT>=30)dialog.setPositiveButton(StorageAccess.allFilesAccess()?"查看系统授权":"一次授权本机文件",(d,n)->open(activity));
        dialog.setNeutralButton("只授权上级文件夹",(d,n)->folder.run()).setNegativeButton("取消",null).show();
    }
}
