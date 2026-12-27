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

/** An explicit media selection. No stack expansion, selection file or implicit all-items action. */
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
            generation=session.generation;
            round=session.round;
            items=new LinkedHashMap<>(selected);
            ids=List.copyOf(items.keySet());
        }
        private Batch(Batch parent,List<Long> subset){
            generation=parent.generation;
            round=parent.round;
            items=parent.items;
            ids=List.copyOf(subset);
        }
        Batch narrow(List<Long> subset){
            if(!new HashSet<>(ids).containsAll(subset))throw changed();
            return new Batch(this,subset);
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

    final Map<Long,Identity> picked=new LinkedHashMap<>();
    private ShuffleGridActivity attached;
    private boolean running;
    private Outcome pending;
    private enum Kind { FAVORITE, RATING, TAG, ALBUM }
    private record Action(Kind kind,int stars,long album,String name) {}
    private record Outcome(Action action,Batch original,List<Long> valid,List<Long> completed,String message) {}

    void attach(ShuffleGridActivity activity){
        attached=activity;
        if(pending!=null)main.post(this::report);
    }
    void detach(ShuffleGridActivity activity){if(attached==activity)attached=null;}
    boolean busy(){return running;}
    void toggle(MediaItem row){
        if(picked.remove(row.id)==null)picked.put(row.id,Identity.of(row));
    }

    LinearLayout bar(ShuffleGridActivity host){
        var bar=new LinearLayout(host);
        bar.setGravity(android.view.Gravity.CENTER);
        int edge=Ui.dp(host,4);
        bar.setPadding(edge,0,edge,0);
        bar.setBackground(Ui.roundRect(GalleryPalette.toolbar(host),Ui.dp(host,8)));
        bar.setElevation(edge);
        String[] labels={"收藏或取消收藏","评分","编辑标签","加入普通相册"};
        String[] icons={"favoriteAction","ratingAction","tag","album"};
        int[] ids={R.id.btnFav,R.id.btnRating,R.id.btnTag,R.id.btnAddAlbum};
        for(int i=0;i<ids.length;i++){
            int index=i;
            var button=SelectionUi.button(host,icons[i],labels[i]);
            button.setId(ids[i]);
            button.setOnClickListener(v->start(host,Kind.values()[index]));
            bar.addView(button,Ui.lp(Ui.dp(host,52),Ui.dp(host,48)));
        }
        return bar;
    }

    private void start(ShuffleGridActivity a,Kind kind){
        if(attached!=a||!a.interactive()||picked.isEmpty())return;
        var batch=new Batch(a.session,picked);
        switch(kind){
            case RATING -> new GalleryDialogBuilder(a).setTitle("评分 · "+picked.size()+" 张")
                    .setItems(new String[]{"清除评分","★","★★","★★★","★★★★","★★★★★"},
                            (d,n)->submit(batch,new Action(kind,n,0,null))).show();
            case ALBUM -> TaskUi.loadRead(a,"读取相册",()->{
                var rows=Models.flattenAlbums(AppDatabase.get(a).getAlbumDefinitions(false));
                var albums=new ArrayList<Models.Album>();
                for(var album:rows)if(!album.smart)albums.add(album);
                return albums;
            },albums->{
                if(a!=attached)return;
                var labels=new ArrayList<String>();
                for(var album:albums)labels.add(TagAndAlbumTools.indent(album.depth)+album.name);
                labels.add("＋ 新建普通相册");
                new GalleryDialogBuilder(a).setTitle("加入普通相册").setItems(labels.toArray(new String[0]),(d,n)->{
                    if(n==albums.size())TagUi.input(a,"新建相册","相册名","",name->{
                        if(!name.isEmpty())submit(batch,new Action(kind,0,0,name));
                    });
                    else submit(batch,new Action(kind,0,albums.get(n).id,null));
                }).show();
            });
            default -> submit(batch,new Action(kind,0,0,null));
        }
    }

    // Confirmed writes run on the existing serial queue even if the page is recreated.
    private void submit(Batch batch,Action action){
        if(running||attached==null||batch.ids.isEmpty()||!batch.current(attached))return;
        Context app=attached.getApplicationContext();
        running=true;
        refresh();
        TaskUi.worker.execute(()->{
            Outcome result;
            try{
                List<Long> valid=batch.valid(app,batch.ids);
                if(valid.size()!=batch.ids.size()||action.kind==Kind.TAG)
                    result=new Outcome(action,batch,valid,List.of(),null);
                else result=write(app,batch,action);
            }catch(Exception e){
                result=new Outcome(action,batch,List.of(),List.of(),"未完成 · "+SidecarManager.message(e));
            }
            Outcome delivered=result;
            main.post(()->{running=false;pending=delivered;report();});
        });
    }

    private Outcome write(Context app,Batch batch,Action action)throws Exception{
        var db=AppDatabase.get(app);
        var complete=new ArrayList<Long>();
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
                    complete.addAll(part);
                }catch(Exception failure){error=SidecarManager.message(failure);break;}
            }
            message="加入相册 "+added+" 张，已在相册 "+(complete.size()-added)+" 张"
                    +(error==null?"":"，未完成 "+(batch.ids.size()-complete.size())+" 张 · "+error);
        }else{
            boolean favorites=action.kind==Kind.FAVORITE;
            Boolean target=favorites?!SelectionUi.allFavorite(db,batch.ids):null;
            var result=BulkMetadataEdit.value(db,batch.ids,favorites?null:action.stars,target,
                    null,db.fileEpoch(),part->batch.require(app,part));
            complete.addAll(result.changed());
            complete.addAll(result.unchanged());
            message=result.message();
            if(!result.changed().isEmpty())try{MetadataQueue.changed(app);}
            catch(RuntimeException error){message+=" · 待保存列表需刷新";}
        }
        return new Outcome(action,batch,List.of(),complete,message);
    }

    void refresh(){
        if(attached==null)return;
        var host=(LinearLayout)attached.findViewById(R.id.selectionBar);
        var bar=(LinearLayout)host.getChildAt(0);
        for(int i=0;i<bar.getChildCount();i++)bar.getChildAt(i).setEnabled(!running);
        bar.setAlpha(running?.45f:1);
    }
    private void report(){
        var a=attached;
        if(a==null||pending==null)return;
        Outcome result=pending;
        pending=null;
        refresh();
        if(!result.original.current(a)){a.reload();return;}
        if(result.message!=null){
            for(long id:result.completed)picked.remove(id);
            a.session.dirty.addAll(result.completed);
            Ui.toast(a,result.message);
            a.reload();
        }else if(result.valid.size()!=result.original.ids.size()){
            picked.keySet().retainAll(result.valid);
            int skipped=result.original.ids.size()-result.valid.size();
            a.reload();
            if(picked.isEmpty()){Ui.toast(a,"所选 "+skipped+" 张图片已失效，未修改");return;}
            var reduced=result.original.narrow(result.valid);
            new GalleryDialogBuilder(a).setTitle("所选图片已变化")
                    .setMessage("已跳过 "+skipped+" 张。只处理仍符合条件的 "+result.valid.size()+" 张？")
                    .setPositiveButton("继续",(d,n)->submit(reduced,result.action))
                    .setNegativeButton("取消",null).show();
        }else result.original.tags(a);
    }
}
