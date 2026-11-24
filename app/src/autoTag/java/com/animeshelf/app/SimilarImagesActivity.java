package com.animeshelf.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Browses saved groups. An in-process worker continues across screen rotations. */
public final class SimilarImagesActivity extends BaseGalleryActivity {
    private static final int IMPORT_DINO=701, IMPORT_SSCD=702;
    private static final String CHANGED=".SIMILAR_IMAGES_CHANGED";
    private static final ExecutorService searchWorker=Executors.newSingleThreadExecutor();
    private static volatile boolean running,stopping;
    private static volatile String message;
    private static volatile SimilarImageClusters.Progress progress;
    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private final LibraryQuery scope=new LibraryQuery();
    private SimilarImageClusters clusters;
    private Button indexButton,refreshButton,previous,next;
    private TextView status,empty,pageNumber;
    private ListView list;
    private GroupAdapter adapter;
    private SimilarImageClusters.Page displayed;
    private int currentPage;
    private volatile int request;
    private boolean active,indexReloadScheduled;

    private final Runnable reloadAfterIndexChange=()->{indexReloadScheduled=false;reload();};
    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if((getPackageName()+CHANGED).equals(intent.getAction())){
                renderStatus();
                if(!running)reload();
            }else if(!running&&!indexReloadScheduled){
                indexReloadScheduled=true;
                status.postDelayed(reloadAfterIndexChange,1000);
            }
        }
    };

    @Override protected void onCreate(Bundle saved){
        Ui.prepare(this);
        super.onCreate(saved);
        if(!BuildConfig.IMAGE_SEARCH){finish();return;}
        currentPage=saved==null?0:saved.getInt("page");
        clusters=new SimilarImageClusters(this);
        LinearLayout root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        root.addView(SettingsUi.toolbar(this,"查找相似图像"));

        LinearLayout actions=new LinearLayout(this);
        actions.setPadding(dp(12),0,dp(12),0);
        refreshButton=action(actions,"开始查找",this::refresh);
        indexButton=action(actions,"补建索引",this::prepareIndex);
        refreshButton.setEnabled(false);
        indexButton.setVisibility(View.GONE);
        root.addView(actions);
        status=SettingsUi.note(this,"正在读取结果…");
        status.setPadding(dp(16),dp(6),dp(16),dp(8));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);

        list=new ListView(this);
        list.setDivider(null);
        list.setItemsCanFocus(true);
        adapter=new GroupAdapter();
        list.setAdapter(adapter);
        empty=SettingsUi.note(this,"");
        root.addView(empty);
        root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        list.setEmptyView(empty);

        LinearLayout pages=new LinearLayout(this);
        pages.setGravity(android.view.Gravity.CENTER_VERTICAL);
        previous=action(pages,"上一页",()->{if(currentPage>0){currentPage--;reload();}});
        pageNumber=Ui.muted(this,"");
        pages.addView(pageNumber);
        next=action(pages,"下一页",()->{if(displayed!=null&&(currentPage+1L)*SimilarImageClusters.PAGE_SIZE<displayed.count()){currentPage++;reload();}});
        root.addView(pages);
        pages.setVisibility(View.GONE);
        setContentView(root);
        SettingsUi.chrome(this,root);
    }

    private int dp(int value){return Ui.dp(this,value);}

    private Button action(LinearLayout row,String title,Runnable callback){
        Button button=Ui.button(this,title);
        button.setAllCaps(false);
        button.setOnClickListener(view->callback.run());
        row.addView(button,new LinearLayout.LayoutParams(0,dp(44),1));
        return button;
    }

    @Override protected void onStart(){
        super.onStart();
        if(clusters==null)return;
        active=true;
        IntentFilter filter=new IntentFilter(getPackageName()+CHANGED);
        filter.addAction(getPackageName()+ModelTasks.CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(changes,filter,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(changes,filter);
        renderStatus();
        reload();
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
        reader.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state){
        state.putInt("page",currentPage);
        super.onSaveInstanceState(state);
    }

    @Override protected void onFilesChanged(){reload();}

    private void reload(){
        if(!active||isDestroyed())return;
        int generation=++request,requested=currentPage;
        reader.execute(()->{
            if(generation!=request)return;
            try{
                SimilarImageClusters.Page page=clusters.page(requested);
                runOnUiThread(()->{if(active&&!isDestroyed()&&generation==request)render(page);});
            }catch(RuntimeException error){
                runOnUiThread(()->{if(active&&!isDestroyed()&&generation==request)status.setText("无法读取结果 · "+SidecarManager.message(error));});
            }
        });
    }

    private void render(SimilarImageClusters.Page page){
        boolean pageChanged=displayed==null||page.page()!=displayed.page();
        displayed=page;
        currentPage=page.page();
        adapter.results=page.groups();
        adapter.notifyDataSetChanged();
        if(pageChanged)list.setSelection(0);
        long pages=Math.max(1,(page.count()+SimilarImageClusters.PAGE_SIZE-1)/SimilarImageClusters.PAGE_SIZE);
        ((LinearLayout)pageNumber.getParent()).setVisibility(pages>1?View.VISIBLE:View.GONE);
        pageNumber.setText((currentPage+1L)+" / "+pages);
        previous.setEnabled(currentPage>0);
        next.setEnabled(currentPage+1L<pages);

        renderStatus();
    }

    private void renderStatus(){
        boolean indexing=ImageSearchService.running();
        var page=displayed;
        var current=progress;
        indexButton.setVisibility(indexing||page!=null&&page.coverage().total()>page.coverage().ready()?View.VISIBLE:View.GONE);
        indexButton.setText(indexing?"查看索引任务":"补建索引");
        refreshButton.setText(running?(stopping?"正在停止…":"停止查找"):page!=null&&page.compared()>0?"刷新分组":"开始查找");
        refreshButton.setEnabled(running?!stopping:page!=null&&page.coverage().ready()>0);
        String detail=page==null?"正在读取已保存的结果…":"已索引 "+page.coverage().ready()+" / "+page.coverage().total()+" 张"
                +(page.count()>0?" · "+page.count()+" 组相似图像":"");
        if(running){
            if(stopping)detail+="\n正在停止查找…";
            else if(current==null)detail+="\n正在准备查找…";
            else if(current.saving())detail+="\n正在保存分组…";
            else detail+="\n正在比对 "+current.compared()+" / "+current.total()+" 张";
        }else if(message!=null)detail+="\n"+message;
        status.setText(detail);
        if(running)empty.setText("已保存的分组会在查找完成后更新");
        else if(page!=null)empty.setText(page.coverage().total()==0?"图库暂无可比对的图片":
                page.coverage().ready()==0?"先补建索引，再查找相似图像":
                page.compared()==0?"点「开始查找」为相似图片分组":"没有找到符合条件的相似图像");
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
                    long now=android.os.SystemClock.elapsedRealtime();
                    if(first||update.saving()||now-notified[0]>=450){notifyChanged(app);notified[0]=now;}
                });
                complete=true;
                message=null;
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

    private void openGroup(SimilarImageClusters.Group group){
        startActivity(new Intent(this,GalleryActivity.class).putExtra("query",SimilarImageClusters.groupQuery(group.leader()).json())
                .putExtra("title","相似图像 · "+group.count()+" 张"));
    }

    private void openImage(SimilarImageClusters.Group group,Models.MediaItem media){
        startActivity(new Intent(this,ViewerActivity.class).putExtra("query",SimilarImageClusters.groupQuery(group.leader()).json())
                .putExtra("selectedId",media.id).putExtra("imageSearchScope",scope.json()));
    }

    private final class GroupAdapter extends BaseAdapter {
        private List<SimilarImageClusters.Group> results=Collections.emptyList();
        @Override public int getCount(){return results.size();}
        @Override public SimilarImageClusters.Group getItem(int position){return results.get(position);}
        @Override public long getItemId(int position){return getItem(position).leader();}
        @Override public boolean hasStableIds(){return true;}

        @Override public View getView(int position,View recycled,ViewGroup parent){
            GroupCard card=recycled instanceof GroupCard?(GroupCard)recycled:new GroupCard();
            SimilarImageClusters.Group group=getItem(position);
            card.open.setText("查看本组 "+group.count()+" 张图片");
            card.open.setOnClickListener(view->openGroup(group));
            for(int i=0;i<card.tiles.length;i++){
                ImageTile tile=card.tiles[i];
                boolean visible=i<group.previews().size();
                tile.setVisibility(visible?View.VISIBLE:View.INVISIBLE);
                if(visible){
                    Models.MediaItem media=group.previews().get(i);
                    tile.bind(media,()->openImage(group,media));
                }
            }
            return card;
        }
    }

    private final class GroupCard extends LinearLayout {
        final Button open;
        final ImageTile[] tiles={new ImageTile(),new ImageTile(),new ImageTile()};
        GroupCard(){
            super(SimilarImagesActivity.this);
            setOrientation(VERTICAL);
            setPadding(dp(16),dp(6),dp(16),dp(12));
            open=Ui.button(SimilarImagesActivity.this,"");
            open.setAllCaps(false);
            addView(open,new LayoutParams(-1,dp(44)));
            LinearLayout images=new LinearLayout(SimilarImagesActivity.this);
            for(int i=0;i<tiles.length;i++){
                LayoutParams size=new LayoutParams(0,-2,1);
                if(i<tiles.length-1)size.rightMargin=dp(6);
                images.addView(tiles[i],size);
            }
            addView(images);
            SettingsUi.divider(this);
        }
    }

    private final class ImageTile extends LinearLayout {
        final ImageView image;
        final TextView name,folder;
        ImageTile(){
            super(SimilarImagesActivity.this);
            setOrientation(VERTICAL);
            image=new ImageView(SimilarImagesActivity.this);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            addView(image,new LayoutParams(-1,dp(96)));
            name=Ui.title(SimilarImagesActivity.this,"",13);
            folder=Ui.muted(SimilarImagesActivity.this,"");
            for(TextView label:new TextView[]{name,folder}){
                label.setMaxLines(1);
                label.setEllipsize(TextUtils.TruncateAt.START);
                addView(label);
            }
            setFocusable(true);
        }
        void bind(Models.MediaItem item,Runnable open){
            name.setText(item.name);
            folder.setText(FolderUtils.normalize(item.relativePath));
            setContentDescription(item.name+"，"+folder.getText()+"，打开大图");
            ThumbnailLoader.get(SimilarImagesActivity.this).load(item,image,160);
            setOnClickListener(view->open.run());
        }
    }
}
