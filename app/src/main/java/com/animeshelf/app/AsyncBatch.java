package com.animeshelf.app;
import android.app.*;
import java.util.*;
public final class AsyncBatch {
    public static void tag(Activity a,List<Long> ids,Runnable done){TagEditorActivity.open(a,ids);}
    public static void album(Activity a,List<Long> ids,Runnable done){
        if(ids.isEmpty())return;
        AppDatabase db=AppDatabase.get(a);
        List<Long> picked=ids instanceof ShuffleGrant?ids:new ArrayList<>(new LinkedHashSet<>(ids));
        var scope=FileTaskMedia.stamp(a);
        TaskUi.loadRead(a,"读取相册",()->SmartAlbumReferences.choices(db,true,0,true),albums->{
            if(!scope.current(a)){Ui.toast(a,"图库或可见范围已变化，请重新选择");return;}
            String[] names=new String[albums.size()+1];
            for(int i=0;i<albums.size();i++)names[i]=albums.get(i).name;
            names[albums.size()]="＋ 新建普通相册";
            new GalleryDialogBuilder(a).setTitle("加入相册").setItems(names,(d,n)->{
                if(n==albums.size())TagUi.input(a,"新建相册","相册名","",name->{
                    if(!name.isEmpty())add(a,0,name,picked,scope,done);
                });
                else add(a,albums.get(n).id,null,picked,scope,done);
            }).show();
        });
    }
    private static void add(Activity a,long album,String create,List<Long> ids,FileTaskMedia.Stamp scope,Runnable done){
        TaskUi.run(a,"加入相册",p->{
            if(!scope.current(a))throw new IllegalStateException("图库或可见范围已变化，请重新选择");
            ShuffleGrant.require(a,ids);
            long target=create==null?album:AppDatabase.get(a).createAlbum(create,null,false,null);
            int count=new LibraryOps(a).addAlbum(target,ids,p);
            return count==0?"所选图片已在相册中":"已加入 "+count+" 张，可撤销新增的相册关系。";
        },done);
    }
}
