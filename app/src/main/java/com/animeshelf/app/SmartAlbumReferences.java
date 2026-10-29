package com.animeshelf.app;

import android.app.*;
import android.database.Cursor;
import java.util.*;
import java.util.function.*;

/** Choosing a range needs album identities, never the result of every smart rule. */
final class SmartAlbumReferences {
    static List<TagUi.Choice> choices(AppDatabase db,boolean ordinaryOnly,long current){
        Map<Long,Models.Album> albums=new LinkedHashMap<>();
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT a.*,0 AS cnt,0 AS child_cnt FROM albums a ORDER BY sort_order,name COLLATE NOCASE",null)){
            while(rows.moveToNext()){Models.Album album=db.readAlbum(rows);albums.put(album.id,album);}
        }
        List<TagUi.Choice> result=new ArrayList<>();
        for(Models.Album album:albums.values()){
            if((ordinaryOnly&&album.smart)||(!ordinaryOnly&&album.id==current))continue;
            LinkedList<String> path=new LinkedList<>();Set<Long> seen=new HashSet<>();Models.Album parent=album;
            while(parent.parentId!=null){if(!seen.add(parent.id)){path.addFirst("层级循环");break;}parent=albums.get(parent.parentId);if(parent==null){path.addFirst("上级已删除");break;}path.addFirst(parent.name);}
            String location=path.isEmpty()?"顶层":String.join(" / ",path);
            result.add(new TagUi.Choice(album.id,album.name,(album.smart?"智能相册":"普通相册")+" · "+location,album.smart?"smart":"album"));
        }
        return result;
    }
    static void choose(Activity a,AppDatabase db,boolean ordinaryOnly,long current,String original,BooleanSupplier active,Consumer<String> selected,Consumer<Dialog> register){
        java.util.concurrent.atomic.AtomicBoolean cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        ProgressDialog progress=ProgressDialog.show(a,"读取相册","正在读取…",true,true);register.accept(progress);progress.setOnCancelListener(dialog->cancelled.set(true));
        BooleanSupplier usable=()->!cancelled.get()&&!a.isFinishing()&&!a.isDestroyed()&&active.getAsBoolean();
        TaskUi.worker.execute(()->{
            if(cancelled.get())return;
            try{List<TagUi.Choice> rows=choices(db,ordinaryOnly,current);a.runOnUiThread(()->{
                if(a.isDestroyed())return;progress.dismiss();if(!usable.getAsBoolean())return;
                Set<Long> initial=new HashSet<>();try{initial.add(Long.parseLong(original));}catch(Exception ignored){}
                TagUi.Chooser chooser=new TagUi.Chooser(a,ordinaryOnly?"选择普通相册":"选择相册范围","按名称或上级相册查找",rows,initial,false,"选择",ids->{if(usable.getAsBoolean()&&!ids.isEmpty())selected.accept(""+ids.iterator().next());},null,null,"album");register.accept(chooser.dialog);chooser.show();
            });}catch(Exception error){a.runOnUiThread(()->{if(a.isDestroyed())return;progress.dismiss();if(usable.getAsBoolean())Ui.toast(a,SidecarManager.message(error));});}
        });
    }
}
