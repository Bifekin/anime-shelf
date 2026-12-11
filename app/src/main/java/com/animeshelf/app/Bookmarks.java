package com.animeshelf.app;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONException;

final class Bookmarks {
    static final String ORDER="bookmarkOrder", CHANGED=".BOOKMARKS_CHANGED";

    record Target(String name,LibraryQuery query) {}
    record Row(long id,String name,LibraryQuery query) {}
    record Card(Row row,int count,String cover) {}

    static String key(LibraryQuery q){
        if(q.ratingBucket>=0)return "rating:"+q.ratingBucket;
        return switch(q.mode){
            case "album","smart" -> "album:"+q.id;
            case "tag","tagGroup" -> q.mode+":"+q.id;
            case "folder" -> (q.descendants?"nested:":"folder:")+q.folder;
            case "modelRecommendations" -> "model:"+q.rule;
            default -> CustomOrder.scope(q);
        };
    }

    private static List<Row> raw(SQLiteDatabase sql){
        List<Row> rows=new ArrayList<>();
        try(Cursor c=sql.rawQuery("SELECT id,name,spec FROM bookmarks ORDER BY id",null)){
            while(c.moveToNext()){
                try{rows.add(new Row(c.getLong(0),c.getString(1),LibraryQuery.parse(c.getString(2))));}
                catch(IllegalArgumentException ignored){}
            }
        }
        return rows;
    }

    static List<Row> rows(SQLiteDatabase sql){
        Map<String,Row> unique=new LinkedHashMap<>();
        for(Row row:raw(sql))unique.putIfAbsent(key(row.query()),row);
        Map<Long,Row> byId=new LinkedHashMap<>();
        for(Row row:unique.values())byId.put(row.id(),row);
        List<Row> ordered=new ArrayList<>();
        try(Cursor c=sql.rawQuery("SELECT value FROM library_settings WHERE key=?",new String[]{ORDER})){
            if(c.moveToFirst()){
                JSONArray order=new JSONArray(c.getString(0));
                for(int i=0;i<order.length();i++){
                    Row row=byId.remove(order.optLong(i,-1));
                    if(row!=null)ordered.add(row);
                }
            }
        }catch(JSONException ignored){}
        ordered.addAll(byId.values());
        return ordered;
    }

    static String displayName(Row row){
        String name=row.name();
        LibraryQuery query=row.query();
        if(!"folder".equals(query.mode))return name;
        String key=query.folder;
        int separator=key.indexOf('|');
        String path=key.substring(separator+1);
        String label=name.replaceFirst("/+$","");
        if(!label.equals(key)&&!label.equals(path)
                &&!(label.startsWith("/")&&(label.equals(SmartValues.folderLabel(key))
                        ||!path.isEmpty()&&label.endsWith("/"+path))))return name;
        if(!path.isEmpty())return FolderUtils.name(path);
        if(separator<0)return name;
        String volume=key.substring(0,separator);
        return "primary".equalsIgnoreCase(volume)?"内部存储":"存储卡 "+volume;
    }

    static List<Card> cards(AppDatabase db){
        List<Row> bookmarks=rows(db.getReadableDatabase());
        Map<String,Models.FolderNode> folders=new HashMap<>();
        for(Row row:bookmarks){
            LibraryQuery q=row.query();
            if("folder".equals(q.mode))folders.computeIfAbsent(q.folder,key->{
                Models.FolderNode folder=new Models.FolderNode();
                folder.path=key;
                return folder;
            });
        }
        if(!folders.isEmpty())CategoryCovers.applyFolders(db,folders);
        List<Card> cards=new ArrayList<>();
        for(Row row:bookmarks){
            LibraryQuery q=row.query();
            int count=0;
            String cover=null;
            try{
                count=q.count(db);
                if(q.ratingBucket>=0)cover=CategoryCovers.ratingCover(db,q.ratingBucket);
                else if("album".equals(q.mode)||"smart".equals(q.mode)){
                    Models.Album album=AlbumRules.definition(db,q.id);
                    if(album!=null)cover=db.getAlbumCoverUri(album);
                }else if("tag".equals(q.mode)){
                    cover=tagCover(db,q.id);
                }else if("folder".equals(q.mode)){
                    cover=folders.get(q.folder).coverUri;
                }
                if(cover==null&&count>0)cover=db.firstCover(q);
            }catch(IllegalArgumentException ignored){}
            cards.add(new Card(row,count,cover));
        }
        return cards;
    }

