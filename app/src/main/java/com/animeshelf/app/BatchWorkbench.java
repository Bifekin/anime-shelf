package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.util.ArrayList;
import java.util.List;

/** A single review invocation. No dialog or batch preference is written to the file journal. */
public final class BatchWorkbench {
    private final android.content.Context app;
    // Only attached while the page is visible. Rotation retains the work, never its window.
    private Activity a;
    private SearchStyle ui;
    private Runnable refresh;
    private final long source;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable showProgress=this::progressDialog;
    private AlertDialog dialog;
    private volatile QuickStack work;
    private volatile boolean stopped;
    private boolean busy,closed,bulk,rememberChecked,ownsScreenFlag;
    private QuickStack.Prompt question;
    private record Confirmation(boolean selectionOnly,QuickStack batch){}
    private boolean mergeChecked;
    private Confirmation confirmation;
    private BatchProgressView panel;
    private record Result(String message,QuickStack.Undo undo,boolean changed){}
    private Result result;
    private record Pending(BatchStore.Batch decision,String label){}
    private List<Pending> pending=List.of();
    private volatile int recoveryGeneration;
    private boolean recoveryQueued;

    public BatchWorkbench(Activity activity,long source,Runnable refresh){
        app=activity.getApplicationContext();
        this.source=source;
        attach(activity,refresh);
    }

    public long source(){return source;}
    private boolean alive(){return !closed&&a!=null&&!a.isDestroyed()&&!a.isFinishing();}
    public boolean busy(){return busy;}

    public void attach(Activity owner,Runnable callback){
        if(closed||a==owner)return;
        a=owner;
        ui=new SearchStyle(a);
        refresh=callback;
        if(result!=null)showResult();
        else if(confirmation!=null)confirmAll();
        else if(busy&&(bulk||question!=null||work!=null)){
            keepScreen(bulk&&!stopped);
            if(question!=null)dialog=ask(question);
            else progressDialog();
        }
    }

    public void detach(boolean changingConfigurations){
        recoveryGeneration++;
        recoveryQueued=false;
        if(!changingConfigurations)stopForeground();
        keepScreen(false);
        dismiss();
        a=null;
        ui=null;
        refresh=null;
    }

    private void keepScreen(boolean on){
        if(a==null)return;
        int flag=android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        var window=a.getWindow();
        if(on&&(window.getAttributes().flags&flag)==0){
            window.addFlags(flag);
            ownsScreenFlag=true;
        }else if(!on&&ownsScreenFlag){
            window.clearFlags(flag);
            ownsScreenFlag=false;
        }
    }

    /** An empty selection can never mean all. Only the explicit filter action passes two nulls. */
    public void start(LibraryQuery scope,String run,Long leader,List<Long> selected){
        if(busy||confirmation!=null||!alive()||selected!=null&&selected.isEmpty())return;
        ActionSnackbar.dismiss(a);
        begin(scope,run,leader,selected==null?null:List.copyOf(selected));
    }

    private void confirmAll(){
        var expected=confirmation;
        var batch=expected.batch();
        keepScreen(true);
        var column=TagUi.column(a);
        column.setPadding(ui.side,ui.dp(10),ui.side,ui.dp(6));
        column.addView(ui.text(batch.total+" 组 · "+batch.members+" 张",15,ui.ink,true));
        if(batch.singletons>0)column.addView(ui.text("其中 "+batch.singletons+" 组只命中一张，将跳过。",13,ui.muted,false));
        var merge=new CheckBox(a);
        merge.setText("合并完全同图");
        ActionStyle.toggle(merge);
        merge.setChecked(mergeChecked);
        column.addView(merge,new LinearLayout.LayoutParams(-1,-2));
        var hint=ui.text("",13,ui.muted,false);
        hint.setPadding(0,ui.dp(4),0,ui.dp(6));
        column.addView(hint);
        var scroll=new ScrollView(a);
        scroll.addView(column);
        dialog=new GalleryDialogBuilder(a).setTitle(expected.selectionOnly()?"堆叠所选图片":"堆叠当前筛选结果")
                .setView(scroll)
                .setOnCancelListener(d->{if(d==dialog)stop();})
                .setNegativeButton("取消",(d,i)->{if(d==dialog)stop();})
                .setPositiveButton("快速堆叠",(d,i)->{
                    if(d!=dialog||expected!=confirmation||stopped||!alive())return;
                    confirmation=null;
                    boolean checkCopies=merge.isChecked();
                    waiting();
                    BatchRunner.lane.execute(()->{
                        batch.chooseBatchMode(checkCopies);
                        step(null);
                    });
                }).show();
        var proceed=dialog.getButton(-1);
        Runnable update=()->{
            hint.setText((mergeChecked?"发现字节相同的副本时，合并标注并回收前另行确认。":"保留所有原图，跳过同图检查。")
                    +"跨目录移动单独确认。");
            proceed.setText(mergeChecked?"查重并堆叠":"快速堆叠");
        };
        merge.setOnCheckedChangeListener((v,checked)->{
            if(confirmation!=expected)return;
            mergeChecked=checked;
            update.run();
        });
        update.run();
        ui.dialog(dialog);
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void begin(LibraryQuery scope,String run,Long leader,List<Long> picks){
        if(busy||!alive())return;
        busy=true;stopped=false;bulk=leader==null;
        latest=null;
        if(bulk)keepScreen(true);
        waiting();
        BatchRunner.lane.execute(()->{
            try{
                work=new QuickStack(new BatchStore(app),scope,run,leader,picks,this::progress);
                if(leader==null&&(picks==null||work.total>1)){
                    main.post(()->{
                        confirmation=new Confirmation(picks!=null,work);
                        mergeChecked=false;
                        if(stopped||closed){stop();return;}
                        dismiss();
                        if(alive())confirmAll();
                    });
                }else step(null);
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
                    question=prompt;
                    rememberChecked=false;
                    if(stopped||closed){stop();return;}
                    dismiss();
                    if(alive())dialog=ask(prompt);
                });
                return;
            }
        }catch(Exception e){q.error=SidecarManager.message(e);}
        try{q.finish(source);}catch(Exception e){q.error=SidecarManager.message(e);}
        complete(q.summary());
    }

