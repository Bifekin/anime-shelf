package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import java.util.*;

/** Explicit save-all covers the library, not the currently loaded thumbnail page. */
final class MetadataSave {
    static String pendingFrom(){return " FROM sidecar_jobs j JOIN media m ON m.id=j.media_id WHERE m.deleted=0 AND j.status<>'SAVED'"
            +com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")+com.animeshelf.app.hidden.HiddenSql.notPending("m");}
    static final class Row {long id;String name,status,error;}

    static List<Row> rows(Context c,int offset,int limit){
        return rows(c,"ALL",offset,limit);
    }

    static List<Row> rows(Context c,String filter,int offset,int limit){
        String extra="";
        if("CONFLICT".equals(filter))extra=" AND j.status='CONFLICT'";
        else if("FAILED".equals(filter))extra=" AND j.status='FAILED'";
        else if("PENDING".equals(filter))extra=" AND j.status IN('PENDING','WAITING_FILE')";
        List<Row> rows=new ArrayList<>();
        try(Cursor q=AppDatabase.get(c).getReadableDatabase().rawQuery(
                "SELECT m.id,m.name,j.status,j.error"+pendingFrom()+extra+" ORDER BY m.id LIMIT ? OFFSET ?",
                new String[]{""+limit,""+offset})){
            while(q.moveToNext()){
                Row r=new Row();
                r.id=q.getLong(0);r.name=q.getString(1);r.status=q.getString(2);r.error=q.getString(3);
                if(r.error==null||r.error.isEmpty())
                    r.error="WAITING_FILE".equals(r.status)?"等待文件任务完成"
                            :"CONFLICT".equals(r.status)?"外部文件与图库有冲突，请比较后选择"
                            :"FAILED".equals(r.status)?"上次保存未完成，请重试以获取具体原因"
                            :"图库改动尚未写入 XMP";
                rows.add(r);
            }
        }
        return rows;
    }

    static List<Long> conflictIds(Context c){
        List<Long> ids=new ArrayList<>();
        try(Cursor q=AppDatabase.get(c).getReadableDatabase().rawQuery(
                "SELECT m.id"+pendingFrom()+" AND j.status='CONFLICT' ORDER BY m.id",null)){
            while(q.moveToNext())ids.add(q.getLong(0));
        }
        return ids;
    }

    static String conflictBadge(String error){
        if(error==null)return "双向修改";
        if(error.contains("已从外部删除"))return "外部 XMP 已删";
        if(error.contains("共享"))return "共享 XMP 分歧";
        if(error.contains("两种 XMP"))return "新旧命名不同";
        return "双向修改";
    }

    static final class Result {int total,saved,unfinished;final List<String> errors=new ArrayList<>();String message(){return "已写入文件 "+saved+" / "+total+" 张"+(unfinished==0?"。":"；未完成 "+unfinished+" 张。\n\n"+String.join("\n",errors));}}
    static Result saveAll(Context c,TaskUi.Progress progress)throws Exception{
        MetadataWriteBatch batch=new MetadataWriteBatch(c);MetadataWriteBatch.Run run=batch.create(null,false);
        run=batch.run(run.id,new MetadataWriteBatch.Progress(){public boolean stopped(){return progress!=null&&progress.cancelled;}public void update(MetadataWriteBatch.Run r){if(progress!=null)progress.set(r.processed+" / "+r.total);}});
        Result result=new Result();if(run==null)return result;result.total=run.total;result.saved=run.saved;result.unfinished=run.total-run.saved;
        try(Cursor q=AppDatabase.get(c).getReadableDatabase().rawQuery("SELECT COALESCE(m.name,'图片 '||i.media_id),i.error FROM metadata_save_items i LEFT JOIN media m ON m.id=i.media_id WHERE i.run_id=? AND i.status='FAILED' ORDER BY i.media_id LIMIT 10",new String[]{""+run.id})){while(q.moveToNext())result.errors.add(q.getString(0)+"："+q.getString(1));}return result;
    }
    static void confirm(Activity a){if(MetadataWriteService.busy()){Ui.toast(a,"元数据任务正在运行");return;}TaskUi.load(a,"读取保存状态",()->new MetadataWriteBatch(a).latest(),run->confirm(a,run));}
    static void confirm(Activity a,MetadataWriteBatch.Run run){if(MetadataWriteService.busy()){Ui.toast(a,"元数据任务正在运行");return;}
        if(run!=null&&run.active()&&run.restoring()){Ui.toast(a,"请在元数据任务中继续还原或结束当前还原批次");return;}
        if(run!=null&&run.active()&&run.conflictsOnly()){Ui.toast(a,"请在元数据任务中继续或结束当前冲突处理");return;}
        String message=run!=null&&run.active()?"先继续当前未完成的保存批次；其他新改动可在之后再次保存。"+(run.force?"该批次采用图库数据，将覆盖对应 XMP 字段。":"外部冲突会保留供核对。"):"确认保存图库中全部未保存的元数据到 XMP？外部冲突会保留供核对。";Ui.confirm(a,"保存全部元数据",message,()->show(a,null));}
    static void show(Activity a,Runnable refresh){start(a,null,false);}
    static void start(Activity a,List<Long> ids,boolean force){TaskUi.load(a,"准备保存元数据",()->new MetadataWriteBatch(a).create(ids,force),run->{MetadataWriteService.start(a,run.id);if(a instanceof MetadataStatusActivity)((MetadataStatusActivity)a).reload();});}
}
