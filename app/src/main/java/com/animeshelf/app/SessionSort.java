package com.animeshelf.app;

import android.app.*;
import android.view.View;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** The result token and filters always come from the original management intent. */
final class SessionSort {
    private final Activity host;
    private final SearchStyle ui;
    private final LibraryQuery view;
    private final LinearLayout body;
    private final List<Runnable> bindings=new ArrayList<>();

    static void copyView(LibraryQuery from,LibraryQuery to){
        to.sort=from.sort;to.ascending=from.ascending;to.grouping=from.grouping;
        to.namePrefixChars=from.namePrefixChars;to.foldStacks=from.foldStacks;
    }
    SessionSort(Activity host,LibraryQuery source,Consumer<LibraryQuery> apply,Runnable custom){
        this.host=host;ui=new SearchStyle(host);view=LibraryQuery.parse(source.json());
        ScrollView scroll=new ScrollView(host);
        body=TagUi.column(host);body.setPadding(ui.dp(20),ui.dp(10),ui.dp(20),ui.dp(8));scroll.addView(body);
        body.addView(ui.text("仅影响本次管理，返回搜索后保留原顺序",13,ui.muted,false));
        var sorts=section(R.string.sf_sort);
        String[] keys={"modified","taken","takenModified","name","rating","size","path"};
        String[] labels=host.getString(R.string.sf_sorts).split(",");
        for(int i=0;i<keys.length;i++){
            String key=keys[i];
            choice(sorts,"sort:"+key,labels[i],()->key.equals(view.sort),()->view.sort=key);
        }
        var order=section(R.string.sf_direction);
        choice(order,"asc",host.getString(R.string.sf_asc),view::isAscending,()->view.ascending=true);
        choice(order,"desc",host.getString(R.string.sf_desc),()->!view.isAscending(),()->view.ascending=false);
        var group=section(R.string.sf_group);
        String[] units=host.getString(R.string.sf_groups).split(",");
        int i=0;
        for(String key:List.of("none","day","week","month","year")){
            Button b=choice(group,"group:"+key,units[i++],()->key.equals(view.grouping),()->view.grouping=key);
            if(!"none".equals(key))bindings.add(()->b.setVisibility(MediaSections.chronological(view.sort)?View.VISIBLE:View.GONE));
        }
        var bySort=choice(group,"group:bySort","",()->!"none".equals(view.grouping),()->view.grouping="day");
        var prefix=section(R.string.sf_by_name);
        for(int n=1;n<=8;n++){
            int chars=n;
            choice(prefix,"prefix:"+n,n+" 字",()->view.namePrefixChars==chars,()->view.namePrefixChars=chars);
        }
        bindings.add(()->{
            int label=switch(view.sort){
                case "name"->R.string.sf_by_name;case "rating"->R.string.sf_by_rating;
                case "size"->R.string.sf_by_size;case "path"->R.string.sf_by_folder;default->0;
            };
            bySort.setVisibility(label==0?View.GONE:View.VISIBLE);
            if(label!=0)bySort.setText(label);
            int show="name".equals(view.sort)&&!"none".equals(view.grouping)?View.VISIBLE:View.GONE;
            prefix.setVisibility(show);body.getChildAt(body.indexOfChild(prefix)-1).setVisibility(show);
            int normal="custom".equals(view.sort)?View.GONE:View.VISIBLE;
            for(View v:List.of(order,group)){
                v.setVisibility(normal);body.getChildAt(body.indexOfChild(v)-1).setVisibility(normal);
            }
        });
        var dialog=new GalleryDialogBuilder(host).setTitle("管理排序").setView(scroll).setNegativeButton("取消",null)
                .setPositiveButton("应用",(d,n)->apply.accept(view)).create();
        var edit=ui.action(sorts,"自定义排序",()->{dialog.dismiss();custom.run();});
        bindings.add(()->ui.tool(edit,null,"custom".equals(view.sort)));
        bind();dialog.show();ui.dialog(dialog);
    }
    private SearchWrap section(int label){
        TextView title=ui.text(host.getString(label),13,ui.muted,true);
        title.setPadding(0,ui.dp(14),0,ui.dp(4));body.addView(title);
        var row=new SearchWrap(host);body.addView(row);return row;
    }
    private Button choice(SearchWrap row,String key,String label,BooleanSupplier selected,Runnable choose){
        Button b=ui.action(row,label,()->{choose.run();bind();});b.setTag(key);
        bindings.add(()->{boolean on=selected.getAsBoolean();ui.tool(b,null,on);b.setSelected(on);
            b.setSingleLine(false);b.setMaxLines(3);b.setMinimumHeight(ui.dp(48));});
        return b;
    }
    private void bind(){bindings.forEach(Runnable::run);}
}