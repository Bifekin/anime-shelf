package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.SimilarReview.Candidate;
import com.animeshelf.app.SimilarReview.Group;
import com.animeshelf.app.hidden.HiddenPrefs;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Explicit ordinary selection only. No similarity index or persisted media hashes. */
final class SameFolderCopies {
    private static final Set<Activity> scanning=java.util.Collections.newSetFromMap(new WeakHashMap<>());

    static boolean supports(LibraryQuery query){
        return (query.canFoldStacks()||"stack".equals(query.mode))&&!"hidden".equals(query.filter);
    }

    record Scope(long epoch,long visibility,boolean whole,String searchRevision){
        static Scope capture(Activity owner,LibraryQuery query){
            boolean search="globalSearch".equals(query.mode)&&owner.getIntent().getBooleanExtra("searchManage",false);
            return new Scope(FileJobs.epoch(owner),HiddenPrefs.visibilityRevision(),StackUi.wholeGroupEnabled(owner),
                    search?owner.getIntent().getStringExtra("searchRevision"):null);
        }
        boolean valid(Context context){
            return epoch==FileJobs.epoch(context)&&visibility==HiddenPrefs.visibilityRevision()
                    &&whole==StackUi.wholeGroupEnabled(context);
        }
    }

    static void start(Activity owner,List<Long> cards,LibraryQuery query,Runnable changed){
        if(scanning.contains(owner))return;
        Scope scope=Scope.capture(owner,query);
        var targets=StackUi.targets(cards);
        int expected=targets!=null&&scope.whole?targets.expandedSize:cards.size();
        StackUi.withScope(owner,cards,query,ids->{
            if(!scope.valid(owner)||ids.size()!=expected||!new HashSet<>(ids).containsAll(cards)){
                Ui.toast(owner,"所选版本已变化，请重新核对");return;
            }
            if(!scanning.add(owner))return;
            ProgressDialog progress=new ProgressDialog(owner);
            progress.setTitle(R.string.stack_local_copies);
            progress.setMessage("正在核对 "+ids.size()+" 张图片…");
            progress.setCanceledOnTouchOutside(false);
            AtomicBoolean stopped=new AtomicBoolean();
            progress.setButton(AlertDialog.BUTTON_NEGATIVE,"取消",(d,w)->stopped.set(true));
            progress.setOnCancelListener(d->stopped.set(true));
            progress.show();
            Context app=owner.getApplicationContext();
            StackConflictWorkbenchDialog.contentChecks.execute(()->{
                try{
                    Plan plan=scan(app,ids,query,scope,()->stopped.get()||owner.isFinishing()||owner.isDestroyed(),
                            message->owner.runOnUiThread(()->{if(progress.isShowing())progress.setMessage(message);}));
                    owner.runOnUiThread(()->{
                        scanning.remove(owner);
                        if(owner.isFinishing()||owner.isDestroyed())return;
                        progress.dismiss();
                        if(stopped.get())return;
                        if(!scope.valid(owner)){Ui.toast(owner,"选择范围已变化，请重新核对");return;}
                        if(plan.groups.isEmpty()){
                            new AlertDialog.Builder(owner).setTitle("没有可合并的同目录副本")
                                    .setMessage(plan.report).setPositiveButton("知道了",null).show();
                        }else StackConflictWorkbenchDialog.showLocal(owner,cards,query,changed,plan);
                    });
                }catch(Exception error){
                    owner.runOnUiThread(()->{
                        scanning.remove(owner);
                        if(owner.isFinishing()||owner.isDestroyed())return;
                        progress.dismiss();
                        if(!stopped.get())Ui.toast(owner,SidecarManager.message(error));
                    });
                }
            });
        });
    }

    private record Bucket(String directory,long size){}
    private record Content(String directory,String parent,String digest){}
    // Mirror the inputs used by StorageAccess.directory, including the real parent.
    // Keep this cache local to one scan. The file job resolves each source afresh.
    private record Folder(String volume,String relative,String document,String parent,boolean mediaStore){
        Folder(MediaItem item){
            this(item.volume,item.relativePath,item.documentParent,
                    item.path==null?null:new java.io.File(item.path).getParent(),item.uri.startsWith("content://media/"));
        }
    }
    private static String parent(StorageAccess.Ref dir)throws IOException{
        return dir.file==null?dir.token():dir.file.getCanonicalPath();
    }

