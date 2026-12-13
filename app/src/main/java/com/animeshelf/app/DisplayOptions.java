package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.widget.*;
import android.view.*;
import java.util.*;

public final class DisplayOptions {
    public static final String PREF_INLINE_STACK_OUTLINE="showInlineStackOutline";
    public static boolean showInlineStackOutline(Context context){
        return context.getSharedPreferences("display",0).getBoolean(PREF_INLINE_STACK_OUTLINE,true);
    }

    public static void apply(Context c,LibraryQuery q){
        readOrder(c.getSharedPreferences("display",0),q);
        if("manual".equals(q.sort)&&!"album".equals(q.mode))q.sort="modified";
        if("custom".equals(q.sort)&&!CustomOrder.exists(AppDatabase.get(c),q))q.sort="modified";
    }
    public static void applyMedia(Context c,LibraryQuery q){
        new MediaSort(c,q).read(q);
        if("manual".equals(q.sort)&&!"album".equals(q.mode))q.sort="modified";
        if("custom".equals(q.sort)&&!CustomOrder.exists(AppDatabase.get(c),q))q.sort="modified";
    }
    static boolean showGroupHeaders(Context c){
        return showGroupHeaders(c.getSharedPreferences("display",0));
    }
    static boolean showGroupHeaders(SharedPreferences prefs){
        return prefs.getBoolean("showMediaGroupHeaders",true);
    }
    static void readOrder(SharedPreferences prefs,LibraryQuery q){
        q.namePrefixChars=Math.max(1,Math.min(4,prefs.getInt("namePrefixChars",1)));
        q.grouping=showGroupHeaders(prefs)?prefs.getString("dateGrouping","day"):"none";
        q.sort=withoutCaptureSort(prefs);
        q.ascending=prefs.contains("sortAscending")?prefs.getBoolean("sortAscending",false):null;
    }
    public static PopupWindow show(Activity a,Runnable reload){return show(a,a.findViewById(R.id.btnSort),reload);}
    static PopupWindow show(Activity a,View anchor,Runnable reload){
        return show(a,anchor,null,reload);
    }
    public static PopupWindow show(Activity a,View anchor,LibraryQuery scope,Runnable reload){
        MediaSort order=new MediaSort(a,scope);
        SharedPreferences prefs=order.prefs;
        boolean stack=scope!=null&&"stack".equals(scope.mode);
        boolean album=scope!=null&&"album".equals(scope.mode);
        boolean similar=scope!=null&&"similarClusters".equals(scope.mode);
        String[] keys=stack?new String[]{"stack","modified","name","rating","size","path","custom"}
                :album?new String[]{"modified","name","rating","size","path","manual","custom"}
                :similar?new String[]{"modified","name","rating","size","path"}
                :new String[]{"modified","name","rating","size","path","custom"};
        String[] labels=stack?new String[]{"主图优先","最后修改日期","文件名","评分","文件大小","完整路径","自定义排序"}
                :album?new String[]{"最后修改日期","文件名","评分","文件大小","完整路径","相册手动顺序","自定义排序"}
                :similar?new String[]{"最后修改日期","文件名","评分","文件大小","完整路径"}
                :new String[]{"最后修改日期","文件名","评分","文件大小","完整路径","自定义排序"};
        String[] units={"day","week","month","year"};
        String[] intervals={"按日分组","按周分组","按月分组","按年分组"};
        String[] prefixes={"首字符","前 2 个字符","前 3 个字符","前 4 个字符"};
        LinearLayout body=TagUi.column(a);
        ScrollView scroll=new ScrollView(a);
        scroll.addView(body);
        PopupWindow popup=ToolbarChoices.panel(a,scroll,Ui.dp(a,248));
        TextView heading=ToolbarChoices.row(a,"媒体排序");
        heading.setTextSize(14);
        heading.setTextColor(a.getColor(R.color.muted));
        heading.setBackground(null);
        heading.setFocusable(false);
        body.addView(heading,new LinearLayout.LayoutParams(-1,Ui.dp(a,36)));
        SettingsUi.divider(body);
        TextView[] fields=new TextView[keys.length],directions=new TextView[2];
        LinearLayout groupRow=new LinearLayout(a);
        groupRow.setGravity(Gravity.CENTER_VERTICAL);
        CheckBox grouping=new CheckBox(a);
        grouping.setText("显示分组");
        grouping.setPadding(Ui.dp(a,8),0,0,0);
        grouping.setChecked(!"none".equals(order.string("dateGrouping","day")));
        TextView groupMode=ToolbarChoices.row(a,"");
        ToolbarIcons.Icon arrow=new ToolbarIcons.Icon("down",a.getColor(R.color.muted));
        arrow.setBounds(0,0,Ui.dp(a,14),Ui.dp(a,14));
        groupMode.setCompoundDrawablesRelative(null,null,arrow,null);
        Runnable render=()->{
            String sort=order.sort();
            grouping.setChecked(showGroupHeaders(prefs)&&!"none".equals(order.string("dateGrouping","day")));
            for(int n=0;n<keys.length;n++)ToolbarChoices.underline(fields[n],keys[n].equals(sort));
            boolean ascending=order.bool("sortAscending","name".equals(sort)||"manual".equals(sort));
            for(int n=0;n<2;n++)ToolbarChoices.styleDirection(a,directions[n],ascending==(n==0));
            boolean date=MediaSections.chronological(sort),name="name".equals(sort);
            int unit=Math.max(0,Arrays.asList(units).indexOf(order.string("dateGroupUnit","day")));
            int prefix=Math.max(0,Math.min(3,order.number("namePrefixChars",1)-1));
            groupMode.setText(date?intervals[unit]:prefixes[prefix]);
            groupMode.setVisibility(date||name?View.VISIBLE:View.GONE);
            groupMode.setEnabled(grouping.isChecked());
            groupMode.setAlpha(grouping.isChecked()?1f:.45f);
        };
        for(int n=0;n<keys.length;n++){
            String key=keys[n];
            TextView field=fields[n]=ToolbarChoices.row(a,labels[n]);
            body.addView(field,new LinearLayout.LayoutParams(-1,Ui.dp(a,42)));
            field.setOnClickListener(v->{prefs.edit().putString(order.key("sort"),key).apply();render.run();reload.run();});
        }
        SettingsUi.divider(body);
        groupRow.addView(grouping,new LinearLayout.LayoutParams(0,Ui.dp(a,48),1));
        groupRow.addView(groupMode,new LinearLayout.LayoutParams(-2,Ui.dp(a,48)));
        if(!similar)body.addView(groupRow);
        grouping.setOnClickListener(button->{
            boolean checked=grouping.isChecked();
            SharedPreferences.Editor edit=prefs.edit()
                    .putString(order.key("dateGrouping"),checked?order.string("dateGroupUnit","day"):"none");
            if(checked)edit.putBoolean("showMediaGroupHeaders",true);
            edit.apply();
            render.run();reload.run();
        });
        PopupWindow[] groupPopup={null};
        groupMode.setOnClickListener(v->{
            boolean date=MediaSections.chronological(order.sort());
            int current=date?Math.max(0,Arrays.asList(units).indexOf(order.string("dateGroupUnit","day")))
                    :Math.max(0,Math.min(3,order.number("namePrefixChars",1)-1));
            groupPopup[0]=ToolbarChoices.choose(a,groupMode,date?intervals:prefixes,current,Gravity.END,null,n->{
                SharedPreferences.Editor edit=prefs.edit();
                if(date)edit.putString(order.key("dateGroupUnit"),units[n]).putString(order.key("dateGrouping"),units[n]);
                else edit.putInt(order.key("namePrefixChars"),n+1);
                edit.apply();render.run();reload.run();
            });
        });
        popup.setOnDismissListener(()->{if(groupPopup[0]!=null)groupPopup[0].dismiss();});
        CheckBox fit=new CheckBox(a);
        fit.setPadding(Ui.dp(a,8),0,0,0);
        fit.setText("保留缩略图原始比例");
        fit.setChecked(prefs.getBoolean("fit",false));
        fit.setOnCheckedChangeListener((button,checked)->{prefs.edit().putBoolean("fit",checked).apply();reload.run();});
        body.addView(fit,new LinearLayout.LayoutParams(-1,Ui.dp(a,44)));
        if(scope!=null&&!similar){
            CheckBox local=new CheckBox(a);
            local.setPadding(Ui.dp(a,8),0,0,0);
            local.setText("排序只在当前界面生效");
            local.setChecked(order.local());
            local.setOnCheckedChangeListener((button,checked)->{order.setLocal(checked);render.run();reload.run();});
            body.addView(local,new LinearLayout.LayoutParams(-1,Ui.dp(a,44)));
        }
        LinearLayout directionRow=new LinearLayout(a);
        directionRow.setPadding(Ui.dp(a,8),Ui.dp(a,4),Ui.dp(a,8),Ui.dp(a,8));
        body.addView(directionRow);
        for(int n=0;n<2;n++){
            boolean asc=n==0;
            TextView direction=directions[n]=ToolbarChoices.row(a,asc?"升序":"降序");
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,Ui.dp(a,40),1);
            if(asc)size.rightMargin=Ui.dp(a,6);
            directionRow.addView(direction,size);
            direction.setOnClickListener(v->{prefs.edit().putBoolean(order.key("sortAscending"),asc).apply();reload.run();popup.dismiss();});
        }
        render.run();
        int maxHeight=Ui.dp(a,Math.max(88,a.getResources().getConfiguration().screenHeightDp-112));
        if(Ui.dp(a,scope==null?476:520)>maxHeight)popup.setHeight(maxHeight);
        popup.showAsDropDown(anchor,0,0,Gravity.END);
        return popup;
    }
    static String withoutCaptureSort(SharedPreferences prefs){
        String sort=prefs.getString("sort","date"),normalized=normalizedSort(sort);
        if(!normalized.equals(sort))prefs.edit().putString("sort",normalized).apply();
        return normalized;
    }
    static String normalizedSort(String sort){
        return switch(sort){case "date","oldest","taken","takenModified" -> "modified";default -> sort;};
    }
    static PopupWindow views(Activity a,View anchor,Runnable reload){
        SharedPreferences p=a.getSharedPreferences("display",0);
        int columns=p.getInt("columns",3);
        String layoutMode=p.getString("layoutMode",com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_GRID);
        int active=columns==1?1
                :com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_BORDERLESS.equals(layoutMode)?2
                :com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_WATERFALL.equals(layoutMode)?3:0;
        ToolbarChoices.Submenu grid=new ToolbarChoices.Submenu(0,new String[]{"2 列","3 列","4 列","5 列","6 列"},
                columns>=2&&columns<=6?columns-2:-1,choice->{
                    p.edit().putInt("columns",choice+2)
                            .putString("layoutMode",com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_GRID).apply();
                    reload.run();
                });
        String[] labels={"网格视图","大缩略图",
                a.getString(R.string.layout_mode_borderless),
                a.getString(R.string.layout_mode_waterfall)};
        return ToolbarChoices.choose(a,anchor,"更改视图",labels,active,
                Gravity.END,grid,choice->{
                    SharedPreferences.Editor edit=p.edit();
                    if(choice==1){
                        edit.putInt("columns",1).putString("layoutMode",com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_GRID);
                    }else if(choice==2){
                        if(columns<2)edit.putInt("columns",3);
                        edit.putString("layoutMode",com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_BORDERLESS);
                    }else if(choice==3){
                        if(columns<2)edit.putInt("columns",2);
                        edit.putString("layoutMode",com.animeshelf.app.grid.MediaRecyclerView.LAYOUT_WATERFALL);
                    }
                    edit.apply();
                    reload.run();
                });
    }
    public static AlertDialog plain(AlertDialog dialog){android.content.Context c=dialog.getContext();Window window=dialog.getWindow();if(window!=null){window.setBackgroundDrawableResource(R.drawable.bg_dialog_panel);window.setLayout(Math.min(c.getResources().getDisplayMetrics().widthPixels-Ui.dp(c,32),Ui.dp(c,480)),ViewGroup.LayoutParams.WRAP_CONTENT);}return dialog;}
    public static void choose(Activity a,String title,String[] labels,int current,java.util.function.IntConsumer applied){int[] choice={current};plain(new AlertDialog.Builder(a).setTitle(title).setSingleChoiceItems(labels,current,(d,n)->choice[0]=n).setPositiveButton("应用",(d,n)->applied.accept(choice[0])).setNegativeButton("取消",null).show());}
    public static Spinner choices(Activity a,String[] labels){Spinner spinner=new Spinner(a);ArrayAdapter<String> adapter=new ArrayAdapter<>(a,android.R.layout.simple_spinner_item,labels);adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);spinner.setAdapter(adapter);return spinner;}
}
