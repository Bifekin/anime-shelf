package com.animeshelf.app;

import android.app.*;
import android.content.ContentValues;
import android.database.Cursor;
import java.util.*;

/** Cover references are library data; changing them never writes or copies image files. */
final class CategoryCovers {
    static String first(android.content.Context context,AppDatabase db,LibraryQuery q){
        DisplayOptions.apply(context,q);
        SmartRule.Sql where=q.where(db);
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT m.uri FROM media m WHERE "+where.where
                +" ORDER BY "+q.order()+" LIMIT 1",where.args.toArray(new String[0]))){
            return rows.moveToFirst()?rows.getString(0):null;
        }
    }
    static LibraryQuery folderMedia(String key){LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=key;return q;}
    static LibraryQuery folderQuery(String key){LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=key;q.descendants=false;q.filter="images";return q;}
    static boolean available(AppDatabase db,long media){try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM media WHERE id=? AND deleted=0 AND excluded=0 AND offline=0 AND is_video=0",new String[]{""+media})){return c.moveToFirst();}}
    static void folder(AppDatabase db,String key,long media){
        if(key==null||!key.contains("|"))throw new IllegalArgumentException("文件夹位置无效");
        if(media==0){db.getWritableDatabase().delete("folder_covers","folder=?",new String[]{key});return;}
        LibraryQuery q=folderQuery(key);SmartRule.Sql where=q.where();List<String> args=new ArrayList<>(where.args);args.add(""+media);
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM media m WHERE "+where.where+" AND m.id=?",args.toArray(new String[0]))){if(!c.moveToFirst())throw new IllegalArgumentException("请选择此文件夹直属的可用图片");}
        ContentValues values=new ContentValues();values.put("folder",key);values.put("media_id",media);db.getWritableDatabase().insertWithOnConflict("folder_covers",null,values,android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE);
    }
    static void album(AppDatabase db,long album,long media){
        if(db.getAlbum(album)==null)throw new IllegalArgumentException("相册已不存在");
        if(media!=0&&!available(db,media))throw new IllegalArgumentException("封面图片不可用，请重新选择");
        ContentValues v=new ContentValues();v.put("cover_media_id",media);db.getWritableDatabase().update("albums",v,"id=?",new String[]{""+album});
    }
    static void applyFolders(AppDatabase db,Map<String,Models.FolderNode> nodes){
        String sql="SELECT c.folder,m.uri,m.volume,m.folder_key,m.relative_path FROM folder_covers c JOIN media m ON m.id=c.media_id WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0";
        try(Cursor c=db.getReadableDatabase().rawQuery(sql,null)){while(c.moveToNext()){
            String key=c.getString(0);Models.FolderNode node=nodes.get(key);if(node==null)continue;
            int split=key.indexOf('|');if(split<0)continue;String path=key.substring(split+1),actual=c.getString(3);
            if(key.substring(0,split).equalsIgnoreCase(c.getString(2))&&(path.isEmpty()?(c.isNull(4)||c.getString(4).isEmpty()):path.equals(actual)&&c.getString(4)!=null&&!c.getString(4).isEmpty()))node.coverUri=c.getString(1);
        }}
    }
    static void folderMenu(Activity a,String key,String name,Runnable done){
        menu(a,name,folderQuery(key),id->folder(AppDatabase.get(a),key,id),done);
    }
    static void albumMenu(Activity a,Models.Album album,Runnable done){
        // Album covers may be chosen anywhere in the library, without adding membership.
        LibraryQuery q=new LibraryQuery();q.filter="images";menu(a,album.name,q,id->album(AppDatabase.get(a),album.id,id),done);
    }
    static void tagMenu(Activity a,Models.Tag tag,Runnable done){
        LibraryQuery q=new LibraryQuery();q.mode="tag";q.id=tag.id;q.filter="images";
        menu(a,tag.name,q,id->TagCatalog.cover(AppDatabase.get(a),tag.id,id),done);
    }
    interface Save {void set(long id);}
    static void rating(AppDatabase db,int bucket,long media){if(bucket<0||bucket>5)throw new IllegalArgumentException("评级无效");if(media==0){db.getWritableDatabase().delete("library_settings","key=?",new String[]{"ratingCover:"+bucket});return;}try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM media WHERE id=? AND rating=? AND deleted=0 AND excluded=0 AND offline=0 AND is_video=0",new String[]{""+media,""+bucket})){if(!c.moveToFirst())throw new IllegalArgumentException("请选择当前评级中的可用图片");}db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",new Object[]{"ratingCover:"+bucket,""+media});}
    static String ratingCover(AppDatabase db,int bucket){
        try(Cursor pinned=db.getReadableDatabase().rawQuery("SELECT m.uri FROM library_settings s JOIN media m "
                +"ON CAST(s.value AS INTEGER)=m.id WHERE s.key=? AND m.rating=? AND m.deleted=0 "
                +"AND m.offline=0 AND m.excluded=0 AND m.is_video=0",new String[]{"ratingCover:"+bucket,""+bucket})){
            if(pinned.moveToFirst())return pinned.getString(0);
        }
        return db.firstCover(RatingBrowser.query(bucket));
    }
    static String currentAction(LibraryQuery q){
        if(q==null||(!q.categoryCover&&!"folder".equals(q.mode))||"pending".equals(q.filter)||"trash".equals(q.filter)||"offline".equals(q.filter))return null;
        if(q.ratingBucket>=0&&q.ratingBucket<=5)return "设为当前评级缩略图";
        if("folder".equals(q.mode)&&q.folder.contains("|"))return "设为当前文件夹缩略图";
        if("tag".equals(q.mode)&&q.id>0)return "设为当前标签缩略图";
        if(("album".equals(q.mode)||"smart".equals(q.mode))&&q.id>0)return "设为当前相册缩略图";
        return null;
    }
    static void current(Activity a,LibraryQuery query,long media,Runnable done){
        if(currentAction(query)==null)return;
        apply(a,id->{AppDatabase db=AppDatabase.get(a);
            if(query.ratingBucket>=0)rating(db,query.ratingBucket,id);
            else if("folder".equals(query.mode))folder(db,query.folder,id);
            else if("tag".equals(query.mode))TagCatalog.cover(db,query.id,id);
            else album(db,query.id,id);
        },media,done);
    }
    static void menu(Activity a,String title,LibraryQuery query,Save save,Runnable done){
        new AlertDialog.Builder(a).setTitle(title+" · 缩略图").setItems(new String[]{"更换缩略图","恢复默认缩略图"},(d,n)->{
            if(n==0)MediaPicker.chooseCover(a,query,m->apply(a,save,m.id,done));
            else apply(a,save,0,done);
        }).setNegativeButton("取消",null).show();
    }
    static void apply(Activity a,Save save,long id,Runnable done){
        try{save.set(id);done.run();Ui.toast(a,id==0?"已恢复默认缩略图":"已更换缩略图");}
        catch(Exception e){Ui.toast(a,SidecarManager.message(e));}
    }
}
