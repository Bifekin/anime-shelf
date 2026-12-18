package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.widget.TextView;
import com.animeshelf.app.security.AppLockManager;
import java.util.*;

/** Keep the old directory list as a prompt only. The system must grant access to the new UID. */
final class HandoffAccess {
    static final int TREE = 3110;
    static void show(Activity a) {
        if (AppLockManager.needsUnlock(a)) return;
        var prefs=a.getSharedPreferences(LibraryHandoff.PREFS,0);
        if (!prefs.getBoolean("imported",false)) return;
        List<String> roots=new ArrayList<>(prefs.getStringSet("trees",Collections.emptySet()));
        Collections.sort(roots);
        var grants=a.getContentResolver().getPersistedUriPermissions();
        List<String> actions=new ArrayList<>();
        actions.add("选择可访问的照片和视频");
        boolean modern=Build.VERSION.SDK_INT>=30;
        if (modern) actions.add(StorageAccess.allFilesAccess()?"本机文件 · 已统一授权":"授权本机文件");
        for (String uri : roots) {
            String state="未授权";
            for (var p : grants) if (p.getUri().toString().equals(uri) && p.isReadPermission())
                state=p.isWritePermission()?"可读写":"只读";
            actions.add(DocumentsContract.getTreeDocumentId(Uri.parse(uri))+" · "+state);
        }
        TextView summary=Ui.title(a,"迁移核对",18);
        summary.append("\n"+prefs.getString("report","")+"\n请核对原媒体和回收站。旧保险箱未迁移。");
        int pad=Ui.dp(a,17);
        summary.setPadding(pad,pad,pad,pad);
        summary.setTextSize(14);
        var dialog=new GalleryDialogBuilder(a).setCustomTitle(summary).setNegativeButton("关闭",null);
        if (holdTrash(a)) dialog.setPositiveButton("核对完成",(d,i) -> Ui.confirm(a,"恢复原清理设置",
                "将按原设置自动清理已过期的回收站项目。请确认已核对回收站。",
                () -> prefs.edit().putBoolean("verified",true).apply()));
        dialog.setItems(actions.toArray(new String[0]),(d,i) -> {
            if (i==0) { a.requestPermissions(MainActivity.neededPermissions(),3120); return; }
            if (modern && i==1) { FilePermissionUi.explain(a); return; }
            String root=roots.get(modern?i-2:i-1);
            prefs.edit().putString("requested",root).apply();
            Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .putExtra(DocumentsContract.EXTRA_INITIAL_URI,Uri.parse(root))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            try { a.startActivityForResult(picker,TREE); }
            catch (android.content.ActivityNotFoundException e) { Ui.toast(a,"系统没有目录授权入口"); }
        });
        dialog.show();
    }

    static void granted(Activity a,int result,Intent data) {
        var prefs=a.getSharedPreferences(LibraryHandoff.PREFS,0);
        String requested=prefs.getString("requested","");
        prefs.edit().remove("requested").apply();
        if (result!=Activity.RESULT_OK || data==null || data.getData()==null) return;
        if (!requested.equals(data.getData().toString())
                || !prefs.getStringSet("trees",Collections.emptySet()).contains(requested)) {
            Ui.toast(a,"选择的目录与原目录不同，未保存授权");
            return;
        }
        try {
            new StorageAccess(a).grant(data);
            Ui.toast(a,"目录已重新授权");
        } catch (RuntimeException error) {
            Ui.toast(a,"无法保留授权，请确认选择了原目录");
        }
    }
    static boolean holdTrash(android.content.Context c) {
        var prefs=c.getSharedPreferences(LibraryHandoff.PREFS,0);
        return prefs.getBoolean("imported",false) && !prefs.getBoolean("verified",false)
                && LibraryMaintenanceWorker.trashRetentionDays(c)>0;
    }

    private HandoffAccess() {}
}
