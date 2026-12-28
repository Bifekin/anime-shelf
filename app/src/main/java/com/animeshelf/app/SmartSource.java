package com.animeshelf.app;
import android.app.Activity;
import android.database.Cursor;
import android.widget.*;
import java.util.*;

/** Keeps live query scopes intact, rather than freezing their current image IDs. */
final class SmartSource {
    private static final String INHERIT="inherit";
    private static final Map<String,String> FILTERS=new LinkedHashMap<>();
    static {
        String[] keys={"all","trash","pending","offline","hidden"};
        String[] labels={"全部媒体","回收站","待保存元数据","离线媒体","隐藏媒体"};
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
        return "trash".equals(filter)||"offline".equals(filter)||"hidden".equals(filter);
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

    static final class Fields {
        final LinearLayout root;
        private final Activity activity;
        private final LibraryQuery original;
        private final List<String> filterKeys=new ArrayList<>(FILTERS.keySet());
        private List<String> volumes;
        private final RuleChoice filter,volume;
        private final CheckBox keep;

        Fields(Activity activity,AppDatabase db,String value){
            this.activity=activity;
            original=value.isEmpty()?new LibraryQuery():parse(value);
            root=TagUi.column(activity);
            if(!filterKeys.contains(original.filter))filterKeys.add(original.filter);
            filter=addChoice("媒体范围",filterKeys.stream().map(SmartSource::filterName).toArray(String[]::new));
            filter.setSelection(filterKeys.indexOf(original.filter));

            Set<String> initial=new LinkedHashSet<>(Arrays.asList("","primary",original.volume));
            volumes=new ArrayList<>(initial);
            volume=addChoice("存储位置",volumeLabels());
            volume.setSelection(volumes.indexOf(original.volume));

            keep=new CheckBox(activity);
            keep.setText("保留原有分类和搜索");
            ActionStyle.toggle(keep);
            keep.setChecked(true);
            if(!"filter".equals(original.mode)||!original.text.trim().isEmpty()||!original.filename.isEmpty()){
                root.addView(keep);
                root.addView(SettingsUi.note(activity,describe(original)));
            }
            TaskUi.worker.execute(()->{
                Set<String> found=new LinkedHashSet<>(initial);
                try(Cursor rows=db.getReadableDatabase().rawQuery(
                        "SELECT DISTINCT volume FROM media WHERE deleted IN(0,1) AND COALESCE(volume,'')<>'' ORDER BY volume",null)){
                    while(rows.moveToNext())found.add(rows.getString(0));
                }catch(RuntimeException error){
                    android.util.Log.w("SmartSource","Unable to read storage volumes",error);
                    return;
                }
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()||!root.isAttachedToWindow())return;
                    String selected=volumes.get(volume.getSelectedItemPosition());
                    volumes=new ArrayList<>(found);
                    volume.replace(volumeLabels(), volumes.indexOf(selected));
                });
            });
        }

        private RuleChoice addChoice(String title,String[] labels){
            var heading=SettingsUi.section(activity,title);
            heading.setPaddingRelative(0,heading.getPaddingTop(),0,heading.getPaddingBottom());
            root.addView(heading);
            RuleChoice choice=new RuleChoice(new SearchStyle(activity),labels);
            root.addView(choice,new LinearLayout.LayoutParams(-1,-2));
            return choice;
        }

        private String[] volumeLabels(){return volumes.stream().map(SmartSource::volumeName).toArray(String[]::new);}

        String json(){
            LibraryQuery scope=keep.isChecked()?LibraryQuery.parse(original.json()):new LibraryQuery();
            scope.filter=filterKeys.get(filter.getSelectedItemPosition());
            scope.volume=volumes.get(volume.getSelectedItemPosition());
            return scope.json();
        }
    }
}
