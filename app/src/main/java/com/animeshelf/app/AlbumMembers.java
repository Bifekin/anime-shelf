package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;
import org.json.*;

/** Atomic album membership edits. No media metadata is modified. */
final class AlbumMembers {
    static int change(Context context,long album,Collection<Long> selection,boolean remove)throws Exception{
        AppDatabase db=AppDatabase.get(context);SQLiteDatabase sql=db.getWritableDatabase();List<Long> ids=new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty())return 0;
        sql.beginTransaction();try{
            if(AlbumOps.require(db,album).smart)throw new IllegalArgumentException("智能相册根据条件收集图片，请编辑智能条件");
            String historyGroup="相册移除-"+UUID.randomUUID();int existing=0;
            for(int start=0;start<ids.size();start+=400){List<String> marks=new ArrayList<>(),args=new ArrayList<>();for(int i=start;i<Math.min(start+400,ids.size());i++){marks.add("?");args.add(""+ids.get(i));}String in=String.join(",",marks);JSONArray removed=new JSONArray();
                if(!remove)try(Cursor c=sql.rawQuery("SELECT COUNT(*) FROM media WHERE deleted=0 AND excluded=0 AND id IN("+in+")",args.toArray(new String[0]))){c.moveToFirst();if(c.getInt(0)!=args.size())throw new IllegalArgumentException("部分图片已删除或不再可用，请刷新后重新选择");}
                args.add(0,""+album);try(Cursor c=sql.rawQuery("SELECT media_id,position,added_at FROM album_items WHERE album_id=? AND media_id IN("+in+")",args.toArray(new String[0]))){while(c.moveToNext()){existing++;if(remove)removed.put(new JSONObject().put("id",c.getLong(0)).put("position",c.getLong(1)).put("addedAt",c.getLong(2)));}}
                if(remove&&removed.length()>0){JSONObject payload=new JSONObject().put("operation","album_remove").put("album",album).put("removed",removed);sql.execSQL("INSERT INTO edit_history(created_at,kind,payload) VALUES(?,?,?)",new Object[]{System.currentTimeMillis(),historyGroup,payload.toString()});}
            }
            if(remove)db.removeFromAlbum(album,ids);
            else new LibraryOps(context).addAlbum(album,ids,null);
            sql.setTransactionSuccessful();return remove?existing:ids.size()-existing;
        }finally{sql.endTransaction();}
    }
    static int undoRemove(AppDatabase db,JSONObject entry)throws Exception{
        long album=entry.getLong("album");if(AlbumOps.require(db,album).smart)throw new IllegalArgumentException("原相册已变为智能相册，不能恢复成员");int restored=0;JSONArray removed=entry.getJSONArray("removed");SQLiteDatabase sql=db.getWritableDatabase();
        for(int n=0;n<removed.length();n++){JSONObject item=removed.getJSONObject(n);long id=item.getLong("id");if(db.getMedia(id)==null)continue;ContentValues value=new ContentValues();value.put("album_id",album);value.put("media_id",id);value.put("position",item.getLong("position"));value.put("added_at",item.getLong("addedAt"));if(sql.insertWithOnConflict("album_items",null,value,SQLiteDatabase.CONFLICT_IGNORE)>0)restored++;}return restored;
    }
}
