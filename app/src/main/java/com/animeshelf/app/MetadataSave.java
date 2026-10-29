package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.widget.*;
import java.util.*;

/** Explicit save-all covers the library, not the currently loaded thumbnail page. */
final class MetadataSave {
    static final class Row {long id;String name,status,error;}
    static List<Row> rows(Context c,int offset,int limit){
        List<Row> rows=new ArrayList<>();try(Cursor q=AppDatabase.get(c).getReadableDatabase().rawQuery("SELECT m.id,m.name,j.status,j.error FROM sidecar_jobs j JOIN media m ON m.id=j.media_id WHERE m.deleted=0 AND j.status<>'SAVED' ORDER BY m.id LIMIT ? OFFSET ?",new String[]{""+limit,""+offset})){while(q.moveToNext()){Row r=new Row();r.id=q.getLong(0);r.name=q.getString(1);r.status=q.getString(2);r.error=q.getString(3);if(r.error==null||r.error.isEmpty())r.error="WAITING_FILE".equals(r.status)?"等待文件任务完成":"CONFLICT".equals(r.status)?"外部文件与图库有冲突，请比较后选择":"FAILED".equals(r.status)?"上次保存未完成，请重试以获取具体原因":"图库改动尚未写入 XMP";rows.add(r);}}return rows;
    }
    static final class Result {int total,saved,unfinished;final List<String> errors=new ArrayList<>();String message(){return "已写入文件 "+saved+" / "+total+" 张"+(unfinished==0?"。":"；未完成 "+unfinished+" 张。\n\n"+String.join("\n",errors));}}
    static Result saveAll(Context c,TaskUi.Progress progress)throws Exception{
        List<Row> snapshot=rows(c,0,Integer.MAX_VALUE);Result result=new Result();result.total=snapshot.size();SidecarManager sidecar=new SidecarManager(c,AppDatabase.get(c));
        for(Row row:snapshot){if(progress!=null){progress.check();progress.set((result.saved+result.unfinished+1)+" / "+result.total+" · "+row.name);}if(sidecar.exportById(row.id))result.saved++;else{result.unfinished++;if(result.errors.size()<10){String error="记录已变化，请刷新";try(Cursor q=AppDatabase.get(c).getReadableDatabase().rawQuery("SELECT status,error FROM sidecar_jobs WHERE media_id=?",new String[]{""+row.id})){if(q.moveToFirst())error=q.isNull(1)?"PENDING".equals(q.getString(0))?"保存期间又有新改动，请再次保存":"文件任务未完成或图片暂不可访问":q.getString(1);}result.errors.add(row.name+"："+error);}}}return result;
    }
    static void show(Activity a,Runnable refresh){TaskUi.result(a,"保存全部未保存改动",p->saveAll(a,p),result->{if(refresh!=null)refresh.run();a.sendBroadcast(new Intent(a.getPackageName()+".FILES_CHANGED").setPackage(a.getPackageName()));new AlertDialog.Builder(a).setTitle("元数据保存结果").setMessage(result.message()).setPositiveButton("查看完整保存状态",(d,n)->a.startActivity(new Intent(a,MetadataStatusActivity.class))).setNegativeButton("关闭",null).show();});}
    static LinearLayout bar(Activity a,Runnable refresh){LinearLayout box=new LinearLayout(a);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(Ui.dp(a,12),Ui.dp(a,6),Ui.dp(a,12),Ui.dp(a,6));LinearLayout actions=new LinearLayout(a);Button save=Ui.button(a,"保存全部未保存改动"),status=Ui.button(a,"查看失败原因");save.setTextColor(a.getColor(R.color.accent));actions.addView(save,new LinearLayout.LayoutParams(0,Ui.dp(a,48),1));actions.addView(status,new LinearLayout.LayoutParams(-2,Ui.dp(a,48)));save.setOnClickListener(v->show(a,refresh));status.setOnClickListener(v->a.startActivity(new Intent(a,MetadataStatusActivity.class)));box.addView(actions);box.addView(Ui.muted(a,"处理图库全部未保存改动；外部冲突保留，单独核对。"));return box;}
}
