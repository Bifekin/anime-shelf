package com.animeshelf.app;

import android.app.AlertDialog;
import android.view.View;
import android.widget.*;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.AssistRank.Row;
import com.animeshelf.app.AssistStore.Confirmation;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** One review surface per activity. Retained state stores keys and decisions, never views. */
final class AssistWorkflow {
    record Target(long id,String label){}
    private record Binding(String feature,long tag){}
    record MappingChange(String key,Confirmation before,Confirmation remaining){}
    static final class Route {
        final String group;
        final List<String> keys;
        final Map<String,Row> frozen=new HashMap<>();
        int source;
        final Set<String> confirmed=new HashSet<>(),skipped=new HashSet<>();
        int at;
        Route(String name,List<String> keys){this.group=name;this.keys=keys;}
    }
    static final class Memory {
        final Map<String,Route> resumes=new HashMap<>();
        final Map<String,Target> mapped=new HashMap<>();
        final Map<String,Binding> bindings=new HashMap<>();
        final Map<String,Set<Long>> excluded=new HashMap<>();
        final Set<String> shortcuts=new HashSet<>();
        // Route.confirmed counts a single run. Remember the actual decision across rechecks
        // without retaining removed batches or marking shortcuts and replacement drafts.
        final Set<Confirmation> quickConfirmed=Collections.newSetFromMap(new WeakHashMap<>());
        final Map<String,AssistCheckSelection> edits=new LinkedHashMap<>();
        Route open;
        String single;
        int singleSource;
        boolean edited;
    }
    final AssistActivity a;
    final AssistStateHolder state;
    final AssistReviewController review;
    final Memory memory;
    private final AssistPending pending;
    private final Map<String,Row> candidates=new HashMap<>();
    private AssistRank.Result indexed;
    private AssistReviewPane pane;
    private volatile int generation;
    private boolean disposed,paused,navigationReady,inputPaused;
    private Prepared prefetched;
    private record Prepared(String key,AssistSelectionIndex index,AssistStore.ReviewImages found,AssistRecommendationCache.ReviewRevision revision){}

    AssistWorkflow(AssistActivity a,AssistStateHolder state,AssistReviewController review){
        this.a=a;this.state=state;this.review=review;
        memory=state.flow;
        pending=new AssistPending(this);
    }

    void pending(){pending.show();}
    void retrySave(){state.draftQueue.retry();}
    void batch(String group,List<Row> rows){pending.batch(group,rows,false);}
    boolean adding(){return pending.adding();}
    Set<String> unconfirmedKeys(){return pending.unconfirmedKeys();}
    boolean quickAdded(Row row){return memory.shortcuts.contains(row.key())&&state.staged.containsKey(row.key());}
    void shortcut(Row row,boolean remove){
        if(remove==quickAdded(row))shortcut(row);
    }
    void shortcut(Row row){
        if(quickAdded(row)){
            if(pending.adding()){Ui.toast(a,"正在加入推荐，请稍候");return;}
            state.staged.remove(row.key());
            memory.shortcuts.remove(row.key());
            changed();
        }else if(state.staged.containsKey(row.key()))edit(row.key());
        else pending.batch(row.title,List.of(row),true);
    }
    void afterApplied(Set<String> keys){
        memory.shortcuts.retainAll(state.staged.keySet());
        if(keys.isEmpty()||memory.edits.isEmpty()&&memory.resumes.isEmpty())return;
        // A newly linked feature and its destination can have different candidate keys.
        Set<String> applied=new HashSet<>(keys);
        memory.mapped.forEach((key,target)->{
            Row row=resolve(key);
            if(row!=null&&keys.contains(AssistRank.rowKey(target.id,row.feature)))applied.add(key);
        });
        memory.edits.entrySet().removeIf(e->applied.contains(e.getKey())&&!e.getValue().manual);
        memory.resumes.values().removeIf(route->!Collections.disjoint(applied,route.keys));
    }
    void resetScope(){
        destroy();
        memory.excluded.clear();memory.mapped.clear();memory.bindings.clear();memory.edits.clear();memory.resumes.clear();
        memory.open=null;memory.single=null;memory.shortcuts.clear();memory.quickConfirmed.clear();
        disposed=false;
    }
    void changed(){
        a.persistReviewDraft();
        if(active())a.updatePending();else a.render();
    }

