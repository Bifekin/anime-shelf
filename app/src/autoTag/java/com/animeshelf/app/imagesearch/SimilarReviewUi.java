package com.animeshelf.app.imagesearch;

import android.app.AlertDialog;
import android.view.View;
import android.widget.PopupMenu;
import com.animeshelf.app.ActionSnackbar;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.SimilarReview;
import com.animeshelf.app.StackConvergeDialog;
import com.animeshelf.app.TaskUi;
import com.animeshelf.app.Ui;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import java.util.ArrayList;
import java.util.Collection;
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
            menu.getMenu().add("选中整组").setOnMenuItemClickListener(item->{select(key);return true;});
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
        List<Long> reserved=reserve(List.of(leader));
        if(reserved.isEmpty())return;
        LibraryQuery scope=activity.currentQuery();
        process(reserved,scope,()->store.forLeaders(reserved,scope),stack,false);
    }

    void selectionAction(Map<Long,Integer> counts,List<Long> ids,boolean stack){
        List<Long> leaders=new ArrayList<>();
        for(var group:counts.entrySet())if(!stack||group.getValue()>=2)leaders.add(group.getKey());
        List<Long> reserved=reserve(leaders);
        if(reserved.isEmpty())return;
        LibraryQuery scope=activity.currentQuery();
        process(reserved,scope,()->store.forSelection(ids,scope),stack,true);
    }

    private List<Long> reserve(Collection<Long> leaders){
        if(leaders.stream().anyMatch(inFlightClusters::contains))return List.of();
        inFlightClusters.addAll(leaders);
        return List.copyOf(leaders);
    }

    private record Outcome(List<SimilarReview.StackResult> stacked,List<SimilarReview.Group> crossDirectory,
                           Map<String,Long> ignored,List<String> errors){}

    private void process(List<Long> leaders,LibraryQuery scope,TaskUi.Load<List<SimilarReview.Group>> load,
                         boolean stack,boolean selection){
        run(()->{
            List<SimilarReview.Group> groups=new ArrayList<>(load.run());
            Set<Long> requested=Set.copyOf(leaders);
            groups.removeIf(g->!requested.contains(g.leader()));
            if(!stack)return new Outcome(List.of(),List.of(),store.ignore(groups),List.of());
            List<SimilarReview.StackResult> stacked=new ArrayList<>();
            List<SimilarReview.Group> cross=new ArrayList<>();
            List<String> errors=new ArrayList<>();
            for(SimilarReview.Group group:groups){
                if(group.selected().size()<2)continue;
                try{
                    var result=store.stack(group,scope);
                    if(result.crossDirectory())cross.add(group);
                    else stacked.add(result);
                }catch(Exception error){errors.add(SidecarManager.message(error));}
            }
            if(!stacked.isEmpty())store.stacksChanged();
            return new Outcome(stacked,cross,Map.of(),errors);
        },out->{
            for(long leader:leaders)if(out.crossDirectory().stream().noneMatch(g->g.leader()==leader))
                inFlightClusters.remove(leader);
            if(!out.ignored().isEmpty()){
                activity.refreshReview(selection);
                ActionSnackbar.show(activity,"已忽略 "+out.ignored().size()+" 组","撤销",UNDO_MS,
                        ()->run(()->{store.undoIgnore(out.ignored());return true;},done->activity.refreshReview(false)));
            }
            if(!out.stacked().isEmpty()){
                activity.refreshReview(selection);
                showStackResult(out.stacked());
            }
            if(!out.errors().isEmpty())Ui.toast(activity,out.errors().size()+" 组未能堆叠 · "+out.errors().get(0));
            if(!out.crossDirectory().isEmpty())confirmCrossDirectory(scope,out.crossDirectory());
        },()->inFlightClusters.removeAll(leaders));
    }

    private void showStackResult(List<SimilarReview.StackResult> results){
        SimilarReview.StackResult only=results.size()==1?results.get(0):null;
        List<SimilarReview.Group> partial=new ArrayList<>();
        for(var result:results)if(result.group().members().size()>result.group().selected().size())partial.add(result.group());
        String message="已堆叠 "+results.size()+" 组";
        if(!partial.isEmpty()){
            Runnable ignoreRemaining=()->run(()->store.ignore(partial),added->{
                activity.refreshReview(false);
                ActionSnackbar.show(activity,"已忽略 "+added.size()+" 组","撤销",UNDO_MS,
                        ()->run(()->{store.undoIgnore(added);return true;},done->activity.refreshReview(false)));
            });
            if(only!=null&&only.newStack()>0){
                ActionSnackbar.show(activity,message,"忽略剩余",UNDO_MS,ignoreRemaining,
                        "撤销",undoStack(only));
            }else ActionSnackbar.show(activity,message,"忽略剩余",UNDO_MS,ignoreRemaining);
        }else if(only!=null&&only.newStack()>0)ActionSnackbar.show(activity,message,"撤销",UNDO_MS,undoStack(only));
        else Ui.toast(activity,message);
    }

    private Runnable undoStack(SimilarReview.StackResult result){
        return ()->run(()->{store.undoStack(result);return true;},done->activity.refreshReview(false));
    }

    private void confirmCrossDirectory(LibraryQuery scope,List<SimilarReview.Group> groups){
        if(groups.size()==1){showConverge(scope,groups.get(0),null);return;}
        String[] labels=new String[groups.size()];
        for(int i=0;i<labels.length;i++){
            var group=groups.get(i);
            labels[i]="第 "+(i+1)+" 组 · 已选 "+group.selected().size()+" 张";
        }
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("逐组确认跨目录汇聚")
                .setItems(labels,(d,index)->{
                    SimilarReview.Group selected=groups.get(index);
                    List<SimilarReview.Group> remaining=new ArrayList<>(groups);
                    remaining.remove(index);
                    showConverge(scope,selected,()->{
                        if(!remaining.isEmpty()&&!activity.isFinishing()&&!activity.isDestroyed())
                            confirmCrossDirectory(scope,remaining);
                    });
                }).setNegativeButton("取消",null).create();
        // If a group was picked, dismissal happens after the item callback.
        dialog.setOnCancelListener(d->groups.forEach(g->inFlightClusters.remove(g.leader())));
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->dialog.cancel()));
        dialog.show();
    }

    private void showConverge(LibraryQuery scope,SimilarReview.Group group,Runnable next){
        LibraryQuery restricted=LibraryQuery.parse(scope.json());
        restricted.id=group.leader();
        StackConvergeDialog.show(activity,group.selected(),restricted,()->{
            inFlightClusters.remove(group.leader());
            if(next!=null)next.run();
        });
    }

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
