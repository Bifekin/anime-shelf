package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import java.util.*;
import java.util.concurrent.*;

final class GlobalSearch {
    private static final String LIVE="m.deleted=0 AND m.excluded=0";
    private static final String LIKE=" LIKE ? ESCAPE '\\'";
    private static final String TAGS="SELECT mt.media_id FROM media_tags mt";
    private static final String FOLDERS="COALESCE(NULLIF(m.path,''),m.volume||'/'||COALESCE(m.relative_path,''))";
    private static final String METADATA="COALESCE(m.mime,'')||' '||COALESCE(m.extension,'')||' '"
            +"||COALESCE(m.camera_make,'')||' '||COALESCE(m.camera_model,'')||' '||COALESCE(m.lens,'')||' '"
            +"||m.width||'×'||m.height||' '||COALESCE(date(NULLIF(m.date_modified,0)/1000,'unixepoch','localtime'),'')||' '"
            +"||COALESCE(date(NULLIF(m.date_taken,0)/1000,'unixepoch','localtime'),'')";
    private static final String STATUS="(CASE WHEN m.rating=0 THEN '未评级' ELSE m.rating||' 星 '||m.rating||'星' END)"
            +"||CASE WHEN m.favorite=1 THEN ' 收藏夹' ELSE '' END"
            +"||CASE WHEN m.offline=1 THEN ' 离线媒体' ELSE '' END"
            +"||CASE WHEN m.is_video=1 THEN ' 视频' ELSE ' 图片' END"
            +"||CASE WHEN m.gps_present=1 THEN ' GPS 定位' ELSE '' END"
            +"||CASE WHEN NOT EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id) THEN ' 无标签' ELSE '' END"
            +"||CASE WHEN EXISTS(SELECT 1 FROM sidecar_jobs j WHERE j.media_id=m.id AND j.status<>'SAVED')"
            +" THEN ' 待保存元数据' ELSE '' END";

