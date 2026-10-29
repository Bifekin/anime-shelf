package com.animeshelf.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends BaseGalleryActivity {

    private static final int REQ_MEDIA = 100;

    private AppDatabase db;
    private FrameLayout content;
    private TextView title;
    private int tab;
    private long tagGroup=TagGroups.ALL;
    private TagBrowser tagBrowser;
    private FolderBrowser folderBrowser;
    private int sectionGeneration;
    private String albumSearch="";
    private String folderSearch="",tagSearch="";
    private boolean tagSearchVisible;
    private long[] savedTagSelection;private boolean savedTagSelecting;
    private final android.os.Handler searchHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable refreshSearch=this::loadPhotos;
    private boolean firstResume = true;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SidecarManager sidecar;

    private MediaAdapter photosAdapter;
    private MediaGridView photosGrid;
    private SelectionDrag photosDrag;
    private LinearLayout photoEmpty;
    private int photoTotal;
    private LinearLayout selectionActions;
    private EditText search;
    private LinearLayout selectionBar;
    private TextView selectionCount;
    private String filter = "all";
    private String query = "";
    private int loadSeq;
    private PagedGrid photosPager;
    private final Map<String, TextView> filterChips = new LinkedHashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.prepare(this);
        super.onCreate(savedInstanceState);
        db = AppDatabase.get(this);
        sidecar = new SidecarManager(this, db);
        setContentView(R.layout.activity_main);
        Ui.blueChrome(this,((ViewGroup)findViewById(android.R.id.content)).getChildAt(0));
        content = findViewById(R.id.content);
        title = findViewById(R.id.title);
        findViewById(R.id.btnNavigation).setOnClickListener(v->{if(tagBrowser!=null&&tagBrowser.isSelecting())tagBrowser.cancelSelection();else if(tab==0&&photosAdapter!=null&&photosAdapter.isSelectionMode()){photosAdapter.setSelectionMode(false);updateSelectionBar();}else navigation();});
        toolbarIcon(R.id.btnSearch,"search","搜索",this::searchCurrent);
        toolbarIcon(R.id.btnSort,"sort","排序",this::sortCurrent);
        toolbarIcon(R.id.btnView,"grid","展示方式",this::viewCurrent);
        findViewById(R.id.topBadge).setOnClickListener(v->moreCurrent());
        getWindow().setStatusBarColor(getColor(R.color.toolbar));
        getWindow().getDecorView().setSystemUiVisibility(getWindow().getDecorView().getSystemUiVisibility()&~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        if(savedInstanceState!=null){tagGroup=savedInstanceState.getLong("tagGroup",TagGroups.ALL);filter=savedInstanceState.getString("filter","all");query=savedInstanceState.getString("query","");albumSearch=savedInstanceState.getString("albumSearch","");folderSearch=savedInstanceState.getString("folderSearch","");tagSearch=savedInstanceState.getString("tagSearch","");tagSearchVisible=savedInstanceState.getBoolean("tagSearchVisible");}
        if(savedInstanceState!=null){savedTagSelection=savedInstanceState.getLongArray("tagSelection");savedTagSelecting=savedInstanceState.getBoolean("tagSelecting");}
        showSection(savedInstanceState==null?getIntent().getIntExtra("section",3):savedInstanceState.getInt("tab",3));
    }

    @Override
    protected void onResume() {
        super.onResume();
        MetadataQueue.changed(this);
        if (!firstResume)onFilesChanged();
        firstResume = false;
    }
    @Override protected void onFilesChanged(){if(tab==0&&photosPager!=null)photosPager.refreshVisible(photosGrid);else if(folderBrowser!=null)folderBrowser.reload();else if(tagBrowser!=null)tagBrowser.reload();else showSection(tab);}

    @Override public void onBackPressed(){
        if(tagBrowser!=null&&tagBrowser.isSelecting())tagBrowser.cancelSelection();
        else if(tab==0&&photosAdapter!=null&&photosAdapter.isSelectionMode()){photosAdapter.setSelectionMode(false);updateSelectionBar();}
        else super.onBackPressed();
    }
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);if(intent.hasExtra("section"))showSection(intent.getIntExtra("section",3));}
    private void toolbarIcon(int id,String icon,String label,Runnable action){android.widget.ImageButton b=findViewById(id);b.setImageDrawable(new ToolbarIcons.Icon(icon,android.graphics.Color.WHITE));b.setContentDescription(label);b.setTooltipText(label);b.setOnClickListener(v->action.run());}
    private void searchCurrent(){
        if(tab==2&&tagBrowser!=null){tagBrowser.toggleSearch();return;}if(folderBrowser!=null){folderBrowser.search();return;}
        if(tab==1){Ui.input(this,"搜索相册","相册名称",albumSearch,value->{albumSearch=value;showSection(1);});return;}
        if(search==null)return;boolean show=search.getVisibility()!=View.VISIBLE;search.setVisibility(show?View.VISIBLE:View.GONE);android.view.inputmethod.InputMethodManager keyboard=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
        if(show){search.requestFocus();search.post(()->keyboard.showSoftInput(search,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));}else{keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);search.setText("");}
    }
    private void sortCurrent(){if(tab==0)DisplayOptions.show(this,this::loadPhotos);else if(tab==1)CategoryOrder.show(this,"album",()->showSection(1));else if(tagBrowser!=null)tagBrowser.sort();else if(folderBrowser!=null)folderBrowser.sort();}
    private void viewCurrent(){if(tab==0)DisplayOptions.layout(this,this::loadPhotos);else if(tab==1)new AlertDialog.Builder(this).setTitle("相册展示方式").setSingleChoiceItems(new String[]{"网格视图","列表视图","大缩略图"},getSharedPreferences("display",0).getInt("albumView",0),(d,n)->{getSharedPreferences("display",0).edit().putInt("albumView",n).apply();d.dismiss();showSection(1);}).setNegativeButton("关闭",null).show();else if(tagBrowser!=null)tagBrowser.presentation();else if(folderBrowser!=null)folderBrowser.presentation();}
    private void moreCurrent(){
        if(tab==0&&photosPager!=null){if(photosAdapter.isSelectionMode())BatchMenu.show(this,photosAdapter.getSelectedList(),this::loadPhotos);else BatchMenu.showQuery(this,photosPager.query,this::loadPhotos);}
        else if(tab==1)new AlertDialog.Builder(this).setTitle("相册").setItems(new String[]{"新建普通相册","新建智能相册","管理相册"},(d,n)->{if(n==0)newAlbumDialog(null);else if(n==1)newSmartAlbumDialog();else TagAndAlbumTools.albums(this);}).show();
        else if(tagBrowser!=null)tagBrowser.more();else if(folderBrowser!=null)new AlertDialog.Builder(this).setTitle("文件夹").setItems(new String[]{tab==3?"切换为嵌套文件夹":"切换为全部文件夹","扫描图库","授权图片目录"},(d,n)->{if(n==0)showSection(tab==3?4:3);else if(n==1)importMedia();else requestAllFiles();}).show();
    }
    void showSection(int index){
        if(index<0||index>5)index=3;
        if(folderBrowser!=null)folderSearch=folderBrowser.text;
        if(tagBrowser!=null){tagSearch=tagBrowser.search.getText().toString();tagSearchVisible=tagBrowser.search.getVisibility()==View.VISIBLE;}
        searchHandler.removeCallbacks(refreshSearch);
        tab=index;sectionGeneration++;if(photosPager!=null){photosPager.close();photosPager=null;}content.removeAllViews();filterChips.clear();photosAdapter=null;photosGrid=null;photoEmpty=null;photoTotal=0;search=null;selectionBar=null;selectionCount=null;tagBrowser=null;folderBrowser=null;
        ((TextView)findViewById(R.id.btnNavigation)).setText("☰");findViewById(R.id.btnNavigation).setContentDescription("分类导航");
        findViewById(R.id.btnSearch).setVisibility(index==5?View.GONE:View.VISIBLE);findViewById(R.id.btnSort).setVisibility(index==5?View.GONE:View.VISIBLE);findViewById(R.id.btnView).setVisibility(index==0||index==5?View.GONE:View.VISIBLE);findViewById(R.id.topBadge).setVisibility(index==5?View.GONE:View.VISIBLE);
        title.setText(new String[]{"全部媒体","相册","标签组","文件夹","嵌套文件夹","评分"}[index]);
        if(index==0)showPhotos();else if(index==1)showAlbums();else if(index==2)showTags();else if(index==3||index==4){folderBrowser=new FolderBrowser(this,index==4,folderSearch);content.addView(folderBrowser);}else showRatings();
    }

    // ============================================================
    // Photos
    // ============================================================

    private void showPhotos() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.ink));

        search = new EditText(this);
        search.setHint("搜索文件名 / 标签");
        search.setSingleLine(true);
        search.setText(query);search.setVisibility(query.isEmpty()?View.GONE:View.VISIBLE);
        search.setTextColor(getColor(R.color.text));
        search.setHintTextColor(getColor(R.color.muted));
        search.setTextSize(13);
        search.setBackgroundResource(R.drawable.bg_chip);
        search.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
        searchLp.leftMargin = Ui.dp(this, 16);
        searchLp.rightMargin = Ui.dp(this, 16);
        searchLp.bottomMargin = Ui.dp(this, 6);
        root.addView(search, searchLp);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                query = s.toString();
                searchHandler.removeCallbacks(refreshSearch);searchHandler.postDelayed(refreshSearch,130);
            }
        });

        FrameLayout frame = new FrameLayout(this);
        if("pending".equals(filter))root.addView(MetadataSave.bar(this,this::loadPhotos));
        photosGrid = new MediaGridView(this);
        photosGrid.setMediaColumns(3);
        photosGrid.setHorizontalSpacing(Ui.dp(this, 2));
        photosGrid.setVerticalSpacing(Ui.dp(this, 2));
        photosGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        photosGrid.setPadding(Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2), Ui.dp(this, 2));
        photosGrid.setClipToPadding(false);
        photosAdapter = new MediaAdapter(this);
        photosGrid.setMediaAdapter(photosAdapter);
        photosGrid.setMediaColumns(getSharedPreferences("display",0).getInt("columns",3));
        photosGrid.setOnMediaClickListener(position -> {
            Models.MediaItem item = photosAdapter.getItem(position);
            if (photosAdapter.isSelectionMode()) {
                photosAdapter.toggle(item.id);photosDrag.tapped(position);
                updateSelectionBar();
            } else {
                openViewer(position);
            }
        });
        photosDrag=new SelectionDrag(photosGrid,photosAdapter,this::updateSelectionBar);
        frame.addView(photosGrid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        photoEmpty = new LinearLayout(this);
        photoEmpty.setOrientation(LinearLayout.VERTICAL);
        photoEmpty.setGravity(Gravity.CENTER);
        photoEmpty.setPadding(Ui.dp(this, 32), Ui.dp(this, 32), Ui.dp(this, 32), Ui.dp(this, 32));
        TextView emptyTitle = Ui.title(this, "还没有照片", 18);
        emptyTitle.setGravity(Gravity.CENTER);
        photoEmpty.addView(emptyTitle);
        TextView emptyHint = Ui.muted(this, "导入手机图库后，在这里浏览和整理\n不联网、不上传、无广告");
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 14));
        photoEmpty.addView(emptyHint);
        Button emptyImport = Ui.button(this, "导入手机图库");
        emptyImport.setOnClickListener(v -> importMedia());
        photoEmpty.addView(emptyImport);
        photoEmpty.setVisibility(View.GONE);
        frame.addView(photoEmpty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(frame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        selectionBar = new LinearLayout(this);
        selectionBar.setOrientation(LinearLayout.HORIZONTAL);
        selectionBar.setGravity(Gravity.CENTER_VERTICAL);
        selectionBar.setBackgroundColor(getColor(R.color.surface));
        selectionBar.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        selectionBar.setVisibility(View.GONE);
        selectionCount = Ui.muted(this, "已选 0");
        selectionCount.setTextColor(getColor(R.color.accent));
        selectionBar.addView(selectionCount);
        HorizontalScrollView actionScroll=new HorizontalScrollView(this);actionScroll.setHorizontalScrollBarEnabled(false);selectionActions=new LinearLayout(this);selectionActions.setOrientation(LinearLayout.HORIZONTAL);actionScroll.addView(selectionActions);selectionBar.addView(actionScroll,new LinearLayout.LayoutParams(0,Ui.dp(this,48),1));
        addSelectionButton("相册", () -> addToAlbum(photosAdapter.getSelectedList()));
        addSelectionButton("标签", () -> tagMedia(photosAdapter.getSelectedList()));
        addSelectionButton("全选", () -> photosPager.selectAll());
        addSelectionButton("更多", () -> BatchMenu.show(this,photosAdapter.getSelectedList(),this::loadPhotos));
        addSelectionButton("收藏", () -> favoriteMedia(photosAdapter.getSelectedList()));
        addSelectionButton("删除", () -> deleteMedia(photosAdapter.getSelectedList()));
        Button cancel=Ui.button(this,"取消");cancel.setOnClickListener(v->{photosAdapter.setSelectionMode(false);updateSelectionBar();});selectionBar.addView(cancel,new LinearLayout.LayoutParams(Ui.dp(this,52),Ui.dp(this,48)));
        root.addView(selectionBar);

        content.addView(root);
        loadPhotos();
    }

    private void addChip(LinearLayout parent, String key, String label) {
        TextView chip = Ui.chip(this, label, key.equals(filter));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 32));
        lp.rightMargin = Ui.dp(this, 6);
        parent.addView(chip, lp);
        filterChips.put(key, chip);
        chip.setOnClickListener(v -> {
            filter = key;
            for (Map.Entry<String, TextView> e : filterChips.entrySet()) {
                boolean selected = e.getKey().equals(filter);
                e.getValue().setBackgroundResource(selected
                        ? R.drawable.bg_chip_selected : R.drawable.bg_chip);
                e.getValue().setTextColor(getColor(selected ? R.color.ink : R.color.text));
            }
            loadPhotos();
        });
    }

    private void addSelectionButton(String text, Runnable action) {
        Button b = Ui.button(this, text);
        b.setTextSize(11);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 48));
        lp.leftMargin = Ui.dp(this, 4);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> action.run());
        selectionActions.addView(b);
    }

    private void loadPhotos() {
        if(photosGrid==null)return;
        if(photosPager==null)photosPager=new PagedGrid(this,photosGrid,photosAdapter,count->{
            photoTotal=count;
            photoEmpty.setVisibility(count==0?View.VISIBLE:View.GONE);
            photosGrid.setVisibility(count==0?View.GONE:View.VISIBLE);updateSelectionBar();
        });
        LibraryQuery q=new LibraryQuery();q.filter=filter;q.text=query;
        DisplayOptions.apply(this,q);photosPager.load(q);
        title.setOnLongClickListener(v->{BatchMenu.showQuery(this,photosPager.query,this::loadPhotos);return true;});
    }

    private void updateSelectionBar() {
        if (photosAdapter == null || selectionBar == null) return;
        boolean mode = photosAdapter.isSelectionMode();
        selectionBar.setVisibility(mode ? View.VISIBLE : View.GONE);
        if (mode) selectionCount.setText("已选 " + photosAdapter.getSelected().size());
        String label="favorites".equals(filter)?"收藏夹":"videos".equals(filter)?"视频":"untagged".equals(filter)?"无标签":"rated".equals(filter)?"已评分":"offline".equals(filter)?"离线媒体":"pending".equals(filter)?"更新元数据":"trash".equals(filter)?"回收站":"全部媒体";
        title.setText(mode?"已选 "+photosAdapter.getSelected().size():label+" · "+photoTotal);((TextView)findViewById(R.id.btnNavigation)).setText(mode?"×":"☰");
        findViewById(R.id.btnNavigation).setContentDescription(mode?"取消选择":"分类导航");
        if (mode && photosAdapter.getSelected().isEmpty()) {
            // keep bar visible so user can cancel
        }
    }

    private void openViewer(int position) {
        Intent it=new Intent(this,ViewerActivity.class);
        it.putExtra("query",photosPager.query.json());it.putExtra("selection",photosPager.selectionToken);it.putExtra("selectedId",photosAdapter.getItem(position).id);it.putExtra("index",position);startActivity(it);
    }

    // ============================================================
    // Albums
    // ============================================================

    private void showAlbums(){
        FrameLayout frame=new FrameLayout(this);GridView grid=new GridView(this);int mode=getSharedPreferences("display",0).getInt("albumView",0);grid.setNumColumns(mode==0?2:1);grid.setHorizontalSpacing(Ui.dp(this,2));grid.setVerticalSpacing(Ui.dp(this,2));grid.setPadding(Ui.dp(this,2),Ui.dp(this,2),Ui.dp(this,2),Ui.dp(this,2));grid.setClipToPadding(false);AlbumAdapter adapter=new AlbumAdapter(this,db);adapter.presentation(mode);grid.setAdapter(adapter);frame.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        TextView empty=Ui.muted(this,albumSearch.isEmpty()?"还没有相册\n从右上角菜单新建普通相册或智能相册":"没有找到匹配的相册\n点搜索图标更改条件");empty.setGravity(Gravity.CENTER);frame.addView(empty,new FrameLayout.LayoutParams(-1,-1));content.addView(frame);int token=sectionGeneration;String text=albumSearch.toLowerCase(Locale.ROOT);
        grid.setOnItemClickListener((parent,v,position,id)->openAlbum(adapter.getItem(position)));grid.setOnItemLongClickListener((parent,v,position,id)->{albumMenu(adapter.getItem(position));return true;});
        TaskUi.worker.execute(()->{try{List<Models.Album> ordered=db.getAlbums();CategoryOrder.albums(this,ordered);List<Models.Album> rows=Models.flattenAlbums(ordered);rows.removeIf(a->!a.name.toLowerCase(Locale.ROOT).contains(text));for(Models.Album album:rows)album.coverUri=db.getAlbumCoverUri(album.id);
            runOnUiThread(()->{if(isFinishing()||sectionGeneration!=token)return;adapter.setItems(rows);empty.setVisibility(rows.isEmpty()?View.VISIBLE:View.GONE);grid.setVisibility(rows.isEmpty()?View.GONE:View.VISIBLE);});
        }catch(Exception e){runOnUiThread(()->Ui.toast(this,SidecarManager.message(e)));}});
    }

    private void openAlbum(Models.Album a) {
        Intent it = new Intent(this, GalleryActivity.class);
        it.putExtra("mode", a.smart ? "smart" : "album");
        it.putExtra("id", a.id);
        it.putExtra("title", a.name);
        it.putExtra("rule", a.ruleJson);
        startActivity(it);
    }

    private void newAlbumDialog(Long parentId) {
        Ui.input(this, "新建相册", "相册名", "", name -> {
            if (name.isEmpty()) return;
            long id = db.createAlbum(name, parentId, false, null);
            if (id > 0) {
                Ui.toast(this, "已创建");
                showSection(1);
            }
        });
    }

    private void newSmartAlbumDialog() {
        startActivity(new Intent(this, SmartAlbumActivity.class));
    }

    private void albumMenu(Models.Album a) {
        String[] items = a.smart
                ? new String[]{"打开", "重命名", "编辑规则", "删除"}
                : new String[]{"打开", "重命名", "添加子相册", "删除"};
        new AlertDialog.Builder(this)
                .setTitle(a.name)
                .setItems(items, (d, which) -> {
                    if (which == 0) openAlbum(a);
                    else if (which == 1) Ui.input(this, "重命名相册", "相册名", a.name, name -> {
                        if (!name.isEmpty()) {
                            db.renameAlbum(a.id, name);
                            showSection(1);
                        }
                    });
                    else if (which == 2) {
                        if (a.smart) {
                            Intent it = new Intent(this, SmartAlbumActivity.class);
                            it.putExtra("albumId", a.id);
                            it.putExtra("name", a.name);
                            it.putExtra("rule", a.ruleJson);
                            startActivity(it);
                        } else {
                            newAlbumDialog(a.id);
                        }
                    } else Ui.confirm(this, "删除相册", "只删除相册关系，不删除图片。子相册会移到上一级。", () -> {
                        db.deleteAlbum(a.id);
                        showSection(1);
                    });
                })
                .show();
    }

    // ============================================================
    // Tags
    // ============================================================

    private void showTags(){tagBrowser=new TagBrowser(this,db,tagGroup,tagSearch,tagSearchVisible,id->tagGroup=id);tagBrowser.selectionChanged=()->{
        boolean selecting=tagBrowser.isSelecting();title.setText(selecting?"已选 "+tagBrowser.adapter.selected.size()+" 个标签":"标签组");TextView nav=findViewById(R.id.btnNavigation);nav.setText(selecting?"×":"☰");nav.setContentDescription(selecting?"取消标签选择":"分类导航");
    };tagBrowser.restoreSelection(savedTagSelecting,savedTagSelection);savedTagSelecting=false;savedTagSelection=null;content.addView(tagBrowser);}

    private int selectedNavigation(){
        if(tab==1)return NavigationMenu.ALBUMS;if(tab==2)return NavigationMenu.TAGS;if(tab==3)return NavigationMenu.FOLDERS;if(tab==4)return NavigationMenu.NESTED;if(tab==5)return NavigationMenu.RATINGS;
        switch(filter){case "favorites":return NavigationMenu.FAVORITES;case "videos":return NavigationMenu.VIDEOS;case "untagged":return NavigationMenu.UNTAGGED;case "offline":return NavigationMenu.OFFLINE;case "pending":return NavigationMenu.PENDING;case "trash":return NavigationMenu.TRASH;default:return NavigationMenu.ALL;}
    }
    private void navigation(){NavigationMenu.show(this,selectedNavigation(),this::navigate);}
    void navigate(int index){
        query="";
        if(index==NavigationMenu.ALBUMS)showSection(1);else if(index==NavigationMenu.FOLDERS)showSection(3);else if(index==NavigationMenu.NESTED)showSection(4);else if(index==NavigationMenu.TAGS)showSection(2);else if(index==NavigationMenu.RATINGS)showSection(5);
        else if(index==NavigationMenu.BOOKMARKS)startActivity(new Intent(this,ToolsActivity.class).putExtra("bookmarks",true));else if(index==NavigationMenu.SETTINGS)startActivity(new Intent(this,ToolsActivity.class));else if(index==NavigationMenu.IMPORT)importMedia();
        else{switch(index){case NavigationMenu.FAVORITES:filter="favorites";break;case NavigationMenu.VIDEOS:filter="videos";break;case NavigationMenu.UNTAGGED:filter="untagged";break;case NavigationMenu.OFFLINE:filter="offline";break;case NavigationMenu.PENDING:filter="pending";break;case NavigationMenu.TRASH:filter="trash";break;default:filter="all";}showSection(0);if(index==NavigationMenu.SEARCH)searchCurrent();}
    }
    private void showRatings(){
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);content.addView(root);int token=sectionGeneration;
        TaskUi.worker.execute(()->{int[] counts=new int[6];for(int i=0;i<6;i++){SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("rating","eq",""+i));LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=r.toJson();counts[i]=q.count(db);}runOnUiThread(()->{if(isFinishing()||sectionGeneration!=token)return;for(int i=5;i>=0;i--){final int rating=i;LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(Ui.dp(this,20),0,Ui.dp(this,20),0);TextView label=Ui.muted(this,i==0?"未评分":"★".repeat(i));label.setTextSize(20);label.setTextColor(i==0?getColor(R.color.text):0xffffd54f);row.addView(label,new LinearLayout.LayoutParams(0,-2,1));TextView count=Ui.muted(this,""+counts[i]);count.setTextSize(15);row.addView(count);root.addView(row,new LinearLayout.LayoutParams(-1,Ui.dp(this,64)));row.setOnClickListener(v->{SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("rating","eq",""+rating));LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=r.toJson();startActivity(new Intent(this,GalleryActivity.class).putExtra("query",q.json()).putExtra("title",rating==0?"未评分":rating+" 星"));});}});});
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle("关于次元相册")
                .setMessage("这是一个本地优先的动漫图库管理器：\n\n" +
                        "· 照片/视频、树形相册、标签组、评分/收藏、智能相册\n" +
                        "· 附带资料导入、标签模板与人工标注\n" +
                        "· 所有数据在本机 SQLite，不上传、不登录、无广告\n" +
                        "· 标签/评分/收藏写入同名 .xmp 侧车，不改原图，兼容 F-Stop\n" +
                        "· 侧车默认 foo.xmp（F-Stop sidecarFilenameFormat=1），也兼容 foo.jpg.xmp\n" +
                        "· 支持规则、标签模板和附带数据导入\n\n" +
                        "标签示例：横图/竖图/长图、高饱和/低饱和、黑白、线稿、白底、粉色调、像素风、截图、壁纸、漫画、插画……")
                .setPositiveButton("知道了", null)
                .show();
    }

    // ============================================================
    // Import / suggestions
    // ============================================================

    private void importMedia() {
        if (hasMediaPermission()) {
            startScan();
        } else {
            requestPermissions(neededPermissions(), REQ_MEDIA);
        }
    }

    private boolean hasMediaPermission() {
        if(StorageAccess.allFilesAccess())return true;
        if(Build.VERSION.SDK_INT>=34 && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)==PackageManager.PERMISSION_GRANTED)return true;
        if (Build.VERSION.SDK_INT >= 33) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private String[] neededPermissions() {
        if(Build.VERSION.SDK_INT>=34)return new String[]{Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MEDIA) {
            if (hasMediaPermission()) startScan();
            else Ui.toast(this, "没有读取权限，无法导入");
        }
    }

    private void startScan() {
        ScanService.begin(this);
        Ui.toast(this,"扫描已在后台开始，可继续浏览，进度见通知或工具");
    }

    // ============================================================
    // Batch actions
    // ============================================================

    private void addToAlbum(List<Long> ids) {AsyncBatch.album(this,ids,this::loadPhotos);}

    private void tagMedia(List<Long> ids) {AsyncBatch.tag(this,ids,this::loadPhotos);}

    private void newTagAndApply(List<Long> ids) {AsyncBatch.tag(this,ids,this::loadPhotos);}

    private void favoriteMedia(List<Long> ids) {BatchMenu.edit(this,ids,"收藏",id->db.setFavorite(id,true),this::loadPhotos);}

    private void export(List<Long> ids) {MetadataQueue.changed(this);}

    private void requestAllFiles() {
        Intent it=new Intent(this,ToolsActivity.class);it.putExtra("grant",true);startActivity(it);
    }

    private void exportAll() {
        TaskUi.run(this,"导出全部元数据",p->{
            SQLiteExport.enqueue(db);MetadataQueue.changed(this);
            return "已加入保存队列；请保持目录授权。可在工具中查看失败与冲突，图片不受影响。";
        },null);
    }

    private void deleteMedia(List<Long> ids) {TrashUi.confirm(this,ids);}

    @Override protected void onSaveInstanceState(Bundle out){out.putInt("tab",tab);out.putLong("tagGroup",tagGroup);out.putString("filter",filter);out.putString("query",query);out.putString("albumSearch",albumSearch);out.putString("folderSearch",folderBrowser==null?folderSearch:folderBrowser.text);out.putString("tagSearch",tagBrowser==null?tagSearch:tagBrowser.search.getText().toString());out.putBoolean("tagSearchVisible",tagBrowser==null?tagSearchVisible:tagBrowser.search.getVisibility()==View.VISIBLE);if(tagBrowser!=null){out.putBoolean("tagSelecting",tagBrowser.isSelecting());out.putLongArray("tagSelection",tagBrowser.selectedIds());}super.onSaveInstanceState(out);}
    @Override protected void onDestroy(){searchHandler.removeCallbacks(refreshSearch);if(photosPager!=null)photosPager.close();io.shutdownNow();super.onDestroy();}
}
