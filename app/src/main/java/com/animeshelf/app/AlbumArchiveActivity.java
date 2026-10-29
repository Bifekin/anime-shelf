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
    ArchiveTask task;TextView status,preview;Button export,choose,restore,cancel;
    @Override protected void onCreate(Bundle state){Ui.prepare(this);super.onCreate(state);boolean retained=getLastNonConfigurationInstance() instanceof ArchiveTask;task=retained?(ArchiveTask)getLastNonConfigurationInstance():new ArchiveTask(getApplicationContext());
        if(!retained&&state!=null&&task.preview==null&&state.getString("stage")!=null){AlbumArchive.Preview p=new AlbumArchive.Preview(state.getString("stage"));p.albums=state.getInt("albums");p.smart=state.getInt("smart");p.members=state.getInt("members");p.matched=state.getInt("matched");p.invalid=state.getInt("invalid");task.preview=p;}
        LinearLayout root=TagUi.column(this);root.setBackgroundColor(getColor(R.color.ink));root.setFitsSystemWindows(true);setContentView(root);Ui.blueChrome(this,root);LinearLayout top=Ui.toolbar(this,"相册备份与恢复",null,null);top.getChildAt(0).setOnClickListener(v->onBackPressed());root.addView(top);ScrollView scroll=new ScrollView(this);LinearLayout body=TagUi.column(this);body.setPadding(Ui.dp(this,16),Ui.dp(this,12),Ui.dp(this,16),Ui.dp(this,24));scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        TextView help=Ui.muted(this,"备份相册层级、智能条件、图片关系、封面和顺序，不包含图片文件。\n恢复将追加到新的相册集合，不替换现有相册、图片标注或文件任务。仅按需恢复条件中的标签和缺失的标签组。");help.setLineSpacing(Ui.dp(this,4),1);body.addView(help);export=Ui.button(this,"备份相册");export.setOnClickListener(v->pick(true));body.addView(export);choose=Ui.button(this,"选择相册备份并预览");choose.setOnClickListener(v->pick(false));body.addView(choose);status=Ui.title(this,"",15);status.setPadding(0,Ui.dp(this,12),0,Ui.dp(this,10));body.addView(status);preview=Ui.muted(this,"");preview.setLineSpacing(Ui.dp(this,4),1);body.addView(preview);restore=Ui.button(this,"恢复到新的相册集合");restore.setOnClickListener(v->confirmRestore());body.addView(restore);cancel=Ui.button(this,"取消任务");cancel.setOnClickListener(v->{task.cancelled=true;task.status="正在请求取消，请等待最终结果…";render();});body.addView(cancel);render();
        if(state==null){String action=getIntent().getStringExtra("action");if("export".equals(action))pick(true);else if("restore".equals(action))pick(false);}
    }
    void pick(boolean output){Intent intent=new Intent(output?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE);if(output)intent.putExtra(Intent.EXTRA_TITLE,"次元相册-相册-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",java.util.Locale.ROOT).format(new java.util.Date())+".json");try{startActivityForResult(intent,output?1:2);}catch(Exception e){Ui.toast(this,"没有可用的文件选择器");}}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(result!=RESULT_OK||data==null||data.getData()==null)return;if(request==1||request==2){task.start(request==1?"export":"inspect",data.getData(),null);render();}}
    void confirmRestore(){if(task.preview==null||task.busy)return;String path=task.preview.path;TagUi.confirm(this,"恢复相册","追加恢复为新相册集合，保留现有相册与图片标注。\n保存时会重新核对图片身份，无法匹配的关系会跳过；无效智能条件保持停用，可在编辑页修正。",()->{task.start("restore",null,path);render();});}
    void render(){if(status==null)return;status.setText(task.status);preview.setText(task.preview==null?"":task.preview.description()+"\n以上匹配数量是预览结果，恢复时重新核对。");export.setEnabled(!task.busy);choose.setEnabled(!task.busy);restore.setVisibility(task.preview==null?View.GONE:View.VISIBLE);restore.setEnabled(!task.busy);cancel.setVisibility(task.busy?View.VISIBLE:View.GONE);cancel.setEnabled(!task.cancelled);}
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
