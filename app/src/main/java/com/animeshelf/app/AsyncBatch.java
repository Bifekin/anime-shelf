package com.animeshelf.app;
import android.app.*;
import java.util.*;
public final class AsyncBatch {
    public static void tag(Activity a,List<Long> ids,Runnable done){TagEditorActivity.open(a,ids);}
    public static void album(Activity a,List<Long> ids,Runnable done){album(a,ids,new LibraryQuery(),done);}
    static void album(Activity a,List<Long> ids,LibraryQuery query,Runnable done){
        if(ids.isEmpty())return;AppDatabase db=AppDatabase.get(a);List<Models.Album> albums=new ArrayList<>();
        for(Models.Album item:Models.flattenAlbums(db.getAlbumDefinitions(false)))if(!item.smart)albums.add(item);
        String[] names=new String[albums.size()+1];for(int i=0;i<albums.size();i++)names[i]=TagAndAlbumTools.indent(albums.get(i).depth)+albums.get(i).name;names[albums.size()]="＋ 新建普通相册";
        android.widget.CheckBox scope=StackUi.range(a,ids,true);
        AlertDialog.Builder picker=new AlertDialog.Builder(a).setTitle("加入相册");
        if(scope!=null)picker.setView(scope);
        picker.setItems(names,(d,n)->StackUi.resolve(a,ids,query,scope!=null&&scope.isChecked(),chosen->{
            if(n==albums.size())TagUi.input(a,"新建相册","相册名","",name->{if(!name.isEmpty())add(a,db.createAlbum(name,null,false,null),chosen,done);});
            else add(a,albums.get(n).id,chosen,done);
        })).show();
    }
    static void add(Activity a,long album,List<Long> ids,Runnable done){
        TaskUi.run(a,"加入相册",p->{new LibraryOps(a).addAlbum(album,ids,p);return "已处理 "+ids.size()+" 张；可撤销新增的相册关系。";},done);
    }
}
