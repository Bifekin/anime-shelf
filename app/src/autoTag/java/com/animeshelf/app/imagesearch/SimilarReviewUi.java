package com.animeshelf.app.imagesearch;

import android.app.AlertDialog;
import android.view.View;
import android.widget.PopupMenu;
import com.animeshelf.app.ActionSnackbar;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.SimilarReview;
import com.animeshelf.app.Models;
import com.animeshelf.app.StackConflictWorkbenchDialog;
import com.animeshelf.app.FileJobs;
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

final class SimilarReviewUi implements MediaRecyclerAdapter.GroupReview, StackConflictWorkbenchDialog.Host {
    private static final long UNDO_MS=3000;
    private final SimilarImagesActivity activity;
    private final SimilarReview store;
    private final Set<Long> inFlightClusters=new LinkedHashSet<>();
    private StackConflictWorkbenchDialog.Queue pending;
    private StackConflictWorkbenchDialog workbench;
    private StackConflictWorkbenchDialog.Queue merging;
    private record ReviewSession(StackConflictWorkbenchDialog.Queue pending,StackConflictWorkbenchDialog.Queue merging){}
    private int mergeRequest;

    SimilarReviewUi(SimilarImagesActivity activity){
        this.activity=activity;
        store=new SimilarReview(activity);
        if(activity.getLastNonConfigurationInstance() instanceof StackConflictWorkbenchDialog.Queue queue)
            pending=queue;
        else if(activity.getLastNonConfigurationInstance() instanceof ReviewSession session){
            pending=session.pending();
            merging=session.merging();
        }
    }