    // Compute off the UI thread using the same explicit + inferred links as the ranker.
    // One target can contain several feature sources. Retain each still valid decision.
    static List<MappingChange> mappingChanges(Map<String,Confirmation> staged,Map<String,Long> links,
                                               BooleanSupplier cancelled){
        if(staged.isEmpty())return List.of();
        List<MappingChange> changes=new ArrayList<>();
        for(var entry:staged.entrySet()){
            Confirmation c=entry.getValue();
            if(!c.tracked||c.tag<=0||AssistRank.ratingFeature(c.feature)!=null)continue;
            List<MediaItem> keep=null;
            for(int i=0;i<c.images.size();i++){
                if(i%256==0&&cancelled.getAsBoolean())return List.of();
                MediaItem image=c.images.get(i);
                String source=c.source(image.id);
                if(source!=null&&links.getOrDefault(source,0L)!=c.tag){
                    if(keep==null)keep=new ArrayList<>(c.images.subList(0,i));
                }else if(keep!=null)keep.add(image);
            }
            if(keep!=null)changes.add(new MappingChange(entry.getKey(),c,keep.isEmpty()?null:subset(c,keep)));
        }
        return changes;
    }

    void reconcileMappings(Map<String,Long> links,List<MappingChange> changes){
        int removed=0,edits=0;
        for(var change:changes){
            String key=change.key();
            Confirmation old=change.before(),remaining=change.remaining();
            if(state.staged.get(key)!=old)continue;
            boolean confirmed=memory.quickConfirmed.remove(old);
            removed+=old.images.size();
            if(remaining==null){
                state.staged.remove(key);
                memory.shortcuts.remove(key);
                for(var route:memory.resumes.values())route.confirmed.remove(key);
            }else{
                removed-=remaining.images.size();
                state.staged.put(key,remaining);
                if(confirmed)memory.quickConfirmed.add(remaining);
            }
        }
        // New features and artists keep a feature-based row key across target changes.
        // A manual pick made for A must never be seeded into the grid for B.
        for(var it=memory.bindings.entrySet().iterator();it.hasNext();){
            var entry=it.next();
            Binding bound=entry.getValue();
            if(links.getOrDefault(bound.feature(),0L)==bound.tag())continue;
            String key=entry.getKey();
            var selection=memory.edits.remove(key);
            if(selection!=null&&selection.manual)edits++;
            memory.mapped.remove(key);
            memory.excluded.remove(key);
            for(var route:memory.resumes.values()){
                route.frozen.remove(key);
                route.confirmed.remove(key);
            }
            it.remove();
        }
        if(removed>0)a.persistReviewDraft();
        if(removed>0||edits>0)Ui.toast(a,"映射已变化，"+(removed>0?"移出 "+removed+" 条待应用标注":"")
                +(removed>0&&edits>0?"，":"")+(edits>0?edits+" 项手选失效":"")+"，请重新核对");
    }

