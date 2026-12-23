package com.animeshelf.app;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.lang.ref.WeakReference;
import java.util.concurrent.*;

/** Album backup review and append-only restore, with a task independent of the page. */
public final class AlbumArchiveActivity extends BaseGalleryActivity {
    ArchiveTask task;TextView status,preview;View export,choose,restore,cancel,statusSection;
    @Override protected void onCreate(Bundle state){Ui.prepare(this);super.onCreate(state);boolean retained=getLastNonConfigurationInstance() instanceof ArchiveTask;task=retained?(ArchiveTask)getLastNonConfigurationInstance():new ArchiveTask(getApplicationContext());
        if(!retained&&state!=null&&task.preview==null&&state.getString("stage")!=null){AlbumArchive.Preview p=new AlbumArchive.Preview(state.getString("stage"));p.albums=state.getInt("albums");p.smart=state.getInt("smart");p.members=state.getInt("members");p.matched=state.getInt("matched");p.invalid=state.getInt("invalid");task.preview=p;}
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);LinearLayout top=SettingsUi.toolbar(this,"相册备份与恢复");top.getChildAt(0).setOnClickListener(v->onBackPressed());root.addView(top);
        ScrollView scroll=new ScrollView(this);LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(0,0,0,Ui.dp(this,20));scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);SettingsUi.chrome(this,root);
        Ui.themeOverlay(scroll,GalleryTone.of(this).settings);
        body.addView(SettingsUi.note(this,"备份相册名称、层级、图片索引、封面、智能规则与排序设置。原图片和 XMP 需要另外保留。"));
        body.addView(SettingsUi.section(this,"备份"));export=SettingsUi.row(this,"备份相册","将普通相册与智能相册保存为备份文件",()->pick(true));body.addView(export);SettingsUi.divider(body);
        body.addView(SettingsUi.section(this,"恢复"));choose=SettingsUi.row(this,"选择相册备份并预览","先检查备份，再核对当前可匹配的图片",()->pick(false));body.addView(choose);SettingsUi.divider(body);
        body.addView(SettingsUi.note(this,"恢复会追加到新的相册集合，保留现有相册。找不到的图片索引会跳过；无法使用的智能条件会标记为待修正。"));
        statusSection=SettingsUi.section(this,"任务与预览");body.addView(statusSection);status=SettingsUi.note(this,"");body.addView(status);preview=SettingsUi.note(this,"");body.addView(preview);
        restore=SettingsUi.row(this,"恢复到新的相册集合","按预览范围追加相册，确认后开始恢复",this::confirmRestore);body.addView(restore);
        cancel=SettingsUi.row(this,"取消任务","停止当前操作，等待安全结束",()->{task.cancelled=true;task.status="正在请求取消，请等待最终结果…";render();});body.addView(cancel);render();
        if(state==null){String action=getIntent().getStringExtra("action");if("export".equals(action))pick(true);else if("restore".equals(action))pick(false);}
    }
    void pick(boolean output){Intent intent=new Intent(output?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE);if(output)intent.putExtra(Intent.EXTRA_TITLE,"次元相册-相册-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",java.util.Locale.ROOT).format(new java.util.Date())+".json");try{startActivityForResult(intent,output?1:2);}catch(Exception e){Ui.toast(this,"没有可用的文件选择器");}}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(result!=RESULT_OK||data==null||data.getData()==null)return;if(request==1||request==2){task.start(request==1?"export":"inspect",data.getData(),null);render();}}
    void confirmRestore(){if(task.preview==null||task.busy)return;String path=task.preview.path;DisplayOptions.plain(new GalleryDialogBuilder(this).setTitle("恢复相册").setMessage("将备份追加到新的相册集合，保留现有相册与图片标注。\n\n恢复时重新核对图片，无法匹配的索引会跳过；无效智能条件保持停用，可在编辑页修正。").setPositiveButton("恢复",(d,n)->{task.start("restore",null,path);render();}).setNegativeButton("取消",null).show());}
    void render(){if(status==null)return;statusSection.setVisibility(task.status.isEmpty()&&task.preview==null?View.GONE:View.VISIBLE);status.setVisibility(task.status.isEmpty()?View.GONE:View.VISIBLE);status.setText(task.status);preview.setVisibility(task.preview==null?View.GONE:View.VISIBLE);preview.setText(task.preview==null?"":task.preview.description()+"\n以上匹配数量是预览结果，恢复时重新核对。");enable(export,!task.busy);enable(choose,!task.busy);restore.setVisibility(task.preview==null?View.GONE:View.VISIBLE);enable(restore,!task.busy);cancel.setVisibility(task.busy?View.VISIBLE:View.GONE);enable(cancel,!task.cancelled);}
    void enable(View row,boolean enabled){row.setEnabled(enabled);row.setAlpha(enabled?1f:.4f);}
    @Override protected void onStart(){super.onStart();task.listener=new WeakReference<>(this);render();}
    @Override public Object onRetainNonConfigurationInstance(){return task;}
    @Override protected void onSaveInstanceState(Bundle state){AlbumArchive.Preview p=task.preview;if(p!=null){state.putString("stage",p.path);state.putInt("albums",p.albums);state.putInt("smart",p.smart);state.putInt("members",p.members);state.putInt("matched",p.matched);state.putInt("invalid",p.invalid);}super.onSaveInstanceState(state);}
    @Override public void onBackPressed(){if(task.busy){Ui.toast(this,"任务仍在执行，可先切到后台，或在本页取消");return;}super.onBackPressed();}
    @Override protected void onDestroy(){if(task.listener.get()==this)task.listener.clear();super.onDestroy();}
    static final class ArchiveTask {
        final Context context;final Handler main=new Handler(Looper.getMainLooper());WeakReference<AlbumArchiveActivity> listener=new WeakReference<>(null);volatile boolean busy,cancelled;volatile String phase="",status="";volatile AlbumArchive.Preview preview;volatile AlbumArchive.Result result;volatile Future<?> future;
        ArchiveTask(Context c){context=c;}
        void notifyPage(){main.post(()->{AlbumArchiveActivity a=listener.get();if(a!=null&&!a.isDestroyed())a.render();});}
        void start(String operation,Uri uri,String path){if(busy)return;phase=operation;busy=true;cancelled=false;status="export".equals(operation)?"正在备份相册…":"inspect".equals(operation)?"正在检查备份并匹配图片…":"正在恢复相册…";AlbumArchive.Preview previous=preview;if("inspect".equals(operation))preview=null;ExecutorService worker=Executors.newSingleThreadExecutor();future=worker.submit(()->{AlbumArchive.Progress progress=new AlbumArchive.Progress(){public void check()throws Exception{if(cancelled)throw new Exception("restore".equals(operation)?"本次恢复已取消，未加入任何相册或关系":"任务已取消，未修改图库数据");}public void set(String message){status=message;notifyPage();}};try{
            if("export".equals(operation)){AlbumArchive.export(context,uri,progress);status="相册备份完成。请另外保留原图片和 XMP。";}
            else if("inspect".equals(operation)){if(previous!=null)AlbumArchive.discard(context,previous.path);AlbumArchive.Preview next=AlbumArchive.inspect(context,uri,progress);preview=next;status="检查完成，请核对后恢复。";}
            else{result=AlbumArchive.restore(context,path,progress);status=result.message();context.sendBroadcast(new Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));AlbumArchive.discard(context,path);preview=null;}
        }catch(Exception e){status=SidecarManager.message(e);}finally{busy=false;worker.shutdown();notifyPage();}});}
    }
}
