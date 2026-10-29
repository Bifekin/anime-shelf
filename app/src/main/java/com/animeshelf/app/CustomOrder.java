package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.*;

/** View-scoped order references never rename or touch image files. */
final class CustomOrder {
    static String scope(LibraryQuery source){LibraryQuery q=LibraryQuery.parse(source.json());q.categoryCover=true;q.sort="";q.grouping="";q.ascending=null;q.namePrefixChars=1;return q.json();}
    static boolean exists(AppDatabase db,LibraryQuery q){try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM custom_media_order WHERE scope=? LIMIT 1",new String[]{scope(q)})){return c.moveToFirst();}}
    static void arrange(AppDatabase db,LibraryQuery q,List<Long> selection,int position){
        List<Long> all=q.ids(db);Set<Long> selected=new LinkedHashSet<>(selection);if(selected.isEmpty()||!all.containsAll(selected))throw new IllegalArgumentException("选择范围已变化，请重新选择");List<Long> moved=new ArrayList<>();for(long id:all)if(selected.contains(id))moved.add(id);all.removeAll(selected);if(position<1||position>all.size()+1)throw new IllegalArgumentException("目标序号应为 1 到 "+(all.size()+1));all.addAll(position-1,moved);
        SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();try{String key=scope(q);sql.delete("custom_media_order","scope=?",new String[]{key});try(SQLiteStatement st=sql.compileStatement("INSERT INTO custom_media_order(scope,media_id,position) VALUES(?,?,?)")){for(int i=0;i<all.size();i++){st.bindString(1,key);st.bindLong(2,all.get(i));st.bindLong(3,i);st.executeInsert();}}sql.setTransactionSuccessful();}finally{sql.endTransaction();}
    }
    static void show(Activity a,LibraryQuery source,List<Long> ids,Runnable done){LibraryQuery q=LibraryQuery.parse(source.json());new AlertDialog.Builder(a).setTitle("设置自定义排序").setItems(new String[]{"调整所选图片的位置","恢复默认排序"},(d,n)->{
        if(n==0)TagUi.input(a,"调整所选图片位置","目标序号，从 1 开始","1",value->{int position=Integer.parseInt(value);TaskUi.run(a,"设置自定义排序",p->{arrange(AppDatabase.get(a),q,ids,position);a.getSharedPreferences("display",0).edit().putString("sort","custom").putBoolean("sortAscending",true).apply();return "已调整所选图片的位置，未修改文件。";},done);});
        else{AppDatabase.get(a).getWritableDatabase().delete("custom_media_order","scope=?",new String[]{scope(q)});a.getSharedPreferences("display",0).edit().putString("sort","date").apply();done.run();}
    }).setNegativeButton("取消",null).show();}
}
