package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ViewerActivity extends BaseGalleryActivity {

    private AppDatabase db;
    private SidecarManager sidecar;
    private long[] ids;
    private int index;
    private Models.MediaItem media;
    private ZoomImageView image;
    private ViewerChrome chrome;
    private PhotoPager pager;private ViewerPreviews previews;private Models.MediaItem before,after;
    private String displayedVersion="";private boolean fullLoaded;
    private VideoView video;
    private ProgressBar progress;
    private TextView title;
    private TextView counter;
    private Button fav;
    private Button rating;
    private final java.util.concurrent.ThreadPoolExecutor io = new java.util.concurrent.ThreadPoolExecutor(1,1,0,java.util.concurrent.TimeUnit.MILLISECONDS,new java.util.concurrent.LinkedBlockingQueue<>());
    private int loadGeneration;private java.util.concurrent.Future<?> imageTask;
    private Runnable decodeRequest;private android.graphics.drawable.Drawable pendingFull;
    private final Runnable upgrade=new Runnable(){public void run(){
        if(pendingFull==null)return;
        if(isFinishing()||isDestroyed()){clearPendingFull();return;}
        if(stopped)return;
        if(pager.interacting()){slideHandler.postDelayed(this,40);return;}
        android.graphics.drawable.Drawable result=pendingFull;pendingFull=null;progress.setVisibility(View.GONE);fullLoaded=true;replaceImage(result,true);
        if(result instanceof android.graphics.drawable.Animatable)((android.graphics.drawable.Animatable)result).start();
    }};
    private final android.os.Handler slideHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean slideshow,stopped,autoSlideshowStarted;
    private boolean controlsVisible=true;
    private final Runnable advance=new Runnable(){public void run(){if(!slideshow||ids==null)return;move(index+1>=ids.length?-index:1);slideHandler.postDelayed(this,getSharedPreferences("display",0).getInt("slideSeconds",5)*1000L);}};
    private void replaceImage(android.graphics.drawable.Drawable replacement,boolean preserveViewport){
        android.graphics.drawable.Drawable old=image.getDrawable();if(preserveViewport)image.replaceDrawablePreservingViewport(replacement);else image.setImageDrawable(replacement);
        if(old!=replacement){if(old instanceof TiledDrawable)((TiledDrawable)old).close();if(old instanceof android.graphics.drawable.Animatable)((android.graphics.drawable.Animatable)old).stop();}
    }
    private void releaseImage(){replaceImage(null,false);}
    private void clearPendingFull(){
        if(decodeRequest!=null){slideHandler.removeCallbacks(decodeRequest);decodeRequest=null;}slideHandler.removeCallbacks(upgrade);
        if(pendingFull instanceof TiledDrawable)((TiledDrawable)pendingFull).close();if(pendingFull instanceof android.graphics.drawable.Animatable)((android.graphics.drawable.Animatable)pendingFull).stop();pendingFull=null;
    }


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.prepareViewer(this);
        super.onCreate(savedInstanceState);
        db = AppDatabase.get(this);
        sidecar = new SidecarManager(this, db);
        setContentView(R.layout.activity_viewer);
        ids = getIntent().getLongArrayExtra("ids");
        index = savedInstanceState==null?getIntent().getIntExtra("index", 0):savedInstanceState.getInt("index",0);
        pager=findViewById(R.id.photoPager);image=pager.image;previews=new ViewerPreviews(this,this::updatePreviews);pager.setOnPageSelected(delta->{index+=delta;load();});
        controlsVisible=savedInstanceState==null||savedInstanceState.getBoolean("controlsVisible",true);image.setOnClickListener(v->showControls(!controlsVisible));showControls(controlsVisible);
        video = findViewById(R.id.video);
        progress = findViewById(R.id.progress);
        title = findViewById(R.id.title);
        counter = findViewById(R.id.counter);
        fav = findViewById(R.id.btnFav);
        rating = findViewById(R.id.btnRating);
        actionsEnabled(false);
        chrome=new ViewerChrome(this);showControls(controlsVisible);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,WindowManager.LayoutParams.FLAG_FULLSCREEN);getWindow().setNavigationBarColor(0xff303f79);
        findViewById(R.id.btnFileTools).setOnClickListener(v->fileAction(null));findViewById(R.id.btnSlideshow).setOnClickListener(v->toggleSlideshow());

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnPrev).setOnClickListener(v -> move(-1));
        findViewById(R.id.btnNext).setOnClickListener(v -> move(1));
        findViewById(R.id.btnFav).setOnClickListener(v -> toggleFavorite());
        findViewById(R.id.btnRating).setOnClickListener(v -> setRating());
        findViewById(R.id.btnTag).setOnClickListener(v -> tag());
        findViewById(R.id.btnInfo).setOnClickListener(v -> info());
        findViewById(R.id.btnShare).setOnClickListener(v -> share());
        findViewById(R.id.btnDelete).setOnClickListener(v -> delete());

        findViewById(R.id.btnMoreViewer).setOnClickListener(v->more());
        title.setOnLongClickListener(v->{more();return true;});
        if(getIntent().hasExtra("query")){
            counter.setText("正在加载…");
            io.execute(()->{
                try{java.util.List<Long> found;
                    try{found=SelectionStore.read(this,getIntent().getStringExtra("selection"));}catch(Exception missing){found=LibraryQuery.parse(getIntent().getStringExtra("query")).ids(db);}
                    final java.util.List<Long> selected=found;
                    runOnUiThread(()->{if(isFinishing()||isDestroyed())return;ids=new long[selected.size()];for(int i=0;i<ids.length;i++)ids[i]=selected.get(i);
                        if(savedInstanceState==null){long clicked=getIntent().getLongExtra("selectedId",0);for(int i=0;i<ids.length;i++)if(ids[i]==clicked){index=i;break;}}
                        if(ids.length==0){finish();return;}index=Math.max(0,Math.min(index,ids.length-1));load();});
                }catch(Exception e){runOnUiThread(()->{Ui.toast(this,e.getMessage());finish();});}
            });
        }else if(ids!=null&&ids.length>0){index=Math.max(0,Math.min(index,ids.length-1));load();}else finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (video != null) video.stopPlayback();
        loadGeneration++;slideshow=false;clearPendingFull();slideHandler.removeCallbacksAndMessages(null);
        if(image!=null)releaseImage();if(previews!=null)previews.close();io.shutdownNow();
    }

    private void move(int delta) {
        if(ids==null||ids.length==0)return;
        int next = index + delta;
        if (next < 0 || next >= ids.length) return;
        if(Math.abs(delta)==1)pager.go(delta);else{index=next;load();}
    }
    void showControls(boolean visible){controlsVisible=visible;if(chrome!=null)chrome.controls(visible);else{findViewById(R.id.viewerToolbar).setVisibility(visible?View.VISIBLE:View.GONE);findViewById(R.id.viewerBottom).setVisibility(visible?View.VISIBLE:View.GONE);}getWindow().setNavigationBarColor(visible?0xff303f79:android.graphics.Color.BLACK);}

    private void load() {
        media = db.getMedia(ids[index]);
        actionsEnabled(media!=null);
        if (media == null) {
            finish();
            return;
        }
        title.setText(media.name);
        counter.setText((index + 1) + " / " + ids.length);
        if(getIntent().getBooleanExtra("slideshow",false)&&!autoSlideshowStarted){autoSlideshowStarted=true;toggleSlideshow();}
        fav.setText(media.favorite ? "♥" : "♡");
        if(chrome!=null){chrome.update(media,ids,index);chrome.controls(controlsVisible);}
        rating.setText(media.rating == 0 ? "☆" : "★" + media.rating);
        before=index>0?db.getMedia(ids[index-1]):null;after=index+1<ids.length?db.getMedia(ids[index+1]):null;previews.retain(java.util.Arrays.asList(media,before,after));updatePreviews();
        String version=ViewerPreviews.key(media);if(version.equals(displayedVersion)&&fullLoaded&&!media.video)return;displayedVersion=version;fullLoaded=false;progress.setVisibility(View.GONE);

        final int token=++loadGeneration;final String uri=media.uri;
        clearPendingFull();
        if(imageTask!=null){imageTask.cancel(true);io.getQueue().clear();}
        video.stopPlayback();
        if(media.offline){releaseImage();progress.setVisibility(View.GONE);Ui.toast(this,"文件暂不可访问，请重新授权并扫描");return;}
        if(media.video){
            releaseImage();
            pager.setVisibility(View.GONE);image.setVisibility(View.GONE);video.setVisibility(View.VISIBLE);progress.setVisibility(View.GONE);
            video.setVideoURI(Uri.parse(uri));MediaController controls=new MediaController(this);controls.setAnchorView(video);video.setMediaController(controls);
            video.setOnErrorListener((mp,what,extra)->{Ui.toast(this,"系统无法播放此视频");return true;});video.setOnPreparedListener(mp->video.start());
        }else{
            video.setVisibility(View.GONE);pager.setVisibility(View.VISIBLE);image.setVisibility(View.VISIBLE);image.setMemoryKey(uri+"@"+media.dateModified);
            android.graphics.drawable.Drawable initial=pager.arrivingPreview();
            if(initial==null){Bitmap preview=previews.get(media);if(preview==null)preview=ThumbnailLoader.get(this).peek(media,320);if(preview!=null)initial=new android.graphics.drawable.BitmapDrawable(getResources(),preview);}
            replaceImage(initial,false);
            image.postDelayed(()->{if(token==loadGeneration&&!isFinishing()&&image.getDrawable()==null)progress.setVisibility(View.VISIBLE);},150);
            decodeRequest=new Runnable(){public void run(){
                if(token!=loadGeneration||isFinishing()||isDestroyed())return;
                if(stopped)return;
                if(pager.interacting()){slideHandler.postDelayed(this,40);return;}
                decodeRequest=null;imageTask=io.submit(()->{
                android.graphics.drawable.Drawable drawable=null;
                try{drawable=TiledDrawable.open(getApplicationContext(),Uri.parse(uri));}catch(Exception|OutOfMemoryError ignored){}
                final android.graphics.drawable.Drawable result=drawable;
                runOnUiThread(()->{
                    if(token!=loadGeneration||isFinishing()||isDestroyed()){if(result instanceof TiledDrawable)((TiledDrawable)result).close();if(result instanceof android.graphics.drawable.Animatable)((android.graphics.drawable.Animatable)result).stop();return;}
                    if(result==null){progress.setVisibility(View.GONE);Ui.toast(ViewerActivity.this,"无法读取图片，请检查格式和目录权限");return;}
                    pendingFull=result;upgrade.run();
                });
            });
            }};slideHandler.postDelayed(decodeRequest,160);
        }
    }
    private void actionsEnabled(boolean enabled){
        for(int id:new int[]{R.id.btnFav,R.id.btnRating,R.id.btnTag,R.id.btnInfo,R.id.btnShare,R.id.btnDelete,R.id.btnMoreViewer,R.id.btnPrev,R.id.btnNext,R.id.btnTopShare,R.id.btnTopDelete,R.id.btnTopTag,R.id.btnFileTools,R.id.btnSlideshow})findViewById(id).setEnabled(enabled);
    }
    void updatePreviews(){
        if(media==null||pager==null||previews==null)return;Bitmap left=previews.get(before),right=previews.get(after);if(left==null&&before!=null)left=ThumbnailLoader.get(this).peek(before,320);if(right==null&&after!=null)right=ThumbnailLoader.get(this).peek(after,320);pager.neighbors(index>0,index+1<ids.length,left==null?null:new android.graphics.drawable.BitmapDrawable(getResources(),left),right==null?null:new android.graphics.drawable.BitmapDrawable(getResources(),right));
        if(!media.video&&image.getDrawable()==null){Bitmap current=previews.get(media);if(current!=null)image.setImageBitmap(current);}
    }

    private Bitmap decode(String uri) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(Uri.parse(uri))) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            int max = 2048;
            int sample = 1;
            while (bounds.outWidth / sample > max || bounds.outHeight / sample > max) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            try (InputStream in = getContentResolver().openInputStream(Uri.parse(uri))) {
                return BitmapFactory.decodeStream(in, null, opts);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private void toggleFavorite() {
        if(media==null)return;
        media.favorite = !media.favorite;
        db.setFavorite(media.id, media.favorite);
        fav.setText(media.favorite ? "♥" : "♡");
        if(chrome!=null){chrome.update(media,ids,index);chrome.controls(controlsVisible);}
        export();
    }

    private void setRating() {
        if(media==null)return;
        final long ratingId=media.id;
        String[] items = {"0 星", "1 星", "2 星", "3 星", "4 星", "5 星"};
        new AlertDialog.Builder(this)
                .setTitle("评分")
                .setSingleChoiceItems(items, media.rating, (d, which) -> {
                    if(media==null||media.id!=ratingId){d.dismiss();return;}
                    quickRating(which);d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void tag() {
        if(media==null)return;
        TagEditorActivity.open(this,java.util.Collections.singletonList(media.id),index>0?ids[index-1]:0,false);
    }

    private void info() {
        if(media==null)return;
        List<Models.Tag> tags = db.getTagsForMedia(media.id);
        StringBuilder names = new StringBuilder();
        for (Models.Tag t : tags) {
            if (names.length() > 0) names.append("、");
            names.append(t.name);
        }
        String msg = "文件：" + media.name + "\n" +
                "尺寸：" + media.width + " × " + media.height + "\n" +
                "大小：" + Ui.size(media.size) + "\n" +
                "类型：" + media.mime + "\n" +
                "修改时间：" + Ui.date(media.dateModified) + "\n" +
                "加入图库：" + Ui.date(media.dateAdded) + "\n" +
                "路径：" + (media.path == null || media.path.isEmpty() ? "—" : media.path) + "\n" +
                "标签：" + (names.length() == 0 ? "无" : names) + "\n" +
                "评分：" + media.rating + " · 收藏：" + (media.favorite ? "是" : "否") + "\n" +
                "Sidecar：" + SidecarManager.baseName(media.name) + ".xmp";
        try(android.database.Cursor fields=db.getReadableDatabase().rawQuery("SELECT camera_make,camera_model,lens,iso,aperture,exposure,focal_length,date_taken,duration FROM media WHERE id=?",new String[]{""+media.id})){
            if(fields.moveToFirst()){
                String[] labels={"相机厂商","相机型号","镜头","ISO","光圈","曝光（秒）","焦距（毫米）"};
                for(int i=0;i<labels.length;i++)if(!fields.isNull(i))msg+="\n"+labels[i]+"："+fields.getString(i);
                if(fields.getLong(7)>0)msg+="\n拍摄日期："+Ui.date(fields.getLong(7));
                if(fields.getLong(8)>0)msg+="\n视频时长："+(fields.getLong(8)/1000.0)+" 秒";
            }
        }
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("信息")
                .setMessage(msg)
                .setPositiveButton("关闭", null)
                .show();
        TextView details=dialog.findViewById(android.R.id.message);
        if(details!=null){details.setLineSpacing(Ui.dp(this,3),1.08f);details.setTextIsSelectable(true);}
    }

    private void share() {
        if(media==null)return;
        try {
            Intent it = new Intent(Intent.ACTION_SEND);
            it.setType(media.mime == null || media.mime.isEmpty() ? "image/*" : media.mime);
            Uri uri=ShareProvider.shareUri(media);
            it.putExtra(Intent.EXTRA_STREAM, uri);
            it.setClipData(android.content.ClipData.newRawUri("图片",uri));
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(it, "分享"));
        } catch (Exception e) {
            Ui.toast(this, "没有可分享的应用");
        }
    }

    private void delete(){
        if(media==null)return;
        TrashUi.confirm(this,java.util.Collections.singletonList(media.id));
    }
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request==TrashUi.REQUEST&&result==RESULT_OK)finish();else if(request==TagEditorActivity.REQUEST&&result==RESULT_OK)load();}

    private void export(){MetadataQueue.changed(this);}

    void quickRating(int value){if(media==null)return;media.rating=Math.max(0,Math.min(5,value));db.setRating(media.id,media.rating);rating.setText(media.rating==0?"☆":"★"+media.rating);export();if(chrome!=null){chrome.update(media,ids,index);chrome.controls(controlsVisible);}if(getSharedPreferences("display",0).getBoolean("advanceRating",false))move(1);}
    void jumpTo(int position){if(ids==null||position<0||position>=ids.length||position==index)return;move(position-index);}
    void toggleSlideshow(){if(media==null)return;slideshow=!slideshow;slideHandler.removeCallbacks(advance);if(slideshow)slideHandler.postDelayed(advance,getSharedPreferences("display",0).getInt("slideSeconds",5)*1000L);Ui.toast(this,slideshow?"幻灯片已开始":"幻灯片已停止");}
    void fileAction(String action){if(media==null)return;Intent it=new Intent(this,FileTaskActivity.class).putExtra("selection",SelectionStore.save(this,java.util.Collections.singletonList(media.id)));if(action!=null)it.putExtra("action",action);startActivity(it);}
    void more(){
        if(media==null)return;android.widget.PopupMenu menu=new android.widget.PopupMenu(this,findViewById(R.id.btnMoreViewer));String[] titles={"面板显示设置","复制","移动","重命名文件","评分","裁剪与旋转（另存副本）",slideshow?"停止幻灯片":"幻灯片","幻灯片间隔","详情","在文件夹中显示","评分后自动下一张","元数据保存状态","更多整理工具"};for(int n=0;n<titles.length;n++)menu.getMenu().add(0,n,n,titles[n]);menu.getMenu().findItem(10).setCheckable(true).setChecked(getSharedPreferences("display",0).getBoolean("advanceRating",false));
        LibraryQuery source=LibraryQuery.parse(getIntent().getStringExtra("query"));String coverAction=CategoryCovers.currentAction(source);if(coverAction!=null)menu.getMenu().add(0,13,1,coverAction);
        menu.setOnMenuItemClickListener(item->{if(media==null)return false;switch(item.getItemId()){
            case 0:chrome.settings();break;case 1:fileAction("copy");break;case 2:fileAction("move");break;case 3:fileAction("rename");break;case 4:setRating();break;
            case 5:startActivity(new Intent(this,EditorActivity.class).putExtra("id",media.id));break;case 6:toggleSlideshow();break;
            case 7:new AlertDialog.Builder(this).setTitle("幻灯片间隔").setSingleChoiceItems(new String[]{"3 秒","5 秒","10 秒","30 秒"},java.util.Arrays.asList(3,5,10,30).indexOf(getSharedPreferences("display",0).getInt("slideSeconds",5)),(d,n)->{getSharedPreferences("display",0).edit().putInt("slideSeconds",new int[]{3,5,10,30}[n]).apply();d.dismiss();}).setNegativeButton("取消",null).show();break;
            case 8:info();break;case 9:LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=media.volume+"|"+FolderUtils.normalize(media.relativePath);startActivity(new Intent(this,GalleryActivity.class).putExtra("query",q.json()).putExtra("title",media.relativePath));break;
            case 10:getSharedPreferences("display",0).edit().putBoolean("advanceRating",!item.isChecked()).apply();break;case 11:startActivity(new Intent(this,MetadataStatusActivity.class));break;case 12:BatchMenu.show(this,java.util.Collections.singletonList(media.id),this::load,source);break;
            case 13:CategoryCovers.current(this,source,media.id,()->{});break;
        }return true;});menu.show();
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("controlsVisible",controlsVisible);out.putInt("index",index);super.onSaveInstanceState(out);}
    @Override protected void onFilesChanged(){
        if(media==null)return;Models.MediaItem current=db.getMedia(media.id);
        try(android.database.Cursor flags=db.getReadableDatabase().rawQuery("SELECT deleted FROM media WHERE id=?",new String[]{""+media.id})){if(current==null||!flags.moveToFirst()||flags.getInt(0)!=0){finish();return;}}
        if(!ViewerPreviews.key(current).equals(displayedVersion)||!current.name.equals(media.name)||current.rating!=media.rating||current.favorite!=media.favorite||current.offline!=media.offline)load();
    }
    @Override protected void onStart(){super.onStart();stopped=false;onFilesChanged();if(isFinishing())return;if(pendingFull!=null)upgrade.run();else if(decodeRequest!=null){slideHandler.removeCallbacks(decodeRequest);slideHandler.postDelayed(decodeRequest,160);}}
    @Override protected void onStop(){stopped=true;slideshow=false;slideHandler.removeCallbacks(advance);slideHandler.removeCallbacks(upgrade);if(decodeRequest!=null)slideHandler.removeCallbacks(decodeRequest);if(video!=null)video.pause();super.onStop();}
}
