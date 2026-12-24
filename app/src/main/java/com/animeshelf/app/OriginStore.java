package com.animeshelf.app;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.json.*;
import static com.animeshelf.app.OriginRules.*;

/** Sparse, local attribution. No write to media, its timestamps, XMP or library revision. */
final class OriginStore {
    static final int PAGE=200;
    // Enabled only by an explicit test. No browsing API consults these counters.
    static class Probe {
        final AtomicLong reads=new AtomicLong(),matched=new AtomicLong(),writes=new AtomicLong(),invalidations=new AtomicLong();
        void transaction(long nanos){}
    }
    static volatile Probe probe;
    static void readProbe(){
        Probe p=probe;
        if(p!=null)p.reads.incrementAndGet();
    }
    static final String LIVE="m.is_video=0 AND m.deleted=0 AND m.offline=0 AND m.hidden=0 AND m.excluded=0"
            +" AND NOT EXISTS(SELECT 1 FROM hidden_records hr WHERE hr.media_id=m.id)";
    static final String SELECT="SELECT m.id,m.uri,m.name,m.volume,m.relative_path,m.date_modified,m.size,m.is_video,"
            +"("+LIVE+"),o.platform_key,o.state,o.evidence,o.stamp,m.hash FROM media m"
            +" LEFT JOIN media_origin o ON o.media_id=m.id WHERE ";
    private static volatile OriginRules compiled;
    final AppDatabase db;
    final SQLiteDatabase sql;
    final long epoch;

    OriginStore(AppDatabase db){
        this.db=db;
        epoch=FileJobs.epoch(db.context());
        sql=db.getWritableDatabase();
    }

    static void install(SQLiteDatabase sql){
        sql.execSQL("CREATE TABLE IF NOT EXISTS origin_config(id INTEGER PRIMARY KEY CHECK(id=1),data TEXT NOT NULL)");
        sql.execSQL("CREATE TABLE IF NOT EXISTS media_origin(media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,"
                +"platform_key TEXT,state INTEGER NOT NULL CHECK(state BETWEEN 1 AND 4),evidence TEXT NOT NULL,"
                +"rule_version INTEGER NOT NULL,stamp INTEGER NOT NULL,"
                +"CHECK(state=1 OR (state=2 AND platform_key IS NOT NULL) OR (state>=3 AND platform_key IS NULL)))");
        sql.execSQL("CREATE INDEX IF NOT EXISTS origin_by_platform ON media_origin(platform_key,media_id)");
    }

    static void validateArchive(SQLiteDatabase sql,Set<String> tables) throws JSONException {
        if(tables.contains("origin_config"))config(sql);
        if(tables.contains("media_origin")){
            try(Cursor c=sql.rawQuery("SELECT DISTINCT platform_key FROM media_origin WHERE platform_key IS NOT NULL",null)){
                while(c.moveToNext())if(!validKey(c.getString(0))||UNKNOWN.equals(c.getString(0)))
                    throw new IllegalArgumentException();
            }
        }
    }

    private static String data(SQLiteDatabase db){
        readProbe();
        try(Cursor c=db.rawQuery("SELECT data FROM origin_config WHERE id=1",null)){
            return c.moveToFirst()?c.getString(0):"{}";
        }
    }
    static OriginRules config(SQLiteDatabase db){
        String json=data(db);
        OriginRules previous=compiled;
        if(previous!=null&&previous.json.equals(json))return previous;
        try{
            OriginRules next=new OriginRules(json);
            compiled=next;
            return next;
        }catch(JSONException e){throw new IllegalArgumentException(e);}
    }
    OriginRules config(){return config(sql);}
    void check(OriginRules rules){
        if(epoch!=FileJobs.epoch(db.context())||!rules.json.equals(data(sql)))throw new IllegalStateException();
    }
    void save(OriginRules before,JSONObject cfg) throws JSONException {
        String json=cfg.put("version",before.version+1).toString();
        OriginRules next=new OriginRules(json);
        sql.beginTransactionNonExclusive();
        try{
            check(before);
            for(String key:before.custom.keySet())
                if(!next.custom.containsKey(key)&&references(key,before,true)>0)throw new IllegalStateException();
            sql.execSQL("INSERT OR REPLACE INTO origin_config VALUES(1,?)",new Object[]{json});
            sql.delete("library_settings","key='origin_progress'",null);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    long references(String key,OriginRules rules){return references(key,rules,false);}
    private long references(String key,OriginRules rules,boolean includeUnavailable){
        String filter=includeUnavailable?"":" AND media_id IN(SELECT m.id FROM media m WHERE "+LIVE+")";
        long n=DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media_origin WHERE (platform_key=? OR instr(evidence,?)>0)"+filter,
                new String[]{key,key});
        for(Rule rule:rules.rules)if(rule.key().equals(key))n++;
        return n+DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM albums WHERE is_smart=1 AND instr(rule_json,?)>0",
                new String[]{key});
    }

