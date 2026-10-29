package com.animeshelf.app;
import android.app.Activity;
import android.content.Intent;
import java.util.*;

/** Direct trash action shared by browser buttons, the viewer and the batch menu. */
public final class TrashUi {
    public static final int REQUEST=7291;
    public static void confirm(Activity activity,List<Long> selection){
        List<Long> ids=new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty()){Ui.toast(activity,"请先选择图片");return;}
        boolean allTrash=true,anyTrash=false;AppDatabase db=AppDatabase.get(activity);
        for(long id:ids)try(android.database.Cursor q=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+id})){boolean trashed=q.moveToFirst()&&q.getInt(0)!=0;allTrash&=trashed;anyTrash|=trashed;}
        if(allTrash){purge(activity,ids);return;}
        if(anyTrash){Ui.toast(activity,"请分别选择图库图片或回收站图片");return;}
        Ui.confirm(activity,"移入回收站","将移动 "+ids.size()+" 张图片及其标注文件，可从回收站恢复。未保存的标签和评分仍保留。",()->{
            String token=SelectionStore.save(activity,ids);activity.startActivityForResult(new Intent(activity,TrashActivity.class).putExtra("selection",token),REQUEST);
        });
    }
    public static void purge(Activity activity,List<Long> selection){
        List<Long> ids=new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty()){Ui.toast(activity,"回收站为空");return;}
        Ui.confirm(activity,"永久删除 "+ids.size()+" 张图片","将永久删除所选回收站图片、XMP 及其图库关联，无法撤销。失败的项目会保留记录以便重试。",()->{
            String token=SelectionStore.save(activity,ids);activity.startActivityForResult(new Intent(activity,TrashActivity.class).putExtra("selection",token).putExtra("purge",true),REQUEST);
        });
    }
}