    private void waiting(){
        question=null;
        rememberChecked=false;
        dismiss();
        main.postDelayed(showProgress,300);
    }

    private void respond(boolean yes,boolean remember){
        if(question==null||!alive()||stopped)return;
        waiting();
        BatchRunner.lane.execute(()->step(new QuickStack.Answer(yes,remember)));
    }

    AlertDialog ask(QuickStack.Prompt p){
        boolean copies=p.kind()==QuickStack.Kind.COPIES;
        var column=TagUi.column(a);
        column.setPadding(ui.side,ui.dp(10),ui.side,ui.dp(6));
        String info=copies?"本组有 "+p.sets()+" 套完全相同的图片，共 "+p.count()+" 张副本。"
                :"将 "+p.count()+" 张图片移到"+(p.append()?"已有堆叠的封面目录":"最早修改的图片所在目录");
        column.addView(ui.text(info,15,ui.ink,false));
        if(!copies){
            var path=ui.text(p.directory(),14,ui.accent,true);
            path.setTextIsSelectable(true);
            path.setPadding(0,ui.dp(8),0,0);
            column.addView(path);
        }
        String copyHint=p.append()||p.remember()
                ?"补入时优先保留已有堆叠内的图片。其他同图组保留修改时间最早的一份。合并标注后回收其余副本。"
                :"每套保留修改时间最早的一份，合并标注后将其余副本移入回收站。其他版本仍会堆叠。";
        String moveHint=p.append()||p.remember()
                ?"补入时只移动新图到原封面目录。新建时以最早修改的图片为准。图片或 XMP 重名自动编号。"
                :"图片或 XMP 重名时自动编号，封面按原规则选择。";
        var hint=ui.text(copies?copyHint:moveHint,13,ui.muted,false);
        hint.setPadding(0,ui.dp(8),0,ui.dp(6));column.addView(hint);
        CheckBox remember=new CheckBox(a);
        if(p.remember()){
            remember.setText(copies?"本批后续同图沿用本次选择":"本批后续跨目录组也执行移动");
            ActionStyle.toggle(remember);
            remember.setChecked(rememberChecked);
            remember.setOnCheckedChangeListener((button,checked)->rememberChecked=checked);
            column.addView(remember,new LinearLayout.LayoutParams(-1,-2));
        }
        ScrollView scroll=new ScrollView(a);scroll.addView(column);
        var result=new GalleryDialogBuilder(a,copies)
                .setTitle(copies?"发现完全相同的图片":"跨目录堆叠").setView(scroll)
                .setNegativeButton(copies?"仅堆叠":"跳过本组",(d,i)->{if(d==dialog)respond(false,remember.isChecked());})
                .setPositiveButton(copies?"合并并回收":p.append()?"移动并补入":"移动并堆叠",(d,i)->{if(d==dialog)respond(true,remember.isChecked());})
                .setOnCancelListener(d->stop()).show();
        ui.dialog(result);
        if(bulk)result.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        return result;
    }

    private volatile QuickStack.Progress latest;
    private final Runnable updateProgress=()->{
        if(!busy||question!=null||confirmation!=null||!alive())return;
        if(panel!=null)panel.render(latest,stopped);
        else if(dialog!=null&&!stopped)dialog.setMessage(singleMessage());
    };

