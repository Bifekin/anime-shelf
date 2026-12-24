package com.animeshelf.app;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.os.CancellationSignal;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Rebuildable Haruka postings. A ticket is both a queue entry and a guard against a
 * score replacement between reading its payload and committing the decoded row.
 * No table, trigger or dictionary is installed on the ordinary search path.
 */
final class FeatureIndex {
    private FeatureIndex(){}
    private static final String SCORE=FeatureLexicon.ENGINE.table;
    private static final int WINDOW=128, BATCH=128;
    private static final ReentrantLock WRITER=new ReentrantLock(true);
    private static final String DIRTY="SELECT media_id FROM feature_state WHERE status=0 ORDER BY media_id LIMIT "+WINDOW;
    private static final String MARK=" BEGIN INSERT OR REPLACE INTO feature_state(media_id,status,ticket)"
            +" VALUES(NEW.media_id,0,randomblob(16)); END";
    private static final String META="SELECT fingerprint,generation,cursor,ceiling,processed,complete FROM feature_meta WHERE id=1";
    private record Progress(String key,String generation,long cursor,long ceiling,long processed,boolean complete){}
    private record Row(long id,byte[] ticket,int[] features,boolean skip){}
    static final class Updating extends IllegalStateException {
        Updating(){super("识别结果正在更新，请稍候");}
    }

    static boolean installed(SQLiteDatabase db){
        return DatabaseUtils.longForQuery(db,"SELECT count(*) FROM sqlite_master WHERE type='table' AND name='feature_meta'",null)!=0;
    }

    // Inside the restore transaction, or a user-confirmed cache clear. Drop only our own objects.
    static void discard(SQLiteDatabase db){
        if(!installed(db))return;
        db.execSQL("DROP TRIGGER IF EXISTS feature_new_score");
        db.execSQL("DROP TRIGGER IF EXISTS feature_changed_score");
        db.execSQL("DROP TABLE IF EXISTS feature_posting");
        db.execSQL("DROP TABLE IF EXISTS feature_state");
        db.execSQL("DROP TABLE IF EXISTS feature_meta");
    }

    static void clear(SQLiteDatabase db){
        WRITER.lock();
        try{
            db.beginTransactionNonExclusive();
            try{discard(db);db.setTransactionSuccessful();}
            finally{db.endTransaction();}
        }finally{WRITER.unlock();}
    }

    static String usage(AppDatabase library){
        SQLiteDatabase db=library.getReadableDatabase();
        if(!installed(db))return "";
        long count=DatabaseUtils.longForQuery(db,"SELECT count(*) FROM feature_posting",null);
        long images=DatabaseUtils.longForQuery(db,"SELECT count(*) FROM feature_state",null);
        // Some platform SQLite builds have no dbstat. Keep the fallback explicitly approximate.
        long bytes=0;
        try(Cursor c=db.rawQuery("SELECT sum(pgsize) FROM dbstat WHERE name IN ('feature_meta','feature_state',"
                +"'feature_posting','feature_reverse','feature_dirty','feature_errors')",null)){
            if(c.moveToFirst())bytes=c.getLong(0);
        }catch(android.database.sqlite.SQLiteException unsupported){ /* estimate below */ }
        return Ui.integer(count)+" 条 · "+(bytes>0?"":"约 ")+android.text.format.Formatter.formatShortFileSize(
                library.appContext(),bytes>0?bytes:count*25+images*12+24576);
    }

    private static Progress progress(SQLiteDatabase db){
        try(Cursor c=db.rawQuery(META,null)){
            return !c.moveToFirst()?null:new Progress(c.getString(0),c.getString(1),c.getLong(2),
                    c.getLong(3),c.getLong(4),c.getInt(5)!=0);
        }
    }

