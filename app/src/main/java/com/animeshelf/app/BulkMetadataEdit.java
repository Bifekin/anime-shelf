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
            boolean changed=false;
            boolean refreshRecommendations=!ids.isEmpty()&&(!add.isEmpty()||!remove.isEmpty());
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
                    sql.execSQL("INSERT OR IGNORE INTO bulk_metadata_changed SELECT id FROM media WHERE id IN("+in+") AND NOT EXISTS(SELECT 1 FROM media_tags WHERE media_id=media.id AND tag_id=? AND confirmed=1)",args.toArray());
                    List<Object> insert=new ArrayList<>();insert.add(tag);insert.addAll(media);insert.add(tag);
                    sql.execSQL("INSERT INTO media_tags(media_id,tag_id,source,confidence,confirmed) SELECT id,?,'MANUAL',1,1 FROM media WHERE id IN("+in+") AND NOT EXISTS(SELECT 1 FROM media_tags WHERE media_id=media.id AND tag_id=?)",insert.toArray());
                    long added;try(Cursor q=sql.rawQuery("SELECT changes()",null)){q.moveToFirst();added=q.getLong(0);}
                    if(added>0){sql.execSQL("INSERT OR IGNORE INTO tag_usage(tag_id) VALUES(?)",new Object[]{tag});sql.execSQL("UPDATE tag_usage SET last_used=?,use_count=use_count+? WHERE tag_id=?",new Object[]{System.currentTimeMillis(),added,tag});}
                    List<Object> update=new ArrayList<>();update.add(tag);update.addAll(media);sql.execSQL("UPDATE media_tags SET source='MANUAL',confidence=1,confirmed=1 WHERE tag_id=? AND media_id IN("+in+")"
                             +" AND (source IS NOT 'MANUAL' OR confidence IS NOT 1 OR confirmed IS NOT 1)",update.toArray());
                }
                if(!changed)changed=android.database.DatabaseUtils.longForQuery(sql,
                        "SELECT EXISTS(SELECT 1 FROM bulk_metadata_changed)",null)!=0;
                sql.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id) SELECT id FROM bulk_metadata_changed");
                sql.execSQL("UPDATE sidecar_jobs SET revision=revision+1,status='PENDING',error=NULL WHERE media_id IN(SELECT id FROM bulk_metadata_changed)");
            }
            sql.execSQL("DELETE FROM bulk_metadata_changed");sql.execSQL("UPDATE library_settings SET value=? WHERE key='sync_import'",new Object[]{previous});
            if(changed)sql.execSQL(CatalogRevision.TAG);
            if(refreshRecommendations)AssistRecommendationCache.endBulkTags(sql,changed);
            if(progress!=null)progress.check();sql.setTransactionSuccessful();return ids.size();
        }finally{sql.endTransaction();}
    }
    record ValueResult(List<Long> changed,List<Long> unchanged,List<Long> failed,List<Long> pending,
                       boolean cancelled,String error,long epoch,Integer rating,Boolean favorite) {
        int processed(){return changed.size()+unchanged.size();}
        boolean complete(){return failed.isEmpty()&&pending.isEmpty();}
        List<Long> remaining(){
            ArrayList<Long> ids=new ArrayList<>(failed);
            ids.addAll(pending);
            return ids;
        }
        String summary(){
            String action=favorite==null?"已设置评分":favorite?"已收藏":"已取消收藏";
            if(changed.isEmpty()&&complete())return "无需修改 · "+unchanged.size()+" 张原值相同";
            return action+" "+changed.size()+" 张"+(unchanged.isEmpty()?"":" · 原值相同 "+unchanged.size()+" 张");
        }
        String message(){
            String text=summary();
            if(!complete())text=(cancelled?"已停止。":"")+text+"，失败 "+failed.size()+" 张，未处理 "+pending.size()+" 张。"
                    +(error==null?"":error);
            return changed.isEmpty()?text:text+"\n已修改的项目在保存元数据后写入 XMP。";
        }
    }

    static ValueResult value(AppDatabase db,List<Long> ids,Integer rating,Boolean favorite,TaskUi.Progress progress){
        return value(db,ids,rating,favorite,progress,db.fileEpoch());
    }

    static ValueResult value(AppDatabase db,List<Long> ids,Integer rating,Boolean favorite,
                             TaskUi.Progress progress,long epoch){
        return value(db,ids,rating,favorite,progress,epoch,null);
    }

    static ValueResult value(AppDatabase db,List<Long> ids,Integer rating,Boolean favorite,
                             TaskUi.Progress progress,long epoch,java.util.function.Consumer<List<Long>> verify){
        if((rating==null)==(favorite==null))throw new IllegalArgumentException("请选择一种修改");
        String column=rating==null?"favorite":"rating";
        int value=rating==null?(favorite?1:0):Math.max(0,Math.min(5,rating));
        List<Long> unique=new ArrayList<>(new LinkedHashSet<>(ids));
        List<Long> changed=new ArrayList<>(),same=new ArrayList<>(),failed=new ArrayList<>();
        String error=null;
        boolean stopped=false;
        int start=0;
        while(start<unique.size()){
            int end=Math.min(start+PAGE,unique.size());
            List<Long> part=unique.subList(start,end);
            if(progress!=null&&!progress.cancelled)progress.set("正在更新图库 "+start+" / "+unique.size());
            if(progress!=null&&progress.cancelled){stopped=true;break;}
            Map<Long,Integer> before=new HashMap<>();
            try{
                synchronized(SidecarManager.LOCK){
                    if(verify!=null)verify.accept(part);
                    if(db.fileEpoch()!=epoch){error="图库已更换，请重新选择图片";break;}
                    SQLiteDatabase sql=db.getWritableDatabase();
                    sql.beginTransactionNonExclusive();
                    try{
                        // For bounded, explicit ID pages use the integer primary key. With no
                        // ANALYZE stats the rating/favorite indexes can scan every live row per page.
                        String clause="deleted=0 AND id IN("+marks(part.size())+")";
                        String[] args=part.stream().map(String::valueOf).toArray(String[]::new);
                        try(Cursor rows=sql.rawQuery("SELECT id,"+column+" FROM media NOT INDEXED WHERE "+clause,args)){
                            while(rows.moveToNext())before.put(rows.getLong(0),rows.isNull(1)?-1:rows.getInt(1));
                        }
                        int expected=0;
                        for(int old:before.values())if(old!=value)expected++;
                        if(expected>0){
                            try(var update=sql.compileStatement("UPDATE media NOT INDEXED SET "+column+"=?1"
                                    +" WHERE "+column+" IS NOT ?1 AND "+clause)){
                                update.bindLong(1,value);
                                for(int i=0;i<part.size();i++)update.bindLong(i+2,part.get(i));
                                if(update.executeUpdateDelete()!=expected)throw new IllegalStateException("部分图片未能更新");
                            }
                        }
                        if(progress!=null&&progress.cancelled){stopped=true;break;}
                        sql.setTransactionSuccessful();
                    }finally{sql.endTransaction();}
                }
            }catch(RuntimeException failure){
                // The failed transaction changed nothing. Never replay any page that already committed.
                failed.addAll(part);
                error=SidecarManager.message(failure);
                start=end;
                break;
            }
            for(long id:part){
                Integer old=before.get(id);
                if(old==null){failed.add(id);error="部分媒体已移除或进入回收站";}
                else if(old==value)same.add(id);
                else changed.add(id);
            }
            start=end;
        }
        return new ValueResult(List.copyOf(changed),List.copyOf(same),List.copyOf(failed),
                List.copyOf(unique.subList(start,unique.size())),stopped,error,epoch,rating,favorite);
    }
}
