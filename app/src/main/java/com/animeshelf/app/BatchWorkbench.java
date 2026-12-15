package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.widget.CheckBox;
import android.widget.ScrollView;
import java.util.ArrayList;
import java.util.List;

/** A single review invocation. No dialog or batch preference is written to the file journal. */
public final class BatchWorkbench {
    private final Activity a;
    private final SearchStyle ui;
    private final Runnable refresh;
    private final long source;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable showProgress=this::progressDialog;
    private AlertDialog dialog;
    private volatile QuickStack work;
    private volatile boolean stopped;
    private boolean busy,closed,asking;
    private String message;
    private record Pending(String id,String label){}
    private List<Pending> pending=List.of();

    public BatchWorkbench(Activity activity,long source,Runnable refresh){
        a=activity;this.source=source;this.refresh=refresh;ui=new SearchStyle(a);
    }

    private boolean alive(){return !closed&&!a.isDestroyed()&&!a.isFinishing();}
    public boolean busy(){return busy;}

    /** An empty selection can never mean all. Only the explicit filter action passes two nulls. */
    public void start(LibraryQuery scope,String run,Long leader,List<Long> selected){
        if(busy||!alive()||selected!=null&&selected.isEmpty())return;
        ActionSnackbar.dismiss(a);
        if(leader==null&&selected==null){
            dialog=new AlertDialog.Builder(a).setTitle("堆叠当前筛选结果")
                    .setMessage("按相似组整理全部命中图片。同目录直接堆叠，遇到完全同图或需要移动文件时再确认。")
                    .setNegativeButton("取消",null).setPositiveButton("批量堆叠",(d,i)->begin(scope,run,null,null)).show();
            ui.dialog(dialog);
        }else begin(scope,run,leader,selected==null?null:List.copyOf(selected));
    }

    private void begin(LibraryQuery scope,String run,Long leader,List<Long> picks){
        if(busy||!alive())return;
        busy=true;stopped=false;
        waiting();
        BatchRunner.lane.execute(()->{
            try{
                work=new QuickStack(new BatchStore(a),scope,run,leader,picks,this::progress);
                step(null);
            }catch(Exception e){complete(SidecarManager.message(e));}
        });
    }

    private void step(QuickStack.Answer answer){
        QuickStack q=work;
        try{
            if(stopped)q.stop=true;
            QuickStack.Prompt prompt=q.stop?null:q.advance(answer);
            if(prompt!=null){
                main.post(()->{
                    asking=true;
                    if(stopped||!alive()){stop();return;}
                    dismiss();
                    dialog=ask(prompt);
                });
                return;
            }
        }catch(Exception e){q.error=SidecarManager.message(e);}
        try{q.finish(source);}catch(Exception e){q.error=SidecarManager.message(e);}
        complete(q.summary());
    }

    private void waiting(){
        asking=false;
        dismiss();
        message="正在核对选中图片…";
        main.postDelayed(showProgress,300);
    }

    private void respond(boolean yes,boolean remember){
        if(!asking)return;
        waiting();
        BatchRunner.lane.execute(()->step(new QuickStack.Answer(yes,remember)));
    }

    AlertDialog ask(QuickStack.Prompt p){
        boolean copies=p.kind()==QuickStack.Kind.COPIES;
        var column=TagUi.column(a);
        column.setPadding(ui.side,ui.dp(10),ui.side,ui.dp(6));
        String info=copies?"本组有 "+p.sets()+" 套完全相同的图片，共 "+p.count()+" 张副本。"
                :"将 "+p.count()+" 张图片移入本组最早修改图片所在的目录";
        column.addView(ui.text(info,15,ui.ink,false));
        if(!copies){
            var path=ui.text(p.directory(),14,ui.accent,true);
            path.setTextIsSelectable(true);
            path.setPadding(0,ui.dp(8),0,0);
            column.addView(path);
        }
        var hint=ui.text(copies?"每套保留修改时间最早的一份，合并标注后将其余副本移入回收站。其他版本仍会堆叠。"
                :"图片或 XMP 重名时自动编号，封面按原规则选择。",13,ui.muted,false);
        hint.setPadding(0,ui.dp(8),0,ui.dp(6));column.addView(hint);
        CheckBox remember=new CheckBox(a);
        if(p.remember()){
            remember.setText(copies?"本批后续完全同图使用相同选择":"本批后续跨目录组使用相同规则");
            remember.setTextSize(14);remember.setTextColor(ui.ink);
            remember.setButtonTintList(android.content.res.ColorStateList.valueOf(ui.accent));
            remember.setMinHeight(ui.dp(48));
            column.addView(remember);
        }
        ScrollView scroll=new ScrollView(a);scroll.addView(column);
        var result=new AlertDialog.Builder(a)
                .setTitle(copies?"发现完全相同的图片":"跨目录堆叠").setView(scroll)
                .setNegativeButton(copies?"仅堆叠":"跳过本组",(d,i)->respond(false,remember.isChecked()))
                .setPositiveButton(copies?"合并并回收":"移动并堆叠",(d,i)->respond(true,remember.isChecked()))
                .setOnCancelListener(d->stop()).show();
        ui.dialog(result);
        return result;
    }

