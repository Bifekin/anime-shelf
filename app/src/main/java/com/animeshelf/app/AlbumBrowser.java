package com.animeshelf.app;
import android.app.Activity;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

/** Album collection browsing keeps filtering in the toolbar and the hierarchy intact. */
final class AlbumBrowser extends LinearLayout {
    final Activity activity;final GridView grid;final AlbumAdapter adapter;final TextView empty;final Runnable create,smart;String text;MediaBrowseUi header;volatile int generation;boolean disposed;AlbumSelection selection;
    static final java.util.concurrent.ExecutorService coverWorker=java.util.concurrent.Executors.newSingleThreadExecutor();
    private List<Models.Album> catalog=Collections.emptyList();
    private int catalogGeneration;
    private final Set<Long> requestedCovers=new HashSet<>();
    private boolean coverUpdateQueued;
    private final Runnable drawCovers=this::drawCovers;
    AlbumBrowser(Activity a,String text,Consumer<Models.Album> open,Runnable create,Runnable smart){super(a);activity=a;this.text=text;this.create=create;this.smart=smart;PullScanLayout area=new PullScanLayout(a);grid=new GridView(a);grid.setHorizontalSpacing(Ui.dp(a,2));grid.setVerticalSpacing(Ui.dp(a,2));adapter=new AlbumAdapter(a,AppDatabase.get(a));adapter.requestCover=this::requestCover;grid.setAdapter(adapter);area.addView(grid);empty=Ui.muted(a,"");empty.setGravity(Gravity.CENTER);area.addView(empty,new FrameLayout.LayoutParams(-1,-1));if(a instanceof BaseGalleryActivity)area.bind((BaseGalleryActivity)a,grid,()->selection!=null&&selection.active());addView(area,new LayoutParams(-1,-1));grid.setOnItemClickListener((p,v,n,id)->{if(selection!=null&&selection.active())selection.toggle(adapter.getItem(n));else open.accept(adapter.getItem(n));});grid.setOnItemLongClickListener((p,v,n,id)->{selection.toggle(adapter.getItem(n));return true;});reload();}
    void attachHeader(TextView title,boolean expanded){header=new MediaBrowseUi(activity,title,activity.findViewById(R.id.btnSearch),text,expanded,"相册","按相册名称实时搜索",value->{text=value;filterRows();if(adapter.getCount()>0)grid.setSelection(0);});selection=new AlbumSelection(activity,title,adapter::notifyDataSetChanged,this::reload);adapter.selection=selection;}
    void search(){header.toggle();}
    void reload(){
        int token=++generation;
        removeCallbacks(drawCovers);
        coverUpdateQueued=false;
        requestedCovers.clear();
        adapter.presentation(CategoryView.ALBUMS.configure(grid));
        TaskUi.worker.execute(()->{
            try{
                AppDatabase db=AppDatabase.get(activity);
                List<Models.Album> rows=Models.flattenAlbums(db.getAlbums());
                CategoryOrder.albums(activity,rows);
                activity.runOnUiThread(()->{
                    if(!current(token))return;
                    catalog=rows;
                    catalogGeneration=token;
                    filterRows();
                });
            }catch(Exception error){activity.runOnUiThread(()->{if(current(token))Ui.toast(activity,SidecarManager.message(error));});}
        });
    }

    private void requestCover(Models.Album album){
        int token=catalogGeneration;
        if(disposed||generation!=token||album.count==0&&album.coverMediaId==0||!requestedCovers.add(album.id))return;
        coverWorker.execute(()->{
            if(token!=generation)return;
            try{
                String cover=AppDatabase.get(activity).getAlbumCoverUri(album);
                if(cover==null)return;
                activity.runOnUiThread(()->{
                    if(!current(token))return;
                    album.coverUri=cover;
                    if(!coverUpdateQueued){
                        coverUpdateQueued=true;
                        postOnAnimation(drawCovers);
                    }
                });
            }catch(Exception error){
                android.util.Log.w("AlbumBrowser","Cannot read album cover",error);
            }
        });
    }

    private void drawCovers(){
        coverUpdateQueued=false;
        if(current(catalogGeneration))adapter.notifyDataSetChanged();
    }

    private boolean current(int token){return !disposed&&token==generation&&!activity.isFinishing();}
    private void filterRows(){
        String query=text.trim().toLowerCase(Locale.ROOT);
        List<Models.Album> rows=new ArrayList<>();
        for(Models.Album album:catalog){
            if(query.isEmpty()?album.parentId==null:album.name.toLowerCase(Locale.ROOT).contains(query))rows.add(album);
        }
        adapter.setItems(rows);
        if(selection!=null)selection.rows(rows);
        empty.setText("没有找到匹配的相册");
        empty.setVisibility(rows.isEmpty()&&!query.isEmpty()?VISIBLE:GONE);
        grid.setVisibility(rows.isEmpty()?GONE:VISIBLE);
    }
    PopupWindow sort(){return ToolbarChoices.sort(activity,activity.findViewById(R.id.btnSort),"album",new String[]{"name","created","count"},new String[]{"名称","创建时间","媒体文件数量"},true,this::reload);}
    PopupWindow presentation(){return CategoryView.ALBUMS.show(activity,activity.findViewById(R.id.topBadge),this::reload);}
    PopupMenu createMenu(){PopupMenu menu=new PopupMenu(activity,activity.findViewById(R.id.btnAlbumAdd));menu.getMenu().add(0,0,0,"新建普通相册");menu.getMenu().add(0,1,1,"新建智能相册");menu.setOnMenuItemClickListener(item->{if(item.getItemId()==0)create.run();else smart.run();return true;});menu.show();return menu;}
    PopupMenu more(){
        PopupMenu popup=new PopupMenu(activity,activity.findViewById(R.id.topBadge));
        Menu menu=popup.getMenu();
        menu.setGroupDividerEnabled(true);
        menu.add(1,10,0,"更改视图").setOnMenuItemClickListener(item->{presentation();return true;});
        menu.add(2,2,10,"备份相册").setOnMenuItemClickListener(item->{archive("export");return true;});
        menu.add(2,4,11,"还原相册").setOnMenuItemClickListener(item->{archive("restore");return true;});
        popup.show();
        return popup;
    }
    private void archive(String action){
        activity.startActivity(new Intent(activity,AlbumArchiveActivity.class).putExtra("action",action));
    }
    @Override protected void onDetachedFromWindow(){disposed=true;generation++;removeCallbacks(drawCovers);super.onDetachedFromWindow();}
}
