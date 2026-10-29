package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import org.json.JSONArray;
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
        List<TagUi.Choice> rows=new ArrayList<>();rows.add(new TagUi.Choice(TagGroups.ALL,"全部标签","浏览整个标签库","tag"));rows.add(new TagUi.Choice(TagGroups.UNGROUPED,"未分组标签","尚未加入标签组","folder"));
        for(TagGroups.Group g:store(a).groups())rows.add(new TagUi.Choice(g.id,g.name,"标签组","folder"));
        new TagUi.Chooser(a,"按标签组查找","切换分组不会改变图片上的标签",rows,Collections.singleton(current),false,null,ids->selected.accept(ids.iterator().next()),null,null).show();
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
    public static void manage(Activity a,Runnable changed){
        List<TagGroups.Group> groups=store(a).groups();List<TagUi.Choice> rows=new ArrayList<>();Map<Long,TagGroups.Group> byId=new HashMap<>();for(TagGroups.Group g:groups){rows.add(new TagUi.Choice(g.id,g.name,g.count+" 个标签","folder"));byId.put(g.id,g);}
        new TagUi.Chooser(a,"标签组管理","选择标签组，整理成员、名称与模板",rows,Collections.emptySet(),false,null,ids->details(a,byId.get(ids.iterator().next()),changed),"新建标签组",ids->newGroup(a,id->{changed.run();manage(a,changed);})).show();
    }
    static void details(Activity a,TagGroups.Group group,Runnable changed){
        AppDatabase db=AppDatabase.get(a);TagGroups data=store(a);
        MenuUi.show(a,group.name,"标签组 · 整理与复用",new MenuUi.Entry[]{MenuUi.entry("编辑组内标签","tag","搜索并选择组内成员","成员"),MenuUi.entry("新建组内标签","edit","创建后加入当前组","成员"),MenuUi.entry("查看组内图片","grid","匹配任一组内标签","成员"),MenuUi.entry("重命名标签组","edit","保留所有分组关系","管理"),MenuUi.entry("存为标签模板","copy","便于批量套用组内标签","管理"),MenuUi.danger("删除标签组","trash","保留标签与图片标注","管理")},n->{
            if(n==0)members(a,group,changed);
            if(n==1)TagUi.input(a,"新建组内标签","标签名","",name->{long id=db.createTag(name);if(id>0){data.add(group.id,id);changed.run();}});
            if(n==2){LibraryQuery q=new LibraryQuery();q.mode="tagGroup";q.id=group.id;Intent intent=new Intent(a,GalleryActivity.class).putExtra("query",q.json()).putExtra("title",group.name+" · 任一组内标签");a.startActivity(intent);}
            if(n==3)TagUi.input(a,"重命名标签组","名称",group.name,name->{if(!data.rename(group.id,name))throw new IllegalArgumentException("名称重复或修改失败");changed.run();});
            if(n==4)TaskUi.run(a,"保存标签模板",p->{
                List<String> tags=new ArrayList<>();for(Models.Tag t:data.tags(group.id,"",0))tags.add(t.name);
                ContentValues v=new ContentValues();v.put("name",group.name);v.put("tags",new JSONArray(tags).toString());db.getWritableDatabase().insertWithOnConflict("templates",null,v,android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE);return "已保存标签模板";
            },null);
            if(n==5)TagUi.confirm(a,"删除标签组","仅删除分组关系，保留所有标签、图片和图片标注。",()->{data.delete(group.id);changed.run();});
        });
    }
    static final class MemberEdit {List<Models.Tag> tags;Set<Long> selected=new LinkedHashSet<>();}
    static void members(Activity a,TagGroups.Group group,Runnable changed){
        TaskUi.load(a,"读取组内标签",()->{
            MemberEdit edit=new MemberEdit();edit.tags=store(a).tags(TagGroups.ALL,"",0);
            try(Cursor q=AppDatabase.get(a).getReadableDatabase().rawQuery("SELECT tag_id FROM tag_group_items WHERE group_id=?",new String[]{""+group.id})){while(q.moveToNext())edit.selected.add(q.getLong(0));}return edit;
        },edit->{
            List<TagUi.Choice> rows=new ArrayList<>();for(Models.Tag t:edit.tags)rows.add(new TagUi.Choice(t.id,t.name,"","tag"));
            new TagUi.Chooser(a,group.name,"选择组内标签；搜索不会清除已选项目",rows,edit.selected,true,"保存",selected->{store(a).setMembers(group.id,selected);changed.run();},null,null).show();
        });
    }
}
