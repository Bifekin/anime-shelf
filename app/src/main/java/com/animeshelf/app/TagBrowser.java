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
    private static final int INLINE_FILTER_LIMIT=512;
    static final java.util.concurrent.ExecutorService catalogWorker=java.util.concurrent.Executors.newSingleThreadExecutor();
    static final java.util.concurrent.ExecutorService filterWorker=java.util.concurrent.Executors.newSingleThreadExecutor();
    static final java.util.concurrent.ExecutorService coverWorker=java.util.concurrent.Executors.newSingleThreadExecutor();
    final Activity activity;final AppDatabase db;final SharedPreferences prefs;final GridView grid;final TagAdapter adapter;
    final TextView count,empty;final Button groupButton;final EditText search;
    long catalogGroup=TagGroups.ALL;
    private TagCatalog.SortOrder catalogOrder;
    private String catalogSort,coverProjection;
    private boolean catalogAscending,filtering,pendingScrollReset;
    private volatile int filterGeneration;
    private int catalogGeneration;
    private final Set<Long> requestedCovers=new HashSet<>();
    private Set<Long> visibleIds=Collections.emptySet();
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
        groupButton=Ui.button(a,"");groupButton.setAllCaps(false);groupButton.setTextSize(18);groupButton.setTypeface(android.graphics.Typeface.DEFAULT);groupButton.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);groupButton.setTextColor(android.graphics.Color.WHITE);groupButton.setMinWidth(0);groupButton.setMinimumWidth(0);groupButton.setPadding(0,0,0,0);groupButton.setSingleLine(true);groupButton.setEllipsize(android.text.TextUtils.TruncateAt.END);groupButton.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        ToolbarIcons.Icon arrow=new ToolbarIcons.Icon("down",android.graphics.Color.WHITE);
        int arrowSize=Ui.dp(a,14);arrow.setBounds(0,0,arrowSize,arrowSize);
        groupButton.setCompoundDrawablesRelative(null,null,arrow,null);
        groupButton.setCompoundDrawablePadding(Ui.dp(a,4));
        groupButton.setOnClickListener(v->chooseGroup());
        search=MediaBrowseUi.searchInput(a,"标签","按标签或别名实时搜索",initialSearch);
        search.setOnEditorActionListener((v,action,event)->{((android.view.inputmethod.InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();return true;});
        count=Ui.muted(a,"");count.setPadding(Ui.dp(a,16),0,Ui.dp(a,16),Ui.dp(a,8));addView(count);count.setVisibility(GONE);
        PullScanLayout frame=new PullScanLayout(a);grid=new GridView(a);grid.setHorizontalSpacing(Ui.dp(a,2));grid.setVerticalSpacing(Ui.dp(a,2));grid.setPadding(Ui.dp(a,2),0,Ui.dp(a,2),Ui.dp(a,2));grid.setClipToPadding(false);grid.setFastScrollEnabled(true);
        adapter=new TagAdapter(a);adapter.requestCover=this::requestCover;grid.setAdapter(adapter);frame.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        empty=Ui.muted(a,"没有包含可浏览媒体的标签");empty.setGravity(Gravity.CENTER);frame.addView(empty,new FrameLayout.LayoutParams(-1,-1));if(a instanceof BaseGalleryActivity)frame.bind((BaseGalleryActivity)a,grid,()->adapter.selecting);addView(frame,new LayoutParams(-1,0,1));
        grid.setOnItemClickListener((parent,v,position,id)->{if(filtering)return;Models.Tag t=adapter.getItem(position);if(adapter.selecting){toggle(t.id);return;}LibraryQuery q=new LibraryQuery();if(t.id==0)q.filter="untagged";else{q.mode="tag";q.id=t.id;}a.startActivity(new Intent(a,GalleryActivity.class).putExtra("query",q.json()).putExtra("title",t.id==0?"无标签":"# "+t.name));});
        grid.setOnItemLongClickListener((parent,v,position,id)->{if(filtering)return false;Models.Tag t=adapter.getItem(position);if(t.id==0)return false;
            adapter.selecting=true;toggle(t.id);return true;});
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int x,int b,int n){}public void onTextChanged(CharSequence s,int x,int before,int n){filterRows(true);}public void afterTextChanged(Editable e){}});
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
    boolean filtering(){return filtering;}
    int selectionTotal(){
        int total=visibleIds.size()-(visibleIds.contains(0L)?1:0);
        for(long id:adapter.selected)if(!visibleIds.contains(id))total++;
        return total;
    }
    void selectVisible(){
        if(filtering)return;
        adapter.selecting=true;
        for(Models.Tag tag:adapter.items)if(tag.id>0)adapter.selected.add(tag.id);
        updateSelection();
    }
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
                    TagCatalog.resetCovers(db,ids);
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
            filterRows(false);
            if(header!=null)header.render();
        }
        catalogWorker.execute(()->{
            if(generation!=token)return;
            try{
                String name=requested<=0?initialLabel(requested):new TagGroups(db).name(requested);
                long loaded=name==null?TagGroups.ALL:requested;
                String label=name==null?initialLabel(loaded):name;
                List<Models.Tag> rows=TagCatalog.readCatalog(db,loaded,untagged);
                String covers=TagCatalog.coverProjection(db);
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
                    catalogSort=sort;
                    catalogAscending=ascending;
                    catalogGeneration=token;
                    coverProjection=covers;
                    requestedCovers.clear();
                    searchTerms=terms;
                    adapter.selected.removeAll(missing);
                    filterRows(false);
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
    private void sortRows(boolean scrollToTop){filterRows(scrollToTop);}
    private void updatePresentation(){
        adapter.presentation(CategoryView.TAGS.configure(grid));
        adapter.notifyDataSetChanged();
    }
    private void filterRows(boolean resetScroll){
        int request=++filterGeneration;
        pendingScrollReset|=resetScroll;
        filtering=false;
        if(catalogOrder==null||catalogGroup!=group){
            visibleIds=Collections.emptySet();
            adapter.setItems(Collections.emptyList());
            grid.setVisibility(GONE);
            empty.setText("正在加载标签…");
            empty.setVisibility(VISIBLE);
            return;
        }
        String query=search.getText().toString().trim().toLowerCase(Locale.ROOT);
        String sort=prefs.getString("tagSort","name");
        boolean ascending=prefs.getBoolean("tagAscending",true);
        boolean reorder=!sort.equals(catalogSort)||ascending!=catalogAscending;
        if(!reorder&&query.isEmpty()){
            showRows(catalog,searchTerms.keySet(),query);
            return;
        }

        List<Models.Tag> snapshot=catalog;
        Map<Long,List<String>> terms=searchTerms;
        TagCatalog.SortOrder order=catalogOrder;
        Runnable work=()->{
            if(request!=filterGeneration)return;
            List<Models.Tag> sorted=snapshot;
            if(reorder){
                sorted=new ArrayList<>(snapshot);
                order.apply(sorted,sort,ascending);
            }
            List<Models.Tag> visible=sorted;
            Set<Long> ids=terms.keySet();
            if(!query.isEmpty()){
                Set<Long> indexedMatches=TagSearchIndex.matchingTagIdSet(db.getReadableDatabase(),query);
                boolean matchUntagged="无标签".contains(query)||"未标注".contains(query);
                visible=new ArrayList<>();
                ids=new HashSet<>();
                for(Models.Tag tag:sorted){
                    if(request!=filterGeneration)return;
                    if(tag.id==0?matchUntagged:indexedMatches.contains(tag.id)){
                        visible.add(tag);
                        ids.add(tag.id);
                    }
                }
            }
            List<Models.Tag> sortedRows=sorted,filteredRows=visible;
            Set<Long> filteredIds=ids;
            activity.runOnUiThread(()->{
                if(disposed||request!=filterGeneration||activity.isFinishing())return;
                filtering=false;
                catalog=sortedRows;
                catalogSort=sort;
                catalogAscending=ascending;
                showRows(filteredRows,filteredIds,query);
            });
        };
        if(snapshot.size()<=INLINE_FILTER_LIMIT)work.run();
        else{
            filtering=true;
            filterWorker.execute(work);
        }
    }

    private void showRows(List<Models.Tag> rows,Set<Long> ids,String query){
        visibleIds=ids;
        adapter.setItems(rows);
        grid.setVisibility(rows.isEmpty()?GONE:VISIBLE);
        empty.setVisibility(rows.isEmpty()?VISIBLE:GONE);
        empty.setText(!query.isEmpty()?"没有匹配的标签":group==TagGroups.ALL
                ?"没有包含可浏览媒体的标签\n空标签可在标签管理中查看":"当前标签组没有包含可浏览媒体的标签");
        count.setText((ids.size()-(ids.contains(0L)?1:0))+" 个标签");
        if(pendingScrollReset&&!rows.isEmpty())grid.setSelection(0);
        pendingScrollReset=false;
        selectionChanged.run();
    }

    private void requestCover(Models.Tag tag){
        int token=catalogGeneration;
        if(disposed||token!=generation||coverProjection==null||!requestedCovers.add(tag.id))return;
        String projection=coverProjection;
        coverWorker.execute(()->{
            if(token!=generation)return;
            try{
                String cover=TagCatalog.coverUri(db,tag.id,projection);
                if(cover==null)return;
                activity.runOnUiThread(()->{
                    if(disposed||token!=generation||activity.isFinishing())return;
                    tag.coverUri=cover;
                    adapter.showCover(grid,tag);
                });
            }catch(Exception error){android.util.Log.w("TagBrowser","Cannot read tag cover",error);}
        });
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
    @Override protected void onDetachedFromWindow(){detachHeader();disposed=true;generation++;filterGeneration++;super.onDetachedFromWindow();}
}
