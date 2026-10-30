package com.animeshelf.app;
import android.app.*;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Shared album actions for root cards, nested cards and management rows. */
final class AlbumUi {
    static void changed(Activity a,Runnable refresh){a.sendBroadcast(new Intent(a.getPackageName()+".FILES_CHANGED").setPackage(a.getPackageName()));refresh.run();}
    static void open(Activity a,Models.Album album){a.startActivity(new Intent(a,GalleryActivity.class).putExtra("mode",album.smart?"smart":"album").putExtra("id",album.id).putExtra("title",album.name).putExtra("rule",album.ruleJson));}
    static void ordinary(Activity a,Long parent,Runnable refresh){TagUi.input(a,"新建普通相册","相册名称","",name->{long id=AppDatabase.get(a).createAlbum(name,parent,false,null);if(id<=0)throw new IllegalStateException("无法创建相册");changed(a,refresh);});}
    static void smart(Activity a,Long parent){Intent intent=new Intent(a,SmartAlbumActivity.class);if(parent!=null)intent.putExtra("parentId",parent);a.startActivity(intent);}
    static void create(Activity a,View anchor,Long parent,Runnable refresh){PopupMenu menu=new PopupMenu(a,anchor);createItems(a,menu.getMenu(),parent,refresh);menu.show();}
    static void createItems(Activity a,Menu menu,Long parent,Runnable refresh){menu.add(2,30,0,"新建普通相册").setOnMenuItemClickListener(item->{ordinary(a,parent,refresh);return true;});menu.add(2,31,1,"新建智能相册").setOnMenuItemClickListener(item->{smart(a,parent);return true;});}
    static PopupMenu menu(Activity a,View anchor,Models.Album album,Runnable refresh){
        PopupMenu menu=new PopupMenu(a,anchor);menu.getMenu().add("打开").setOnMenuItemClickListener(item->{open(a,album);return true;});
        menu.getMenu().add("重命名").setOnMenuItemClickListener(item->{TagUi.input(a,"重命名相册","相册名称",album.name,name->{AppDatabase.get(a).renameAlbum(album.id,name);changed(a,refresh);});return true;});
        if(album.smart)menu.getMenu().add("编辑规则").setOnMenuItemClickListener(item->{a.startActivity(new Intent(a,SmartAlbumActivity.class).putExtra("albumId",album.id));return true;});
        if(!album.smart)memberItems(a,menu.getMenu(),album.id);
        createItems(a,menu.getMenu().addSubMenu("新建子相册"),album.id,refresh);
        menu.getMenu().add("移动相册").setOnMenuItemClickListener(item->{move(a,album,refresh);return true;});
        menu.getMenu().add("缩略图设置").setOnMenuItemClickListener(item->{CategoryCovers.albumMenu(a,album,refresh);return true;});
        menu.getMenu().add(album.sortOrder<0?"取消置顶":"置顶").setOnMenuItemClickListener(item->{TaskUi.run(a,"相册置顶",p->{AppDatabase db=AppDatabase.get(a);AlbumOps.require(db,album.id);if(album.sortOrder<0)db.getWritableDatabase().execSQL("UPDATE albums SET sort_order=0 WHERE id=?",new Object[]{album.id});else AlbumOps.pin(db,album.id);return album.sortOrder<0?"已取消置顶。":"已置顶。";},()->changed(a,refresh));return true;});
        if(album.smart)menu.getMenu().add("固定当前结果为普通相册").setOnMenuItemClickListener(item->{TagUi.input(a,"固定当前结果","新相册名称",album.name+"（固定）",name->TaskUi.run(a,"固定当前结果",p->{AlbumOps.freeze(AppDatabase.get(a),album.id,name);return "已创建普通相册，原智能相册保留。";},()->changed(a,refresh)));return true;});
        else menu.getMenu().add("合并到其他普通相册").setOnMenuItemClickListener(item->{merge(a,album,refresh);return true;});
        menu.getMenu().add("删除相册").setOnMenuItemClickListener(item->{remove(a,album,refresh);return true;});menu.show();return menu;
    }
    static void edit(Activity a,Models.Album album,Runnable refresh){if(album.smart){a.startActivity(new Intent(a,SmartAlbumActivity.class).putExtra("albumId",album.id));return;}LinearLayout body=TagUi.column(a);body.setPadding(Ui.dp(a,20),Ui.dp(a,8),Ui.dp(a,20),Ui.dp(a,8));body.addView(Ui.muted(a,"相册名称："));EditText input=new EditText(a);input.setSingleLine(true);input.setText(album.name);input.selectAll();body.addView(input);AlertDialog dialog=new AlertDialog.Builder(a).setTitle("编辑相册").setView(body).setPositiveButton("确定",null).setNegativeButton("取消",null).create();dialog.show();dialog.getButton(-1).setOnClickListener(v->{try{AppDatabase.get(a).renameAlbum(album.id,input.getText().toString());AlbumUi.changed(a,refresh);dialog.dismiss();}catch(Exception e){input.setError(SidecarManager.message(e));}});}
    static void move(Activity a,Models.Album album,Runnable refresh){TaskUi.load(a,"读取相册",()->{AppDatabase db=AppDatabase.get(a);List<Models.Album> albums=Models.flattenAlbums(db.getAlbums());albums.removeIf(item->AlbumOps.descendant(db,item.id,album.id));return albums;},albums->{String[] names=new String[albums.size()+1];names[0]="顶层（没有父相册）";for(int i=0;i<albums.size();i++)names[i+1]=TagAndAlbumTools.indent(albums.get(i).depth)+albums.get(i).name;new AlertDialog.Builder(a).setTitle("移动相册到").setItems(names,(dialog,n)->TaskUi.run(a,"移动相册",p->{AlbumOps.move(AppDatabase.get(a),album.id,n==0?null:albums.get(n-1).id);return "相册已移动，图片文件保持原位。";},()->changed(a,refresh))).setNegativeButton("取消",null).show();});}
    static void remove(Activity a,Models.Album album,Runnable refresh){TagUi.confirm(a,"删除相册","只删除“"+album.name+"”的组织关系，保留所有图片。子相册移到上一级；依赖本相册的智能条件将停止匹配，需重新选择范围。",()->TaskUi.run(a,"删除相册",p->{AppDatabase.get(a).deleteAlbum(album.id);return "已删除相册，图片与 XMP 保留。";},()->changed(a,refresh)));}
    static void merge(Activity a,Models.Album album,Runnable refresh){TaskUi.load(a,"读取普通相册",()->{AppDatabase db=AppDatabase.get(a);List<Models.Album> rows=Models.flattenAlbums(db.getAlbums());rows.removeIf(row->row.smart||AlbumOps.descendant(db,row.id,album.id));return rows;},rows->{if(rows.isEmpty()){Ui.toast(a,"没有可合并的其他普通相册");return;}String[] names=new String[rows.size()];for(int i=0;i<names.length;i++)names[i]=TagAndAlbumTools.indent(rows.get(i).depth)+rows.get(i).name;new AlertDialog.Builder(a).setTitle("选择合并目标").setItems(names,(dialog,n)->TagUi.confirm(a,"合并相册","将“"+album.name+"”的图片关系和子相册加入“"+rows.get(n).name+"”，更新相关智能条件，然后删除原相册；图片文件保持原位。",()->TaskUi.run(a,"合并相册",p->{AlbumOps.merge(AppDatabase.get(a),album.id,rows.get(n).id);return "相册已合并。";},()->changed(a,refresh)))).setNegativeButton("取消",null).show();});}
    static void memberItems(Activity a,Menu menu,long id){menu.add(3,32,20,"添加图片").setOnMenuItemClickListener(item->{AlbumMemberPickerActivity.open(a,id,false);return true;});menu.add(3,33,21,"从相册移除图片").setOnMenuItemClickListener(item->{AlbumMemberPickerActivity.open(a,id,true);return true;});}
}
