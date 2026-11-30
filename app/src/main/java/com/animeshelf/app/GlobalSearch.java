package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.util.*;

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

    enum Category {
        FILES("文件名","匹配媒体文件名", "m.name"+LIKE),
        PATHS("文件夹和路径","匹配相对目录、完整路径或存储卷",
                "("+FOLDERS+LIKE+" OR m.relative_path"+LIKE+" OR m.volume"+LIKE+")"),
        TAGS("标签和别名","匹配标签名称或历史别名",
                "m.id IN("+GlobalSearch.TAGS+" JOIN tags t ON t.id=mt.tag_id WHERE t.name"+LIKE
                        +" OR EXISTS(SELECT 1 FROM tag_aliases a WHERE a.tag_id=t.id AND a.alias"+LIKE+"))"),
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
    }

    static Map<Category,Integer> summaries(AppDatabase db,String term){
        Map<Category,Integer> results=new LinkedHashMap<>();
        String pattern=pattern(term);
        SQLiteDatabase sql=db.getReadableDatabase();
        for(Category category:Category.values()){
            if(Thread.currentThread().isInterrupted())break;
            int count;
            if(category==Category.SMART_ALBUMS){
                Set<Long> ids=new HashSet<>();
                for(long id:smartAlbums(sql,pattern)){
                    SmartRule.Sql rule=AlbumRules.sql(db,id);
                    try(Cursor c=sql.rawQuery("SELECT m.id FROM media m WHERE "+LIVE+" AND ("+rule.where+")",
                            rule.args.toArray(new String[0]))){
                        while(c.moveToNext())ids.add(c.getLong(0));
                    }
                }
                count=ids.size();
            }else{
                String filter=category==Category.MODELS?models(term):category.predicate;
                if(filter==null)continue;
                String[] args=category==Category.MODELS?new String[0]:category.args(pattern);
                try(Cursor c=sql.rawQuery("SELECT COUNT(*) FROM media m WHERE "+LIVE+" AND "+filter,args)){
                    count=c.moveToFirst()?c.getInt(0):0;
                }
            }
            if(count>0)results.put(category,count);
        }
        return results;
    }

    static LibraryQuery snapshot(AppDatabase db,String term,Collection<Category> selected){
        SQLiteDatabase sql=db.getWritableDatabase();
        String token=UUID.randomUUID().toString(),pattern=pattern(term);
        long now=System.currentTimeMillis();
        sql.beginTransaction();
        try{
            sql.delete("global_search_media","created<?",new String[]{Long.toString(now-SelectionStore.MAX_AGE)});
            for(Category category:selected){
                if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
                if(category==Category.SMART_ALBUMS){
                    for(long id:smartAlbums(sql,pattern)){
                        SmartRule.Sql rule=AlbumRules.sql(db,id);
                        insert(sql,token,now,"("+rule.where+")",rule.args.toArray(new String[0]));
                    }
                }else if(category==Category.MODELS){
                    String filter=models(term);
                    if(filter!=null)insert(sql,token,now,filter,new String[0]);
                }else insert(sql,token,now,category.predicate,category.args(pattern));
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        LibraryQuery query=new LibraryQuery();
        query.mode="globalSearch";
        query.rule=token;
        query.categoryCover=false;
        return query;
    }

    private static void insert(SQLiteDatabase sql,String token,long now,String where,String[] args){
        try(SQLiteStatement statement=sql.compileStatement(
                "INSERT OR IGNORE INTO global_search_media(token,media_id,created) SELECT ?,m.id,? FROM media m WHERE "
                        +LIVE+" AND "+where)){
            statement.bindString(1,token);
            statement.bindLong(2,now);
            for(int i=0;i<args.length;i++)statement.bindString(i+3,args[i]);
            statement.executeInsert();
        }
    }

    private static List<Long> smartAlbums(SQLiteDatabase sql,String pattern){
        List<Long> ids=new ArrayList<>();
        try(Cursor c=sql.rawQuery("SELECT id FROM albums WHERE is_smart=1 AND name"+LIKE,new String[]{pattern})){
            while(c.moveToNext())ids.add(c.getLong(0));
        }
        return ids;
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
