package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.*;

/** View-scoped order references never rename or touch image files. */
final class CustomOrder {
    static String scope(LibraryQuery source){LibraryQuery q=LibraryQuery.parse(source.json());q.categoryCover=true;q.nestedFolderView=false;q.sort="";q.grouping="";q.ascending=null;q.namePrefixChars=1;return q.json();}
    static String scopeForTagColumn(String column){
        LibraryQuery tag=new LibraryQuery();
        tag.mode="tag";
        tag.id=Long.MAX_VALUE;
        String canonical=scope(tag),placeholder=Long.toString(tag.id);
        int at=canonical.indexOf(placeholder);
        return "("+DatabaseUtils.sqlEscapeString(canonical.substring(0,at))+"||"+column+"||"
                +DatabaseUtils.sqlEscapeString(canonical.substring(at+placeholder.length()))+")";
    }
    static boolean exists(AppDatabase db,LibraryQuery q){try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM custom_media_order WHERE scope=? LIMIT 1",new String[]{scope(q)})){return c.moveToFirst();}}
    static void save(AppDatabase db,LibraryQuery q,List<Long> ids){SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();try{String key=scope(q);sql.delete("custom_media_order","scope=?",new String[]{key});try(SQLiteStatement st=sql.compileStatement("INSERT INTO custom_media_order(scope,media_id,position) SELECT ?,id,? FROM media WHERE id=? AND deleted=0")){int n=0;for(long id:new LinkedHashSet<>(ids)){st.bindString(1,key);st.bindLong(2,n++);st.bindLong(3,id);st.executeInsert();}}sql.setTransactionSuccessful();}finally{sql.endTransaction();}}
    static void show(Activity a,LibraryQuery source,List<Long> ids,Runnable done){a.startActivityForResult(new Intent(a,CustomOrderActivity.class).putExtra("query",source.json()),93);}
}