    private static String tagCover(AppDatabase db,long id){
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT m.uri FROM tags t JOIN media m ON m.id=t.cover_media_id"
                +" JOIN media_tags mt ON mt.media_id=m.id AND mt.tag_id=t.id WHERE t.id=? AND "
                +LibraryQuery.visibleMedia("all")+" AND m.hidden=0"+com.animeshelf.app.hidden.HiddenSql.notPending("m"),new String[]{Long.toString(id)})){
            return c.moveToFirst()?c.getString(0):null;
        }
    }

    static void add(Activity a,List<Target> targets){
        if(!targets.isEmpty())add(a,()->targets);
    }

    static void add(Activity a,java.util.function.Supplier<List<Target>> selected){
        TaskUi.notice(a,"添加到书签",p->{
            List<Target> targets=selected.get();
            if(targets.isEmpty())return "所选集合已移除";
            int added=insert(AppDatabase.get(a),targets);
            int existing=targets.size()-added;
            if(added==0)return "已经加入了书签";
            return "已添加 "+added+" 个书签"+(existing>0?"，"+existing+" 个已经加入了书签":"");
        },()->changed(a));
    }

    static int insert(AppDatabase db,List<Target> targets){
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            Set<String> existing=new HashSet<>();
            for(Row row:raw(sql))existing.add(key(row.query()));
            int added=0;
            for(Target target:targets){
                if(!existing.add(key(target.query())))continue;
                ContentValues values=new ContentValues();
                values.put("name",target.name());
                values.put("spec",target.query().json());
                sql.insertOrThrow("bookmarks",null,values);
                added++;
            }
            sql.setTransactionSuccessful();
            return added;
        }finally{sql.endTransaction();}
    }

    static void remove(AppDatabase db,Row row){
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            String key=key(row.query());
            for(Row candidate:raw(sql)){
                if(candidate.id()==row.id()||key(candidate.query()).equals(key))
                    sql.delete("bookmarks","id=?",new String[]{Long.toString(candidate.id())});
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    static void rename(AppDatabase db,Row row,String name){
        ContentValues values=new ContentValues();
        values.put("name",name);
        db.getWritableDatabase().update("bookmarks",values,"id=?",new String[]{Long.toString(row.id())});
    }

    static void saveOrder(AppDatabase db,List<Long> draft){
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            Set<Long> remaining=new LinkedHashSet<>();
            for(Row row:rows(sql))remaining.add(row.id());
            JSONArray order=new JSONArray();
            for(long id:draft)if(remaining.remove(id))order.put(id);
            for(long id:remaining)order.put(id);
            sql.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",
                    new Object[]{ORDER,order.toString()});
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    static void changed(Activity a){
        a.sendBroadcast(new Intent(a.getPackageName()+CHANGED).setPackage(a.getPackageName()));
    }

    static String icon(LibraryQuery q){
        if(q.ratingBucket>=0)return NavigationMenu.ICONS[NavigationMenu.RATINGS];
        return switch(q.mode){
            case "album","smart" -> NavigationMenu.ICONS[NavigationMenu.ALBUMS];
            case "folder" -> NavigationMenu.ICONS[q.descendants?NavigationMenu.NESTED:NavigationMenu.FOLDERS];
            case "tag","tagGroup" -> NavigationMenu.ICONS[NavigationMenu.TAGS];
            case "modelRecommendations" -> NavigationMenu.ICONS[NavigationMenu.MODEL_RECOMMENDATIONS];
            default -> "bookmark";
        };
    }

    static final int OPEN_REQUEST=7381;

    static boolean open(Activity a,Row row){
        LibraryQuery q=LibraryQuery.parse(row.query().json());
        AppDatabase db=AppDatabase.get(a);
        if((("album".equals(q.mode)||"smart".equals(q.mode))&&q.id>0&&AlbumRules.definition(db,q.id)==null)
                ||("tag".equals(q.mode)&&db.getTag(q.id)==null)){
            Ui.toast(a,"书签指向的集合已移除");
            return false;
        }
        boolean nested="folder".equals(q.mode)&&q.descendants;
        if(nested)q.descendants=false;
        a.startActivityForResult(new Intent(a,GalleryActivity.class).putExtra("query",q.json())
                .putExtra("title",row.name()).putExtra(GalleryActivity.NESTED_FOLDER,nested),OPEN_REQUEST);
        return true;
    }
}