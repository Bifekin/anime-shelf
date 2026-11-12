package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.widget.Toast;
import java.util.*;

/** Retains the source selection while the in-app destination picker is open. */
public final class FileActionUi extends Fragment {
    static final String TAG="file-actions";static final int DIRECTORY=41;
    List<Long> ids=new ArrayList<>();String action="",task;boolean pending;
    final BroadcastReceiver completion=new BroadcastReceiver(){public void onReceive(Context c,Intent i){checkCompletion();}};
    @Override public void onStart(){super.onStart();IntentFilter f=new IntentFilter(getActivity().getPackageName()+".FILES_CHANGED");if(android.os.Build.VERSION.SDK_INT>=33)getActivity().registerReceiver(completion,f,Context.RECEIVER_NOT_EXPORTED);else getActivity().registerReceiver(completion,f);}
    @Override public void onStop(){getActivity().unregisterReceiver(completion);super.onStop();}
    @Override public void onResume(){super.onResume();checkCompletion();}
    void track(String id){task=id;checkCompletion();}
    void checkCompletion(){
        Activity a=getActivity();String id=task;
        if(!(a instanceof BaseGalleryActivity)||id==null)return;
        TaskUi.worker.execute(()->{
            Set<Long> submitted=new HashSet<>();
            boolean move=false;
            try(android.database.Cursor q=FileJobs.get(a).getReadableDatabase().rawQuery(
                    "SELECT i.media_id,t.operation FROM tasks t JOIN items i ON i.task_id=t.id WHERE t.id=? "
                    +"AND i.status='DONE' AND (t.status='COMPLETE' "
                    +"OR (t.operation='MOVE' AND t.status IN('PARTIAL','PAUSED')))",new String[]{id})){
                while(q.moveToNext()){
                    submitted.add(q.getLong(0));
                    move="MOVE".equals(q.getString(1));
                }
            }
            boolean moved=move;
            if(!submitted.isEmpty())a.runOnUiThread(()->{
                if(!id.equals(task)||getActivity()!=a||a.isDestroyed())return;
                task=null;
                BaseGalleryActivity gallery=(BaseGalleryActivity)a;
                if(moved)gallery.fileMoveCompleted(submitted);
                else gallery.fileSelectionCompleted(submitted);
            });
        });
    }
    public FileActionUi(){}
    static FileActionUi get(Activity a){Fragment old=a.getFragmentManager().findFragmentByTag(TAG);if(old instanceof FileActionUi)return (FileActionUi)old;FileActionUi next=new FileActionUi();a.getFragmentManager().beginTransaction().add(next,TAG).commitNow();return next;}
    static void show(Activity a,List<Long> selection){List<Long> ids=new ArrayList<>(selection);DisplayOptions.plain(new AlertDialog.Builder(a).setTitle("文件操作").setItems(new String[]{"复制到其他目录","移动到其他目录","批量重命名","新建文件夹"},(d,n)->perform(a,ids,new String[]{"copy","move","rename","directory"}[n])).setNegativeButton("取消",null).show());}
    static void perform(Activity a,List<Long> selection,String action){
        List<Long> ids=new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty()&&!"directory".equals(action)){Ui.toast(a,"请先选择图片");return;}
        if("rename".equals(action)){RenameDialog.show(a,ids);return;}
        if(!Arrays.asList("copy","move","directory").contains(action))throw new IllegalArgumentException("未知文件操作");get(a).choose(ids,action);
    }
    @Override public void onCreate(Bundle state){super.onCreate(state);setRetainInstance(true);if(state!=null){task=state.getString("task");action=state.getString("action","");pending=state.getBoolean("pending");long[] saved=state.getLongArray("ids");if(saved!=null)for(long id:saved)ids.add(id);}}
    void choose(List<Long> selection,String operation){if(pending){Ui.toast(getActivity(),"请先完成当前目录选择");return;}ids=new ArrayList<>(selection);action=operation;pending=true;try{
        startActivityForResult(new Intent(getActivity(),DestinationPickerActivity.class).putExtra("action",operation),DIRECTORY);
    }catch(Exception e){pending=false;Ui.toast(getActivity(),"没有可用的目录选择器");}}
    @Override public void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putString("task",task);out.putString("action",action);out.putBoolean("pending",pending);long[] saved=new long[ids.size()];for(int n=0;n<saved.length;n++)saved[n]=ids.get(n);out.putLongArray("ids",saved);}
    @Override public void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request!=DIRECTORY||!pending)return;pending=false;
        List<Long> selection=new ArrayList<>(ids);String operation=action;ids.clear();action="";if(result!=Activity.RESULT_OK||data==null)return;Activity a=getActivity();if(a==null)return;
        try{String token=data.getStringExtra("directory");if(token==null)throw new IllegalArgumentException("没有选择目标文件夹");StorageAccess.Ref dir=new StorageAccess(a).fromToken(token);submit(a,selection,operation,dir);
        }catch(Exception e){Toast.makeText(a,"文件操作失败："+SidecarManager.message(e),Toast.LENGTH_LONG).show();}
    }
    static void submit(Activity a,List<Long> selection,String action,StorageAccess.Ref dir){
        if("directory".equals(action)){Ui.input(a,"新建文件夹","文件夹名","",name->TaskUi.notice(a,"新建文件夹",p->{new FileOperations(a).directory(dir,name);return "新建文件夹成功";},null));return;}
        List<Long> ids=new ArrayList<>(selection);String operation="move".equals(action)?"MOVE":"COPY";Context app=a.getApplicationContext();FileActionUi controller=get(a);String request=UUID.randomUUID().toString();controller.task=request;FileWorkUi.submitTracked(a,"MOVE".equals(operation)?"移动":"复制",()->FileJobs.get(app).create(operation,ids,dir,request),id->controller.checkCompletion());
    }
}
