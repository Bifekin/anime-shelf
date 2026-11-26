package com.animeshelf.app;
import android.app.*;
import android.content.Intent;
import android.view.*;
import android.widget.*;

/** Album actions shared by top-level and nested views. */
final class AlbumUi {
    static void changed(Activity a,Runnable refresh){a.sendBroadcast(new Intent(a.getPackageName()+".FILES_CHANGED").setPackage(a.getPackageName()));refresh.run();}
    static void open(Activity a,Models.Album album){a.startActivity(new Intent(a,GalleryActivity.class).putExtra("mode",album.smart?"smart":"album").putExtra("id",album.id).putExtra("title",album.name).putExtra("rule",album.ruleJson));}
    static void ordinary(Activity a,Long parent,Runnable refresh){TagUi.input(a,"新建普通相册","相册名称","",name->{long id=AppDatabase.get(a).createAlbum(name,parent,false,null);if(id<=0)throw new IllegalStateException("无法创建相册");Ui.toast(a,"已创建普通相册");changed(a,refresh);});}
    static void smart(Activity a,Long parent){Intent intent=new Intent(a,SmartAlbumActivity.class);if(parent!=null)intent.putExtra("parentId",parent);a.startActivity(intent);}
    static void createItems(Activity a,Menu menu,Long parent,Runnable refresh){menu.add(2,30,0,"新建普通相册").setOnMenuItemClickListener(item->{ordinary(a,parent,refresh);return true;});menu.add(2,31,1,"新建智能相册").setOnMenuItemClickListener(item->{smart(a,parent);return true;});}
    static void managementItems(Activity a,Menu menu,Models.Album album,Runnable refresh){
        menu.add("重命名").setOnMenuItemClickListener(item->{
            TagUi.input(a,"重命名相册","相册名称",album.name,name->{
                AppDatabase.get(a).renameAlbum(album.id,name);
                Ui.toast(a,"相册已重命名");
                changed(a,refresh);
            });
            return true;
        });
        if(!album.smart)menu.add("合并到其他普通相册").setOnMenuItemClickListener(item->{
            AlbumDestinationActivity.open(a,album.id,true);
            return true;
        });
    }

    static void freeze(Activity a,Models.Album album,Runnable refresh){
        TagUi.input(a,"固定为普通相册","新相册名称",album.name+"（固定）",
                "将当前结果创建为同一级的普通相册，原智能相册保留。",name->
                        TaskUi.notice(a,"固定相册",p->{
                            AlbumOps.freeze(AppDatabase.get(a),album.id,name);
                            return "成功固定为普通相册";
                        },()->changed(a,refresh)));
    }

    static void memberItems(Activity a,Menu menu,long id){menu.add(3,32,20,"添加图片").setOnMenuItemClickListener(item->{AlbumMemberPickerActivity.open(a,id,false);return true;});menu.add(3,33,21,"从相册移除图片").setOnMenuItemClickListener(item->{AlbumMemberPickerActivity.open(a,id,true);return true;});}
}