    private String singleMessage(){
        var p=latest;
        return p==null||p.detail().isEmpty()?"正在核对选中图片…":p.detail();
    }

    private void progress(QuickStack.Progress value){
        latest=value;
        if(!main.hasCallbacks(updateProgress))main.postDelayed(updateProgress,100);
    }

    private void progressDialog(){
        if(!busy||question!=null||confirmation!=null||!alive()||dialog!=null)return;
        var builder=new GalleryDialogBuilder(a).setTitle(bulk?"批量堆叠":"按组堆叠");
        if(bulk){
            panel=new BatchProgressView(ui);
            panel.render(latest,stopped);
            var scroll=new ScrollView(a);
            scroll.addView(panel.root);
            builder.setView(scroll);
        }else builder.setMessage(singleMessage());
        dialog=builder.setNegativeButton("停止",null).setOnCancelListener(d->stop()).show();
        dialog.setCanceledOnTouchOutside(false);
        ui.dialog(dialog);
        var button=dialog.getButton(-2);
        button.setEnabled(!stopped);
        button.setOnClickListener(v->stop());
        if(bulk&&!stopped)dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    public boolean stopForeground(){
        if(!busy||!bulk)return false;
        stop();
        return true;
    }

    private void stop(){
        stopped=true;
        keepScreen(false);
        if(work!=null)work.stop=true;
        if(question!=null||confirmation!=null){
            question=null;
            confirmation=null;
            dismiss();
            BatchRunner.lane.execute(()->step(null));
        }else if(dialog!=null){
            var window=dialog.getWindow();
            if(window!=null)window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            var button=dialog.getButton(-2);
            if(button!=null)button.setEnabled(false);
            if(panel!=null)panel.render(latest,true);
        }
    }

    private void dismiss(){
        main.removeCallbacks(showProgress);
        main.removeCallbacks(updateProgress);
        panel=null;
        if(dialog!=null){
            dialog.setOnCancelListener(null);
            dialog.dismiss();
            dialog=null;
        }
    }

    private void complete(String text){
        main.post(()->{
            dismiss();
            keepScreen(false);
            QuickStack q=work;
            busy=false;work=null;bulk=false;question=null;confirmation=null;
            if(!(a instanceof FileJobsActivity)&&(q==null||q.error!=null||q.stop||stopped))checkRecovery();
            if(closed)return;
            result=new Result(text,q==null?null:q.undo,q==null||q.stacked+q.trashed+q.moved>0||q.error!=null);
            if(alive())showResult();
        });
    }

    private void showResult(){
        var done=result;
        result=null;
        if(done.changed())refresh.run();
        var undo=done.undo();
        if(undo==null)TaskFeedback.confirmation(a,done.message());
        else ActionSnackbar.show(a,done.message(),"撤销",3000,()->TaskUi.worker.execute(()->{
            try{
                new SimilarReview(app).undoStack(undo.stack(),undo.members(),source);
                main.post(()->{if(alive())refresh.run();});
            }catch(Exception e){main.post(()->{if(alive())Ui.toast(a,SidecarManager.message(e));});}
        }));
    }

    public void close(){
        closed=true;
        stop();
        detach(false);
        result=null;
    }

    // Never rescan the whole review scope on every successful single-group action.
    public void checkRecovery(){
        if(!alive()||busy||recoveryQueued)return;
        recoveryQueued=true;
        int token=++recoveryGeneration;
        BatchRunner.lane.execute(()->{
            if(token!=recoveryGeneration)return;
            var list=new ArrayList<Pending>();
            try{
                var s=new BatchStore(app);
                try(Cursor c=s.sql.rawQuery("SELECT b.id,b.created,COUNT(*),SUM(g.trash),SUM(g.moves),b.state,b.revision "
                        +"FROM review_batch b JOIN review_group g ON b.id=g.batch "
                        +"WHERE b.epoch=? AND b.rule=? AND b.state IN ('RUNNING','PARTIAL','PAUSED','ABANDONING') "
                        +"AND g.state IN ('READY','CLAIMED','FAILED','QUEUED','RUNNING') GROUP BY b.id ORDER BY b.created DESC",
                        new String[]{""+s.epoch,BatchStore.QUICK_RULE})){
                    while(c.moveToNext())if(!BatchRunner.busy(c.getString(0)))list.add(new Pending(new BatchStore.Batch(c.getString(0),c.getString(5),c.getInt(6)),
                            android.text.format.DateFormat.format("MM-dd HH:mm",c.getLong(1))+" · "+c.getInt(2)
                                    +" 组 · "+(BatchRecovery.REVOKED.equals(c.getString(5))?"待清理任务记录":
                                    "原计划回收 "+c.getInt(3)+" 张，移动 "+c.getInt(4)+" 张")));
                }
            }catch(android.database.SQLException unavailable){
                android.util.Log.w("BatchWorkbench","Cannot list pending file tasks",unavailable);
            }
            main.post(()->{
                if(token!=recoveryGeneration)return;
                recoveryQueued=false;
                if(alive())pending=list;
            });
        });
    }

    public boolean canRecover(){return !busy&&!pending.isEmpty();}
    public void recover(){
        if(!canRecover())return;
        var records=pending;
        dialog=new GalleryDialogBuilder(a).setTitle("继续未完成的文件任务")
                .setItems(records.stream().map(Pending::label).toArray(String[]::new),(d,i)->confirm(records.get(i)))
                .setNegativeButton("取消",null).show();
    }

    // File history opens the same foreground confirmation and runner as the stacking page.
    void fileTask(String request,boolean discard){
        inspect(request,null,discard);
    }
    private void inspect(String request,BatchStore.Batch expected,boolean discard){
        if(!alive()||busy)return;
        int token=++recoveryGeneration;
        recoveryQueued=false;
        BatchRunner.lane.execute(()->{
            try{
                var store=new BatchStore(app);
                var owner=request==null?expected:BatchRecovery.owner(store,request);
                if(owner==null)throw new java.io.IOException("找不到当前图库的快速堆叠批次，请刷新文件任务");
                String id=owner.id();
                if(BatchRunner.busy(id))throw new java.io.IOException(BatchRecovery.BUSY);
                var ticket=BatchRecovery.inspect(store,id);
                if(!owner.equals(ticket.batch())||(request!=null&&!ticket.tasks().containsKey(request)))
                    throw new java.io.IOException("文件任务已变化，请刷新后重试");
                main.post(()->{
                    if(token!=recoveryGeneration||!alive()||busy)return;
                    if(request!=null&&a instanceof FileJobsActivity history&&!history.showingTask(request,true))return;
                    if(discard||ticket.revoked())confirmDiscard(ticket);
                    else confirm(new Pending(ticket.batch(),ticket.summary()));
                });
            }catch(Exception e){main.post(()->{
                if(token==recoveryGeneration&&alive()){Ui.toast(a,SidecarManager.message(e));refresh.run();}
            });}
        });
    }

    private void confirmDiscard(BatchRecovery.Ticket ticket){
        dialog=new GalleryDialogBuilder(a,true).setTitle(ticket.revoked()?"继续清理任务记录？":"放弃剩余任务？")
                .setMessage("本批次 · "+ticket.summary()+"\n\n将释放本批占用的图片，删除关联的未完成任务。已合并的标注、已回收或移动的图片保持现状。未处理的图片、其他批次和已完成的历史记录不受影响。")
                .setNegativeButton("取消",null).setPositiveButton(ticket.revoked()?"继续清理":"放弃并删除",(d,i)->{
                    if(!alive()||busy||dialog!=d)return;
                    busy=true;stopped=false;
                    dismiss();
                    BatchRunner.lane.execute(()->{
                        try{
                            BatchRecovery.abandon(new BatchStore(app),ticket);
                            complete("已放弃剩余任务，可重新整理图片");
                        }catch(Exception e){complete(SidecarManager.message(e));}
                        finally{StackRepository.changed(app,source);}
                    });
                }).show();
        ui.dialog(dialog);
    }

    private void confirm(Pending record){
        if(BatchRecovery.REVOKED.equals(record.decision().state())){inspect(null,record.decision(),true);return;}
        dialog=new GalleryDialogBuilder(a).setTitle("继续已确认的操作？")
                .setMessage("快速堆叠 · "+record.label()+"\n将继续本批所有已确认的合并与移动。跳过已完成项，重新核对剩余文件和标注。")
                .setNeutralButton("放弃…",(d,i)->inspect(null,record.decision(),true))
                .setNegativeButton("取消",null).setPositiveButton("继续",(d,i)->{
                    if(busy||!alive()||dialog!=d)return;
                    busy=true;bulk=true;stopped=false;latest=null;
                    dismiss();
                    keepScreen(true);
                    waiting();
                    BatchRunner.lane.execute(()->{
                        try{
                            BatchStore s=new BatchStore(app);
                            String id=record.decision().id();
                            var runner=new BatchRunner(s,id,v->progress(new QuickStack.Progress(0,0,0,0,0,0,v)));
                            String summary=runner.execute(record.decision(),()->stopped);
                            boolean done="DONE".equals(s.get(id).state());
                            if(done)s.sql.delete("review_batch","id=? AND state='DONE' AND rule=?",
                                    new String[]{id,BatchStore.QUICK_RULE});
                            complete(summary);
                        }catch(Exception e){complete(SidecarManager.message(e));}
                        finally{StackRepository.changed(app,source);}
                    });
                }).show();
        ui.dialog(dialog);
    }
}
