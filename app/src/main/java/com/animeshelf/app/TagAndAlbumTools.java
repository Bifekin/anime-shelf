package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import org.json.JSONArray;
import java.util.*;
import java.util.function.Consumer;

public final class TagAndAlbumTools {
    static String indent(int n){StringBuilder s=new StringBuilder();for(int i=0;i<Math.min(10,n);i++)s.append("  ");return s.toString();}
    public static void tags(Activity a){
        TagPicker.choose(a,name->{long id=new LibraryOps(a).resolveTag(name);TagGroupUi.tagMenu(a,AppDatabase.get(a).getTag(id),()->{});});
    }
    public static void groups(Activity a){TagGroupUi.manage(a,()->{});}
    static void chooseAlbum(Activity a,long except,Consumer<Models.Album> selected){
        List<Models.Album> albums=new ArrayList<>();for(Models.Album x:Models.flattenAlbums(AppDatabase.get(a).getAlbums()))if(!x.smart&&x.id!=except)albums.add(x);
        String[] names=new String[albums.size()+1];names[0]="顶层（没有父相册）";for(int i=0;i<albums.size();i++)names[i+1]=indent(albums.get(i).depth)+albums.get(i).name;
        new AlertDialog.Builder(a).setTitle("选择相册").setItems(names,(d,n)->selected.accept(n==0?null:albums.get(n-1))).show();
    }
    static boolean descendant(AppDatabase db,long node,long ancestor){
        Set<Long> seen=new HashSet<>();Long current=node;while(current!=null){
            if(current==ancestor||!seen.add(current))return true;Models.Album a=db.getAlbum(current);current=a==null?null:a.parentId;
        }return false;
    }
    public static void albums(Activity a){
        AppDatabase db=AppDatabase.get(a);List<Models.Album> albums=Models.flattenAlbums(db.getAlbums());String[] names=new String[albums.size()];
        for(int i=0;i<names.length;i++)names[i]=indent(albums.get(i).depth)+albums.get(i).name;
        new AlertDialog.Builder(a).setTitle("相册管理").setItems(names,(dialog,index)->{
            Models.Album album=albums.get(index);new AlertDialog.Builder(a).setTitle(album.name)
            .setItems(new String[]{"重命名","移动到上级相册","置顶","设置封面","合并到其他普通相册","固定智能结果为普通相册","删除相册（保留图片）"},(d,n)->{
                if(n==0)Ui.input(a,"重命名","名称",album.name,name->{if(!name.isEmpty())db.renameAlbum(album.id,name);});
                if(n==1)chooseAlbum(a,album.id,target->{
                    if(target!=null&&descendant(db,target.id,album.id)){Ui.toast(a,"不能移动到自身或子相册");return;}
                    ContentValues v=new ContentValues();if(target==null)v.putNull("parent_id");else v.put("parent_id",target.id);db.getWritableDatabase().update("albums",v,"id=?",new String[]{""+album.id});
                });
                if(n==2)db.getWritableDatabase().execSQL("UPDATE albums SET sort_order=(SELECT COALESCE(MIN(sort_order),0)-1 FROM albums) WHERE id=?",new Object[]{album.id});
                if(n==3)MediaPicker.choose(a,new LibraryQuery(),m->db.getWritableDatabase().execSQL("UPDATE albums SET cover_media_id=? WHERE id=?",new Object[]{m.id,album.id}));
                if(n==4){
                    if(album.smart){Ui.toast(a,"请先把智能相册结果固定为普通相册");return;}
                    chooseAlbum(a,album.id,target->{if(target==null)return;
                        if(descendant(db,target.id,album.id)){Ui.toast(a,"不能合并到子相册");return;}
                        Ui.confirm(a,"合并相册","合并到 "+target.name+"；图片不会复制。",()->TaskUi.run(a,"合并相册",p->{
                            LibraryQuery q=new LibraryQuery();q.mode="album";q.id=album.id;db.addToAlbum(target.id,q.ids(db));
                            db.getWritableDatabase().execSQL("UPDATE albums SET parent_id=? WHERE parent_id=?",new Object[]{target.id,album.id});db.deleteAlbum(album.id);return "合并完成";
                        },null));
                    });
                }
                if(n==5){if(!album.smart){Ui.toast(a,"这是普通相册");return;}
                    Ui.input(a,"固定结果","新相册名",album.name+"（固定）",name->TaskUi.run(a,"固定结果",p->{LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=album.ruleJson;
                        long id=db.createAlbum(name,album.parentId,false,null);db.addToAlbum(id,q.ids(db));return "已创建普通相册";},null));}
                if(n==6)Ui.confirm(a,"删除相册","子相册上移，图片保留。",()->db.deleteAlbum(album.id));
            }).show();
        }).show();
    }
    public static void removeFromAlbum(Activity a,long album,Runnable done){
        LibraryQuery q=new LibraryQuery();q.mode="album";q.id=album;MediaPicker.choose(a,q,m->{AppDatabase.get(a).removeFromAlbum(album,Collections.singletonList(m.id));done.run();});
    }
    public static void reorder(Activity a,long album,Runnable done){
        LibraryQuery q=new LibraryQuery();q.mode="album";q.id=album;q.sort="manual";
        MediaPicker.choose(a,q,m->Ui.input(a,"调整顺序","目标序号（从 1 开始）","1",number->TaskUi.run(a,"调整顺序",p->{
            int target=Integer.parseInt(number);List<Long> ids=q.ids(AppDatabase.get(a));if(target<1||target>ids.size())throw new Exception("序号超出范围");
            ids.remove(m.id);ids.add(target-1,m.id);SQLiteDatabase sql=AppDatabase.get(a).getWritableDatabase();sql.beginTransaction();
            try{for(int i=0;i<ids.size();i++)sql.execSQL("UPDATE album_items SET position=? WHERE album_id=? AND media_id=?",new Object[]{i,album,ids.get(i)});sql.setTransactionSuccessful();}finally{sql.endTransaction();}
            a.getSharedPreferences("display",0).edit().putString("sort","manual").apply();return "已调整";
        },done)));
    }
}
