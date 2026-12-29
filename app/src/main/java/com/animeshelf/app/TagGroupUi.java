package com.animeshelf.app;
import android.app.*;
import java.util.*;
import java.util.function.Consumer;

public final class TagGroupUi {
    static TagGroups store(Activity a){return new TagGroups(AppDatabase.get(a));}
    public static String label(Activity a,long id){
        if(id==TagGroups.ALL)return "全部标签";if(id==TagGroups.UNGROUPED)return "未分组标签";
        String name=store(a).name(id);return name==null?"全部标签":name;
    }
    public static void chooseFilter(Activity a,Consumer<Long> selected){
        chooseFilter(a,TagGroups.ALL,selected);
    }
    public static void chooseFilter(Activity a,long current,Consumer<Long> selected){
        chooseFilter(a,a.findViewById(R.id.title)==null?a.getWindow().getDecorView():a.findViewById(R.id.title),current,selected);
    }
    public static android.widget.PopupWindow chooseFilter(Activity a,android.view.View anchor,long current,Consumer<Long> selected){
        return chooseFilter(a,anchor,current,store(a).filterGroups(),selected);
    }
    static android.widget.PopupWindow chooseFilter(Activity a,android.view.View anchor,long current,List<TagGroups.Group> groups,Consumer<Long> selected){
        List<Long> ids=new ArrayList<>();List<String> names=new ArrayList<>();ids.add(TagGroups.ALL);names.add("全部标签");ids.add(TagGroups.UNGROUPED);names.add("未分组标签");for(TagGroups.Group g:groups){ids.add(g.id);names.add(g.name);}
        return ToolbarChoices.choose(a,anchor,names.toArray(new String[0]),ids.indexOf(current),index->selected.accept(ids.get(index)));
    }
    /** Annotation shortcuts contain only real groups and do not reserve space for check marks. */
    static android.widget.PopupMenu chooseAnnotationGroup(Activity a,android.view.View anchor,List<TagGroups.Group> groups,Consumer<TagGroups.Group> selected){
        if(groups.isEmpty())return null;
        android.widget.PopupMenu menu=new android.widget.PopupMenu(a,anchor);
        for(int i=0;i<groups.size();i++)menu.getMenu().add(0,i,i,groups.get(i).name);
        menu.setOnMenuItemClickListener(item->{selected.accept(groups.get(item.getItemId()));return true;});menu.show();return menu;
    }
    public static void newGroup(Activity a,Consumer<Long> created){
        TagUi.input(a,"新建标签组","例如：角色、作品、画师","",name->created.accept(store(a).saveDefinition(0,name,List.of(),0,0)));
    }
    public static void tagMenu(Activity a,android.view.View anchor,Models.Tag tag,Runnable changed){
        AppDatabase db=AppDatabase.get(a);
        android.widget.PopupMenu menu=new android.widget.PopupMenu(a,anchor);
        String[] labels={"重命名","所属标签组","删除标签"};
        for(int i=0;i<labels.length;i++)menu.getMenu().add(0,i,i,labels[i]);
        menu.setOnMenuItemClickListener(item->{
            int n=item.getItemId();
            if(n==0)TagUi.input(a,"重命名标签","新名称",tag.name,name->{if(!db.renameTag(tag.id,name))throw new IllegalArgumentException("名称重复或修改失败");changed.run();});
            if(n==1)membership(a,tag.id,changed);
            if(n==2)Ui.confirmDanger(a,"删除标签","会从所有图片和标签组中移除此标签，图片保留。",()->TaskUi.notice(a,"删除标签",p->{db.deleteTag(tag.id);MetadataQueue.changed(a);return "已删除标签";},changed));
            return true;
        });
        menu.show();
    }
    public static void membership(Activity a,long tag,Runnable changed){
        TagGroups data=store(a);
        Set<Long> before=data.forTag(tag);
        showGroups(a,"所属标签组","可多选；搜索不会清除已选项目",data.filterGroups(),before,
                "保存",true,ids->{data.setForTag(tag,ids,before);changed.run();});
    }
    public static void batchMembership(Activity a,Collection<Long> tags,boolean add,Runnable changed){
        List<Long> ids=new ArrayList<>(tags);if(ids.isEmpty()){Ui.toast(a,"请先选择标签");return;}
        TaskUi.loadRead(a,"读取标签组",()->store(a).filterGroups(),groups->{
            if(groups.isEmpty()&&!add){Ui.toast(a,"还没有标签组");return;}
            showGroups(a,add?"加入标签组":"移出标签组","处理所选标签，其他组关系保持不变",groups,
                    Collections.emptySet(),"应用",add,selected->{
                        if(selected.isEmpty())throw new IllegalArgumentException("请选择标签组");
                        applyMembership(a,ids,selected,add,changed);
                    });
        });
    }
    private static void showGroups(Activity a,String title,String subtitle,List<TagGroups.Group> groups,
                                   Set<Long> initial,String primary,boolean create,Consumer<Set<Long>> save){
        List<TagUi.Choice> rows=new ArrayList<>();
        for(TagGroups.Group g:groups)rows.add(new TagUi.Choice(g.id,g.name,"标签组"));
        var chooser=new TagUi.Chooser(a,title,subtitle,rows,initial,true,primary,save,create?"新建标签组":null,null);
        chooser.show();
        if(create)chooser.dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->newGroup(a,id->{
            chooser.all.add(0,new TagUi.Choice(id,store(a).name(id),"标签组"));
            chooser.selected.add(id);
            chooser.search.setText("");
            chooser.list.setSelection(0);
        }));
    }
    static void applyMembership(Activity a,List<Long> tags,Collection<Long> groups,boolean add,Runnable changed){
        TaskUi.notice(a,add?"加入标签组":"移出标签组",p->{int count=store(a).changeMemberships(tags,groups,add);return "已"+(add?"添加":"移除")+count+" 条分组关系";},changed);
    }
    public static void deleteTags(Activity a,Collection<Long> tags,Runnable changed){
        List<Long> ids=new ArrayList<>(tags);if(ids.isEmpty()){Ui.toast(a,"请先选择标签");return;}
        DisplayOptions.plain(new GalleryDialogBuilder(a,true).setTitle("删除标签").setMessage("删除选中的 "+ids.size()+" 个标签？会从所有图片和标签组中移除，图片保留。").setPositiveButton("删除",(d,n)->TaskUi.notice(a,"删除标签",p->{int count=store(a).deleteTags(ids);MetadataQueue.changed(a);return "已删除 "+count+" 个标签";},changed)).setNegativeButton("取消",null).show());
    }
    public static void manage(Activity a,Runnable changed){TagManagementActivity.open(a,true);}
}
