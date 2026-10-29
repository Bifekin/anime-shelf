package com.animeshelf.app;
import android.app.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.JSONArray;

/** Human-readable selections compile into the existing boolean tree. */
final class SmartChoices {
    static SmartRule.Group tagGroup(Collection<Long> tags,int match){
        if(tags.isEmpty())throw new IllegalArgumentException("请选择标签");SmartRule.Group group=new SmartRule.Group();group.match=(match==0||match==2)?"all":"any";group.not=match>=2;for(long id:new LinkedHashSet<>(tags))group.conditions.add(new SmartRule.Condition("tagId","eq",""+id));return group;
    }
    static void tags(Activity a,Consumer<SmartRule.Group> selected){TaskUi.load(a,"读取标签",()->new TagGroups(AppDatabase.get(a)).tags(TagGroups.ALL,"",0),tags->{
        List<TagUi.Choice> rows=new ArrayList<>();for(Models.Tag tag:tags)rows.add(new TagUi.Choice(tag.id,tag.name,"","tag"));
        new TagUi.Chooser(a,"选择多个标签","选择后设置全部／任意／排除关系",rows,Collections.emptySet(),true,"下一步",ids->{if(ids.isEmpty())throw new IllegalArgumentException("请选择标签");new AlertDialog.Builder(a).setTitle("标签组合方式").setItems(new String[]{"全部包括：每个标签都要有","至少包括一个","排除同时含有全部标签的图片","不含其中任何标签"},(dialog,n)->selected.accept(tagGroup(ids,n))).setNegativeButton("取消",null).show();},null,null).show();
    });}
    static void ratings(Activity a,String original,Consumer<String> selected){
        boolean[] checked=new boolean[6];try{JSONArray array=original.startsWith("[")?new JSONArray(original):new JSONArray().put(Integer.parseInt(original));for(int i=0;i<array.length();i++){int n=array.getInt(i);if(n>=0&&n<=5)checked[n]=true;}}catch(Exception ignored){}
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle("选择评分（可多选）").setMultiChoiceItems(new String[]{"未评分","1 星","2 星","3 星","4 星","5 星"},checked,(d,n,on)->checked[n]=on).setPositiveButton("应用",null).setNegativeButton("取消",null).create();dialog.show();dialog.getButton(-1).setOnClickListener(v->{JSONArray array=new JSONArray();for(int i=0;i<6;i++)if(checked[i])array.put(i);if(array.length()==0){Ui.toast(a,"至少选择一个评分");return;}selected.accept(array.toString());dialog.dismiss();});
    }
}
