package com.animeshelf.app;
import android.app.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.JSONArray;

/** Human-readable selections compile into the existing boolean tree. */
final class SmartChoices {
    static SmartRule.Group tagGroup(Collection<Long> tags,int match){
        if(tags.isEmpty())throw new IllegalArgumentException("请选择标签");SmartRule.Group group=new SmartRule.Group();group.match=(match==0||match==2)?"all":"any";group.not=match>=2;for(long id:new LinkedHashSet<>(tags))group.conditions.add(new SmartRule.Condition("tagId","eq",""+id));return group;
    }
    static void ratings(Activity a,String original,Consumer<String> selected){
        ratings(a,original,()->true,selected,dialog->{});
    }
    static void ratings(Activity a,String original,java.util.function.BooleanSupplier active,Consumer<String> selected,Consumer<Dialog> register){
        boolean[] checked=new boolean[6];try{JSONArray array=original.startsWith("[")?new JSONArray(original):new JSONArray().put(Integer.parseInt(original));for(int i=0;i<array.length();i++){int n=array.getInt(i);if(n>=0&&n<=5)checked[n]=true;}}catch(Exception ignored){}
        ListView list=new ListView(a);list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);list.setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_list_item_multiple_choice,new String[]{"没有评级","1 星","2 星","3 星","4 星","5 星"}));for(int n=0;n<6;n++)list.setItemChecked(n,checked[n]);list.setOnItemClickListener((p,v,n,id)->checked[n]=list.isItemChecked(n));
        RulePage dialog=new RulePage(a,"选择评级",list);register.accept(dialog);dialog.show();dialog.confirm.setOnClickListener(v->{if(!active.getAsBoolean()){dialog.dismiss();return;}JSONArray array=new JSONArray();for(int i=0;i<6;i++)if(checked[i])array.put(i);if(array.length()==0){Ui.toast(a,"至少选择一个评级");return;}selected.accept(array.toString());dialog.dismiss();});
    }
}
