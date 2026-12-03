package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class MetadataStatusActivity extends BaseGalleryActivity {
    static final int PAGE_SIZE=100;
    static final long POLL_INTERVAL_MS=900L;

    ScrollView scroll;
    LinearLayout body,rowsContainer,pagerBar;
    TextView emptyNote,pageLabel;
    Button previousBtn,nextBtn;
    int page,progressGeneration,rowsGeneration;
    boolean loadingProgress,loadingRows,visible,rowsLoaded;
    Button recovery,batchConflicts;TextView summary,runNote;ImageButton more;MetadataWriteBatch.Run run;long pending,conflicts;
    String progressKey="";
    final List<RowSlot> rowSlots=new ArrayList<>();
    int progressQueries,rowQueries,rowViewsCreated,rowViewsUpdated;
    final Handler handler=new Handler(Looper.getMainLooper());
    final Runnable poll=()->loadProgress(false);

    static final class ProgressData {long total,conflicts;MetadataWriteBatch.Run run;}
    static final class RowSlot {
        long id;String name,status,error;
        final LinearLayout itemView;
        final TextView titleView,detailView;
        final View dividerView;
        RowSlot(LinearLayout itemView,TextView titleView,TextView detailView,View dividerView){
            this.itemView=itemView;this.titleView=titleView;this.detailView=detailView;this.dividerView=dividerView;
        }
        boolean matches(MetadataSave.Row row){
            return id==row.id
                    &&Objects.equals(name,row.name)
                    &&Objects.equals(status,row.status)
                    &&Objects.equals(error,row.error);
        }
    }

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

        scroll=new ScrollView(this);
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(0,0,0,Ui.dp(this,16));
        emptyNote=SettingsUi.note(this,"");
        emptyNote.setVisibility(View.GONE);
        body.addView(emptyNote);
        rowsContainer=new LinearLayout(this);rowsContainer.setOrientation(LinearLayout.VERTICAL);
        body.addView(rowsContainer);
        pagerBar=new LinearLayout(this);pagerBar.setGravity(Gravity.CENTER_VERTICAL);pagerBar.setVisibility(View.GONE);
        previousBtn=Ui.button(this,"上一页");nextBtn=Ui.button(this,"下一页");
        pageLabel=Ui.muted(this,"第 1 页");pageLabel.setGravity(Gravity.CENTER);
        pagerBar.addView(previousBtn,new LinearLayout.LayoutParams(0,Ui.dp(this,48),1));
        pagerBar.addView(pageLabel,new LinearLayout.LayoutParams(0,-2,1));
        pagerBar.addView(nextBtn,new LinearLayout.LayoutParams(0,Ui.dp(this,48),1));
        previousBtn.setOnClickListener(v->{page--;rowsLoaded=false;loadRows(true);});
        nextBtn.setOnClickListener(v->{page++;rowsLoaded=false;loadRows(true);});
        scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);SettingsUi.chrome(this,root);
    }
    void confirmSave(){if(!loadingProgress)MetadataSave.confirm(this,run);}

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
        menu.getMenu().add(0,0,0,"保存全部未保存改动").setEnabled(!loadingProgress&&!running&&!active);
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
    @Override protected void onPause(){visible=false;progressGeneration++;rowsGeneration++;loadingProgress=false;loadingRows=false;handler.removeCallbacks(poll);super.onPause();}
    @Override protected void onFilesChanged(){progressGeneration++;rowsGeneration++;loadingProgress=false;loadingRows=false;rowsLoaded=false;page=0;reload();}
    @Override protected void onSaveInstanceState(Bundle out){out.putInt("page",page);super.onSaveInstanceState(out);}

    void reload(){
        loadProgress(true);
    }

    /**
     * Lightweight progress &amp; count refresh: queries only the latest batch record and aggregate
     * pending/conflict counts. Detail rows are refreshed separately only when forced or when
     * counts/batch progress actually changed, and periodic polling stops immediately once paused.
     */
    void loadProgress(boolean forceRows){
        if(body==null||!visible||loadingProgress)return;
        loadingProgress=true;
        int token=++progressGeneration;
        handler.removeCallbacks(poll);
        TaskUi.worker.execute(()->{try{
            ProgressData data=new ProgressData();
            data.run=new MetadataWriteBatch(this).latest();
            try(Cursor q=AppDatabase.get(this).getReadableDatabase().rawQuery("SELECT COUNT(*),COALESCE(SUM(j.status='CONFLICT'),0)"+MetadataSave.PENDING_FROM,null)){
                q.moveToFirst();data.total=q.getLong(0);data.conflicts=q.getLong(1);
            }
            runOnUiThread(()->{
                if(!visible||token!=progressGeneration||isFinishing()||isDestroyed())return;
                loadingProgress=false;
                progressQueries++;
                pending=data.total;conflicts=data.conflicts;run=data.run;
                renderRun();
                String nextKey=progressSignature(data);
                boolean changed=!nextKey.equals(progressKey);
                progressKey=nextKey;
                if(forceRows||!rowsLoaded||changed)loadRows(forceRows);
                if(MetadataWriteService.running)handler.postDelayed(poll,POLL_INTERVAL_MS);
            });
        }catch(Exception error){runOnUiThread(()->{
            if(!visible||token!=progressGeneration)return;
            loadingProgress=false;
            summary.setText("暂时无法读取保存状态");
            runNote.setText(SidecarManager.message(error));
            runNote.setVisibility(View.VISIBLE);
        });}});
    }

    private static String progressSignature(ProgressData data){
        MetadataWriteBatch.Run r=data.run;
        return data.total+"|"+data.conflicts+"|"+(r==null?"none":r.id+":"+r.status+":"+r.processed+":"+r.saved+":"+r.failed);
    }

    void loadRows(boolean force){
        if(body==null||!visible)return;
        if(loadingRows&&!force)return;
        loadingRows=true;
        int token=++rowsGeneration,requestedPage=page;
        TaskUi.worker.execute(()->{try{
            List<MetadataSave.Row> rows=MetadataSave.rows(this,requestedPage*PAGE_SIZE,PAGE_SIZE+1);
            runOnUiThread(()->{
                if(!visible||token!=rowsGeneration||isFinishing()||isDestroyed())return;
                loadingRows=false;
                rowsLoaded=true;
                rowQueries++;
                renderRows(rows);
            });
        }catch(Exception error){runOnUiThread(()->{
            if(!visible||token!=rowsGeneration)return;
            loadingRows=false;
        });}});
    }

    static String stateLabel(String status){
        return "CONFLICT".equals(status)?"需要核对"
                :"FAILED".equals(status)?"保存失败"
                :"WAITING_FILE".equals(status)?"等待文件任务"
                :"等待保存";
    }

    void renderRows(List<MetadataSave.Row> rows){
        int visibleCount=Math.min(PAGE_SIZE,rows.size());
        boolean hasNext=rows.size()>PAGE_SIZE;
        if(visibleCount==0){
            emptyNote.setText(page==0?"图库中的新改动会显示在这里。":"本页已处理完，可返回上一页。");
            emptyNote.setVisibility(View.VISIBLE);
        }else{
            emptyNote.setVisibility(View.GONE);
        }

        // Update existing slots in-place when rows change; avoid body.removeAllViews() so scroll
        // position stays stable while inspecting conflicts during large batches.
        for(int i=0;i<visibleCount;i++){
            MetadataSave.Row row=rows.get(i);
            RowSlot slot;
            if(i<rowSlots.size()){
                slot=rowSlots.get(i);
                if(slot.matches(row))continue;
                bindSlot(slot,row);
                rowViewsUpdated++;
            }else{
                slot=createSlot(row);
                rowSlots.add(slot);
                rowsContainer.addView(slot.itemView);
                rowsContainer.addView(slot.dividerView);
                rowViewsCreated++;
            }
        }
        while(rowSlots.size()>visibleCount){
            RowSlot removed=rowSlots.remove(rowSlots.size()-1);
            rowsContainer.removeView(removed.dividerView);
            rowsContainer.removeView(removed.itemView);
        }

        boolean showPager=page>0||hasNext;
        if(showPager){
            if(pagerBar.getParent()==null)body.addView(pagerBar);
            pagerBar.setVisibility(View.VISIBLE);
            previousBtn.setEnabled(page>0);
            nextBtn.setEnabled(hasNext);
            pageLabel.setText("第 "+(page+1)+" 页");
        }else if(pagerBar.getParent()==body){
            body.removeView(pagerBar);
        }
    }

    private RowSlot createSlot(MetadataSave.Row row){
        String state=stateLabel(row.status);
        String hint=state+" · "+row.error;
        LinearLayout item=SettingsUi.row(this,row.name,hint,()->openRowDialog(row.id,row.name,row.status,row.error));
        TextView titleView=(TextView)item.getChildAt(0);
        TextView detailView=(TextView)item.getChildAt(1);
        View divider=new View(this);
        divider.setBackgroundColor(getColor(R.color.line));
        divider.setLayoutParams(new LinearLayout.LayoutParams(-1,Ui.dp(this,1)));
        RowSlot slot=new RowSlot(item,titleView,detailView,divider);
        slot.id=row.id;slot.name=row.name;slot.status=row.status;slot.error=row.error;
        return slot;
    }

    private void bindSlot(RowSlot slot,MetadataSave.Row row){
        String state=stateLabel(row.status);
        String hint=state+" · "+row.error;
        slot.id=row.id;slot.name=row.name;slot.status=row.status;slot.error=row.error;
        slot.titleView.setText(row.name);
        slot.detailView.setText(hint);
        slot.itemView.setContentDescription(row.name+"，"+hint);
        slot.itemView.setOnClickListener(v->openRowDialog(row.id,row.name,row.status,row.error));
    }

    private void openRowDialog(long id,String name,String status,String error){
        String state=stateLabel(status);
        new AlertDialog.Builder(this).setTitle(name).setMessage(state+"\n\n"+error)
                .setPositiveButton("比较并处理",(d,n)->MetadataConflict.show(this,id,name,this::reload))
                .setNegativeButton("关闭",null).show();
    }
}
