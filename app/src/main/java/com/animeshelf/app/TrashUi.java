package com.animeshelf.app;
import android.app.Activity;
import android.content.Intent;
import java.util.*;

/** Direct trash action shared by browser buttons, the viewer and the batch menu. */
public final class TrashUi {
    public static void confirm(Activity activity,List<Long> selection){
        List<Long> ids=new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty()){Ui.toast(activity,"请先选择图片");return;}
        AppDatabase db=AppDatabase.get(activity);boolean offline=true,anyOffline=false;for(long id:ids){Models.MediaItem m=db.getMedia(id);offline&=m!=null&&m.offline;anyOffline|=m!=null&&m.offline;}
        if(anyOffline&&!offline){Ui.toast(activity,"请分别处理离线记录和可用媒体");return;}
        if(offline){Ui.confirm(activity,"删除离线记录","仅移除所选离线记录及其图库关联，不删除磁盘文件或已恢复的图片。",()->TaskUi.notice(activity,"移除离线记录",p->{for(long id:ids){p.check();db.getWritableDatabase().delete("media","id=? AND offline=1 AND deleted=0",new String[]{""+id});}activity.sendBroadcast(new Intent(activity.getPackageName()+".FILES_CHANGED").setPackage(activity.getPackageName()));return "已移除离线记录，磁盘文件保留";},()->{if(activity instanceof BaseGalleryActivity)((BaseGalleryActivity)activity).fileSelectionCompleted(new HashSet<>(ids));}));return;}
        boolean allTrash=true,anyTrash=false;
        for(long id:ids)try(android.database.Cursor q=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+id})){boolean trashed=q.moveToFirst()&&q.getInt(0)!=0;allTrash&=trashed;anyTrash|=trashed;}
        if(allTrash){purge(activity,ids);return;}
        if(anyTrash){Ui.toast(activity,"请分别选择图库图片或回收站图片");return;}
        Ui.confirm(activity,"移入回收站","将移动 "+ids.size()+" 张图片及其标注文件，可从回收站恢复。未保存的标签和评分仍保留。",()->{
            submitDelete(activity,ids,"TRASH");
        });
    }
    private static void submitDelete(Activity activity,List<Long> ids,String operation){
        FileWorkUi.submitTracked(activity,"删除",()->FileJobs.get(activity).create(operation,ids,null),task->{
            if(activity instanceof BaseGalleryActivity)((BaseGalleryActivity)activity).trackDeletion(task,ids);
        });
    }
    public static void restore(Activity a,List<Long> selection){List<Long> ids=new ArrayList<>(selection);if(ids.isEmpty())return;Ui.confirm(a,"恢复所选图片","将恢复 "+ids.size()+" 张图片及其 XMP 到原文件夹，同名冲突不会覆盖。",()->FileWorkUi.submit(a,"恢复",()->FileJobs.get(a).create("RESTORE",ids,null),null));}
    public static void purge(Activity activity,List<Long> selection){
        List<Long> ids=new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty()){Ui.toast(activity,"回收站为空");return;}
        Ui.confirm(activity,"永久删除 "+ids.size()+" 张图片","将永久删除所选回收站图片、XMP 及其图库关联，无法撤销。失败的项目会保留记录以便重试。",()->{
            submitDelete(activity,ids,"PURGE");
        });
    }
}
