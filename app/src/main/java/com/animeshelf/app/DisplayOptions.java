package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.widget.*;
import android.view.*;
import java.util.*;

public final class DisplayOptions {
    public static void apply(Context c,LibraryQuery q){SharedPreferences p=c.getSharedPreferences("display",0);q.namePrefixChars=Math.max(1,Math.min(4,p.getInt("namePrefixChars",1)));q.grouping=p.getString("dateGrouping","day");q.sort=withoutCaptureSort(p);q.ascending=p.contains("sortAscending")?p.getBoolean("sortAscending",false):null;if("custom".equals(q.sort)&&!CustomOrder.exists(AppDatabase.get(c),q))q.sort="modified";}
    public static void show(Activity a,Runnable reload){
        SharedPreferences prefs=a.getSharedPreferences("display",0);String[] keys={"modified","name","rating","size","path","manual","custom"};
        String old=withoutCaptureSort(prefs);int index=Arrays.asList(keys).indexOf(old);final int[] selected={Math.max(0,index)};
        LinearLayout options=new LinearLayout(a);options.setOrientation(LinearLayout.VERTICAL);options.setPadding(Ui.dp(a,20),0,Ui.dp(a,12),0);
        final boolean[] asc={prefs.getBoolean("sortAscending","name".equals(old)||"manual".equals(old))},groups={!"none".equals(prefs.getString("dateGrouping","day"))};
        LinearLayout direction=SettingsUi.row(a,"排列方向",asc[0]?"升序":"降序",()->choose(a,"排列方向",new String[]{"升序","降序"},asc[0]?0:1,n->{asc[0]=n==0;((TextView)((LinearLayout)options.getChildAt(0)).getChildAt(1)).setText(asc[0]?"升序":"降序");}));options.addView(direction);SettingsUi.divider(options);
        options.addView(SettingsUi.row(a,"分组标题",groups[0]?"显示":"隐藏",()->choose(a,"分组标题",new String[]{"显示","隐藏"},groups[0]?0:1,n->{groups[0]=n==0;((TextView)((LinearLayout)options.getChildAt(2)).getChildAt(1)).setText(groups[0]?"显示":"隐藏");})));
        plain(new AlertDialog.Builder(a).setTitle("媒体排序").setSingleChoiceItems(new String[]{"最后修改日期","文件名","评分","文件大小","完整路径","相册手动顺序","自定义排序"},selected[0],(d,n)->selected[0]=n).setView(options)
            .setPositiveButton("应用",(d,n)->{prefs.edit().putString("sort",keys[selected[0]]).putBoolean("sortAscending",asc[0]).putString("dateGrouping",groups[0]?prefs.getString("dateGroupUnit","day"):"none").apply();reload.run();})
            .setNeutralButton("显示方式",(d,n)->layout(a,reload)).setNegativeButton("取消",null).show());
    }
    static String withoutCaptureSort(SharedPreferences prefs){String sort=prefs.getString("sort","date");if("date".equals(sort)||"oldest".equals(sort)||"taken".equals(sort)||"takenModified".equals(sort)){sort="modified";prefs.edit().putString("sort",sort).apply();}return sort;}
    static void layout(Activity a,Runnable reload){
        SharedPreferences p=a.getSharedPreferences("display",0);
        String[] labels={"网格列数","缩略图比例","分组标题"};String[] hints={p.getInt("columns",3)+" 列",p.getBoolean("fit",false)?"保留图片比例":"填满方格","none".equals(p.getString("dateGrouping","day"))?"不显示":"按当前排序方式分组"};
        BaseAdapter adapter=new BaseAdapter(){public int getCount(){return labels.length;}public Object getItem(int n){return labels[n];}public long getItemId(int n){return n;}public View getView(int n,View recycled,ViewGroup parent){LinearLayout row=SettingsUi.row(a,labels[n],hints[n],()->{});row.setClickable(false);row.setFocusable(false);return row;}};
        AlertDialog dialog=plain(new AlertDialog.Builder(a).setTitle("媒体显示方式").setAdapter(adapter,(d,n)->{
            if(n==0)choose(a,"网格列数",new String[]{"2 列","3 列","4 列","5 列","6 列"},Math.max(0,Math.min(4,p.getInt("columns",3)-2)),value->{p.edit().putInt("columns",value+2).apply();a.recreate();});
            else if(n==1)choose(a,"缩略图比例",new String[]{"填满方格","保留图片比例"},p.getBoolean("fit",false)?1:0,value->{p.edit().putBoolean("fit",value==1).apply();a.recreate();});
            else grouping(a);
        }).setNegativeButton("关闭",null).show());
        dialog.getListView().setDivider(new android.graphics.drawable.ColorDrawable(a.getColor(R.color.line)));dialog.getListView().setDividerHeight(Ui.dp(a,1));
    }
    static AlertDialog plain(AlertDialog dialog){android.content.Context c=dialog.getContext();Window window=dialog.getWindow();if(window!=null){window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(c.getColor(R.color.surface)));window.setLayout(Math.min(c.getResources().getDisplayMetrics().widthPixels-Ui.dp(c,32),Ui.dp(c,480)),ViewGroup.LayoutParams.WRAP_CONTENT);}return dialog;}
    static void choose(Activity a,String title,String[] labels,int current,java.util.function.IntConsumer applied){int[] choice={current};plain(new AlertDialog.Builder(a).setTitle(title).setSingleChoiceItems(labels,current,(d,n)->choice[0]=n).setPositiveButton("应用",(d,n)->applied.accept(choice[0])).setNegativeButton("取消",null).show());}
    static Spinner choices(Activity a,String[] labels){Spinner spinner=new Spinner(a);ArrayAdapter<String> adapter=new ArrayAdapter<>(a,android.R.layout.simple_spinner_item,labels);adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);spinner.setAdapter(adapter);return spinner;}
    static void grouping(Activity a){
        SharedPreferences prefs=a.getSharedPreferences("display",0);LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(Ui.dp(a,20),Ui.dp(a,8),Ui.dp(a,20),Ui.dp(a,12));
        CheckBox enabled=new CheckBox(a);enabled.setText("显示分组标题");enabled.setChecked(!"none".equals(prefs.getString("dateGrouping","day")));body.addView(enabled);body.addView(Ui.muted(a,"日期排序"));Spinner date=choices(a,new String[]{"按天分组","按月分组"});date.setSelection("month".equals(prefs.getString("dateGroupUnit","day"))?1:0);body.addView(date,new LinearLayout.LayoutParams(-1,Ui.dp(a,48)));
        body.addView(Ui.muted(a,"名称排序"));Spinner name=choices(a,new String[]{"首字符","前 2 个字符","前 3 个字符","前 4 个字符"});name.setSelection(Math.max(0,Math.min(3,prefs.getInt("namePrefixChars",1)-1)));body.addView(name,new LinearLayout.LayoutParams(-1,Ui.dp(a,48)));body.addView(Ui.muted(a,"按评分排序时，自动按星级分组；按大小或路径排序时，显示对应分组。"));
        plain(new AlertDialog.Builder(a).setTitle("分组标题").setView(body).setPositiveButton("应用",(d,n)->{String unit=date.getSelectedItemPosition()==1?"month":"day";prefs.edit().putString("dateGroupUnit",unit).putString("dateGrouping",enabled.isChecked()?unit:"none").putInt("namePrefixChars",name.getSelectedItemPosition()+1).apply();a.recreate();}).setNegativeButton("取消",null).show());
    }
}
