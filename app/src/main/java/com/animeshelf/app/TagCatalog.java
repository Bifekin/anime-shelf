package com.animeshelf.app;
import android.database.Cursor;
import android.content.ContentValues;
import java.text.CollationKey;
import java.text.Collator;
import java.util.*;

/** Shared tag counts, ordering and cover selection. */
public final class TagCatalog {
    private static final String VISIBLE=LibraryQuery.visibleMedia("all");
    private static final String TAG_MEDIA=" FROM media_tags mt CROSS JOIN media m"
            +" WHERE mt.tag_id=t.id AND m.id=mt.media_id AND "+VISIBLE;

    public static List<Models.Tag> load(AppDatabase db,long group,String search,String sort,boolean ascending,boolean untagged){
        List<Models.Tag> rows=read(db,group,search,untagged);
        new SortOrder(db,group,rows).apply(rows,sort,ascending);
        return rows;
    }

    static List<Models.Tag> read(AppDatabase db,long group,String search,boolean untagged){
        return read(db,group,search,untagged,true);
    }

    static List<Models.Tag> readCatalog(AppDatabase db,long group,boolean untagged){
        return read(db,group,"",untagged,false);
    }

    private static List<Models.Tag> read(AppDatabase db,long group,String search,boolean untagged,boolean includeCovers){
        List<String> args=new ArrayList<>();
        String where=groupFilter(group,args);
        if(search!=null&&!search.trim().isEmpty()){
            where+=" AND (t.name LIKE ? ESCAPE '\\' OR EXISTS"
                    +"(SELECT 1 FROM tag_aliases a WHERE a.tag_id=t.id AND a.alias LIKE ? ESCAPE '\\'))";
            String term="%"+LibraryQuery.escape(search.trim())+"%";
            args.add(term);args.add(term);
        }
        String cover=includeCovers?coverProjection(db):"NULL";
        String sql="WITH counts AS (SELECT mt.tag_id,COUNT(*) AS cnt FROM media_tags mt"
                +" JOIN media m ON m.id=mt.media_id WHERE "+VISIBLE+" GROUP BY mt.tag_id),"
                +" grp AS (SELECT gi.tag_id,GROUP_CONCAT(g.name,' · ') AS group_names"
                +" FROM tag_group_items gi JOIN tag_groups g ON g.id=gi.group_id GROUP BY gi.tag_id)"
                +" SELECT t.id,t.name,t.color,t.created_at,counts.cnt,"+cover+",grp.group_names"
                +" FROM tags t JOIN counts ON counts.tag_id=t.id LEFT JOIN grp ON grp.tag_id=t.id WHERE "+where;
        List<Models.Tag> rows=new ArrayList<>();
        try(Cursor cursor=db.getReadableDatabase().rawQuery(sql,args.toArray(new String[0]))){
            while(cursor.moveToNext()){
                int count=cursor.getInt(4);
                if(count==0)continue;
                Models.Tag tag=new Models.Tag();
                tag.id=cursor.getLong(0);
                tag.name=cursor.getString(1);
                tag.color=TagColors.parse(cursor.getString(2));
                tag.createdAt=cursor.getLong(3);
                tag.count=count;
                tag.coverUri=cursor.getString(5);
                tag.groupNames=cursor.getString(6);
                rows.add(tag);
            }
        }
        if(untagged&&group==TagGroups.ALL&&(search==null||search.isEmpty()||"无标签".contains(search)||"未标注".contains(search))){
            LibraryQuery query=new LibraryQuery();
            query.filter="untagged";
            int count=query.count(db);
            if(count>0){
                Models.Tag tag=new Models.Tag();
                tag.name="无标签";
                tag.count=count;
                if(includeCovers)tag.coverUri=db.firstCover(query);
                rows.add(tag);
            }
        }
        return rows;
    }

    static String coverProjection(AppDatabase db){
        LibraryQuery order=new LibraryQuery();
        DisplayOptions.readOrder(db.displayPreferences(),order);
        return "COALESCE((SELECT m.uri FROM media m WHERE m.id=t.cover_media_id AND "+VISIBLE
                +" AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=t.id)),"
                +"(SELECT m.uri"+TAG_MEDIA+" ORDER BY "+defaultCoverOrder(order)+" LIMIT 1))";
    }

    static String coverUri(AppDatabase db,long tag,String coverProjection){
        if(tag==0){
            LibraryQuery query=new LibraryQuery();
            query.filter="untagged";
            return db.firstCover(query);
        }
        try(Cursor row=db.getReadableDatabase().rawQuery("SELECT "+coverProjection+" FROM tags t WHERE t.id=?",
                new String[]{Long.toString(tag)})){
            return row.moveToFirst()?row.getString(0):null;
        }
    }

