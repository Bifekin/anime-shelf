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

/** Browses saved pairs. An in-process worker continues across screen rotations. */
public final class SimilarImagesActivity extends BaseGalleryActivity {
    private static final int IMPORT_DINO=701, IMPORT_SSCD=702;
    private static final String CHANGED=".SIMILAR_IMAGES_CHANGED";
    private static final ExecutorService searchWorker=Executors.newSingleThreadExecutor();
    private static volatile boolean running,stopping;
    private static volatile String message;
    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private final LibraryQuery scope=new LibraryQuery();
    private SimilarImagePairs pairs;
    private Button indexButton,refreshButton,previous,next;
    private TextView status,empty,pageNumber;
    private ListView list;
    private PairAdapter adapter;
    private SimilarImagePairs.Page displayed;
    private int currentPage;
    private volatile int request;
    private boolean active;

    private final BroadcastReceiver changes=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){reload();}
    };

    @Override protected void onCreate(Bundle saved){
        Ui.prepare(this);
        super.onCreate(saved);
        if(!BuildConfig.IMAGE_SEARCH){finish();return;}
        currentPage=saved==null?0:saved.getInt("page");
        pairs=new SimilarImagePairs(this);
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
        adapter=new PairAdapter();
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
        next=action(pages,"下一页",()->{if(displayed!=null&&(currentPage+1L)*SimilarImagePairs.PAGE_SIZE<displayed.count()){currentPage++;reload();}});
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
        if(pairs==null)return;
        active=true;
        IntentFilter filter=new IntentFilter(getPackageName()+CHANGED);
        filter.addAction(getPackageName()+ModelTasks.CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(changes,filter,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(changes,filter);
        reload();
    }

    @Override protected void onResume(){
        super.onResume();
        if(active)reload();
    }

    @Override protected void onStop(){
        if(active){
            active=false;
            request++;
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
                SimilarImagePairs.Page page=pairs.page(requested);
                runOnUiThread(()->{if(active&&!isDestroyed()&&generation==request)render(page);});
            }catch(RuntimeException error){
                runOnUiThread(()->{if(active&&!isDestroyed()&&generation==request)status.setText("无法读取结果 · "+SidecarManager.message(error));});
            }
        });
    }

    private void render(SimilarImagePairs.Page page){
        boolean pageChanged=displayed==null||page.page()!=displayed.page();
        displayed=page;
        currentPage=page.page();
        adapter.results=page.rows();
        adapter.notifyDataSetChanged();
        if(pageChanged)list.setSelection(0);
        long pages=Math.max(1,(page.count()+SimilarImagePairs.PAGE_SIZE-1)/SimilarImagePairs.PAGE_SIZE);
        ((LinearLayout)pageNumber.getParent()).setVisibility(pages>1?View.VISIBLE:View.GONE);
        pageNumber.setText((currentPage+1L)+" / "+pages);
        previous.setEnabled(currentPage>0);
        next.setEnabled(currentPage+1L<pages);

        boolean indexing=ImageSearchService.running();
        indexButton.setVisibility(indexing||page.coverage().total()>page.coverage().ready()?View.VISIBLE:View.GONE);
        indexButton.setText(indexing?"查看索引任务":"补建索引");
        refreshButton.setText(running?(stopping?"正在停止…":"停止查找"):page.compared()>0?"刷新结果":"开始查找");
        refreshButton.setEnabled(running?!stopping:page.coverage().ready()>0);
        String detail="已索引 "+page.coverage().ready()+" / "+page.coverage().total()+" 张"
                +"  ·  已比对 "+page.compared()+" 张";
        if(page.count()>0)detail+="\n"+page.count()+" 对相似图像";
        if(running)detail+="\n正在查找，可先浏览已保存的结果";
        if(!running&&message!=null)detail+="\n"+message;
        status.setText(detail);
        empty.setText(page.coverage().total()==0?"图库暂无可比对的图片":
                page.coverage().ready()==0?"先补建索引，再查找相似图像":
                running?"正在查找相似图像…":page.compared()==0?"开始查找后会保存匹配结果":
                page.compared()<page.coverage().ready()?"已比对的图片中没有相似图像，可刷新剩余图片":"没有找到符合条件的相似图像");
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
            reload();
            return;
        }
        Context app=getApplicationContext();
        running=true;
        stopping=false;
        message=null;
        reload();
        searchWorker.execute(()->{
            long[] notified={0};
            try{
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                new SimilarImagePairs(app).refresh(()->stopping,()->{
                    long now=android.os.SystemClock.elapsedRealtime();
                    if(now-notified[0]>=1200){notifyChanged(app);notified[0]=now;}
                });
            }catch(InterruptedException cancelled){
                message="已停止，已比对的结果已保存";
            }catch(Exception error){
                message="查找失败 · "+SidecarManager.message(error);
            }finally{
                stopping=false;
                running=false;
                notifyChanged(app);
            }
        });
    }

    private static void notifyChanged(Context context){
        context.sendBroadcast(new Intent(context.getPackageName()+CHANGED).setPackage(context.getPackageName()));
    }

    private void open(SimilarImagePairs.Result pair,int position){
        long[] ids={pair.left().id,pair.right().id};
        startActivity(new Intent(this,ViewerActivity.class).putExtra("ids",ids).putExtra("index",position)
                .putExtra("imageSearchScope",scope.json()));
    }

    private final class PairAdapter extends BaseAdapter {
        private List<SimilarImagePairs.Result> results=Collections.emptyList();
        @Override public int getCount(){return results.size();}
        @Override public SimilarImagePairs.Result getItem(int position){return results.get(position);}
        @Override public long getItemId(int position){return position;}
        @Override public boolean isEnabled(int position){return false;}

        @Override public View getView(int position,View recycled,ViewGroup parent){
            PairCard card=recycled instanceof PairCard?(PairCard)recycled:new PairCard();
            SimilarImagePairs.Result pair=getItem(position);
            card.evidence.setText(switch(pair.kind()){
                case SimilarImagePairs.FILE_IDENTICAL->"文件内容相同";
                case SimilarImagePairs.HIGH->"画面高度相近";
                default->"画面相近";
            });
            card.left.bind(pair.left(),()->open(pair,0));
            card.right.bind(pair.right(),()->open(pair,1));
            return card;
        }
    }

    private final class PairCard extends LinearLayout {
        final TextView evidence;
        final ImageTile left=new ImageTile(),right=new ImageTile();
        PairCard(){
            super(SimilarImagesActivity.this);
            setOrientation(VERTICAL);
            setPadding(dp(16),dp(6),dp(16),dp(12));
            evidence=Ui.muted(SimilarImagesActivity.this,"");
            evidence.setTextSize(13);
            addView(evidence);
            LinearLayout images=new LinearLayout(SimilarImagesActivity.this);
            LayoutParams first=new LayoutParams(0,-2,1);
            first.rightMargin=dp(8);
            images.addView(left,first);
            images.addView(right,new LayoutParams(0,-2,1));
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
            addView(image,new LayoutParams(-1,dp(132)));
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
            ThumbnailLoader.get(SimilarImagesActivity.this).load(item,image,320);
            setOnClickListener(view->open.run());
        }
    }
}
