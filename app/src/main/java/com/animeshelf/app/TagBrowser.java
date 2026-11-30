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
    static final java.util.concurrent.ExecutorService catalogWorker=java.util.concurrent.Executors.newSingleThreadExecutor();
    final Activity activity;final AppDatabase db;final SharedPreferences prefs;final GridView grid;final TagAdapter adapter;
    final TextView count,empty;final Button groupButton;final EditText search;
    long catalogGroup=TagGroups.ALL;
    private TagCatalog.SortOrder catalogOrder;
    String groupLabel;
    List<Models.Tag> catalog=Collections.emptyList();
    Map<Long,List<String>> searchTerms=Collections.emptyMap();
    TagHeader header;boolean searchExpanded;
    final Consumer<Long> groupChanged;long group;volatile int generation;boolean disposed;
    Runnable selectionChanged=()->{};
    public TagBrowser(Activity a,AppDatabase database,long selected,Consumer<Long> changed){
        this(a,database,selected,"",false,changed);
    }
    public TagBrowser(Activity a,AppDatabase database,long selected,String initialSearch,boolean searchVisible,Consumer<Long> changed){
        super(a);activity=a;db=database;group=selected;groupChanged=changed;prefs=a.getSharedPreferences("display",0);setOrientation(VERTICAL);setBackgroundColor(a.getColor(R.color.ink));
        groupLabel=initialLabel(group);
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
        updatePresentation();
    }
    void attachHeader(TextView title){header=new TagHeader(activity,this,title);reload();}
    void detachHeader(){if(header!=null)header.detach();}
    boolean searchVisible(){return searchExpanded;}
    PopupWindow chooseGroup(){
        return TagGroupUi.chooseFilter(activity,groupButton,group,id->{
            if(group!=id){
                group=id;
                groupLabel=initialLabel(id);
                groupChanged.accept(id);
            }
            reload();
        });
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
        menu.getMenu().add(0,1,0,unpin?"取消置顶":"置顶").setEnabled(!ids.isEmpty());
        menu.getMenu().add(0,3,1,"添加到书签").setEnabled(!ids.isEmpty());
        menu.getMenu().add(0,2,2,"重命名标签").setEnabled(ids.size()==1);
        menu.getMenu().add(0,0,3,"恢复默认缩略图").setEnabled(!ids.isEmpty());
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
                case 3:Bookmarks.add(activity,()->{
                    List<Bookmarks.Target> targets=new ArrayList<>();
                    for(long id:ids){
                        Models.Tag tag=db.getTag(id);
                        if(tag==null)continue;
                        LibraryQuery query=new LibraryQuery();query.mode="tag";query.id=id;
                        targets.add(new Bookmarks.Target(tag.name,query));
                    }
                    return targets;
                });break;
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
    private static String initialLabel(long group){
        if(group==TagGroups.ALL)return "全部标签";
        if(group==TagGroups.UNGROUPED)return "未分组标签";
        return "标签组";
    }
    public void reload(){
        if(disposed)return;
        int token=++generation;
        long requested=group;
        boolean untagged=prefs.getBoolean("showUntaggedTag",true);
        long[] selected=selectedIds();
        if(catalogOrder==null||catalogGroup!=requested){
            filterRows();
            if(header!=null)header.render();
        }
        catalogWorker.execute(()->{
            if(generation!=token)return;
            try{
                String name=requested<=0?initialLabel(requested):new TagGroups(db).name(requested);
                long loaded=name==null?TagGroups.ALL:requested;
                String label=name==null?initialLabel(loaded):name;
                List<Models.Tag> rows=TagCatalog.read(db,loaded,"",untagged);
                TagCatalog.SortOrder order=new TagCatalog.SortOrder(db,loaded,rows);
                Map<Long,List<String>> terms=TagCatalog.searchTerms(db,loaded,rows);
                Set<Long> missing=missingTags(selected,terms);
                String sort=prefs.getString("tagSort","name");
                boolean ascending=prefs.getBoolean("tagAscending",true);
                order.apply(rows,sort,ascending);
                activity.runOnUiThread(()->{
                    if(disposed||generation!=token||activity.isFinishing())return;
                    if(group!=loaded){group=loaded;groupChanged.accept(group);}
                    groupLabel=label;
                    catalogGroup=loaded;
                    catalog=rows;
                    catalogOrder=order;
                    searchTerms=terms;
                    adapter.selected.removeAll(missing);
                    if(sort.equals(prefs.getString("tagSort","name"))&&ascending==prefs.getBoolean("tagAscending",true))
                        filterRows();
                    else sortRows(false);
                    updateSelection();
                });
            }catch(Exception error){activity.runOnUiThread(()->{
                if(disposed||generation!=token)return;
                if(catalogOrder==null||catalogGroup!=group){
                    empty.setText("无法加载标签");
                    empty.setVisibility(VISIBLE);
                }
                Ui.toast(activity,SidecarManager.message(error));
            });}
        });
    }
    private Set<Long> missingTags(long[] selected,Map<Long,List<String>> visible){
        Set<Long> missing=new HashSet<>();
        List<String> batch=new ArrayList<>();
        for(long id:selected)if(!visible.containsKey(id)){
            missing.add(id);
            batch.add(Long.toString(id));
            if(batch.size()==256){removeExisting(missing,batch);batch.clear();}
        }
        if(!batch.isEmpty())removeExisting(missing,batch);
        return missing;
    }
    private void removeExisting(Set<Long> missing,List<String> args){
        try(android.database.Cursor rows=db.getReadableDatabase().rawQuery(
                "SELECT id FROM tags WHERE id IN ("+BulkMetadataEdit.marks(args.size())+")",args.toArray(new String[0]))){
            while(rows.moveToNext())missing.remove(rows.getLong(0));
        }
    }
    private void sortRows(boolean scrollToTop){
        if(catalogOrder==null||catalogGroup!=group)return;
        catalogOrder.apply(catalog,prefs.getString("tagSort","name"),prefs.getBoolean("tagAscending",true));
        filterRows();
        if(scrollToTop&&adapter.getCount()>0)grid.setSelection(0);
    }
    private void updatePresentation(){
        adapter.presentation(CategoryView.TAGS.configure(grid));
        adapter.notifyDataSetChanged();
    }
    private void filterRows(){
        String query=search.getText().toString().trim().toLowerCase(Locale.ROOT);
        if(catalogOrder==null||catalogGroup!=group){
            adapter.setItems(Collections.emptyList());
            grid.setVisibility(GONE);
            empty.setText("正在加载标签…");
            empty.setVisibility(VISIBLE);
            return;
        }
        List<Models.Tag> rows=catalog;
        if(!query.isEmpty()){
            rows=new ArrayList<>();
            for(Models.Tag tag:catalog){
                for(String term:searchTerms.get(tag.id)){
                    if(!term.contains(query))continue;
                    rows.add(tag);
                    break;
                }
            }
        }
        adapter.setItems(rows);
        grid.setVisibility(rows.isEmpty()?GONE:VISIBLE);
        empty.setVisibility(rows.isEmpty()?VISIBLE:GONE);
        empty.setText(!query.isEmpty()?"没有匹配的标签":group==TagGroups.ALL
                ?"没有包含可浏览媒体的标签\n空标签可在标签管理中查看":"当前标签组没有包含可浏览媒体的标签");
        int tags=rows.size();
        if(tags>0&&rows.get(tags-1).id==0)tags--;
        count.setText(tags+" 个标签");
    }
    public void toggleSearch(){searchExpanded=!searchExpanded;if(header!=null)header.render();android.view.inputmethod.InputMethodManager keyboard=(android.view.inputmethod.InputMethodManager)activity.getSystemService(Context.INPUT_METHOD_SERVICE);if(!searchExpanded){search.setText("");keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();}else{search.requestFocus();search.post(()->keyboard.showSoftInput(search,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));}}
    PopupWindow sort(){
        return ToolbarChoices.sort(activity,activity.findViewById(R.id.btnSort),"tag",
                new String[]{"name","count","created","custom"},new String[]{"名称","媒体文件数量","创建时间","自定义排序"},true,()->sortRows(true));
    }

    PopupWindow presentation(){return CategoryView.TAGS.show(activity,activity.findViewById(R.id.topBadge),this::updatePresentation);}
    PopupMenu more(){
        PopupMenu menu=new PopupMenu(activity,activity.findViewById(R.id.topBadge));
        menu.getMenu().add(0,0,0,"标签管理");
        menu.getMenu().add(0,1,1,"标签组管理");
        menu.getMenu().add(0,10,2,"更改视图");
        menu.getMenu().add(0,11,3,"设置自定义排序");
        menu.getMenu().add(0,2,4,prefs.getBoolean("showUntaggedTag",true)?"隐藏无标签入口":"显示无标签入口");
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