    private static Progress install(SQLiteDatabase db,String key){
        if(installed(db)){
            Progress p=progress(db);
            if(p!=null&&key.equals(p.key))return p;
        }
        db.beginTransactionNonExclusive();
        try{
            discard(db);
            db.execSQL("CREATE TABLE feature_meta(id INTEGER PRIMARY KEY,fingerprint TEXT NOT NULL,generation TEXT NOT NULL,"
                    +"cursor INTEGER NOT NULL,ceiling INTEGER NOT NULL,processed INTEGER NOT NULL,complete INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE feature_state(media_id INTEGER PRIMARY KEY REFERENCES "+SCORE
                    +"(media_id) ON DELETE CASCADE,status INTEGER NOT NULL,ticket BLOB)");
            db.execSQL("CREATE INDEX feature_dirty ON feature_state(media_id) WHERE status=0");
            db.execSQL("CREATE INDEX feature_errors ON feature_state(media_id) WHERE status=2");
            db.execSQL("CREATE TABLE feature_posting(feature_id INTEGER NOT NULL,media_id INTEGER NOT NULL"
                    +" REFERENCES feature_state(media_id) ON DELETE CASCADE,PRIMARY KEY(feature_id,media_id)) WITHOUT ROWID");
            db.execSQL("CREATE INDEX feature_reverse ON feature_posting(media_id)");
            db.execSQL("CREATE TRIGGER feature_new_score AFTER INSERT ON "+SCORE+MARK);
            db.execSQL("CREATE TRIGGER feature_changed_score AFTER UPDATE OF model,scores,media_id,uri ON "+SCORE
                    +" WHEN OLD.model IS NOT NEW.model OR OLD.media_id IS NOT NEW.media_id OR OLD.scores IS NOT NEW.scores"
                    +" OR (OLD.uri='"+ModelRecommendationArchive.PENDING+"')<>(NEW.uri='"+ModelRecommendationArchive.PENDING+"')"+MARK);
            db.execSQL("INSERT INTO feature_meta SELECT 1,?,lower(hex(randomblob(16))),0,coalesce(max(media_id),0),0,0 FROM "+SCORE,
                    new Object[]{key});
            Progress p=progress(db);
            db.setTransactionSuccessful();
            return p;
        }finally{db.endTransaction();}
    }

    /** Only one writer. A term change can interrupt a page but never rewinds committed work. */
    static String ensure(AssistStore store,FeatureLexicon lex,CancellationSignal signal,Consumer<String> notify){
        return build(store,lex,signal,notify,BATCH);
    }

    static String build(AssistStore store,FeatureLexicon lex,CancellationSignal signal,Consumer<String> notify,int width){
        if(width<1||width>WINDOW)throw new IllegalArgumentException();
        while(!WRITER.tryLock()){
            signal.throwIfCanceled();
            android.os.SystemClock.sleep(12);
        }
        try{
            var db=store.db();
            signal.throwIfCanceled();
            Progress p=install(db,lex.fingerprint);
            if(p.complete&&!dirty(db))return p.generation;
            try(var budget=PerformanceBudget.batch(store.library.appContext())){
                long nextMessage=0;
                long lastDirty=0;
                int stalled=0;
                while(true){
                    signal.throwIfCanceled();
                    boolean initial=!p.complete;
                    if(!initial&&!dirty(db))return p.generation;
                    long now=android.os.SystemClock.uptimeMillis();
                    if(notify!=null&&now>=nextMessage){
                        notify.accept(initial?"正在准备模型特征索引 · 已处理 "+p.processed+" 张":"正在更新模型特征索引");
                        nextMessage=now+160;
                    }
                    List<Row> page=read(store,lex,p,signal);
                    if(!initial&&!page.isEmpty()){
                        // Limit retries only when active writers repeatedly invalidate the same range.
                        // A restored library can legitimately have hundreds of thousands of queued IDs.
                        long endId=page.get(page.size()-1).id;
                        stalled=endId<=lastDirty?stalled+1:0;
                        if(stalled>8)throw new Updating();
                        lastDirty=endId;
                    }
                    if(page.isEmpty()){
                        if(!initial)return p.generation;
                        db.execSQL("UPDATE feature_meta SET complete=1 WHERE id=1 AND generation=?",new Object[]{p.generation});
                    }
                    for(int first=0;first<page.size();){
                        signal.throwIfCanceled();
                        int size=PerformanceBudget.refresh(store.library.appContext())?Math.min(32,width):width;
                        int end=Math.min(first+size,page.size());
                        commit(db,p,page.subList(first,end));
                        first=end;
                        int delay=PerformanceBudget.yieldMillis(false);
                        if(delay>0)android.os.SystemClock.sleep(delay);
                    }
                    Progress current=progress(db);
                    if(current==null||!current.generation.equals(p.generation))throw new Updating();
                    p=current;
                }
            }
        }finally{WRITER.unlock();}
    }

    private static boolean dirty(SQLiteDatabase db){
        return DatabaseUtils.longForQuery(db,"SELECT EXISTS("+DIRTY+")",null)!=0;
    }

    static boolean ready(SQLiteDatabase db,String generation){
        if(generation==null)return true;
        if(!installed(db))return false;
        return DatabaseUtils.longForQuery(db,"SELECT EXISTS(SELECT 1 FROM feature_meta WHERE id=1"
                +" AND generation=? AND complete=1 AND NOT EXISTS("+DIRTY+"))",new String[]{generation})!=0;
    }