    private void index(){
        if(indexed==a.currentResult())return;
        candidates.clear();
        indexed=a.currentResult();
        for(var group:List.of(indexed.known,indexed.novel,indexed.characters,indexed.artists,indexed.ratings))
            for(Row row:group)candidates.put(row.key(),row);
    }
    Row resolve(String key){
        index();
        Row row=candidates.get(key);
        Target mapped=memory.mapped.get(key);
        if(row==null&&mapped!=null){
            for(Row r:candidates.values())if(r.tag==mapped.id&&r.feature!=null&&
                    AssistRank.rowKey(0,r.feature).equals(key))return r;
        }
        return row;
    }
    void edit(String key){
        Row row=resolve(key);
        Confirmation c=state.staged.get(key);
        if(c==null)return;
        if(row==null||row.tag!=c.tag){
            Ui.toast(a,"该候选或映射已变化，请移出后重新核对");return;
        }
        // Editing the pending list always shows the entire decision, even if home is filtered.
        review.chooseKnown(row,AssistHomeState.ANY_SOURCE);
    }
    void start(String group,List<Row> rows,boolean recheck){
        if(!a.requireRecommendations()||reviewing())return;
        ArrayList<String> keys=new ArrayList<>();
        for(Row row:rows){
            Confirmation prior=state.staged.get(row.key());
            boolean checked=prior!=null&&(state.home.source==0||
                    prior.images.stream().anyMatch(image->row.scores.containsKey(image.id)));
            if(recheck==checked)keys.add(row.key());
        }
        if(keys.isEmpty()){Ui.toast(a,"当前分组没有可核对的项目");return;}
        Route route=new Route(group,List.copyOf(keys));
        route.source=state.home.source;
        Route old=memory.resumes.get(group);
        int pos=old==null||old.source!=route.source||old.at>=old.keys.size()?-1:keys.indexOf(old.keys.get(old.at));
        if(pos>=0&&(pos>0||old.at>0)){
            Row previous=resolve(keys.get(pos));
            new GalleryDialogBuilder(a).setTitle(group+" · "+keys.size()+" 项")
                    .setMessage(previous==null?"上次停在第 "+(pos+1)+" 项":"上次停在「"+previous.title+"」")
                    .setNegativeButton("从头开始",(d,w)->enter(route))
                    .setPositiveButton("继续",(d,w)->{
                        if(keys.equals(old.keys))enter(old);
                        else {route.at=pos;enter(route);}
                    }).show();
        }else enter(route);
    }
    private void enter(Route route){
        if(reviewing()||!a.requireRecommendations())return;
        route.frozen.clear();
        if(route.source==0){
            for(String key:route.keys){
                Row frozen=resolve(key);
                if(frozen!=null)route.frozen.put(key,frozen);
            }
        }else for(Row shown:a.filteredRows())route.frozen.put(shown.key(),shown);
        memory.open=route;
        memory.resumes.put(route.group,route);
        showCurrent();
    }
    private void ensureQuickPane(){
        if(active()&&pane==null){
            pane=new AssistReviewPane(this,new AssistDialogs.Navigator(),null);
            pane.startLoading(memory.open.group);
        }
    }
    boolean active(){return memory.open!=null;}
    int sourceFilter(){return active()?memory.open.source:memory.singleSource;}
    boolean reviewing(){return active()||memory.single!=null||pane!=null;}
    private String currentKey(){return active()?memory.open.keys.get(memory.open.at):memory.single;}
    void remember(){if(pane!=null)pane.remember();}
    // A short task switch can pause and resume without ever stopping the Activity.
    // Suspend input independently of the background read generation in that case.
    void pauseInput(){
        inputPaused=true;
        if(active()&&pane!=null)pane.suspendNavigation();
    }
    void resumeInput(){
        if(!inputPaused||disposed)return;
        inputPaused=false;
        if(!paused&&active()&&pane!=null&&navigationReady)pane.restoreNavigation();
    }
    private boolean canNavigate(){
        return active()&&navigationReady&&!inputPaused&&!paused&&!disposed&&pane!=null
                &&pane.sheet.navigation.top(pane.sheet.dialog);
    }
    void pause(){pending.cancel();remember();paused=true;generation++;prefetched=null;}
    void destroy(){
        disposed=true;generation++;prefetched=null;
        pending.cancel();
        if(pane!=null){
            pane.remember();
            pane.sheet.navigation.closed=null;
            pane.sheet.navigation.close();
            pane=null;
        }
    }
    boolean back(){
        if(pane==null){
            if(!active())return false;
            closed();return true;
        }
        pane.sheet.navigation.back();return true;
    }

