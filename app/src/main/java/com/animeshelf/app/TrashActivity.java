package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.widget.*;
import java.util.*;

/** Ask for a missing folder grant before touching any selected file. */
public final class TrashActivity extends BaseGalleryActivity {
    static final int DIRECTORY=7292,JOB=7399;List<Long> ids;StorageAccess storage;TextView status;boolean waiting,purge;int completed;String taskRequest,task;
    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);storage=new StorageAccess(this);purge=getIntent().getBooleanExtra("purge",false);
        taskRequest=saved==null?UUID.randomUUID().toString():saved.getString("taskRequest",UUID.randomUUID().toString());task=saved==null?null:saved.getString("task");
        try{ids=SelectionStore.read(this,getIntent().getStringExtra("selection"));if(ids.isEmpty())throw new IllegalArgumentException("没有选择图片");}catch(Exception error){Ui.toast(this,SidecarManager.message(error));finish();return;}
        LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setFitsSystemWindows(true);body.addView(Ui.toolbar(this,purge?"永久删除":"移入回收站",null,null));status=Ui.muted(this,"正在核对 "+ids.size()+" 张图片及所在文件夹…");status.setPadding(Ui.dp(this,20),Ui.dp(this,20),Ui.dp(this,20),Ui.dp(this,20));body.addView(status);setContentView(body);Ui.blueChrome(this,body);
        waiting=saved!=null&&saved.getBoolean("waiting");if(task!=null){status.setText("文件任务已记录，可在任务页查看进度及未完成项目。");Button open=Ui.button(this,"查看文件任务");body.addView(open);open.setOnClickListener(v->openTask());}else if(!waiting)preflight();
    }
    void preflight(){
        TaskUi.load(this,"检查图片目录",()->{
            AppDatabase db=AppDatabase.get(this);for(long id:ids){Models.MediaItem media=db.getMedia(id);if(media==null)throw new IllegalArgumentException("图片记录已变化，请返回图库刷新");if(purge)TrashPurger.requireBucket(media);try{storage.writableDirectory(media);}catch(StorageAccess.DirectoryAccessRequired missing){return media;}}return null;
        },missing->{if(missing==null)move();else requestFolder(missing);});
    }
    void requestFolder(Models.MediaItem media){
        String path=FolderUtils.normalize(media.relativePath);status.setText("需要文件写入权限："+path);
        AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("授权后继续"+(purge?"永久删除":"移入回收站"))
            .setMessage("一次授权可覆盖散落在多个文件夹中的图片和标注文件。也可选择包含它们的上级文件夹，一次覆盖其所有子文件夹。\n\n当前缺少权限："+path);
        if(android.os.Build.VERSION.SDK_INT>=30&&!StorageAccess.allFilesAccess())dialog.setPositiveButton("一次授权本机文件",(d,n)->{waiting=FilePermissionUi.open(this);if(!waiting)requestFolder(media);});
        dialog.setNeutralButton("授权上级文件夹",(d,n)->pickFolder(media)).setNegativeButton("取消",(d,n)->finish()).setOnCancelListener(d->finish()).show();
    }
    void pickFolder(Models.MediaItem media){
        waiting=true;Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        String relative=media.relativePath==null?"":media.relativePath;int trash=relative.indexOf(".animeshelf-trash/");if(trash>=0)relative=relative.substring(0,trash);while(relative.endsWith("/"))relative=relative.substring(0,relative.length()-1);
        intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",media.volume+":"+relative));
        try{startActivityForResult(intent,DIRECTORY);}catch(ActivityNotFoundException error){waiting=false;status.setText("系统文件夹选择器不可用，请开启统一文件授权后重试");}
    }
    void move(){
        TaskUi.load(this,"记录文件任务",()->FileJobs.get(this).create(purge?"PURGE":"TRASH",ids,null,taskRequest),id->{task=id;openTask();FileJobService.start(this,id);});
    }
    void openTask(){startActivityForResult(new Intent(this,FileJobsActivity.class).putExtra("task",task),JOB);}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);
        if(request==JOB){for(FileJobs.Item item:FileJobs.get(this).items(task))if("DONE".equals(item.status))completed++;if(completed>0)setResult(RESULT_OK);finish();return;}
        if(request==FilePermissionUi.REQUEST){waiting=false;if(StorageAccess.allFilesAccess()){preflight();}else{status.setText("尚未开启统一授权，文件没有改动。");new AlertDialog.Builder(this).setTitle("尚未授权").setMessage("可以开启统一文件授权，或授权包含多张图片的上级文件夹。取消会保留所有文件。").setPositiveButton("选择授权方式",(d,n)->preflight()).setNegativeButton("取消",(d,n)->finish()).setOnCancelListener(d->finish()).show();}return;}
        if(request!=DIRECTORY)return;waiting=false;if(result!=RESULT_OK||data==null){finish();return;}try{storage.grant(data);preflight();}catch(Exception error){status.setText(SidecarManager.message(error));new AlertDialog.Builder(this).setTitle("目录尚未授权").setMessage(SidecarManager.message(error)).setPositiveButton("重试",(d,n)->preflight()).setNegativeButton("返回",(d,n)->finish()).show();}}
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("waiting",waiting);out.putString("taskRequest",taskRequest);out.putString("task",task);super.onSaveInstanceState(out);}
}
