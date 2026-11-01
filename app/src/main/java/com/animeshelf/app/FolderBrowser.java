package com.animeshelf.app;
import android.app.*;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class FolderBrowser extends LinearLayout {
    final Activity activity;final boolean nested;final GridView grid;final FolderAdapter adapter;final TextView empty;int generation;boolean disposed;String text="";
    public FolderBrowser(Activity a,boolean tree){this(a,tree,"");}
    public FolderBrowser(Activity a,boolean tree,String initialSearch){super(a);text=initialSearch;activity=a;nested=tree;setOrientation(VERTICAL);FrameLayout frame=new FrameLayout(a);grid=new GridView(a);grid.setHorizontalSpacing(Ui.dp(a,2));grid.setVerticalSpacing(Ui.dp(a,2));grid.setPadding(Ui.dp(a,2),Ui.dp(a,2),Ui.dp(a,2),Ui.dp(a,2));grid.setClipToPadding(false);adapter=new FolderAdapter(a);grid.setAdapter(adapter);frame.addView(grid,new FrameLayout.LayoutParams(-1,-1));empty=Ui.muted(a,"还没有文件夹\n从左上角菜单扫描手机图库");empty.setGravity(Gravity.CENTER);frame.addView(empty,new FrameLayout.LayoutParams(-1,-1));addView(frame,new LayoutParams(-1,0,1));if(nested){TextView location=SettingsUi.note(a,"存储");location.setTextColor(android.graphics.Color.WHITE);location.setBackgroundColor(a.getColor(R.color.toolbar));location.setOnClickListener(v->reload());addView(location);}grid.setOnItemClickListener((p,v,n,id)->{Models.FolderNode f=adapter.getItem(n);if(selection!=null&&selection.active()){selection.toggle(f);return;}a.startActivity(new Intent(a,GalleryActivity.class).putExtra("mode","folder").putExtra("folderPath",f.path).putExtra("disableCategoryCover",nested).putExtra("title",f.name));});reload();}
    public static List<Models.FolderNode> flat(List<Models.FolderNode> roots){List<Models.FolderNode> out=new ArrayList<>();for(Models.FolderNode node:roots){if(node.directCount>0)out.add(node);out.addAll(flat(node.children));}return out;}
    public void reload(){int token=++generation;int mode=activity.getSharedPreferences("display",0).getInt("folderView",0);adapter.presentation(mode,nested);grid.setNumColumns(mode==0?2:1);String search=text.toLowerCase(Locale.ROOT);
        grid.setOnItemLongClickListener((p,v,n,id)->{Models.FolderNode f=adapter.getItem(n);selection.toggle(f);return true;});
        TaskUi.worker.execute(()->{try{List<Models.FolderNode> all=AppDatabase.get(activity).getFolderTree();List<Models.FolderNode> rows=nested?all:flat(all);rows.removeIf(f->!matches(f,search,nested));if(nested)CategoryOrder.folders(activity,rows);else CategoryOrder.flatFolders(activity,rows);activity.runOnUiThread(()->{if(disposed||token!=generation||activity.isFinishing())return;if(selection!=null)selection.rows(rows);adapter.setItems(rows);empty.setText(search.isEmpty()?"还没有文件夹\n从左上角菜单扫描手机图库":"没有找到匹配的文件夹\n点搜索图标更改条件");grid.setVisibility(rows.isEmpty()?GONE:VISIBLE);empty.setVisibility(rows.isEmpty()?VISIBLE:GONE);});}catch(Exception e){activity.runOnUiThread(()->{if(!disposed)Ui.toast(activity,SidecarManager.message(e));});}});
    }
    static boolean matches(Models.FolderNode f,String search,boolean nested){if(f.name.toLowerCase(Locale.ROOT).contains(search)||f.path.toLowerCase(Locale.ROOT).contains(search))return true;if(nested)for(Models.FolderNode child:f.children)if(matches(child,search,true))return true;return false;}
    FolderHeader header;FolderSelection selection;
    void attachHeader(TextView title,boolean expanded){header=new FolderHeader(activity,this,title,expanded);selection=new FolderSelection(activity,title,adapter::notifyDataSetChanged,this::reload);adapter.selection=selection;}
    public void search(){if(header!=null)header.toggle();}
    public void sort(){FolderSort.show(activity,activity.findViewById(R.id.btnSort),this::reload);}
    public PopupMenu presentation(){PopupMenu menu=new PopupMenu(activity,activity.findViewById(R.id.btnView));String[] labels={"网格视图","列表视图","大缩略图"};for(int i=0;i<labels.length;i++)menu.getMenu().add(0,i,i,labels[i]);menu.setOnMenuItemClickListener(item->{activity.getSharedPreferences("display",0).edit().putInt("folderView",item.getItemId()).apply();reload();return true;});menu.show();return menu;}
    PopupMenu more(Runnable scan){PopupMenu menu=new PopupMenu(activity,activity.findViewById(R.id.topBadge));menu.getMenu().add(0,0,0,"扫描图库");menu.getMenu().add(0,1,1,"设置");menu.setOnMenuItemClickListener(item->{if(item.getItemId()==0)scan.run();else activity.startActivity(new Intent(activity,ToolsActivity.class));return true;});menu.show();return menu;}
    @Override protected void onDetachedFromWindow(){disposed=true;generation++;super.onDetachedFromWindow();}
}
