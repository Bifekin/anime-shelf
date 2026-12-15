package com.animeshelf.app.imagesearch;

import android.app.AlertDialog;
import android.view.View;
import android.widget.PopupMenu;
import com.animeshelf.app.ActionSnackbar;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.SimilarReview;
import com.animeshelf.app.FileJobs;
import com.animeshelf.app.TaskUi;
import com.animeshelf.app.Ui;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import java.util.ArrayList;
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

    void headerMenu(String key,View anchor){
        long leader=Long.parseLong(key);
        LibraryQuery scope=activity.currentQuery();
        run(()->store.forLeaders(List.of(leader),scope),groups->{
            if(groups.isEmpty()||!anchor.isAttachedToWindow())return;
            SimilarReview.Group group=groups.get(0);
            PopupMenu menu=new PopupMenu(activity,anchor);
            menu.getMenu().add("堆叠本组命中项").setOnMenuItemClickListener(item->{activity.batch(leader,null);return true;});
            menu.getMenu().add("选中本组命中项").setOnMenuItemClickListener(item->{select(key);return true;});
            menu.getMenu().add(group.ignored()?"取消忽略":"忽略此相似组（非差分）").setOnMenuItemClickListener(item->{
                if(group.ignored())run(()->{store.unignore(group);return true;},ignored->activity.refreshReview(false));
                else groupAction(leader,false);
                return true;
            });
            menu.show();
        });
    }

    void resetIgnored(int count){
        if(count==0)return;
        new AlertDialog.Builder(activity).setTitle("重置已忽略的相似组")
                .setMessage("清除 "+count+" 组忽略记录，相关相似组将重新参与待处理筛选。")
                .setNegativeButton("取消",null).setPositiveButton("重置",(dialog,which)->
                        run(()->{store.resetIgnored();return true;},done->activity.refreshReview(false))).show();
    }

    int ignoredCount(){return store.ignoredCount();}

    private void groupAction(long leader,boolean stack){
        if(stack){activity.batch(leader,null);return;}
        if(!activity.currentQuery().filename.isEmpty()){
            Ui.toast(activity,"忽略整组前请先清除文件名筛选");
            return;
        }
        LibraryQuery scope=activity.currentQuery();
        ignoreGroups(List.of(leader),()->store.forLeaders(List.of(leader),scope),false);
    }

    void selectionAction(Map<Long,Integer> counts,List<Long> ids,boolean stack){
        if(ids.isEmpty()||counts.isEmpty())return;
        var selected=List.copyOf(ids);
        if(stack){activity.batch(null,selected);return;}
        LibraryQuery scope=activity.currentQuery();
        ignoreGroups(List.copyOf(counts.keySet()),()->store.forSelection(selected,scope),true);
    }

    private void ignoreGroups(List<Long> leaders,TaskUi.Load<List<SimilarReview.Group>> load,boolean selection){
        if(leaders.stream().anyMatch(inFlightClusters::contains))return;
        inFlightClusters.addAll(leaders);
        long epoch=FileJobs.epoch(activity);
        run(()->{
            if(epoch!=FileJobs.epoch(activity))throw new java.io.IOException("图库已变化，请重新选择");
            var groups=new ArrayList<>(load.run());
            var requested=Set.copyOf(leaders);
            groups.removeIf(g->!requested.contains(g.leader())||g.selected().size()!=g.members().size());
            if(groups.isEmpty())throw new java.io.IOException("忽略前请选择完整相似组");
            return store.ignore(groups);
        },added->{
            inFlightClusters.removeAll(leaders);
            activity.refreshReview(selection);
            ActionSnackbar.show(activity,"已忽略 "+added.size()+" 组","撤销",UNDO_MS,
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
