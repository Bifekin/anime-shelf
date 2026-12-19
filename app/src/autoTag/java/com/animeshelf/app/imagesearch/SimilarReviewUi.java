package com.animeshelf.app.imagesearch;

import com.animeshelf.app.ActionSnackbar;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.SimilarReview;
import com.animeshelf.app.SimilarIgnoreState;
import com.animeshelf.app.FileJobs;
import com.animeshelf.app.TaskUi;
import com.animeshelf.app.Ui;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class SimilarReviewUi implements MediaRecyclerAdapter.GroupReview {
    private static final long UNDO_MS=3000;
    private final SimilarImagesActivity activity;
    private final SimilarReview store;
    private final Set<Long> inFlightClusters=new LinkedHashSet<>();

    SimilarReviewUi(SimilarImagesActivity activity){
        this.activity=activity;
        store=new SimilarReview(activity);
    }

    @Override public void select(String key){activity.selectGroup(key);}
    @Override public void stack(String key){groupAction(Long.parseLong(key),true);}
    @Override public void ignore(String key){groupAction(Long.parseLong(key),false);}

    void resetIgnored(int count){
        if(count==0)return;
        new com.animeshelf.app.GalleryDialogBuilder(activity).setTitle("重置已忽略的相似组")
                .setMessage("清除全部范围的 "+count+" 条历史忽略记录，相关相似组将重新参与待处理筛选。")
                .setNegativeButton("取消",null).setPositiveButton("重置",(dialog,which)->
                        run(()->{store.resetIgnored();return true;},done->activity.refreshReview(false))).show();
    }

    int ignoredCount(){return store.ignoredCount();}
    boolean busy(){return !inFlightClusters.isEmpty();}

    private void groupAction(long leader,boolean stack){
        if(stack){activity.batch(leader,null);return;}
        if(!activity.currentQuery().filename.isEmpty()){
            Ui.toast(activity,"请先清除文件名筛选，再调整整组忽略状态");
            return;
        }
        LibraryQuery scope=activity.currentQuery();
        ignoreGroups(List.of(leader),null,scope);
    }

    void selectionAction(Map<Long,Integer> counts,List<Long> ids,boolean stack){
        if(ids.isEmpty()||counts.isEmpty())return;
        var selected=List.copyOf(ids);
        if(stack){activity.batch(null,selected);return;}
        LibraryQuery scope=activity.currentQuery();
        ignoreGroups(List.copyOf(counts.keySet()),selected,scope);
    }

    private void ignoreGroups(List<Long> leaders,List<Long> selected,LibraryQuery scope){
        if(!activity.canReview())return;
        if(leaders.stream().anyMatch(inFlightClusters::contains))return;
        inFlightClusters.addAll(leaders);
        long epoch=FileJobs.epoch(activity);
        String run=activity.similarRun();
        if(scope.similarState==3){
            Runnable release=()->inFlightClusters.removeAll(leaders);
            Consumer<SimilarIgnoreState.Removal> done=removal->{
                release.run();
                activity.refreshReview(selected!=null);
                int skipped=leaders.size()-removal.groups();
                String message="已取消忽略 "+removal.groups()+" 组"+(skipped>0?"，跳过 "+skipped+" 组":"");
                ActionSnackbar.show(activity,message,"撤销",UNDO_MS,
                        ()->run(()->{store.changeIgnore(removal,true);return true;},ok->activity.refreshReview(false)));
            };
            run(()->{
                var preview=store.previewUnignore(leaders,selected,scope,run,epoch);
                if(preview.groups()>0&&!preview.needsConfirmation())store.changeIgnore(preview,false);
                return preview;
            },preview->{
                if(preview.groups()==0){release.run();Ui.toast(activity,"请选择完整的已忽略组");return;}
                if(!preview.needsConfirmation()){done.accept(preview);return;}
                new com.animeshelf.app.GalleryDialogBuilder(activity).setTitle("取消忽略")
                        .setMessage("所选 "+preview.groups()+" 组涉及 "+preview.sources()+" 条历史忽略记录，共关联 "
                                +preview.media()+" 张图片。解除后，其他范围的相关分组也可能重新进入待处理。")
                        .setOnCancelListener(dialog->release.run())
                        .setNegativeButton("取消",(dialog,which)->release.run())
                        .setPositiveButton("继续",(dialog,which)->{
                            if(!activity.canReview()||!scope.json().equals(activity.currentQuery().json())){
                                release.run();
                                return;
                            }
                            run(()->{store.changeIgnore(preview,false);return preview;},done,release);
                        }).show();
            },release);
            return;
        }
        run(()->store.ignoreSelection(leaders,selected,scope,run,epoch),added->{
            inFlightClusters.removeAll(leaders);
            if(added.isEmpty()){
                Ui.toast(activity,"请选择尚未忽略的完整相似组");
                return;
            }
            activity.refreshReview(selected!=null);
            int skipped=leaders.size()-added.size();
            String message="已忽略 "+added.size()+" 组"+(skipped>0?"，跳过 "+skipped+" 组":"");
            ActionSnackbar.show(activity,message,"撤销",UNDO_MS,
                    ()->run(()->{
                        if(epoch!=FileJobs.epoch(activity))throw new java.io.IOException("图库已变化，无法撤销");
                        store.undoIgnore(added);
                        return true;
                    },done->activity.refreshReview(false)));
        },()->inFlightClusters.removeAll(leaders));
    }

    void close(){ActionSnackbar.dismiss(activity);}

    private <T> void run(TaskUi.Load<T> work,Consumer<T> done){run(work,done,()->{});}

    private <T> void run(TaskUi.Load<T> work,Consumer<T> done,Runnable failed){
        TaskUi.worker.execute(()->{
            try{
                T result=work.run();
                activity.runOnUiThread(()->{if(!activity.isFinishing()&&!activity.isDestroyed())done.accept(result);});
            }catch(Exception error){
                activity.runOnUiThread(()->{
                    failed.run();
                    if(!activity.isFinishing()&&!activity.isDestroyed())Ui.toast(activity,SidecarManager.message(error));
                });
            }
        });
    }
}
