package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import java.util.*;
import java.util.concurrent.*;

final class GlobalSearch {
    static String live(){return "m.deleted=0 AND m.excluded=0"
            +com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
            +com.animeshelf.app.hidden.HiddenSql.notPending("m");}
    // SQLite can otherwise walk every visible row via idx_media_hidden_state before
    // checking a short list of matching IDs. NOT INDEXED still permits rowid lookups.
    static final class IdFilter extends SmartRule.Sql {
        IdFilter(String where,List<String> args){super(where,args);}
    }

    static String mediaSource(SmartRule.Sql filter){
        return filter instanceof IdFilter?"media m NOT INDEXED":"media m";
    }

    private static final String LIKE=" LIKE ? ESCAPE '\\'";
    private static final String TAGS="SELECT mt.media_id FROM media_tags mt";
    private static final String FOLDERS="COALESCE(NULLIF(m.path,''),m.volume||'/'||COALESCE(m.relative_path,''))";
    private static final String METADATA="COALESCE(m.mime,'')||' '||COALESCE(m.extension,'')||' '"
            +"||COALESCE(m.camera_make,'')||' '||COALESCE(m.camera_model,'')||' '||COALESCE(m.lens,'')||' '"
            +"||m.width||'×'||m.height||' '||COALESCE(date(NULLIF(m.date_modified,0)/1000,'unixepoch','localtime'),'')||' '"
            +"||COALESCE(date(NULLIF(m.date_taken,0)/1000,'unixepoch','localtime'),'')";
    private static final String NON_ASCII_META_SCOPE="(camera_make IS NOT NULL OR camera_model IS NOT NULL OR lens IS NOT NULL OR mime>'~' OR extension>'~')";
    private static final String NON_ASCII_META_ITEM_SCOPE="(m.camera_make IS NOT NULL OR m.camera_model IS NOT NULL OR m.lens IS NOT NULL OR m.mime>'~' OR m.extension>'~')";
    private static final String NON_ASCII_META_ITEM_MATCH="(m.camera_make"+LIKE+" OR m.camera_model"+LIKE+" OR m.lens"+LIKE+" OR m.mime"+LIKE+" OR m.extension"+LIKE+")";
    private static final String STATUS="(CASE WHEN m.rating=0 THEN '未评级' ELSE m.rating||' 星 '||m.rating||'星' END)"
            +"||CASE WHEN m.favorite=1 THEN ' 收藏夹' ELSE '' END"
            +"||CASE WHEN m.offline=1 THEN ' 离线媒体' ELSE '' END"
            +"||CASE WHEN m.is_video=1 THEN ' 视频' ELSE ' 图片' END"
            +"||CASE WHEN m.gps_present=1 THEN ' GPS 定位' ELSE '' END"
            +"||CASE WHEN NOT EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id) THEN ' 无标签' ELSE '' END"
            +"||CASE WHEN EXISTS(SELECT 1 FROM sidecar_jobs j WHERE j.media_id=m.id AND j.status<>'SAVED')"
            +" THEN ' 待保存元数据' ELSE '' END";
    private static final String STATUS_ALPHABET="012345 未评级星收藏夹离线媒体视频图片gps定位无标签待保存元数据";
    private static final String BIGRAM_SYNC_KEY="bigram_synced_id";
    private static final Object BIGRAM_SYNC_LOCK=new Object();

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
        MODELS("模型名称（旧）","按旧版模型名称及识别记录匹配",null),
        MODEL_FEATURES("模型特征","搜索已识别图片的特征原文和中文译名，无需先打标",null),
        IMAGE_TEXT("图片内文字","仅搜索已保存的图片文字，按同一行连续匹配",null);

