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
  if("allTags".equals(c.op)&&tagIds.size()>=2){
   return new SmartRule.Sql("m.id IN(SELECT mt.media_id FROM media_tags mt WHERE mt.tag_id IN("+marks+") GROUP BY mt.media_id HAVING COUNT(*)="+tagIds.size()+")",args);
  }
  return new SmartRule.Sql("m.id IN(SELECT mt.media_id FROM media_tags mt WHERE mt.tag_id IN("+marks+"))",args);
 }
 static String label(AppDatabase db,String value){List<String> labels=new ArrayList<>();try{for(long id:ids(value)){Models.Tag tag=db.getTag(id);labels.add(tag==null?"已删除的标签（"+id+"）":tag.name);}}catch(Exception ignored){}return String.join("、",labels);}
 static void choose(Activity a,AppDatabase db,String original,BooleanSupplier active,Consumer<String> selected,Consumer<Dialog> register){
  TaskUi.loadRead(a,"读取标签",()->TagCatalogCache.snapshot(db).allTags,tags->{if(!active.getAsBoolean())return;LinkedHashMap<Long,String> names=new LinkedHashMap<>();for(Models.Tag tag:tags)names.put(tag.id,tag.name);Set<Long> checked=new LinkedHashSet<>();try{checked.addAll(ids(original));}catch(Exception ignored){}for(long id:checked)names.putIfAbsent(id,"已删除的标签（"+id+"）");List<Long> keys=new ArrayList<>(names.keySet());ListView list=new ListView(a);list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);list.setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_list_item_multiple_choice,new ArrayList<>(names.values())));for(int n=0;n<keys.size();n++)list.setItemChecked(n,checked.contains(keys.get(n)));RulePage page=new RulePage(a,"选择标签",list);register.accept(page);page.confirm.setOnClickListener(v->{if(!active.getAsBoolean()){page.dismiss();return;}try{List<Long> chosen=new ArrayList<>();for(int n=0;n<keys.size();n++)if(list.isItemChecked(n))chosen.add(keys.get(n));selected.accept(value(chosen));page.dismiss();}catch(Exception e){Ui.toast(a,e.getMessage());}});page.show();});
 }
}