    private volatile String latest;
    private final Runnable updateProgress=()->{
        if(!busy||asking||stopped)return;
        message=latest;
        if(dialog!=null)dialog.setMessage(message);
    };
    private void progress(String value){
        latest=value;
        if(!main.hasCallbacks(updateProgress))main.postDelayed(updateProgress,100);
    }

    private void progressDialog(){
        if(!busy||asking||!alive())return;
        dialog=new AlertDialog.Builder(a).setTitle("按组堆叠").setMessage(message)
                .setNegativeButton("停止",(d,i)->stop()).setOnCancelListener(d->stop()).show();
        ui.dialog(dialog);
    }

    private void stop(){
        stopped=true;
        if(work!=null)work.stop=true;
        if(asking){
            asking=false;
            BatchRunner.lane.execute(()->step(null));
        }
    }

    private void dismiss(){
        main.removeCallbacks(showProgress);
        main.removeCallbacks(updateProgress);
        if(dialog!=null){dialog.dismiss();dialog=null;}
    }

    private void complete(String text){
        main.post(()->{
            dismiss();
            QuickStack q=work;
            busy=false;work=null;
            if(!alive())return;
            checkRecovery();
            if(q==null||q.stacked+q.trashed+q.moved>0||q.error!=null)refresh.run();
            if(q!=null&&q.undo!=null){
                var undo=q.undo;
                ActionSnackbar.show(a,text,"撤销",3000,()->TaskUi.worker.execute(()->{
                    try{
                        new SimilarReview(a).undoStack(undo.stack(),undo.members(),source);
                        main.post(()->{if(alive())refresh.run();});
                    }catch(Exception e){main.post(()->{if(alive())Ui.toast(a,SidecarManager.message(e));});}
                }));
            }else Ui.toast(a,text);
        });
    }

    public void close(){
        closed=true;
        stop();
        dismiss();
    }

    // Only confirmed groups can be resumed. Untouched NEW rows and legacy drafts are not executable.
    public void checkRecovery(){
        BatchRunner.lane.execute(()->{
            var list=new ArrayList<Pending>();
            var s=new BatchStore(a);
            try(Cursor c=s.sql.rawQuery("SELECT b.id,b.created,COUNT(*),SUM(g.trash),SUM(g.moves) FROM review_batch b "
                    +"JOIN review_group g ON b.id=g.batch WHERE b.epoch=? AND b.state IN ('RUNNING','PARTIAL','PAUSED') "
                    +"AND g.state IN ('READY','CLAIMED','FAILED','QUEUED','RUNNING') GROUP BY b.id ORDER BY b.created DESC",
                    new String[]{""+s.epoch})){
                while(c.moveToNext())list.add(new Pending(c.getString(0),
                        android.text.format.DateFormat.format("MM-dd HH:mm",c.getLong(1))+" · "+c.getInt(2)
                                +" 组 · 原计划回收 "+c.getInt(3)+" 张，移动 "+c.getInt(4)+" 张"));
            }
            main.post(()->{if(alive())pending=list;});
        });
    }

    public boolean canRecover(){return !busy&&!pending.isEmpty();}
    public void recover(){
        if(!canRecover())return;
        var records=pending;
        dialog=new AlertDialog.Builder(a).setTitle("继续未完成的文件任务")
                .setItems(records.stream().map(Pending::label).toArray(String[]::new),(d,i)->confirm(records.get(i)))
                .setNegativeButton("取消",null).show();
    }

    private void confirm(Pending record){
        dialog=new AlertDialog.Builder(a).setTitle("继续已确认的操作？")
                .setMessage(record.label()+"\n仅继续之前已确认的文件任务，旧版任务可能包含手动确认的不同画质副本。")
                .setNegativeButton("取消",null).setPositiveButton("继续",(d,i)->{
                    if(busy)return;
                    busy=true;
                    BatchRunner.lane.execute(()->{
                        try{
                            BatchStore s=new BatchStore(a);
                            var runner=new BatchRunner(s,record.id(),v->{});
                            runner.execute(s.get(record.id()));
                            complete("DONE".equals(s.get(record.id()).state())?"文件任务已完成":"部分任务未完成，请核对文件");
                        }catch(Exception e){complete(SidecarManager.message(e));}
                    });
                }).show();
        ui.dialog(dialog);
    }
}
