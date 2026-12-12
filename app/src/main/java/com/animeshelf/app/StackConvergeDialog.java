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
    /** Direct workbench action. Never open a second destination picker. */
    public static void submit(Activity activity,SimilarReview.Group group,LibraryQuery scope,long primaryId,
                              Runnable accepted,Runnable failed){
        Context app=activity.getApplicationContext();
        long epoch=FileJobs.epoch(app);
        LibraryQuery restricted=LibraryQuery.parse(scope.json());
        restricted.id=group.leader();
        FileWorkUi.submit(activity,"移动并堆叠",true,
                ()->StackConvergeCoordinator.submit(app,group,restricted,primaryId,epoch),accepted,failed);
    }

    public static void show(Activity activity,List<Long> ids,LibraryQuery scope,Runnable closed){
        show(activity,ids,scope,null,closed);
    }

    static void show(Activity activity,List<Long> ids,LibraryQuery scope,StorageAccess.Ref chosen,Runnable closed){
        Context app=activity.getApplicationContext();
        TaskUi.interactionWorker.execute(()->{
            try{
                var plan=StackConvergeCoordinator.plan(app,ids,scope);
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()){if(closed!=null)closed.run();return;}
                    try{render(activity,scope,plan,chosen,closed);}
                    catch(Exception error){Ui.toast(activity,SidecarManager.message(error));if(closed!=null)closed.run();}
                });
            }catch(Exception error){
                activity.runOnUiThread(()->{Ui.toast(activity,SidecarManager.message(error));if(closed!=null)closed.run();});
            }
        });
    }

    private static void render(Activity activity,LibraryQuery scope,StackConvergeCoordinator.Plan plan,
                               StorageAccess.Ref chosen,Runnable closed)throws Exception{
        LinearLayout body=TagUi.column(activity);
        TextView summary=Ui.muted(activity,"");
        int padding=Ui.dp(activity,16);
        summary.setPadding(padding,padding,padding,0);
        body.addView(summary);
        RadioGroup options=new RadioGroup(activity);
        body.addView(options);
        ScrollView scroll=new ScrollView(activity);
        scroll.addView(body);
        List<StackConvergeCoordinator.Directory> choices=new ArrayList<>(plan.directories());
        if(chosen!=null){
            String key=StackConvergeCoordinator.key(new StorageAccess(activity).resolved(chosen));
            choices.removeIf(dir->dir.key().equals(key));
            var existing=plan.directories().stream().filter(dir->dir.key().equals(key)).findFirst();
            choices.add(0,existing.isPresent()?existing.get():new StackConvergeCoordinator.Directory(
                    key,chosen,StackConvergeCoordinator.label(chosen),List.of()));
        }
        List<Integer> rowIds=new ArrayList<>();
        java.util.Map<String,Long> bytesByDirectory=new java.util.HashMap<>();
        long totalBytes=0;
        for(var dir:plan.directories()){
            long bytes=dir.images().stream().mapToLong(m->m.size).sum();
            bytesByDirectory.put(dir.key(),bytes);
            totalBytes+=bytes;
        }
        for(int i=0;i<choices.size();i++){
            var dir=choices.get(i);
            int incoming=plan.ids().size()-dir.images().size();
            long bytes=totalBytes-bytesByDirectory.getOrDefault(dir.key(),0L);
            RadioButton row=new RadioButton(activity);
            row.setId(android.view.View.generateViewId());
            rowIds.add(row.getId());
            row.setText(dir.label()+(i==0&&chosen==null?" · 推荐 · 最新":"")+"\n已有 "+dir.images().size()
                    +" 张 · 需移入 "+incoming+" 张（"+Formatter.formatFileSize(activity,bytes)+"）");
            row.setMinHeight(Ui.dp(activity,56));
            options.addView(row,new RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        CheckBox numbering=new CheckBox(activity);
        numbering.setText("同名文件或 XMP 自动编号，保留原文件");
        numbering.setChecked(true);
        body.addView(numbering);
        TextView other=ToolbarChoices.row(activity,"选择其他目录…");
        body.addView(other);
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(StackConvergeCoordinator.TITLE)
                .setView(scroll).setNegativeButton("取消",null).setPositiveButton("移动并堆叠",null).create();
        boolean[] choosingOther={false};
        dialog.setOnDismissListener(d->{if(!choosingOther[0]&&closed!=null)closed.run();});
        dialog.show();
        DisplayOptions.plain(dialog);
        options.setOnCheckedChangeListener((group,id)->{
            int position=rowIds.indexOf(id);
            if(position<0)return;
            var selected=choices.get(position);
            List<String> sources=plan.directories().stream().filter(d->!d.key().equals(selected.key()))
                    .map(d->d.label()+" "+d.images().size()+" 张").collect(java.util.stream.Collectors.toList());
            summary.setText(sources.isEmpty()?"所选图片已在同一目录":
                    "将从 "+String.join("、",sources)+" 移入 "+selected.label()+"，完成后组成 "+plan.ids().size()+" 张版本堆叠");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!sources.isEmpty());
        });
        options.check(rowIds.get(0));
        other.setOnClickListener(v->{
            choosingOther[0]=true;
            dialog.dismiss();
            FileActionUi.get(activity).chooseConverge(plan.ids(),scope,closed);
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            var destination=choices.get(rowIds.indexOf(options.getCheckedRadioButtonId()));
            boolean numberConflicts=numbering.isChecked();
            Context app=activity.getApplicationContext();
            dialog.dismiss();
            FileWorkUi.submit(activity,"移动并堆叠",numberConflicts,
                    ()->StackConvergeCoordinator.submit(app,plan.ids(),scope,destination.ref(),numberConflicts),
                    ()->BaseGalleryActivity.clearSubmittedSelection(activity,plan.ids()));
        });
    }

    private StackConvergeDialog(){}
}
