package com.animeshelf.app;
import android.app.*;
import android.content.Intent;
import android.content.Context;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Directory selection is independent of media selection. */
final class FolderSelection {
 final Activity a;final boolean nested;final View original;final Runnable repaint,refresh;final Set<String> selected=new LinkedHashSet<>();List<Models.FolderNode> rows=new ArrayList<>();LinearLayout bar;TextView count;ImageButton play,delete,more;Runnable onExitSelection,onResetAnchor;
 FolderSelection(Activity a,TextView title,Runnable repaint,Runnable refresh,boolean nested){this.a=a;this.nested=nested;original=TitleCountLayout.toolbarOf(title);this.repaint=repaint;this.refresh=refresh;}
 void setOnExitSelection(Runnable callback){this.onExitSelection=callback;}
 void setOnResetAnchor(Runnable callback){this.onResetAnchor=callback;}
 boolean active(){return bar!=null;}
 void rows(List<Models.FolderNode> list){rows=new ArrayList<>(list);Set<String> known=new HashSet<>();for(Models.FolderNode f:rows)known.add(f.path);selected.retainAll(known);if(!selected.isEmpty()&&!active())show();if(active()){if(selected.isEmpty())cancel();else render();}}
 ImageButton button(String icon,String label,Runnable action){ImageButton b=ToolbarIcons.button(a,icon,label,action);b.setImageDrawable(new ToolbarIcons.Icon(icon,Color.WHITE));return b;}
 void restore(String[] keys){if(keys!=null)selected.addAll(Arrays.asList(keys));}
 void enterSelectionMode(){if(!active())show();render();repaint.run();}
 void onSelectionUpdated(){if(!active()&&!selected.isEmpty())show();if(active())render();repaint.run();}
 void toggle(Models.FolderNode f){if(!selected.remove(f.path))selected.add(f.path);if(selected.isEmpty()){cancel();return;}if(!active())show();render();repaint.run();}
 void toggleAll(){if(rows.isEmpty()||selected.size()>=rows.size()){cancel();return;}for(Models.FolderNode f:rows)selected.add(f.path);if(onResetAnchor!=null)onResetAnchor.run();render();repaint.run();}
 void show(){View focus=original.findFocus();if(focus!=null){((android.view.inputmethod.InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(focus.getWindowToken(),0);focus.clearFocus();}bar=new LinearLayout(a);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setBackgroundColor(a.getColor(R.color.toolbar));bar.addView(SelectionUi.closeButton(a,"取消文件夹选择",this::cancel));count=Ui.title(a,"",18);count.setTextColor(Color.WHITE);bar.addView(count,new LinearLayout.LayoutParams(0,-2,1));play=button("play","播放所选文件夹",this::slideshow);delete=button("trash","删除所选文件夹",this::delete);more=button("more","所选文件夹更多操作",this::menu);bar.addView(play);bar.addView(delete);bar.addView(more);ViewGroup parent=(ViewGroup)original.getParent();parent.addView(bar,parent.indexOfChild(original),new ViewGroup.LayoutParams(-1,Ui.dp(a,56)));original.setVisibility(View.GONE);}
 void render(){SelectionUi.bindCountButton(count,selected.size(),rows.size(),"个文件夹",this::toggleAll);for(View v:new View[]{play,delete,more}){v.setEnabled(!selected.isEmpty());v.setAlpha(v.isEnabled()?1f:.35f);}}
 void cancel(){selected.clear();if(onExitSelection!=null)onExitSelection.run();if(bar!=null){((ViewGroup)bar.getParent()).removeView(bar);bar=null;original.setVisibility(View.VISIBLE);}repaint.run();}
 List<String> snapshot(){return new ArrayList<>(selected);}
 static LibraryQuery query(String key,boolean nested){LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=key;q.descendants=nested;return q;}
 List<Long> media(List<String> keys,boolean images){Set<Long> ids=new LinkedHashSet<>();for(String key:keys){LibraryQuery q=query(key,nested);DisplayOptions.apply(a,q);AppDatabase db=AppDatabase.get(a);ids.addAll(images?q.imageIds(db):q.ids(db));}return new ArrayList<>(ids);}
 void slideshow(){
     List<String> keys=snapshot();
     TaskUi.load(a,"读取文件夹图片",()->{
         List<Long> ids=media(keys,true);
         return ids.isEmpty()?null:SelectionStore.save(a,ids);
     },token->{
         if(token==null){Ui.toast(a,"所选文件夹没有图片");return;}
         a.startActivity(new Intent(a,ViewerActivity.class).putExtra("selection",token).putExtra("slideshow",true));
     });
 }
 void delete(){List<String> keys=snapshot();if(keys.isEmpty())return;for(String key:keys)if(nested&&key.endsWith("|")){Ui.toast(a,"不能删除存储根目录");return;}Ui.confirm(a,"删除所选文件夹",(nested?"将所选文件夹及子目录中已收录的媒体和 XMP 移入回收站。":"将所选文件夹直属的媒体和 XMP 移入回收站。子目录保留。")+"未收录的文件保留，回收站仍占用空间。",()->FileWorkUi.submit(a,"删除",()->{List<Long> ids=media(keys,false);if(ids.isEmpty())throw new IllegalArgumentException("没有可删除的媒体");return FileJobs.get(a).create("TRASH",ids,null);},this::cancel));}
 PopupMenu menu(){
     PopupMenu m=new PopupMenu(a,more);
     Menu items=m.getMenu();
     items.setGroupDividerEnabled(true);
     boolean allPinned=!selected.isEmpty();
     for(String key:selected){
         if(!FolderOps.pinned(a,key)){allPinned=false;break;}
     }
     final boolean unpin=allPinned;
     boolean canRename=selected.size()==1&&!selected.iterator().next().endsWith("|");
     items.add(1,2,0,unpin?"取消置顶":"置顶");
     items.add(1,0,1,"添加到书签");
     items.add(1,1,2,"恢复默认缩略图");
     items.add(2,4,10,"详情");
     items.add(2,3,11,"重命名").setEnabled(canRename);
     items.add(3,5,20,"排除文件夹");
     m.setOnMenuItemClickListener(item->{List<String> keys=snapshot();int n=item.getItemId();if(n==5){Ui.confirm(a,"排除文件夹",(nested?"所选文件夹及子目录将从图库隐藏。":"只从图库隐藏所选文件夹直属的媒体。")+"原文件保留。可在设置的「排除、包含文件夹」中移除规则。",()->TaskUi.run(a,"排除文件夹",p->{FolderOps.exclude(a,keys,nested);return "已排除 "+keys.size()+" 个文件夹";},()->{cancel();AlbumUi.changed(a,refresh);}));return true;}if(n==3){String key=keys.get(0);Ui.input(a,"重命名文件夹","文件夹名称",key.substring(key.lastIndexOf('/')+1).substring(key.lastIndexOf('/')<0?key.indexOf('|')+1:0),name->TaskUi.run(a,"重命名文件夹",p->{FolderOps.rename(a,key,name);return "文件夹已重命名，图片修改时间保留";},()->{cancel();AlbumUi.changed(a,refresh);}));}else if(n==4){TaskUi.load(a,"文件夹详情",()->{StringBuilder info=new StringBuilder();AppDatabase db=AppDatabase.get(a);for(String key:keys){if(info.length()>0)info.append("\n\n");info.append(SmartValues.folderLabel(key)).append("\n媒体数量：").append(query(key,nested).count(db));}return info.toString();},info->new AlertDialog.Builder(a).setTitle("文件夹详情").setMessage(info).setPositiveButton("关闭",null).show());}else if(n==0){Bookmarks.add(a,rows.stream().filter(row->selected.contains(row.path)).map(row->new Bookmarks.Target(row.name,query(row.path,nested))).collect(java.util.stream.Collectors.toList()));}else{for(String key:keys){if(n==1)CategoryCovers.folder(AppDatabase.get(a),key,0);else FolderOps.pin(a,key,!unpin);}refresh.run();}return true;});
     m.show();
     return m;
 }
}
