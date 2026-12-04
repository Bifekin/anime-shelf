package com.animeshelf.app.imagesearch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import com.animeshelf.app.AssistActivity;
import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.BuildConfig;
import com.animeshelf.app.GalleryActivity;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.MediaAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;
import com.animeshelf.app.ModelTasks;
import com.animeshelf.app.ModelTasksActivity;
import com.animeshelf.app.Models;
import com.animeshelf.app.PagedGrid;
import com.animeshelf.app.SettingsUi;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.TagUi;
import com.animeshelf.app.ToolbarIcons;
import com.animeshelf.app.Ui;
import com.animeshelf.app.ViewerActivity;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shows the published groups in the same scrolling grid as the library. */
public final class SimilarImagesActivity extends BaseGalleryActivity {
    private static final int IMPORT_DINO=701, IMPORT_SSCD=702;
    private static final String CHANGED=".SIMILAR_IMAGES_CHANGED", PATHS="showSimilarPaths";
    private static final ExecutorService searchWorker=Executors.newSingleThreadExecutor();
    private static volatile boolean running,stopping;
    private static volatile String message;
    private static volatile SimilarImageClusters.Progress progress;

    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private final LibraryQuery scope=new LibraryQuery();
    private SimilarImageClusters clusters;
    private SimilarImageClusters.Status saved;
    private MediaRecyclerView grid;
    private MediaAdapter adapter;
    private PagedGrid pager;
    private ImageButton more;
    private TextView status,empty;
    private String resultError;
    private volatile int request;
    private boolean active,resultsLoaded,indexReloadScheduled;

