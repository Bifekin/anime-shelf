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
        List<TagGroups.Group> groups=store(a).groups();String[] names=new String[groups.size()+2];names[0]="全部标签";names[1]="未分组标签";
        for(int i=0;i<groups.size();i++)names[i+2]=groups.get(i).label();
        new AlertDialog.Builder(a).setTitle("按标签组查找").setItems(names,(d,n)->selected.accept(n==0?TagGroups.ALL:n==1?TagGroups.UNGROUPED:groups.get(n-2).id)).setNegativeButton("取消",null).show();
    }
    public static void newGroup(Activity a,Consumer<Long> created){
        Ui.input(a,"新建标签组","例如：角色、作品、画师","",name->{
            try{created.accept(store(a).create(name));}catch(Exception e){Ui.toast(a,SidecarManager.message(e));}
        });
    }
    public static void tagMenu(Activity a,Models.Tag tag,Runnable changed){
        AppDatabase db=AppDatabase.get(a);
        new AlertDialog.Builder(a).setTitle("# "+tag.name).setItems(new String[]{"重命名","所属标签组","添加搜索别名","合并到其他标签","删除标签"},(d,n)->{
            if(n==0)Ui.input(a,"重命名标签","新名称",tag.name,name->{if(name.trim().isEmpty())return;if(db.renameTag(tag.id,name))changed.run();else Ui.toast(a,"名称重复或修改失败");});
            if(n==1)membership(a,tag.id,changed);
            if(n==2)Ui.input(a,"添加别名","例如中文名、英文名或旧名称","",alias->{try{new LibraryOps(a).alias(tag.id,alias);changed.run();}catch(Exception e){Ui.toast(a,e.getMessage());}});
            if(n==3)TagPicker.choose(a,target->Ui.confirm(a,"合并标签",tag.name+" → "+target+"\n会更新图片标签并保留旧名称为别名。",()->TaskUi.run(a,"合并标签",p->{new LibraryOps(a).mergeTag(tag.id,new LibraryOps(a).resolveTag(target));MetadataQueue.changed(a);return "合并完成";},changed)));
            if(n==4)Ui.confirm(a,"删除标签","会从所有图片和标签组中移除此标签，不删除图片。",()->{db.deleteTag(tag.id);MetadataQueue.changed(a);changed.run();});
        }).show();
    }
    public static void membership(Activity a,long tag,Runnable changed){
        TagGroups data=store(a);List<TagGroups.Group> groups=data.groups();Set<Long> selected=data.forTag(tag);String[] names=new String[groups.size()];boolean[] checked=new boolean[names.length];
        for(int i=0;i<names.length;i++){names[i]=groups.get(i).name;checked[i]=selected.contains(groups.get(i).id);}
        new AlertDialog.Builder(a).setTitle("所属标签组 · 可多选").setMultiChoiceItems(names,checked,(d,n,on)->{if(on)selected.add(groups.get(n).id);else selected.remove(groups.get(n).id);})
            .setPositiveButton("保存",(d,n)->{data.setForTag(tag,selected);changed.run();})
            .setNeutralButton("新建标签组",(d,n)->newGroup(a,id->{selected.add(id);data.setForTag(tag,selected);changed.run();}))
            .setNegativeButton("取消",null).show();
    }
    public static void batchMembership(Activity a,Collection<Long> tags,boolean add,Runnable changed){
        List<Long> ids=new ArrayList<>(tags);if(ids.isEmpty()){Ui.toast(a,"请先选择标签");return;}
        List<TagGroups.Group> groups=store(a).groups();if(groups.isEmpty()){if(add)newGroup(a,id->applyMembership(a,ids,Collections.singleton(id),true,changed));else Ui.toast(a,"还没有标签组");return;}
        Set<Long> selected=new LinkedHashSet<>();String[] names=new String[groups.size()];for(int i=0;i<names.length;i++)names[i]=groups.get(i).label();
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle((add?"加入标签组":"移出标签组")+" · "+ids.size()+" 个标签")
            .setMultiChoiceItems(names,null,(d,n,on)->{if(on)selected.add(groups.get(n).id);else selected.remove(groups.get(n).id);})
            .setPositiveButton("应用",null).setNegativeButton("取消",null)
            .setNeutralButton(add?"新建标签组":null,add?(d,n)->newGroup(a,id->applyMembership(a,ids,Collections.singleton(id),true,changed)):null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{if(selected.isEmpty()){Ui.toast(a,"请选择标签组");return;}dialog.dismiss();applyMembership(a,ids,selected,add,changed);}));dialog.show();
    }
    static void applyMembership(Activity a,List<Long> tags,Collection<Long> groups,boolean add,Runnable changed){
        TaskUi.run(a,add?"加入标签组":"移出标签组",p->{int count=store(a).changeMemberships(tags,groups,add);return "已"+(add?"添加":"移除")+count+" 条分组关系，其他分组保持不变。";},changed);
    }
    public static void deleteTags(Activity a,Collection<Long> tags,Runnable changed){
        List<Long> ids=new ArrayList<>(tags);if(ids.isEmpty()){Ui.toast(a,"请先选择标签");return;}
        Ui.confirm(a,"删除 "+ids.size()+" 个标签","会从所有图片和标签组中移除这些标签，图片保留。",()->TaskUi.run(a,"删除标签",p->{int count=store(a).deleteTags(ids);MetadataQueue.changed(a);return "已删除 "+count+" 个标签";},changed));
    }
    public static void manage(Activity a,Runnable changed){
        List<TagGroups.Group> groups=store(a).groups();String[] names=new String[groups.size()];for(int i=0;i<names.length;i++)names[i]=groups.get(i).label();
        new AlertDialog.Builder(a).setTitle("标签组管理").setItems(names,(d,n)->details(a,groups.get(n),changed))
            .setPositiveButton("新建标签组",(d,n)->newGroup(a,id->{changed.run();manage(a,changed);})).setNegativeButton("关闭",null).show();
    }
    static void details(Activity a,TagGroups.Group group,Runnable changed){
        AppDatabase db=AppDatabase.get(a);TagGroups data=store(a);
        new AlertDialog.Builder(a).setTitle(group.name).setItems(new String[]{"编辑组内标签","新建组内标签","查看组内图片","重命名标签组","存为标签模板","删除标签组"},(d,n)->{
            if(n==0)members(a,group,changed);
            if(n==1)Ui.input(a,"新建组内标签","标签名","",name->{long id=db.createTag(name);if(id>0){data.add(group.id,id);changed.run();}});
            if(n==2){LibraryQuery q=new LibraryQuery();q.mode="tagGroup";q.id=group.id;Intent intent=new Intent(a,GalleryActivity.class).putExtra("query",q.json()).putExtra("title",group.name+" · 任一组内标签");a.startActivity(intent);}
            if(n==3)Ui.input(a,"重命名标签组","名称",group.name,name->{if(data.rename(group.id,name))changed.run();else Ui.toast(a,"名称为空、重复或修改失败");});
            if(n==4)TaskUi.run(a,"保存标签模板",p->{
                List<String> tags=new ArrayList<>();for(Models.Tag t:data.tags(group.id,"",0))tags.add(t.name);
                ContentValues v=new ContentValues();v.put("name",group.name);v.put("tags",new JSONArray(tags).toString());db.getWritableDatabase().insertWithOnConflict("templates",null,v,android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE);return "已保存标签模板";
            },null);
            if(n==5)Ui.confirm(a,"删除标签组","仅删除分组关系，保留所有标签、图片和图片标注。",()->{data.delete(group.id);changed.run();});
        }).setNegativeButton("关闭",null).show();
    }
    static final class MemberEdit {List<Models.Tag> tags;Set<Long> selected=new LinkedHashSet<>();}
    static void members(Activity a,TagGroups.Group group,Runnable changed){
        TaskUi.load(a,"读取组内标签",()->{
            MemberEdit edit=new MemberEdit();edit.tags=store(a).tags(TagGroups.ALL,"",0);
            try(Cursor q=AppDatabase.get(a).getReadableDatabase().rawQuery("SELECT tag_id FROM tag_group_items WHERE group_id=?",new String[]{""+group.id})){while(q.moveToNext())edit.selected.add(q.getLong(0));}return edit;
        },edit->{
            String[] names=new String[edit.tags.size()];boolean[] checked=new boolean[names.length];
            for(int i=0;i<names.length;i++){names[i]=edit.tags.get(i).name;checked[i]=edit.selected.contains(edit.tags.get(i).id);}
            new AlertDialog.Builder(a).setTitle(group.name+" · 选择组内标签").setMultiChoiceItems(names,checked,(d,n,on)->{long id=edit.tags.get(n).id;if(on)edit.selected.add(id);else edit.selected.remove(id);})
                .setPositiveButton("保存",(d,n)->{store(a).setMembers(group.id,edit.selected);changed.run();}).setNegativeButton("取消",null).show();
        });
    }
}
