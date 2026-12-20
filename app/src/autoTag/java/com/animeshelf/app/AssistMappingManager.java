package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import java.util.*;
import com.animeshelf.app.MappingStore.*;

/** In-memory visit state. A save may outlive a configuration change, never a second write. */
final class AssistMappingManager {
    static final String SORT_CATEGORY="assistMapping";
    static final String[] SORT_KEYS={"tag","count","feature"};
    static final String[] SORT_LABELS={"图库标签名称","模型特征数量","模型特征名称"};

    static void open(Activity activity,AssistStore store,Runnable ignored){
        Intent intent=AssistMappingActivity.intent(activity,store==null?AssistEngine.selected(activity):store.engine);
        if(activity instanceof AssistActivity origin){
            if(store!=null&&store==origin.currentStore()){
                intent.putExtra("selection",origin.getIntent().getStringExtra("selection"));
                intent.putExtra("libraryEpoch",store.library.fileEpoch());
            }
            activity.startActivityForResult(intent,AssistActivity.MAPPING);
        }else activity.startActivity(intent);
    }

    static final class Page {
        final boolean groups;
        int type,source,offset,position;
        boolean multi,ignored,selecting,ascending=true,batch,batchAscending;
        boolean changedOnly,changedAscending;
        String batchSort="hits",changedSort="changed";
        String text="",sort,anchor;
        final Set<Long> folded=new HashSet<>();
        final LinkedHashSet<String> selected=new LinkedHashSet<>();
        Target adding,detail;
        Page(boolean groups){
            this.groups=groups;
            sort=groups?"tag":"feature";
            source=groups?1:0;
        }
        MappingIndex.Query query(){
            return new MappingIndex.Query(text,type,source,multi,ignored,
                    batch?batchSort:changedOnly?changedSort:sort,batch?batchAscending:changedOnly?changedAscending:ascending);
        }
        void clear(){selected.clear();selecting=false;}
    }

    final Page library=new Page(true),features=new Page(false);
    final Deque<Page> trail=new ArrayDeque<>();
    final AssistStore store;
    final MappingStore mappings;
    final Handler main=new Handler(Looper.getMainLooper());
    Page page=library;
    MappingIndex index;
    Snapshot snapshot;
    boolean busy,reading,changed,created;
    String error,notice;
    List<Change> undo=List.of();
    boolean undoKeepsTag;
    AssistMappingActivity screen;

    AssistMappingManager(AssistStore store){
        this.store=store;
        mappings=new MappingStore(store);
    }

    void push(Page next){trail.push(page);page=next;}

    void load(){
        if(busy)return;
        reading=true;
        busy=true;
        error=null;
        MappingIndex prior=index;
        TaskUi.interactionWorker.execute(()->{
            try{
                var data=mappings.snapshot();
                var next=prior==null?new MappingIndex(store.library.context(),store,data):new MappingIndex(prior,data);
                main.post(()->publish(data,next));
            }catch(Exception e){main.post(()->failure(e));}
        });
    }

    void commit(List<Change> edits,String name,boolean reverting,String action){
        if(busy||edits.isEmpty())return;
        busy=true;
        var previous=index;
        if(screen!=null)screen.showBusy();
        TaskUi.worker.execute(()->{
            Result result;
            try{result=mappings.save(edits,name);}
            catch(Exception e){main.post(()->failure(e));return;}
            main.post(()->{
                if(result.undo().isEmpty()){
                    busy=false;
                    notice="关联未变化";
                    if(screen!=null)screen.updated();
                    return;
                }
                changed=true;
                boolean kept=reverting&&undoKeepsTag;
                undo=reverting?List.of():result.undo();
                undoKeepsTag=result.created()!=null;
                if(result.created()!=null){
                    created=true;
                    var context=store.library.context();
                    context.sendBroadcast(new Intent(context.getPackageName()+".FILES_CHANGED")
                            .setPackage(context.getPackageName()));
                    if(page.adding!=null)page.adding=result.created();
                }
                for(Change delta:result.undo()){
                    for(Page p:List.of(library,features,page))p.selected.remove(delta.key());
                    for(Page p:trail)p.selected.remove(delta.key());
                }
                for(Page p:List.of(library,features,page))if(p.selected.isEmpty())p.selecting=false;
                for(Page p:trail)if(p.selected.isEmpty())p.selecting=false;
                notice=action+" "+result.undo().size()+" 项"+(kept?"，新建的图库标签已保留":"");
                if(screen!=null)screen.reportChanges();
                TaskUi.presentationWorker.execute(()->{
                    try{
                        var next=new MappingIndex(previous,result.snapshot(),result.undo());
                        main.post(()->publish(result.snapshot(),next));
                    }catch(Exception error){
                        main.post(()->{index=null;failure(error);});
                    }
                });
            });
        });
    }

    private void publish(Snapshot data,MappingIndex next){
        snapshot=data;index=next;busy=reading=false;error=null;
        if(screen!=null)screen.updated();
    }

    private void failure(Exception e){
        error=SidecarManager.message(e);
        busy=reading=false;
        if(screen!=null)screen.updated();
    }
}
