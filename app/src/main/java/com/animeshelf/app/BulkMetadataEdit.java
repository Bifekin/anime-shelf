package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Set-based annotation changes. Tag drafts retain their enclosing all-or-nothing transaction. */
final class BulkMetadataEdit {
    static final int PAGE=128;
    private static final int TAG_PAGE=512;
    static String marks(int count){return String.join(",",Collections.nCopies(count,"?"));}
    static void validate(AppDatabase db,List<Long> ids,TaskUi.Progress progress)throws Exception{
        for(int start=0;start<ids.size();start+=PAGE){if(progress!=null)progress.check();List<Long> part=ids.subList(start,Math.min(start+PAGE,ids.size()));String[] args=part.stream().map(String::valueOf).toArray(String[]::new);
            try(Cursor q=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM media WHERE deleted=0 AND id IN("+marks(part.size())+")",args)){q.moveToFirst();if(q.getInt(0)!=part.size())throw new IllegalArgumentException("所选图片已变化，请返回图库刷新后重试");}
        }
    }
    static int tags(AppDatabase db,List<Long> ids,List<Long> add,List<Long> remove,TaskUi.Progress progress)throws Exception{
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransactionNonExclusive();try{
            validate(db,ids,progress);
            boolean refreshRecommendations=BuildConfig.AUTO_TAG&&!ids.isEmpty()&&(!add.isEmpty()||!remove.isEmpty());
            if(refreshRecommendations)AssistRecommendationCache.beginBulkTags(sql);
            sql.execSQL("CREATE TEMP TABLE IF NOT EXISTS bulk_metadata_changed(id INTEGER PRIMARY KEY)");
            String previous;try(Cursor q=sql.rawQuery("SELECT value FROM library_settings WHERE key='sync_import'",null)){q.moveToFirst();previous=q.getString(0);}
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            for(int start=0;start<ids.size();start+=TAG_PAGE){
                if(progress!=null){progress.check();progress.set("正在更新图库 "+start+" / "+ids.size());}
                List<Long> part=ids.subList(start,Math.min(start+TAG_PAGE,ids.size()));String in=marks(part.size());List<Object> media=new ArrayList<>(part);
                sql.execSQL("DELETE FROM bulk_metadata_changed");
                for(long tag:remove){List<Object> args=new ArrayList<>();args.add(tag);args.addAll(media);
                    sql.execSQL("INSERT OR IGNORE INTO bulk_metadata_changed SELECT media_id FROM media_tags WHERE tag_id=? AND media_id IN("+in+")",args.toArray());
                    sql.execSQL("DELETE FROM media_tags WHERE tag_id=? AND media_id IN("+in+")",args.toArray());
                }
                for(long tag:add){List<Object> args=new ArrayList<>(media);args.add(tag);
                    sql.execSQL("INSERT OR IGNORE INTO bulk_metadata_changed SELECT id FROM media WHERE id IN("+in+") AND NOT EXISTS(SELECT 1 FROM media_tags WHERE media_id=media.id AND tag_id=?)",args.toArray());
                    List<Object> insert=new ArrayList<>();insert.add(tag);insert.addAll(media);insert.add(tag);
                    sql.execSQL("INSERT INTO media_tags(media_id,tag_id,source,confidence,confirmed) SELECT id,?,'MANUAL',1,1 FROM media WHERE id IN("+in+") AND NOT EXISTS(SELECT 1 FROM media_tags WHERE media_id=media.id AND tag_id=?)",insert.toArray());
                    long added;try(Cursor q=sql.rawQuery("SELECT changes()",null)){q.moveToFirst();added=q.getLong(0);}
                    if(added>0){sql.execSQL("INSERT OR IGNORE INTO tag_usage(tag_id) VALUES(?)",new Object[]{tag});sql.execSQL("UPDATE tag_usage SET last_used=?,use_count=use_count+? WHERE tag_id=?",new Object[]{System.currentTimeMillis(),added,tag});}
                    List<Object> update=new ArrayList<>();update.add(tag);update.addAll(media);sql.execSQL("UPDATE media_tags SET source='MANUAL',confidence=1,confirmed=1 WHERE tag_id=? AND media_id IN("+in+")"
                             +" AND (source IS NOT 'MANUAL' OR confidence IS NOT 1 OR confirmed IS NOT 1)",update.toArray());
                }
                sql.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) SELECT id FROM bulk_metadata_changed");
                sql.execSQL("UPDATE sidecar_jobs SET revision=revision+1,status='PENDING',error=NULL WHERE media_id IN(SELECT id FROM bulk_metadata_changed)");
            }
            sql.execSQL("DELETE FROM bulk_metadata_changed");sql.execSQL("UPDATE library_settings SET value=? WHERE key='sync_import'",new Object[]{previous});
            if(!ids.isEmpty()&&(!add.isEmpty()||!remove.isEmpty()))LibrarySchema.bumpLibraryRevision(sql);
            if(refreshRecommendations)AssistRecommendationCache.endBulkTags(sql);
            if(progress!=null)progress.check();sql.setTransactionSuccessful();return ids.size();
        }finally{sql.endTransaction();}
    }
    static int value(AppDatabase db,List<Long> ids,Integer rating,Boolean favorite,TaskUi.Progress progress)throws Exception{
        if((rating==null)==(favorite==null))throw new IllegalArgumentException("请选择一种修改");String column=rating==null?"favorite":"rating";int value=rating==null?(favorite?1:0):Math.max(0,Math.min(5,rating));int done=0;
        SQLiteDatabase sql=db.getWritableDatabase();List<Long> unique=new ArrayList<>(new LinkedHashSet<>(ids));
        for(int start=0;start<unique.size();start+=PAGE){if(progress!=null){progress.check();progress.set("正在更新图库 "+done+" / "+unique.size());}List<Long> part=unique.subList(start,Math.min(start+PAGE,unique.size()));
            synchronized(SidecarManager.LOCK){sql.beginTransaction();try{validate(db,part,progress);List<Object> args=new ArrayList<>();args.add(value);args.addAll(part);args.add(value);sql.execSQL("UPDATE media SET "+column+"=? WHERE id IN("+marks(part.size())+") AND "+column+"<>?",args.toArray());sql.setTransactionSuccessful();done+=part.size();}finally{sql.endTransaction();}}
        }return done;
    }
}
