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
    public static void folders(Context a,List<Models.FolderNode> rows){rows.sort(comparator(a,"folder",x->x.name,x->x.totalCount));for(Models.FolderNode row:rows)folders(a,row.children);}
    public static void flatFolders(Context a,List<Models.FolderNode> rows){rows.sort(comparator(a,"folder",x->x.name,x->x.directCount));}
    public static void albums(Context a,List<Models.Album> rows){rows.sort(comparator(a,"album",x->x.name,x->x.count));}
}