    @Override public void onChanged(boolean clearSelection){activity.refreshReview(clearSelection);}
    @Override public boolean canIgnore(){return true;}
    @Override public boolean isActive(){return activity.reviewing()&&!activity.isFinishing()&&!activity.isDestroyed();}
    @Override public void openPreview(Models.MediaItem image){StackConflictWorkbenchDialog.preview(activity,image);}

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
            menu.getMenu().add("批次整理本组命中项").setOnMenuItemClickListener(item->{activity.batch(leader);return true;});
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
        if(!stack&&!activity.currentQuery().filename.isEmpty()){Ui.toast(activity,"忽略整组前请先清除文件名筛选");return;}
        if(stack&&(!activity.currentQuery().filename.isEmpty()||pendingCount()>0)){activity.batch(leader,true);return;}
        List<Long> reserved=reserve(List.of(leader));
        if(reserved.isEmpty())return;
        LibraryQuery scope=activity.currentQuery();
        process(reserved,scope,()->store.forLeaders(reserved,scope),stack,false);
    }

    void selectionAction(Map<Long,Integer> counts,List<Long> ids,boolean stack){
        if(stack&&(pendingCount()>0||!activity.currentQuery().filename.isEmpty()||counts.size()>32||ids.size()>128)){activity.batch(null,true);return;}
        List<Long> leaders=new ArrayList<>();
        for(var group:counts.entrySet())if(!stack||group.getValue()>=2)leaders.add(group.getKey());
        List<Long> reserved=reserve(leaders);
        if(reserved.isEmpty())return;
        LibraryQuery scope=activity.currentQuery();
        process(reserved,scope,()->store.forSelection(ids,scope),stack,true);
    }

    void mergeSelected(Map<Long,Integer> counts,List<Long> ids){
        if(!activity.currentQuery().filename.isEmpty()||counts.size()>32||ids.size()>128){activity.batch(null);return;}
        if(!isActive()||counts.isEmpty()||!inFlightClusters.isEmpty()
                ||merging!=null&&(merging.showing()||merging.submitting()))return;
        List<Long> leaders=reserve(counts.keySet());
        int request=++mergeRequest;
        LibraryQuery scope=activity.currentQuery();
        long epoch=FileJobs.epoch(activity);
        long visibility=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision();
        var protectedQueue=pending!=null&&pending.valid(activity)?pending:null;
        var requested=Map.copyOf(counts);
        List<Long> selected=List.copyOf(ids);
        run(()->StackConflictWorkbenchDialog.Queue.forMerge(store,requested,selected,scope,epoch,protectedQueue),queue->{
            inFlightClusters.removeAll(leaders);
            if(!isActive()||request!=mergeRequest)return;
            if(!queue.valid(activity)||visibility!=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision()
                    ||!activity.sameSelection(Set.copyOf(selected),scope)){
                Ui.toast(activity,"选择或图库已变化，请重新选择");
                return;
            }
            if(queue.remaining()==0){
                activity.batch(null);
                return;
            }
            merging=queue;
            openMerge();
        },()->inFlightClusters.removeAll(leaders));
    }

    private void openMerge(){
        if(!isActive()||!merging.valid(activity)||merging.submitting())return;
        ActionSnackbar.dismiss(activity);
        if(workbench!=null)workbench.detach();
        workbench=new StackConflictWorkbenchDialog(activity,this,store,merging);
        workbench.show();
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
        long epoch=FileJobs.epoch(activity);
        run(()->{
            if(epoch!=FileJobs.epoch(activity))throw new java.io.IOException("图库已变化，请重新选择");
            List<SimilarReview.Group> groups=new ArrayList<>(load.run());
            Set<Long> requested=Set.copyOf(leaders);
            groups.removeIf(g->!requested.contains(g.leader()));
            if(!stack){
                groups.removeIf(g->g.selected().size()!=g.members().size());
                if(groups.isEmpty())throw new java.io.IOException("忽略前请选择完整相似组");
                return new Outcome(List.of(),List.of(),store.ignore(groups),List.of());
            }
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
            if(!stacked.isEmpty())store.stacksChanged(activity.stackChangeSource());
            return new Outcome(stacked,cross,Map.of(),errors);
        },out->{
            leaders.forEach(inFlightClusters::remove);
            if(!out.ignored().isEmpty()){
                activity.refreshReview(selection);
                ActionSnackbar.show(activity,"已忽略 "+out.ignored().size()+" 组","撤销",UNDO_MS,
                        ()->run(()->{store.undoIgnore(out.ignored());return true;},done->activity.refreshReview(false)));
            }
            if(!out.errors().isEmpty())Ui.toast(activity,out.errors().size()+" 组未能堆叠 · "+out.errors().get(0));
            if(out.crossDirectory().isEmpty()){
                if(!out.stacked().isEmpty()){
                    activity.refreshReview(selection);
                    showStackResult(out.stacked());
                }
                return;
            }
            activity.refreshReview(selection);
            if(epoch!=FileJobs.epoch(activity)||!activity.reviewing())return;
            if(pending!=null&&pending.valid(activity)&&pending.remaining()>0){
                Ui.toast(activity,"请先继续已有跨目录任务，或使用批次整理");return;
            }
            pending=new StackConflictWorkbenchDialog.Queue(out.crossDirectory(),scope,epoch);
            if(out.stacked().isEmpty()){
                openPending();
            }else{
                String message="已堆叠 "+out.stacked().size()+" 组，另有 "+pending.remaining()+" 组跨目录待处理";
                var only=out.stacked().size()==1?out.stacked().get(0):null;
                boolean undo=only!=null&&only.newStack()>0;
                ActionSnackbar.show(activity,message,"去处理",8000,this::openPending,
                        undo?"撤销":null,undo?undoStack(only):null);
            }
        },()->leaders.forEach(inFlightClusters::remove));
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
        return ()->run(()->{store.undoStack(result,activity.stackChangeSource());return true;},done->activity.refreshReview(false));
    }

    int pendingCount(){
        if(pending==null||!pending.valid(activity))return 0;
        pending.filter(activity.currentQuery().groupFilters());
        return pending.remaining();
    }

    void openPending(){
        if(pendingCount()==0||pending.submitting()||!activity.reviewing())return;
        ActionSnackbar.dismiss(activity);
        if(workbench!=null)workbench.detach();
        workbench=new StackConflictWorkbenchDialog(activity,this,store,pending);
        workbench.show();
    }

    Object retain(){
        // No Activity, bitmap or consent dialog is retained. Never resubmit a file task on rotation.
        if(merging!=null&&merging.showing()&&!merging.submitting())return new ReviewSession(pending,merging);
        return pending!=null&&!pending.submitting()?pending:null;
    }

    void resume(){
        if(merging!=null&&merging.showing()&&workbench==null)openMerge();
        else if(pending!=null&&pending.showing()&&workbench==null)openPending();
    }

    void close(){
        ActionSnackbar.dismiss(activity);
        if(workbench!=null)workbench.detach();
        mergeRequest++;
        merging=null;
        workbench=null;
        pending=null;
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
