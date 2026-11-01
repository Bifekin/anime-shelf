package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class GalleryActivity extends BaseGalleryActivity {

    FolderSelection folderSelection;private String[] savedFolderSelection;AlbumSelection albumSelection;private long[] savedAlbumSelection;
    private MediaBrowseUi browseUi;
    FolderBreadcrumb breadcrumb;private String filename="";private boolean filterExpanded;
    private AppDatabase db;
    private MediaAdapter adapter;
    private MediaGridView grid;
    private SelectionDrag drag;
    private LinearLayout empty;
    private LinearLayout selectionBar;
    private TextView selCount;
    private Button selectBtn;
    private String mode = "filter";
    private long id;
    private String titleText = "照片";
    private String ruleJson;
    private String folderPath;
    private String filter = "all";
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SidecarManager sidecar;
    private PagedGrid pager;private LinearLayout selectionTop;private int childrenGeneration;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.prepare(this);
        super.onCreate(savedInstanceState);
        db = AppDatabase.get(this);
        sidecar = new SidecarManager(this, db);
        setContentView(R.layout.activity_gallery);
        if(savedInstanceState!=null)savedFolderSelection=savedInstanceState.getStringArray("folderSelection");
        if(savedInstanceState!=null)savedAlbumSelection=savedInstanceState.getLongArray("albumSelection");
        Ui.blueChrome(this,((ViewGroup)findViewById(android.R.id.content)).getChildAt(0));
        mode = getIntent().getStringExtra("mode");
        id = getIntent().getLongExtra("id", 0);
        titleText = getIntent().getStringExtra("title");
        ruleJson = getIntent().getStringExtra("rule");
        folderPath = getIntent().getStringExtra("folderPath");
        filter = getIntent().getStringExtra("filter");
        if (filter == null) filter = "all";
        if (mode == null) mode = "filter";

        findViewById(R.id.btnBack).setOnClickListener(v -> onBackPressed());
        TextView title = findViewById(R.id.title);
        if (titleText != null) title.setText(titleText);

        grid = findViewById(R.id.grid);
        empty = findViewById(R.id.empty);
        selectionBar = findViewById(R.id.selectionBar);
        selCount = findViewById(R.id.selCount);
        selectBtn = findViewById(R.id.btnSelect);

        adapter = new MediaAdapter(this);
        grid.setMediaAdapter(adapter);
        grid.setMediaColumns(getSharedPreferences("display",0).getInt("columns",3));
        grid.setOnMediaClickListener(position -> {
            if (adapter.isSelectionMode()) {
                adapter.toggleFromTap(adapter.getItem(position).id);drag.tapped(position);
                updateSelection();
            } else {
                openViewer(position);
            }
        });
        drag=new SelectionDrag(grid,adapter,this::updateSelection);

        LibraryQuery original=LibraryQuery.parse(getIntent().getStringExtra("query"));
        if(getIntent().hasExtra("query")){mode=original.mode;id=original.id;folderPath=original.folder;ruleJson=original.rule;filter=original.filter;}
        MediaBrowseUi.saveAction(this,"pending".equals(filter));
        filename=savedInstanceState==null?original.filename:savedInstanceState.getString("filename",original.filename);
        filterExpanded=savedInstanceState==null?!filename.isEmpty():savedInstanceState.getBoolean("filterExpanded",false);
        browseUi=new MediaBrowseUi(this,title,findViewById(R.id.btnSearch),filename,filterExpanded,value->{filename=value;load();});
        selectBtn.setOnClickListener(v->viewMenu());
        android.widget.ImageButton sort=findViewById(R.id.btnSort);sort.setImageDrawable(new ToolbarIcons.Icon("sort",android.graphics.Color.WHITE));sort.setOnClickListener(v->DisplayOptions.show(this,this::load));getWindow().setStatusBarColor(getColor(R.color.toolbar));

        findViewById(R.id.btnAddAlbum).setOnClickListener(v -> addToAlbum(adapter.getSelectedList()));
        findViewById(R.id.btnTag).setOnClickListener(v -> tagMedia(adapter.getSelectedList()));
        findViewById(R.id.btnDelete).setOnClickListener(v -> deleteMedia(adapter.getSelectedList()));
        findViewById(R.id.btnCancel).setOnClickListener(v -> {
            adapter.setSelectionMode(false);
            selectBtn.setText("⋮");
            updateSelection();
        });

        selectionBar.removeAllViews();selectionBar.setPadding(0,0,0,0);selectionBar.addView(SelectionUi.bar(this,()->adapter.getSelectedList(),()->pager.query,this::load),new LinearLayout.LayoutParams(-1,-2));
        selectionTop=SelectionUi.top(this,()->adapter.getSelectedList(),()->pager.query,"trash".equals(filter));((ViewGroup)title.getParent()).addView(selectionTop);
        title.setOnClickListener(v->{if(adapter.isSelectionMode()&&pager!=null)pager.toggleAll();});
        if("folder".equals(mode)&&getIntent().getBooleanExtra("disableCategoryCover",false)){breadcrumb=new FolderBreadcrumb(this,this::navigateFolder);if(savedInstanceState!=null){java.util.ArrayList<String> trail=savedInstanceState.getStringArrayList("folderTrail");if(trail!=null)breadcrumb.trail.addAll(trail);}LinearLayout root=(LinearLayout)((ViewGroup)findViewById(android.R.id.content)).getChildAt(0);root.addView(breadcrumb,root.indexOfChild(selectionBar));breadcrumb.show(folderPath);}
        showChildren();
        load();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (adapter != null){showChildren();if(pager!=null)pager.refreshVisible(grid);else load();}
    }
    void completeFileSelection(){if(adapter!=null){adapter.setSelectionMode(false);updateSelection();}}
    @Override protected void onFilesChanged(){if(adapter!=null){showChildren();if(pager!=null)pager.refreshVisible(grid);else load();}}

    void navigateFolder(String path){folderPath=path;filename="";adapter.setSelectionMode(false);LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=path;getIntent().putExtra("query",q.json());getIntent().putExtra("folderPath",path);titleText=path.substring(Math.max(path.lastIndexOf('/'),path.indexOf('|'))+1);if(titleText.endsWith("|"))titleText="内部存储";getIntent().putExtra("title",titleText);if(breadcrumb!=null)breadcrumb.show(path);showChildren();load();}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request==93&&result==RESULT_OK){adapter.setSelectionMode(false);load();}}
    private void showChildren() {
        int token=++childrenGeneration;findViewById(R.id.childScroll).setVisibility(View.GONE);
        ((LinearLayout)findViewById(R.id.childRow)).removeAllViews();
        if("folder".equals(mode)){
            List<Models.FolderNode> folders=db.getChildFolders(folderPath);CategoryOrder.folders(this,folders);if(folderSelection!=null)folderSelection.rows(folders);grid.setPrefix(folders.isEmpty()?null:new FolderPrefix(this,grid,folders,getIntent().getBooleanExtra("disableCategoryCover",false),this::showChildren));return;
        }
        if((!"album".equals(mode)&&!"smart".equals(mode))||id<=0){grid.setPrefix(null);return;}
        TaskUi.worker.execute(()->{try{List<Models.Album> children=db.getChildAlbums(id);CategoryOrder.albums(this,children);for(Models.Album child:children)child.coverUri=db.getAlbumCoverUri(child.id);runOnUiThread(()->{if(isDestroyed()||isFinishing()||token!=childrenGeneration)return;long[] anchor=grid.scrollAnchor();if(albumSelection!=null)albumSelection.rows(children);grid.setPrefix(children.isEmpty()?null:new AlbumPrefix(this,grid,children,this::showChildren));grid.restoreAnchor(anchor);int count=pager==null?0:pager.total;empty.setVisibility(count==0&&filename.isEmpty()&&!grid.hasPrefix()?View.VISIBLE:View.GONE);grid.setVisibility(count==0&&!grid.hasPrefix()?View.GONE:View.VISIBLE);});}catch(Exception e){runOnUiThread(()->{if(!isDestroyed()&&token==childrenGeneration)Ui.toast(this,SidecarManager.message(e));});}});
    }

    private void viewMenu(){
        if(adapter.isSelectionMode()){SelectionUi.menu(this,selectBtn,adapter.getSelectedList(),pager.query,this::load);return;}
        if(pager==null||pager.query==null)return;
        MediaBrowseUi.menu(this,selectBtn,pager.query,grid::refreshPresentation,()->{
            CustomOrder.show(this,pager.query,java.util.Collections.emptyList(),this::load);
        },this::albumItems);
    }

    private void albumItems(android.widget.PopupMenu menu){
        if((!"album".equals(mode)&&!"smart".equals(mode))||id<=0)return;
        Models.Album album=AlbumRules.definition(db,id);if(album==null)return;
        if(!album.smart)AlbumUi.memberItems(this,menu.getMenu(),id);
        AlbumUi.createItems(this,menu.getMenu().addSubMenu("新建子相册"),id,this::showChildren);
        if(album.smart)menu.getMenu().add("编辑智能条件").setOnMenuItemClickListener(item->{startActivity(new Intent(this,SmartAlbumActivity.class).putExtra("albumId",id));return true;});
        menu.getMenu().add("管理当前相册").setOnMenuItemClickListener(item->{AlbumUi.menu(this,selectBtn,album,this::showChildren);return true;});
    }

    FolderSelection folderSelection(List<Models.FolderNode> folders){if(folderSelection==null){folderSelection=new FolderSelection(this,findViewById(R.id.title),()->grid.invalidateViews(),this::showChildren);folderSelection.restore(savedFolderSelection);savedFolderSelection=null;}folderSelection.rows(folders);return folderSelection;}
    void selectFolder(Models.FolderNode folder){if(adapter.isSelectionMode()){adapter.setSelectionMode(false);updateSelection();}folderSelection.toggle(folder);}
    void selectAlbum(Models.Album album){if(adapter.isSelectionMode()){adapter.setSelectionMode(false);updateSelection();}albumSelection.toggle(album);}
    AlbumSelection albumSelection(List<Models.Album> albums){if(albumSelection==null){albumSelection=new AlbumSelection(this,findViewById(R.id.title),()->grid.invalidateViews(),this::showChildren);albumSelection.restore(savedAlbumSelection);savedAlbumSelection=null;}albumSelection.rows(albums);return albumSelection;}
    private void load() {
        if(pager==null)pager=new PagedGrid(this,grid,adapter,count->{
            ((TextView)findViewById(R.id.subtitle)).setText(count+" 个媒体");
            empty.setVisibility(count==0&&filename.isEmpty()&&!grid.hasPrefix()?View.VISIBLE:View.GONE);grid.setVisibility(count==0&&!grid.hasPrefix()?View.GONE:View.VISIBLE);updateSelection();
        });
        LibraryQuery q=LibraryQuery.parse(getIntent().getStringExtra("query"));
        if(!getIntent().hasExtra("query")){q.categoryCover=true;q.mode=mode;q.id=id;q.folder=folderPath==null?"":folderPath;q.filter=filter;q.rule=ruleJson==null?"":ruleJson;}
        q.filename=filename;DisplayOptions.apply(this,q);pager.filter(q);
        findViewById(R.id.subtitle).setOnClickListener(v->DisplayOptions.show(this,this::load));



    }

    private void updateSelection() {
        if(adapter!=null&&adapter.isSelectionMode()&&albumSelection!=null&&albumSelection.active())albumSelection.cancel();
        if(adapter.isSelectionMode()&&folderSelection!=null&&folderSelection.active())folderSelection.cancel();
        boolean mode = adapter.isSelectionMode();if(browseUi!=null)browseUi.selecting(mode);
        selectBtn.setText(mode?"完成":"⋮");selectBtn.setTextSize(mode?14:24);selectBtn.setContentDescription(mode?"取消选择":"更多操作");
        selectionBar.setVisibility(mode&&!"trash".equals(filter) ? View.VISIBLE : View.GONE);
        TextView heading=findViewById(R.id.title);if(mode)SelectionUi.count(heading,adapter.getSelected().size(),pager==null?0:pager.total);else{heading.setText((titleText==null?"照片":titleText)+" ("+(pager==null?0:pager.total)+")");heading.setContentDescription(null);}
        selectionTop.setVisibility(mode?View.VISIBLE:View.GONE);SelectionUi.enabled(selectionTop,!adapter.getSelected().isEmpty());SelectionUi.enabled((LinearLayout)selectionBar.getChildAt(0),!adapter.getSelected().isEmpty());
        findViewById(R.id.btnSort).setVisibility(mode?View.GONE:View.VISIBLE);selectBtn.setVisibility(mode?View.GONE:View.VISIBLE);MediaBrowseUi.saveAction(this,!mode&&"pending".equals(filter));
        ((Button)findViewById(R.id.btnBack)).setText(mode?"×":"←");
        findViewById(R.id.btnBack).setContentDescription(mode?"取消选择":"返回");
    }

    @Override public void onBackPressed(){
        if(folderSelection!=null&&folderSelection.active())folderSelection.cancel();
        else if(albumSelection!=null&&albumSelection.active())albumSelection.cancel();
        else if(adapter!=null&&adapter.isSelectionMode()){adapter.setSelectionMode(false);updateSelection();}
        else if(browseUi!=null&&browseUi.expanded())browseUi.toggle();
        else super.onBackPressed();
    }

    private void openViewer(int position) {
        if(folderSelection!=null&&folderSelection.active()||albumSelection!=null&&albumSelection.active())return;
        Intent it=new Intent(this,ViewerActivity.class);it.putExtra("query",pager.query.json());it.putExtra("selection",pager.selectionToken);it.putExtra("selectedId",adapter.getItem(position).id);it.putExtra("index",position);startActivity(it);
    }

    private void addToAlbum(List<Long> ids) {AsyncBatch.album(this,ids,this::load);}

    private void tagMedia(List<Long> ids) {AsyncBatch.tag(this,ids,this::load);}

    private void newTagAndApply(List<Long> ids) {AsyncBatch.tag(this,ids,this::load);}

    private void favoriteMedia(List<Long> ids) {BatchMenu.value(this,ids,null,true,this::load);}

    private void deleteMedia(List<Long> ids) {TrashUi.confirm(this,ids);}

    private void export(List<Long> ids) {MetadataQueue.changed(this);}

    @Override protected void onSaveInstanceState(Bundle out){if(folderSelection!=null)out.putStringArray("folderSelection",folderSelection.selected.toArray(new String[0]));if(albumSelection!=null)out.putLongArray("albumSelection",albumSelection.ids());if(breadcrumb!=null)out.putStringArrayList("folderTrail",breadcrumb.trail);out.putString("filename",filename);out.putBoolean("filterExpanded",browseUi!=null&&browseUi.expanded());super.onSaveInstanceState(out);}

    @Override protected void onDestroy(){childrenGeneration++;if(pager!=null)pager.close();io.shutdownNow();super.onDestroy();}
}
