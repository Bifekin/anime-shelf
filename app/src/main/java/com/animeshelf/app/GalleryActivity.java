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
    private PagedGrid pager;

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
                adapter.toggle(adapter.getItem(position).id);drag.tapped(position);
                updateSelection();
            } else {
                openViewer(position);
            }
        });
        drag=new SelectionDrag(grid,adapter,this::updateSelection);

        selectBtn.setOnClickListener(v->{if(adapter.isSelectionMode()){adapter.setSelectionMode(false);updateSelection();}else new AlertDialog.Builder(this).setTitle(titleText).setItems(new String[]{"选择图片","全选","排序与显示","对全部结果批量操作"},(d,n)->{if(n==0){adapter.setSelectionMode(true);updateSelection();}else if(n==1)pager.selectAll();else if(n==2)DisplayOptions.show(this,this::load);else BatchMenu.showQuery(this,pager.query,this::load);}).show();});
        android.widget.ImageButton sort=findViewById(R.id.btnSort);sort.setImageDrawable(new ToolbarIcons.Icon("sort",android.graphics.Color.WHITE));sort.setOnClickListener(v->DisplayOptions.show(this,this::load));getWindow().setStatusBarColor(getColor(R.color.toolbar));

        findViewById(R.id.btnAddAlbum).setOnClickListener(v -> addToAlbum(adapter.getSelectedList()));
        findViewById(R.id.btnTag).setOnClickListener(v -> tagMedia(adapter.getSelectedList()));
        findViewById(R.id.btnFav).setOnClickListener(v -> BatchMenu.show(this,adapter.getSelectedList(),this::load));
        findViewById(R.id.btnDelete).setOnClickListener(v -> deleteMedia(adapter.getSelectedList()));
        findViewById(R.id.btnCancel).setOnClickListener(v -> {
            adapter.setSelectionMode(false);
            selectBtn.setText("⋮");
            updateSelection();
        });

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
                it.putExtra("folderPath", f.path);
                it.putExtra("title", f.name);
                startActivity(it);
            });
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
            row.addView(chip);
        }
    }

    private void load() {
        if(pager==null)pager=new PagedGrid(this,grid,adapter,count->{
            ((TextView)findViewById(R.id.subtitle)).setText(count+" 个媒体");
            empty.setVisibility(count==0?View.VISIBLE:View.GONE);grid.setVisibility(count==0?View.GONE:View.VISIBLE);updateSelection();
        });
        LibraryQuery q=LibraryQuery.parse(getIntent().getStringExtra("query"));
        if(!getIntent().hasExtra("query")){q.mode=mode;q.id=id;q.folder=folderPath==null?"":folderPath;q.filter=filter;q.rule=ruleJson==null?"":ruleJson;}
        View oldBar=findViewById(R.id.metadataSaveBar);if(oldBar!=null)((ViewGroup)oldBar.getParent()).removeView(oldBar);
        if("pending".equals(q.filter)){LinearLayout bar=MetadataSave.bar(this,this::load);bar.setId(R.id.metadataSaveBar);((LinearLayout)((ViewGroup)findViewById(android.R.id.content)).getChildAt(0)).addView(bar,1);}
        DisplayOptions.apply(this,q);pager.load(q);
        findViewById(R.id.subtitle).setOnClickListener(v->DisplayOptions.show(this,this::load));
        findViewById(R.id.btnSelect).setOnLongClickListener(v->{pager.selectAll();return true;});
        findViewById(R.id.selCount).setOnClickListener(v->BatchMenu.show(this,adapter.getSelectedList(),this::load));
        findViewById(R.id.title).setOnLongClickListener(v->{if(pager!=null)BatchMenu.showQuery(this,pager.query,this::load);return true;});
    }

    private void updateSelection() {
        boolean mode = adapter.isSelectionMode();
        selectBtn.setText(mode?"完成":"⋮");selectBtn.setTextSize(mode?14:24);selectBtn.setContentDescription(mode?"取消选择":"更多操作");
        selectionBar.setVisibility(mode ? View.VISIBLE : View.GONE);
        selCount.setText("已选 " + adapter.getSelected().size());
        findViewById(R.id.btnBack).setContentDescription(mode?"取消选择":"返回");
    }

    @Override public void onBackPressed(){
        if(adapter!=null&&adapter.isSelectionMode()){adapter.setSelectionMode(false);updateSelection();}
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

    @Override protected void onDestroy(){if(pager!=null)pager.close();io.shutdownNow();super.onDestroy();}
}
