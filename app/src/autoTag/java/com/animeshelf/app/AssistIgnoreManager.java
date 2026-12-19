package com.animeshelf.app;

import android.view.View;
import android.widget.*;
import java.util.*;

/** The record picker has its own scope and search, independent of the recommendation list. */
final class AssistIgnoreManager {
    private static final int LOCAL=0, GLOBAL=1, REJECTED=2;
    private record Entry(String label,Runnable preview,AssistRank.Row row,String feature){}

    private final AssistActivity activity;
    private final AssistStore store;
    private final AssistStateHolder state;
    private final AssistReviewController review;
    private final AssistDialogs.Navigator navigation=new AssistDialogs.Navigator();
    private final List<List<Entry>> groups=List.of(new ArrayList<>(),new ArrayList<>(),new ArrayList<>());
    private final AssistRank.Result source;
    private int section;

    private AssistIgnoreManager(AssistActivity activity,AssistStateHolder state,AssistReviewController review){
        this.activity=activity;
        this.state=state;
        this.review=review;
        store=activity.currentStore();
        source=activity.currentResult();
    }

    static void open(AssistActivity activity,AssistStateHolder state,AssistReviewController review){
        new AssistIgnoreManager(activity,state,review).show();
    }

    private void show(){
        for(var row:state.ignored.values()){
            groups.get(LOCAL).add(new Entry(row.title,()->review.restoreLocalIgnore(row),row,null));
        }
        for(var rule:state.globalIgnores){
            groups.get(GLOBAL).add(new Entry(rule.title(),()->review.restoreGlobalIgnore(rule),null,rule.feature()));
        }
        for(var rule:state.rejected){
            groups.get(REJECTED).add(new Entry(rule.title()+" · 不符合 "+rule.images().size()+" 张",
                    ()->review.restoreRejected(rule),null,rule.feature()));
        }
        if(groups.get(LOCAL).isEmpty())section=groups.get(GLOBAL).isEmpty()&&!groups.get(REJECTED).isEmpty()?REJECTED:GLOBAL;
        var terms=new AssistBatchPresenter.SearchTerms(activity,source,state.translateModelTags?state.translations:null);
        AssistDialogs.search(activity,navigation,"忽略与不符合",null,()->groups.get(section),Entry::label,entry->{
            if(!current())return;
            navigation.close();
            entry.preview().run();
        },this::header,(entry,text)->{
            String term=text.replace('_',' ');
            if(entry.row()!=null)return terms.matches(entry.row(),term);
            return entry.feature()!=null&&entry.feature().toLowerCase(Locale.ROOT).replace('_',' ').contains(term);
        });
    }

    private boolean current(){
        if(!navigation.active()||!activity.requireRecommendations())return false;
        if(source==activity.currentResult()&&store==activity.currentStore())return true;
        navigation.close();
        Ui.toast(activity,"推荐已更新，请重新查看记录");
        return false;
    }

    private View header(Runnable filter){
        LinearLayout column=TagUi.column(activity);
        column.setPadding(0,Ui.dp(activity,6),0,0);
        SearchWrap tabs=new SearchWrap(activity);
        column.addView(tabs);
        SearchWrap add=new SearchWrap(activity);
        add.setPadding(0,Ui.dp(activity,6),0,0);
        add.addView(command("添加图库标签",this::addTag));
        add.addView(command("添加模型特征",this::addFeature));
        column.addView(add);
        String[] labels={"本次忽略","全局忽略","不符合"};
        Runnable update=()->{
            add.setVisibility(section==GLOBAL?View.VISIBLE:View.GONE);
            for(int i=0;i<tabs.getChildCount();i++){
                TextView button=(TextView)tabs.getChildAt(i);
                ActionStyle.similarFilter(button,section==i);
                button.setContentDescription(labels[i]+"，"+groups.get(i).size()+" 项");
            }
        };
        for(int i=0;i<labels.length;i++){
            int index=i;
            tabs.addView(command(labels[i],()->{
                if(section==index)return;
                section=index;
                update.run();
                filter.run();
            }));
        }
        update.run();
        return column;
    }

    private TextView command(String text,Runnable run){
        TextView button=new TextView(activity);
        button.setText(text);
        ActionStyle.choice(button,false);
        button.setOnClickListener(v->run.run());
        return button;
    }

    private void addTag(){
        if(!current())return;
        var rules=state.globalIgnores;
        TaskUi.load(activity,"读取图库标签",()->{
            Set<Long> hidden=new HashSet<>();
            for(var rule:rules)hidden.add(rule.tag());
            List<Models.Tag> tags=new ArrayList<>(TagDraft.load(store.library,List.of()).tags.values());
            tags.removeIf(tag->hidden.contains(tag.id)||AssistRank.reservedRating(tag.name));
            return tags;
        },tags->AssistDialogs.search(activity,navigation,"忽略图库标签","所选标签将不再主动推荐，已有图片标注保留。",
                tags,t->t.name,t->confirm(new AssistStore.Ignore(t.id,null,t.name))));
    }

    private void addFeature(){
        if(!current())return;
        var rules=state.globalIgnores;
        TaskUi.load(activity,"读取模型特征",()->{
            Set<String> hidden=new HashSet<>();
            for(var rule:rules)hidden.add(rule.feature());
            List<AssistRank.Feature> features=new ArrayList<>();
            for(var feature:AssistRank.load(activity,store.engine))
                if(AssistRank.linkable(feature)&&!hidden.contains(feature.key()))features.add(feature);
            for(var feature:List.of(AssistRank.R15,AssistRank.R16,AssistRank.R18))
                if(!hidden.contains(feature.key()))features.add(feature);
            return features;
        },features->AssistDialogs.search(activity,navigation,"忽略模型特征","全局忽略只影响推荐，不删除识别缓存。",
                features,f->f.label+" · "+f.key(),f->confirm(new AssistStore.Ignore(0,f.key(),f.label))));
    }

    private void confirm(AssistStore.Ignore rule){
        navigation.push(new GalleryDialogBuilder(activity).setTitle("全局忽略「"+rule.label()+"」？")
                .setMessage("以后隐藏这项推荐，识别缓存和正式标签保留。")
                .setNegativeButton("取消",null).setPositiveButton("确定",(d,w)->{
                    if(!current())return;
                    navigation.close();
                    activity.work(()->{store.ignore(rule,true);return true;},done->{
                        activity.refresh();
                        Ui.toast(activity,"已全局忽略「"+rule.label()+"」");
                    });
                }).create());
    }
}