    private static final ExecutorService SUMMARY_POOL = Executors.newFixedThreadPool(
            Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())),
            r -> {
                Thread t = new Thread(r, "GlobalSearch-Summary");
                t.setDaemon(true);
                return t;
            });

    enum Category {
        FILES("文件名","匹配媒体文件名", "m.name"+LIKE),
        PATHS("文件夹和路径","匹配相对目录、完整路径或存储卷",
                "("+FOLDERS+LIKE+" OR m.relative_path"+LIKE+" OR m.volume"+LIKE+")"),
        TAGS("标签和别名","匹配标签名称或历史别名",
                "m.id IN("+GlobalSearch.TAGS+" JOIN tags t ON t.id=mt.tag_id WHERE t.name"+LIKE
                        +" UNION "+GlobalSearch.TAGS+" JOIN tag_aliases a ON a.tag_id=mt.tag_id WHERE a.alias"+LIKE+")"),
        GROUPS("标签组","按匹配的标签组查找所含标签的媒体",
                "m.id IN("+GlobalSearch.TAGS+" JOIN tag_group_items gi ON gi.tag_id=mt.tag_id"
                        +" JOIN tag_groups g ON g.id=gi.group_id WHERE g.name"+LIKE+")"),
        ALBUMS("普通相册","匹配相册名称并查找其中的媒体",
                "m.id IN(SELECT ai.media_id FROM album_items ai JOIN albums a ON a.id=ai.album_id"
                        +" WHERE a.is_smart=0 AND a.name"+LIKE+")"),
        SMART_ALBUMS("智能相册","匹配相册名称并计算当前规则的结果",null),
        METADATA("媒体属性","匹配格式、分辨率、修改或拍摄日期、相机和镜头", "("+GlobalSearch.METADATA+")"+LIKE),
        STATUS("评分和状态","匹配星级、收藏、离线、类型和待保存状态", "("+GlobalSearch.STATUS+")"+LIKE),
        MODELS("模型推荐标签","匹配模型名称并查找已有识别结果的图片",null);

        final String label,description,predicate;
        Category(String label,String description,String predicate){
            this.label=label;
            this.description=description;
            this.predicate=predicate;
        }

        String[] args(String pattern){
            int size=(int)predicate.chars().filter(c->c=='?').count();
            String[] args=new String[size];
            Arrays.fill(args,pattern);
            return args;
        }
    }

    static void ensure(SQLiteDatabase sql){
        sql.execSQL("CREATE TABLE IF NOT EXISTS global_search_media("
                +"token TEXT NOT NULL,media_id INTEGER NOT NULL REFERENCES media(id) ON DELETE CASCADE,"
                +"created INTEGER NOT NULL,PRIMARY KEY(token,media_id))");
        sql.execSQL("CREATE INDEX IF NOT EXISTS idx_global_search_media_id ON global_search_media(media_id)");
        sql.execSQL("CREATE INDEX IF NOT EXISTS idx_global_search_created ON global_search_media(created)");
        ensureFts5(sql);
    }

    private static void ensureFts5(SQLiteDatabase sql){
        try{
            boolean existed=false;
            try(Cursor c=sql.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='media_fts'",null)){
                existed=c.moveToFirst();
            }
            if(!existed){
                sql.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS media_fts USING fts5("
                        +"name,relative_path,path,content='media',content_rowid='id',tokenize='trigram')");
                sql.execSQL("INSERT INTO media_fts(media_fts) VALUES('rebuild')");
            }
            sql.execSQL("CREATE TRIGGER IF NOT EXISTS media_fts_ai AFTER INSERT ON media BEGIN "
                    +"INSERT INTO media_fts(rowid,name,relative_path,path) VALUES(new.id,new.name,new.relative_path,new.path); END");
            sql.execSQL("CREATE TRIGGER IF NOT EXISTS media_fts_ad AFTER DELETE ON media BEGIN "
                    +"INSERT INTO media_fts(media_fts,rowid,name,relative_path,path) VALUES('delete',old.id,old.name,old.relative_path,old.path); END");
            sql.execSQL("CREATE TRIGGER IF NOT EXISTS media_fts_au AFTER UPDATE OF name,relative_path,path ON media BEGIN "
                    +"INSERT INTO media_fts(media_fts,rowid,name,relative_path,path) VALUES('delete',old.id,old.name,old.relative_path,old.path);"
                    +"INSERT INTO media_fts(rowid,name,relative_path,path) VALUES(new.id,new.name,new.relative_path,new.path); END");
        }catch(Exception ignored){
            // Fall back cleanly on older SQLite builds without FTS5 trigram tokenizer.
        }
    }

    static boolean hasFts5(SQLiteDatabase sql){
        try(Cursor c=sql.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='media_fts'",null)){
            return c.moveToFirst();
        }catch(Exception ignored){
            return false;
        }
    }

    static String ftsTrigramQuery(String term){
        if(term==null)return null;
        String clean=term.trim();
        if(clean.length()<3)return null;
        for(int i=0;i<clean.length();i++){
            char ch=clean.charAt(i);
            if(ch=='"'||ch=='*'||ch=='%'||ch=='_'||ch=='\\'||Character.isISOControl(ch))return null;
        }
        return "\""+clean+"\"";
    }

    static Map<Category,Integer> summaries(AppDatabase db,String term){
        return summaries(db,term,new CancellationSignal());
    }

    static Map<Category,Integer> summaries(AppDatabase db,String term,CancellationSignal cancellation){
        if(cancellation==null)cancellation=new CancellationSignal();
        checkCanceled(cancellation);
        if(term==null||term.trim().isEmpty())return new LinkedHashMap<>();
        String pattern=pattern(term);
        SQLiteDatabase sql=db.getReadableDatabase();
        String ftsCandidate=ftsTrigramQuery(term);
        String ftsTerm=ftsCandidate!=null&&hasFts5(sql)?ftsCandidate:null;

        Category[] cats=Category.values();
        List<CancellationSignal> childSignals=new ArrayList<>(cats.length);
        for(int i=0;i<cats.length;i++)childSignals.add(new CancellationSignal());
        List<Future<Integer>> futures=new ArrayList<>(cats.length);
        Map<Category,Integer> results=new LinkedHashMap<>();
        try{
            cancellation.setOnCancelListener(()->{
                for(CancellationSignal child:childSignals)child.cancel();
            });
            checkCanceled(cancellation);
            for(int i=0;i<cats.length;i++){
                final Category category=cats[i];
                final CancellationSignal child=childSignals.get(i);
                futures.add(SUMMARY_POOL.submit(()->{
                    checkCanceled(child);
                    if(category==Category.SMART_ALBUMS){
                        Set<Long> ids=new HashSet<>();
                        collectSmartMatches(db,sql,pattern,child,ids);
                        return ids.size();
                    }
                    SmartRule.Sql filter=predicate(category,term,pattern,ftsTerm);
                    if(filter==null)return 0;
                    try(Cursor c=sql.rawQuery("SELECT COUNT(*) FROM media m WHERE "+LIVE+" AND ("+filter.where+")",
                            filter.args.toArray(new String[0]),child)){
                        return c.moveToFirst()?c.getInt(0):0;
                    }
                }));
            }

            for(int i=0;i<cats.length;i++){
                checkCanceled(cancellation);
                int count;
                try{
                    count=futures.get(i).get();
                }catch(ExecutionException ex){
                    Throwable cause=ex.getCause();
                    if(cause instanceof OperationCanceledException)throw (OperationCanceledException)cause;
                    if(cause instanceof RuntimeException)throw (RuntimeException)cause;
                    throw new RuntimeException(cause);
                }catch(InterruptedException ie){
                    Thread.currentThread().interrupt();
                    throw new OperationCanceledException();
                }
                if(count>0)results.put(cats[i],count);
            }
        }finally{
            cancellation.setOnCancelListener(null);
            for(CancellationSignal child:childSignals)child.cancel();
            for(Future<Integer> f:futures)f.cancel(true);
        }
        checkCanceled(cancellation);
        return results;
    }

    static LibraryQuery snapshot(AppDatabase db,String term,Collection<Category> selected){
        return snapshot(db,term,selected,new CancellationSignal());
    }

    static LibraryQuery snapshot(AppDatabase db,String term,Collection<Category> selected,CancellationSignal cancellation){
        if(cancellation==null)cancellation=new CancellationSignal();
        checkCanceled(cancellation);
        SQLiteDatabase sql=db.getWritableDatabase();
        String token=UUID.randomUUID().toString();
        String trimmed=term==null?"":term.trim();
        if(trimmed.isEmpty()||selected==null||selected.isEmpty()){
            LibraryQuery empty=new LibraryQuery();
            empty.mode="globalSearch";
            empty.rule=token;
            empty.categoryCover=false;
            return empty;
        }
        String pattern=pattern(trimmed);
        String ftsCandidate=ftsTrigramQuery(trimmed);
        String ftsTerm=ftsCandidate!=null&&hasFts5(sql)?ftsCandidate:null;
        long now=System.currentTimeMillis();
        sql.beginTransactionNonExclusive();
        try{
            Set<Long> ids=new HashSet<>();
            for(Category category:selected){
                checkCanceled(cancellation);
                if(category==Category.SMART_ALBUMS){
                    collectSmartMatches(db,sql,pattern,cancellation,ids);
                }else{
                    SmartRule.Sql filter=predicate(category,term,pattern,ftsTerm);
                    if(filter!=null)collectMatches(sql,filter,cancellation,ids);
                }
            }
            checkCanceled(cancellation);
            sql.delete("global_search_media","created<?",new String[]{Long.toString(now-SelectionStore.MAX_AGE)});
            saveMatches(sql,token,now,ids,cancellation);
            checkCanceled(cancellation);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        LibraryQuery query=new LibraryQuery();
        query.mode="globalSearch";
        query.rule=token;
        query.categoryCover=false;
        return query;
    }

    static void discardSnapshot(AppDatabase db,String token){
        db.getWritableDatabase().delete("global_search_media","token=?",new String[]{token});
    }

    private static SmartRule.Sql predicate(Category category,String term,String pattern,String ftsTerm){
        if(category==Category.MODELS){
            String filter=models(term);
            return filter==null?null:new SmartRule.Sql(filter,Collections.emptyList());
        }
        if(ftsTerm!=null&&category==Category.FILES){
            return new SmartRule.Sql(
                    "m.id IN(SELECT rowid FROM media_fts WHERE name MATCH ?) AND m.name"+LIKE,
                    Arrays.asList(ftsTerm,pattern));
        }
        if(ftsTerm!=null&&category==Category.PATHS&&term!=null&&term.indexOf('/')<0){
            return new SmartRule.Sql(
                    "(m.id IN(SELECT rowid FROM media_fts WHERE media_fts MATCH ?) OR m.volume"+LIKE+") AND "+category.predicate,
                    Arrays.asList(ftsTerm,pattern,pattern,pattern,pattern));
        }
        return new SmartRule.Sql(category.predicate,Arrays.asList(category.args(pattern)));
    }

    private static void collectSmartMatches(AppDatabase db,SQLiteDatabase sql,String pattern,CancellationSignal cancellation,Set<Long> ids){
        List<Long> albums=new ArrayList<>();
        try(Cursor c=sql.rawQuery("SELECT id FROM albums WHERE is_smart=1 AND name"+LIKE,new String[]{pattern},cancellation)){
            while(c.moveToNext()){
                checkCanceled(cancellation);
                albums.add(c.getLong(0));
            }
        }
        for(long id:albums){
            checkCanceled(cancellation);
            collectMatches(sql,AlbumRules.sql(db,id),cancellation,ids);
        }
    }

    private static void collectMatches(SQLiteDatabase sql,SmartRule.Sql filter,CancellationSignal cancellation,Set<Long> ids){
        try(Cursor c=sql.rawQuery("SELECT m.id FROM media m WHERE "+LIVE+" AND ("+filter.where+")",
                filter.args.toArray(new String[0]),cancellation)){
            int visited=0;
            while(c.moveToNext()){
                if((visited++&127)==0)checkCanceled(cancellation);
                ids.add(c.getLong(0));
            }
        }
    }

    private static void saveMatches(SQLiteDatabase sql,String token,long created,Set<Long> ids,CancellationSignal cancellation){
        Iterator<Long> matches=ids.iterator();
        for(int remaining=ids.size();remaining>0;remaining-=400){
            checkCanceled(cancellation);
            int count=Math.min(400,remaining);
            Object[] args=new Object[count+2];
            args[0]=token;
            args[1]=created;
            for(int i=2;i<args.length;i++)args[i]=matches.next();
            sql.execSQL("INSERT INTO global_search_media(token,media_id,created) SELECT ?,id,? FROM media WHERE id IN("
                    +BulkMetadataEdit.marks(count)+")",args);
        }
    }

    private static void checkCanceled(CancellationSignal cancellation){
        if(Thread.currentThread().isInterrupted())throw new OperationCanceledException();
        if(cancellation!=null)cancellation.throwIfCanceled();
    }

    private static String models(String term){
        if(!BuildConfig.AUTO_TAG)return null;
        String keyword=term.trim().toLowerCase(Locale.ROOT);
        StringJoiner matches=new StringJoiner(" OR ","(",")").setEmptyValue("");
        for(AssistEngine engine:AssistEngine.values()){
            if(engine.title.toLowerCase(Locale.ROOT).contains(keyword))matches.add(AssistStore.cached(engine));
        }
        return matches.length()==0?null:AutoTagStore.LIVE+" AND "+matches;
    }

    private static String pattern(String term){return "%"+LibraryQuery.escape(term.trim())+"%";}
}