    void loaded(){
        if(disposed)return;
        paused=false;
        if(active()||memory.single!=null){
            if(pane==null||pane.index!=a.index()||pane.loading){
                if(pane!=null)pane.remember();
                showCurrent();
            }
        }
    }
    void invalidated(){
        pending.cancel();
        navigationReady=false;
        generation++;prefetched=null;
        if(pane!=null){pane.remember();pane.loading("正在核对图片范围…");}
    }
    void closed(){
        if(disposed)return;
        remember();generation++;prefetched=null;pane=null;
        boolean refresh=memory.edited,quick=active();
        var single=memory.edits.get(memory.single);
        navigationReady=false;
        memory.edited=false;
        if(memory.open!=null)memory.open.frozen.clear();
        memory.single=null;memory.open=null;
        memory.edits.values().removeIf(e->!e.manual);
        memory.bindings.keySet().removeIf(key->!memory.edits.containsKey(key)&&!memory.mapped.containsKey(key));
        if(refresh){a.reportChange();a.refresh();}
        else if(quick||single!=null&&single.manual)a.render();
    }
    private void finish(){
        Route route=memory.open;
        if(route==null)return;
        memory.resumes.remove(route.group);
        if(pane!=null)pane.sheet.navigation.close();else closed();
        String summary="已加入 "+route.confirmed.size()+" 项，跳过 "+route.skipped.size()+" 项";
        if(!state.staged.isEmpty()&&!ActionSnackbar.active(a))
            ActionSnackbar.show(a,summary,"查看待应用",ActionSnackbar.DEFAULT_DURATION_MS,this::pending);
        else TaskFeedback.confirmation(a,summary);
    }
    void move(int step,boolean confirmed){
        if(!canNavigate())return;
        Route route=memory.open;
        if(step<0&&route.at==0)return;
        navigationReady=false;
        remember();
        if(pane!=null&&pane.check!=null&&!pane.check.manual&&memory.edits.size()>8){
            var list=memory.edits.entrySet().iterator();
            while(list.hasNext()){
                var entry=list.next();
                if(!entry.getValue().manual&&entry.getValue()!=pane.check){list.remove();break;}
            }
        }
        if(step<0)route.at--;
        else{
            String key=currentKey();
            if(confirmed){route.confirmed.add(key);route.skipped.remove(key);}
            else if(!route.confirmed.contains(key))route.skipped.add(key);
            route.at++;
        }
        if(route.at>=route.keys.size()){finish();return;}
        showCurrent();
    }
    void readFailed(){
        if(disposed)return;
        paused=false;
        ensureQuickPane();
        navigationReady=active();
        if(pane!=null)pane.failed("请重新读取推荐");
    }
    void retry(){
        if(disposed)return;
        if(!a.recommendationsReady())a.refresh();else showCurrent();
    }
    private void showCurrent(){
        if(paused||disposed||!active()&&memory.single==null)return;
        navigationReady=false;
        int ticket=++generation;
        Prepared ready=prefetched;prefetched=null;
        ensureQuickPane();
        String key=currentKey();
        Row live=resolve(key);
        // Only an explicit action may move the cursor, including after a refresh or a back step.
        if(live==null||state.ignored.containsKey(key)||state.ignored.containsKey(live.key())){
            if(active())unavailable(live==null?"候选已变化，请重试或查看下一项":"此候选已忽略");
            else if(pane!=null)pane.sheet.navigation.close();
            else closed();
            return;
        }
        int source=sourceFilter();
        Row item=active()?memory.open.frozen.getOrDefault(key,live):live;
        Target target=memory.mapped.getOrDefault(key,new Target(item.tag,item.title));
        AssistSelectionIndex index=a.index();
        AssistStore store=a.currentStore();
        AssistCheckSelection choice=memory.edits.get(key);
        Confirmation prior=state.staged.get(AssistRank.rowKey(target.id,item.feature));
        Set<Long> retained=source==0?extras(choice,prior):Set.of();
        if(pane!=null)pane.preparing(target.label);

        TaskUi.interactionWorker.execute(()->{
            if(ticket!=generation)return;
            try{
                Row scoped=source==0?item:live.filtered(source);
                if(scoped==null){
                    a.runOnUiThread(()->{
                        if(!current(ticket,index))return;
                        if(active())unavailable("该来源已无可核对图片");
                        else if(pane!=null)pane.sheet.navigation.close();
                        else closed();
                    });
                    return;
                }
                Prepared result=ready!=null&&ready.index==index&&ready.key.equals(key)&&retained.isEmpty()
                        &&ready.revision.equals(AssistRecommendationCache.reviewRevision(store))
                        ?ready:prepare(store,index,key,scoped,target,retained);
                if(scoped!=live)result.found.eligible().removeIf(m->!live.scores.containsKey(m.id)&&!retained.contains(m.id));
                a.runOnUiThread(()->{
                    if(!current(ticket,index))return;
                    if(!valid(result,store)){a.refresh();return;}
                    bind(scoped,target,result.found,new AssistDialogs.Navigator());
                });
            }catch(Exception error){
                a.runOnUiThread(()->{
                    if(!current(ticket,index))return;
                    navigationReady=active();
                    if(pane!=null)pane.failed(SidecarManager.message(error));
                    else {closed();Ui.toast(a,SidecarManager.message(error));}
                });
            }
        });
    }
    private void unavailable(String message){
        navigationReady=true;
        pane.unavailable(message);
    }
    private boolean current(int ticket,AssistSelectionIndex index){
        return !disposed&&a.alive()&&!paused&&ticket==generation&&index==a.index();
    }
    private static boolean valid(Prepared ready,AssistStore store){
        return ready.revision.sameVisibility(store);
    }
    static Set<Long> extras(AssistCheckSelection choice,Confirmation prior){
        Set<Long> extra=new LinkedHashSet<>();
        if(choice!=null)extra.addAll(choice.extras);
        if(prior!=null)for(MediaItem image:prior.images)extra.add(image.id);
        return extra;
    }
    private static Prepared prepare(AssistStore store,AssistSelectionIndex index,String key,Row row,Target target,Set<Long> extras){
        var revision=AssistRecommendationCache.reviewRevision(store);
        List<MediaItem> images=index.candidates(row,extras);
        AssistStore.ReviewImages found=store.reviewImages(images,target.id,row.tag>0||row.feature==null?null:row.feature.key(),done->{});
        return new Prepared(key,index,found,revision);
    }
    private void warmNext(){
        Route route=memory.open;
        if(route==null||route.at+1>=route.keys.size()||paused||!PerformanceBudget.allowWarmup())return;
        String key=route.keys.get(route.at+1);
        Row row=route.frozen.get(key);
        if(row==null||row.scores.size()>1000||memory.mapped.containsKey(key)||memory.edits.containsKey(key)
                ||state.staged.containsKey(key))return;
        int ticket=generation;
        AssistSelectionIndex index=a.index();
        AssistStore store=a.currentStore();
        TaskUi.presentationWorker.execute(()->{
            if(ticket!=generation||PerformanceBudget.refresh(a.getApplicationContext())||!PerformanceBudget.allowWarmup())return;
            try{
                Prepared next=prepare(store,index,key,row,new Target(row.tag,row.title),Set.of());
                a.runOnUiThread(()->{if(current(ticket,index))prefetched=next;});
            }catch(RuntimeException ignored){ /* Normal open will check and report any error. */ }
        });
    }

