package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.widget.*;
import java.util.*;

public final class DisplayOptions {
    public static void apply(Context c,LibraryQuery q){SharedPreferences p=c.getSharedPreferences("display",0);q.namePrefixChars=Math.max(1,Math.min(4,p.getInt("namePrefixChars",1)));q.grouping=p.getString("dateGrouping","day");q.sort=withoutCaptureSort(p);q.ascending=p.contains("sortAscending")?p.getBoolean("sortAscending",false):null;if("custom".equals(q.sort)&&!CustomOrder.exists(AppDatabase.get(c),q))q.sort="date";}
    public static void show(Activity a,Runnable reload){
        SharedPreferences prefs=a.getSharedPreferences("display",0);String[] keys={"date","name","modified","rating","size","path","manual","custom"};
        String old=withoutCaptureSort(prefs);int index=Arrays.asList(keys).indexOf(old);final int[] selected={Math.max(0,index)};
        LinearLayout options=new LinearLayout(a);options.setOrientation(LinearLayout.VERTICAL);options.setPadding(Ui.dp(a,20),0,Ui.dp(a,12),0);
        CheckBox asc=new CheckBox(a);asc.setText("升序（取消为降序）");asc.setChecked(prefs.getBoolean("sortAscending","name".equals(old)||"oldest".equals(old)||"manual".equals(old)));options.addView(asc);
        CheckBox groups=new CheckBox(a);groups.setText("显示分组标题");groups.setChecked(!"none".equals(prefs.getString("dateGrouping","day")));options.addView(groups);
        MenuUi.polish(new AlertDialog.Builder(a).setTitle("媒体排序").setSingleChoiceItems(new String[]{"加入日期","文件名","修改日期","评分","文件大小","完整路径","相册手动顺序","自定义排序"},selected[0],(d,n)->selected[0]=n).setView(options)
            .setPositiveButton("应用",(d,n)->{prefs.edit().putString("sort",keys[selected[0]]).putBoolean("sortAscending",asc.isChecked()).putString("dateGrouping",groups.isChecked()?prefs.getString("dateGroupUnit","day"):"none").apply();reload.run();})
            .setNeutralButton("显示方式",(d,n)->layout(a,reload)).setNegativeButton("取消",null).show());
    }
    static String withoutCaptureSort(SharedPreferences prefs){String sort=prefs.getString("sort","date");if("taken".equals(sort)||"takenModified".equals(sort)){sort="modified";prefs.edit().putString("sort",sort).apply();}return sort;}
    static void layout(Activity a,Runnable reload){
        SharedPreferences p=a.getSharedPreferences("display",0);
        MenuUi.show(a,"媒体显示方式","调整图片列表的布局与分组",new MenuUi.Entry[]{
            MenuUi.entry("网格列数","grid",p.getInt("columns",3)+" 列","布局"),MenuUi.entry("缩略图比例","grid",p.getBoolean("fit",false)?"保留图片比例":"填满方格","布局"),
            MenuUi.entry("分组标题","sort","日期、名称前缀、评分等","分类")},n->{
            if(n==0)new AlertDialog.Builder(a).setTitle("网格列数").setItems(new String[]{"2","3","4","5","6"},(x,i)->{a.getSharedPreferences("display",0).edit().putInt("columns",i+2).apply();a.recreate();}).show();
            else if(n==1)new AlertDialog.Builder(a).setTitle("缩略图比例").setItems(new String[]{"填满方格","保留图片比例"},(x,i)->{a.getSharedPreferences("display",0).edit().putBoolean("fit",i==1).apply();a.recreate();}).show();
            else grouping(a);
        });
    }
    static Spinner choices(Activity a,String[] labels){Spinner spinner=new Spinner(a);ArrayAdapter<String> adapter=new ArrayAdapter<>(a,android.R.layout.simple_spinner_item,labels);adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);spinner.setAdapter(adapter);return spinner;}
    static void grouping(Activity a){
        SharedPreferences prefs=a.getSharedPreferences("display",0);LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(Ui.dp(a,20),Ui.dp(a,8),Ui.dp(a,20),Ui.dp(a,12));
        CheckBox enabled=new CheckBox(a);enabled.setText("显示分组标题");enabled.setChecked(!"none".equals(prefs.getString("dateGrouping","day")));body.addView(enabled);body.addView(Ui.muted(a,"日期排序"));Spinner date=choices(a,new String[]{"按天分组","按月分组"});date.setSelection("month".equals(prefs.getString("dateGroupUnit","day"))?1:0);body.addView(date,new LinearLayout.LayoutParams(-1,Ui.dp(a,48)));
        body.addView(Ui.muted(a,"名称排序"));Spinner name=choices(a,new String[]{"首字符","前 2 个字符","前 3 个字符","前 4 个字符"});name.setSelection(Math.max(0,Math.min(3,prefs.getInt("namePrefixChars",1)-1)));body.addView(name,new LinearLayout.LayoutParams(-1,Ui.dp(a,48)));body.addView(Ui.muted(a,"按评分排序时，自动按星级分组；按大小或路径排序时，显示对应分组。"));
        new AlertDialog.Builder(a).setTitle("分组标题").setView(body).setPositiveButton("应用",(d,n)->{String unit=date.getSelectedItemPosition()==1?"month":"day";prefs.edit().putString("dateGroupUnit",unit).putString("dateGrouping",enabled.isChecked()?unit:"none").putInt("namePrefixChars",name.getSelectedItemPosition()+1).apply();a.recreate();}).setNegativeButton("取消",null).show();
    }
}
