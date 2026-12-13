package com.animeshelf.app;

import android.app.*;
import android.view.*;
import android.widget.*;
import java.util.*;

final class SearchFilters {
    private final GlobalSearchActivity host;
    private final SearchSpec draft;
    private final Dialog sheet;
    private final LinearLayout body;
    private final List<Runnable> updates=new ArrayList<>();
    private static final String[] KEYS={"minRating","maxRating","minDate","maxDate","minSize","maxSize","minWidth","minHeight","extension","minTags","maxTags"};
    private static final String[] LABELS={"最低星级","最高星级","修改日起 yyyy-MM-dd","修改日止 yyyy-MM-dd","最小字节","最大字节","最小宽度 px","最小高度 px","扩展名","最少标签","最多标签"};
    static String label(String key,String value){
        if(key.contains(":"))return (key.startsWith("exclude:")?"排除 ":"")+value;
        int i=Arrays.asList(KEYS).indexOf(key);
        if(i>=0)return LABELS[i]+" "+value;
        return switch(key){
            case "favorite"->"收藏";case "pending"->"待保存";case "untagged"->"无标签";
            case "rating"->value.equals("0")?"未评分":value+" 星";
            case "children"->"包含子目录";case "any"->"任一标签";
            case "type"->value.equals("video")?"视频":value.equals("gif")?"动图":"图片";
            case "orientation"->value.equals("landscape")?"横图":value.equals("portrait")?"竖图":"方图";
            case "stack"->value.equals("none")?"未堆叠":value.equals("cover")?"主图":"已堆叠";
            default->value;
        };
    }
    SearchFilters(GlobalSearchActivity host,SearchSpec current){
        this.host=host;draft=SearchSpec.parse(current.json());
        sheet=new Dialog(host);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root=TagUi.column(host);
        ScrollView scroll=new ScrollView(host);
        body=TagUi.column(host);
        int pad=Ui.dp(host,16);
        body.setPadding(pad,pad,pad,pad);
        scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        build();
        LinearLayout actions=new LinearLayout(host);
        action(actions,host.getString(R.string.live_search_reset),()->{
            sheet.dismiss();
            SearchSpec blank=new SearchSpec();blank.term=current.term;
            new SearchFilters(host,blank);
        });
        action(actions,host.getString(R.string.live_search_cancel),sheet::dismiss);
        action(actions,host.getString(R.string.live_search_apply),()->{
            try{
                for(Runnable update:updates)update.run();
                if(draft.fields.isEmpty())throw new IllegalArgumentException("至少选择一个匹配字段");
                for(String suffix:List.of("Rating","Size","Tags","Date")){
                    String min=draft.filters.get("min"+suffix),max=draft.filters.get("max"+suffix);
                    if(min!=null&&max!=null&&("Date".equals(suffix)?min.compareTo(max)>0:Long.parseLong(min)>Long.parseLong(max)))
                        throw new IllegalArgumentException("下限不能超过上限");
                }
                sheet.dismiss();host.apply(draft);
            }catch(IllegalArgumentException e){Ui.toast(host,e.getMessage());}
        });
        root.addView(actions);
        sheet.setContentView(root);
        sheet.show();
        Window window=sheet.getWindow();
        window.setGravity(Gravity.BOTTOM);
        window.setLayout(-1,-2);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    private void action(LinearLayout row,String title,Runnable click){
        Button b=Ui.button(host,title);b.setOnClickListener(v->click.run());
        row.addView(b,new LinearLayout.LayoutParams(0,-2,1));
    }
    private void section(String title){
        TextView t=new TextView(host);t.setText(title);t.setTextSize(17);body.addView(t);
    }
    private void choice(String title,String current,String keys,String labels,java.util.function.Consumer<String> save){
        section(title);
        List<String> options=Arrays.asList(keys.split(",",-1));
        Spinner spinner=new Spinner(host);
        spinner.setAdapter(new ArrayAdapter<>(host,android.R.layout.simple_spinner_dropdown_item,labels.split(",")));
        spinner.setSelection(Math.max(0,options.indexOf(current)));
        body.addView(spinner,new LinearLayout.LayoutParams(-1,Ui.dp(host,48)));
        updates.add(()->save.accept(options.get(spinner.getSelectedItemPosition())));
    }
    private void filter(String title,String key,String keys){
        StringJoiner labels=new StringJoiner(",");labels.add("不限");
        for(String value:keys.split(","))labels.add(label(key,value));
        choice(title,draft.filters.get(key),","+keys,labels.toString(),value->put(key,value));
    }
    private void put(String key,String value){
        if(value.isEmpty())draft.filters.remove(key);else draft.filters.put(key,value);
    }
    private void check(String label,boolean initial,java.util.function.Consumer<Boolean> update){
        CheckBox c=new CheckBox(host);c.setText(label);c.setChecked(initial);body.addView(c);
        updates.add(()->update.accept(c.isChecked()));
    }
    private void build(){
        section("范围与标签 · 未指定时搜索全部可见图库");
        LinearLayout selected=TagUi.column(host);body.addView(selected);
        Runnable refresh=()->{
            selected.removeAllViews();
            for(var e:draft.filters.entrySet())if(e.getKey().contains(":")){
                String key=e.getKey();
                Button b=Ui.button(host,label(key,e.getValue())+" ×");
                b.setOnClickListener(v->{draft.filters.remove(key);selected.removeView(v);});
                selected.addView(b);
            }
        };
        refresh.run();
        for(String name:List.of("标签","排除标签","相册","文件夹","来源")){
            if(name.equals("来源")&&!host.originsEnabled)continue;
            Button b=Ui.button(host,"＋ "+name);
            b.setOnClickListener(v->host.choose(draft,name,refresh));body.addView(b);
        }
        for(String key:List.of("children","any","favorite","untagged","pending"))
            check(label(key,"1"),draft.filters.containsKey(key),on->put(key,on?"1":""));
        filter("媒体类型","type","image,video,gif");
        filter("方向","orientation","landscape,portrait,square");
        filter("评分","rating","0,1,2,3,4,5");
        filter("堆叠","stack","stacked,none,cover");
        section(host.getString(R.string.live_search_fields));
        for(var field:new SearchSpec().fields)check(field.label,draft.fields.contains(field),on->{
            if(on)draft.fields.add(field);else draft.fields.remove(field);
        });
        section(host.getString(R.string.live_search_advanced));
        for(int i=0;i<KEYS.length;i++){
            String key=KEYS[i];
            EditText edit=new EditText(host);edit.setSingleLine();edit.setHint(LABELS[i]);
            edit.setText(draft.filters.get(key));body.addView(edit);
            updates.add(()->{
                String value=edit.getText().toString().trim();
                if(!value.isEmpty()&&!key.equals("extension")){
                    if(key.endsWith("Date")){
                        try{java.time.LocalDate.parse(value);}catch(Exception invalid){throw new IllegalArgumentException("日期格式应为 yyyy-MM-dd");}
                    }else if(!value.matches("[0-9]{1,15}")||key.endsWith("Rating")&&Long.parseLong(value)>5)
                        throw new IllegalArgumentException("请检查数值和星级范围");
                }
                put(key,value);
            });
        }
        choice("排序",draft.sort,"modified,taken,takenModified,name,rating,size,path","修改时间,拍摄时间,拍摄或修改时间,名称,评分,大小,路径",s->draft.sort=s);
        choice("分组",draft.grouping,"none,day,month,year","不分组,日,月,年",s->draft.grouping=s);
        check("升序",draft.ascending,v->draft.ascending=v);
        check(host.getString(R.string.live_search_fold),draft.fold,v->draft.fold=v);
    }
}