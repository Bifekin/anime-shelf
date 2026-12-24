package com.animeshelf.app;

import android.app.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;
import org.json.JSONArray;

/** Multiple tag references remain stable across renaming and archive remapping. */
final class SmartTagRules {
 static boolean operator(String op){return Arrays.asList("allTags","anyTags","noTags").contains(op);}
 static boolean matches(SmartRule.Condition c){return "tag".equals(c.field)&&operator(c.op);}
 static LinkedHashSet<Long> ids(String value){
  LinkedHashSet<Long> ids=new LinkedHashSet<>();try{JSONArray array=new JSONArray(value);if(array.length()<1||array.length()>200)throw new Exception();for(int n=0;n<array.length();n++){String item=String.valueOf(array.get(n));if(!item.matches("[1-9]\\d{0,18}"))throw new Exception();ids.add(Long.parseLong(item));}return ids;}catch(Exception e){throw new IllegalArgumentException("请选择 1–200 个有效标签");}
 }
 static String value(Collection<Long> ids){JSONArray array=new JSONArray();for(Long id:new LinkedHashSet<>(ids))array.put(id);String value=array.toString();ids(value);return value;}
 static SmartRule.Sql sql(SmartRule.Condition c){
  LinkedHashSet<Long> tagIds=ids(c.value);
  List<String> args=new ArrayList<>(tagIds.size());
  for(long id:tagIds)args.add(Long.toString(id));
  String marks=BulkMetadataEdit.marks(args.size());
  if("noTags".equals(c.op)){
   return new SmartRule.Sql("NOT EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id IN("+marks+"))",args);
  }
  if(c.anchorTag==TagQueryPlan.POINT_LOOKUP&&"anyTags".equals(c.op)){
   return new SmartRule.Sql("EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id IN("+marks+"))",args);
  }
  if("allTags".equals(c.op)||tagIds.size()==1){
   SmartRule.Sql planned=TagQueryPlan.all(tagIds,c.anchorTag,args);
   if(planned!=null)return planned;
  }
  if("allTags".equals(c.op)&&tagIds.size()>=2){
   return new SmartRule.Sql("m.id IN(SELECT mt.media_id FROM media_tags mt WHERE mt.tag_id IN("+marks+") GROUP BY mt.media_id HAVING COUNT(*)="+tagIds.size()+")",args);
  }
  return new SmartRule.Sql("m.id IN(SELECT mt.media_id FROM media_tags mt WHERE mt.tag_id IN("+marks+"))",args);
 }
 static String label(AppDatabase db,String value){
  if(value.isEmpty())return "";
  try{
   var selected=ids(value);
   Map<Long,String> names=new HashMap<>();
   String[] args=selected.stream().map(String::valueOf).toArray(String[]::new);
   try(var rows=db.getReadableDatabase().rawQuery("SELECT id,name FROM tags WHERE id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
    while(rows.moveToNext())names.put(rows.getLong(0),rows.getString(1));
   }
   StringJoiner labels=new StringJoiner("、");
   for(long id:selected)labels.add(names.getOrDefault(id,"已删除的标签（"+id+"）"));
   return labels.toString();
  }catch(IllegalArgumentException ignored){return "";}
 }
}