    record Plan(Scope scope,String revision,LibraryQuery query,List<Group> groups,
                Map<Long,MediaMetadataMerger.Image> snapshots,Map<Long,String> folders,
                String report,int hashed,int directories){
        boolean current(Context context,AppDatabase db){
            return scope.valid(context)&&revision.equals(BrowseIndexCache.revision(db));
        }

        void verifyFolder(long id,StorageAccess.Ref dir)throws IOException{
            if(!parent(dir).equals(folders.get(id)))throw stale();
        }

        // Album membership, rule results and search snapshots can change independently
        // of the general library revision. Recheck inside the final writer transaction.
        void requireScope(Context context,AppDatabase db,Set<Long> ids)throws IOException{
            if(!current(context,db))throw stale();
            var selected=new ArrayList<>(ids);
            var repo=new StackRepository(db);
            for(int start=0;start<selected.size();start+=400){
                var part=selected.subList(start,Math.min(start+400,selected.size()));
                if(repo.selected(part,query).size()!=part.size())throw stale();
            }
        }

        // Only hydrate the current preview or the next submission page.
        Map<Long,Candidate> candidates(Context context,Collection<Group> page)throws IOException{
            AppDatabase db=AppDatabase.get(context);
            if(!current(context,db))throw stale();
            List<Long> ids=new ArrayList<>();
            for(Group group:page)ids.addAll(group.members());
            Map<Long,Integer> tags=tagCounts(db,ids);
            Map<Long,Candidate> result=new HashMap<>();
            for(MediaItem image:new StackRepository(db).selected(ids,query)){
                var expected=snapshots.get(image.id);
                if(expected==null||!tags.containsKey(image.id)
                        ||!expected.equals(new MediaMetadataMerger.Image(image,expected.hash())))throw stale();
                image.hash=expected.hash();
                result.put(image.id,new Candidate(image,tags.get(image.id),0));
            }
            if(result.size()!=ids.size())throw stale();
            return result;
        }
    }

    private static IOException stale(){return new IOException("选区、版本或图库已变化，请重新核对");}

    private static Map<Long,Integer> tagCounts(AppDatabase db,List<Long> ids){
        Map<Long,Integer> result=new HashMap<>();
        for(int start=0;start<ids.size();start+=400){
            var page=ids.subList(start,Math.min(ids.size(),start+400));
            String sql="SELECT m.id,m.tag_count FROM media m WHERE m.id IN("+StackRepository.marks(page.size())+")"
                    +" AND "+MediaMetadataMerger.LIVE
                    +" AND (m.stack_id=0 OR EXISTS(SELECT 1 FROM media_stack_items s WHERE s.media_id=m.id AND s.stack_id=m.stack_id))";
            try(Cursor c=db.getReadableDatabase().rawQuery(sql,StackRepository.args(page))){
                while(c.moveToNext())result.put(c.getLong(0),c.getInt(1));
            }
        }
        return result;
    }