    static List<String> keys(String value){
        try{
            JSONArray a=new JSONArray(value);
            if(a.length()==0||a.length()>200)throw new IllegalArgumentException();
            Set<String> keys=new LinkedHashSet<>();
            for(int i=0;i<a.length();i++){
                String key=a.getString(i);
                if(!validKey(key))throw new IllegalArgumentException();
                keys.add(key);
            }
            return new ArrayList<>(keys);
        }catch(JSONException e){throw new IllegalArgumentException(e);}
    }
    static String filter(String value,List<String> args){return filter(value,args,false);}
    static String filter(String value,List<String> args,boolean pointLookup){
        List<String> keys=keys(value);
        boolean unknown=keys.remove(UNKNOWN);
        List<String> clauses=new ArrayList<>();
        if(!keys.isEmpty()){
            clauses.add((pointLookup?"EXISTS(SELECT 1 FROM media_origin o WHERE o.media_id=m.id AND o.platform_key IN("
                    :"m.id IN(SELECT media_id FROM media_origin WHERE platform_key IN(")
                    +BulkMetadataEdit.marks(keys.size())+"))");
            args.addAll(keys);
        }
        if(unknown)clauses.add(pointLookup
                ?"NOT EXISTS(SELECT 1 FROM media_origin o WHERE o.media_id=m.id AND o.platform_key IS NOT NULL)"
                :"m.id NOT IN(SELECT media_id FROM media_origin WHERE platform_key IS NOT NULL)");
        return "(m.is_video=0 AND ("+String.join(" OR ",clauses)+"))";
    }

    record Row(long id,String uri,String name,String volume,String folder,long modified,long size,
               boolean video,boolean available,Result current,long stamp,String hash) {
        boolean locked(){return current!=null&&current.state()==MANUAL;}
        boolean known(){return current!=null&&current.platform()!=null;}
        Set<String> hosts(){
            Set<String> keys=new LinkedHashSet<>();
            if(current!=null)for(String item:current.evidence().split(","))
                if(item.startsWith("host:"))keys.add(item.substring(5));
            return keys;
        }
    }
    static Row row(Cursor c){
        return new Row(c.getLong(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),
                c.getLong(5),c.getLong(6),c.getInt(7)!=0,c.getInt(8)!=0,
                c.isNull(10)?null:new Result(c.getString(9),c.getInt(10),c.getString(11)),c.getLong(12),c.getString(13));
    }
    List<Row> rows(List<Long> ids){
        List<Row> out=new ArrayList<>(ids.size());
        for(int i=0;i<ids.size();i+=PAGE){
            List<Long> part=ids.subList(i,Math.min(ids.size(),i+PAGE));
            readProbe();
            try(Cursor c=sql.rawQuery(SELECT+"m.id IN("+BulkMetadataEdit.marks(part.size())+")",
                    StackRepository.args(part))){
                while(c.moveToNext())out.add(row(c));
            }
        }
        return out;
    }
    Row get(long id){
        readProbe();
        try(Cursor c=sql.rawQuery(SELECT+"m.id=?",new String[]{Long.toString(id)})){
            return c.moveToFirst()?row(c):null;
        }
    }
    String duplicateHint(Row item){
        if(!item.available||item.current!=null||!MediaMetadataMerger.isValidSha256(item.hash)||item.size<=0)return null;
        String key=null;
        readProbe();
        try(Cursor c=sql.rawQuery("SELECT m.id,o.platform_key,o.state FROM media m LEFT JOIN media_origin o ON o.media_id=m.id"
                +" WHERE m.hash=? AND m.size=? AND "+LIVE
                +" AND NOT EXISTS(SELECT 1 FROM duplicate_checks d WHERE d.media_id=m.id"
                +" AND (d.uri<>m.uri OR d.modified<>m.date_modified OR d.indexed_size<>m.size OR d.hash<>m.hash)) LIMIT 34",
                new String[]{item.hash,Long.toString(item.size)})){
            if(c.getCount()>33)return null;
            boolean original=false;
            while(c.moveToNext()){
                if(c.getLong(0)==item.id){original=true;continue;}
                if(c.getInt(2)!=MANUAL)continue;
                if(c.isNull(1)||key!=null&&!key.equals(c.getString(1)))return null;
                key=c.getString(1);
            }
            return original?key:null;
        }
    }