    private static List<Row> read(AssistStore store,FeatureLexicon lex,Progress p,CancellationSignal stop){
        boolean initial=!p.complete;
        String window=initial?"w.media_id>? AND w.media_id<=?":"w.media_id IN("+DIRTY+")";
        String[] args=initial?new String[]{""+p.cursor,""+p.ceiling}:null;
        String query="SELECT w.media_id,s.ticket,w.model,w.uri='"+ModelRecommendationArchive.PENDING+"',"
                +"CASE WHEN typeof(c.payload)='blob' AND length(c.payload)<="+(15+lex.words.length*4)
                +" THEN c.payload END FROM "+SCORE+" w LEFT JOIN feature_state s ON s.media_id=w.media_id"
                +store.candidateJoin()+" WHERE "+window+" ORDER BY w.media_id LIMIT "+WINDOW;
        var rows=new ArrayList<Row>();
        Map<Long,Integer> fallback=new HashMap<>();
        try(Cursor c=store.db().rawQuery(query,args,stop)){
            while(c.moveToNext()){
                stop.throwIfCanceled();
                long id=c.getLong(0);
                boolean skip=!store.engine.id.equals(c.getString(2))||c.getInt(3)!=0;
                int[] features=skip?null:AssistRank.mappingCandidates(store.engine,lex.words,c.getBlob(4));
                if(!skip&&features==null)fallback.put(id,rows.size());
                rows.add(new Row(id,c.getBlob(1),features,skip));
            }
        }
        if(!fallback.isEmpty()){
            String sql="SELECT media_id,scores FROM "+SCORE+" WHERE typeof(scores)='blob' AND length(scores)<="
                    +(lex.words.length+1)+" AND media_id IN("+BulkMetadataEdit.marks(fallback.size())+")";
            try(Cursor c=store.db().rawQuery(sql,fallback.keySet().stream().map(String::valueOf).toArray(String[]::new),stop)){
                while(c.moveToNext()){
                    stop.throwIfCanceled();
                    int slot=fallback.get(c.getLong(0));
                    Row old=rows.get(slot);
                    byte[] encoded=AssistRank.encodeCandidates(store.library.appContext(),store.engine,c.getBlob(1));
                    rows.set(slot,new Row(old.id,old.ticket,AssistRank.mappingCandidates(store.engine,lex.words,encoded),false));
                }
            }catch(IOException error){throw new IllegalStateException("模型词表不可用",error);}
        }
        return rows;
    }

    private static void commit(SQLiteDatabase db,Progress p,List<Row> rows){
        db.beginTransactionNonExclusive();
        try(SQLiteStatement fresh=db.compileStatement("INSERT OR IGNORE INTO feature_state(media_id,status)"
                    +" SELECT media_id,? FROM "+SCORE+" WHERE media_id=?");
            SQLiteStatement queued=db.compileStatement("UPDATE feature_state SET status=?,ticket=NULL"
                    +" WHERE media_id=? AND status=0 AND ticket=?");
            PostingBatch post=new PostingBatch(db)){
            Progress current=progress(db);
            if(current==null||!current.generation.equals(p.generation))throw new Updating();
            for(Row row:rows){
                SQLiteStatement write=row.ticket==null?fresh:queued;
                write.bindLong(1,row.skip?3:row.features==null?2:1);
                write.bindLong(2,row.id);
                if(row.ticket!=null)write.bindBlob(3,row.ticket);
                // An intervening REPLACE installs a new queue ticket even with identical file metadata.
                if(write.executeUpdateDelete()!=1||row.features==null)continue;
                for(int packed:row.features)post.add(packed>>>8,row.id);
            }
            post.flush();
            if(!p.complete)db.execSQL("UPDATE feature_meta SET cursor=?,processed=processed+? WHERE id=1",
                    new Object[]{rows.get(rows.size()-1).id,rows.size()});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    /** Stay below SQLite's 999-variable limit and amortize JNI calls across each page. */
    private static final class PostingBatch implements AutoCloseable {
        private static final int SIZE=192;
        final SQLiteDatabase db;
        private final long[] pairs=new long[SIZE*2];
        private SQLiteStatement full;
        private int n;
        PostingBatch(SQLiteDatabase db){this.db=db;}
        void add(int feature,long media){
            pairs[n++]=feature;
            pairs[n++]=media;
            if(n==pairs.length)flush();
        }
        void flush(){
            if(n==0)return;
            boolean tail=n!=pairs.length;
            SQLiteStatement statement=tail?null:full;
            if(statement==null){
                statement=db.compileStatement("INSERT INTO feature_posting(feature_id,media_id) VALUES "
                        +String.join(",",Collections.nCopies(n/2,"(?,?)")));
                if(!tail)full=statement;
            }
            try{
                for(int i=0;i<n;i++)statement.bindLong(i+1,pairs[i]);
                statement.execute();
                n=0;
            }finally{if(tail)statement.close();}
        }
        public void close(){if(full!=null)full.close();}
    }
}
