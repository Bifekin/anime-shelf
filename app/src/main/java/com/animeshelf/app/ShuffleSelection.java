package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.ShuffleSession.Round;
import java.util.*;

/** Session selection. Expansion is explicit, local and always bounded by the retained round. */
final class ShuffleSelection {
    private static final Handler main=new Handler(Looper.getMainLooper());
    static final String EXTRA="shuffleTagScope";
    private static final Map<String,Batch> tickets=new HashMap<>();
    static Batch take(String token){return tickets.remove(token);}

    record Identity(String uri,long modified,long bytes,long stack) {
        static Identity of(MediaItem m){return new Identity(m.uri,m.dateModified,m.size,m.stackId);}
    }

    static final class Batch {
        final Round round;
        final long generation;
        final Map<Long,Identity> items;
        final List<Long> ids;
        Batch(ShuffleSession session,Map<Long,Identity> selected){
            this(session.generation,session.round,new LinkedHashMap<>(selected));
        }
        private Batch(long generation,Round round,Map<Long,Identity> selected){
            this.generation=generation;
            this.round=round;
            items=Collections.unmodifiableMap(selected);
            ids=List.copyOf(items.keySet());
        }
        Batch narrow(List<Long> subset){
            var narrowed=new LinkedHashMap<Long,Identity>();
            for(long id:subset){
                var identity=items.get(id);
                if(identity==null||narrowed.put(id,identity)!=null)throw changed();
            }
            return new Batch(generation,round,narrowed);
        }
        static IllegalStateException changed(){return new IllegalStateException("选区或访问权限已变化，请重新核对");}
        boolean current(Context c){
            return generation==ShuffleHistory.generation(c) && round.source().current();
        }
        List<Long> valid(Context context,List<Long> selected){
            if(!current(context))throw changed();
            var result=new ArrayList<Long>();
            var reader=round.source().window();
            var opts=round.options();
            var stop=new CancellationSignal();
            for(int start=0;start<selected.size();start+=IntegrityLibrary.BATCH){
                int end=Math.min(start+IntegrityLibrary.BATCH,selected.size());
                long[] target=new long[end-start];
                for(int n=start;n<end;n++)target[n-start]=selected.get(n);
                var found=reader.verify(target,opts.favorites(),opts.rating(),ShuffleEdit.NONE,stop);
                for(long id:target){
                    var row=found.get(id);
                    if(row!=null && round.order().position(id)>=0 && Identity.of(row).equals(items.get(id)))result.add(id);
                }
            }
            if(!current(context))throw changed();
            return result;
        }

        void require(Context context,List<Long> part){
            if(valid(context,part).size()!=part.size())throw changed();
        }

        void tags(Activity host){
            var key=UUID.randomUUID().toString();
            tickets.put(key,this);
            main.postDelayed(()->tickets.remove(key),30_000);
            host.startActivityForResult(new Intent(host,TagEditorActivity.class).putExtra(EXTRA,key),
                    TagEditorActivity.REQUEST);
        }
    }

    final ShufflePicks picked=new ShufflePicks();
    private ShuffleGridController attached;
    private java.lang.ref.WeakReference<ShuffleActions> controls=new java.lang.ref.WeakReference<>(null);
    private CancellationSignal checking;
    private long boundSerial=-1;
    private boolean boundBusy;
    private boolean running;
    private Outcome pending;
    private enum Kind { FAVORITE, RATING, ALBUM }
    private record Action(Kind kind,int stars,long album,String name) {}
    // A completion may wait across a rotation or a tab switch. Keep neither the previous
    // projection nor a full batch of URIs alive while the user browses elsewhere.
    private record Outcome(long generation,int total,int completed,List<Long> dirty,String message) {}