    static Result decide(OriginRules.Batch batch,Row item,Set<String> metadata,boolean reset){
        if(!reset&&item.locked())return item.current;
        Probe p=probe;
        if(p!=null)p.matched.incrementAndGet();
        Result hit=batch.match(item.volume,item.folder,item.name,metadata==null?item.hosts():metadata);
        if(!reset&&item.current!=null&&item.current.state()==CONFLICT
                &&item.current.evidence().startsWith("previous:")&&metadata==null)return item.current;
        if(reset||!item.known())return hit;
        // A move can remove a directory clue. Retain the previous assignment until
        // stronger evidence contradicts it, in which case neither platform wins.
        if(hit==null||hit.state()==HINT)return item.current;
        if(hit.state()==AUTO&&!hit.platform().equals(item.current.platform()))
            return new Result(null,CONFLICT,"previous:"+item.current.platform()+","+hit.evidence());
        return hit;
    }

    static final String REV="COALESCE((SELECT CAST(value AS INTEGER) FROM library_settings WHERE [key]='origin_revision'),0)";
    static long revision(SQLiteDatabase sql){return DatabaseUtils.longForQuery(sql,"SELECT "+REV,null);}
    private void changed(){
        sql.execSQL("INSERT OR REPLACE INTO library_settings([key],[value]) VALUES('origin_revision',"+REV+"+1)");
        sql.delete("album_stats_cache","rule_hash LIKE '%|origin'",null);
    }
    static void suggestMerged(SQLiteDatabase sql,long keep){
        // Only a unanimous explicit choice may become a hint. Never overwrite the keeper.
        sql.execSQL("INSERT OR IGNORE INTO media_origin(media_id,state,evidence,rule_version,stamp)"
                +" SELECT ?,3,'copy:'||MIN(o.platform_key),0,random() FROM merge_members g"
                +" JOIN media_origin o ON o.media_id=g.id WHERE o.state=1"
                +" GROUP BY o.state HAVING COUNT(*)=COUNT(o.platform_key) AND COUNT(DISTINCT o.platform_key)=1",new Object[]{keep});
    }

