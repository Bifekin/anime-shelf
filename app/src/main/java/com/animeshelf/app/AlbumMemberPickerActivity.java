package com.animeshelf.app;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

/** Dedicated staged multi-picker; filtering and paging do not discard chosen members. */
public final class AlbumMemberPickerActivity extends BaseGalleryActivity {
    long albumId;boolean remove,restoring;String restoreToken;String filename="";final LinkedHashSet<Long> chosen=new LinkedHashSet<>();
    MediaRecyclerView grid;MediaAdapter adapter;PagedGrid pager;MediaBrowseUi browse;TextView title,status,empty;View backBtn;ImageButton apply,search;SelectionDrag drag;int selectionGeneration;MemberJob job;
    private boolean selectingAll;
    private String target;
    private FileTaskMedia.Stamp scope;
    public static void open(android.app.Activity a,long album,boolean remove){a.startActivity(new Intent(a,AlbumMemberPickerActivity.class).putExtra("albumId",album).putExtra("remove",remove));}
    @Override protected void onCreate(Bundle saved){Ui.prepare(this);super.onCreate(saved);albumId=getIntent().getLongExtra("albumId",0);remove=getIntent().getBooleanExtra("remove",false);Models.Album album=AlbumRules.definition(AppDatabase.get(this),albumId);if(album==null||album.smart){Ui.toast(this,album==null?"相册已不存在":"请编辑规则");finish();return;}
        job=getLastNonConfigurationInstance() instanceof MemberJob?(MemberJob)getLastNonConfigurationInstance():new MemberJob(getApplicationContext());filename=saved==null?"":saved.getString("filename","");
        LinearLayout root=TagUi.column(this);root.setFitsSystemWindows(true);root.setBackgroundColor(getColor(R.color.ink));setContentView(root);Ui.blueChrome(this,root);LinearLayout top=Ui.toolbar(this,"选择图片",null,null);backBtn=top.getChildAt(0);backBtn.setOnClickListener(v->onBackPressed());title=(TextView)top.getChildAt(1);root.addView(top);search=ToolbarIcons.button(this,"search","搜索文件名",()->{});apply=ToolbarIcons.button(this,"check",remove?"移出相册":"加入相册",this::save);top.addView(search);top.addView(apply);browse=new MediaBrowseUi(this,title,search,filename,saved!=null&&saved.getBoolean("expanded"),text->{filename=text;reload();});
        scope=FileTaskMedia.stamp(this);
        if(saved!=null&&saved.getLong("scopeEpoch",scope.epoch())!=scope.epoch()){
            Ui.toast(this,"图库已变更，请重新选择");finish();return;
        }
        target=(remove?"移出「":"加入「")+album.name+"」";
        status=Ui.muted(this,target);status.setPadding(Ui.dp(this,12),Ui.dp(this,6),Ui.dp(this,12),Ui.dp(this,6));root.addView(status);FrameLayout area=new FrameLayout(this);grid=new MediaRecyclerView(this);adapter=new MediaAdapter(this);grid.setMediaAdapter(adapter);grid.setPresentationEnabled(false);grid.setMediaColumns(MediaPresentation.compactColumns(this));area.addView(grid);empty=Ui.muted(this,"没有匹配的图片");empty.setGravity(Gravity.CENTER);area.addView(empty,new FrameLayout.LayoutParams(-1,-1));root.addView(area,new LinearLayout.LayoutParams(-1,0,1));
        Ui.themeOverlay(status,GalleryTone.of(this).card);
        Ui.themeText(status,GalleryTone.of(this).card);
        Ui.themeText(empty,android.graphics.Color.TRANSPARENT);
        pager=new PagedGrid(this,grid,adapter,count->renderSelection());
        pager.forceExpanded();
        drag=new SelectionDrag(grid,adapter,()->{
            invalidateToggle();
            chosen.clear();chosen.addAll(adapter.getSelected());renderSelection();
        });
        grid.setOnMediaClickListener(position->{
            if(job.busy||restoring)return;
            invalidateToggle();
            long id=adapter.getItem(position).id;
            if(!chosen.remove(id))chosen.add(id);
            drag.tapped(position);renderSelection();
        });
        title.setOnClickListener(v->toggleAll());
        if(saved!=null&&saved.getString("selection")!=null){String token=saved.getString("selection");restoreToken=token;restoring=true;TaskUi.worker.execute(()->{try{List<Long> restored=SelectionStore.read(this,token);runOnUiThread(()->{if(isDestroyed()||isFinishing())return;chosen.addAll(restored);restoring=false;restoreToken=null;renderSelection();});}catch(Exception e){runOnUiThread(()->{if(!isDestroyed()){restoring=false;restoreToken=null;renderSelection();Ui.toast(this,"选择记录未能恢复，请重新选择");}});}});}reload();
    }
    LibraryQuery query(){LibraryQuery q=new LibraryQuery();if(remove){q.mode="album";q.id=albumId;}q.filename=filename;DisplayOptions.apply(this,q);return q;}
    private void invalidateToggle(){selectionGeneration++;selectingAll=false;job.error=null;}
    void reload(){
        invalidateToggle();
        if(pager!=null){pager.filter(query());renderJob();}
    }
    void renderSelection(){
        if(adapter==null)return;
        adapter.getSelected().clear();adapter.getSelected().addAll(chosen);
        boolean active=!chosen.isEmpty();
        adapter.setSelectionMode(active);
        if(backBtn instanceof TextView tv){
            if(active)SelectionUi.applyCloseButton(tv,"取消选择",null);
            else{Ui.setVectorIcon(tv,R.drawable.ic_nav_back);tv.setContentDescription(getString(R.string.common_back));tv.setTooltipText(getString(R.string.common_back));}
        }
        int total=pager==null?0:pager.total;
        if(active){
            SelectionUi.bindCountButton(title,chosen.size(),total,"张",this::toggleAll);
            title.setText(getString(R.string.album_member_selection_title,chosen.size()));
            title.setContentDescription(getString(R.string.album_member_selection_hint,chosen.size()));
        }else{
            title.setText("选择图片");
            MarqueeTitleUi.enable(title);
            title.setContentDescription("点击全选当前结果");
            title.setOnClickListener(v->toggleAll());
        }
        empty.setVisibility(pager==null||pager.total==0?View.VISIBLE:View.GONE);
        if(job!=null)renderJob();
    }
    void toggleAll(){
        if(job.busy||restoring||selectingAll)return;
        LibraryQuery spec=query();
        int token=++selectionGeneration;
        selectingAll=true;job.error=null;renderJob();
        TaskUi.worker.execute(()->{
            try{
                List<Long> ids=spec.ids(AppDatabase.get(this));
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing()||token!=selectionGeneration)return;
                    selectingAll=false;
                    if(!scope.current(this)){renderJob();return;}
                    if(chosen.containsAll(ids)){for(Long id:ids)chosen.remove(id);}
                    else chosen.addAll(ids);
                    renderSelection();
                });
            }catch(Exception e){
                runOnUiThread(()->{
                    if(!isDestroyed()&&!isFinishing()&&token==selectionGeneration){
                        selectingAll=false;renderJob();Ui.toast(this,SidecarManager.message(e));
                    }
                });
            }
        });
    }
    void save(){
        if(job.busy||restoring||selectingAll||chosen.isEmpty()||!scope.current(this))return;
        job.start(albumId,new ArrayList<>(chosen),remove,scope);renderJob();
    }
    void renderJob(){
        if(job==null||apply==null)return;
        boolean live=scope.current(this);
        boolean enabled=!job.busy&&!restoring&&live;
        apply.setEnabled(enabled&&!selectingAll&&!chosen.isEmpty());
        search.setEnabled(enabled);browse.input.setEnabled(enabled);grid.setEnabled(enabled);
        if(job.busy)status.setText("正在保存相册关系…");
        else if(job.done){setResult(RESULT_OK);Ui.toast(this,(remove?"已移出 ":"已加入 ")+job.count+" 张");finish();}
        else if(!live)status.setText("图库或可见范围已变化，请返回重选");
        else if(job.error!=null)status.setText(job.error);
        else if(restoring)status.setText("正在恢复选择…");
        else{
            int current=0;
            if(pager!=null)for(long id:chosen)if(pager.hasSearchId(id))current++;
            status.setText(getString(R.string.album_member_selection_status,target,chosen.size(),current,
                    pager==null?0:pager.total,selectingAll?getString(R.string.album_member_selecting_all):""));
        }
    }
    @Override protected void onStart(){super.onStart();if(job!=null){job.listener=new WeakReference<>(this);renderJob();}}
    @Override protected void onFilesChanged(){reload();}
    @Override public Object onRetainNonConfigurationInstance(){return job;}
    @Override public void onBackPressed(){if(job!=null&&job.busy){Ui.toast(this,"正在保存，请稍候");return;}if(browse!=null&&browse.expanded()){browse.toggle();return;}if(!chosen.isEmpty())TagUi.confirm(this,"放弃本次选择？","相册关系尚未保存。",this::finish);else super.onBackPressed();}
    @Override protected void onSaveInstanceState(Bundle out){out.putLong("scopeEpoch",scope.epoch());out.putString("filename",filename);out.putBoolean("expanded",browse!=null&&browse.expanded());try{out.putString("selection",restoring?restoreToken:SelectionStore.save(this,new ArrayList<>(chosen)));}catch(Exception ignored){}super.onSaveInstanceState(out);}
    @Override protected void onDestroy(){selectionGeneration++;if(job!=null&&job.listener.get()==this)job.listener.clear();if(pager!=null)pager.close();super.onDestroy();}
    static final class MemberJob {
        final Context context;final Handler main=new Handler(Looper.getMainLooper());volatile boolean busy,done;volatile String error;volatile int count;WeakReference<AlbumMemberPickerActivity> listener=new WeakReference<>(null);
        MemberJob(Context c){context=c;}
        void start(long album,List<Long> ids,boolean remove,FileTaskMedia.Stamp scope){if(busy)return;busy=true;done=false;error=null;TaskUi.worker.execute(()->{try{count=AlbumMembers.change(context,album,ids,remove,scope);done=true;context.sendBroadcast(new Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));}catch(Exception e){error=SidecarManager.message(e);}finally{busy=false;main.post(()->{AlbumMemberPickerActivity a=listener.get();if(a!=null&&!a.isDestroyed())a.renderJob();});}});}
    }
}
