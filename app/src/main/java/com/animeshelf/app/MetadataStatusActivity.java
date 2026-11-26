package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class MetadataStatusActivity extends BaseGalleryActivity {
    LinearLayout body;int page,generation;boolean loading,visible;
    Button recovery,batchConflicts;TextView summary,runNote;ImageButton more;MetadataWriteBatch.Run run;long pending,conflicts;
    String displayed="";final Handler handler=new Handler(Looper.getMainLooper());
    final Runnable poll=()->load(false);
    static final class Page {List<MetadataSave.Row> rows;long total,conflicts;MetadataWriteBatch.Run run;}
    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);page=saved==null?0:saved.getInt("page");
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,"元数据任务");more=ToolbarIcons.button(this,"metadataUpdate","保存全部元数据",this::confirmSave);more.setImageDrawable(new ToolbarIcons.Icon("metadataUpdate",android.graphics.Color.WHITE));bar.addView(more);root.addView(bar);
        LinearLayout heading=new LinearLayout(this);heading.setOrientation(LinearLayout.VERTICAL);heading.setPadding(Ui.dp(this,20),Ui.dp(this,20),Ui.dp(this,20),Ui.dp(this,16));
        summary=Ui.title(this,"正在读取保存状态…",16);summary.setTypeface(summary.getTypeface(),android.graphics.Typeface.NORMAL);heading.addView(summary);
        runNote=Ui.muted(this,"");runNote.setTextSize(13);runNote.setPadding(0,Ui.dp(this,6),0,0);heading.addView(runNote);
        TextView hint=Ui.muted(this,"点右上角保存全部未保存元数据，点图片名称可逐项核对冲突。");hint.setTextSize(13);hint.setPadding(0,Ui.dp(this,8),0,0);hint.setLineSpacing(Ui.dp(this,2),1);heading.addView(hint);
        batchConflicts=Ui.button(this,"批量处理冲突");
        batchConflicts.setVisibility(View.GONE);
        batchConflicts.setOnClickListener(v->conflictMenu());
        heading.addView(batchConflicts);
        recovery=Ui.button(this,"任务操作");recovery.setOnClickListener(v->menu());heading.addView(recovery);root.addView(heading);SettingsUi.divider(root);
        ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(0,0,0,Ui.dp(this,16));scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);SettingsUi.chrome(this,root);
    }
    void confirmSave(){if(!loading)MetadataSave.confirm(this,run);}

    private void conflictMenu(){
        ToolbarChoices.choose(this,batchConflicts,new String[]{"全部采用图库数据","全部采用外部 XMP"},-1,index->{
            boolean external=index==1;
            String title=external?"全部采用外部 XMP":"全部采用图库数据";
            String details=external?"使用外部 XMP 中提供的字段。已删除的 XMP 会清除对应图库标注。"
                    :"把图库标注写入 XMP。共享一个 XMP 且标注互不相同的项目会保留，供逐项处理。";
            Ui.confirm(this,title,"处理整个图库目前标为冲突的 "+conflicts+" 项。 "+details,()->
                    TaskUi.load(this,"准备冲突处理",()->new MetadataWriteBatch(this).createConflicts(external),batch->{
                        MetadataWriteService.start(this,batch.id);reload();
                    }));
        });
    }

    PopupMenu menu(){
        PopupMenu menu=new PopupMenu(this,more);boolean active=run!=null&&run.active(),running=MetadataWriteService.running;
        menu.getMenu().add(0,0,0,"保存全部未保存改动").setEnabled(!loading&&!running&&!active);
        if(active){if(running)menu.getMenu().add(0,2,1,"安全暂停");else{menu.getMenu().add(0,1,1,"继续保存");menu.getMenu().add(0,3,2,"结束当前批次");}}
        menu.setOnMenuItemClickListener(item->{switch(item.getItemId()){
            case 0:MetadataSave.show(this,this::reload);break;
            case 1:if(run!=null){MetadataWriteService.start(this,run.id);reload();}break;
            case 2:MetadataWriteService.pause(this);reload();break;
            case 3:if(run!=null){long id=run.id;Ui.confirm(this,"结束当前批次","已处理的结果保留，其他项目可稍后重新处理。",()->TaskUi.load(this,"结束当前批次",()->{synchronized(SidecarManager.LOCK){new MetadataWriteBatch(this).finish(id,"CANCELLED",null);}return true;},ignored->reload()));}break;
        }return true;});menu.show();return menu;
    }
    void renderRun(){
        recovery.setVisibility(run!=null&&run.active()?View.VISIBLE:View.GONE);summary.setText(pending==0?"没有待保存的改动":"待保存 "+pending+" 张");
        batchConflicts.setVisibility(conflicts>0?View.VISIBLE:View.GONE);
        batchConflicts.setEnabled(!MetadataWriteService.running&&(run==null||!run.active()));
        batchConflicts.setText("批量处理冲突 · "+conflicts);
        String text="";if(run!=null){
            String action=run.conflictsOnly()?"冲突处理":"保存";
            if(run.active())text=(MetadataWriteService.running?"正在"+action:action+"已暂停或中断")+" · "+run.processed+" / "+run.total+(run.failed==0?"":" · "+run.failed+" 张未完成")+(run.external()?" · 采用外部 XMP":run.force?" · 采用图库数据":"");
            else if("COMPLETED".equals(run.status))text="上次"+action+" · "+run.saved+" 张成功"+(run.failed==0?"":"，"+run.failed+" 张未完成")+" · "+Ui.operationTime(run.updated);
            else if("INVALIDATED".equals(run.status))text="图库已还原，请重新开始保存";
            else text="上次批次已结束，未保存的改动仍保留";
            if(run.error!=null&&!run.error.isEmpty())text+="\n"+run.error;
        }runNote.setText(text);runNote.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);
    }
    @Override protected void onResume(){super.onResume();visible=true;reload();}
    @Override protected void onPause(){visible=false;generation++;loading=false;handler.removeCallbacks(poll);super.onPause();}
    @Override protected void onFilesChanged(){generation++;loading=false;page=0;reload();}
    @Override protected void onSaveInstanceState(Bundle out){out.putInt("page",page);super.onSaveInstanceState(out);}
    void reload(){load(true);}
    void load(boolean force){
        if(body==null||!visible||loading)return;loading=true;int token=++generation,requestedPage=page;handler.removeCallbacks(poll);
        TaskUi.worker.execute(()->{try{
            Page data=new Page();data.rows=MetadataSave.rows(this,requestedPage*100,101);data.run=new MetadataWriteBatch(this).latest();
            try(Cursor q=AppDatabase.get(this).getReadableDatabase().rawQuery("SELECT COUNT(*),COALESCE(SUM(j.status='CONFLICT'),0) FROM sidecar_jobs j JOIN media m ON m.id=j.media_id WHERE m.deleted=0 AND j.status<>'SAVED'",null)){q.moveToFirst();data.total=q.getLong(0);data.conflicts=q.getLong(1);}
            runOnUiThread(()->{if(!visible||token!=generation||isFinishing()||isDestroyed())return;loading=false;pending=data.total;conflicts=data.conflicts;run=data.run;renderRun();
                StringBuilder signature=new StringBuilder(requestedPage+"|"+data.total);for(MetadataSave.Row row:data.rows)signature.append('|').append(row.id).append(':').append(row.name).append(':').append(row.status).append(':').append(row.error);
                if(force||!displayed.equals(signature.toString())){displayed=signature.toString();renderRows(data.rows);}
                if(MetadataWriteService.running||run!=null&&run.active())handler.postDelayed(poll,900);
            });
        }catch(Exception error){runOnUiThread(()->{if(!visible||token!=generation)return;loading=false;summary.setText("暂时无法读取保存状态");runNote.setText(SidecarManager.message(error));runNote.setVisibility(View.VISIBLE);});}});
    }
    void renderRows(List<MetadataSave.Row> rows){
        body.removeAllViews();if(rows.isEmpty())body.addView(SettingsUi.note(this,page==0?"图库中的新改动会显示在这里。":"本页已处理完，可返回上一页。"));
        for(MetadataSave.Row row:rows.subList(0,Math.min(100,rows.size()))){String state="CONFLICT".equals(row.status)?"需要核对":"FAILED".equals(row.status)?"保存失败":"WAITING_FILE".equals(row.status)?"等待文件任务":"等待保存";
            LinearLayout item=SettingsUi.row(this,row.name,state+" · "+row.error,()->new AlertDialog.Builder(this).setTitle(row.name).setMessage(state+"\n\n"+row.error).setPositiveButton("比较并处理",(d,n)->MetadataConflict.show(this,row.id,row.name,this::reload)).setNegativeButton("关闭",null).show());body.addView(item);SettingsUi.divider(body);
        }
        if(page>0||rows.size()>100){LinearLayout nav=new LinearLayout(this);nav.setGravity(Gravity.CENTER_VERTICAL);Button previous=Ui.button(this,"上一页"),next=Ui.button(this,"下一页");TextView current=Ui.muted(this,"第 "+(page+1)+" 页");current.setGravity(Gravity.CENTER);previous.setEnabled(page>0);next.setEnabled(rows.size()>100);nav.addView(previous,new LinearLayout.LayoutParams(0,Ui.dp(this,48),1));nav.addView(current,new LinearLayout.LayoutParams(0,-2,1));nav.addView(next,new LinearLayout.LayoutParams(0,Ui.dp(this,48),1));body.addView(nav);previous.setOnClickListener(v->{page--;reload();});next.setOnClickListener(v->{page++;reload();});}
    }
}
