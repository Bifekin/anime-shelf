package com.animeshelf.app;
import android.app.Activity;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** Album collection browsing keeps filtering in the toolbar and the hierarchy intact. */
final class AlbumBrowser extends LinearLayout {
    final Activity activity;final GridView grid;final AlbumAdapter adapter;final TextView empty;final Runnable create,smart;String text;AlbumHeader header;int generation;boolean disposed;
    AlbumBrowser(Activity a,String text,Consumer<Models.Album> open,BiConsumer<Models.Album,View> menu,Runnable create,Runnable smart){super(a);activity=a;this.text=text;this.create=create;this.smart=smart;FrameLayout area=new FrameLayout(a);grid=new GridView(a);grid.setHorizontalSpacing(Ui.dp(a,2));grid.setVerticalSpacing(Ui.dp(a,2));adapter=new AlbumAdapter(a,AppDatabase.get(a));grid.setAdapter(adapter);area.addView(grid);empty=Ui.muted(a,"");empty.setGravity(Gravity.CENTER);area.addView(empty,new FrameLayout.LayoutParams(-1,-1));addView(area,new LayoutParams(-1,-1));grid.setOnItemClickListener((p,v,n,id)->open.accept(adapter.getItem(n)));grid.setOnItemLongClickListener((p,v,n,id)->{menu.accept(adapter.getItem(n),v);return true;});reload();}
    void attachHeader(TextView title,boolean expanded){header=new AlbumHeader(activity,this,title,expanded);}
    void search(){header.toggle();}
    void reload(){int token=++generation,mode=activity.getSharedPreferences("display",0).getInt("albumView",0);grid.setNumColumns(mode==0?2:1);adapter.presentation(mode);String query=text.trim().toLowerCase(Locale.ROOT);TaskUi.worker.execute(()->{try{AppDatabase db=AppDatabase.get(activity);List<Models.Album> roots=db.getAlbums(),rows=query.isEmpty()?roots:Models.flattenAlbums(roots);rows.removeIf(a->(query.isEmpty()&&a.parentId!=null)||!a.name.toLowerCase(Locale.ROOT).contains(query));CategoryOrder.albums(activity,rows);for(Models.Album a:rows)a.coverUri=db.getAlbumCoverUri(a.id);activity.runOnUiThread(()->{if(disposed||generation!=token||activity.isFinishing())return;adapter.setItems(rows);empty.setText(query.isEmpty()?"还没有相册，点菜单新建":"没有找到匹配的相册");empty.setVisibility(rows.isEmpty()?VISIBLE:GONE);grid.setVisibility(rows.isEmpty()?GONE:VISIBLE);});}catch(Exception e){activity.runOnUiThread(()->{if(!disposed)Ui.toast(activity,SidecarManager.message(e));});}});}
    void sort(){FolderSort.show(activity,activity.findViewById(R.id.btnView),"album",new String[]{"name","count"},new String[]{"名称","媒体文件数量"},this::reload);}
    PopupMenu presentation(){PopupMenu menu=new PopupMenu(activity,activity.findViewById(R.id.btnView));String[] labels={"网格视图","列表视图","大缩略图"};for(int i=0;i<3;i++)menu.getMenu().add(0,i,i,labels[i]);menu.setOnMenuItemClickListener(item->{activity.getSharedPreferences("display",0).edit().putInt("albumView",item.getItemId()).apply();reload();return true;});menu.show();return menu;}
    PopupMenu createMenu(){PopupMenu menu=new PopupMenu(activity,activity.findViewById(R.id.btnSort));menu.getMenu().add(0,0,0,"新建普通相册");menu.getMenu().add(0,1,1,"新建智能相册");menu.setOnMenuItemClickListener(item->{if(item.getItemId()==0)create.run();else smart.run();return true;});menu.show();return menu;}
    PopupMenu more(){PopupMenu menu=new PopupMenu(activity,activity.findViewById(R.id.topBadge));android.view.SubMenu views=menu.getMenu().addSubMenu(0,0,0,"更改视图");String[] labels={"网格视图","列表视图","大缩略图"};for(int i=0;i<labels.length;i++)views.add(1,10+i,i,labels[i]);menu.getMenu().add(0,1,1,"管理相册");menu.getMenu().add(0,2,2,"备份与恢复");menu.getMenu().add(0,3,3,"设置");menu.setOnMenuItemClickListener(item->{int id=item.getItemId();if(id>=10&&id<=12){activity.getSharedPreferences("display",0).edit().putInt("albumView",id-10).apply();reload();}else if(id==1)TagAndAlbumTools.albums(activity,this::reload);else if(id==2||id==3)activity.startActivity(new Intent(activity,ToolsActivity.class));return id!=0;});menu.show();return menu;}
    @Override protected void onDetachedFromWindow(){disposed=true;generation++;super.onDetachedFromWindow();}
}
