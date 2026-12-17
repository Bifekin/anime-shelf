package com.animeshelf.app;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** App-local visual index, review decisions and scan checkpoints. The library archive preserves explicit exclusions. */
public final class AutoTagStore {
    static final String MODEL="clip-vit-b32-q8-583fd111-prep1";
    static final int DIMS=512, PAGE=48;
    public static final String LIVE="m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0";
    static String visible() { return LIVE+com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
            +com.animeshelf.app.hidden.HiddenSql.notPending("m"); }
    private static final String REV="m.uri=e.uri AND COALESCE(m.size,0)=e.bytes AND COALESCE(m.date_modified,0)=e.modified"
            +" AND COALESCE(m.width,0)=e.width AND COALESCE(m.height,0)=e.height AND (m.hash IS NULL OR e.digest=m.hash)";
    private static final String JOIN=" LEFT JOIN autotag_embedding e ON e.media_id=m.id AND e.model='"+MODEL+"' AND "+REV;
    private static final String EXCLUDED=" AND NOT EXISTS(SELECT 1 FROM autotag_excluded x WHERE x.media_id=m.id AND x.tag_id=?)";
    private static final String UNTAGGED=" AND NOT EXISTS(SELECT 1 FROM media_tags t WHERE t.media_id=m.id AND t.tag_id=?)";
    final AppDatabase library;

