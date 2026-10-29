package com.animeshelf.app;
import java.util.*;

/** Keeps live query scopes intact, rather than freezing their current image IDs. */
final class SmartSource {
    static LibraryQuery parse(String json){
        try{new org.json.JSONObject(json);}catch(Exception e){throw new IllegalArgumentException("来源查询无效");}
        LibraryQuery q=LibraryQuery.parse(json);
        if(!Arrays.asList("filter","folder","album","tag","tagGroup","duplicate").contains(q.mode)||!Arrays.asList("all","favorites","videos","images","untagged","rated","pending","offline","large").contains(q.filter))throw new IllegalArgumentException("此查询范围暂不能转为智能相册");
        if(Arrays.asList("album","tag","tagGroup").contains(q.mode)&&q.id<=0)throw new IllegalArgumentException("来源分类无效");
        return q;
    }
    static SmartRule convert(LibraryQuery query){
        LibraryQuery q=LibraryQuery.parse(query.json());SmartRule result=new SmartRule();
        if("smart".equals(q.mode)){if(q.id>0)result.conditions.add(new SmartRule.Condition("albumRef","eq",""+q.id));else{SmartRule original=SmartRule.fromJson(q.rule);original.validate();if(original.parentOnly)throw new IllegalArgumentException("缺少原相册范围");result.groups.add(AlbumRules.group(original));}q.mode="filter";q.id=0;q.rule="";}
        parse(q.json());result.conditions.add(new SmartRule.Condition("queryScope","eq",q.json()));result.validate();return result;
    }
    static boolean supported(LibraryQuery q){try{convert(q);return true;}catch(Exception e){return false;}}
    static String describe(LibraryQuery q){
        List<String> parts=new ArrayList<>();parts.add("folder".equals(q.mode)?"目录："+q.folder+(q.descendants?"（含子目录）":"（仅当前目录）"):"album".equals(q.mode)?"当前普通相册":"tag".equals(q.mode)?"当前标签":"tagGroup".equals(q.mode)?"当前标签组":"duplicate".equals(q.mode)?"当前重复文件组":"图库");
        Map<String,String> labels=new HashMap<>();String[] keys={"favorites","videos","images","untagged","rated","pending","offline","large"},names={"收藏","视频","在线图片","无标签","已有评分","待保存元数据","离线","至少 20 MB"};for(int i=0;i<keys.length;i++)labels.put(keys[i],names[i]);if(labels.containsKey(q.filter))parts.add(labels.get(q.filter));if(!q.volume.isEmpty())parts.add("存储："+q.volume);if(!q.text.trim().isEmpty())parts.add("名称／路径／标签搜索："+q.text);if(!q.filename.isEmpty())parts.add("文件名包含："+q.filename);return String.join(" · ",parts);
    }
}
