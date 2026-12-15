package com.animeshelf.app;

import android.app.*;
import android.widget.*;
import java.util.*;

/** Global ignore settings retain each parent until Back or Cancel returns to it. */
final class AssistIgnoreManager {
    private final Activity activity;private final AssistStore store;private final Runnable changed;
    private final AssistDialogs.Navigator navigation=new AssistDialogs.Navigator();
    private AssistIgnoreManager(Activity activity,AssistStore store,Runnable changed){this.activity=activity;this.store=store;this.changed=changed;}
    static void open(Activity activity,AssistStore store,Runnable changed){new AssistIgnoreManager(activity,store,changed).show();}
    private void show(){
        TaskUi.load(activity,"读取忽略规则",store::ignores,saved->{
            if(!navigation.active())return;
            LinearLayout body=TagUi.column(activity);ListView list=new ListView(activity);body.addView(list);
            list.setAdapter(new ArrayAdapter<>(activity,android.R.layout.simple_list_item_1,new String[]{"已忽略（"+saved.size()+"）","添加图库标签","添加模型特征"}));
            AlertDialog root=new GalleryDialogBuilder(activity).setTitle("全局忽略标签管理").setView(body).setNegativeButton("关闭",null).create();
            list.setOnItemClickListener((p,v,pos,id)->{
                if(pos==0)AssistDialogs.search(activity,navigation,"全局忽略标签","选择要恢复推荐的全局忽略项。",saved,AssistStore.Ignore::title,rule->confirm(rule,false));
                else if(pos==1)TaskUi.load(activity,"读取图库标签",()->{
                    Set<Long> hidden=new HashSet<>();for(var rule:saved)hidden.add(rule.tag());
                    List<Models.Tag> tags=new ArrayList<>(TagDraft.load(store.library,List.of()).tags.values());tags.removeIf(tag->hidden.contains(tag.id)||AssistRank.reservedRating(tag.name));return tags;
                },tags->AssistDialogs.search(activity,navigation,"忽略图库标签","所选标签将不再主动推荐，已有图片标注保留。",tags,t->t.name,t->confirm(new AssistStore.Ignore(t.id,null,t.name),true)));
                else TaskUi.load(activity,"读取模型特征",()->{
                    Set<String> hidden=new HashSet<>();for(var rule:saved)hidden.add(rule.feature());
                    List<AssistRank.Feature> features=new ArrayList<>();for(var feature:AssistRank.load(activity,store.engine))if(AssistRank.linkable(feature)&&!hidden.contains(feature.key()))features.add(feature);
                    for(var feature:List.of(AssistRank.R15,AssistRank.R16,AssistRank.R18))if(!hidden.contains(feature.key()))features.add(feature);return features;
                },features->AssistDialogs.search(activity,navigation,"忽略模型特征","全局忽略只影响推荐，不删除识别缓存。",features,f->f.label+" · "+f.key(),f->confirm(new AssistStore.Ignore(0,f.key(),f.label),true)));
            });navigation.root(root);
        });
    }
    private void confirm(AssistStore.Ignore rule,boolean ignore){
        AlertDialog dialog=new GalleryDialogBuilder(activity).setTitle((ignore?"全局忽略":"恢复推荐")+"「"+rule.label()+"」？")
                .setMessage(ignore?"以后隐藏这项推荐，识别缓存和正式标签保留。":"符合条件的图片会再次出现在推荐里。")
                .setNegativeButton("取消",null).setPositiveButton("确定",(d,w)->TaskUi.load(activity,"保存忽略规则",()->{store.ignore(rule,ignore);return true;},done->{changed.run();show();})).create();
        navigation.push(dialog);
    }
}
