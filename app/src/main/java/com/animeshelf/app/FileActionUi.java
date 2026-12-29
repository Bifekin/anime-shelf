package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.widget.Toast;
import com.animeshelf.app.rename.RenameDialog;
import java.util.*;

/** Retains the source selection while the in-app destination picker is open. */
public final class FileActionUi extends Fragment {
    static final String TAG="file-actions";static final int DIRECTORY=41;
    List<Long> ids=new ArrayList<>();String action="";boolean pending;String convergeScope;Runnable convergeClosed;
    private StackConvergeDialog.SelectionVersion convergeVersion;
    public FileActionUi(){}
    static FileActionUi get(Activity a){Fragment old=a.getFragmentManager().findFragmentByTag(TAG);if(old instanceof FileActionUi)return (FileActionUi)old;FileActionUi next=new FileActionUi();a.getFragmentManager().beginTransaction().add(next,TAG).commitNow();return next;}
    static void show(Activity a,List<Long> selection){List<Long> ids=new ArrayList<>(selection);DisplayOptions.plain(new GalleryDialogBuilder(a).setTitle("文件操作").setItems(new String[]{"复制到其他目录","移动到其他目录","批量重命名","新建文件夹"},(d,n)->perform(a,ids,new String[]{"copy","move","rename","directory"}[n])).setNegativeButton("取消",null).show());}
    static void perform(Activity a,List<Long> selection,String action){
        List<Long> ids=selection instanceof ShuffleGrant?selection:new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty()&&!"directory".equals(action)){Ui.toast(a,"请先选择图片");return;}
        if("rename".equals(action)){RenameDialog.show(a,ids);return;}
        if(!Arrays.asList("copy","move","directory").contains(action))throw new IllegalArgumentException("未知文件操作");get(a).choose(ids,action);
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        setRetainInstance(true);
        if(state==null)return;
        action=state.getString("action","");
        pending=state.getBoolean("pending");
        convergeScope=state.getString("convergeScope");
        if("converge".equals(action))convergeVersion=new StackConvergeDialog.SelectionVersion(
                state.getLong("convergeEpoch",-1L),state.getLong("convergeVisibility",-1L));
        long[] saved=state.getLongArray("ids");
        if(saved!=null)for(long id:saved)ids.add(id);
    }
    void chooseConverge(List<Long> selection,LibraryQuery scope,Runnable closed){
        chooseConverge(selection,scope,closed,StackConvergeDialog.SelectionVersion.capture(getActivity()));
    }
    void chooseConverge(List<Long> selection,LibraryQuery scope,Runnable closed,StackConvergeDialog.SelectionVersion version){
        if(pending){Ui.toast(getActivity(),"请先完成当前目录选择");if(closed!=null)closed.run();return;}
        convergeVersion=version;
        convergeClosed=closed;
        convergeScope=scope==null?null:scope.json();
        choose(selection,"converge");
    }
    void choose(List<Long> selection,String operation){if(pending){Ui.toast(getActivity(),"请先完成当前目录选择");return;}ids=selection instanceof ShuffleGrant?selection:new ArrayList<>(selection);action=operation;pending=true;try{
        startActivityForResult(new Intent(getActivity(),DestinationPickerActivity.class).putExtra("action","converge".equals(operation)?"move":operation),DIRECTORY);
    }catch(Exception e){pending=false;ids=new ArrayList<>();action="";convergeVersion=null;Ui.toast(getActivity(),"没有可用的目录选择器");
        if(convergeClosed!=null){convergeClosed.run();convergeClosed=null;}}}
    @Override public void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        // A process restart must never restore just the numeric IDs without their grant.
        if(ids instanceof ShuffleGrant||pending&&"converge".equals(action)&&convergeVersion!=null&&convergeVersion.grant()!=null)return;
        out.putString("action",action);
        out.putString("convergeScope",convergeScope);
        if("converge".equals(action)&&convergeVersion!=null){
            out.putLong("convergeEpoch",convergeVersion.epoch());
            out.putLong("convergeVisibility",convergeVersion.visibility());
        }
        out.putBoolean("pending",pending);
        long[] saved=new long[ids.size()];
        for(int n=0;n<saved.length;n++)saved[n]=ids.get(n);
        out.putLongArray("ids",saved);
    }
    @Override public void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request!=DIRECTORY||!pending)return;pending=false;
        List<Long> selection=ids;String operation=action;ids=new ArrayList<>();action="";
        Runnable closed=convergeClosed;convergeClosed=null;
        StackConvergeDialog.SelectionVersion version=convergeVersion;convergeVersion=null;
        Activity a=getActivity();
        if(result!=Activity.RESULT_OK||data==null||a==null){if(closed!=null)closed.run();return;}
        try{String token=data.getStringExtra("directory");if(token==null)throw new IllegalArgumentException("没有选择目标文件夹");StorageAccess.Ref dir=new StorageAccess(a).fromToken(token);
            if("converge".equals(operation)){
                version.check(a);
                StackConvergeDialog.show(a,selection,LibraryQuery.parse(convergeScope),dir,closed,version);
            }else submit(a,selection,operation,dir);
        }catch(Exception e){Toast.makeText(a,"文件操作失败："+SidecarManager.message(e),Toast.LENGTH_LONG).show();if(closed!=null)closed.run();}
    }
    static void submit(Activity a,List<Long> selection,String action,StorageAccess.Ref dir){
        if("directory".equals(action)){Ui.input(a,"新建文件夹","文件夹名","",name->TaskUi.notice(a,"新建文件夹",p->{new FileOperations(a).directory(dir,name);return "新建文件夹成功";},null));return;}
        List<Long> ids=selection instanceof ShuffleGrant?selection:new ArrayList<>(selection);boolean move="move".equals(action);Context app=a.getApplicationContext();
        var stamp=FileTaskMedia.stamp(app);
        if(move||ids instanceof ShuffleGrant){
            enqueue(a,ids,dir,move,stamp,Set.of());
            return;
        }
        TaskUi.load(a,"复制",()->FileTaskMedia.hidden(AppDatabase.get(app),ids),hidden->{
            if(!stamp.current(app)){Ui.toast(a,"图库状态已变化，请重新选择");return;}
            Runnable confirmed=()->enqueue(a,ids,dir,false,stamp,hidden);
            if(hidden.isEmpty())confirmed.run();
            else Ui.confirm(a,"复制隐藏图片","新副本对外可见，原图保持隐藏。",confirmed);
        });
    }
    private static void enqueue(Activity a,List<Long> ids,StorageAccess.Ref dir,boolean move,
                                FileTaskMedia.Stamp stamp,Set<Long> hidden){
        Context app=a.getApplicationContext();
        FileWorkUi.submit(a,move?"移动":"复制",()->{
            synchronized(SidecarManager.LOCK){
                if(!stamp.current(app))throw new java.io.IOException("图库状态已变化，请重新选择");
                ShuffleGrant.require(app,ids);
                return move?FileJobs.get(app).create("MOVE",ids,dir):FileJobs.get(app).createCopy(ids,dir,hidden);
            }
        },()->BaseGalleryActivity.clearSubmittedSelection(a,ids));
    }
}
