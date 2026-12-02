package com.animeshelf.app.imagesearch;

import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.AbsListView;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.BuildConfig;
import com.animeshelf.app.DisplayOptions;
import com.animeshelf.app.FolderBrowser;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.MediaBrowseUi;
import com.animeshelf.app.Models;
import com.animeshelf.app.SettingsUi;
import com.animeshelf.app.TagUi;
import com.animeshelf.app.ToolbarIcons;
import com.animeshelf.app.Ui;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ImageSearchPickerActivity extends BaseGalleryActivity {
    public static final String IMAGE_ID="imageSearchSource";
    private static final int PAGE=96;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private FolderBrowser folders;
    private FrameLayout pictures;
    private ImageSearchGrid grid;
    private TextView title,empty;
    private ImageButton search;
    private MediaBrowseUi browse;
    private String folder,folderName,folderSearch="",filename="";
    private boolean foldersExpanded,loading,more;
    private int generation;

    @Override protected void onCreate(Bundle saved) {
        Ui.prepare(this);
        super.onCreate(saved);
        if (!BuildConfig.IMAGE_SEARCH) { finish(); return; }
        if (saved!=null) {
            folder=saved.getString("folder");
            folderName=saved.getString("folderName");
            folderSearch=saved.getString("folderSearch","");
            filename=saved.getString("filename","");
            foldersExpanded=saved.getBoolean("foldersExpanded");
        }
        LinearLayout root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        LinearLayout toolbar=SettingsUi.toolbar(this,"选择查询图片");
        toolbar.getChildAt(0).setOnClickListener(view->onBackPressed());
        title=(TextView)toolbar.getChildAt(1);
        search=ToolbarIcons.button(this,"search","搜索文件夹",()->{});
        toolbar.addView(search);
        root.addView(toolbar);

        folders=new FolderBrowser(this,false,folderSearch,node->{
            foldersExpanded=browse.expanded();
            folder=node.path;
            folderName=node.name;
            filename="";
            showCurrent(false);
        });
        root.addView(folders,new LinearLayout.LayoutParams(-1,0,1));
        pictures=new FrameLayout(this);
        grid=new ImageSearchGrid(this);
        grid.setOnItemClickListener((parent,tile,position,id)->{
            if (position<0||position>=grid.images.getCount()) return;
            setResult(RESULT_OK,new Intent().putExtra(IMAGE_ID,grid.images.getItemId(position)));
            finish();
        });
        grid.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView parent,int state) {}
            @Override public void onScroll(AbsListView parent,int first,int visible,int count) {
                if (visible>0 && count-first-visible<=grid.getNumColumns()*2) loadMore();
            }
        });
        pictures.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        empty=SettingsUi.note(this,"正在读取图片…");
        empty.setGravity(Gravity.CENTER);
        pictures.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        root.addView(pictures,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        SettingsUi.chrome(this,root);
        showCurrent(saved!=null&&saved.getBoolean("expanded"));
    }

    private void showCurrent(boolean expanded) {
        generation++;
        loading=false;
        more=false;
        if (browse!=null) browse.close();
        boolean showFolders=folder==null;
        folders.setVisibility(showFolders?View.VISIBLE:View.GONE);
        pictures.setVisibility(showFolders?View.GONE:View.VISIBLE);
        title.setText(showFolders?"选择查询图片":folderName);
        if (showFolders) {
            browse=new MediaBrowseUi(this,title,search,folderSearch,expanded,"文件夹","搜索文件夹名称或路径",text->{
                folderSearch=text;
                folders.setSearch(text);
            });
        } else {
            browse=new MediaBrowseUi(this,title,search,filename,expanded,text->{
                filename=text;
                reloadImages();
            });
            reloadImages();
        }
    }

    private void reloadImages() {
        generation++;
        loading=false;
        more=true;
        grid.images.setItems(java.util.Collections.emptyList());
        empty.setVisibility(View.VISIBLE);
        empty.setText("正在读取图片…");
        loadMore();
    }

    private void loadMore() {
        if (folder==null||loading||!more||isFinishing()) return;
        loading=true;
        int request=generation,offset=grid.images.getCount();
        LibraryQuery query=new LibraryQuery();
        query.mode="folder";
        query.filter="images";
        query.folder=folder;
        query.filename=filename;
        DisplayOptions.apply(this,query);
        worker.execute(()->{
            try {
                List<Models.MediaItem> page=query.page(AppDatabase.get(this),offset,PAGE);
                runOnUiThread(()->{
                    if (request!=generation||isDestroyed()||isFinishing()) return;
                    more=page.size()==PAGE;
                    loading=false;
                    grid.images.append(page);
                    boolean noImages=grid.images.getCount()==0;
                    empty.setVisibility(noImages?View.VISIBLE:View.GONE);
                    if (noImages) empty.setText(query.filename.isEmpty()?"此文件夹没有可选图片":"没有匹配的图片");
                });
            } catch (RuntimeException error) {
                runOnUiThread(()->{
                    if (request!=generation||isDestroyed()||isFinishing()) return;
                    more=false;
                    loading=false;
                    if (offset==0) empty.setText("无法读取此文件夹");
                    else Ui.toast(this,"无法加载更多图片");
                });
            }
        });
    }

    @Override protected void onFilesChanged() {
        if (folder==null) folders.reload(); else reloadImages();
    }

    @Override public void onBackPressed() {
        if (browse!=null&&browse.expanded()) { browse.toggle(); return; }
        if (folder==null) { super.onBackPressed(); return; }
        folder=null;
        showCurrent(foldersExpanded);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("folder",folder);
        out.putString("folderName",folderName);
        out.putString("folderSearch",folderSearch);
        out.putString("filename",filename);
        out.putBoolean("foldersExpanded",foldersExpanded);
        out.putBoolean("expanded",browse!=null&&browse.expanded());
    }

    @Override protected void onDestroy() {
        generation++;
        worker.shutdownNow();
        super.onDestroy();
    }
}
