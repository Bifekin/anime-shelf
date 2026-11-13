package com.animeshelf.app;
import android.app.Activity;
import android.app.Dialog;
import android.database.Cursor;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** Keeps live query scopes intact, rather than freezing their current image IDs. */
final class SmartSource {
    private static final String INHERIT="inherit";
    private static final Map<String,String> FILTERS=new LinkedHashMap<>();
    static {
        String[] keys={"all","trash","pending","offline"};
        String[] labels={"全部媒体","回收站","待保存元数据","离线媒体"};
        for(int i=0;i<keys.length;i++)FILTERS.put(keys[i],labels[i]);
    }
    static LibraryQuery parse(String json){
        try{new org.json.JSONObject(json);}catch(Exception e){throw new IllegalArgumentException("来源查询无效");}
        LibraryQuery q=LibraryQuery.parse(json);
        if(!Arrays.asList("filter","folder","album","tag","tagGroup","duplicate").contains(q.mode)
                ||!FILTERS.containsKey(q.filter)&&!Arrays.asList("favorites","videos","images","untagged","rated","large").contains(q.filter)
                    &&!("filter".equals(q.mode)&&INHERIT.equals(q.filter)))
            throw new IllegalArgumentException("此查询范围暂不能用于智能相册");
        if(Arrays.asList("album","tag","tagGroup").contains(q.mode)&&q.id<=0)throw new IllegalArgumentException("来源分类无效");
        return q;
    }
    static SmartRule convert(LibraryQuery query){
        LibraryQuery q=LibraryQuery.parse(query.json());SmartRule result=new SmartRule();
        if("smart".equals(q.mode)){if(q.id>0)result.conditions.add(new SmartRule.Condition("albumRef","eq",""+q.id));else{SmartRule original=SmartRule.fromJson(q.rule);original.validate();if(original.parentOnly)throw new IllegalArgumentException("缺少原相册范围");result.groups.add(AlbumRules.group(original));}q.mode="filter";q.id=0;q.rule="";if("all".equals(q.filter))q.filter=INHERIT;}
        if(INHERIT.equals(q.filter)&&q.volume.isEmpty()&&q.text.trim().isEmpty()&&q.filename.isEmpty()&&(!result.conditions.isEmpty()||!result.groups.isEmpty())){
            result.validate();return result;
        }
        parse(q.json());result.conditions.add(new SmartRule.Condition("queryScope","eq",q.json()));result.validate();return result;
    }

    static SmartRule.Sql where(String value){
        LibraryQuery query=parse(value);
        return query.whereForSource(INHERIT.equals(query.filter));
    }

    static boolean includesSpecialMedia(String value){
        String filter=parse(value).filter;
        return "trash".equals(filter)||"offline".equals(filter);
    }

    private static String filterName(String filter){
        if(FILTERS.containsKey(filter))return FILTERS.get(filter);
        switch(filter){
            case "favorites":return "收藏";
            case "images":return "图片";
            case "videos":return "视频";
            case "untagged":return "无标签";
            case "rated":return "已有评分";
            case "large":return "至少 20 MB";
            default:return "沿用来源相册范围";
        }
    }
    static String describe(LibraryQuery q){
        List<String> parts=new ArrayList<>();
        switch(q.mode){
            case "folder":parts.add(SmartValues.folderLabel(q.folder)+(q.descendants?"（含子目录）":"（仅当前目录）"));break;
            case "album":parts.add("原普通相册");break;
            case "tag":parts.add("原标签");break;
            case "tagGroup":parts.add("原标签组");break;
            case "duplicate":parts.add("原重复文件组");break;
        }
        if(!"all".equals(q.filter)||parts.isEmpty())parts.add(filterName(q.filter));
        if(!q.volume.isEmpty())parts.add(volumeName(q.volume));
        if(!q.text.trim().isEmpty())parts.add("名称／路径／标签搜索："+q.text);
        if(!q.filename.isEmpty())parts.add("文件名包含："+q.filename);
        return String.join(" · ",parts);
    }

    private static String volumeName(String volume){return volume.isEmpty()?"所有存储":"primary".equalsIgnoreCase(volume)?"内部存储":"存储 "+volume;}

    static void choose(Activity a,AppDatabase db,String original,BooleanSupplier active,Consumer<String> selected,Consumer<Dialog> register){
        LibraryQuery query;
        try{query=original.isEmpty()?new LibraryQuery():parse(original);}
        catch(IllegalArgumentException invalid){Ui.toast(a,invalid.getMessage());return;}
        TaskUi.load(a,"读取图库范围",()->{
            Set<String> volumes=new LinkedHashSet<>(Arrays.asList("","primary"));
            try(Cursor c=db.getReadableDatabase().rawQuery("SELECT DISTINCT volume FROM media WHERE deleted IN(0,1) AND COALESCE(volume,'')<>'' ORDER BY volume",null)){
                while(c.moveToNext())volumes.add(c.getString(0));
            }
            volumes.add(query.volume);
            return new ArrayList<>(volumes);
        },volumes->{
            if(!active.getAsBoolean())return;
            List<String> keys=new ArrayList<>(FILTERS.keySet());
            List<String> labels=new ArrayList<>(FILTERS.values());
            LinearLayout body=TagUi.column(a);
            body.setPadding(Ui.dp(a,12),0,Ui.dp(a,12),0);
            body.addView(SettingsUi.section(a,"媒体范围"));
            Spinner filter=DisplayOptions.choices(a,labels.toArray(new String[0]));
            filter.setSelection(Math.max(0,keys.indexOf(query.filter)));
            body.addView(filter,new LinearLayout.LayoutParams(-1,Ui.dp(a,48)));
            body.addView(SettingsUi.section(a,"存储位置"));
            Spinner volume=DisplayOptions.choices(a,volumes.stream().map(SmartSource::volumeName).toArray(String[]::new));
            volume.setSelection(volumes.indexOf(query.volume));
            body.addView(volume,new LinearLayout.LayoutParams(-1,Ui.dp(a,48)));
            CheckBox keep=new CheckBox(a);
            keep.setText("保留原有分类和搜索");keep.setChecked(true);
            if(!"filter".equals(query.mode)||!query.text.trim().isEmpty()||!query.filename.isEmpty()){
                body.addView(keep);
                body.addView(SettingsUi.note(a,describe(query)));
            }
            RulePage page=new RulePage(a,"选择图库范围",body);
            register.accept(page);
            page.confirm.setOnClickListener(v->{
                if(!active.getAsBoolean()){page.cancel();return;}
                LibraryQuery scope=keep.isChecked()?LibraryQuery.parse(query.json()):new LibraryQuery();
                scope.filter=keys.get(filter.getSelectedItemPosition());
                scope.volume=volumes.get(volume.getSelectedItemPosition());
                selected.accept(scope.json());
                page.dismiss();
            });
            page.show();
        });
    }
}
