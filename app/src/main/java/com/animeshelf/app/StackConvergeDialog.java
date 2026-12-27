package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.text.format.Formatter;
import java.util.ArrayList;
import java.util.List;

public final class StackConvergeDialog {
    /** Keep the original library and visibility scope across directory picker round trips. */
    record SelectionVersion(long epoch,long visibility,ShuffleGrant grant){
        SelectionVersion(long epoch,long visibility){this(epoch,visibility,null);}
        static SelectionVersion capture(Context context){
            return new SelectionVersion(FileJobs.epoch(context),com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
        }
        void check(Context context)throws java.io.IOException{
            if(epoch!=FileJobs.epoch(context)||visibility!=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision())throw new java.io.IOException("图库或显隐范围已变化，请重新选择图片");
        }
    }

    /** Direct workbench action. Never open a second destination picker. */
    public static void submit(Activity activity,SimilarReview.Group group,LibraryQuery scope,long primaryId,
                              Runnable accepted,Runnable failed){
        Context app=activity.getApplicationContext();
        long epoch=FileJobs.epoch(app);
        LibraryQuery restricted=scope==null?new LibraryQuery():LibraryQuery.parse(scope.json());
        // An ordinary selection still needs its original album, tag or smart rule ID.
        if(group.leader()>0)restricted.id=group.leader();
        confirmLinked(activity,group.selected(),restricted,confirmed->
                FileWorkUi.submit(activity,"移动并堆叠",true,()->{
                    synchronized(SidecarManager.LOCK){
                        verify(app,group.selected(),restricted,confirmed);
                        return StackConvergeCoordinator.submit(app,group,restricted,primaryId,epoch);
                    }
                },accepted,failed),failed);
    }

    public static void show(Activity activity,List<Long> ids,LibraryQuery scope,Runnable closed){
        show(activity,ids,scope,null,closed);
    }

    static void show(Activity activity,List<Long> ids,LibraryQuery scope,StorageAccess.Ref chosen,Runnable closed){
        var version=SelectionVersion.capture(activity);
        if(ids instanceof ShuffleGrant grant)version=new SelectionVersion(version.epoch(),version.visibility(),grant);
        show(activity,ids,scope,chosen,closed,version);
    }