    static Plan scan(Context context,List<Long> selected,LibraryQuery query,Scope scope,
                     BooleanSupplier cancelled,Consumer<String> progress)throws Exception{
        AppDatabase db=AppDatabase.get(context);
        if(!supports(query)||!scope.valid(context))throw stale();
        String revision=BrowseIndexCache.revision(db);
        if(scope.searchRevision!=null&&!scope.searchRevision.equals(revision))throw stale();
        var repo=new StackRepository(db);
        var storage=new StorageAccess(context);
        List<Long> ids=new ArrayList<>(new LinkedHashSet<>(selected));
        Map<Bucket,List<Long>> buckets=new LinkedHashMap<>();
        Map<Long,Integer> totals=new HashMap<>();
        int usable=0;
        for(int start=0;start<ids.size();start+=400){
            check(cancelled);
            var page=ids.subList(start,Math.min(start+400,ids.size()));
            var valid=tagCounts(db,page);
            for(MediaItem item:repo.selected(page,query)){
                if(!valid.containsKey(item.id)||item.hidden||item.size<=0||item.volume==null||item.volume.trim().isEmpty())continue;
                if(item.stackId>0)totals.put(item.stackId,0);
                Bucket key=new Bucket(StackRepository.key(item),item.size);
                buckets.computeIfAbsent(key,k->new ArrayList<>()).add(item.id);
                usable++;
            }
        }
        // Count every selected stack once, including invisible or unselected siblings.
        List<Long> stacks=new ArrayList<>(totals.keySet());
        for(int start=0;start<stacks.size();start+=400){
            check(cancelled);
            var page=stacks.subList(start,Math.min(start+400,stacks.size()));
            String sql="SELECT stack_id,COUNT(*) FROM media_stack_items WHERE stack_id IN("
                    +StackRepository.marks(page.size())+") GROUP BY stack_id";
            try(Cursor c=db.getReadableDatabase().rawQuery(sql,StackRepository.args(page))){
                while(c.moveToNext())totals.put(c.getLong(0),c.getInt(1));
            }
        }
        List<Long> possible=new ArrayList<>();
        for(var rows:buckets.values())if(rows.size()>1)possible.addAll(rows);
        buckets.clear();
        int hashed=0,readErrors=0,processed=0;
        Map<Folder,String> parents=new HashMap<>();
        Map<Content,List<MediaMetadataMerger.Image>> matches=new LinkedHashMap<>();
        byte[] buffer=new byte[128*1024];
        for(int start=0;start<possible.size();start+=400){
            check(cancelled);
            var page=possible.subList(start,Math.min(start+400,possible.size()));
            var rows=repo.selected(page,query);
            if(rows.size()!=page.size())throw stale();
            for(MediaItem item:rows){
                check(cancelled);
                if((processed++&31)==0){
                    if(!scope.valid(context))throw stale();
                    progress.accept("正在核对文件内容 · "+processed+" / "+possible.size());
                }
                try{
                    Folder folder=new Folder(item);
                    String parent=parents.get(folder);
                    if(parent==null){
                        var dir=storage.requireOrdinaryLocation(storage.directory(item),"目录不可用");
                        parent=parent(dir);
                        parents.put(folder,parent);
                    }
                    hashed++;
                    String digest=StorageAccess.hash(context,Uri.parse(item.uri),cancelled,buffer);
                    if(!MediaMetadataMerger.isValidSha256(digest))throw new IOException();
                    var key=new Content(StackRepository.key(item),parent,digest);
                    matches.computeIfAbsent(key,k->new ArrayList<>()).add(new MediaMetadataMerger.Image(item,digest));
                }catch(Exception unavailable){
                    check(cancelled);
                    readErrors++;
                }
            }
        }
        check(cancelled);
        // A stack must fit wholly inside one byte-identical set. Never split versions
        // across groups, including members hidden by the current album or search.
        int protectedRows=0;
        List<Group> groups=new ArrayList<>();
        Map<Long,MediaMetadataMerger.Image> snapshots=new HashMap<>();
        Map<Long,String> folders=new HashMap<>();
        for(var match:matches.entrySet()){
            var items=match.getValue();
            Map<Long,Integer> counts=new HashMap<>();
            for(var item:items)if(item.stack()>0)counts.merge(item.stack(),1,Integer::sum);
            int before=items.size();
            items.removeIf(item->item.stack()>0&&!counts.get(item.stack()).equals(totals.get(item.stack())));
            protectedRows+=before-items.size();
            if(items.size()<2)continue;
            List<Long> members=items.stream().map(MediaMetadataMerger.Image::id).sorted().collect(Collectors.toList());
            String signature=members.stream().map(String::valueOf).collect(Collectors.joining(","));
            for(var item:items){
                snapshots.put(item.id(),item);
                folders.put(item.id(),match.getKey().parent);
            }
            // The first ID distinguishes UI groups. Only the final ordinary Choice uses leader zero.
            groups.add(new Group(members.get(0),signature,members,members,false,false,true,false));
        }
        check(cancelled);
        if(!scope.valid(context)||!revision.equals(BrowseIndexCache.revision(db)))throw stale();
        int skipped=ids.size()-snapshots.size(),unavailable=ids.size()-usable+readErrors;
        int unmatched=skipped-unavailable-protectedRows;
        List<String> reasons=new ArrayList<>();
        if(unavailable>0)reasons.add("不可用或无权限 "+unavailable+" 张");
        if(protectedRows>0)reasons.add("堆叠不完整或含不同版本 "+protectedRows+" 张");
        if(unmatched>0)reasons.add("同目录无可合并副本 "+unmatched+" 张");
        String report="核对 "+ids.size()+" 张，跳过 "+skipped+" 张"+(reasons.isEmpty()?"":" · "+String.join("，",reasons));
        return new Plan(scope,revision,LibraryQuery.parse(query.json()),groups,snapshots,folders,report,hashed,parents.size());
    }

    private static void check(BooleanSupplier cancelled)throws IOException{
        if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())throw new IOException("已取消核对");
    }
}
