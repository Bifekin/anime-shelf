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
        return show(a,anchor,scope,null,reload);
    }
    static PopupWindow show(Activity a,View anchor,LibraryQuery scope,LibraryQuery displayed,Runnable reload){
        return show(a,anchor,scope,displayed,reload,reload);
    }
    static PopupWindow show(Activity a,View anchor,LibraryQuery scope,LibraryQuery displayed,Runnable reload,Runnable fitReload){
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
        // Keep the saved smart-album view until the user changes an ordering control.
        LibraryQuery view=new LibraryQuery();
        if(displayed==null)order.read(view);
        else SessionSort.copyView(displayed,view);
        boolean smart=scope!=null&&"smart".equals(scope.mode)&&displayed!=null;
        if(scope==null&&"custom".equals(view.sort))view.sort="modified";
        class Controls {
            SharedPreferences.Editor editCurrent(){
                SharedPreferences.Editor edit=prefs.edit();
                if(smart){
                    edit.putString(order.key("sort"),normalizedSort(view.sort))
                            .putString(order.key("dateGrouping"),view.grouping)
                            .putInt(order.key("namePrefixChars"),view.namePrefixChars);
                    if(view.ascending!=null)edit.putBoolean(order.key("sortAscending"),view.ascending);
                }
                return edit;
            }
            final SortPanel panel=new SortPanel(a,anchor,"媒体排序",keys,labels,this::choose,asc->{
                editCurrent().putBoolean(order.key("sortAscending"),asc).apply();
                reload.run();
            });
            final CheckBox grouping=panel.toggle("显示分组",false);
            final Button groupMode=Ui.button(a,intervals[0]);
            PopupWindow submenu;

            boolean customAvailable;
            void choose(String key){
                if("custom".equals(key)&&!customAvailable)return;
                prefs.edit().putString(order.key("sort"),key).apply();
                refresh();
            }
            void checkCustom(){
                if(similar)return;
                Button custom=panel.field("custom");
                custom.setEnabled(false);
                TextView hint=panel.hintAfter(custom,"请先在「更多」中设置自定义排序");
                if(scope==null)return;
                LibraryQuery target=LibraryQuery.parse((displayed!=null?displayed:scope).json());
                Context app=a.getApplicationContext();
                TaskUi.interactionWorker.execute(()->{
                    boolean saved;
                    try{saved=CustomOrder.exists(AppDatabase.get(app),target);}
                    catch(android.database.SQLException error){saved=false;}
                    boolean available=saved;
                    a.runOnUiThread(()->{
                        if(!panel.popup.isShowing()||a.isFinishing()||a.isDestroyed())return;
                        customAvailable=available;
                        custom.setEnabled(available);
                        hint.setVisibility(available?View.GONE:View.VISIBLE);
                        if(!available&&"custom".equals(view.sort)){
                            view.sort="modified";
                            render();
                        }
                    });
                });
            }
            void refresh(){
                order.read(view);
                if(!customAvailable&&"custom".equals(view.sort))view.sort="modified";
                render();
                reload.run();
            }
            int unit(){
                return Math.max(0,Arrays.asList(units).indexOf("none".equals(view.grouping)
                        ?order.string("dateGroupUnit","day"):view.grouping));
            }
            int prefix(){return Math.max(0,Math.min(3,view.namePrefixChars-1));}
            void render(){
                String sort=normalizedSort(view.sort);
                boolean fixed="custom".equals(sort);
                boolean cover=stack&&"stack".equals(sort);
                boolean ascending=view.ascending!=null?view.ascending:cover||"name".equals(sort)||"manual".equals(sort);
                panel.render(sort,ascending,fixed);
                if(similar)return;
                boolean checked=!cover&&!fixed&&!"none".equals(view.grouping);
                SortPanel.checked(grouping,checked);
                grouping.setEnabled(!cover&&!fixed);
                boolean date=MediaSections.chronological(sort);
                groupMode.setText(date?intervals[unit()]:prefixes[prefix()]);
                groupMode.setVisibility(date||"name".equals(sort)?View.VISIBLE:View.GONE);
                groupMode.setEnabled(checked);
            }
            void groups(){
                groupMode.setSingleLine(false);
                groupMode.setHorizontallyScrolling(false);
                ToolbarIcons.Icon arrow=new ToolbarIcons.Icon("down",groupMode.getCurrentTextColor());
                arrow.setBounds(0,0,Ui.dp(a,14),Ui.dp(a,14));
                groupMode.setCompoundDrawablesRelative(null,null,arrow,null);
                groupMode.setCompoundDrawablePadding(Ui.dp(a,4));
                groupMode.setCompoundDrawableTintList(groupMode.getTextColors());
                panel.flow(grouping,groupMode);
                grouping.setOnClickListener(v->{
                    boolean checked=grouping.isChecked();
                    SharedPreferences.Editor edit=editCurrent()
                            .putString(order.key("dateGrouping"),checked?order.string("dateGroupUnit","day"):"none");
                    if(checked)edit.putBoolean("showMediaGroupHeaders",true);
                    edit.apply();
                    refresh();
                });
                groupMode.setOnClickListener(v->{
                    boolean date=MediaSections.chronological(view.sort);
                    submenu=ToolbarChoices.choose(a,groupMode,date?intervals:prefixes,date?unit():prefix(),Gravity.END,null,n->{
                        SharedPreferences.Editor edit=editCurrent();
                        if(date)edit.putString(order.key("dateGroupUnit"),units[n]).putString(order.key("dateGrouping"),units[n]);
                        else edit.putInt(order.key("namePrefixChars"),n+1);
                        edit.apply();
                        refresh();
                    });
                });
                panel.popup.setOnDismissListener(()->{if(submenu!=null)submenu.dismiss();});
            }
            PopupWindow open(){
                panel.section("显示选项");
                if(!similar)groups();
                CheckBox fit=panel.toggle("保留缩略图原始比例",prefs.getBoolean("fit",false));
                fit.setOnClickListener(v->{
                    SortPanel.checked(fit,fit.isChecked());
                    prefs.edit().putBoolean("fit",fit.isChecked()).apply();
                    fitReload.run();
                });
                panel.body.addView(fit,new LinearLayout.LayoutParams(-1,-2));
                if(scope!=null&&!similar){
                    CheckBox local=panel.toggle("排序只在当前界面生效",order.local());
                    local.setOnClickListener(v->{
                        order.setLocal(local.isChecked());
                        if(smart&&order.local())editCurrent().apply();
                        SortPanel.checked(local,order.local());
                        refresh();
                    });
                    panel.body.addView(local,new LinearLayout.LayoutParams(-1,-2));
                }
                checkCustom();
                render();
                return panel.show(anchor);
            }
        }
        return new Controls().open();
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
    public static void choose(Activity a,String title,String[] labels,int current,java.util.function.IntConsumer applied){int[] choice={current};plain(new GalleryDialogBuilder(a).setTitle(title).setSingleChoiceItems(labels,current,(d,n)->choice[0]=n).setPositiveButton("应用",(d,n)->applied.accept(choice[0])).setNegativeButton("取消",null).show());}
    public static Spinner choices(Activity a,String[] labels){Spinner spinner=new Spinner(a);ArrayAdapter<String> adapter=new ArrayAdapter<>(a,android.R.layout.simple_spinner_item,labels);adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);spinner.setAdapter(adapter);return spinner;}
}
