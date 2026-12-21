package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** No row means no decision. An explicit off also opts out of historical rank adjustment. */
final class PersonalSettings {
    private PersonalSettings() {}

    private static final String LEVEL="level INTEGER NOT NULL DEFAULT 0 CHECK(level BETWEEN 0 AND 2)";
    static final int BALANCED=0, STRICT=1, RELAXED=2;

    record Config(boolean enabled,int level) {
        float threshold(){
            return switch(level){
                case STRICT -> .70f;
                case RELAXED -> .50f;
                default -> .60f;
            };
        }
    }

    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS assist_personal(tag_id INTEGER PRIMARY KEY"
                +" REFERENCES tags(id) ON DELETE CASCADE,enabled INTEGER NOT NULL,"+LEVEL+")");
    }

    // The live user_version update (or the staging transaction for V4) commits together
    // with the new column. A retry must never reclassify newly created or renamed tags.
    static void upgrade(SQLiteDatabase db){
        boolean previous=false;
        try(Cursor columns=db.rawQuery("PRAGMA table_info(assist_personal)",null)){
            while(columns.moveToNext()){
                if("level".equals(columns.getString(1)))return;
                if("enabled".equals(columns.getString(1)))previous=true;
            }
        }
        if(!previous)return;
        db.execSQL("ALTER TABLE assist_personal ADD COLUMN "+LEVEL);
        String sql="SELECT id,name FROM tags WHERE length(name)=2"
                +" AND NOT EXISTS(SELECT 1 FROM assist_personal p WHERE p.tag_id=tags.id)"
                +" AND NOT EXISTS(SELECT 1 FROM assist_mapping a WHERE a.tag_id=tags.id"
                +" AND (a.feature LIKE 'character:%' OR a.feature LIKE 'artist:%'))"
                +" AND id NOT IN ("+AssistRank.ARTIST_MEMBERS+" UNION "+AssistRank.CHARACTER_MEMBERS+")";
        try(Cursor tags=db.rawQuery(sql,null)){
            while(tags.moveToNext()){
                if("JK".equalsIgnoreCase(tags.getString(1))){
                    db.execSQL("INSERT OR IGNORE INTO assist_personal(tag_id,enabled) VALUES(?,1)",
                            new Object[]{tags.getLong(0)});
                }
            }
        }
    }

    // Before LibraryBackup normalizes user_version, require independent evidence of the
    // old format. The staged tags and settings are restored with the same IDs atomically.
    static void prepareArchive(SQLiteDatabase staged,int schema)throws IOException{
        if(schema<37&&staged.getVersion()==schema)upgrade(staged);
        boolean level=false;
        try(Cursor columns=staged.rawQuery("PRAGMA table_info(assist_personal)",null)){
            while(columns.moveToNext())if("level".equals(columns.getString(1)))level=true;
        }
        String invalid="typeof(enabled)<>'integer' OR enabled NOT IN (0,1)"
                +(level?" OR typeof(level)<>'integer' OR level NOT IN (0,1,2)":"");
        try(Cursor rows=staged.rawQuery("SELECT 1 FROM assist_personal WHERE "+invalid+" LIMIT 1",null)){
            if(rows.moveToFirst())throw new IOException("备份中的个性化推荐设置无效");
        }
    }

    static void watchStacks(SQLiteDatabase db){
        // Stack-first sampling can use historical examples outside the active selection.
        // A cover edit or moving unrelated media should not invalidate the result cache.
        db.execSQL("CREATE TRIGGER IF NOT EXISTS assist_rank_personal_stack AFTER UPDATE OF stack_id ON media"
                +" WHEN OLD.stack_id IS NOT NEW.stack_id AND EXISTS(SELECT 1 FROM media_tags t"
                +" JOIN assist_personal p ON p.tag_id=t.tag_id"
                +" WHERE t.media_id=NEW.id AND t.confirmed=1 AND p.enabled=1)"
                +" BEGIN UPDATE assist_rank_revision SET stamp=lower(hex(randomblob(16))) WHERE id=1; END");
    }

    static Map<Long,Config> load(AssistStore store){
        Map<Long,Config> result=new HashMap<>();
        try(Cursor c=store.db().rawQuery("SELECT tag_id,enabled,level FROM assist_personal",null)){
            while(c.moveToNext())result.put(c.getLong(0),new Config(c.getInt(1)!=0,c.getInt(2)));
        }
        return result;
    }

    static Set<Long> restricted(AssistStore store,TagDraft tags,List<AssistRank.Feature> features){
        return restricted(store,tags,features,AssistRank.matched(store,tags,features));
    }

    static Set<Long> restricted(AssistStore store,TagDraft tags,List<AssistRank.Feature> features,
                                Map<String,Long> links){
        Set<Long> ids=AssistRank.manualOnly(store,tags);
        ids.addAll(AssistRank.characterTags(store));
        for(var f:features){
            if(!AssistRank.role(f)&&!(store.engine.supportsArtists()&&AssistRank.artist(f)))continue;
            Long id=links.get(f.key());
            if(id!=null)ids.add(id);
        }
        return ids;
    }

    static int save(AssistStore store,Collection<Long> ids,Boolean enabled,Integer level){
        try{
            return save(store,ids,enabled,level,Boolean.TRUE.equals(enabled)||level!=null
                    ?AssistRank.load(store.library.appContext(),store.engine):List.of());
        }catch(IOException e){
            throw new IllegalStateException("无法读取模型词典，请重试",e);
        }
    }

    /** Batch edit. A null value leaves that field untouched. A level alone cannot create a preference. */
    static int save(AssistStore store,Collection<Long> ids,Boolean enabled,Integer level,
                    List<AssistRank.Feature> features){
        if(ids.isEmpty()||enabled==null&&level==null)return 0;
        Set<Long> targets=new LinkedHashSet<>(ids);
        var snapshot=AssistRecommendationCache.reviewRevision(store);
        // Keep dictionary and alias resolution out of the write transaction.
        if(!Boolean.FALSE.equals(enabled)){
            TagDraft tags=TagDraft.load(store.library,List.of());
            targets.retainAll(tags.tags.keySet());
            targets.removeAll(restricted(store,tags,features));
            if(targets.isEmpty())return 0;
        }
        return saveChecked(store,targets,enabled,level,snapshot);
    }

    // The catalog has already resolved names and filtered restricted IDs against this snapshot.
    static int saveChecked(AssistStore store,Collection<Long> targets,Boolean enabled,Integer level,
                           AssistRecommendationCache.ReviewRevision snapshot){
        if(targets.isEmpty()||enabled==null&&level==null)return 0;
        if(level!=null&&(level<BALANCED||level>RELAXED))throw new IllegalArgumentException("无效的推荐倾向");
        SQLiteDatabase db=store.db();
        db.beginTransactionNonExclusive();
        try(SQLiteStatement insert=db.compileStatement("INSERT INTO assist_personal(tag_id,enabled,level)"
                    +" SELECT id,?,? FROM tags WHERE id=?");
            SQLiteStatement update=db.compileStatement("UPDATE assist_personal SET enabled=?,level=? WHERE tag_id=?")){
            if(!snapshot.equals(AssistRecommendationCache.reviewRevision(store)))
                throw new IllegalStateException("标签或推荐设置已变化，请刷新后重试");
            Map<Long,Config> saved=load(store);
            int changed=0;
            for(long id:new LinkedHashSet<>(targets)){
                Config old=saved.get(id);
                if(old==null&&enabled==null)continue;
                boolean on=enabled!=null?enabled:old.enabled();
                int mode=level!=null?level:old==null?BALANCED:old.level();
                if(old!=null&&old.enabled()==on&&old.level()==mode)continue;
                SQLiteStatement write=old==null?insert:update;
                write.bindLong(1,on?1:0);
                write.bindLong(2,mode);
                write.bindLong(3,id);
                changed+=write.executeUpdateDelete();
            }
            db.setTransactionSuccessful();
            return changed;
        }finally{
            db.endTransaction();
        }
    }
}
