package com.animeshelf.app;
import android.app.*;
import java.util.*;
import java.util.function.Consumer;

public final class TagGroupUi {
    static TagGroups store(Activity a){return new TagGroups(AppDatabase.get(a));}
    public static String label(Activity a,long id){
        if(id==TagGroups.ALL)return "全部标签";if(id==TagGroups.UNGROUPED)return "未分组标签";
        for(TagGroups.Group g:store(a).groups())if(g.id==id)return g.name;return "全部标签";
    }
    public static void chooseFilter(Activity a,Consumer<Long> selected){
        chooseFilter(a,TagGroups.ALL,selected);
    }
    public static void chooseFilter(Activity a,long current,Consumer<Long> selected){
        chooseFilter(a,a.findViewById(R.id.title)==null?a.getWindow().getDecorView():a.findViewById(R.id.title),current,selected);
    }
    public static android.widget.PopupMenu chooseFilter(Activity a,android.view.View anchor,long current,Consumer<Long> selected){
        List<Long> ids=new ArrayList<>();List<String> names=new ArrayList<>();ids.add(TagGroups.ALL);names.add("全部标签");ids.add(TagGroups.UNGROUPED);names.add("未分组标签");for(TagGroups.Group g:store(a).groups()){ids.add(g.id);names.add(g.name);}
        android.widget.PopupMenu menu=new android.widget.PopupMenu(a,anchor);for(int i=0;i<ids.size();i++)menu.getMenu().add(0,i,i,names.get(i)).setCheckable(true).setChecked(ids.get(i)==current);
        menu.setOnMenuItemClickListener(item->{selected.accept(ids.get(item.getItemId()));return true;});menu.show();return menu;
    }
    /** Annotation shortcuts contain only real groups and do not reserve space for check marks. */
    static android.widget.PopupMenu chooseAnnotationGroup(Activity a,android.view.View anchor,Consumer<TagGroups.Group> selected){
        List<TagGroups.Group> groups=store(a).groups();if(groups.isEmpty())return null;
        android.widget.PopupMenu menu=new android.widget.PopupMenu(a,anchor);
        for(int i=0;i<groups.size();i++)menu.getMenu().add(0,i,i,groups.get(i).name);
        menu.setOnMenuItemClickListener(item->{selected.accept(groups.get(item.getItemId()));return true;});menu.show();return menu;
    }
    public static void newGroup(Activity a,Consumer<Long> created){
        TagUi.input(a,"新建标签组","例如：角色、作品、画师","",name->created.accept(store(a).create(name)));
    }
    public static void tagMenu(Activity a,Models.Tag tag,Runnable changed){
        AppDatabase db=AppDatabase.get(a);
        MenuUi.show(a,tag.name,"标签资料与整理",new MenuUi.Entry[]{MenuUi.entry("重命名","edit","图片中的标签名称会一起更新","资料"),MenuUi.entry("所属标签组","folder","一个标签可以属于多个组","资料"),MenuUi.entry("添加搜索别名","tag","用其他名称查找同一个标签","资料"),MenuUi.entry("合并到其他标签","copy","保留原名称作为搜索别名","整理"),MenuUi.danger("删除标签","trash","移除标签及其关联，保留图片","整理")},n->{
            if(n==0)TagUi.input(a,"重命名标签","新名称",tag.name,name->{if(!db.renameTag(tag.id,name))throw new IllegalArgumentException("名称重复或修改失败");changed.run();});
            if(n==1)membership(a,tag.id,changed);
            if(n==2)TagUi.input(a,"添加别名","例如中文名、英文名或旧名称","",alias->{new LibraryOps(a).alias(tag.id,alias);changed.run();});
            if(n==3)TagPicker.choose(a,target->TagUi.confirm(a,"合并标签",tag.name+" → "+target+"\n会更新图片标签并保留旧名称为别名。",()->TaskUi.run(a,"合并标签",p->{new LibraryOps(a).mergeTag(tag.id,new LibraryOps(a).resolveTag(target));MetadataQueue.changed(a);return "合并完成";},changed)));
            if(n==4)TagUi.confirm(a,"删除标签","会从所有图片和标签组中移除此标签，不删除图片。",()->{db.deleteTag(tag.id);MetadataQueue.changed(a);changed.run();});
        });
    }
    public static void membership(Activity a,long tag,Runnable changed){
        TagGroups data=store(a);List<TagUi.Choice> rows=new ArrayList<>();for(TagGroups.Group g:data.groups())rows.add(new TagUi.Choice(g.id,g.name,"标签组","folder"));
        new TagUi.Chooser(a,"所属标签组","可多选；搜索不会清除已选项目",rows,data.forTag(tag),true,"保存",ids->{data.setForTag(tag,ids);changed.run();},"新建标签组",ids->newGroup(a,id->{ids.add(id);data.setForTag(tag,ids);changed.run();})).show();
    }
    public static void batchMembership(Activity a,Collection<Long> tags,boolean add,Runnable changed){
        List<Long> ids=new ArrayList<>(tags);if(ids.isEmpty()){Ui.toast(a,"请先选择标签");return;}
        List<TagGroups.Group> groups=store(a).groups();if(groups.isEmpty()){if(add)newGroup(a,id->applyMembership(a,ids,Collections.singleton(id),true,changed));else Ui.toast(a,"还没有标签组");return;}
        List<TagUi.Choice> rows=new ArrayList<>();for(TagGroups.Group g:groups)rows.add(new TagUi.Choice(g.id,g.name,"标签组","folder"));
        new TagUi.Chooser(a,add?"加入标签组":"移出标签组","处理所选标签，其他组关系保持不变",rows,Collections.emptySet(),true,"应用",selected->{if(selected.isEmpty())throw new IllegalArgumentException("请选择标签组");applyMembership(a,ids,selected,add,changed);},add?"新建标签组":null,selected->newGroup(a,id->applyMembership(a,ids,Collections.singleton(id),true,changed))).show();
    }
    static void applyMembership(Activity a,List<Long> tags,Collection<Long> groups,boolean add,Runnable changed){
        TaskUi.run(a,add?"加入标签组":"移出标签组",p->{int count=store(a).changeMemberships(tags,groups,add);return "已"+(add?"添加":"移除")+count+" 条分组关系，其他分组保持不变。";},changed);
    }
    public static void deleteTags(Activity a,Collection<Long> tags,Runnable changed){
        List<Long> ids=new ArrayList<>(tags);if(ids.isEmpty()){Ui.toast(a,"请先选择标签");return;}
        TagUi.confirm(a,"删除 "+ids.size()+" 个标签","会从所有图片和标签组中移除这些标签，图片保留。",()->TaskUi.run(a,"删除标签",p->{int count=store(a).deleteTags(ids);MetadataQueue.changed(a);return "已删除 "+count+" 个标签";},changed));
    }
    public static void manage(Activity a,Runnable changed){TagManagementActivity.open(a,true);}
}