        static EnumSet<Category> regular(){
            return EnumSet.range(FILES,STATUS);
        }
        static boolean entity(Category field){
            return field==ALBUMS||field==SMART_ALBUMS||field==GROUPS;
        }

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
        ensureBigramsSchema(sql);
    }

    // An older SQLite may not understand module_list. Only skip the existing creation
    // probe if the engine returns a populated module list that explicitly omits FTS5.
    static boolean canProbeFts5(SQLiteDatabase sql){
        try(Cursor modules=sql.rawQuery("PRAGMA module_list",null)){
            if(!modules.moveToFirst()) return true;
            do {
                if("fts5".equalsIgnoreCase(modules.getString(0))) return true;
            } while(modules.moveToNext());
            return false;
        }catch(android.database.sqlite.SQLiteException unknown){
            return true;
        }
    }

    private static void ensureFts5(SQLiteDatabase sql){
        try{
            boolean existed=false;
            try(Cursor c=sql.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='media_fts'",null)){
                existed=c.moveToFirst();
            }
            if(!existed){
                if(!canProbeFts5(sql))return;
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

    private static void ensureBigramsSchema(SQLiteDatabase sql){
        sql.execSQL("CREATE TABLE IF NOT EXISTS media_bigrams("
                +"gram TEXT NOT NULL,media_id INTEGER NOT NULL,"
                +"PRIMARY KEY(gram,media_id)) WITHOUT ROWID");
        sql.execSQL("CREATE INDEX IF NOT EXISTS idx_bigrams_media ON media_bigrams(media_id)");
        sql.execSQL("CREATE TABLE IF NOT EXISTS media_bigram_dirty(media_id INTEGER PRIMARY KEY)");
        sql.execSQL("INSERT OR IGNORE INTO library_settings(key,value) VALUES('"+BIGRAM_SYNC_KEY+"','0')");
        sql.execSQL("CREATE TRIGGER IF NOT EXISTS media_bigrams_ad AFTER DELETE ON media BEGIN "
                +"DELETE FROM media_bigrams WHERE media_id=OLD.id;"
                +"DELETE FROM media_bigram_dirty WHERE media_id=OLD.id; END");
        sql.execSQL("CREATE TRIGGER IF NOT EXISTS media_bigrams_au AFTER UPDATE OF name,relative_path,path,volume ON media BEGIN "
                +"INSERT OR IGNORE INTO media_bigram_dirty(media_id) VALUES(NEW.id); END");
        sql.execSQL("CREATE TRIGGER IF NOT EXISTS media_bigrams_ai AFTER INSERT ON media "
                +"WHEN NEW.id<=CAST(COALESCE((SELECT value FROM library_settings WHERE key='"+BIGRAM_SYNC_KEY+"'),'0') AS INTEGER) BEGIN "
                +"INSERT OR IGNORE INTO media_bigram_dirty(media_id) VALUES(NEW.id); END");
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

    /**
     * Returns a normalized 2-char non-ASCII (e.g. CJK/Kana/Hangul) bigram key for queries that
     * FTS5 trigram cannot index (length == 2), or a non-ASCII 2-gram fallback when FTS5 is absent.
     */
    static String cjkBigramQuery(String term){
        if(term==null)return null;
        String clean=term.trim();
        if(clean.length()!=2)return null;
        char c0=clean.charAt(0),c1=clean.charAt(1);
        if(isSpecialSearchChar(c0)||isSpecialSearchChar(c1))return null;
        if(c0<=0x7F&&c1<=0x7F)return null;
        return clean.toLowerCase(Locale.ROOT);
    }

    private static boolean isSpecialSearchChar(char ch){
        return ch=='%'||ch=='_'||ch=='\\'||Character.isISOControl(ch);
    }

    private static boolean hasNonAsciiOtherThanTimes(String term){
        for(int i=0;i<term.length();i++){
            char ch=term.charAt(i);
            if(ch>0x7F&&ch!='×')return true;
        }
        return false;
    }

    static boolean canMatchStatus(String term){
        if(term==null)return false;
        String lower=term.trim().toLowerCase(Locale.ROOT);
        if(lower.isEmpty())return false;
        for(int i=0;i<lower.length();i++){
            if(STATUS_ALPHABET.indexOf(lower.charAt(i))<0)return false;
        }
        return true;
    }

    static void syncBigrams(AppDatabase db){
        ensureBigramsSynced(db);
    }

    static boolean ensureBigramsSynced(AppDatabase db){
        if(db==null)return false;
        try{
            SQLiteDatabase readable=db.getReadableDatabase();
            if(isBigramIndexUpToDate(readable))return true;
            SQLiteDatabase writable=db.getWritableDatabase();
            synchronized(BIGRAM_SYNC_LOCK){
                if(isBigramIndexUpToDate(writable))return true;
                // Claim, rebuild and acknowledge the same bounded set under one writer lock.
                // Bound a maintenance pass even under continuous concurrent imports.
                for(int batch=0;batch<512&&!isBigramIndexUpToDate(writable);batch++){
                    if(Thread.currentThread().isInterrupted())return false;
                    writable.beginTransactionNonExclusive();
                    try{
                        long syncedId=readBigramSyncedId(writable);
                        long maxId=syncedId;
                        try(Cursor rows=writable.rawQuery("SELECT MAX(id) FROM (SELECT id FROM media WHERE id>? ORDER BY id LIMIT 400)",
                                new String[]{Long.toString(syncedId)})){
                            if(rows.moveToFirst()&&!rows.isNull(0))maxId=rows.getLong(0);
                        }
                        List<Long> dirtyIds=new ArrayList<>();
                        try(Cursor c=writable.rawQuery("SELECT media_id FROM media_bigram_dirty LIMIT 400",null)){
                            while(c.moveToNext())dirtyIds.add(c.getLong(0));
                        }
                        HashSet<String> grams=new HashSet<>(16);
                        try(SQLiteStatement insert=writable.compileStatement(
                                "INSERT OR IGNORE INTO media_bigrams(gram,media_id) VALUES(?,?)")){
                            if(!dirtyIds.isEmpty()){
                                try(SQLiteStatement del=writable.compileStatement("DELETE FROM media_bigrams WHERE media_id=?")){
                                    for(long id:dirtyIds){
                                        del.bindLong(1,id);
                                        del.executeUpdateDelete();
                                    }
                                }
                                for(int start=0;start<dirtyIds.size();start+=400){
                                    int end=Math.min(start+400,dirtyIds.size());
                                    String[] args=new String[end-start];
                                    for(int i=start;i<end;i++)args[i-start]=Long.toString(dirtyIds.get(i));
                                    try(Cursor rows=writable.rawQuery(
                                            "SELECT id,name,relative_path,path,volume FROM media WHERE id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                                        indexCursorRows(rows,grams,insert);
                                    }
                                    writable.execSQL("DELETE FROM media_bigram_dirty WHERE media_id IN("+BulkMetadataEdit.marks(args.length)+")",args);
                                }
                            }
                            if(maxId>syncedId){
                                try(Cursor rows=writable.rawQuery(
                                        "SELECT id,name,relative_path,path,volume FROM media WHERE id>? AND id<=? ORDER BY id",
                                        new String[]{Long.toString(syncedId),Long.toString(maxId)})){
                                    indexCursorRows(rows,grams,insert);
                                }
                                writable.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES('"+BIGRAM_SYNC_KEY+"',?)",
                                        new Object[]{Long.toString(maxId)});
                            }
                        }
                        writable.setTransactionSuccessful();
                    }finally{
                        writable.endTransaction();
                    }
                }
                return isBigramIndexUpToDate(writable);
            }
        }catch(Exception ignored){
            return false;
        }
    }

    static boolean isBigramIndexUpToDate(SQLiteDatabase sql){
        try(Cursor c=sql.rawQuery(
                "SELECT CAST(COALESCE((SELECT value FROM library_settings WHERE key='"+BIGRAM_SYNC_KEY+"'),'0') AS INTEGER),"
                        +"COALESCE((SELECT MAX(id) FROM media),0),"
                        +"EXISTS(SELECT 1 FROM media_bigram_dirty)",null)){
            if(!c.moveToFirst())return false;
            if(c.getLong(0)<c.getLong(1)||c.getInt(2)!=0)return false;
            try(Cursor table=sql.rawQuery("SELECT 1 FROM sqlite_master WHERE name='media_bigrams'",null)){
                return table.moveToFirst();
            }
        }catch(Exception ignored){
            return false;
        }
    }

    private static long readBigramSyncedId(SQLiteDatabase sql){
        try(Cursor c=sql.rawQuery("SELECT value FROM library_settings WHERE key='"+BIGRAM_SYNC_KEY+"'",null)){
            if(c.moveToFirst()){
                String v=c.getString(0);
                if(v!=null)return Long.parseLong(v);
            }
        }catch(Exception ignored){}
        return 0L;
    }

    private static void indexCursorRows(Cursor rows,HashSet<String> grams,SQLiteStatement insert){
        while(rows.moveToNext()){
            long id=rows.getLong(0);
            grams.clear();
            collectNonAsciiBigrams(rows.getString(1),grams);
            collectNonAsciiBigrams(rows.getString(2),grams);
            collectNonAsciiBigrams(rows.getString(3),grams);
            collectNonAsciiBigrams(rows.getString(4),grams);
            if(grams.isEmpty())continue;
            for(String g:grams){
                insert.bindString(1,g);
                insert.bindLong(2,id);
                insert.executeInsert();
            }
        }
    }

    private static void collectNonAsciiBigrams(String text,HashSet<String> out){
        if(text==null)return;
        int len=text.length();
        if(len<2)return;
        for(int i=0;i<len-1;i++){
            char c0=text.charAt(i),c1=text.charAt(i+1);
            if(c0>0x7F||c1>0x7F){
                out.add(new String(new char[]{Character.toLowerCase(c0),Character.toLowerCase(c1)}));
            }
        }
    }

    static Map<Category,Integer> summaries(AppDatabase db,String term){
        return summaries(db,term,new CancellationSignal());
    }

    static Map<Category,Integer> summaries(AppDatabase db,String term,CancellationSignal cancellation){
        if(cancellation==null)cancellation=new CancellationSignal();
        checkCanceled(cancellation);
        String trimmed=term==null?"":term.trim();
        if(trimmed.isEmpty())return new LinkedHashMap<>();
        String pattern=pattern(trimmed);
        SQLiteDatabase sql=db.getReadableDatabase();
        String ftsCandidate=ftsTrigramQuery(trimmed);
        String ftsTerm=ftsCandidate!=null&&hasFts5(sql)?ftsCandidate:null;
        String bigramCandidate=ftsTerm==null?cjkBigramQuery(trimmed):null;
        String bigramTerm=bigramCandidate!=null&&isBigramIndexUpToDate(db.getReadableDatabase())?bigramCandidate:null;

        // This compatibility API never requests content recognition or the new search index.
        Category[] cats=EnumSet.complementOf(EnumSet.of(Category.MODEL_FEATURES,Category.IMAGE_TEXT)).toArray(new Category[0]);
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
                    SmartRule.Sql filter=predicate(sql,category,trimmed,pattern,ftsTerm,bigramTerm,child);
                    if(filter==null)return 0;
                    checkCanceled(child);
                    try(Cursor c=sql.rawQuery("SELECT COUNT(*) FROM "+mediaSource(filter)+" WHERE "+live()+" AND ("+filter.where+")",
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
        String bigramCandidate=ftsTerm==null?cjkBigramQuery(trimmed):null;
        String bigramTerm=bigramCandidate!=null&&isBigramIndexUpToDate(db.getReadableDatabase())?bigramCandidate:null;
        long now=System.currentTimeMillis();
        sql.beginTransactionNonExclusive();
        try{
            Set<Long> ids=new HashSet<>();
            for(Category category:selected){
                checkCanceled(cancellation);
                if(category==Category.SMART_ALBUMS){
                    collectSmartMatches(db,sql,pattern,cancellation,ids);
                }else{
                    SmartRule.Sql filter=predicate(sql,category,trimmed,pattern,ftsTerm,bigramTerm,cancellation);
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

    static LibraryQuery snapshotIds(AppDatabase db,Collection<Long> ids){
        return snapshotIds(db,ids,new CancellationSignal());
    }

    static LibraryQuery snapshotIds(AppDatabase db,Collection<Long> ids,CancellationSignal signal){
        return snapshotIds(db,ids,signal,null);
    }

    static LibraryQuery snapshotIds(AppDatabase db,Collection<Long> ids,CancellationSignal signal,FeatureSearch features){
        return snapshotSubset(db,ids,signal,features==null?Set.of():features.modelSelection());
    }

    static LibraryQuery snapshotSubset(AppDatabase db,Collection<Long> ids,CancellationSignal signal,Set<Long> protectedIds){
        return snapshotSubset(db,ids,signal,protectedIds,null);
    }

    static LibraryQuery snapshotSubset(AppDatabase db,Collection<Long> ids,CancellationSignal signal,
                                       Set<Long> protectedIds,FeatureSearch features){
        return snapshotSubset(db,ids,signal,protectedIds,features,false);
    }

    static LibraryQuery snapshotSubset(AppDatabase db,Collection<Long> ids,CancellationSignal signal,
                                       Set<Long> protectedIds,FeatureSearch features,boolean onlyOcr){
        SQLiteDatabase sql=db.getWritableDatabase();
        boolean ocr=features!=null&&features.ocrCount()>0;
        String token=(ocr?"mixed:ocr:":protectedIds.isEmpty()?"":protectedIds.size()==ids.size()?"features:":"mixed:")+UUID.randomUUID();
        long now=System.currentTimeMillis();
        Set<Long> unique=new LinkedHashSet<>();
        if(ids!=null){
            for(Long id:ids){
                if(id!=null&&id>0)unique.add(id);
            }
        }
        sql.beginTransactionNonExclusive();
        try{
            sql.delete("global_search_media","created<?",new String[]{Long.toString(now-SelectionStore.MAX_AGE)});
            if(!unique.isEmpty())saveMatches(sql,token,now,unique,signal);
            if(!unique.containsAll(protectedIds))throw new IllegalArgumentException("选区已变化");
            if(token.startsWith("mixed:")&&!protectedIds.isEmpty())saveMatches(sql,token+"#model",now,protectedIds,signal);
            signal.throwIfCanceled();
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        if(ocr)OcrMatches.freeze(token,features,unique,onlyOcr);
        LibraryQuery query=new LibraryQuery();
        query.mode="globalSearch";
        query.rule=token;
        query.categoryCover=false;
        return query;
    }

    static void discardSnapshot(AppDatabase db,String token){
        OcrMatches.discard(token);
        db.getWritableDatabase().delete("global_search_media","token IN (?,?)",new String[]{token,token+"#model"});
    }

    static SmartRule.Sql predicate(SQLiteDatabase sql,Category category,String term,String pattern,
                                           String ftsTerm,String bigramTerm,CancellationSignal cancellation){
        checkCanceled(cancellation);
        if(category==Category.MODEL_FEATURES)throw new IllegalArgumentException("模型特征仅适用于全局实时搜索");
        if(category==Category.IMAGE_TEXT)throw new IllegalArgumentException("图片内文字仅适用于全局实时搜索");
        if(category==Category.MODELS){
            String filter=models(term);
            return filter==null?null:new SmartRule.Sql(filter,Collections.emptyList());
        }
        if(category==Category.STATUS){
            if(!canMatchStatus(term))return null;
            return new SmartRule.Sql(category.predicate,Arrays.asList(category.args(pattern)));
        }
        if(category==Category.METADATA){
            if(hasNonAsciiOtherThanTimes(term)){
                // Non-ASCII terms other than '×' cannot match numeric resolution or ISO dates;
                // probe covering partial index idx_media_camera_meta directly so SQLite never
                // prefers idx_media_live_* and scans 50k+ rows.
                String metaSql="SELECT id FROM media WHERE "+NON_ASCII_META_SCOPE+" AND ("
                        +"camera_make"+LIKE+" OR camera_model"+LIKE+" OR lens"+LIKE
                        +" OR mime"+LIKE+" OR extension"+LIKE+")";
                List<Long> matched=new ArrayList<>();
                String[] metaArgs={pattern,pattern,pattern,pattern,pattern};
                try(Cursor c=sql.rawQuery(metaSql,metaArgs,cancellation)){
                    while(c.moveToNext()){
                        checkCanceled(cancellation);
                        matched.add(c.getLong(0));
                        if(matched.size()>200)break;
                    }
                }
                if(matched.isEmpty())return null;
                if(matched.size()<=200){
                    return new SmartRule.Sql("m.id IN("+joinIds(matched)+")",Collections.emptyList());
                }
                return new SmartRule.Sql("m.id IN("+metaSql+")",Arrays.asList(metaArgs));
            }
            return new SmartRule.Sql(category.predicate,Arrays.asList(category.args(pattern)));
        }
        if(category==Category.TAGS){
            long[] matchedTags=TagSearchIndex.matchingTagIds(sql,term);
            if(matchedTags.length==0)return null;
            if(matchedTags.length<=200){
                StringBuilder in=new StringBuilder("m.id IN(SELECT mt.media_id FROM media_tags mt WHERE mt.tag_id IN(");
                for(int i=0;i<matchedTags.length;i++){
                    if(i>0)in.append(',');
                    in.append(matchedTags[i]);
                }
                in.append("))");
                return new IdFilter(in.toString(),Collections.emptyList());
            }
            return new SmartRule.Sql(category.predicate,Arrays.asList(category.args(pattern)));
        }
        if(category==Category.GROUPS){
            List<Long> groupIds=matchingIds(sql,"SELECT id FROM tag_groups WHERE name"+LIKE,pattern,cancellation);
            if(groupIds.isEmpty())return null;
            if(groupIds.size()<=200){
                return new IdFilter(
                        "m.id IN(SELECT mt.media_id FROM media_tags mt JOIN tag_group_items gi ON gi.tag_id=mt.tag_id WHERE gi.group_id IN("
                                +joinIds(groupIds)+"))",Collections.emptyList());
            }
            return new SmartRule.Sql(category.predicate,Arrays.asList(category.args(pattern)));
        }
        if(category==Category.ALBUMS){
            List<Long> albumIds=matchingIds(sql,"SELECT id FROM albums WHERE is_smart=0 AND name"+LIKE,pattern,cancellation);
            if(albumIds.isEmpty())return null;
            if(albumIds.size()<=200){
                return new IdFilter(
                        "m.id IN(SELECT ai.media_id FROM album_items ai WHERE ai.album_id IN("
                                +joinIds(albumIds)+"))",Collections.emptyList());
            }
            return new SmartRule.Sql(category.predicate,Arrays.asList(category.args(pattern)));
        }
        if(category==Category.FILES){
            if(ftsTerm!=null){
                return new SmartRule.Sql(
                        "m.id IN(SELECT rowid FROM media_fts WHERE name MATCH ?) AND m.name"+LIKE,
                        Arrays.asList(ftsTerm,pattern));
            }
            if(bigramTerm!=null){
                return new IdFilter(
                        "m.id IN(SELECT media_id FROM media_bigrams WHERE gram=?) AND m.name"+LIKE,
                        Arrays.asList(bigramTerm,pattern));
            }
        }
        if(category==Category.PATHS&&term.indexOf('/')<0){
            if(ftsTerm!=null){
                return new SmartRule.Sql(
                        "(m.id IN(SELECT rowid FROM media_fts WHERE media_fts MATCH ?) OR m.volume"+LIKE+") AND "+category.predicate,
                        Arrays.asList(ftsTerm,pattern,pattern,pattern,pattern));
            }
            if(bigramTerm!=null){
                return new IdFilter(
                        "m.id IN(SELECT media_id FROM media_bigrams WHERE gram=?) AND "+category.predicate,
                        Arrays.asList(bigramTerm,pattern,pattern,pattern));
            }
        }
        return new SmartRule.Sql(category.predicate,Arrays.asList(category.args(pattern)));
    }

    private static List<Long> matchingIds(SQLiteDatabase sql,String query,String pattern,CancellationSignal cancellation){
        List<Long> ids=new ArrayList<>();
        try(Cursor c=sql.rawQuery(query,new String[]{pattern},cancellation)){
            while(c.moveToNext()){
                checkCanceled(cancellation);
                ids.add(c.getLong(0));
            }
        }
        return ids;
    }

    private static String joinIds(List<Long> ids){
        StringBuilder sb=new StringBuilder(ids.size()*4);
        for(int i=0;i<ids.size();i++){
            if(i>0)sb.append(',');
            sb.append(ids.get(i));
        }
        return sb.toString();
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
        try(Cursor c=sql.rawQuery("SELECT m.id FROM "+mediaSource(filter)+" WHERE "+live()+" AND ("+filter.where+")",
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

    static SmartRule.Sql predicateForItem(AppDatabase db,Category field,String word,CancellationSignal stop){
        String pattern=pattern(word);
        if(field==Category.MODELS)return predicate(db.getReadableDatabase(),field,word,pattern,null,null,stop);
        if(field==Category.METADATA&&hasNonAsciiOtherThanTimes(word)){
            return new SmartRule.Sql("COALESCE("+NON_ASCII_META_ITEM_SCOPE+" AND "+NON_ASCII_META_ITEM_MATCH+",0)",
                    Arrays.asList(pattern,pattern,pattern,pattern,pattern));
        }
        if(field!=Category.STATUS)return new SmartRule.Sql(field.predicate,Arrays.asList(field.args(pattern)));
        var parts=new ArrayList<String>();
        var args=new ArrayList<String>();
        if(canMatchStatus(word)){parts.add(field.predicate);args.add(pattern);}
        String extra=SearchSpec.statusExtra(word);
        if(extra!=null)parts.add(extra);
        var keys=SearchSpec.originKeys(db,word);
        if(!keys.isEmpty()){
            parts.add("EXISTS(SELECT 1 FROM media_origin o WHERE o.media_id=m.id AND o.platform_key IN ("+
                    BulkMetadataEdit.marks(keys.size())+"))");
            args.addAll(keys);
        }
        return parts.isEmpty()?null:new SmartRule.Sql(String.join(" OR ",parts),args);
    }
    private static String models(String term){
        String keyword=term.trim().toLowerCase(Locale.ROOT);
        StringJoiner matches=new StringJoiner(" OR ","(",")").setEmptyValue("");
        for(AssistEngine engine:AssistEngine.values()){
            if(engine.title.toLowerCase(Locale.ROOT).contains(keyword))matches.add(AssistStore.cached(engine));
        }
        return matches.length()==0?null:AutoTagStore.LIVE+" AND "+matches;
    }

    static String pattern(String term){return "%"+LibraryQuery.escape(term.trim())+"%";}
}
