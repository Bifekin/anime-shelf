package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** F-Stop inspired cover catalog with independent grouping, sorting and presentation. */
public final class TagBrowser extends LinearLayout {
    final Activity activity;final AppDatabase db;final SharedPreferences prefs;final GridView grid;final TagAdapter adapter;
    final TextView count,empty;final Button groupButton;final EditText search;
    long catalogGroup=TagGroups.ALL;
    List<Models.Tag> catalog=Collections.emptyList();
    Map<Long,List<String>> searchTerms=Collections.emptyMap();
    TagHeader header;boolean searchExpanded;
    final Consumer<Long> groupChanged;long group;int generation;boolean disposed;
    Runnable selectionChanged=()->{};
    public TagBrowser(Activity a,AppDatabase database,long selected,Consumer<Long> changed){
        this(a,database,selected,"",false,changed);
    }
    public TagBrowser(Activity a,AppDatabase database,long selected,String initialSearch,boolean searchVisible,Consumer<Long> changed){
        super(a);activity=a;db=database;group=selected;groupChanged=changed;prefs=a.getSharedPreferences("display",0);setOrientation(VERTICAL);setBackgroundColor(a.getColor(R.color.ink));
        boolean exists=group<=0;for(TagGroups.Group g:new TagGroups(db).groups())if(g.id==group)exists=true;if(!exists){group=TagGroups.ALL;changed.accept(group);}
        searchExpanded=searchVisible||!initialSearch.isEmpty();
        groupButton=Ui.button(a,"");groupButton.setAllCaps(false);groupButton.setTextSize(16);groupButton.setTextColor(android.graphics.Color.WHITE);groupButton.setMinWidth(0);groupButton.setMinimumWidth(0);groupButton.setPadding(0,0,0,0);groupButton.setSingleLine(true);groupButton.setEllipsize(android.text.TextUtils.TruncateAt.END);groupButton.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        ToolbarIcons.Icon arrow=new ToolbarIcons.Icon("down",android.graphics.Color.WHITE);
        int arrowSize=Ui.dp(a,14);arrow.setBounds(0,0,arrowSize,arrowSize);
        groupButton.setCompoundDrawablesRelative(null,null,arrow,null);
        groupButton.setCompoundDrawablePadding(Ui.dp(a,4));
        groupButton.setOnClickListener(v->chooseGroup());
        search=MediaBrowseUi.searchInput(a,"标签","按标签或别名实时搜索",initialSearch);
        search.setOnEditorActionListener((v,action,event)->{((android.view.inputmethod.InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();return true;});
        count=Ui.muted(a,"");count.setPadding(Ui.dp(a,16),0,Ui.dp(a,16),Ui.dp(a,8));addView(count);count.setVisibility(GONE);
        PullScanLayout frame=new PullScanLayout(a);grid=new GridView(a);grid.setHorizontalSpacing(Ui.dp(a,2));grid.setVerticalSpacing(Ui.dp(a,2));grid.setPadding(Ui.dp(a,2),0,Ui.dp(a,2),Ui.dp(a,2));grid.setClipToPadding(false);grid.setFastScrollEnabled(true);
        adapter=new TagAdapter(a);grid.setAdapter(adapter);frame.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        empty=Ui.muted(a,"没有包含可浏览媒体的标签");empty.setGravity(Gravity.CENTER);frame.addView(empty,new FrameLayout.LayoutParams(-1,-1));if(a instanceof BaseGalleryActivity)frame.bind((BaseGalleryActivity)a,grid,()->adapter.selecting);addView(frame,new LayoutParams(-1,0,1));
        grid.setOnItemClickListener((parent,v,position,id)->{Models.Tag t=adapter.getItem(position);if(adapter.selecting){toggle(t.id);return;}LibraryQuery q=new LibraryQuery();if(t.id==0)q.filter="untagged";else{q.mode="tag";q.id=t.id;}a.startActivity(new Intent(a,GalleryActivity.class).putExtra("query",q.json()).putExtra("title",t.id==0?"无标签":"# "+t.name));});
        grid.setOnItemLongClickListener((parent,v,position,id)->{Models.Tag t=adapter.getItem(position);if(t.id==0)return false;
            adapter.selecting=true;toggle(t.id);return true;});
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int x,int b,int n){}public void onTextChanged(CharSequence s,int x,int before,int n){filterRows();if(adapter.getCount()>0)grid.setSelection(0);}public void afterTextChanged(Editable e){}});
        reload();
    }
    void attachHeader(TextView title){header=new TagHeader(activity,this,title);}
    void detachHeader(){if(header!=null)header.detach();}
    boolean searchVisible(){return searchExpanded;}
    PopupWindow chooseGroup(){
        return TagGroupUi.chooseFilter(activity,groupButton,group,id->{group=id;groupChanged.accept(id);reload();});
    }
    boolean isSelecting(){return adapter.selecting;}
    void toggle(long id){if(id<=0)return;if(!adapter.selected.remove(id))adapter.selected.add(id);updateSelection();}
    int selectionTotal(){
        Set<Long> available=new HashSet<>(adapter.selected);
        for(Models.Tag tag:adapter.items)if(tag.id>0)available.add(tag.id);
        return available.size();
    }
    void selectVisible(){adapter.selecting=true;for(Models.Tag tag:adapter.items)if(tag.id>0)adapter.selected.add(tag.id);updateSelection();}
    void cancelSelection(){adapter.selecting=false;adapter.selected.clear();updateSelection();}
    void updateSelection(){if(adapter.selected.isEmpty())adapter.selecting=false;adapter.refreshSelection(grid);if(header!=null)header.render();selectionChanged.run();}
    void restoreSelection(boolean active,long[] ids){adapter.selecting=active;if(ids!=null)for(long id:ids)if(id>0)adapter.selected.add(id);updateSelection();}
    long[] selectedIds(){return adapter.selected.stream().mapToLong(Long::longValue).toArray();}
    PopupMenu selectedMenu(){
        List<Long> ids=new ArrayList<>(adapter.selected);
        Set<Long> pins=CategoryOrderEditor.tagPins(db);
        boolean unpin=!ids.isEmpty()&&pins.containsAll(ids);
        PopupMenu menu=new PopupMenu(activity,header.selectionMenu);
        menu.getMenu().add(0,0,0,"恢复默认缩略图").setEnabled(!ids.isEmpty());
        menu.getMenu().add(0,1,1,unpin?"取消置顶":"置顶").setEnabled(!ids.isEmpty());
        menu.getMenu().add(0,2,2,"重命名标签").setEnabled(ids.size()==1);
        menu.setOnMenuItemClickListener(item->{
            switch(item.getItemId()){
                case 0:TaskUi.notice(activity,"恢复默认缩略图",p->{
                    for(long id:ids)TagCatalog.cover(db,id,0);
                    return "已恢复默认缩略图";
                },this::reload);break;
                case 1:TaskUi.notice(activity,"标签置顶",p->{
                    CategoryOrderEditor.pinTags(db,ids,!unpin);
                    return unpin?"已取消置顶":"已置顶";
                },this::reload);break;
                case 2:
                    Models.Tag selected=db.getTag(ids.get(0));
                    if(selected!=null)TagUi.input(activity,"重命名标签","新名称",selected.name,name->{
                        if(!db.renameTag(selected.id,name))throw new IllegalArgumentException("名称重复或修改失败");
                        AlbumUi.changed(activity,this::reload);
                    });
                    break;
                default:return false;
            }
            return true;
        });
        menu.show();return menu;
    }
    public void reload(){
        if(disposed)return;
        boolean found=group<=0;
        for(TagGroups.Group g:new TagGroups(db).groups())if(g.id==group)found=true;
        if(!found){group=TagGroups.ALL;groupChanged.accept(group);}
        if(header!=null)header.render();
        int token=++generation;
        long selected=group;
        String sort=prefs.getString("tagSort","name");
        boolean asc=prefs.getBoolean("tagAscending",true),untagged=prefs.getBoolean("showUntaggedTag",true);
        adapter.presentation(CategoryView.TAGS.configure(grid));
        TaskUi.worker.execute(()->{
            try{
                List<Models.Tag> rows=TagCatalog.load(db,selected,"",sort,asc,untagged);
                Map<Long,List<String>> terms=new HashMap<>();
                for(Models.Tag tag:rows)terms.put(tag.id,new ArrayList<>(Collections.singletonList(tag.name.toLowerCase(Locale.ROOT))));
                if(terms.containsKey(0L))terms.get(0L).add("未标注");
                Set<Long> valid=new HashSet<>();
                try(android.database.Cursor c=db.getReadableDatabase().rawQuery(
                        "SELECT t.id,a.alias FROM tags t LEFT JOIN tag_aliases a ON a.tag_id=t.id",null)){
                    while(c.moveToNext()){
                        long id=c.getLong(0);
                        valid.add(id);
                        List<String> aliases=terms.get(id);
                        if(aliases!=null&&!c.isNull(1))aliases.add(c.getString(1).toLowerCase(Locale.ROOT));
                    }
                }
                activity.runOnUiThread(()->{
                    if(disposed||generation!=token||activity.isFinishing())return;
                    catalogGroup=selected;
                    catalog=rows;
                    searchTerms=terms;
                    adapter.selected.retainAll(valid);
                    filterRows();
                    updateSelection();
                });
            }catch(Exception error){activity.runOnUiThread(()->{if(!disposed&&token==generation)Ui.toast(activity,SidecarManager.message(error));});}
        });
    }
    private void filterRows(){
        String query=search.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<Models.Tag> rows=new ArrayList<>();
        int tags=0;
        for(Models.Tag tag:catalogGroup==group?catalog:Collections.<Models.Tag>emptyList()){
            if(query.isEmpty()||searchTerms.get(tag.id).stream().anyMatch(term->term.contains(query))){
                rows.add(tag);
                if(tag.id>0)tags++;
            }
        }
        adapter.setItems(rows);
        grid.setVisibility(rows.isEmpty()?GONE:VISIBLE);
        empty.setVisibility(rows.isEmpty()&&!query.isEmpty()?VISIBLE:GONE);
        empty.setText(!query.isEmpty()?"没有匹配的标签":group==TagGroups.ALL
                ?"没有包含可浏览媒体的标签\n空标签可在标签管理中查看":"当前标签组没有包含可浏览媒体的标签");
        count.setText(tags+" 个标签");
    }
    public void toggleSearch(){searchExpanded=!searchExpanded;if(header!=null)header.render();android.view.inputmethod.InputMethodManager keyboard=(android.view.inputmethod.InputMethodManager)activity.getSystemService(Context.INPUT_METHOD_SERVICE);if(!searchExpanded){search.setText("");keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();}else{search.requestFocus();search.post(()->keyboard.showSoftInput(search,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));}}
    PopupWindow sort(){
        return ToolbarChoices.sort(activity,activity.findViewById(R.id.btnSort),"tag",
                new String[]{"name","count","created","custom"},new String[]{"名称","媒体文件数量","创建时间","自定义排序"},true,this::reload);
    }

    PopupWindow presentation(){return CategoryView.TAGS.show(activity,activity.findViewById(R.id.topBadge),this::reload);}
    PopupMenu more(){
        PopupMenu menu=new PopupMenu(activity,activity.findViewById(R.id.topBadge));menu.getMenu().add(0,10,0,"更改视图");menu.getMenu().add(0,11,1,"设置自定义排序");String[] names={"标签管理","标签组管理",prefs.getBoolean("showUntaggedTag",true)?"隐藏无标签入口":"显示无标签入口"};
        for(int i=0;i<names.length;i++)menu.getMenu().add(0,i,i+2,names[i]);
        menu.setOnMenuItemClickListener(item->{int n=item.getItemId();
            if(n==10)presentation();
            if(n==11)CategoryOrderEditor.open(activity,"tag",group);
            if(n==0)TagManagementActivity.open(activity,false);
            if(n==1)TagGroupUi.manage(activity,this::reload);
            if(n==2){prefs.edit().putBoolean("showUntaggedTag",!prefs.getBoolean("showUntaggedTag",true)).apply();reload();}
            return true;
        });menu.show();return menu;
    }
    @Override protected void onDetachedFromWindow(){detachHeader();disposed=true;generation++;super.onDetachedFromWindow();}
}
