package com.animeshelf.app;

import android.database.Cursor;
import android.database.DatabaseUtils;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import org.json.*;
import static com.animeshelf.app.OriginRules.*;

/** Keyset scans with one durable checkpoint, committed with the corresponding rows. */
final class OriginHistory {
    static final ExecutorService worker=TaskUi.serial("OriginHistory");
    static final AtomicBoolean running=new AtomicBoolean();
    final OriginStore store;
    final OriginRules rules;
    final long upper,library;
    final String folder;
    final boolean children,recheck;
    long cursor;
    boolean previewed;
    BooleanSupplier background=()->false;
    int processed,automatic,manual,conflicts,hints,unmatched,skipped,kept,written;
    final List<OriginStore.Change> sample=new ArrayList<>();

    OriginHistory(OriginStore store,OriginRules rules,String folder,boolean children,boolean recheck){
        this.store=store;
        this.rules=rules;
        this.folder=folder;
        this.children=children;
        this.recheck=recheck;
        upper=DatabaseUtils.longForQuery(store.sql,"SELECT COALESCE(MAX(id),0) FROM media",null);
        library=LibrarySchema.readLibraryRevision(store.sql);
    }
    private OriginHistory(OriginStore store,OriginRules rules,JSONObject o) throws JSONException {
        this.store=store;
        this.rules=rules;
        upper=o.getLong("upper");
        library=o.getLong("library");
        folder=o.optString("folder","");
        children=o.getBoolean("children");
        recheck=o.getBoolean("recheck");
        cursor=o.getLong("cursor");
        if(o.optInt("pack",-1)!=SourceFilenameRules.VERSION||o.getLong("version")!=rules.version||o.getLong("epoch")!=store.epoch||cursor<0||cursor>upper)
            throw new IllegalStateException();
        previewed=true;
        validate();
    }
    static OriginHistory resume(OriginStore store,OriginRules rules){
        try(Cursor c=store.sql.rawQuery("SELECT value FROM library_settings WHERE [key]='origin_progress'",null)){
            return c.moveToFirst()?new OriginHistory(store,rules,new JSONObject(c.getString(0))):null;
        }catch(JSONException|IllegalStateException stale){return null;}
    }
    private String checkpoint(long id) throws JSONException {
        return new JSONObject().put("epoch",store.epoch).put("version",rules.version).put("library",library)
                .put("pack",SourceFilenameRules.VERSION)
                .put("folder",folder).put("children",children).put("recheck",recheck)
                .put("upper",upper).put("cursor",id).toString();
    }
    private void validate(){
        store.check(rules);
        if(library!=LibrarySchema.readLibraryRevision(store.sql))throw new IllegalStateException();
    }
    private List<OriginStore.Row> page(long after,int limit){
        String where="m.id>? AND m.id<=? AND m.deleted=0 AND m.hidden=0 AND m.excluded=0"
                +" AND NOT EXISTS(SELECT 1 FROM hidden_records h WHERE h.media_id=m.id)";
        List<String> args=new ArrayList<>(List.of(""+after,""+upper));
        if(!folder.isEmpty()){
            int sep=folder.indexOf('|');
            String key=folder.substring(sep+1);
            where+=" AND m.volume=? COLLATE NOCASE";
            args.add(folder.substring(0,sep));
            if(!key.isEmpty()||!children){
                where+=" AND (m.folder_key=?";
                args.add(key.isEmpty()?FolderUtils.normalize(""):key);
                if(children){
                    where+=" OR (m.folder_key>=? AND m.folder_key<?)";
                    args.add(key+"/");
                    args.add(key+"0");
                }
                where+=")";
            }
        }
        List<OriginStore.Row> rows=new ArrayList<>(limit);
        OriginStore.readProbe();
        try(Cursor c=store.sql.rawQuery(OriginStore.SELECT+where+" ORDER BY m.id LIMIT "+limit,args.toArray(new String[0]))){
            while(c.moveToNext())rows.add(OriginStore.row(c));
        }
        return rows;
    }

    private boolean busy(){
        ThumbnailLoader loader=ThumbnailLoader.INSTANCE;
        return background.getAsBoolean()||FileJobs.get(store.db.context()).isWorking()
                ||loader!=null&&(loader.workers.getActiveCount()>0||!loader.diskWorkers.getQueue().isEmpty());
    }

    // With a draft rule only preview a bounded sample. Real scans run on the dedicated serial worker.
    void run(boolean apply,OriginRules draft,BooleanSupplier cancelled,IntConsumer progress) throws Exception {
        if(apply&&(!previewed||!rules.enabled||draft!=null))throw new IllegalStateException();
        if(!running.compareAndSet(false,true))throw new IllegalStateException();
        try{
            validate();
            processed=automatic=manual=conflicts=hints=unmatched=skipped=kept=written=0;
            sample.clear();
            int limit=OriginStore.PAGE;
            long after=apply?cursor:0;
            if(apply)store.commit(rules,List.of(),checkpoint(after),false);
            while(!cancelled.getAsBoolean()){
                if(draft==null&&busy()){Thread.sleep(100);continue;}
                validate();
                List<OriginStore.Row> page=page(after,limit);
                OriginRules.Batch batch=(draft==null?rules:draft).new Batch(store.db.context());
                List<OriginStore.Change> changes=new ArrayList<>();
                for(OriginStore.Row row:page){
                    if(cancelled.getAsBoolean())return;
                    processed++;
                    after=row.id();
                    if(!row.available()){skipped++;continue;}
                    if(row.locked()){manual++;continue;}
                    if(!recheck&&row.known()){kept++;continue;}
                    if(draft!=null){
                        Rule proposed=draft.rules.get(draft.rules.size()-1);
                        if(!proposed.type().equals("folder")&&!proposed.matches(stem(row.name()))){
                            unmatched++;
                            continue;
                        }
                    }
                    Result value=OriginStore.decide(batch,row,null,false);
                    if(value==null)unmatched++;
                    else if(value.state()==CONFLICT)conflicts++;
                    else if(value.state()==HINT)hints++;
                    else automatic++;
                    var change=new OriginStore.Change(row,value);
                    if(value!=null&&sample.size()<6)sample.add(change);
                    if(!Objects.equals(value,row.current()))changes.add(change);
                }
                validate();
                if(cancelled.getAsBoolean())return;
                boolean done=page.size()<limit||after>=upper;
                if(apply){
                    long start=System.nanoTime();
                    written+=store.commit(rules,changes,done?"":checkpoint(after),false);
                    cursor=after;
                    if(System.nanoTime()-start>20_000_000)limit=Math.max(25,limit/2);
                }
                progress.accept(processed);
                if(done||draft!=null){
                    previewed=!apply&&draft==null;
                    return;
                }
                Thread.sleep(limit<OriginStore.PAGE?35:10);
            }
        }finally{running.set(false);}
    }
}