    void attach(ShuffleGridController host){
        attached=host;
        boundSerial=-1;
        refresh();
        if(pending!=null)main.post(this::report);
    }
    void detach(ShuffleGridController host){
        if(attached!=host)return;
        attached=null;
        CancellationSignal signal=checking;
        checking=null;
        if(signal!=null)TaskUi.worker.execute(signal::cancel);
    }
    boolean busy(){return running||checking!=null;}
    boolean active(){
        return attached!=null&&attached.interactive()&&!picked.isEmpty()&&attached.session.current(attached.activity);
    }
    boolean hasFolded(){return picked.hasFolded();}
    long expandedStack(){return picked.expandedStack();}
    boolean whole(){return picked.whole();}
    void whole(boolean value){
        if(!active())return;
        picked.whole(value);
        attached.mirrorSelection();
    }
    int expandedSize(){return picked.expandedSize();}
    int size(){return whole()?expandedSize():picked.size();}
    List<Long> ids(){return picked.snapshot();}
    void viewStack(long member){
        if(active())attached.openStack(member);
    }
    void count(android.widget.TextView title){
        SelectionUi.count(title,size(),picked.total());
    }

    void toggle(MediaItem row){
        if(attached==null||!attached.interactive())return;
        var pager=attached.pager;
        var page=pager.page;
        if(!picked.toggle(page.layout,page.revision,row)){
            Ui.toast(attached.activity,"当前范围已变化，请重新选择");
            return;
        }
        if(pager.grid.dragSelectHandler() instanceof SelectionDrag drag){
            if(picked.isEmpty())drag.resetAnchor();
            else drag.tapped(page.local(page.layout.locate(row.id)));
        }
    }
    void toggleAll(){
        if(!active())return;
        var page=attached.pager.page;
        if(picked.size()==page.layout.size)picked.clear();
        else picked.all(page.layout,page.revision,page.rows);
        if(attached.pager.grid.dragSelectHandler() instanceof SelectionDrag drag)drag.resetAnchor();
        attached.mirrorSelection();
    }
    void removeSubmitted(Set<Long> ids){
        if(picked.isEmpty())return;
        if(ids.size()>ShuffleGridWindow.LIMIT){
            picked.clear();
        }else for(long id:ids)picked.remove(id);
    }

    LinearLayout bar(ShuffleGridController host){
        var ui=new ShuffleActions(host.activity,this,host.sourceQuery(),()->{
            if(attached!=host)return;
            picked.clear();
            host.mirrorSelection();
            host.reloadAll();
        });
        controls=new java.lang.ref.WeakReference<>(ui);
        boundSerial=-1;
        var pager=host.pager;
        var grid=pager.grid;
        grid.setSelectOnLongPress(true);
        grid.setOnMediaLongClickListener(null); // SelectionDrag owns the initiating press.
        new SelectionDrag(grid,pager.adapter,()->{
            // In an active drag only mirror the visible rows. Recompute the favorite action
            // and the surrounding navigation once on release, not on every crossed tile.
            if(!pager.adapter.isSelectionMode()||picked.isEmpty()){host.mirrorSelection();return;}
            var selected=pager.adapter.getSelected();
            selected.clear();
            for(var item:pager.adapter.getItems())if(picked.containsKey(item.id))selected.add(item.id);
            grid.recyclerAdapter().setSelectionState(true,selected);
            count(host.activity.findViewById(R.id.title));
            SelectionUi.shuffleScope(ui.top(),this);
        },new SelectionDrag.Positions(){
            public boolean begin(int position,long previous){
                if(host!=attached||!host.interactive()||!host.session.current(host.activity))return false;
                return picked.begin(pager.page.layout,pager.page.revision,previous,pager.adapter.getItem(position));
            }
            public boolean extend(int position){
                return host==attached&&host.interactive()&&picked.extend(pager.adapter.getItem(position).id);
            }
            public void finish(){
                picked.finish(pager.adapter.getItems());
                if(host==attached&&host.interactive())host.mirrorSelection();
            }
        });
        grid.setOnMediaContextRequest((tile,position)->{
            if(host!=attached||!host.interactive()||!host.session.current(host.activity))return;
            var item=pager.adapter.getItem(position);
            if(!picked.containsKey(item.id)){
                picked.clear();
                toggle(item);
                host.mirrorSelection();
            }
            if(active())ui.context(tile);
        });
        return ui.bar();
    }
    LinearLayout top(){return controls.get().top();}
    void refresh(){
        var ui=controls.get();
        if(ui==null||boundSerial==picked.serial()&&boundBusy==busy())return;
        boundSerial=picked.serial();
        boundBusy=busy();
        ui.top().setVisibility(picked.isEmpty()?View.GONE:View.VISIBLE);
        ui.refresh();
    }

