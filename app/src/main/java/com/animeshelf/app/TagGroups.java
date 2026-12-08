package com.animeshelf.app;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Flat tags with independent, many-to-many organizational groups. */
public final class TagGroups {
    public static final long ALL=-1,UNGROUPED=0;
    public static final class Group {
        public long id;public String name;public int count,recentCount,frequentCount;
        public String label(){return name+" · "+count+" 个标签";}
    }
    final AppDatabase db;
    public TagGroups(AppDatabase database){db=database;}
    public List<Group> groups(){
        List<Group> rows=new ArrayList<>();
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT g.id,g.name,COUNT(gi.tag_id),g.recent_count,g.frequent_count FROM tag_groups g LEFT JOIN tag_group_items gi ON gi.group_id=g.id GROUP BY g.id ORDER BY g.name COLLATE NOCASE,g.id",null)){
            while(q.moveToNext()){Group g=new Group();g.id=q.getLong(0);g.name=q.getString(1);g.count=q.getInt(2);g.recentCount=q.getInt(3);g.frequentCount=q.getInt(4);rows.add(g);}
        }return rows;
    }
    public long create(String name){
        String clean=name==null?"":name.trim();if(clean.isEmpty())throw new IllegalArgumentException("请输入标签组名称");
        ContentValues v=new ContentValues();v.put("name",clean);long id=db.getWritableDatabase().insertWithOnConflict("tag_groups",null,v,SQLiteDatabase.CONFLICT_IGNORE);
        if(id<0)try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id FROM tag_groups WHERE name=?",new String[]{clean})){if(q.moveToFirst())id=q.getLong(0);}
        else TagCatalogCache.invalidate();
        if(id<0)throw new IllegalStateException("无法创建标签组");return id;
    }
    public void delete(long id){
        if(db.getWritableDatabase().delete("tag_groups","id=?",new String[]{""+id})>0)TagCatalogCache.invalidate();
    }
    public Group get(long id){
        try(Cursor q=db.getReadableDatabase().rawQuery(
                "SELECT g.id,g.name,COUNT(gi.tag_id),g.recent_count,g.frequent_count "
                +"FROM tag_groups g LEFT JOIN tag_group_items gi ON gi.group_id=g.id "
                +"WHERE g.id=? GROUP BY g.id",new String[]{Long.toString(id)})){
            if(!q.moveToFirst())return null;
            Group g=new Group();g.id=q.getLong(0);g.name=q.getString(1);g.count=q.getInt(2);g.recentCount=q.getInt(3);g.frequentCount=q.getInt(4);return g;
        }
    }
    String name(long id){
        try(Cursor row=db.getReadableDatabase().rawQuery("SELECT name FROM tag_groups WHERE id=?",new String[]{Long.toString(id)})){
            return row.moveToFirst()?row.getString(0):null;
        }
    }
    List<Group> filterGroups(){
        List<Group> result=new ArrayList<>();
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT id,name FROM tag_groups ORDER BY name COLLATE NOCASE,id",null)){
            while(rows.moveToNext()){
                Group group=new Group();
                group.id=rows.getLong(0);
                group.name=rows.getString(1);
                result.add(group);
            }
        }
        return result;
    }
    public long saveDefinition(long id,String name,Collection<Long> members,int recent,int frequent){
        String clean=name==null?"":name.trim();if(clean.isEmpty())throw new IllegalArgumentException("请输入组名称");
        if(recent<0||recent>50||frequent<0||frequent>50)throw new IllegalArgumentException("动态标签数量应为 0 到 50");
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{validate(sql,"tags",new LinkedHashSet<>(members));ContentValues v=new ContentValues();v.put("name",clean);v.put("recent_count",recent);v.put("frequent_count",frequent);
            if(id==0)id=sql.insertOrThrow("tag_groups",null,v);else if(sql.update("tag_groups",v,"id=?",new String[]{""+id})!=1)throw new IllegalArgumentException("标签组已不存在，请刷新");
            setMembers(id,members);sql.setTransactionSuccessful();TagCatalogCache.invalidate();return id;
        }catch(android.database.sqlite.SQLiteConstraintException conflict){throw new IllegalArgumentException("组名称重复，或标签已变化");}finally{sql.endTransaction();}
    }
    static void recordUseUpsert(SQLiteDatabase sql,long tag,long now){
        sql.execSQL("INSERT OR IGNORE INTO tag_usage(tag_id,last_used,use_count) VALUES(?,?,0)",new Object[]{tag,now});
        sql.execSQL("UPDATE tag_usage SET last_used=?,use_count=use_count+1 WHERE tag_id=?",new Object[]{now,tag});
    }
    static void recordUse(AppDatabase db,long tag,long now){
        SQLiteDatabase sql=db.getWritableDatabase();
        if(sql.inTransaction()){
            recordUseUpsert(sql,tag,now);
            return;
        }
        sql.beginTransactionNonExclusive();
        try{
            recordUseUpsert(sql,tag,now);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    static List<Long> dynamicShortcutIds(SQLiteDatabase sql,long groupId,int recentCount,int frequentCount,Set<Long> fixed){
        if(recentCount<=0&&frequentCount<=0)return Collections.emptyList();
        LinkedHashSet<Long> extra=new LinkedHashSet<>();
        String gid=Long.toString(groupId);
        for(int type=0;type<2;type++){
            int limit=type==0?recentCount:frequentCount;
            if(limit<=0)continue;
            String order=type==0?"last_used DESC,tag_id DESC":"use_count DESC,last_used DESC,tag_id DESC";
            String query="SELECT tag_id FROM tag_usage WHERE use_count>0 "
                    +"AND NOT EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.group_id=? AND gi.tag_id=tag_usage.tag_id) "
                    +"ORDER BY "+order+" LIMIT ?";
            try(Cursor q=sql.rawQuery(query,new String[]{gid,Integer.toString(limit)})){
                while(q.moveToNext()){
                    long id=q.getLong(0);
                    if(fixed==null||!fixed.contains(id))extra.add(id);
                }
            }
        }
        return new ArrayList<>(extra);
    }
    /** Fixed members plus independent recent/frequent lists; the union never changes membership. */
    public List<Long> shortcuts(long group){
        SQLiteDatabase sql=db.getReadableDatabase();
        int recentCount,frequentCount;
        try(Cursor q=sql.rawQuery("SELECT recent_count,frequent_count FROM tag_groups WHERE id=?",new String[]{Long.toString(group)})){
            if(!q.moveToFirst())return Collections.emptyList();
            recentCount=q.getInt(0);frequentCount=q.getInt(1);
        }
        LinkedHashSet<Long> fixed=new LinkedHashSet<>();
        try(Cursor q=sql.rawQuery("SELECT t.id FROM tags t JOIN tag_group_items gi ON gi.tag_id=t.id WHERE gi.group_id=? ORDER BY t.name COLLATE NOCASE,t.id",new String[]{Long.toString(group)})){while(q.moveToNext())fixed.add(q.getLong(0));}
        if(recentCount<=0&&frequentCount<=0)return new ArrayList<>(fixed);
        LinkedHashSet<Long> result=new LinkedHashSet<>(fixed);
        result.addAll(dynamicShortcutIds(sql,group,recentCount,frequentCount,fixed));
        return new ArrayList<>(result);
    }
    public Set<Long> forTag(long id){
        Set<Long> ids=new LinkedHashSet<>();try(Cursor q=db.getReadableDatabase().rawQuery("SELECT group_id FROM tag_group_items WHERE tag_id=?",new String[]{""+id})){while(q.moveToNext())ids.add(q.getLong(0));}return ids;
    }
    public void add(long group,long tag){
        db.getWritableDatabase().execSQL("INSERT OR IGNORE INTO tag_group_items(group_id,tag_id) VALUES(?,?)",new Object[]{group,tag});
        TagCatalogCache.invalidate();
    }
    /** Add/remove only the chosen relationships; unrelated memberships remain intact. */
    public int changeMemberships(Collection<Long> tags,Collection<Long> groups,boolean add){
        Set<Long> tagIds=new LinkedHashSet<>(tags),groupIds=new LinkedHashSet<>(groups);
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            validate(sql,"tags",tagIds);validate(sql,"tag_groups",groupIds);int changes=0;
            try(android.database.sqlite.SQLiteStatement statement=sql.compileStatement(add?
                    "INSERT OR IGNORE INTO tag_group_items(group_id,tag_id) VALUES(?,?)":
                    "DELETE FROM tag_group_items WHERE group_id=? AND tag_id=?")){
                for(long group:groupIds)for(long tag:tagIds){statement.bindLong(1,group);statement.bindLong(2,tag);if(add){if(statement.executeInsert()!=-1)changes++;}else changes+=statement.executeUpdateDelete();}
            }
            sql.setTransactionSuccessful();
            if(changes>0)TagCatalogCache.invalidate();
            return changes;
        }finally{sql.endTransaction();}
    }
    public int addTagsToGroup(long groupId,Collection<Long> tagIds){
        if(tagIds==null||tagIds.isEmpty())return 0;
        return changeMemberships(tagIds,Collections.singleton(groupId),true);
    }
    public int deleteGroups(Collection<Long> groupIds){
        Set<Long> ids=new LinkedHashSet<>(groupIds);
        if(ids.isEmpty())return 0;
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            validate(sql,"tag_groups",ids);
            int count=0;
            for(long id:ids)count+=sql.delete("tag_groups","id=?",new String[]{Long.toString(id)});
            sql.setTransactionSuccessful();
            if(count>0)TagCatalogCache.invalidate();
            return count;
        }finally{sql.endTransaction();}
    }
    public int deleteTags(Collection<Long> tags){
        Set<Long> ids=new LinkedHashSet<>(tags);SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{validate(sql,"tags",ids);int count=0;for(long id:ids)count+=sql.delete("tags","id=?",new String[]{""+id});sql.setTransactionSuccessful();if(count>0){TagSearchIndex.invalidate();TagCatalogCache.invalidate();}return count;}finally{sql.endTransaction();}
    }
    static void validate(SQLiteDatabase sql,String table,Collection<Long> ids){
        for(Long id:ids){if(id==null||id<=0)throw new IllegalArgumentException("所选标签或标签组已变化，请刷新后重试");
            try(Cursor q=sql.rawQuery("SELECT 1 FROM "+table+" WHERE id=?",new String[]{""+id})){if(!q.moveToFirst())throw new IllegalArgumentException("所选标签或标签组已变化，请刷新后重试");}}
    }
    public void setForTag(long tag,Collection<Long> groups){
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            if(db.getTag(tag)==null)throw new IllegalArgumentException("标签不存在");
            sql.delete("tag_group_items","tag_id=?",new String[]{""+tag});for(long id:new LinkedHashSet<>(groups))add(id,tag);
            sql.setTransactionSuccessful();TagCatalogCache.invalidate();
        }finally{sql.endTransaction();}
    }
    public void setMembers(long group,Collection<Long> tags){
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            try(Cursor q=sql.rawQuery("SELECT 1 FROM tag_groups WHERE id=?",new String[]{""+group})){if(!q.moveToFirst())throw new IllegalArgumentException("标签组不存在");}
            sql.delete("tag_group_items","group_id=?",new String[]{""+group});for(long id:new LinkedHashSet<>(tags))add(group,id);
            sql.setTransactionSuccessful();TagCatalogCache.invalidate();
        }finally{sql.endTransaction();}
    }
    /** Lightweight tag list (id, name, color only) without per-tag media_tags COUNT(*) subqueries. */
    List<Models.Tag> tagsLite(long group){
        return TagCatalogCache.tagsForGroup(db,null,group);
    }
    public List<Models.Tag> tags(long group,String text,int limit){
        return tags(group,text,limit,false);
    }
    List<Models.Tag> tags(long group,String text,int limit,boolean onlineOnly){
        String where="1=1";List<String> args=new ArrayList<>();
        if(group==UNGROUPED)where="NOT EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id)";
        else if(group>0){where="EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id AND gi.group_id=?)";args.add(""+group);}
        if(text!=null&&!text.trim().isEmpty()){
            where+=" AND (t.name LIKE ? ESCAPE '\\' OR EXISTS(SELECT 1 FROM tag_aliases a WHERE a.tag_id=t.id AND a.alias LIKE ? ESCAPE '\\'))";
            args.add("%"+LibraryQuery.escape(text.trim())+"%");args.add(args.get(args.size()-1));
        }
        String sql="WITH counts AS (SELECT mt.tag_id,COUNT(*) AS cnt FROM media_tags mt"
                +" JOIN media m ON m.id=mt.media_id WHERE m.deleted=0 AND m.excluded=0"
                +(onlineOnly?" AND m.offline=0":"")+" GROUP BY mt.tag_id)"
                +" SELECT t.id,t.name,COALESCE(counts.cnt,0) AS cnt,t.color,COALESCE(t.created_at,0) FROM tags t"
                +" LEFT JOIN counts ON counts.tag_id=t.id WHERE "+where+" ORDER BY t.name COLLATE NOCASE,t.id";
        if(limit>0){sql+=" LIMIT ?";args.add(""+limit);}List<Models.Tag> rows=new ArrayList<>();
        try(Cursor q=db.getReadableDatabase().rawQuery(sql,args.toArray(new String[0]))){while(q.moveToNext()){Models.Tag t=new Models.Tag();t.id=q.getLong(0);t.name=q.getString(1);t.count=q.getInt(2);t.color=TagColors.parse(q.getString(3));t.createdAt=q.getLong(4);rows.add(t);}}return rows;
    }
    /** Used both on upgrade and when restoring legacy backups; tag IDs and image assignments stay intact. */
    public static void migrateLegacy(SQLiteDatabase sql){
        sql.execSQL("CREATE INDEX IF NOT EXISTS idx_tag_group_tag ON tag_group_items(tag_id,group_id)");
        Map<Long,String> names=new LinkedHashMap<>();Map<Long,Long> parents=new HashMap<>();Map<Long,List<Long>> children=new LinkedHashMap<>();
        try(Cursor q=sql.rawQuery("SELECT id,name,parent_id FROM tags ORDER BY id",null)){
            while(q.moveToNext()){long id=q.getLong(0);names.put(id,q.getString(1));if(!q.isNull(2)){long parent=q.getLong(2);parents.put(id,parent);children.computeIfAbsent(parent,k->new ArrayList<>()).add(id);}}
        }
        Set<String> used=new HashSet<>();try(Cursor q=sql.rawQuery("SELECT name FROM tag_groups",null)){while(q.moveToNext())used.add(q.getString(0));}
        for(long parent:children.keySet()){
            if(!names.containsKey(parent))continue;LinkedList<String> path=new LinkedList<>();Set<Long> seen=new HashSet<>();Long node=parent;
            while(node!=null&&names.containsKey(node)&&seen.add(node)){path.addFirst(names.get(node));node=parents.get(node);}
            String base=String.join(" / ",path),name=base;int suffix=1;
            while(used.contains(name)){name=base+"（旧层级"+(suffix==1?"":" "+suffix)+"）";suffix++;}used.add(name);
            ContentValues group=new ContentValues();group.put("name",name);long id=sql.insertOrThrow("tag_groups",null,group);
            ArrayDeque<Long> pending=new ArrayDeque<>(children.get(parent));seen.clear();seen.add(parent);
            while(!pending.isEmpty()){
                long child=pending.removeFirst();if(!seen.add(child)||!names.containsKey(child))continue;
                sql.execSQL("INSERT OR IGNORE INTO tag_group_items VALUES(?,?)",new Object[]{id,child});
                if(children.containsKey(child))pending.addAll(children.get(child));
            }
        }
        sql.execSQL("UPDATE tags SET parent_id=NULL WHERE parent_id IS NOT NULL");
    }
}
