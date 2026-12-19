package com.animeshelf.app.imagesearch;

import com.animeshelf.app.ActionSnackbar;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.SimilarReview;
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
                .setMessage("清除 "+count+" 组忽略记录，相关相似组将重新参与待处理筛选。")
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
            run(()->store.unignoreSelection(leaders,selected,scope,run,epoch),count->{
                inFlightClusters.removeAll(leaders);
                if(count==0){Ui.toast(activity,"请选择完整的已忽略组");return;}
                activity.refreshReview(selected!=null);
                int skipped=leaders.size()-count;
                Ui.toast(activity,"已取消忽略 "+count+" 组"+(skipped>0?"，跳过 "+skipped+" 组":""));
            },()->inFlightClusters.removeAll(leaders));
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
                    ()->run(()->{store.undoIgnore(added);return true;},done->activity.refreshReview(false)));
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