    static void resetCovers(AppDatabase db,List<Long> ids){
        android.database.sqlite.SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            for(int start=0;start<ids.size();start+=400){
                List<Long> batch=ids.subList(start,Math.min(start+400,ids.size()));
                sql.execSQL("UPDATE tags SET cover_media_id=0 WHERE id IN ("+BulkMetadataEdit.marks(batch.size())+")",
                        batch.toArray());
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    private static String defaultCoverOrder(LibraryQuery order){
        if(!"custom".equals(order.sort))return order.order();
        String scope=CustomOrder.scopeForTagColumn("mt.tag_id");
        String saved="SELECT position FROM custom_media_order co WHERE co.scope="+scope;
        String hasOrder="EXISTS("+saved+")";
        order.sort="modified";
        return "COALESCE(("+saved+" AND co.media_id=m.id),2147483647) ASC,"
                +"CASE WHEN "+hasOrder+" THEN m.date_modified END DESC,"
                +"CASE WHEN "+hasOrder+" THEN m.id END DESC,"+order.order();
    }

    private static String groupFilter(long group,List<String> args){
        if(group==TagGroups.UNGROUPED)return "NOT EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id)";
        if(group<=0)return "1=1";
        args.add(Long.toString(group));
        return "t.id IN(SELECT tag_id FROM tag_group_items WHERE group_id=?)";
    }

    static Map<Long,List<String>> searchTerms(AppDatabase db,long group,List<Models.Tag> rows){
        Map<Long,List<String>> terms=new HashMap<>();
        for(Models.Tag tag:rows)terms.put(tag.id,new ArrayList<>(Collections.singletonList(tag.name.toLowerCase(Locale.ROOT))));
        if(terms.containsKey(0L))terms.get(0L).add("未标注");
        if(rows.isEmpty())return terms;
        List<String> args=new ArrayList<>();
        try(Cursor aliases=db.getReadableDatabase().rawQuery("SELECT a.tag_id,a.alias FROM tag_aliases a"
                +" JOIN tags t ON t.id=a.tag_id WHERE "+groupFilter(group,args),args.toArray(new String[0]))){
            while(aliases.moveToNext()){
                List<String> names=terms.get(aliases.getLong(0));
                if(names!=null)names.add(aliases.getString(1).toLowerCase(Locale.ROOT));
            }
        }
        return terms;
    }

    static final class SortOrder {
        private final Set<Long> pins;
        private final Map<Long,CollationKey> names=new HashMap<>();
        private final Map<Long,Integer> custom;

        SortOrder(AppDatabase db,long group,List<Models.Tag> rows){
            pins=CategoryOrderEditor.tagPins(db);
            custom=CategoryOrderEditor.tagRanks(db,group);
            Collator collator=Collator.getInstance(Locale.CHINA);
            for(Models.Tag tag:rows)names.put(tag.id,collator.getCollationKey(tag.name));
        }

        void apply(List<Models.Tag> rows,String sort,boolean ascending){
            Comparator<Models.Tag> name=Comparator.comparing((Models.Tag tag)->names.get(tag.id)).thenComparingLong(tag->tag.id);
            Comparator<Models.Tag> order=switch(sort){
                case "count"->Comparator.comparingInt((Models.Tag tag)->tag.count).thenComparing(name);
                case "created"->Comparator.comparingLong((Models.Tag tag)->tag.createdAt).thenComparing(name);
                default->name;
            };
            if(!ascending)order=order.reversed();
            if("custom".equals(sort))order=Comparator.comparingInt((Models.Tag tag)->{
                Integer rank=custom.get(tag.id);
                return rank==null?Integer.MAX_VALUE:(ascending?rank:-rank);
            }).thenComparing(Comparator.comparingLong((Models.Tag tag)->tag.createdAt).reversed()).thenComparing(order);
            rows.sort(Comparator.comparing((Models.Tag tag)->tag.id==0).thenComparing(tag->!pins.contains(tag.id)).thenComparing(order));
        }
    }

    public static void cover(AppDatabase db,long tag,long media){
        if(db.getTag(tag)==null)throw new IllegalArgumentException("标签已不存在");
        if(media!=0&&!CategoryCovers.available(db,media))throw new IllegalArgumentException("封面图片不可用，请重新选择");
        if(media!=0)try(Cursor q=db.getReadableDatabase().rawQuery("SELECT 1 FROM media_tags WHERE tag_id=? AND media_id=?",new String[]{""+tag,""+media})){if(!q.moveToFirst())throw new IllegalArgumentException("封面需选择带有该标签的图片");}
        ContentValues values=new ContentValues();values.put("cover_media_id",media);db.getWritableDatabase().update("tags",values,"id=?",new String[]{""+tag});
    }
}
