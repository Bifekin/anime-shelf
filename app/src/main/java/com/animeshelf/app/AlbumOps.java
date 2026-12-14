package com.animeshelf.app;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Album organization changes only database relations, never image files or XMP. */
final class AlbumOps {
    static String name(AppDatabase db,String value,Long parent,long except){
        String clean=value==null?"":value.trim();if(clean.isEmpty()||clean.length()>200)throw new IllegalArgumentException("相册名称应为 1–200 个字符");
        if(parent!=null&&AlbumRules.definition(db,parent)==null)throw new IllegalArgumentException("上级相册已删除");
        String parentClause=parent==null?"parent_id IS NULL":"parent_id=?";String[] args=parent==null?new String[]{clean,""+except}:new String[]{clean,""+parent,""+except};
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT id FROM albums WHERE name=? COLLATE NOCASE AND "+parentClause+" AND id<>?",args)){if(c.moveToFirst())throw new IllegalArgumentException("同一级已有同名相册");}return clean;
    }
    static Models.Album require(AppDatabase db,long id){Models.Album album=AlbumRules.definition(db,id);if(album==null)throw new IllegalArgumentException("相册已删除，请刷新后重试");return album;}
    static boolean descendant(AppDatabase db,long node,long ancestor){Set<Long> seen=new HashSet<>();Long current=node;while(current!=null){if(current==ancestor||!seen.add(current))return true;Models.Album album=AlbumRules.definition(db,current);current=album==null?null:album.parentId;}return false;}
    static List<Long> validSmart(AppDatabase db){List<Long> ids=new ArrayList<>();try(Cursor c=db.getReadableDatabase().rawQuery("SELECT id FROM albums WHERE is_smart=1",null)){while(c.moveToNext())try{AlbumRules.resolve(db,c.getLong(0),new LinkedHashSet<>());ids.add(c.getLong(0));}catch(IllegalArgumentException ignored){}}return ids;}
    static void move(AppDatabase db,long id,Long parent){
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();try{Models.Album album=require(db,id);if(Objects.equals(album.parentId,parent)){sql.setTransactionSuccessful();return;}name(db,album.name,parent,id);if(parent!=null&&descendant(db,parent,id))throw new IllegalArgumentException("不能移动到自身或子相册");List<Long> valid=validSmart(db);ContentValues values=new ContentValues();if(parent==null)values.putNull("parent_id");else values.put("parent_id",parent);sql.update("albums",values,"id=?",new String[]{""+id});for(long smart:valid)AlbumRules.resolve(db,smart,new LinkedHashSet<>());sql.setTransactionSuccessful();}finally{sql.endTransaction();}
    }
    static void delete(AppDatabase db,long id){
        delete(db,Collections.singletonList(id));
    }
    static void delete(AppDatabase db,Collection<Long> ids){
        delete(db,ids,false);
    }
    static int delete(AppDatabase db,Collection<Long> ids,boolean recursive){
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            Map<Long,Models.Album> removing=new HashMap<>();
            for(long id:ids)removing.put(id,require(db,id));
            List<Models.Album> definitions=AlbumRules.definitions(db);
            if(recursive){
                Map<Long,List<Models.Album>> children=new HashMap<>();
                for(Models.Album album:definitions)
                    children.computeIfAbsent(album.parentId,key->new ArrayList<>()).add(album);
                Deque<Long> queue=new ArrayDeque<>(removing.keySet());
                while(!queue.isEmpty()){
                    for(Models.Album child:children.getOrDefault(queue.removeFirst(),Collections.emptyList())){
                        if(removing.putIfAbsent(child.id,child)==null)queue.addLast(child.id);
                    }
                }
            }
            Map<Models.Album,Long> promoted=new LinkedHashMap<>();
            for(Models.Album child:definitions){
                if(removing.containsKey(child.id)||!removing.containsKey(child.parentId))continue;
                Long parent=child.parentId;
                Set<Long> visited=new HashSet<>();
                while(removing.containsKey(parent)){
                    if(!visited.add(parent))throw new IllegalArgumentException("相册层级存在循环");
                    parent=removing.get(parent).parentId;
                }
                promoted.put(child,parent);
            }
            for(long id:removing.keySet()){
                sql.delete("album_items","album_id=?",new String[]{""+id});
                sql.delete("albums","id=?",new String[]{""+id});
            }
            for(var entry:promoted.entrySet()){
                Models.Album child=entry.getKey();
                Long parent=entry.getValue();
                ContentValues values=new ContentValues();
                if(parent==null)values.putNull("parent_id");else values.put("parent_id",parent);
                if(child.smart){
                    SmartRule original=SmartRule.fromJson(child.ruleJson);
                    // Preserve the deleted parent as a required reference until the rule is edited.
                    if(original.error==null&&original.parentOnly){
                        SmartRule restricted=new SmartRule();restricted.view=original.view;
                        restricted.groups.add(AlbumRules.group(original));
                        restricted.conditions.add(new SmartRule.Condition("albumRef","eq",""+child.parentId));
                        values.put("rule_json",restricted.toJson());
                    }
                }
                sql.update("albums",values,"id=?",new String[]{""+child.id});
            }
            for(var entry:promoted.entrySet()){
                Models.Album child=entry.getKey();
                name(db,child.name,entry.getValue(),child.id);
            }
            sql.setTransactionSuccessful();
            return removing.size();
        }finally{sql.endTransaction();}
    }
    static void pin(AppDatabase db,long id){require(db,id);db.getWritableDatabase().execSQL("UPDATE albums SET sort_order=(SELECT COALESCE(MIN(sort_order),0)-1 FROM albums) WHERE id=?",new Object[]{id});}
    static long freeze(AppDatabase db,long id,String name){SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();try{Models.Album album=require(db,id);if(!album.smart)throw new IllegalArgumentException("这是普通相册");AlbumRules.resolve(db,id,new LinkedHashSet<>());LibraryQuery query=new LibraryQuery();query.mode="smart";query.id=id;List<Long> ids=query.ids(db);long created=db.createAlbum(name,album.parentId,false,null);db.addToAlbum(created,ids);sql.setTransactionSuccessful();return created;}finally{sql.endTransaction();}}
    static void merge(AppDatabase db,long source,long target){
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();try{Models.Album from=require(db,source),to=require(db,target);if(source==target||from.smart||to.smart)throw new IllegalArgumentException("请选择另一个普通相册");if(descendant(db,target,source))throw new IllegalArgumentException("不能合并到子相册");List<Long> valid=validSmart(db),members=new ArrayList<>();
            try(Cursor c=sql.rawQuery("SELECT media_id FROM album_items WHERE album_id=? ORDER BY position",new String[]{""+source})){while(c.moveToNext())members.add(c.getLong(0));}db.addToAlbum(target,members);
            Map<Long,String> children=new LinkedHashMap<>();
            try(Cursor c=sql.rawQuery("SELECT id,name FROM albums WHERE parent_id=?",new String[]{""+source})){
                while(c.moveToNext())children.put(c.getLong(0),c.getString(1));
            }
            sql.execSQL("UPDATE albums SET parent_id=? WHERE parent_id=?",new Object[]{target,source});
            try(Cursor c=sql.rawQuery("SELECT id,rule_json FROM albums WHERE is_smart=1",null)){while(c.moveToNext()){SmartRule rule=SmartRule.fromJson(c.getString(1));if(rule.error!=null)continue;remap(rule.conditions,rule.groups,source,target);ContentValues value=new ContentValues();value.put("rule_json",rule.toJson());sql.update("albums",value,"id=?",new String[]{""+c.getLong(0)});}}
            delete(db,source);
            for(var child:children.entrySet())name(db,child.getValue(),target,child.getKey());
            for(long id:valid)AlbumRules.resolve(db,id,new LinkedHashSet<>());
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
    static void remap(List<SmartRule.Condition> cs,List<SmartRule.Group> gs,long source,long target){for(SmartRule.Condition c:cs){if(Arrays.asList("albumId","albumRef").contains(c.field)&&(""+source).equals(c.value))c.value=""+target;if("queryScope".equals(c.field)){LibraryQuery q=SmartSource.parse(c.value);if("album".equals(q.mode)&&q.id==source){q.id=target;c.value=q.json();}}}for(SmartRule.Group g:gs)remap(g.conditions,g.groups,source,target);}
}
