package com.animeshelf.app;
import android.database.Cursor;
import android.content.ContentValues;
import java.text.Collator;
import java.util.*;

/** Cover and counts are read once per refresh, never in recycled view binding. */
public final class TagCatalog {
    public static List<Models.Tag> load(AppDatabase db,long group,String search,String sort,boolean ascending,boolean untagged){
        List<Models.Tag> rows=new TagGroups(db).tags(group,search,0);
        Map<Long,Models.Tag> byId=new HashMap<>();for(Models.Tag t:rows)byId.put(t.id,t);
        String available=" FROM media m JOIN media_tags mt ON mt.media_id=m.id WHERE mt.tag_id=t.id AND m.deleted=0 AND m.excluded=0 AND m.offline=0";
        String cover="SELECT t.id,t.created_at,COALESCE((SELECT m.uri"+available+" AND m.id=t.cover_media_id LIMIT 1),(SELECT m.uri"+available+" ORDER BY m.date_added DESC,m.id DESC LIMIT 1)),(SELECT GROUP_CONCAT(g.name,' · ') FROM tag_groups g JOIN tag_group_items gi ON gi.group_id=g.id WHERE gi.tag_id=t.id) FROM tags t";
        try(Cursor q=db.getReadableDatabase().rawQuery(cover,null)){while(q.moveToNext()){Models.Tag t=byId.get(q.getLong(0));if(t!=null){t.createdAt=q.getLong(1);t.coverUri=q.getString(2);t.groupNames=q.getString(3);}}}
        Collator names=Collator.getInstance(Locale.CHINA);
        Comparator<Models.Tag> comparator=(a,b)->{
            int result="count".equals(sort)?Integer.compare(a.count,b.count):"created".equals(sort)?Long.compare(a.createdAt,b.createdAt):names.compare(a.name,b.name);
            if(result==0)result=names.compare(a.name,b.name);if(result==0)result=Long.compare(a.id,b.id);return ascending?result:-result;
        };rows.sort(comparator);
        if(untagged&&group==TagGroups.ALL&&(search==null||search.isEmpty()||"无标签".contains(search)||"未标注".contains(search))){
            Models.Tag t=new Models.Tag();t.id=0;t.name="无标签";
            String where="m.deleted=0 AND m.excluded=0 AND m.offline=0 AND NOT EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id)";
            try(Cursor q=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM media m WHERE "+where,null)){q.moveToFirst();t.count=q.getInt(0);}
            try(Cursor q=db.getReadableDatabase().rawQuery("SELECT m.uri FROM media m WHERE "+where+" AND m.offline=0 ORDER BY m.date_added DESC,m.id DESC LIMIT 1",null)){if(q.moveToFirst())t.coverUri=q.getString(0);}rows.add(t);
        }return rows;
    }
    public static void cover(AppDatabase db,long tag,long media){
        if(db.getTag(tag)==null)throw new IllegalArgumentException("标签已不存在");
        if(media!=0&&!CategoryCovers.available(db,media))throw new IllegalArgumentException("封面图片不可用，请重新选择");
        if(media!=0)try(Cursor q=db.getReadableDatabase().rawQuery("SELECT 1 FROM media_tags WHERE tag_id=? AND media_id=?",new String[]{""+tag,""+media})){if(!q.moveToFirst())throw new IllegalArgumentException("封面需选择带有该标签的图片");}
        ContentValues values=new ContentValues();values.put("cover_media_id",media);db.getWritableDatabase().update("tags",values,"id=?",new String[]{""+tag});
    }
}
