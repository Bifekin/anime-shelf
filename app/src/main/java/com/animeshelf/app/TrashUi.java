package com.animeshelf.app;
import android.app.Activity;
import android.database.Cursor;
import java.util.*;

/** Direct trash action shared by browser buttons, the viewer and the batch menu. */
public final class TrashUi {
    private static final int SELECTION_PAGE=400;

    public static void confirm(Activity activity,List<Long> selection){
        confirm(activity,selection,null);
    }

    static void confirm(Activity activity,List<Long> selection,Boolean whole){
        List<Long> ids=selection instanceof ShuffleGrant?selection:new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty()){Ui.toast(activity,"请先选择图片");return;}
        AppDatabase db=AppDatabase.get(activity);
        SelectionUi.check(activity,ids,()->inspect(db,ids),state->confirmChecked(activity,db,ids,state,whole));
    }

    record OfflineSelection(List<Long> ids,int tagged,int pending,int stacked) {}

    static OfflineSelection inspectOffline(AppDatabase db,List<Long> ids){
        int tagged=0,pending=0,stacked=0;
        var eligible=new ArrayList<Long>();
        for(int offset=0;offset<ids.size();offset+=SELECTION_PAGE){
            String[] args=selectionPage(ids,offset);
            try(Cursor rows=db.getReadableDatabase().rawQuery(
                    "SELECT id,tag_count,EXISTS(SELECT 1 FROM sidecar_jobs WHERE media_id=media.id AND status<>'SAVED'),stack_id"
                    +" FROM media WHERE offline=1 AND "+OfflineIdentity.ELIGIBLE+" AND id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                while(rows.moveToNext()){
                    eligible.add(rows.getLong(0));
                    if(rows.getInt(1)>0)tagged++;
                    pending+=rows.getInt(2);
                    if(rows.getLong(3)>0)stacked++;
                }
            }
        }
        return new OfflineSelection(eligible,tagged,pending,stacked);
    }

    static void confirmOffline(Activity a,List<Long> selection){
        var ids=new ArrayList<>(new LinkedHashSet<>(selection));
        var db=AppDatabase.get(a);
        TaskUi.loadRead(a,"核对离线记录",()->inspectOffline(db,ids),stats->{
            int count=stats.ids.size();
            if(count==0){Ui.toast(a,"没有可移除的离线记录，已跳过 "+ids.size()+" 项");return;}
            String msg=stats.tagged+" 张含正式标签，"+stats.pending+" 张有待保存元数据，"+stats.stacked+" 张属于图片堆叠。"
                    +(count<ids.size()?"\n已排除 "+(ids.size()-count)+" 项已恢复或受保护的记录。":"")
                    +"\n\n将移除对应图库记录及关联。磁盘上的原始文件不会被删除。";
            Ui.confirmDanger(a,"移除 "+count+" 条离线记录",msg,()->
                    TaskUi.run(a,"移除离线记录",p->removeOffline(db,stats.ids,p),()->BaseGalleryActivity.clearSubmittedSelection(a,ids)));
        });
    }

    static String removeOffline(AppDatabase db,List<Long> ids,TaskUi.Progress p){
        var sql=db.getWritableDatabase();
        int done=0,removed=0,online=0;
        String stop="";
        try{
            while(done<ids.size()){
                if(p.cancelled){stop="已停止 · ";break;}
                String[] args=selectionPage(ids,done);
                String scope="id IN("+BulkMetadataEdit.marks(args.length)+")";
                int count,returned;
                sql.beginTransactionNonExclusive();
                try{
                    returned=(int)android.database.DatabaseUtils.longForQuery(sql,
                            "SELECT COUNT(*) FROM media WHERE offline=0 AND deleted=0 AND "+scope,args);
                    count=sql.delete("media","offline=1 AND "+OfflineIdentity.ELIGIBLE+" AND "+scope,args);
                    sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
                removed+=count;online+=returned;done+=args.length;
                p.set("已处理 "+done+" / "+ids.size()+" 项");
            }
        }catch(android.database.SQLException e){stop="移除中断 · ";}
        finally{if(removed>0)OfflineMedia.changed(db.context());}
        return stop+"已移除 "+removed+" 条记录，已恢复在线 "+online+" 张，其他跳过 "+(done-removed-online)
                +" 项，未处理 "+(ids.size()-done)+" 项。磁盘文件保留。";
    }

    private record State(int offline,int trashed) {}

    private static State inspect(AppDatabase db,List<Long> ids){
        int offline=0,trashed=0;
        for(int offset=0;offset<ids.size();offset+=SELECTION_PAGE){
            String[] args=selectionPage(ids,offset);
            try(Cursor rows=db.getReadableDatabase().rawQuery(
                    "SELECT SUM(offline<>0 AND deleted IN(0,1)),SUM(deleted<>0) FROM media WHERE id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                if(rows.moveToFirst()){offline+=rows.getInt(0);trashed+=rows.getInt(1);}
            }
        }
        return new State(offline,trashed);
    }

    private static void confirmChecked(Activity activity,AppDatabase db,List<Long> ids,State state,Boolean whole){
        if(ids instanceof ShuffleGrant&&(state.offline>0||state.trashed>0)){
            Ui.toast(activity,"所选图片已变化，请重新选择");
            return;
        }
        int offline=state.offline,trashed=state.trashed;
        if(offline>0&&offline<ids.size()){Ui.toast(activity,"请分别处理离线记录和可用媒体");return;}
        if(offline==ids.size()){confirmOffline(activity,ids);return;}
        if(trashed==ids.size()){purge(activity,ids);return;}
        if(trashed>0){Ui.toast(activity,"请分别选择图库图片或回收站图片");return;}
        String description=whole==null?"":StackUi.scopeSummary(activity,whole,ids.size())+"\n";
        Ui.confirmDanger(activity,"移入回收站",description+"将移动 "+ids.size()+" 张图片及其标注文件，可从回收站恢复。未保存的标签和评分仍保留。",()->{
            if(whole!=null&&!StackUi.sameScope(activity,whole))return;
            submitDelete(activity,ids,"TRASH");
        });
    }
    private static String[] selectionPage(List<Long> ids,int offset){
        return ids.subList(offset,Math.min(offset+SELECTION_PAGE,ids.size())).stream().map(String::valueOf).toArray(String[]::new);
    }
    static int archivedCount(AppDatabase db,List<Long> ids){
        int count=0;
        for(int offset=0;offset<ids.size();offset+=SELECTION_PAGE){
            String[] args=selectionPage(ids,offset);
            try(Cursor rows=db.getReadableDatabase().rawQuery(
                    "SELECT COUNT(*) FROM media WHERE deleted=1 AND id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                if(rows.moveToFirst())count+=rows.getInt(0);
            }
        }
        return count;
    }
    private static void submitDelete(Activity activity,List<Long> ids,String operation){
        FileWorkUi.StartNotice notice=ids.size()>=FileJobs.BULK_THRESHOLD
                ?FileWorkUi.StartNotice.SUBMITTED:FileWorkUi.StartNotice.NONE;
        FileWorkUi.submit(activity,"删除",notice,
                () -> {
                    ShuffleGrant.require(activity,ids);
                    return FileJobs.get(activity).create(operation,ids,null);
                },
                ()->BaseGalleryActivity.clearSubmittedSelection(activity,ids));
    }
    public static void restore(Activity a,List<Long> selection){List<Long> ids=new ArrayList<>(selection);if(ids.isEmpty())return;Ui.confirm(a,"恢复所选图片","将恢复 "+ids.size()+" 张图片及其 XMP 到原文件夹，同名冲突不会覆盖。",()->FileWorkUi.submit(a,"恢复",()->FileJobs.get(a).create("RESTORE",ids,null),()->BaseGalleryActivity.clearSubmittedSelection(a,ids)));}
    public static void purge(Activity activity,List<Long> selection){
        List<Long> ids=new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty()){Ui.toast(activity,"回收站为空");return;}
        Ui.confirmDanger(activity,"永久删除 "+ids.size()+" 张图片","将永久删除所选回收站图片、XMP 及其图库关联，无法撤销。失败的项目会保留记录以便重试。",()->{
            submitDelete(activity,ids,"PURGE");
        });
    }
}