    void fromPreview(Row row,AssistImageSheet sheet){
        if(disposed||paused||!a.requireRecommendations()||reviewing())return;
        var anchor=sheet.grid.anchor();
        var edit=memory.edits.computeIfAbsent(row.key(),k->new AssistCheckSelection());
        edit.order=AssistCheckSelection.HIGH_FIRST;
        if(anchor!=null){edit.anchor=anchor.id();edit.offset=anchor.offset();}
        pane=new AssistReviewPane(this,sheet.navigation,sheet);
        detail(row,0,row.title,new AssistStore.ReviewImages(new ArrayList<>(sheet.images),Set.of()),sheet.navigation,null);
    }

    void detail(Row row,long id,String label,AssistStore.ReviewImages found,AssistDialogs.Navigator nav,Set<Long> restored){
        detail(row,id,label,found,nav,restored,0);
    }
    void detail(Row row,long id,String label,AssistStore.ReviewImages found,AssistDialogs.Navigator nav,Set<Long> restored,int source){
        // A delayed individual read must not replace the current quick review or a newer sheet.
        if(disposed||paused||active()||memory.single!=null||pane!=null&&pane.sheet.navigation!=nav)return;
        String key=row.key();
        memory.single=key;
        memory.singleSource=source;
        Target target=new Target(id,label);
        if(id!=row.tag)memory.mapped.put(key,target);
        if(restored!=null){
            var edit=new AssistCheckSelection();
            edit.initialized=true;edit.selected.addAll(restored);
            memory.edits.put(key,edit);
        }
        bind(row,target,found,nav);
    }

