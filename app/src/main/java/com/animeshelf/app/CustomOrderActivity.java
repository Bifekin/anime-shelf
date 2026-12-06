package com.animeshelf.app;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PointF;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.util.LruCache;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CustomOrderActivity extends BaseGalleryActivity {
    private static final int MEDIA_CACHE_CAPACITY=600;
    private static final int PREFETCH_WINDOW=120;
    private static final int PREFETCH_MARGIN=48;
    private static final Models.MediaItem EMPTY_ITEM=new Models.MediaItem();

    LibraryQuery query;
    OrderDraft draft;
    final LruCache<Long,Models.MediaItem> mediaCache=new LruCache<>(MEDIA_CACHE_CAPACITY);
    private final Map<Long,Models.MediaItem> categoryMedia=new HashMap<>();
    private final Set<Long> knownIds=new HashSet<>();
    final Map<Long,Models.MediaItem> media=new AbstractMap<Long,Models.MediaItem>(){
        @Override public Models.MediaItem get(Object key){
            if(!(key instanceof Long))return null;
            long id=(Long)key;
            return category.isEmpty()?mediaCache.get(id):categoryMedia.get(id);
        }
        @Override public Models.MediaItem put(Long key,Models.MediaItem value){
            if(key==null||value==null)return null;
            return category.isEmpty()?mediaCache.put(key,value):categoryMedia.put(key,value);
        }
        @Override public boolean containsKey(Object key){
            if(!(key instanceof Long))return false;
            long id=(Long)key;
            return category.isEmpty()?(mediaCache.get(id)!=null||knownIds.contains(id)):categoryMedia.containsKey(id);
        }
        @Override public Models.MediaItem remove(Object key){
            if(!(key instanceof Long))return null;
            long id=(Long)key;
            return category.isEmpty()?mediaCache.remove(id):categoryMedia.remove(id);
        }
        @Override public void clear(){
            if(category.isEmpty())mediaCache.evictAll();
            else categoryMedia.clear();
        }
        @Override public Set<Entry<Long,Models.MediaItem>> entrySet(){
            return category.isEmpty()?mediaCache.snapshot().entrySet():categoryMedia.entrySet();
        }
    };
    List<Long> defaults=new ArrayList<>();
    List<Long> visible=Collections.emptyList();
    GridView grid;
    FrameLayout stage;
    TextView heading,note;
    LinearLayout selectionBar;
    boolean busy=true,dragging;
    private String category="";
    private long tagGroup,held;
    private int heldIndex=-1;
    private final Map<Long,String> categoryKeys=new HashMap<>();
    private float dragX,dragY,grabX,grabY;
    private int pointer=-1;
    private Long tapId;
    private View tapCell;
    private float tapX,tapY;
    private ImageView ghost;
    private Bitmap ghostBitmap;
    private int animationGeneration;
    private final Set<Long> inflightPrefetch=new HashSet<>();
    private final Set<Long> requestedTagCovers=new HashSet<>();
    private final Set<Long> requestedFolderCovers=new HashSet<>();
    private final ExecutorService prefetchExecutor=Executors.newSingleThreadExecutor();
    private volatile boolean destroyed;
    private final Runnable edgeScroll=new Runnable(){
        @Override public void run(){
            if(!dragging)return;
            int edge=Ui.dp(CustomOrderActivity.this,48);
            int speed=dragY<edge?-Ui.dp(CustomOrderActivity.this,14)
                    :dragY>grid.getHeight()-edge?Ui.dp(CustomOrderActivity.this,14):0;
            if(speed!=0){grid.scrollListBy(speed);place(dragX,dragY);}
            grid.postDelayed(this,24);
        }
    };
    private final Runnable longPress=new Runnable(){
        @Override public void run(){
            if(busy||dragging||tapId==null||tapCell==null||isFinishing()||isDestroyed())return;
            long id=tapId;
            View anchor=tapCell;
            tapId=null;tapCell=null;
            showItemMenu(id,anchor);
        }
    };

    final BaseAdapter adapter=new BaseAdapter(){
        public int getCount(){return visible.size();}
        public Object getItem(int position){return visible.get(position);}
        public long getItemId(int position){return visible.get(position);}
        public boolean hasStableIds(){return true;}
        public View getView(int position,View recycled,ViewGroup parent){
            long id=visible.get(position);
            Models.MediaItem item=category.isEmpty()?mediaCache.get(id):categoryMedia.get(id);
            if(item==null&&category.isEmpty()&&!busy){
                prefetchAround(position,Math.max(grid.getChildCount(),grid.getNumColumns()*4));
            }else if("tag".equals(category)&&item!=null&&item.uri.isEmpty()&&!busy){
                prefetchTagCoversAround(position,Math.max(grid.getChildCount(),grid.getNumColumns()*4));
            }else if("folder".equals(category)&&item!=null&&item.uri.isEmpty()&&!busy){
                prefetchFolderCoversAround(position,Math.max(grid.getChildCount(),grid.getNumColumns()*4));
            }
            FrameLayout tile=(FrameLayout)recycled;
            if(tile==null){
                tile=(FrameLayout)getLayoutInflater().inflate(R.layout.item_media,parent,false);
                ThumbnailDecorations.initialize(tile);
                ImageView handle=new ImageView(CustomOrderActivity.this);
                handle.setId(R.id.orderHandle);
                handle.setImageDrawable(new ToolbarIcons.Icon("menu",Color.WHITE));
                tile.addView(handle,new FrameLayout.LayoutParams(0,0,Gravity.TOP|Gravity.START));
            }
            tile.animate().cancel();tile.setTranslationX(0);tile.setTranslationY(0);tile.setScaleX(1);tile.setScaleY(1);
            int side=ThumbnailDecorations.side(grid,grid.getNumColumns());
            tile.setLayoutParams(new AbsListView.LayoutParams(-1,Math.max(Ui.dp(CustomOrderActivity.this,40),side)));
            ImageView image=tile.findViewById(R.id.image);
            boolean heldTile=dragging&&id==held;
            if(item==null){
                image.setTag(null);
                image.setImageDrawable(new ColorDrawable(getColor(R.color.media_offline)));
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                ThumbnailDecorations.bind(tile,EMPTY_ITEM,side,true,false);
                TextView name=tile.findViewById(R.id.mediaFilename);
                name.setText("");
                name.setVisibility(View.GONE);
                tile.setContentDescription("");
            }else{
                if(item.offline||item.uri.isEmpty()){
                    image.setTag(null);
                    image.setImageDrawable(item.offline?new ColorDrawable(getColor(R.color.media_offline))
                            :new ToolbarIcons.Icon("folder",getColor(R.color.settings_secondary)));
                    image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                }else{
                    image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    ThumbnailLoader.get(CustomOrderActivity.this).load(item,image,320);
                }
                ThumbnailDecorations.bind(tile,item,side,true,!heldTile);
                TextView name=tile.findViewById(R.id.mediaFilename);
                name.setText(item.name);
                name.setVisibility(!heldTile&&(!category.isEmpty()||getSharedPreferences("display",0).getBoolean("showFilenames",false))
                        ?View.VISIBLE:View.GONE);
                tile.setContentDescription(item.name);
            }
            tile.findViewById(R.id.selectionOverlay).setVisibility(!heldTile&&draft.selected.contains(id)?View.VISIBLE:View.GONE);
            tile.setActivated(draft.selected.contains(id));
            tile.setTag(id);
            tile.setAlpha(heldTile?.24f:1f);
            View handle=tile.findViewById(R.id.orderHandle);
            FrameLayout.LayoutParams handleSize=(FrameLayout.LayoutParams)handle.getLayoutParams();
            handleSize.width=handleSize.height=ThumbnailDecorations.scale(tile,side,34);
            handleSize.topMargin=ThumbnailDecorations.scale(tile,side,4);
            LinearLayout badges=tile.findViewById(R.id.badgeStateRow);
            int badgeEnd=ThumbnailDecorations.scale(tile,side,4);
            for(int n=0;n<badges.getChildCount();n++){
                View badge=badges.getChildAt(n);
                if(badge.getVisibility()==View.VISIBLE)badgeEnd+=badge.getLayoutParams().width;
            }
            handleSize.setMarginStart(Math.min(side-handleSize.width,Math.max((side-handleSize.width)/2,badgeEnd)));
            handle.setLayoutParams(handleSize);
            int inset=ThumbnailDecorations.scale(tile,side,6);
            handle.setPadding(inset,inset,inset,inset);
            handle.setBackground(Ui.roundRect(0xaa222222,handleSize.width/2));
            handle.setContentDescription(item==null?"拖动排序":"拖动排序："+item.name);
            return tile;
        }
    };

    @Override public void onCreate(Bundle state){
        Ui.prepare(this);super.onCreate(state);
        query=LibraryQuery.parse(getIntent().getStringExtra("query"));
        String requested=getIntent().getStringExtra("category");
        if("tag".equals(requested)||"folder".equals(requested))category=requested;
        tagGroup=getIntent().getLongExtra("tagGroup",TagGroups.ALL);
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,"自定义排序");heading=(TextView)bar.getChildAt(1);
        ImageButton reset=ToolbarIcons.button(this,"sync","恢复默认排序",this::reset);
        ImageButton save=ToolbarIcons.button(this,"check","保存排序",this::save);
        reset.setImageDrawable(new ToolbarIcons.Icon("sync",Color.WHITE));save.setImageDrawable(new ToolbarIcons.Icon("check",Color.WHITE));
        bar.addView(reset);bar.addView(save);bar.getChildAt(0).setOnClickListener(v->onBackPressed());page.addView(bar);
        stage=new FrameLayout(this);
        grid=new GridView(this){
            @Override public boolean dispatchTouchEvent(MotionEvent event){
                if(dragging){track(event);return true;}
                int action=event.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN&&!busy){
                    cancelTap();
                    int position=pointToPosition((int)event.getX(),(int)event.getY());
                    View cell=getChildAt(position-getFirstVisiblePosition());
                    if(position!=INVALID_POSITION&&cell!=null&&position<visible.size()){
                        View handle=cell.findViewById(R.id.orderHandle);
                        float x=event.getX()-cell.getX(),y=event.getY()-cell.getY();
                        long id=visible.get(position);
                        if(x>=handle.getLeft()&&x<handle.getRight()&&y>=handle.getTop()&&y<handle.getBottom()){
                            begin(id,cell,event);
                            return true;
                        }
                        tapId=id;tapCell=cell;tapX=event.getX();tapY=event.getY();
                        grid.postDelayed(longPress,ViewConfiguration.getLongPressTimeout());
                    }
                }else if(action==MotionEvent.ACTION_MOVE&&tapId!=null){
                    int slop=ViewConfiguration.get(CustomOrderActivity.this).getScaledTouchSlop();
                    if(Math.abs(event.getX()-tapX)>slop||Math.abs(event.getY()-tapY)>slop)cancelTap();
                }else if(action==MotionEvent.ACTION_UP&&tapId!=null){
                    long id=tapId;cancelTap();
                    int position=pointToPosition((int)event.getX(),(int)event.getY());
                    if(position>=0&&position<visible.size()&&visible.get(position)==id){
                        MotionEvent cancel=MotionEvent.obtain(event);cancel.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);cancel.recycle();
                        toggle(id);
                        return true;
                    }
                }else if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN)cancelTap();
                return super.dispatchTouchEvent(event)||tapId!=null;
            }
        };
        grid.setFastScrollEnabled(true);
        grid.setOnItemClickListener((parent,view,position,id)->toggle(id));
        grid.setOnScrollListener(new AbsListView.OnScrollListener(){
            @Override public void onScrollStateChanged(AbsListView view,int scrollState){
                if(scrollState==SCROLL_STATE_IDLE&&!busy&&!visible.isEmpty()){
                    if(category.isEmpty())prefetchAround(view.getFirstVisiblePosition(),view.getChildCount());
                    else if("tag".equals(category))prefetchTagCoversAround(view.getFirstVisiblePosition(),view.getChildCount());
                    else if("folder".equals(category))prefetchFolderCoversAround(view.getFirstVisiblePosition(),view.getChildCount());
                }
            }
            @Override public void onScroll(AbsListView view,int firstVisibleItem,int visibleItemCount,int totalItemCount){
                if(!busy&&visibleItemCount>0&&!visible.isEmpty()){
                    if(category.isEmpty())prefetchAround(firstVisibleItem,visibleItemCount);
                    else if("tag".equals(category))prefetchTagCoversAround(firstVisibleItem,visibleItemCount);
                    else if("folder".equals(category))prefetchFolderCoversAround(firstVisibleItem,visibleItemCount);
                }
            }
        });
        int columns=category.isEmpty()?getSharedPreferences("display",0).getInt("columns",3):CategoryOrderEditor.columns(this,category);
        grid.setNumColumns(Math.max(2,Math.min(6,columns)));
        grid.setHorizontalSpacing(Ui.dp(this,2));grid.setVerticalSpacing(Ui.dp(this,2));grid.setAdapter(adapter);
        stage.addView(grid,new FrameLayout.LayoutParams(-1,-1));page.addView(stage,new LinearLayout.LayoutParams(-1,0,1));
        selectionBar=buildSelectionBar();
        page.addView(selectionBar,new LinearLayout.LayoutParams(-1,-2));
        note=SettingsUi.note(this,"正在读取…");page.addView(note);setContentView(page);Ui.blueChrome(this,page);
        TaskUi.worker.execute(()->readDraft(state));
    }

    private LinearLayout buildSelectionBar(){
        LinearLayout bar=new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this,16),Ui.dp(this,8),Ui.dp(this,16),Ui.dp(this,4));
        bar.setVisibility(View.GONE);
        bar.addView(quickActionButton("移到最前",()->moveToTop(null)),new LinearLayout.LayoutParams(0,-2,1));
        View spacer=new View(this);
        bar.addView(spacer,new LinearLayout.LayoutParams(Ui.dp(this,10),1));
        bar.addView(quickActionButton("移到最后",()->moveToBottom(null)),new LinearLayout.LayoutParams(0,-2,1));
        return bar;
    }

    private TextView quickActionButton(String label,Runnable action){
        TextView btn=new TextView(this);
        btn.setText(label);
        btn.setTextSize(14);
        btn.setTextColor(getColor(R.color.dialog_action));
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(Ui.dp(this,12),Ui.dp(this,10),Ui.dp(this,12),Ui.dp(this,10));
        btn.setBackground(Ui.roundRect(0x1a3f78e0,Ui.dp(this,8)));
        btn.setContentDescription(label);
        btn.setOnClickListener(v->action.run());
        return btn;
    }

    private void cancelTap(){
        tapId=null;tapCell=null;
        if(grid!=null)grid.removeCallbacks(longPress);
    }

    private void showItemMenu(long id,View anchor){
        if(busy||dragging||draft==null||!knownIds.contains(id))return;
        PopupMenu menu=new PopupMenu(this,anchor);
        int count=draft.selected.contains(id)?draft.selected.size():1;
        String suffix=count>1?"（"+count+" 项）":"";
        menu.getMenu().add(0,1,0,"移到最前"+suffix);
        menu.getMenu().add(0,2,1,"移到最后"+suffix);
        menu.setOnMenuItemClickListener(item->{
            if(item.getItemId()==1){moveToTop(id);return true;}
            if(item.getItemId()==2){moveToBottom(id);return true;}
            return false;
        });
        menu.show();
    }

    void moveToTop(Long anchorId){moveToEdge(anchorId,true);}
    void moveToBottom(Long anchorId){moveToEdge(anchorId,false);}

    private void moveToEdge(Long anchorId,boolean toTop){
        if(busy||dragging||draft==null||draft.order.isEmpty())return;
        Set<Long> targets;
        if(anchorId!=null){
            if(!knownIds.contains(anchorId))return;
            targets=draft.selected.contains(anchorId)?new HashSet<>(draft.selected):Collections.singleton(anchorId);
        }else{
            if(draft.selected.isEmpty())return;
            targets=new HashSet<>(draft.selected);
        }
        ArrayList<Long> moved=new ArrayList<>(targets.size());
        ArrayList<Long> rest=new ArrayList<>(draft.order.size());
        for(int i=0,n=draft.order.size();i<n;i++){
            long id=draft.order.get(i);
            if(targets.contains(id))moved.add(id);
            else rest.add(id);
        }
        if(moved.isEmpty())return;
        ArrayList<Long> updated=new ArrayList<>(draft.order.size());
        if(toTop){updated.addAll(moved);updated.addAll(rest);}
        else{updated.addAll(rest);updated.addAll(moved);}
        if(!updated.equals(draft.order)){
            draft.order.clear();
            draft.order.addAll(updated);
            draft.dirty=true;
        }
        refresh(0,null,Collections.emptySet());
        status();
        int targetPos=toTop?0:Math.max(0,visible.size()-1);
        grid.setSelection(targetPos);
        if(category.isEmpty())prefetchAround(targetPos,Math.max(grid.getChildCount(),grid.getNumColumns()*6));
        else if("tag".equals(category))prefetchTagCoversAround(targetPos,Math.max(grid.getChildCount(),grid.getNumColumns()*6));
        else if("folder".equals(category))prefetchFolderCoversAround(targetPos,Math.max(grid.getChildCount(),grid.getNumColumns()*6));
        Ui.toast(this,"已将 "+moved.size()+" 项移到"+(toTop?"最前":"最后"));
    }

    private void prefetchFolderCoversAround(int firstVisible,int visibleCount){
        if(destroyed||busy||!"folder".equals(category)||visible.isEmpty())return;
        int total=visible.size();
        int count=Math.max(visibleCount,grid.getNumColumns()*4);
        int from=Math.max(0,firstVisible-8);
        int to=Math.min(total,firstVisible+count+16);
        List<Models.FolderNode> missing=new ArrayList<>(CategoryCovers.COVER_BATCH_SIZE);
        Map<String,Long> pathToId=new HashMap<>();
        for(int i=from;i<to&&missing.size()<CategoryCovers.COVER_BATCH_SIZE;i++){
            long id=visible.get(i);
            Models.MediaItem item=categoryMedia.get(id);
            String path=categoryKeys.get(id);
            if(item!=null&&item.uri.isEmpty()&&path!=null&&requestedFolderCovers.add(id)){
                Models.FolderNode node=new Models.FolderNode();
                node.path=path;
                node.directCount=1;
                missing.add(node);
                pathToId.put(path,id);
            }
        }
        if(missing.isEmpty())return;
        prefetchExecutor.execute(()->{
            Map<String,String> loaded;
            try{
                AppDatabase db=AppDatabase.get(this);
                loaded=CategoryCovers.resolveFolderCoversBatch(this,db,missing,
                        CategoryCovers.folderSortKey(this,db),false);
            }catch(Exception ignored){
                loaded=Collections.emptyMap();
            }
            Map<String,String> finalLoaded=loaded;
            runOnUiThread(()->{
                if(destroyed||isDestroyed()||isFinishing()||finalLoaded.isEmpty())return;
                Set<Long> updatedIds=new HashSet<>();
                for(Map.Entry<String,String> entry:finalLoaded.entrySet()){
                    Long id=pathToId.get(entry.getKey());
                    if(id==null)continue;
                    Models.MediaItem item=categoryMedia.get(id);
                    if(item!=null&&entry.getValue()!=null){
                        item.uri=entry.getValue();
                        updatedIds.add(id);
                    }
                }
                if(!dragging&&!updatedIds.isEmpty()){
                    int first=grid.getFirstVisiblePosition(),last=grid.getLastVisiblePosition();
                    boolean touchesViewport=false;
                    for(int i=Math.max(0,first);i<=last&&i<visible.size();i++){
                        if(updatedIds.contains(visible.get(i))){touchesViewport=true;break;}
                    }
                    if(touchesViewport)adapter.notifyDataSetChanged();
                }
            });
        });
    }

    private void prefetchTagCoversAround(int firstVisible,int visibleCount){
        if(destroyed||busy||!"tag".equals(category)||visible.isEmpty())return;
        int total=visible.size();
        int count=Math.max(visibleCount,grid.getNumColumns()*4);
        int from=Math.max(0,firstVisible-8);
        int to=Math.min(total,firstVisible+count+16);
        List<Long> missing=new ArrayList<>(TagCatalog.COVER_BATCH_SIZE);
        for(int i=from;i<to&&missing.size()<TagCatalog.COVER_BATCH_SIZE;i++){
            long id=visible.get(i);
            Models.MediaItem item=categoryMedia.get(id);
            if(item!=null&&item.uri.isEmpty()&&requestedTagCovers.add(id)){
                missing.add(id);
            }
        }
        if(missing.isEmpty())return;
        prefetchExecutor.execute(()->{
            Map<Long,String> loaded;
            try{
                loaded=TagCatalog.resolveCoversBatch(AppDatabase.get(this),missing);
            }catch(Exception ignored){
                loaded=Collections.emptyMap();
            }
            Map<Long,String> finalLoaded=loaded;
            runOnUiThread(()->{
                if(destroyed||isDestroyed()||isFinishing()||finalLoaded.isEmpty())return;
                for(Map.Entry<Long,String> entry:finalLoaded.entrySet()){
                    Models.MediaItem item=categoryMedia.get(entry.getKey());
                    if(item!=null&&entry.getValue()!=null)item.uri=entry.getValue();
                }
                if(!dragging){
                    int first=grid.getFirstVisiblePosition(),last=grid.getLastVisiblePosition();
                    boolean touchesViewport=false;
                    for(int i=Math.max(0,first);i<=last&&i<visible.size();i++){
                        if(finalLoaded.containsKey(visible.get(i))){touchesViewport=true;break;}
                    }
                    if(touchesViewport)adapter.notifyDataSetChanged();
                }
            });
        });
    }

    private void prefetchAround(int firstVisible,int visibleCount){
        if(destroyed||busy||!category.isEmpty()||visible.isEmpty())return;
        int total=visible.size();
        int count=Math.max(visibleCount,grid.getNumColumns()*6);
        int from=Math.max(0,firstVisible-PREFETCH_MARGIN);
        int to=Math.min(total,firstVisible+count+PREFETCH_MARGIN);
        List<Long> missing=new ArrayList<>();
        for(int i=from;i<to&&missing.size()<PREFETCH_WINDOW;i++){
            long id=visible.get(i);
            if(mediaCache.get(id)==null&&inflightPrefetch.add(id)){
                missing.add(id);
            }
        }
        if(missing.isEmpty())return;
        prefetchExecutor.execute(()->{
            Map<Long,Models.MediaItem> loaded;
            try{
                loaded=CustomOrder.loadMediaByIds(AppDatabase.get(this),missing);
            }catch(Exception ignored){
                loaded=Collections.emptyMap();
            }
            Map<Long,Models.MediaItem> finalLoaded=loaded;
            runOnUiThread(()->{
                inflightPrefetch.removeAll(missing);
                if(destroyed||isDestroyed()||isFinishing())return;
                for(Map.Entry<Long,Models.MediaItem> entry:finalLoaded.entrySet()){
                    mediaCache.put(entry.getKey(),entry.getValue());
                }
                if(!finalLoaded.isEmpty()&&!dragging){
                    int first=grid.getFirstVisiblePosition(),last=grid.getLastVisiblePosition();
                    boolean touchesViewport=false;
                    for(int i=Math.max(0,first);i<=last&&i<visible.size();i++){
                        if(finalLoaded.containsKey(visible.get(i))){touchesViewport=true;break;}
                    }
                    if(touchesViewport)adapter.notifyDataSetChanged();
                }
            });
        });
    }

    private void toggle(long id){
        if(busy||dragging||!knownIds.contains(id))return;
        draft.toggle(id);
        adapter.notifyDataSetChanged();status();
    }

    private void readDraft(Bundle state){
        try{
            AppDatabase db=AppDatabase.get(this);
            Map<Long,Models.MediaItem> found=new HashMap<>();
            List<Long> loadedDefaults=new ArrayList<>();
            List<Long> initial;
            Set<Long> validIds;
            if(category.isEmpty()){
                LibraryQuery base=LibraryQuery.parse(query.json());base.sort="modified";base.ascending=false;
                loadedDefaults=base.ids(db);
                LibraryQuery ordered=LibraryQuery.parse(query.json());
                ordered.sort=CustomOrder.exists(db,query)?"custom":"modified";ordered.ascending=false;
                initial=ordered.ids(db);
                validIds=new HashSet<>(loadedDefaults.size()+initial.size());
                validIds.addAll(loadedDefaults);
                validIds.addAll(initial);
            }else{
                Map<Long,String> loadedKeys=new HashMap<>();
                initial=CategoryOrderEditor.load(db,category,tagGroup,found,loadedKeys,loadedDefaults);
                validIds=new HashSet<>(found.keySet());
                runOnUiThread(()->{if(!destroyed&&!isDestroyed()){categoryKeys.clear();categoryKeys.putAll(loadedKeys);}});
            }
            List<Long> ids=state!=null&&state.containsKey("draft")?SelectionStore.read(this,state.getString("draft")):initial;
            ids.removeIf(id->!validIds.contains(id));
            Set<Long> present=new HashSet<>(ids);for(long id:loadedDefaults)if(present.add(id))ids.add(id);
            if(category.isEmpty()&&!ids.isEmpty()){
                List<Long> initialWindow=new ArrayList<>(ids.subList(0,Math.min(ids.size(),PREFETCH_WINDOW)));
                found.putAll(CustomOrder.loadMediaByIds(db,initialWindow));
            }
            OrderDraft ready=new OrderDraft(ids);
            if(state!=null){
                ready.dirty=state.getBoolean("dirty");
                if(state.containsKey("chosen"))ready.selected.addAll(SelectionStore.read(this,state.getString("chosen")));
                ready.selected.retainAll(validIds);
            }
            List<Long> finalDefaults=loadedDefaults;
            runOnUiThread(()->{
                if(destroyed||isDestroyed())return;
                defaults=finalDefaults;
                knownIds.clear();knownIds.addAll(validIds);
                if(category.isEmpty()){
                    mediaCache.evictAll();
                    for(Map.Entry<Long,Models.MediaItem> entry:found.entrySet())mediaCache.put(entry.getKey(),entry.getValue());
                }else{
                    categoryMedia.clear();categoryMedia.putAll(found);
                }
                draft=ready;busy=false;refresh(0,null,Collections.emptySet());status();
                if("tag".equals(category)&&!visible.isEmpty()){
                    prefetchTagCoversAround(0,Math.max(grid.getChildCount(),grid.getNumColumns()*4));
                }else if("folder".equals(category)&&!visible.isEmpty()){
                    prefetchFolderCoversAround(0,Math.max(grid.getChildCount(),grid.getNumColumns()*4));
                }
            });
        }catch(Exception error){runOnUiThread(()->{if(destroyed||isDestroyed())return;Ui.toast(this,SidecarManager.message(error));finish();});}
    }

    private void begin(long id,View tile,MotionEvent event){
        if(tile.getWidth()==0||tile.getHeight()==0)return;
        cancelTap();
        grid.requestDisallowInterceptTouchEvent(true);
        pointer=event.getPointerId(0);held=id;
        dragX=event.getX();dragY=event.getY();
        grabX=dragX-tile.getLeft();grabY=dragY-tile.getTop();
        draft.begin(id);dragging=true;
        ghostBitmap=Bitmap.createBitmap(tile.getWidth(),tile.getHeight(),Bitmap.Config.ARGB_8888);
        int[] decorations={R.id.badgeStateRow,R.id.badgeRating,R.id.badgeVideo,R.id.mediaFilename,R.id.selectionOverlay};
        int[] visibility=new int[decorations.length];
        for(int n=0;n<decorations.length;n++){
            View decoration=tile.findViewById(decorations[n]);
            visibility[n]=decoration.getVisibility();
            decoration.setVisibility(View.INVISIBLE);
        }
        tile.draw(new Canvas(ghostBitmap));
        for(int n=0;n<decorations.length;n++)tile.findViewById(decorations[n]).setVisibility(visibility[n]);
        ghost=new ImageView(this);ghost.setImageBitmap(ghostBitmap);ghost.setAlpha(.92f);
        stage.addView(ghost,new FrameLayout.LayoutParams(tile.getWidth(),tile.getHeight()));
        moveGhost();
        ghost.setScaleX(.91f);ghost.setScaleY(.91f);ghost.animate().scaleX(1.03f).scaleY(1.03f).setDuration(100).start();
        refresh(105,null,Collections.emptySet());status();
        grid.post(edgeScroll);
    }

    private void track(MotionEvent event){
        int action=event.getActionMasked(),index=event.findPointerIndex(pointer);
        if(index<0||action==MotionEvent.ACTION_CANCEL){finishDrag(false);return;}
        if(action==MotionEvent.ACTION_MOVE){
            dragX=event.getX(index);dragY=event.getY(index);
            moveGhost();place(dragX,dragY);
        }else if(action==MotionEvent.ACTION_UP||(action==MotionEvent.ACTION_POINTER_UP&&index==event.getActionIndex())){
            finishDrag(true);
        }
    }

    private void moveGhost(){ghost.setTranslationX(dragX-grabX);ghost.setTranslationY(dragY-grabY);}

    void place(float x,float y){
        int at=grid.pointToPosition((int)x,(int)y);
        if(at<0||at>=visible.size())return;
        long target=visible.get(at);
        int from=heldIndex;
        if(from<0||from>=visible.size()||visible.get(from)!=held){
            from=visible.indexOf(held);
            heldIndex=from;
        }
        View cell=grid.getChildAt(at-grid.getFirstVisiblePosition());
        if(from<0||target==held||cell==null)return;
        boolean after=at>from;
        boolean sameRow=at/grid.getNumColumns()==from/grid.getNumColumns();
        float position=sameRow?x:y;
        float center=sameRow?(cell.getLeft()+cell.getRight())/2f:(cell.getTop()+cell.getBottom())/2f;
        if(after?position<center:position>center)return;
        Map<Long,PointF> positions=captureVisiblePositions();
        int blockSize=draft.block!=null?draft.block.size():0;
        boolean fastOrderSync=blockSize>0&&from+blockSize<=draft.order.size()&&draft.order.get(from).equals(draft.block.get(0));
        if(fastOrderSync){
            if(after){
                Collections.rotate(visible.subList(from,at+1),-1);
                Collections.rotate(draft.order.subList(from,at+blockSize),-blockSize);
            }else{
                Collections.rotate(visible.subList(at,from+1),1);
                Collections.rotate(draft.order.subList(at,from+blockSize),blockSize);
            }
            heldIndex=at;
            animateVisibleChange(positions,145,null,Collections.emptySet());
        }else{
            draft.place(target,after);
            refresh(145,null,Collections.emptySet());
        }
    }

    private void finishDrag(boolean accepted){
        if(!dragging)return;
        grid.removeCallbacks(edgeScroll);
        PointF anchor=new PointF(ghost.getTranslationX(),ghost.getTranslationY());
        ImageView released=ghost;Bitmap bitmap=ghostBitmap;
        Set<Long> releasedIds=draft.moving;
        ghost=null;ghostBitmap=null;dragging=false;pointer=-1;heldIndex=-1;draft.end(accepted);
        grid.requestDisallowInterceptTouchEvent(false);
        refresh(270,anchor,releasedIds);status();
        released.animate().alpha(0).scaleX(.93f).scaleY(.93f).setDuration(155).withEndAction(()->{
            stage.removeView(released);released.setImageDrawable(null);bitmap.recycle();
        }).start();
    }

    private Map<Long,PointF> captureVisiblePositions(){
        Map<Long,PointF> positions=new HashMap<>();
        for(int n=0;n<grid.getChildCount();n++){
            View child=grid.getChildAt(n);
            if(child.getTag() instanceof Long)positions.put((Long)child.getTag(),new PointF(child.getX(),child.getY()));
        }
        return positions;
    }

    private void refresh(int duration,PointF expandFrom,Set<Long> expanded){
        Map<Long,PointF> positions=captureVisiblePositions();
        ArrayList<Long> nextVisible=new ArrayList<>(draft.order.size());
        int nextHeldIndex=-1;
        if(dragging&&draft.moving!=null){
            for(int i=0,n=draft.order.size();i<n;i++){
                long id=draft.order.get(i);
                if(id==held){nextHeldIndex=nextVisible.size();nextVisible.add(id);}
                else if(!draft.moving.contains(id))nextVisible.add(id);
            }
        }else{
            nextVisible.addAll(draft.order);
        }
        visible=nextVisible;
        heldIndex=nextHeldIndex;
        animateVisibleChange(positions,duration,expandFrom,expanded);
    }

    private void animateVisibleChange(Map<Long,PointF> positions,int duration,PointF expandFrom,Set<Long> expanded){
        adapter.notifyDataSetChanged();
        int generation=++animationGeneration;
        if(duration==0)return;
        grid.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            public boolean onPreDraw(){
                grid.getViewTreeObserver().removeOnPreDrawListener(this);
                if(generation!=animationGeneration)return true;
                for(int n=0;n<grid.getChildCount();n++){
                    View child=grid.getChildAt(n);
                    if(!(child.getTag() instanceof Long))continue;
                    long id=(Long)child.getTag();
                    PointF old=expandFrom!=null&&expanded.contains(id)?expandFrom:positions.get(id);
                    if(old==null)continue;
                    child.animate().cancel();
                    child.setTranslationX(old.x-child.getLeft());child.setTranslationY(old.y-child.getTop());
                    if(old==expandFrom){child.setScaleX(.82f);child.setScaleY(.82f);}
                    child.animate().translationX(0).translationY(0).scaleX(1).scaleY(1).setDuration(duration)
                            .setInterpolator(new DecelerateInterpolator()).start();
                }
                return true;
            }
        });
    }

    void status(){
        heading.setText("自定义排序"+(draft.selected.isEmpty()?"":" · "+draft.selected.size()));
        if(selectionBar!=null)selectionBar.setVisibility(!draft.selected.isEmpty()&&!dragging?View.VISIBLE:View.GONE);
        note.setText("点击缩略图多选，拖动上方手柄整体移动，长按可置顶/置底。右上角 √ 保存。"+(category.isEmpty()?"":"置顶项目仍优先显示。")+(draft.dirty?" 未保存":""));
    }

    void reset(){
        if(busy||dragging)return;
        String order="tag".equals(category)?"标签创建时间":"最后修改日期";
        DisplayOptions.plain(new AlertDialog.Builder(this).setTitle("恢复默认排序？")
                .setMessage("当前自定义排序将丢失，恢复按"+order+"从新到旧排列。点击 √ 后保存。")
                .setPositiveButton("重置",(dialog,which)->{draft.reset(defaults);refresh(0,null,Collections.emptySet());status();})
                .setNegativeButton("取消",null).show());
    }

    void save(){
        if(busy||dragging)return;
        busy=true;List<Long> ids=new ArrayList<>(draft.order);
        TaskUi.worker.execute(()->{
            try{
                AppDatabase db=AppDatabase.get(this);
                if(category.isEmpty())CustomOrder.save(db,query,ids);
                else CategoryOrderEditor.save(db,category,tagGroup,ids,categoryKeys);
                MediaSort order=new MediaSort(this,query);
                String key=category.isEmpty()?order.key("sort"):category+"Sort";
                String direction=category.isEmpty()?order.key("sortAscending"):category+"Ascending";
                if(!getSharedPreferences("display",0).edit().putString(key,"custom").putBoolean(direction,true).commit())
                    throw new java.io.IOException("无法保存排序偏好，请重试");
                runOnUiThread(()->{setResult(RESULT_OK);finish();});
            }catch(Exception error){runOnUiThread(()->{busy=false;Ui.toast(this,SidecarManager.message(error));});}
        });
    }

    @Override public void onBackPressed(){
        if(dragging){finishDrag(false);return;}
        if(busy){Ui.toast(this,"正在处理，请稍候");return;}
        if(draft!=null&&draft.dirty)DisplayOptions.plain(new AlertDialog.Builder(this).setTitle("放弃未保存的排序？")
                .setPositiveButton("放弃",(dialog,which)->finish()).setNegativeButton("继续编辑",null).show());
        else super.onBackPressed();
    }
    @Override protected void onSaveInstanceState(Bundle out){
        if(draft!=null){
            if(dragging)finishDrag(false);
            out.putString("draft",SelectionStore.save(this,draft.order));
            out.putString("chosen",SelectionStore.save(this,new ArrayList<>(draft.selected)));
            out.putBoolean("dirty",draft.dirty);
        }
        super.onSaveInstanceState(out);
    }
    @Override protected void onDestroy(){
        destroyed=true;
        if(dragging)finishDrag(false);
        cancelTap();
        if(grid!=null)grid.removeCallbacks(edgeScroll);
        prefetchExecutor.shutdownNow();
        super.onDestroy();
    }
}
