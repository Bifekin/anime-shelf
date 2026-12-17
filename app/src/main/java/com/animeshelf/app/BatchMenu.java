package com.animeshelf.app;
import android.app.*;
import java.util.*;

public final class BatchMenu {
    static void value(Activity a,List<Long> ids,Integer rating,Boolean favorite,Runnable done){
        run(a,List.copyOf(ids),rating,favorite,FileJobs.epoch(a),done);
    }

    static void toggleFavorite(Activity a,List<Long> ids,Runnable done){
        run(a,List.copyOf(new LinkedHashSet<>(ids)),null,null,FileJobs.epoch(a),done);
    }

    private static void run(Activity a,List<Long> ids,Integer rating,Boolean favorite,long epoch,Runnable done){
        String title=rating==null?"设置收藏":"设置评分";
        TaskUi.ResultWork<BulkMetadataEdit.ValueResult> edit=progress->{
            AppDatabase db=AppDatabase.get(a);
            // Resolve the toggle exactly once. Retries use the same target even if some pages succeeded.
            Boolean target=rating==null&&favorite==null?Boolean.valueOf(!SelectionUi.allFavorite(db,ids)):favorite;
            var result=BulkMetadataEdit.value(db,ids,rating,target,progress,epoch);
            if(!result.changed().isEmpty())try{MetadataQueue.changed(a);}
            catch(RuntimeException e){
                // The page commits and dirty markers are durable even if queue maintenance fails.
                android.util.Log.w("BatchMenu","Unable to refresh pending metadata",e);
                a.runOnUiThread(()->Ui.toast(a.getApplicationContext(),"图库已更新，待保存列表刷新失败，请重新打开"));
            }
            return result;
        };
        if(rating==null&&ids.size()<=BulkMetadataEdit.PAGE){
            TaskUi.worker.execute(()->{
                try{
                    var result=edit.run(new TaskUi.Progress(null,null));
                    a.runOnUiThread(()->finish(a,title,result,done,true));
                }catch(Exception e){a.runOnUiThread(()->Ui.toast(a.getApplicationContext(),SidecarManager.message(e)));}
            });
        }else TaskUi.result(a,title,edit,result->finish(a,title,result,done,false));
    }

    private static void finish(Activity a,String title,BulkMetadataEdit.ValueResult result,Runnable done,boolean quiet){
        if(a.isDestroyed()||a.isFinishing())return;
        if(done!=null)done.run();
        if(quiet&&result.complete()){
            Ui.toast(a,result.message());
            return;
        }
        var dialog=new GalleryDialogBuilder(a).setTitle(title).setMessage(result.message()).setPositiveButton("关闭",null);
        if(!result.complete()&&result.epoch()==FileJobs.epoch(a)){
            dialog.setNegativeButton("重试未完成项",(d,which)->
                    run(a,result.remaining(),result.rating(),result.favorite(),result.epoch(),done));
        }
        dialog.show();
    }
}
