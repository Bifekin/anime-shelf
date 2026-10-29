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
        albums(a,()->{});
    }
    public static void albums(Activity a,Runnable changed){a.startActivity(new Intent(a,AlbumManagementActivity.class));}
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