    AutoTagStore(AppDatabase library){this.library=library;}
    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS autotag_embedding(media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,"
                +"model TEXT NOT NULL,uri TEXT NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,width INTEGER NOT NULL,height INTEGER NOT NULL,"
                +"digest TEXT, vector BLOB, failed_run TEXT)");
        db.execSQL("CREATE INDEX IF NOT EXISTS autotag_digest ON autotag_embedding(model,digest) WHERE vector IS NOT NULL");
        db.execSQL("CREATE TABLE IF NOT EXISTS autotag_excluded(tag_id INTEGER NOT NULL REFERENCES tags(id) ON DELETE CASCADE,"
                +"media_id INTEGER NOT NULL REFERENCES media(id) ON DELETE CASCADE, PRIMARY KEY(tag_id,media_id))");
        db.execSQL("CREATE INDEX IF NOT EXISTS autotag_excluded_media ON autotag_excluded(media_id)");
        db.execSQL("CREATE TABLE IF NOT EXISTS autotag_batch(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                +"tag_id INTEGER NOT NULL REFERENCES tags(id) ON DELETE CASCADE)");
        db.execSQL("CREATE INDEX IF NOT EXISTS autotag_batch_tag ON autotag_batch(tag_id,id)");
        db.execSQL("CREATE TABLE IF NOT EXISTS autotag_added(batch_id INTEGER NOT NULL REFERENCES autotag_batch(id) ON DELETE CASCADE,"
                +"media_id INTEGER NOT NULL,tag_id INTEGER NOT NULL,PRIMARY KEY(batch_id,media_id),"
                +"FOREIGN KEY(media_id,tag_id) REFERENCES media_tags(media_id,tag_id) ON DELETE CASCADE)");
        db.execSQL("CREATE INDEX IF NOT EXISTS autotag_added_relation ON autotag_added(media_id,tag_id)");
        ModelUndo.EXAMPLE.install(db);
        ModelTasks.install(db);
        AssistStore.install(db);
    }
    SQLiteDatabase db(){return library.getWritableDatabase();}
    SmartRule.Sql scope(LibraryQuery query){
        SmartRule.Sql base=query.where(library);
        return new SmartRule.Sql("("+base.where+") AND "+visible(),new ArrayList<>(base.args));
    }
    static String[] args(SmartRule.Sql scope,Object... extra){
        List<String> values=new ArrayList<>(scope.args);
        for(Object value:extra)values.add(String.valueOf(value));
        return values.toArray(new String[0]);
    }
    int[] counts(LibraryQuery query){
        SmartRule.Sql s=scope(query);
        try(Cursor c=db().rawQuery("SELECT COUNT(*),COUNT(e.vector) FROM media m"+JOIN+" WHERE "+s.where,args(s))){
            c.moveToFirst();return new int[]{c.getInt(0),c.getInt(1)};
        }
    }
    long ceiling(){
        try(Cursor c=db().rawQuery("SELECT COALESCE(MAX(id),0) FROM media",null)){c.moveToFirst();return c.getLong(0);}
    }
    List<Models.MediaItem> scanPage(SmartRule.Sql s,long after,long ceiling,String token){
        return library.rawMedia("SELECT m.* FROM media m"+JOIN+" WHERE "+s.where+
                " AND m.id>? AND m.id<=? AND e.vector IS NULL AND (e.failed_run IS NULL OR e.failed_run<>?)"+
                " ORDER BY m.id LIMIT "+PAGE,args(s,after,ceiling,token));
    }
    List<Models.MediaItem> missingExamples(long tag,List<Long> examples){
        String base="SELECT m.* FROM media m"+JOIN+" WHERE "+visible()+" AND e.vector IS NULL";
        if(examples.isEmpty())return library.rawMedia(base+
                " AND EXISTS(SELECT 1 FROM media_tags t WHERE t.media_id=m.id AND t.tag_id=? AND t.confirmed=1)"+
                " ORDER BY ((m.id*73856093)&2147483647) LIMIT 32",new String[]{""+tag});
        return library.rawMedia(base+" AND m.id IN("+BulkMetadataEdit.marks(examples.size())+")",
                examples.stream().map(String::valueOf).toArray(String[]::new));
    }
    public static boolean same(Models.MediaItem a,Models.MediaItem b){
        return b!=null&&a.id==b.id&&Objects.equals(a.uri,b.uri)&&a.size==b.size&&a.dateModified==b.dateModified
                &&a.width==b.width&&a.height==b.height;
    }
    boolean cache(Models.MediaItem item,String digest,byte[] vector,String token){
        SQLiteDatabase sql=db();sql.beginTransactionNonExclusive();
        try{
            Scan active=attempt(token);
            if(active==null||!"RUNNING".equals(active.state)||!currentForWrite(item,digest))return false;
            ContentValues row=new ContentValues();
            row.put("media_id",item.id);row.put("model",MODEL);row.put("uri",item.uri);row.put("bytes",item.size);
            row.put("modified",item.dateModified);row.put("width",item.width);row.put("height",item.height);
            row.put("digest",digest);row.put("vector",vector);row.put("failed_run",vector==null?token:null);
            sql.insertWithOnConflict("autotag_embedding",null,row,SQLiteDatabase.CONFLICT_REPLACE);
            sql.setTransactionSuccessful();return true;
        }finally{sql.endTransaction();}
    }
    byte[] byDigest(String digest){
        try(Cursor c=db().rawQuery("SELECT vector FROM autotag_embedding WHERE model=? AND digest=? AND vector IS NOT NULL LIMIT 1",
                new String[]{MODEL,digest})){return c.moveToFirst()?c.getBlob(0):null;}
    }
    Cursor vectors(SmartRule.Sql scope,long tag,boolean positives,List<Long> examples){
        String base="SELECT m.id,e.digest,e.vector FROM media m"+JOIN+" WHERE "+scope.where+" AND e.vector IS NOT NULL";
        if(!positives)return db().rawQuery(base+UNTAGGED+EXCLUDED,args(scope,tag,tag));
        if(examples.isEmpty())return db().rawQuery(base+
                " AND EXISTS(SELECT 1 FROM media_tags t WHERE t.media_id=m.id AND t.tag_id=? AND t.confirmed=1) ORDER BY m.id",args(scope,tag));
        return db().rawQuery(base+" AND m.id IN("+BulkMetadataEdit.marks(examples.size())+") ORDER BY m.id",args(scope,examples.toArray()));
    }
    List<Models.MediaItem> media(List<Long> ids){return media(ids,true);}

    boolean allVisible(List<Long> ids,java.util.function.BooleanSupplier current){
        String clause=visible();
        for(int start=0;start<ids.size();start+=AssistStore.READ_PAGE){
            if(!current.getAsBoolean())return false;
            List<Long> page=ids.subList(start,Math.min(start+AssistStore.READ_PAGE,ids.size()));
            String[] args=page.stream().map(String::valueOf).toArray(String[]::new);
            long count=android.database.DatabaseUtils.longForQuery(db(),
                    "SELECT COUNT(*) FROM media m WHERE "+clause+" AND m.id IN("+BulkMetadataEdit.marks(args.length)+")",args);
            if(count!=page.size())return false;
        }
        return current.getAsBoolean();
    }
    List<Models.MediaItem> reviewMedia(List<Long> ids){return media(ids,false);}

    private List<Models.MediaItem> media(List<Long> ids,boolean withThumbnailStates){
        List<Models.MediaItem> result=new ArrayList<>();
        int page=withThumbnailStates?BulkMetadataEdit.PAGE:AssistStore.READ_PAGE;
        for(int i=0;i<ids.size();i+=page){
            List<Long> part=ids.subList(i,Math.min(i+page,ids.size()));
            result.addAll(library.rawMedia("SELECT m.* FROM media m WHERE "+visible()+" AND m.id IN("+BulkMetadataEdit.marks(part.size())+")",
                    part.stream().map(String::valueOf).toArray(String[]::new),withThumbnailStates));
        }
        return result;
    }
    List<Models.MediaItem> excluded(long tag,long after){
        return library.rawMedia("SELECT m.* FROM media m JOIN autotag_excluded x ON x.media_id=m.id WHERE x.tag_id=? AND "+visible()+
                " AND m.id>? ORDER BY m.id LIMIT 120",new String[]{""+tag,""+after});
    }
    static final String VERSION_COLUMNS="m.id,m.uri,COALESCE(m.size,0),COALESCE(m.date_modified,0),"
            +"COALESCE(m.width,0),COALESCE(m.height,0),m.hash";
    record Version(String uri,long bytes,long modified,int width,int height,String hash){
        static Version read(Cursor row){
            return new Version(row.getString(1),row.getLong(2),row.getLong(3),row.getInt(4),row.getInt(5),row.getString(6));
        }
        private boolean sameFile(Models.MediaItem item){
            return Objects.equals(item.uri,uri)&&item.size==bytes&&item.dateModified==modified
                    &&item.width==width&&item.height==height;
        }
        boolean matches(Models.MediaItem item){
            return sameFile(item)&&Objects.equals(item.hash,hash);
        }
        boolean canCache(Models.MediaItem item,String digest){
            return sameFile(item)&&(hash==null?item.hash==null:
                    digest!=null?hash.equals(digest):hash.equals(item.hash));
        }
    }

    // Use the caller's transaction. Ordinary 12-item inference batches need just one version read.
    Map<Long,Version> versions(List<Long> ids){
        Map<Long,Version> result=new HashMap<>();
        String where=visible();
        for(int offset=0;offset<ids.size();offset+=AssistStore.READ_PAGE){
            List<Long> part=ids.subList(offset,Math.min(ids.size(),offset+AssistStore.READ_PAGE));
            String[] args=part.stream().map(String::valueOf).toArray(String[]::new);
            try(Cursor rows=db().rawQuery("SELECT "+VERSION_COLUMNS+" FROM media m WHERE "+where+
                    " AND m.id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                while(rows.moveToNext())result.put(rows.getLong(0),Version.read(rows));
            }
        }
        return result;
    }

    boolean current(Models.MediaItem item){
        Version current=versions(List.of(item.id)).get(item.id);
        return current!=null&&current.matches(item);
    }

    boolean currentForWrite(Models.MediaItem item,String digest){
        Version current=versions(List.of(item.id)).get(item.id);
        return current!=null&&current.canCache(item,digest);
    }
    int exclude(long tag,List<Models.MediaItem> chosen,boolean undo){
        SQLiteDatabase sql=db();int changed=0;sql.beginTransactionNonExclusive();
        try{
            for(Models.MediaItem item:chosen){
                if(!current(item))continue;
                if(undo)changed+=sql.delete("autotag_excluded","tag_id=? AND media_id=?",new String[]{""+tag,""+item.id});
                else{
                    ContentValues row=new ContentValues();row.put("tag_id",tag);row.put("media_id",item.id);
                    if(sql.insertWithOnConflict("autotag_excluded",null,row,SQLiteDatabase.CONFLICT_IGNORE)!=-1)changed++;
                }
            }
            sql.setTransactionSuccessful();return changed;
        }finally{sql.endTransaction();}
    }
    int apply(long tag,List<Models.MediaItem> chosen)throws Exception{
        return apply(tag,chosen,false);
    }
    int apply(long tag,List<Models.MediaItem> chosen,boolean artist)throws Exception{
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase sql=db();sql.beginTransactionNonExclusive();
            try{
                AssistStore assist=artist?new AssistStore(library):null;
                Set<Long> authors=artist?AssistRank.artistTags(assist,TagDraft.load(library,Collections.emptyList())):Collections.emptySet();
                Set<Long> fresh=new LinkedHashSet<>();
                for(Models.MediaItem item:chosen)if(current(item)){
                    if(artist&&!Collections.disjoint(authors,assist.tagsFor(item.id,false)))continue;
                    try(Cursor c=sql.rawQuery("SELECT m.id FROM media m WHERE m.id=?"+UNTAGGED+EXCLUDED,
                            new String[]{""+item.id,""+tag,""+tag})){if(c.moveToFirst())fresh.add(item.id);}
                }
                if(fresh.isEmpty())return 0;
                ContentValues value=new ContentValues();value.put("tag_id",tag);long batch=sql.insertOrThrow("autotag_batch",null,value);
                BulkMetadataEdit.tags(library,new ArrayList<>(fresh),Collections.singletonList(tag),Collections.emptyList(),null);
                for(long id:fresh)sql.execSQL("INSERT INTO autotag_added(batch_id,media_id,tag_id) VALUES(?,?,?)",new Object[]{batch,id,tag});
                ModelUndo.EXAMPLE.capture(sql,batch);
                sql.setTransactionSuccessful();return fresh.size();
            }finally{sql.endTransaction();}
        }
    }
    long lastBatch(long tag){
        try(Cursor c=db().rawQuery("SELECT COALESCE(MAX(b.id),0) FROM autotag_batch b WHERE b.tag_id=?"
                +" AND EXISTS(SELECT 1"+ModelUndo.EXAMPLE.eligible()+" AND a.batch_id=b.id AND a.tag_id=b.tag_id)",new String[]{""+tag})){
            c.moveToFirst();return c.getLong(0);
        }
    }
    int undo(long tag,long batch)throws Exception{
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase sql=db();sql.beginTransactionNonExclusive();
            try{
                if(batch!=lastBatch(tag))throw new IllegalStateException("上批补标已变化，请刷新后再试");
                List<Long> ids=new ArrayList<>();
                for(var group:ModelUndo.EXAMPLE.groups(sql,batch))if(group.tag()==tag)ids.addAll(group.ids());
                // Remove the original relations only. A manual remove/re-add has already lost its receipt.
                if(!ids.isEmpty())BulkMetadataEdit.tags(library,ids,Collections.emptyList(),Collections.singletonList(tag),null);
                int pending;
                try(Cursor c=sql.rawQuery("SELECT COUNT(*) FROM autotag_added WHERE batch_id=? AND tag_id=?",new String[]{""+batch,""+tag})){
                    c.moveToFirst();pending=c.getInt(0);
                }
                if(pending==0)sql.delete("autotag_batch","id=? AND tag_id=?",new String[]{""+batch,""+tag});
                sql.setTransactionSuccessful();return ids.size();
            }finally{sql.endTransaction();}
        }
    }
    public static final class Scan {
        public final String token,scope,state,message;
        public final String kind;public final long id,created,updated;
        public final int done,failed,total,preparing;
        Scan(Cursor c){token=c.getString(0);scope=c.getString(1);state=c.getString(2);done=c.getInt(3);failed=c.getInt(4);total=c.getInt(5);message=c.getString(6);
            id=c.getLong(7);kind=c.getString(8);created=c.getLong(9);updated=c.getLong(10);preparing=c.getInt(11);}
        public boolean active(){return "RUNNING".equals(state)||"PAUSING".equals(state);}
    }
    private ModelTasks tasks(){return new ModelTasks(library);}
    Scan scan(){return tasks().latest(ModelTasks.VISUAL);}
    Scan attempt(String token){return tasks().attempt(ModelTasks.VISUAL,token);}
    void start(String token,String scope){tasks().start(ModelTasks.VISUAL,token,scope);}
    void requestPause(){Scan task=scan();if(task!=null)tasks().pause(task.token);}
    void progress(String token,int done,int failed,int total){tasks().progress(token,done,failed,total);}
    void finish(String token,String state,String message){tasks().finish(token,state,message);}
}
