package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.widget.CheckBox;
import java.text.Collator;
import java.util.*;
import java.util.function.*;

public final class CategoryOrder {
    public static void show(Activity a,String category,Runnable refresh){
        SharedPreferences prefs=a.getSharedPreferences("display",0);String key=category+"Sort";final int[] field={"count".equals(prefs.getString(key,"name"))?1:0};
        CheckBox asc=new CheckBox(a);asc.setText("升序（取消为降序）");asc.setChecked(prefs.getBoolean(category+"Ascending",true));
        new AlertDialog.Builder(a).setTitle("folder".equals(category)?"文件夹排序":"相册排序").setSingleChoiceItems(new String[]{"名称","媒体文件数量"},field[0],(d,n)->field[0]=n).setView(asc)
            .setPositiveButton("应用",(d,n)->{prefs.edit().putString(key,field[0]==0?"name":"count").putBoolean(category+"Ascending",asc.isChecked()).apply();refresh.run();}).setNegativeButton("取消",null).show();
    }
    static <T> Comparator<T> comparator(Context a,String category,Function<T,String> name,ToIntFunction<T> count){
        SharedPreferences p=a.getSharedPreferences("display",0);boolean number="count".equals(p.getString(category+"Sort","name")),asc=p.getBoolean(category+"Ascending",true);Collator collator=Collator.getInstance(Locale.CHINA);
        return (x,y)->{int c=number?Integer.compare(count.applyAsInt(x),count.applyAsInt(y)):0;if(c==0)c=collator.compare(name.apply(x),name.apply(y));return asc?c:-c;};
    }
    static Comparator<Models.FolderNode> folderComparator(Context a,boolean nested){
        Set<String> pins=new HashSet<>();try(android.database.Cursor q=AppDatabase.get(a).getReadableDatabase().rawQuery("SELECT key FROM library_settings WHERE key LIKE 'folderPin:%'",null)){while(q.moveToNext())pins.add(q.getString(0).substring(10));}Comparator<Models.FolderNode> normal=folderBaseComparator(a,nested);return (x,y)->{boolean px=pins.contains(x.path),py=pins.contains(y.path);return px==py?normal.compare(x,y):px?-1:1;};
    }
    static Comparator<Models.FolderNode> folderBaseComparator(Context a,boolean nested){
        SharedPreferences p=a.getSharedPreferences("display",0);if(!"modified".equals(p.getString("folderSort","name")))return comparator(a,"folder",x->x.name,x->nested?x.totalCount:x.directCount);
        boolean asc=p.getBoolean("folderAscending",true);Comparator<Models.FolderNode> names=comparator(a,"folder",x->x.name,x->0);return (x,y)->{int c=Long.compare(nested?x.modified:x.directModified,nested?y.modified:y.directModified);return c==0?names.compare(x,y):asc?c:-c;};
    }
    public static void folders(Context a,List<Models.FolderNode> rows){rows.sort(folderComparator(a,true));for(Models.FolderNode row:rows)folders(a,row.children);}
    public static void flatFolders(Context a,List<Models.FolderNode> rows){rows.sort(folderComparator(a,false));}
    public static void albums(Context a,List<Models.Album> rows){Comparator<Models.Album> names=comparator(a,"album",x->x.name,x->x.count);SharedPreferences p=a.getSharedPreferences("display",0);boolean modified="modified".equals(p.getString("albumSort","name")),asc=p.getBoolean("albumAscending",true);rows.sort((x,y)->{if(x.sortOrder<0||y.sortOrder<0){int order=Long.compare(x.sortOrder,y.sortOrder);if(order!=0)return order;}if(modified){int order=Long.compare(x.modified,y.modified);if(order!=0)return asc?order:-order;}return names.compare(x,y);});}
}