    record Change(Row before,Result after){}
    int commit(OriginRules rules,List<Change> changes,String checkpoint,boolean strict){
        if(changes.isEmpty()&&checkpoint==null)return 0;
        int count=0;
        boolean membership=false;
        Probe trace=probe;
        long started=trace==null?0:System.nanoTime();
        sql.beginTransactionNonExclusive();
        try{
            check(rules);
            Map<Long,Row> now=new HashMap<>();
            List<Long> ids=new ArrayList<>(changes.size());
            for(Change change:changes)ids.add(change.before.id);
            for(Row row:rows(ids))now.put(row.id,row);
            try(SQLiteStatement put=sql.compileStatement("INSERT OR REPLACE INTO media_origin"
                    +"(media_id,platform_key,state,evidence,rule_version,stamp) VALUES(?,?,?,?,?,random())");
                SQLiteStatement drop=sql.compileStatement("DELETE FROM media_origin WHERE media_id=?")){
                for(Change change:changes){
                    Row row=change.before;
                    if(!row.available||!row.equals(now.get(row.id))){
                        if(strict)throw new IllegalStateException();
                        continue;
                    }
                    Result value=change.after;
                    if(Objects.equals(row.current,value))continue;
                    if(value==null){
                        drop.bindLong(1,row.id);
                        drop.executeUpdateDelete();
                    }else{
                        put.bindLong(1,row.id);
                        if(value.platform()==null)put.bindNull(2);else put.bindString(2,value.platform());
                        put.bindLong(3,value.state());
                        put.bindString(4,value.evidence());
                        put.bindLong(5,rules.version);
                        put.executeInsert();
                    }
                    membership|=!Objects.equals(row.current==null?null:row.current.platform(),
                            value==null?null:value.platform());
                    count++;
                }
            }
            if(membership)changed();
            if(checkpoint!=null){
                if(checkpoint.isEmpty())sql.delete("library_settings","key='origin_progress'",null);
                else sql.execSQL("INSERT OR REPLACE INTO library_settings([key],[value]) VALUES('origin_progress',?)",
                        new Object[]{checkpoint});
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        if(trace!=null){
            trace.writes.addAndGet(count);
            if(membership)trace.invalidations.incrementAndGet();
            trace.transaction(System.nanoTime()-started);
        }
        return count;
    }

    int manual(OriginRules rules,List<Row> selected,String key){
        if(key!=null&&!rules.keys(false).contains(key))throw new IllegalArgumentException();
        int count=0;
        OriginRules.Batch batch=rules.new Batch(db.context());
        for(int start=0;start<selected.size();start+=PAGE){
            List<Change> changes=new ArrayList<>();
            for(Row row:selected.subList(start,Math.min(selected.size(),start+PAGE))){
                if(!row.available)continue;
                Result result;
                if(key==null)result=decide(batch,row,null,true);
                else{
                    // Keep only the extracted platform tokens, so reset can reuse the last XMP reading.
                    List<String> prior=new ArrayList<>();
                    for(String host:row.hosts())prior.add("host:"+host);
                    result=new Result(UNKNOWN.equals(key)?null:key,MANUAL,String.join(",",prior));
                }
                changes.add(new Change(row,result));
            }
            count+=commit(rules,changes,null,true);
        }
        return count;
    }

    // Most new files have no entry and no match. Check only exceptions in bulk,
    // then reuse the scanner's names and directories. The commit still rechecks
    // every selected identity and protection stamp inside the transaction.
    static void scanned(AppDatabase db,List<Models.MediaItem> items){
        if(items.isEmpty())return;
        try{
            OriginStore store=new OriginStore(db);
            OriginRules rules=store.config();
            if(!rules.enabled)return;
            OriginRules.Batch batch=rules.new Batch(db.context());
            for(int start=0;start<items.size();start+=PAGE){
                List<Models.MediaItem> part=items.subList(start,Math.min(start+PAGE,items.size()));
                String[] args=new String[part.size()];
                for(int i=0;i<part.size();i++)args[i]=Long.toString(part.get(i).id);
                Map<Long,Row> exceptions=new HashMap<>();
                readProbe();
                try(Cursor c=store.sql.rawQuery(SELECT+"m.id IN("+BulkMetadataEdit.marks(args.length)+")"
                        +" AND (o.media_id IS NOT NULL OR NOT ("+LIVE+"))",args)){
                    while(c.moveToNext())exceptions.put(c.getLong(0),row(c));
                }
                List<Change> changes=new ArrayList<>();
                for(Models.MediaItem m:part){
                    Row row=exceptions.get(m.id);
                    if(row==null)row=new Row(m.id,m.uri,m.name,m.volume,m.relativePath==null?"":m.relativePath,
                            m.dateModified,m.size,false,true,null,0,null);
                    if(!row.available||row.locked())continue;
                    Result result=decide(batch,row,null,false);
                    if(!Objects.equals(row.current,result))changes.add(new Change(row,result));
                }
                store.commit(rules,changes,null,false);
            }
        }catch(RuntimeException error){
            android.util.Log.w("OriginStore","Skipped changed batch: "+error.getClass().getSimpleName());
        }
    }

    int recognize(List<Long> ids,Map<Long,Set<String>> metadata){
        if(ids.isEmpty())return 0;
        OriginRules rules=config();
        if(!rules.enabled)return 0;
        OriginRules.Batch batch=rules.new Batch(db.context());
        List<Change> changes=new ArrayList<>();
        for(Row row:rows(ids)){
            if(!row.available||row.locked())continue;
            Result result=decide(batch,row,metadata.get(row.id),false);
            if(!Objects.equals(row.current,result))changes.add(new Change(row,result));
        }
        return commit(rules,changes,null,false);
    }

    static void incremental(AppDatabase db,List<Long> ids,Map<Long,Set<String>> metadata){
        if(ids.isEmpty())return;
        try{new OriginStore(db).recognize(ids,metadata);}
        catch(RuntimeException error){
            // Source hints are optional. A stale batch must not abort a successful media scan.
            android.util.Log.w("OriginStore","Skipped changed batch: "+error.getClass().getSimpleName());
        }
    }
}