    private void bind(Row row,Target target,AssistStore.ReviewImages found,AssistDialogs.Navigator nav){
        String key=currentKey();
        if(found.eligible().isEmpty()&&active()){
            unavailable("当前候选没有可核对的图片，请重试或查看下一项");
            return;
        }
        if(row.feature!=null&&AssistRank.linkable(row.feature)&&(row.tag==0||AssistRank.artist(row.feature)))
            memory.bindings.put(key,new Binding(row.feature.key(),target.id()));
        var edit=memory.edits.computeIfAbsent(key,k->{
            var draft=new AssistCheckSelection();
            draft.order=a.getSharedPreferences("assist",0).getInt(active()?"quickOrder":"detailOrder",
                    active()?AssistCheckSelection.LOW_FIRST:AssistCheckSelection.HIGH_FIRST);
            return draft;
        });
        String stage=AssistRank.rowKey(target.id,row.feature);
        Confirmation prior=state.staged.get(stage);
        Set<Long> guard=memory.excluded.get(target.id>0?"t"+target.id:stage);
        if(prior!=null&&target.id()!=row.tag&&edit.initialized){
            // A second model feature can map into an existing decision. Preserve its selected
            // media on the first join, unless the user explicitly excluded them here.
            if(!edit.joined)for(MediaItem image:prior.images)if(!edit.excluded.contains(image.id))
                edit.selected.add(image.id);
            edit.joined=true;
        }
        edit.seed(found.eligible(),row,prior,guard,sourceFilter());
        String draftKey=review.reviewKey(stage,target.label());
        String token=state.reviewDrafts.getString(draftKey);
        if(token!=null){
            state.reviewDrafts.remove(draftKey);
            try{edit.viewer(SelectionStore.read(a,token),found.eligible());}
            catch(java.io.IOException lost){Ui.toast(a,"大图核对选择已失效");}
        }
        if(pane==null)pane=new AssistReviewPane(this,nav,null);
        pane.bind(row,target,found,edit);
        navigationReady=active();
        if(active())warmNext();
    }
    void linked(Target tag){
        if(pane==null)return;
        pane.remember();
        memory.mapped.put(currentKey(),tag);
        memory.bindings.put(currentKey(),new Binding(pane.row.feature.key(),tag.id()));
        memory.edited=true;
        a.reportChange();
        showCurrent();
    }