    static void show(Activity activity,List<Long> selection,LibraryQuery scope,StorageAccess.Ref chosen,
                     Runnable closed,SelectionVersion version){
        Context app=activity.getApplicationContext();
        List<Long> ids=selection instanceof ShuffleGrant?selection:List.copyOf(selection);
        TaskUi.interactionWorker.execute(()->{
            try{
                version.check(app);
                if(version.grant()!=null){
                    version.grant().verify(app);
                    version.grant().requireCompleteStacks(app);
                }
                var plan=StackConvergeCoordinator.plan(app,ids,scope);
                if(plan.ids().size()!=ids.size()||!java.util.Set.copyOf(ids).equals(java.util.Set.copyOf(plan.ids())))
                    throw new java.io.IOException("所选图片已变化，请重新核对");
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()){if(closed!=null)closed.run();return;}
                    try{
                        version.check(app);
                        render(activity,scope,plan,chosen,closed,version);
                    }
                    catch(Exception error){Ui.toast(activity,SidecarManager.message(error));if(closed!=null)closed.run();}
                });
            }catch(Exception error){
                activity.runOnUiThread(()->{Ui.toast(activity,SidecarManager.message(error));if(closed!=null)closed.run();});
            }
        });
    }

    private static void render(Activity activity,LibraryQuery scope,StackConvergeCoordinator.Plan plan,
                               StorageAccess.Ref chosen,Runnable closed,SelectionVersion version)throws Exception{
        android.widget.ListView options=new android.widget.ListView(activity);
        options.setDivider(null);
        int[] selectedIndex={0};
        TextView summary=Ui.muted(activity,"");
        int padding=Ui.dp(activity,16);
        summary.setPadding(padding,padding,padding,0);
        options.addHeaderView(summary,null,false);
        List<StackConvergeCoordinator.Directory> choices=new ArrayList<>(plan.directories());
        if(chosen!=null){
            String key=StackConvergeCoordinator.key(new StorageAccess(activity).resolved(chosen));
            choices.removeIf(dir->dir.key().equals(key));
            var existing=plan.directories().stream().filter(dir->dir.key().equals(key)).findFirst();
            choices.add(0,existing.isPresent()?existing.get():new StackConvergeCoordinator.Directory(
                    key,chosen,StackConvergeCoordinator.label(chosen),List.of()));
        }

        java.util.Map<String,Long> bytesByDirectory=new java.util.HashMap<>();
        long totalBytes=0;
        for(var dir:plan.directories()){
            long bytes=dir.images().stream().mapToLong(m->m.size).sum();
            bytesByDirectory.put(dir.key(),bytes);
            totalBytes+=bytes;
        }
        long total=totalBytes;
        CheckBox numbering=new CheckBox(activity);
        numbering.setText("同名文件或 XMP 自动编号，保留原文件");
        ActionStyle.toggle(numbering);
        numbering.setChecked(true);
        options.addFooterView(numbering,null,false);
        TextView other=ToolbarChoices.row(activity,"选择其他目录…");
        options.addFooterView(other,null,false);
        options.setAdapter(new android.widget.BaseAdapter(){
            @Override public int getCount(){return choices.size();}
            @Override public Object getItem(int i){return choices.get(i);}
            @Override public long getItemId(int i){return i;}
            @Override public android.view.View getView(int i,android.view.View recycled,ViewGroup parent){
                RadioButton row=recycled instanceof RadioButton old?old:new RadioButton(activity);
                var dir=choices.get(i);
                long bytes=total-bytesByDirectory.getOrDefault(dir.key(),0L);
                if(recycled==null)ActionStyle.toggle(row);
                row.setChecked(selectedIndex[0]==i);
                row.setMinHeight(Ui.dp(activity,56));
                row.setText(dir.label()+(i==0&&chosen==null?" · 推荐 · 最新":"")+"\n已有 "+dir.images().size()
                        +" 张 · 需移入 "+(plan.ids().size()-dir.images().size())+" 张（"+Formatter.formatFileSize(activity,bytes)+"）");
                row.setClickable(false);
                row.setFocusable(false);
                return row;
            }
        });
        AlertDialog dialog=new GalleryDialogBuilder(activity).setTitle(StackConvergeCoordinator.TITLE)
                .setView(options).setNegativeButton(android.R.string.cancel,null).setPositiveButton("移动并堆叠",null).create();
        boolean[] choosingOther={false};
        dialog.setOnDismissListener(d->{if(!choosingOther[0]&&closed!=null)closed.run();});
        dialog.show();
        DisplayOptions.plain(dialog);
        java.util.function.IntConsumer choose=position->{
            if(position<0||position>=choices.size())return;
            selectedIndex[0]=position;
            options.invalidateViews();
            var selected=choices.get(position);
            int incoming=plan.ids().size()-selected.images().size();
            summary.setText(incoming==0?"所选图片已在同一目录":
                    "从 "+(choices.size()-1)+" 个目录移入 "+incoming+" 张\n"
                            +selected.label()+"\n完成后组成 "+plan.ids().size()+" 张版本堆叠");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(incoming>0);
        };
        options.setOnItemClickListener((p,v,index,id)->choose.accept(index-options.getHeaderViewsCount()));
        choose.accept(0);
        other.setOnClickListener(v->{
            choosingOther[0]=true;
            dialog.dismiss();
            FileActionUi.get(activity).chooseConverge(plan.ids(),scope,closed,version);
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            v.setEnabled(false);
            var destination=choices.get(selectedIndex[0]);
            boolean numberConflicts=numbering.isChecked();
            Context app=activity.getApplicationContext();
            dialog.dismiss();
            confirmLinked(activity,plan.ids(),scope,confirmed->FileWorkUi.submit(activity,"移动并堆叠",numberConflicts,
                    ()->{
                        synchronized(SidecarManager.LOCK){
                            version.check(app);
                            if(version.grant()!=null){
                                version.grant().verify(app);
                                version.grant().requireCompleteStacks(app);
                            }
                            verify(app,plan.ids(),scope,confirmed);
                            return StackConvergeCoordinator.submit(app,version.grant()==null?plan.ids():version.grant(),scope,destination.ref(),numberConflicts);
                        }
                    },
                    ()->{
                        BaseGalleryActivity.clearSubmittedSelection(activity,plan.ids());
                        if(activity instanceof GalleryActivity gallery)gallery.continueMerging();
                    }),()->{});
        });
    }

    // Both the primary-image and manual-directory routes move only explicitly selected IDs.
    private static void confirmLinked(Activity a,List<Long> ids,LibraryQuery query,
                                      java.util.function.Consumer<StackRepository.MergeScope> submit,Runnable cancel){
        if(query==null||!"globalSearch".equals(query.mode)||!a.getIntent().getBooleanExtra("searchManage",false)){
            submit.accept(null);
            return;
        }
        TaskUi.interactionWorker.execute(()->{
            try{
                var linked=new StackRepository(AppDatabase.get(a)).previewMerge(ids,query);
                a.runOnUiThread(()->{
                    if(a.isFinishing()||a.isDestroyed())return;
                    if(linked.outside()==0){submit.accept(linked);return;}
                    new GalleryDialogBuilder(a).setTitle("移动并堆叠")
                            .setMessage("原堆叠中有 "+linked.outside()+" 张图片在搜索结果外。只移动所选图片，结果外的图片只会改变堆叠关系。")
                            .setNegativeButton(android.R.string.cancel,(d,i)->cancel.run())
                            .setOnCancelListener(d->cancel.run())
                            .setPositiveButton("继续",(d,i)->submit.accept(linked)).show();
                });
            }catch(Exception e){
                a.runOnUiThread(()->{
                    if(a.isFinishing()||a.isDestroyed())return;
                    cancel.run();
                    Ui.toast(a,SidecarManager.message(e));
                });
            }
        });
    }

    private static void verify(Context app,List<Long> ids,LibraryQuery query,StackRepository.MergeScope confirmed)
            throws java.io.IOException{
        if(confirmed!=null&&!confirmed.equals(new StackRepository(AppDatabase.get(app)).previewMerge(ids,query)))
            throw BatchStore.changed();
    }

    private StackConvergeDialog(){}
}
