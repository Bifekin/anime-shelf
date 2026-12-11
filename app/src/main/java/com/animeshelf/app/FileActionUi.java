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
    List<Long> ids=new ArrayList<>();String action="";boolean pending;
    private List<Long> selectedStacks=List.of();
    private String stackQuery;
    private int expandedCount;
    public FileActionUi(){}
    static FileActionUi get(Activity a){Fragment old=a.getFragmentManager().findFragmentByTag(TAG);if(old instanceof FileActionUi)return (FileActionUi)old;FileActionUi next=new FileActionUi();a.getFragmentManager().beginTransaction().add(next,TAG).commitNow();return next;}
    static void show(Activity a,List<Long> selection){List<Long> ids=new ArrayList<>(selection);DisplayOptions.plain(new AlertDialog.Builder(a).setTitle("文件操作").setItems(new String[]{"复制到其他目录","移动到其他目录","批量重命名","新建文件夹"},(d,n)->perform(a,ids,new String[]{"copy","move","rename","directory"}[n])).setNegativeButton("取消",null).show());}
    static void perform(Activity a,List<Long> selection,String action){perform(a,selection,action,new LibraryQuery());}
    static void perform(Activity a,List<Long> selection,String action,LibraryQuery query){
        List<Long> ids=new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty()&&!"directory".equals(action)){Ui.toast(a,"请先选择图片");return;}
        if("rename".equals(action)){
            if(StackUi.targets(selection)==null)RenameDialog.show(a,ids);
            else a.startActivityForResult(StackUi.attach(new Intent(a,com.animeshelf.app.rename.BatchRenameActivity.class)
                    .putExtra("selection",SelectionStore.save(a,ids)),selection,query),com.animeshelf.app.rename.BatchRenameActivity.REQUEST);
            return;
        }
        if(!Arrays.asList("copy","move","directory").contains(action))throw new IllegalArgumentException("未知文件操作");
        get(a).choose(ids,action,StackUi.targets(selection),query);
    }
    @Override public void onCreate(Bundle state){super.onCreate(state);setRetainInstance(true);if(state!=null){action=state.getString("action","");pending=state.getBoolean("pending");stackQuery=state.getString("stackQuery");expandedCount=state.getInt("expandedCount");
        long[] groups=state.getLongArray("stacks");if(groups!=null)selectedStacks=Arrays.stream(groups).boxed().collect(java.util.stream.Collectors.toList());
        long[] saved=state.getLongArray("ids");if(saved!=null)for(long id:saved)ids.add(id);}}
    void choose(List<Long> selection,String operation){choose(selection,operation,null,new LibraryQuery());}
    void choose(List<Long> selection,String operation,StackSelection.Targets targets,LibraryQuery query){if(pending){Ui.toast(getActivity(),"请先完成当前目录选择");return;}ids=new ArrayList<>(selection);action=operation;pending=true;try{
        stackQuery=query.json();selectedStacks=targets==null?List.of():targets.stacks;expandedCount=targets==null?0:targets.expandedSize;
        startActivityForResult(new Intent(getActivity(),DestinationPickerActivity.class).putExtra("action",operation)
                .putExtra("stackMembers",expandedCount),DIRECTORY);
    }catch(Exception e){pending=false;Ui.toast(getActivity(),"没有可用的目录选择器");}}
    @Override public void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putString("action",action);out.putBoolean("pending",pending);out.putString("stackQuery",stackQuery);out.putInt("expandedCount",expandedCount);
        out.putLongArray("stacks",selectedStacks.stream().mapToLong(Long::longValue).toArray());long[] saved=new long[ids.size()];for(int n=0;n<saved.length;n++)saved[n]=ids.get(n);out.putLongArray("ids",saved);}
    @Override public void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request!=DIRECTORY||!pending)return;pending=false;
        List<Long> selection=new ArrayList<>(ids);String operation=action;ids.clear();action="";if(result!=Activity.RESULT_OK||data==null)return;Activity a=getActivity();if(a==null)return;
        try{String token=data.getStringExtra("directory");if(token==null)throw new IllegalArgumentException("没有选择目标文件夹");StorageAccess.Ref dir=new StorageAccess(a).fromToken(token);
            List<Long> groups=selectedStacks;
            LibraryQuery query=LibraryQuery.parse(stackQuery);
            if(!groups.isEmpty()&&data.getBooleanExtra("wholeStack",false)){
                TaskUi.load(a,"读取所选版本",()->new StackRepository(AppDatabase.get(a)).expand(selection,groups,query),
                        expanded->submit(a,expanded,operation,dir));
            }else submit(a,selection,operation,dir);
        }catch(Exception e){Toast.makeText(a,"文件操作失败："+SidecarManager.message(e),Toast.LENGTH_LONG).show();}
    }
    static void submit(Activity a,List<Long> selection,String action,StorageAccess.Ref dir){
        if("directory".equals(action)){Ui.input(a,"新建文件夹","文件夹名","",name->TaskUi.notice(a,"新建文件夹",p->{new FileOperations(a).directory(dir,name);return "新建文件夹成功";},null));return;}
        List<Long> ids=new ArrayList<>(selection);boolean move="move".equals(action);Context app=a.getApplicationContext();
        Runnable submit=()->FileWorkUi.submit(a,move?"移动":"复制",()->FileJobs.get(app).create(move?"MOVE":"COPY",ids,dir),
                ()->BaseGalleryActivity.clearSubmittedSelection(a,ids));
        if(!move&&ids.stream().anyMatch(id->{Models.MediaItem m=AppDatabase.get(a).getMedia(id);return m!=null&&m.hidden;}))
            Ui.confirm(a,"复制隐藏图片","新副本对外可见，原图保持隐藏。",submit);
        else submit.run();
    }
}