    void tags(){checked(batch->batch.tags(attached.activity));}
    void favorite(){checked(batch->submit(batch,new Action(Kind.FAVORITE,0,0,null)));}
    void rating(int stars){
        if(stars>=0&&stars<=5)checked(batch->rating(batch,stars));
    }
    void rating(Batch batch,int stars){
        if(stars>=0&&stars<=5)submit(batch,new Action(Kind.RATING,stars,0,null));
    }
    void album(){
        if(!active())return;
        var host=attached;
        var activity=host.activity;
        long serial=picked.serial();
        TaskUi.loadRead(activity,"读取相册",()->{
            var rows=Models.flattenAlbums(AppDatabase.get(activity).getAlbumDefinitions(false));
            var albums=new ArrayList<Models.Album>();
            for(var album:rows)if(!album.smart)albums.add(album);
            return albums;
        },albums->{
            if(attached!=host||!active()||serial!=picked.serial())return;
            var labels=new ArrayList<String>();
            for(var album:albums)labels.add(TagAndAlbumTools.indent(album.depth)+album.name);
            labels.add("＋ 新建普通相册");
            new GalleryDialogBuilder(activity).setTitle("加入普通相册").setItems(labels.toArray(new String[0]),(d,n)->{
                if(attached!=host||serial!=picked.serial())return;
                if(n==albums.size())TagUi.input(activity,"新建相册","相册名","",name->{
                    if(!name.isEmpty()&&attached==host&&serial==picked.serial())
                        checked(batch->submit(batch,new Action(Kind.ALBUM,0,0,name)));
                });
                else checked(batch->submit(batch,new Action(Kind.ALBUM,0,albums.get(n).id,null)));
            }).show();
        });
    }

    /** UI captures bits and explicitly seen identities. Only the worker builds the authorized
     * list. Untouched rows require an unchanged file revision. Narrow annotation changes are
     * harmless to file identity, and current scope membership is verified for every row. */
    void checked(java.util.function.Consumer<Batch> next){
        if(!active())return;
        var host=attached;
        var session=host.session;
        Round round=session.round;
        long serial=picked.serial();
        var requested=picked.snapshot();
        var seen=picked.identities();
        var signal=new CancellationSignal();
        checking=signal;
        refresh();
        var app=host.activity.getApplicationContext();
        TaskUi.interactionWorker.execute(()->{
            Batch ready=null;
            String error=null;
            try{
                var reader=round.source().window();
                var current=reader.revision(signal);
                var prior=requested.revision.catalog();
                boolean filesCurrent=current.catalog().library()>=0&&prior.library()>=0
                        &&current.catalog().forMask(0)==prior.forMask(0);
                var opts=round.options();
                Map<Long,Identity> verified=new LinkedHashMap<>();
                for(int start=0;start<requested.size();start+=IntegrityLibrary.BATCH){
                    signal.throwIfCanceled();
                    long[] target=new long[Math.min(IntegrityLibrary.BATCH,requested.size()-start)];
                    for(int i=0;i<target.length;i++)target[i]=requested.get(start+i);
                    var found=reader.verify(target,opts.favorites(),opts.rating(),ShuffleEdit.NONE,signal);
                    for(long id:target){
                        var row=found.get(id);
                        if(row==null||row.stackId!=requested.stack(id)||round.order().position(id)<0)continue;
                        var actual=Identity.of(row);
                        var expected=seen.get(id);
                        if(expected==null?!filesCurrent:!expected.equals(actual))continue;
                        verified.put(id,actual);
                    }
                }
                if(!current.equals(reader.revision(signal))||session.generation!=ShuffleHistory.generation(app))
                    throw Batch.changed();
                ready=new Batch(session.generation,round,verified);
            }catch(RuntimeException failed){
                error=SidecarManager.message(failed);
            }
            Batch batch=ready;
            String message=error;
            main.post(()->{
                if(checking!=signal)return;
                checking=null;
                refresh();
                if(host!=attached||serial!=picked.serial()||!active())return;
                if(batch==null){Ui.toast(host.activity,message);return;}
                if(session.round.order()!=round.order()||!batch.current(host.activity)){
                    Ui.toast(host.activity,"范围已更新，请重新核对所选图片");return;
                }
                int skipped=requested.size()-batch.ids.size();
                if(skipped==0){next.accept(batch);return;}
                if(batch.ids.isEmpty()){
                    picked.clear();
                    host.mirrorSelection();
                    Ui.toast(host.activity,"所选 "+skipped+" 张图片已失效，未修改");
                    host.reloadAll();
                    return;
                }
                new GalleryDialogBuilder(host.activity).setTitle("所选图片已变化")
                        .setMessage("已跳过 "+skipped+" 张。只处理仍符合条件的 "+batch.ids.size()+" 张？")
                        .setPositiveButton("继续",(d,n)->{
                            if(attached==host&&serial==picked.serial()&&active()&&batch.current(host.activity))
                                next.accept(batch);
                        })
                        .setNegativeButton("取消",null).show();
            });
        });
    }