    static Confirmation subset(Confirmation c,List<MediaItem> keep){
        Map<Long,String> sources=null;
        if(c.tracked){
            sources=new HashMap<>();
            for(MediaItem image:keep){
                String key=c.sources.get(image.id);
                if(key!=null)sources.put(image.id,key);
            }
        }
        return new Confirmation(c.tag,c.feature,c.name,List.copyOf(keep),c.updateMapping,sources,c.marksFor(keep));
    }
    void exclude(Row row,List<MediaItem> removed){
        Set<Long> ids=new HashSet<>();
        for(MediaItem item:removed)ids.add(item.id);
        String target=row.tag>0?"t"+row.tag:row.key();
        memory.excluded.computeIfAbsent(target,k->new HashSet<>()).addAll(ids);
        for(String key:List.copyOf(state.staged.keySet())){
            Confirmation prior=state.staged.get(key);
            if(!key.equals(row.key())&&(row.tag==0||prior.tag!=row.tag))continue;
            List<MediaItem> keep=new ArrayList<>();
            for(MediaItem image:prior.images)if(!ids.contains(image.id))keep.add(image);
            if(keep.isEmpty())state.staged.remove(key);
            else if(keep.size()!=prior.images.size())state.staged.put(key,subset(prior,keep));
        }
        memory.edits.remove(row.key());
        a.persistReviewDraft();
    }
    void confirm(AssistReviewPane view){
        if(pane!=view||view.loading||paused||inputPaused||disposed||active()&&!canNavigate()||!a.requireRecommendations())return;
        Row row=view.row;
        Target target=view.target;
        long tag=target.id();
        String key=AssistRank.rowKey(tag,row.feature);
        String exclusionKey=tag>0?"t"+tag:key;
        AssistCheckSelection check=view.check;
        Set<Long> blocked=memory.excluded.computeIfAbsent(exclusionKey,k->new HashSet<>());
        blocked.removeAll(check.selected);
        blocked.addAll(check.excluded);
        List<MediaItem> selected=view.sheet.pickedNew();
        Map<Long,String> sources=new HashMap<>();
        LinkedHashMap<Long,MediaItem> keep=new LinkedHashMap<>();
        Confirmation prev=state.staged.get(key);
        byte[] marks=new byte[(prev==null?0:prev.images.size())+selected.size()];
        if(prev!=null&&prev.tag==tag){
            Set<Long> shown=new HashSet<>();
            for(MediaItem image:view.sheet.images)shown.add(image.id);
            for(int i=0;i<prev.images.size();i++){
                MediaItem image=prev.images.get(i);
                if(shown.contains(image.id)||blocked.contains(image.id))continue;
                marks[keep.size()]=prev.decision(i);
                keep.put(image.id,image);
                if(prev.sources.containsKey(image.id))sources.put(image.id,prev.sources.get(image.id));
            }
        }
        for(MediaItem image:selected){
            if(blocked.contains(image.id))continue;
            String source=row.scores.source(image.id);
            // An example or an added stack sibling has no implicit model feature.
            if(row.scores.fit(image.id)>=0&&(source==null||sourceFilter()==AssistHomeState.PERSONAL)){
                marks[keep.size()]=Confirmation.PERSONAL;
                source=null;
            }else if(source==null&&prev!=null)source=prev.sources.get(image.id);
            keep.put(image.id,image);
            if(source!=null)sources.put(image.id,source);
        }
        boolean rating=AssistRank.ratingCandidate(row.feature);
        String kind=row.feature!=null&&(rating||AssistRank.artist(row.feature))?row.feature.key():null;
        if(keep.isEmpty()){
            if(prev==null)Ui.toast(a,check.selected.isEmpty()?"未选择新图片":"所选图片均已有此标签");
            state.staged.remove(key);
            if(active())memory.open.confirmed.remove(currentKey());
        }else{
            Confirmation decision=new Confirmation(tag,kind,target.label,List.copyOf(keep.values()),false,sources,
                    Arrays.copyOf(marks,keep.size()));
            state.staged.put(key,decision);
            if(active())memory.quickConfirmed.add(decision);
        }
        memory.shortcuts.remove(key);
        check.manual=false;
        check.excluded.retainAll(blocked);
        changed();
        if(active())move(1,!keep.isEmpty());
        else view.sheet.navigation.close();
    }
}