    private final Runnable reloadAfterIndexChange=()->{indexReloadScheduled=false;reload(false);};
    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if((getPackageName()+CHANGED).equals(intent.getAction())){
                renderStatus();
                if(!running)reload(true);
            }else if(!running&&!indexReloadScheduled){
                indexReloadScheduled=true;
                status.postDelayed(reloadAfterIndexChange,1000);
            }
        }
    };

    @Override protected void onCreate(Bundle savedState){
        Ui.prepare(this);
        super.onCreate(savedState);
        if(!BuildConfig.IMAGE_SEARCH){finish();return;}
        clusters=new SimilarImageClusters(this);
        LinearLayout root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,"查找相似图像");
        more=ToolbarIcons.button(this,"more","相似图像选项",this::showMenu);
        more.setImageDrawable(new ToolbarIcons.Icon("more",android.graphics.Color.WHITE));
        bar.addView(more,new LinearLayout.LayoutParams(dp(48),-1));
        root.addView(bar);

        status=Ui.muted(this,"正在载入分组…");
        status.setTextSize(12);
        status.setPadding(dp(10),dp(4),dp(10),dp(4));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);

        FrameLayout results=new FrameLayout(this);
        root.addView(results,new LinearLayout.LayoutParams(-1,0,1));
        grid=new MediaRecyclerView(this);
        grid.setPadding(dp(2),0,dp(2),dp(2));
        adapter=new MediaAdapter(this);
        grid.setMediaAdapter(adapter);
        presentation();
        grid.setOnGroupLongClickListener((key,view)->openGroup(Long.parseLong(key)));
        grid.setOnMediaClickListener(position->openImage(adapter.getItem(position)));
        results.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        empty=SettingsUi.note(this,"正在载入分组…");
        empty.setGravity(Gravity.CENTER);
        results.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        setContentView(root);
        SettingsUi.chrome(this,root);

        pager=new PagedGrid(this,grid,adapter,count->{
            if(!pager.ready())return;
            resultsLoaded=true;
            resultError=null;
            renderStatus();
        });
        pager.onLoadError(error->{
            resultsLoaded=true;
            resultError="无法读取分组 · "+SidecarManager.message(error);
            renderStatus();
        });
    }

    private int dp(int value){return Ui.dp(this,value);}

    @Override protected void onStart(){
        super.onStart();
        if(clusters==null)return;
        active=true;
        IntentFilter filter=new IntentFilter(getPackageName()+CHANGED);
        filter.addAction(getPackageName()+ModelTasks.CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(changes,filter,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(changes,filter);
        renderStatus();
        reload(true);
    }

    @Override protected void onStop(){
        if(active){
            active=false;
            request++;
            status.removeCallbacks(reloadAfterIndexChange);
            indexReloadScheduled=false;
            unregisterReceiver(changes);
        }
        super.onStop();
    }

    @Override protected void onDestroy(){
        if(pager!=null)pager.close();
        reader.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onFilesChanged(){reload(true);}

    private void reload(boolean results){
        if(!active||isDestroyed())return;
        if(results){
            if(pager.ready())pager.refreshVisible(grid);
            else pager.load(SimilarImageClusters.gridQuery());
        }
        int generation=++request;
        reader.execute(()->{
            if(generation!=request)return;
            try{
                SimilarImageClusters.Status model=clusters.status();
                runOnUiThread(()->{
                    if(!active||isDestroyed()||generation!=request)return;
                    saved=model;
                    renderStatus();
                });
            }catch(RuntimeException error){
                runOnUiThread(()->{
                    if(active&&generation==request)status.setText("无法读取索引 · "+SidecarManager.message(error));
                });
            }
        });
    }

    private void renderStatus(){
        var current=progress;
        ImageSearchService.Progress indexing=ImageSearchService.progress();
        String detail;
        if(indexing!=null&&indexing.scope().equals(scope.json()))detail=indexing.summary(this);
        else detail=saved==null?"正在读取索引…":"已索引 "+saved.coverage().ready()+" / "+saved.coverage().total()+" 张";
        if(resultsLoaded&&resultError==null)detail+=" · "+grid.sectionCount()+" 组相似图像";
        if(running){
            if(stopping)detail+="\n正在停止查找…";
            else if(current==null)detail+="\n正在准备查找…";
            else if(current.saving())detail+="\n正在保存分组…";
            else detail+="\n正在比对 "+current.compared()+" / "+current.total()+" 张";
        }else if(message!=null)detail+="\n"+message;
        status.setText(detail);
        boolean hasImages=adapter.getCount()>0;
        grid.setVisibility(hasImages?View.VISIBLE:View.GONE);
        empty.setVisibility(hasImages?View.GONE:View.VISIBLE);
        if(resultError!=null)empty.setText(resultError);
        else if(!resultsLoaded)empty.setText("正在载入分组…");
        else if(running)empty.setText("查找完成后将在这里显示分组");
        else if(saved==null)empty.setText("正在读取索引…");
        else if(saved.coverage().total()==0)empty.setText("图库暂无可比对的图片");
        else if(saved.coverage().ready()==0)empty.setText("从右上角菜单补建索引后即可查找");
        else if(saved.compared()==0)empty.setText("从右上角菜单开始查找");
        else empty.setText("没有找到符合条件的相似图像");
    }

    public PopupMenu showMenu(){
        PopupMenu menu=new PopupMenu(this,more);
        var display=getSharedPreferences("display",0);
        menu.getMenu().add(0,1,0,"显示文件名称").setCheckable(true)
                .setChecked(display.getBoolean("showFilenames",false)).setOnMenuItemClickListener(item->{
                    display.edit().putBoolean("showFilenames",!item.isChecked()).apply();
                    presentation();
                    return true;
                });
        menu.getMenu().add(0,2,1,"显示简短图片路径").setCheckable(true)
                .setChecked(display.getBoolean(PATHS,false)).setOnMenuItemClickListener(item->{
                    display.edit().putBoolean(PATHS,!item.isChecked()).apply();
                    presentation();
                    return true;
                });
        menu.getMenu().add(0,3,2,running?(stopping?"正在停止…":"停止查找"):saved!=null&&saved.compared()>0?"刷新分组":"开始查找")
                .setEnabled(running?!stopping:saved!=null&&saved.coverage().ready()>0)
                .setOnMenuItemClickListener(item->{refresh();return true;});
        menu.getMenu().add(0,4,3,ImageSearchService.running()?"查看索引任务":"补建索引")
                .setEnabled(ImageSearchService.running()||saved!=null&&saved.coverage().total()>saved.coverage().ready())
                .setOnMenuItemClickListener(item->{prepareIndex();return true;});
        menu.show();
        return menu;
    }

    private void presentation(){
        adapter.showShortPaths(getSharedPreferences("display",0).getBoolean(PATHS,false));
        grid.refreshPresentation();
    }

    private void prepareIndex(){
        if(ImageSearchService.running()){
            startActivity(new Intent(this,ModelTasksActivity.class));
            return;
        }
        ImageSearchActivity.prepareModel(this,scope,model->startActivityForResult(AssistActivity.importIntent(),
                model==ImageSearchModel.Kind.DINO?IMPORT_DINO:IMPORT_SSCD));
    }

    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if((request==IMPORT_DINO||request==IMPORT_SSCD)&&result==RESULT_OK&&data!=null&&data.getData()!=null)
            ImageSearchService.launch(this,scope,request==IMPORT_DINO?ImageSearchModel.Kind.DINO:ImageSearchModel.Kind.SSCD,data.getData());
    }

    private void refresh(){
        if(running){
            stopping=true;
            renderStatus();
            return;
        }
        Context app=getApplicationContext();
        running=true;
        stopping=false;
        message=null;
        progress=null;
        renderStatus();
        searchWorker.execute(()->{
            long[] notified={0};
            SimilarImageClusters store=new SimilarImageClusters(app);
            boolean complete=false;
            try{
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                store.refresh(()->stopping,update->{
                    boolean first=progress==null;
                    progress=update;
                    long now=SystemClock.elapsedRealtime();
                    if(first||update.saving()||now-notified[0]>=450){notifyChanged(app);notified[0]=now;}
                });
                complete=true;
            }catch(InterruptedException cancelled){
                message="查找已停止，仍可浏览上次完成的分组";
            }catch(Exception error){
                message="查找失败 · "+SidecarManager.message(error);
            }finally{
                stopping=false;
                running=false;
                progress=null;
                notifyChanged(app);
            }
            if(complete)store.removeLegacyPairs();
        });
    }

    private static void notifyChanged(Context context){
        context.sendBroadcast(new Intent(context.getPackageName()+CHANGED).setPackage(context.getPackageName()));
    }

    private void openGroup(long leader){
        startActivity(new Intent(this,GalleryActivity.class).putExtra("query",SimilarImageClusters.groupQuery(leader).json())
                .putExtra("title","本组相似图像"));
    }

    private void openImage(Models.MediaItem media){
        startActivity(new Intent(this,ViewerActivity.class).putExtra("query",SimilarImageClusters.groupQuery(media.similarLeader).json())
                .putExtra("selectedId",media.id));
    }
}
