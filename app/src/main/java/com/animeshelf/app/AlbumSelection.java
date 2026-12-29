package com.animeshelf.app;
import android.app.*;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Album selection is separate from photo selection and never changes media files. */
final class AlbumSelection {
 final Activity a;final View original;final Runnable repaint,refresh;final Set<Long> selected=new LinkedHashSet<>();List<Models.Album> rows=new ArrayList<>();LinearLayout bar;TextView count;ImageButton play,delete,more;Runnable onExitSelection,onResetAnchor;
 AlbumSelection(Activity a,View title,Runnable repaint,Runnable refresh){this.a=a;original=TitleCountLayout.toolbarOf(title);this.repaint=repaint;this.refresh=refresh;}
 void setOnExitSelection(Runnable callback){this.onExitSelection=callback;}
 void setOnResetAnchor(Runnable callback){this.onResetAnchor=callback;}
 ImageButton button(String icon,String label,Runnable action){ImageButton b=ToolbarIcons.button(a,icon,label,action);b.setImageDrawable(new ToolbarIcons.Icon(icon,Color.WHITE));return b;}
 boolean active(){return bar!=null;}
 long[] ids(){long[] ids=new long[selected.size()];int n=0;for(long id:selected)ids[n++]=id;return ids;}
 void restore(long[] ids){if(ids!=null)for(long id:ids)selected.add(id);}
 void rows(List<Models.Album> rows){this.rows=new ArrayList<>(rows);Set<Long> available=new HashSet<>();for(Models.Album r:rows)available.add(r.id);selected.retainAll(available);if(!selected.isEmpty()&&!active())show();if(active()){if(selected.isEmpty())cancel();else render();}}
 void enterSelectionMode(){if(!active())show();render();repaint.run();}
 void onSelectionUpdated(){if(!active()&&!selected.isEmpty())show();if(active())render();repaint.run();}
 void toggle(Models.Album album){if(!selected.remove(album.id))selected.add(album.id);if(selected.isEmpty()){cancel();return;}if(!active())show();render();repaint.run();}
 void toggleAll(){if(rows.isEmpty()||selected.size()>=rows.size()){cancel();return;}for(Models.Album r:rows)selected.add(r.id);if(onResetAnchor!=null)onResetAnchor.run();render();repaint.run();}
 void show(){View focus=original.findFocus();if(focus!=null){((android.view.inputmethod.InputMethodManager)a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(focus.getWindowToken(),0);focus.clearFocus();}bar=new LinearLayout(a);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setBackgroundColor(GalleryPalette.toolbar(a));bar.addView(SelectionUi.closeButton(a,"取消相册选择",this::cancel));count=Ui.title(a,"",18);count.setTextColor(Color.WHITE);bar.addView(count,new LinearLayout.LayoutParams(0,-2,1));play=button("play","播放所选相册",this::slideshow);delete=button("trash","删除所选相册",this::delete);more=button("more","所选相册更多操作",this::menu);bar.addView(play);bar.addView(delete);bar.addView(more);ViewGroup parent=(ViewGroup)original.getParent();parent.addView(bar,parent.indexOfChild(original),new ViewGroup.LayoutParams(-1,Ui.dp(a,56)));original.setVisibility(View.GONE);}
 void render(){SelectionUi.bindCountButton(count,selected.size(),rows.size(),"个相册",this::toggleAll);play.setEnabled(!selected.isEmpty());delete.setEnabled(!selected.isEmpty());more.setEnabled(!selected.isEmpty());for(View v:new View[]{play,delete,more})v.setAlpha(v.isEnabled()?1f:.35f);}
 void cancel(){selected.clear();if(onExitSelection!=null)onExitSelection.run();if(bar!=null){((ViewGroup)bar.getParent()).removeView(bar);bar=null;original.setVisibility(View.VISIBLE);}repaint.run();}
 List<Long> snapshot(){return new ArrayList<>(selected);}
 Models.Album single(){if(selected.size()!=1)return null;return AlbumRules.definition(AppDatabase.get(a),selected.iterator().next());}
 PopupMenu menu(){
    PopupMenu popup=new PopupMenu(a,more);
    Menu menu=popup.getMenu();
    menu.setGroupDividerEnabled(true);
    List<Long> ids=snapshot();
    boolean enabled=!ids.isEmpty();
    boolean unpin=enabled&&ids.stream().allMatch(id->rows.stream().anyMatch(row->row.id==id&&row.sortOrder<0));
    String pin=unpin?"取消置顶":"置顶";
    menu.add(1,3,0,pin).setEnabled(enabled).setOnMenuItemClickListener(item->{
        batch(pin,"已"+pin,ids,(db,sql,row)->{
            if(unpin)sql.execSQL("UPDATE albums SET sort_order=0 WHERE id=?",new Object[]{row.id});
            else if(row.sortOrder>=0)AlbumOps.pin(db,row.id);
        });
        return true;
    });
    menu.add(1,1,1,"添加到书签").setEnabled(enabled).setOnMenuItemClickListener(item->{
        Bookmarks.add(a,rows.stream().filter(row->ids.contains(row.id))
                .map(row->new Bookmarks.Target(row.name,query(row))).collect(java.util.stream.Collectors.toList()));
        return true;
    });
    menu.add(1,2,2,"恢复默认缩略图").setEnabled(enabled).setOnMenuItemClickListener(item->{
        batch("恢复默认缩略图","已恢复默认缩略图",ids,(db,sql,row)->
                CategoryCovers.resetAlbum(sql,row.id));
        return true;
    });
    Models.Album album=single();
    if(album!=null){
        if(album.smart)menu.add(2,14,10,"编辑规则").setOnMenuItemClickListener(item->AlbumUi.editRules(a,album.id));
        menu.add(2,10,11,"重命名相册").setOnMenuItemClickListener(item->{
            AlbumUi.rename(a,album,refresh);
            return true;
        });
        menu.add(2,11,12,"移动相册").setOnMenuItemClickListener(item->{
            AlbumDestinationActivity.open(a,album.id,false);
            return true;
        });
        if(album.smart)menu.add(2,12,13,"固定为普通相册").setOnMenuItemClickListener(item->{
            AlbumUi.freeze(a,album,refresh);
            return true;
        });
        else menu.add(2,13,13,"合并到其他普通相册").setOnMenuItemClickListener(item->{
            AlbumDestinationActivity.open(a,album.id,true);
            return true;
        });
    }else if(ids.size()>1){
        menu.add(2,10,11,"重命名相册").setEnabled(false);
        menu.add(2,11,12,"移动相册").setEnabled(false);
    }
    popup.show();
    return popup;
 }

 private interface Update {void run(AppDatabase db,SQLiteDatabase sql,Models.Album album);}
 private void batch(String title,String result,List<Long> ids,Update update){
    TaskUi.notice(a,title,p->{
        AppDatabase db=AppDatabase.get(a);
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            for(long id:ids)update.run(db,sql,AlbumOps.require(db,id));
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        return result;
    },()->AlbumUi.changed(a,refresh));
 }

 static LibraryQuery query(Models.Album album){LibraryQuery q=new LibraryQuery();q.mode=album.smart?"smart":"album";q.id=album.id;return q;}
 void delete(){
    List<Long> ids=snapshot();
    if(ids.isEmpty())return;
    ToolbarChoices.choose(a,delete,new String[]{"非递归删除","递归删除"},-1,Gravity.END,null,
            index->confirmDelete(ids,index==1));
 }
 void confirmDelete(List<Long> ids,boolean recursive){
    String action=recursive?"递归删除":"非递归删除";
    String detail=recursive?"同时删除所选相册下所有层级的子相册。":"未选的子相册移到最近保留的上级。";
    AlbumReferences.beforeDeletion(a,ids,false,recursive,impact->
        TagUi.confirm(a,action+"相册？","已选 "+ids.size()+" 个相册。"+detail
            +"图片、标签和 XMP 会保留。"+impact,()->
        TaskUi.notice(a,action+"相册",p->"已删除 "+AlbumOps.delete(AppDatabase.get(a),ids,recursive)+" 个相册",
                ()->{cancel();AlbumUi.changed(a,refresh);})));
 }
 void slideshow(){List<Long> ids=snapshot();TaskUi.load(a,"读取相册图片",()->{AppDatabase db=AppDatabase.get(a);Set<Long> media=new LinkedHashSet<>();for(long id:ids){Models.Album album=AlbumOps.require(db,id);LibraryQuery q=query(album);DisplayOptions.apply(a,q);media.addAll(q.imageIds(db));}return new ArrayList<>(media);},media->{if(media.isEmpty()){Ui.toast(a,"所选相册没有图片");return;}a.startActivity(new Intent(a,ViewerActivity.class).putExtra("selection",SelectionStore.save(a,media)).putExtra("slideshow",true));});}
 static void mark(View view,boolean selected){view.setForeground(selected?new Mark():null);view.setActivated(selected);}
 static final class Mark extends Drawable {final Paint p=new Paint(3);public void draw(Canvas c){Rect b=getBounds();p.setColor(0x55498ca8);p.setStyle(Paint.Style.FILL);c.drawRect(b,p);float s=Math.min(b.width(),b.height())*.25f,x=b.exactCenterX(),y=b.exactCenterY();p.setColor(Color.WHITE);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(Math.max(3,s*.16f));p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);Path path=new Path();path.moveTo(x-s*.6f,y);path.lineTo(x-s*.15f,y+s*.42f);path.lineTo(x+s*.7f,y-s*.5f);c.drawPath(path,p);}public void setAlpha(int alpha){}public void setColorFilter(ColorFilter filter){}public int getOpacity(){return PixelFormat.TRANSLUCENT;}}
}
