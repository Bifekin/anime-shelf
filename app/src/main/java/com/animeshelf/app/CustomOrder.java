package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.*;

/** View-scoped order references never rename or touch image files. */
final class CustomOrder {
    static final int SAVE_BATCH_SIZE = 500;
    static final int LOAD_BATCH_SIZE = 240;

    static String scope(LibraryQuery source){LibraryQuery q=LibraryQuery.parse(source.json());q.categoryCover=true;q.nestedFolderView=false;q.foldStacks=false;q.sort="";q.grouping="";q.ascending=null;q.namePrefixChars=1;return q.json();}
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

    static Map<Long,Models.MediaItem> loadMediaByIds(AppDatabase db,List<Long> ids){
        Map<Long,Models.MediaItem> out=new HashMap<>();
        if(ids==null||ids.isEmpty())return out;
        int total=ids.size();
        for(int start=0;start<total;start+=LOAD_BATCH_SIZE){
            int end=Math.min(start+LOAD_BATCH_SIZE,total);
            int count=end-start;
            StringBuilder marks=new StringBuilder(count*2);
            String[] args=new String[count];
            for(int i=0;i<count;i++){
                if(i>0)marks.append(',');
                marks.append('?');
                args[i]=Long.toString(ids.get(start+i));
            }
            for(Models.MediaItem item:db.rawMedia("SELECT m.* FROM media m WHERE m.id IN("+marks+")",args)){
                out.put(item.id,item);
            }
        }
        return out;
    }

    static void save(AppDatabase db,LibraryQuery q,List<Long> ids){
        SQLiteDatabase sql=db.getWritableDatabase();
        String key=scope(q);
        List<Long> unique=ids==null||ids.isEmpty()?Collections.emptyList():new ArrayList<>(new LinkedHashSet<>(ids));
        sql.beginTransactionNonExclusive();
        try{
            sql.delete("custom_media_order","scope=?",new String[]{key});
            if(!unique.isEmpty()){
                try(SQLiteStatement st=sql.compileStatement("INSERT INTO custom_media_order(scope,media_id,position) SELECT ?,id,? FROM media WHERE id=? AND deleted=0")){
                    int total=unique.size();
                    for(int pos=0;pos<total;pos++){
                        st.bindString(1,key);
                        st.bindLong(2,pos);
                        st.bindLong(3,unique.get(pos));
                        st.executeInsert();
                    }
                }
            }
            LibrarySchema.bumpLibraryRevision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    static void show(Activity a,LibraryQuery source,List<Long> ids,Runnable done){a.startActivityForResult(new Intent(a,CustomOrderActivity.class).putExtra("query",source.json()),93);}
}
