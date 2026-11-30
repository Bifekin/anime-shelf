package com.animeshelf.app;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PointF;
import android.os.Bundle;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.*;
import java.util.*;

public final class CustomOrderActivity extends BaseGalleryActivity {
    LibraryQuery query;
    OrderDraft draft;
    final Map<Long,Models.MediaItem> media=new HashMap<>();
    List<Long> defaults=new ArrayList<>();
    List<Long> visible=Collections.emptyList();
    GridView grid;
    FrameLayout stage;
    TextView heading,note;
    boolean busy=true,dragging;
    private String category="";
    private long tagGroup,held;
    private final Map<Long,String> categoryKeys=new HashMap<>();
    private float dragX,dragY,grabX,grabY;
    private int pointer=-1;
    private Long tapId;
    private float tapX,tapY;
    private ImageView ghost;
    private Bitmap ghostBitmap;
    private int animationGeneration;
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

    final BaseAdapter adapter=new BaseAdapter(){
        public int getCount(){return visible.size();}
        public Object getItem(int position){return visible.get(position);}
        public long getItemId(int position){return visible.get(position);}
        public boolean hasStableIds(){return true;}
        public View getView(int position,View recycled,ViewGroup parent){
            long id=visible.get(position);
            Models.MediaItem item=media.get(id);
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
            if(item.offline||item.uri.isEmpty()){
                image.setTag(null);
                image.setImageDrawable(item.offline?new android.graphics.drawable.ColorDrawable(0xff252936)
                        :new ToolbarIcons.Icon("folder",getColor(R.color.settings_secondary)));
                image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            }else{
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                ThumbnailLoader.get(CustomOrderActivity.this).load(item,image,320);
            }
            boolean heldTile=dragging&&id==held;
            ThumbnailDecorations.bind(tile,item,side,true,!heldTile);
            TextView name=tile.findViewById(R.id.mediaFilename);
            name.setText(item.name);
            name.setVisibility(!heldTile&&(!category.isEmpty()||getSharedPreferences("display",0).getBoolean("showFilenames",false))
                    ?View.VISIBLE:View.GONE);
            tile.findViewById(R.id.selectionOverlay).setVisibility(!heldTile&&draft.selected.contains(id)?View.VISIBLE:View.GONE);
            tile.setActivated(draft.selected.contains(id));
            tile.setTag(id);
            tile.setContentDescription(item.name);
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
            handle.setContentDescription("拖动排序："+item.name);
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
                    tapId=null;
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
                        tapId=id;tapX=event.getX();tapY=event.getY();
                    }
                }else if(action==MotionEvent.ACTION_MOVE&&tapId!=null){
                    int slop=ViewConfiguration.get(CustomOrderActivity.this).getScaledTouchSlop();
                    if(Math.abs(event.getX()-tapX)>slop||Math.abs(event.getY()-tapY)>slop)tapId=null;
                }else if(action==MotionEvent.ACTION_UP&&tapId!=null){
                    long id=tapId;tapId=null;
                    int position=pointToPosition((int)event.getX(),(int)event.getY());
                    if(position>=0&&position<visible.size()&&visible.get(position)==id){
                        MotionEvent cancel=MotionEvent.obtain(event);cancel.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);cancel.recycle();
                        toggle(id);
                        return true;
                    }
                }else if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN)tapId=null;
                return super.dispatchTouchEvent(event)||tapId!=null;
            }
        };
        grid.setFastScrollEnabled(true);
        grid.setOnItemClickListener((parent,view,position,id)->toggle(id));
        int columns=category.isEmpty()?getSharedPreferences("display",0).getInt("columns",3):CategoryOrderEditor.columns(this,category);
        grid.setNumColumns(Math.max(2,Math.min(6,columns)));
        grid.setHorizontalSpacing(Ui.dp(this,2));grid.setVerticalSpacing(Ui.dp(this,2));grid.setAdapter(adapter);
        stage.addView(grid,new FrameLayout.LayoutParams(-1,-1));page.addView(stage,new LinearLayout.LayoutParams(-1,0,1));
        note=SettingsUi.note(this,"正在读取…");page.addView(note);setContentView(page);Ui.blueChrome(this,page);
        TaskUi.worker.execute(()->readDraft(state));
    }

    private void toggle(long id){
        if(busy||dragging||!media.containsKey(id))return;
        draft.toggle(id);
        adapter.notifyDataSetChanged();status();
    }

    private void readDraft(Bundle state){
        try{
            AppDatabase db=AppDatabase.get(this);
            Map<Long,Models.MediaItem> found=new HashMap<>();
            List<Long> initial;
            if(category.isEmpty()){
                LibraryQuery base=LibraryQuery.parse(query.json());base.sort="modified";base.ascending=false;
                defaults=base.ids(db);
                LibraryQuery ordered=LibraryQuery.parse(query.json());
                ordered.sort=CustomOrder.exists(db,query)?"custom":"modified";ordered.ascending=false;
                for(Models.MediaItem item:ordered.page(db,0,-1))found.put(item.id,item);
                initial=ordered.ids(db);
            }else{
                initial=CategoryOrderEditor.load(db,category,tagGroup,found,categoryKeys,defaults);
            }
            List<Long> ids=state!=null&&state.containsKey("draft")?SelectionStore.read(this,state.getString("draft")):initial;
            ids.removeIf(id->!found.containsKey(id));
            Set<Long> present=new HashSet<>(ids);for(long id:defaults)if(present.add(id))ids.add(id);
            OrderDraft ready=new OrderDraft(ids);
            if(state!=null){
                ready.dirty=state.getBoolean("dirty");
                if(state.containsKey("chosen"))ready.selected.addAll(SelectionStore.read(this,state.getString("chosen")));
                ready.selected.retainAll(ids);
            }
            runOnUiThread(()->{if(isDestroyed())return;media.putAll(found);draft=ready;busy=false;refresh(0,null,Collections.emptySet());status();});
        }catch(Exception error){runOnUiThread(()->{Ui.toast(this,SidecarManager.message(error));finish();});}
    }

    private void begin(long id,View tile,MotionEvent event){
        if(tile.getWidth()==0||tile.getHeight()==0)return;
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
        int from=visible.indexOf(held);
        View cell=grid.getChildAt(at-grid.getFirstVisiblePosition());
        if(target==held||cell==null)return;
        boolean after=at>from;
        boolean sameRow=at/grid.getNumColumns()==from/grid.getNumColumns();
        float position=sameRow?x:y;
        float center=sameRow?(cell.getLeft()+cell.getRight())/2f:(cell.getTop()+cell.getBottom())/2f;
        if(after?position<center:position>center)return;
        draft.place(target,after);
        refresh(145,null,Collections.emptySet());
    }

    private void finishDrag(boolean accepted){
        if(!dragging)return;
        grid.removeCallbacks(edgeScroll);
        PointF anchor=new PointF(ghost.getTranslationX(),ghost.getTranslationY());
        ImageView released=ghost;Bitmap bitmap=ghostBitmap;
        Set<Long> releasedIds=draft.moving;
        ghost=null;ghostBitmap=null;dragging=false;pointer=-1;draft.end(accepted);
        grid.requestDisallowInterceptTouchEvent(false);
        refresh(270,anchor,releasedIds);status();
        released.animate().alpha(0).scaleX(.93f).scaleY(.93f).setDuration(155).withEndAction(()->{
            stage.removeView(released);released.setImageDrawable(null);bitmap.recycle();
        }).start();
    }

    private void refresh(int duration,PointF expandFrom,Set<Long> expanded){
        Map<Long,PointF> positions=new HashMap<>();
        for(int n=0;n<grid.getChildCount();n++){
            View child=grid.getChildAt(n);
            if(child.getTag() instanceof Long)positions.put((Long)child.getTag(),new PointF(child.getX(),child.getY()));
        }
        visible=new ArrayList<>();
        for(long id:draft.order)if(!dragging||id==held||!draft.moving.contains(id))visible.add(id);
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
        note.setText("点击缩略图多选，拖动上方手柄整体移动。右上角 √ 保存。"+(category.isEmpty()?"":"置顶项目仍优先显示。")+(draft.dirty?" 未保存":""));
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
    @Override protected void onDestroy(){grid.removeCallbacks(edgeScroll);super.onDestroy();}
}
