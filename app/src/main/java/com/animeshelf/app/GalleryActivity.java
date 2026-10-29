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

    private MediaBrowseUi browseUi;
    private String filename="";private boolean filterExpanded;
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
    private PagedGrid pager;private LinearLayout selectionTop;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.prepare(this);
        super.onCreate(savedInstanceState);
        db = AppDatabase.get(this);
        sidecar = new SidecarManager(this, db);
        setContentView(R.layout.activity_gallery);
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
        filename=savedInstanceState==null?original.filename:savedInstanceState.getString("filename",original.filename);
        filterExpanded=savedInstanceState==null?!filename.isEmpty():savedInstanceState.getBoolean("filterExpanded",false);
        browseUi=new MediaBrowseUi(this,title,findViewById(R.id.btnSearch),filename,filterExpanded,value->{filename=value;load();});
        selectBtn.setOnClickListener(v->viewMenu());
        android.widget.ImageButton sort=findViewById(R.id.btnSort);sort.setImageDrawable(new ToolbarIcons.Icon("sort",android.graphics.Color.WHITE));sort.setOnClickListener(v->DisplayOptions.show(this,this::load));getWindow().setStatusBarColor(getColor(R.color.toolbar));

        findViewById(R.id.btnAddAlbum).setOnClickListener(v -> addToAlbum(adapter.getSelectedList()));
        findViewById(R.id.btnTag).setOnClickListener(v -> tagMedia(adapter.getSelectedList()));
        findViewById(R.id.btnFav).setOnClickListener(v -> BatchMenu.show(this,adapter.getSelectedList(),this::load,pager.query));
        findViewById(R.id.btnDelete).setOnClickListener(v -> deleteMedia(adapter.getSelectedList()));
        findViewById(R.id.btnCancel).setOnClickListener(v -> {
            adapter.setSelectionMode(false);
            selectBtn.setText("⋮");
            updateSelection();
        });

        selectionBar.removeAllViews();selectionBar.setPadding(0,0,0,0);selectionBar.addView(SelectionUi.bar(this,()->adapter.getSelectedList(),()->pager.query,this::load),new LinearLayout.LayoutParams(-1,-2));
        selectionTop=SelectionUi.top(this,()->adapter.getSelectedList(),()->pager.query);((ViewGroup)title.getParent()).addView(selectionTop);
        title.setOnClickListener(v->{if(adapter.isSelectionMode()&&pager!=null)pager.toggleAll();});
        showChildren();
        load();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (adapter != null){if(pager!=null)pager.refreshVisible(grid);else load();}
    }
    @Override protected void onFilesChanged(){if(adapter!=null){if(pager!=null)pager.refreshVisible(grid);else load();}}

    private void showChildren() {
        HorizontalScrollView scroll = findViewById(R.id.childScroll);
        LinearLayout row = findViewById(R.id.childRow);
        row.removeAllViews();
        if (!"album".equals(mode) && !"folder".equals(mode)) {
            scroll.setVisibility(View.GONE);
            return;
        }
        List<Models.Album> children = "album".equals(mode)
                ? db.getChildAlbums(id) : new ArrayList<>();
        List<Models.FolderNode> folders = "folder".equals(mode)
                ? db.getChildFolders(folderPath) : new ArrayList<>();
        if (children.isEmpty() && folders.isEmpty()) {
            scroll.setVisibility(View.GONE);
            return;
        }
        scroll.setVisibility(View.VISIBLE);
        for (Models.FolderNode f : folders) {
            TextView chip = Ui.chip(this, f.name + "  " + f.totalCount, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 34));
            lp.rightMargin = Ui.dp(this, 6);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                Intent it = new Intent(this, GalleryActivity.class);
                it.putExtra("mode", "folder");
                it.putExtra("folderPath", f.path);it.putExtra("disableCategoryCover",getIntent().getBooleanExtra("disableCategoryCover",false));
                it.putExtra("title", f.name);
                startActivity(it);
            });
            chip.setOnLongClickListener(v->{CategoryCovers.folderMenu(this,f.path,f.name,this::showChildren);return true;});
            row.addView(chip);
        }
        for (Models.Album a : children) {
            TextView chip = Ui.chip(this, a.name + "  " + a.count, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 34));
            lp.rightMargin = Ui.dp(this, 6);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                Intent it = new Intent(this, GalleryActivity.class);
                it.putExtra("mode", a.smart ? "smart" : "album");
                it.putExtra("id", a.id);
                it.putExtra("title", a.name);
                it.putExtra("rule", a.ruleJson);
                startActivity(it);
            });
            chip.setOnLongClickListener(v->{CategoryCovers.albumMenu(this,a,this::showChildren);return true;});
            row.addView(chip);
        }
    }

    private void viewMenu(){
        if(adapter.isSelectionMode()){SelectionUi.menu(this,selectBtn,adapter.getSelectedList(),pager.query,this::load);return;}
        if(pager==null||pager.query==null)return;
        MediaBrowseUi.menu(this,selectBtn,pager.query,grid::refreshPresentation,()->{
            adapter.setSelectionMode(true);updateSelection();Ui.toast(this,"选择要调整位置的图片，再打开右下角菜单中的设置自定义排序");
        },()->{LibraryQuery q=LibraryQuery.parse(pager.query.json());TaskUi.load(this,"读取全部结果",()->q.ids(db),ids->BatchMenu.show(this,ids,this::load,q));});
    }

    private void load() {
        if(pager==null)pager=new PagedGrid(this,grid,adapter,count->{
            ((TextView)findViewById(R.id.subtitle)).setText(count+" 个媒体");
            empty.setVisibility(count==0&&filename.isEmpty()?View.VISIBLE:View.GONE);grid.setVisibility(count==0?View.GONE:View.VISIBLE);updateSelection();
        });
        LibraryQuery q=LibraryQuery.parse(getIntent().getStringExtra("query"));
        if(!getIntent().hasExtra("query")){q.categoryCover=!getIntent().getBooleanExtra("disableCategoryCover",false);q.mode=mode;q.id=id;q.folder=folderPath==null?"":folderPath;q.filter=filter;q.rule=ruleJson==null?"":ruleJson;}
        q.filename=filename;DisplayOptions.apply(this,q);pager.filter(q);
        findViewById(R.id.subtitle).setOnClickListener(v->DisplayOptions.show(this,this::load));



    }

    private void updateSelection() {
        boolean mode = adapter.isSelectionMode();if(browseUi!=null)browseUi.selecting(mode);
        selectBtn.setText(mode?"完成":"⋮");selectBtn.setTextSize(mode?14:24);selectBtn.setContentDescription(mode?"取消选择":"更多操作");
        selectionBar.setVisibility(mode ? View.VISIBLE : View.GONE);
        TextView heading=findViewById(R.id.title);if(mode)SelectionUi.count(heading,adapter.getSelected().size(),pager==null?0:pager.total);else{heading.setText((titleText==null?"照片":titleText)+" ("+(pager==null?0:pager.total)+")");heading.setContentDescription(null);}
        selectionTop.setVisibility(mode?View.VISIBLE:View.GONE);SelectionUi.enabled(selectionTop,!adapter.getSelected().isEmpty());SelectionUi.enabled((LinearLayout)selectionBar.getChildAt(0),!adapter.getSelected().isEmpty());
        findViewById(R.id.btnSort).setVisibility(mode?View.GONE:View.VISIBLE);selectBtn.setVisibility(mode?View.GONE:View.VISIBLE);
        ((Button)findViewById(R.id.btnBack)).setText(mode?"×":"←");
        findViewById(R.id.btnBack).setContentDescription(mode?"取消选择":"返回");
    }

    @Override public void onBackPressed(){
        if(adapter!=null&&adapter.isSelectionMode()){adapter.setSelectionMode(false);updateSelection();}
        else if(browseUi!=null&&browseUi.expanded())browseUi.toggle();
        else super.onBackPressed();
    }

    private void openViewer(int position) {
        Intent it=new Intent(this,ViewerActivity.class);it.putExtra("query",pager.query.json());it.putExtra("selection",pager.selectionToken);it.putExtra("selectedId",adapter.getItem(position).id);it.putExtra("index",position);startActivity(it);
    }

    private void addToAlbum(List<Long> ids) {AsyncBatch.album(this,ids,this::load);}

    private void tagMedia(List<Long> ids) {AsyncBatch.tag(this,ids,this::load);}

    private void newTagAndApply(List<Long> ids) {AsyncBatch.tag(this,ids,this::load);}

    private void favoriteMedia(List<Long> ids) {BatchMenu.edit(this,ids,"收藏",id->db.setFavorite(id,true),this::load);}

    private void deleteMedia(List<Long> ids) {TrashUi.confirm(this,ids);}

    private void export(List<Long> ids) {MetadataQueue.changed(this);}

    @Override protected void onSaveInstanceState(Bundle out){out.putString("filename",filename);out.putBoolean("filterExpanded",browseUi!=null&&browseUi.expanded());super.onSaveInstanceState(out);}

    @Override protected void onDestroy(){if(pager!=null)pager.close();io.shutdownNow();super.onDestroy();}
}
