package com.animeshelf.app;
import android.app.*;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

public final class FolderBrowser extends LinearLayout {
    final Activity activity;final boolean nested;final GridView grid;final FolderAdapter adapter;final TextView empty;int generation;boolean disposed;String text="";
    private final Consumer<Models.FolderNode> folderPicked;
    private List<Models.FolderNode> catalog=Collections.emptyList();
    public FolderBrowser(Activity a,boolean tree){this(a,tree,"");}
    public FolderBrowser(Activity a,boolean tree,String initialSearch){this(a,tree,initialSearch,null);}
    public FolderBrowser(Activity a,boolean tree,String initialSearch,Consumer<Models.FolderNode> folderPicked) {
        super(a);
        this.folderPicked=folderPicked;
        text=initialSearch;activity=a;nested=tree;setOrientation(VERTICAL);
        PullScanLayout frame=new PullScanLayout(a);
        grid=new GridView(a);
        grid.setHorizontalSpacing(Ui.dp(a,2));grid.setVerticalSpacing(Ui.dp(a,2));
        grid.setPadding(Ui.dp(a,2),Ui.dp(a,2),Ui.dp(a,2),Ui.dp(a,2));grid.setClipToPadding(false);
        adapter=new FolderAdapter(a);grid.setAdapter(adapter);
        frame.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        empty=Ui.muted(a,"还没有文件夹\n从左上角菜单扫描手机图库");empty.setGravity(Gravity.CENTER);
        frame.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        if(a instanceof BaseGalleryActivity)frame.bind((BaseGalleryActivity)a,grid,()->selection!=null&&selection.active());
        addView(frame,new LayoutParams(-1,0,1));
        if(nested){
            TextView location=SettingsUi.note(a,"存储");location.setTextColor(android.graphics.Color.WHITE);
            location.setBackgroundColor(a.getColor(R.color.toolbar));location.setOnClickListener(v->reload());addView(location);
        }
        grid.setOnItemClickListener((p,v,n,id)->{
            Models.FolderNode folder=adapter.getItem(n);
            if (folderPicked!=null) { folderPicked.accept(folder); return; }
            if(selection!=null&&selection.active()){selection.toggle(folder);return;}
            a.startActivity(new Intent(a,GalleryActivity.class).putExtra("mode","folder").putExtra("folderPath",folder.path)
                    .putExtra(GalleryActivity.NESTED_FOLDER,nested).putExtra("title",folder.name));
        });
        reload();
    }
    public static List<Models.FolderNode> flat(List<Models.FolderNode> roots){List<Models.FolderNode> out=new ArrayList<>();for(Models.FolderNode node:roots){if(node.directCount>0)out.add(node);out.addAll(flat(node.children));}return out;}
    static List<Models.FolderNode> orderedFlat(android.content.Context context,List<Models.FolderNode> tree){
        List<Models.FolderNode> rows=flat(tree);
        CategoryOrder.flatFolders(context,rows);
        return rows;
    }
    public void reload(){
        int token=++generation;
        adapter.presentation(CategoryView.FOLDERS.configure(grid),nested);
        grid.setOnItemLongClickListener(folderPicked!=null?null:(p,v,n,id)->{
            if(selection==null)return false;
            selection.toggle(adapter.getItem(n));return true;
        });
        TaskUi.worker.execute(()->{
            try{
                AppDatabase db=AppDatabase.get(activity);
                List<Models.FolderNode> tree=db.getFolderTree(false,folderPicked!=null);
                List<Models.FolderNode> rows=nested?tree:orderedFlat(activity,tree);
                if(nested)CategoryOrder.storageRoots(activity,db,rows);
                activity.runOnUiThread(()->{
                    if(!current(token))return;
                    catalog=rows;
                    filterRows();
                });
                Map<String,Models.FolderNode> covers=new LinkedHashMap<>();
                for(Models.FolderNode row:rows){
                    Models.FolderNode cover=new Models.FolderNode();
                    cover.path=row.path;cover.directCount=row.directCount;
                    covers.put(cover.path,cover);
                }
                db.resolveFolderCovers(covers);
                activity.runOnUiThread(()->{
                    if(!current(token))return;
                    for(Models.FolderNode row:rows)row.coverUri=covers.get(row.path).coverUri;
                    adapter.notifyDataSetChanged();
                });
            }catch(Exception error){activity.runOnUiThread(()->{if(current(token))Ui.toast(activity,SidecarManager.message(error));});}
        });
    }
    private boolean current(int token){return !disposed&&token==generation&&!activity.isFinishing();}
    private void filterRows(){
        String search=text.toLowerCase(Locale.ROOT);
        List<Models.FolderNode> rows=new ArrayList<>();
        for(Models.FolderNode folder:catalog)if(matches(folder,search,nested))rows.add(folder);
        adapter.setItems(rows);
        if(selection!=null)selection.rows(rows);
        empty.setText(search.isEmpty()&&folderPicked!=null?"图库里还没有可选图片":"没有找到匹配的文件夹\n点搜索图标更改条件");
        grid.setVisibility(rows.isEmpty()?GONE:VISIBLE);
        empty.setVisibility(rows.isEmpty()&&(!search.isEmpty()||folderPicked!=null)?VISIBLE:GONE);
    }
    static boolean matches(Models.FolderNode f,String search,boolean nested){if(f.name.toLowerCase(Locale.ROOT).contains(search)||f.path.toLowerCase(Locale.ROOT).contains(search))return true;if(nested)for(Models.FolderNode child:f.children)if(matches(child,search,true))return true;return false;}
    MediaBrowseUi header;FolderSelection selection;
    public void setSearch(String value){text=value;filterRows();if(adapter.getCount()>0)grid.setSelection(0);}
    void attachHeader(TextView title,boolean expanded){header=new MediaBrowseUi(activity,title,activity.findViewById(R.id.btnSearch),text,expanded,"文件夹","按文件夹名称或路径实时搜索",this::setSearch);selection=new FolderSelection(activity,title,adapter::notifyDataSetChanged,this::reload,nested);adapter.selection=selection;}
    public void search(){if(header!=null)header.toggle();}
    public void sort(){
        if(nested)DisplayOptions.show(activity,this::reload);
        else ToolbarChoices.sort(activity,activity.findViewById(R.id.btnSort),"folder",
                new String[]{"name","modified","count","custom"},new String[]{"名称","修改时间","媒体文件数量","自定义排序"},true,this::reload);
    }
    public PopupWindow presentation(){return CategoryView.FOLDERS.show(activity,activity.findViewById(nested?R.id.btnView:R.id.topBadge),this::reload);}
    PopupWindow more(){
        return ToolbarChoices.choose(activity,activity.findViewById(R.id.topBadge),new String[]{"更改视图","设置自定义排序"},
                -1,Gravity.END,null,index->{if(index==0)presentation();else CategoryOrderEditor.open(activity,"folder",0);});
    }
    @Override protected void onDetachedFromWindow(){disposed=true;generation++;super.onDetachedFromWindow();}
}