    // Confirmed writes continue on the existing serial queue after the screen is detached.
    private void submit(Batch batch,Action action){
        if(!active()||batch.ids.isEmpty()||!batch.current(attached.activity))return;
        Context app=attached.activity.getApplicationContext();
        running=true;
        refresh();
        TaskUi.worker.execute(()->{
            Outcome result;
            try{result=write(app,batch,action);}
            catch(Exception e){result=new Outcome(batch.generation,batch.ids.size(),0,List.of(),
                    "未完成 · "+SidecarManager.message(e));}
            Outcome delivered=result;
            main.post(()->{running=false;pending=delivered;report();});
        });
    }

    private Outcome write(Context app,Batch batch,Action action)throws Exception{
        var db=AppDatabase.get(app);
        var dirty=new ArrayList<Long>();
        int completed=0;
        String message;
        if(action.kind==Kind.ALBUM){
            var ops=new LibraryOps(app);
            long album=action.album;
            int added=0;
            String error=null;
            for(int i=0;i<batch.ids.size();i+=200){
                var part=batch.ids.subList(i,Math.min(i+200,batch.ids.size()));
                try{
                    synchronized(SidecarManager.LOCK){
                        batch.require(app,part);
                        if(album==0)album=db.createAlbum(action.name,null,false,null);
                        added+=ops.addAlbum(album,part,null);
                    }
                    completed+=part.size();
                    if(completed<=ShuffleGridWindow.LIMIT)dirty.addAll(part);
                }catch(Exception failure){error=SidecarManager.message(failure);break;}
            }
            message="加入相册 "+added+" 张，已在相册 "+(completed-added)+" 张"
                    +(error==null?"":"，未完成 "+(batch.ids.size()-completed)+" 张 · "+error);
        }else{
            boolean favorites=action.kind==Kind.FAVORITE;
            Boolean target=favorites?!SelectionUi.allFavorite(db,batch.ids):null;
            var result=BulkMetadataEdit.value(db,batch.ids,favorites?null:action.stars,target,
                    null,db.fileEpoch(),part->batch.require(app,part));
            completed=result.processed();
            if(completed<=ShuffleGridWindow.LIMIT){
                dirty.addAll(result.changed());
                dirty.addAll(result.unchanged());
            }
            message=result.complete()?result.summary():result.message();
            if(!result.changed().isEmpty())try{MetadataQueue.changed(app);}
            catch(RuntimeException error){message+=" · 待保存列表需刷新";}
        }
        return new Outcome(batch.generation,batch.ids.size(),completed,dirty,message);
    }

    private void report(){
        var host=attached;
        if(host==null||pending==null)return;
        Outcome result=pending;
        pending=null;
        if(result.generation!=host.session.generation||!host.session.current(host.activity)){host.reload();return;}
        int n=result.completed;
        if(n==result.total||n>ShuffleGridWindow.LIMIT)picked.clear();
        else for(long id:result.dirty)picked.remove(id);
        host.mirrorSelection();
        if(n==result.total)TaskFeedback.confirmation(host.activity,result.message);
        else Ui.toast(host.activity,result.message);
        if(n>ShuffleGridWindow.LIMIT)host.reloadAll();
        else{
            host.session.dirty.addAll(result.dirty);
            host.reload();
        }
    }
}
