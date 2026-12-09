package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** One collection per model; a photo can appear in multiple collections. */
final class ModelRecommendationBrowser extends GridView implements AbsListViewSelectionDrag.TouchHost {
    private static final String SORT_KEY="modelRecommendations";
    static final String MODEL_DEFAULT_COVER_PREFIX="modelDefaultCover:";
    private final Activity activity;
    final CollectionBookmarkSelection selection;
    final AbsListViewSelectionDrag<String> selectionDrag;
    private SafeFastScrollListView.DragTouchHandler dragTouchHandler;
    private boolean dragCancelDispatched;
    private Set<String> pinnedEngines=Collections.emptySet();
    private final List<Card> cards=new ArrayList<>();
    private int generation,mode;

    record Card(AssistEngine engine,int count,String cover) {}

    ModelRecommendationBrowser(Activity activity){
        super(activity);
        this.activity=activity;
        selection=new CollectionBookmarkSelection(activity,()->((BaseAdapter)getAdapter()).notifyDataSetChanged(),
                new CollectionBookmarkSelection.Callbacks(){
                    @Override public boolean isPinned(String key){
                        String id=engineIdFromKey(key);
                        return id!=null&&pinnedEngines.contains(id);
                    }
                    @Override public void setPinned(List<String> keys,boolean pin){
                        List<String> ids=engineIdsFromKeys(keys);
                        if(ids.isEmpty())return;
                        TaskUi.notice(activity,pin?"置顶":"取消置顶",p->{
                            CategoryCovers.pinModels(AppDatabase.get(activity),ids,pin);
                            return pin?"已置顶":"已取消置顶";
                        },ModelRecommendationBrowser.this::reload);
                    }
                    @Override public void resetCovers(List<String> keys){
                        List<String> ids=engineIdsFromKeys(keys);
                        if(ids.isEmpty())return;
                        TaskUi.notice(activity,"恢复默认缩略图",p->{
                            AppDatabase db=AppDatabase.get(activity);
                            for(String id:ids)CategoryCovers.modelCover(db,id,0);
                            return "已恢复默认缩略图";
                        },ModelRecommendationBrowser.this::reload);
                    }
                });
        selectionDrag=new AbsListViewSelectionDrag<>(this,new AbsListViewSelectionDrag.Host<>(){
            @Override public int itemCount(){return cards.size();}
            @Override public String itemKeyAt(int position){return Bookmarks.key(query(cards.get(position).engine()));}
            @Override public boolean isSelectionMode(){return selection.active();}
            @Override public Set<String> selectedKeys(){return selection.selected;}
            @Override public void enterSelectionMode(){selection.enterSelectionMode();}
            @Override public void onSelectionUpdated(){selection.onSelectionUpdated();}
            @Override public void exitSelectionMode(){selection.cancel();}
        });
        selection.setOnExitSelection(selectionDrag::resetAnchor);
        selection.setOnResetAnchor(selectionDrag::resetAnchor);
        setHorizontalSpacing(Ui.dp(activity,2));
        setVerticalSpacing(Ui.dp(activity,2));
        setAdapter(new BaseAdapter(){
            @Override public int getCount(){return cards.size();}
            @Override public Card getItem(int index){return cards.get(index);}
            @Override public long getItemId(int index){return getItem(index).engine().ordinal();}
            @Override public View getView(int index,View old,ViewGroup parent){
                Card card=getItem(index);
                View view=CoverCards.collection(activity,old,parent,mode,card.engine().shortTitle(),card.count(),"",card.cover());
                CoverCards.Holder holder=(CoverCards.Holder)view.getTag();
                if(card.cover()==null){
                    holder.image.setScaleType(android.widget.ImageView.ScaleType.FIT_XY);
                    holder.image.setBackgroundColor(activity.getColor(R.color.surface2));
                    holder.image.setImageDrawable(new android.graphics.drawable.InsetDrawable(
                            new ToolbarIcons.Icon("modelRecommendations",activity.getColor(R.color.muted)),.30f));
                }else holder.image.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                AlbumSelection.mark(view,selection.contains(query(card.engine())));
                return view;
            }
        });
        setOnItemClickListener((parent,view,index,id)->{
            AssistEngine engine=cards.get(index).engine();
            LibraryQuery q=query(engine);
            if(selection.active()){
                selection.toggle(new Bookmarks.Target(engine.shortTitle(),q));
                selectionDrag.tapped(Bookmarks.key(q));
            }else{
                activity.startActivity(new Intent(activity,GalleryActivity.class)
                        .putExtra("query",q.json()).putExtra("title",engine.shortTitle()));
            }
        });
        setOnItemLongClickListener((parent,view,index,id)->{
            selectionDrag.begin(index);
            return true;
        });
        reload();
    }

    @Override public void setDragTouchHandler(SafeFastScrollListView.DragTouchHandler handler){
        dragTouchHandler=handler;
        dragCancelDispatched=false;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent ev){
        int action=ev.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN)dragCancelDispatched=false;
        if(dragTouchHandler!=null&&dragTouchHandler.onTouch(ev)){
            if(!dragCancelDispatched){
                dragCancelDispatched=true;
                MotionEvent cancel=MotionEvent.obtain(ev);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)dragCancelDispatched=false;
            return true;
        }
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)dragCancelDispatched=false;
        return super.dispatchTouchEvent(ev);
    }

    private String engineIdFromKey(String key){
        for(AssistEngine engine:AssistEngine.values()){
            if(Bookmarks.key(query(engine)).equals(key))return engine.id;
        }
        return null;
    }

    private List<String> engineIdsFromKeys(List<String> keys){
        List<String> out=new ArrayList<>();
        for(String key:keys){
            String id=engineIdFromKey(key);
            if(id!=null)out.add(id);
        }
        return out;
    }

    static LibraryQuery query(AssistEngine engine){
        LibraryQuery query=new LibraryQuery();
        query.mode="modelRecommendations";
        query.rule=engine.id;
        query.categoryCover=true;
        return query;
    }

    static Card resolveEngineCard(AppDatabase db,AssistEngine engine){
        if(!BuildConfig.AUTO_TAG||engine==null)return new Card(engine,0,null);
        android.database.sqlite.SQLiteDatabase sql=db.getReadableDatabase();
        String where=AutoTagStore.LIVE+" AND "+AssistStore.cached(engine);
        int count=0;
        long latestId=0L;
        try(android.database.Cursor c=sql.rawQuery(
                "SELECT COUNT(*),COALESCE(MAX(m.id),0) FROM media m WHERE "+where,null)){
            if(c.moveToFirst()){
                count=c.getInt(0);
                latestId=c.getLong(1);
            }
        }
        if(count<=0)return new Card(engine,0,null);
        String manualKey=CategoryCovers.MODEL_COVER_PREFIX+engine.id;
        try(android.database.Cursor manual=sql.rawQuery(
                "SELECT m.uri FROM library_settings s JOIN media m ON CAST(s.value AS INTEGER)=m.id"
                        +" WHERE s.key=? AND "+where+" LIMIT 1",
                new String[]{manualKey})){
            if(manual.moveToFirst()){
                String uri=manual.getString(0);
                if(uri!=null&&!uri.isEmpty())return new Card(engine,count,uri);
            }
        }
        String key=MODEL_DEFAULT_COVER_PREFIX+engine.id;
        try(android.database.Cursor sticky=sql.rawQuery(
                "SELECT m.uri FROM library_settings s JOIN media m ON CAST(s.value AS INTEGER)=m.id"
                        +" WHERE s.key=? AND "+where+" LIMIT 1",
                new String[]{key})){
            if(sticky.moveToFirst()){
                String uri=sticky.getString(0);
                if(uri!=null&&!uri.isEmpty())return new Card(engine,count,uri);
            }
        }
        long coverId=0L;
        String coverUri=null;
        if(latestId>0L){
            try(android.database.Cursor c=sql.rawQuery("SELECT uri FROM media WHERE id=?",
                    new String[]{Long.toString(latestId)})){
                if(c.moveToFirst()){
                    String uri=c.getString(0);
                    if(uri!=null&&!uri.isEmpty()){
                        coverId=latestId;
                        coverUri=uri;
                    }
                }
            }
        }
        if(coverUri==null){
            try(android.database.Cursor c=sql.rawQuery(
                    "SELECT m.id,m.uri FROM media m WHERE "+where+" ORDER BY m.id DESC LIMIT 1",null)){
                if(c.moveToFirst()){
                    coverId=c.getLong(0);
                    coverUri=c.getString(1);
                }
            }
        }
        if(coverId>0L&&coverUri!=null&&!coverUri.isEmpty()){
            try{
                android.database.sqlite.SQLiteDatabase wdb=db.getWritableDatabase();
                if(!wdb.isReadOnly()){
                    wdb.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",
                            new Object[]{key,Long.toString(coverId)});
                }
            }catch(Exception ignored){}
        }
        return new Card(engine,count,coverUri);
    }

    void reload(){
        int token=++generation;
        mode=CategoryView.MODEL_RECOMMENDATIONS.configure(this);
        SharedPreferences prefs=activity.getSharedPreferences("display",0);
        boolean byCount="count".equals(prefs.getString(SORT_KEY+"Sort","name"));
        boolean ascending=prefs.getBoolean(SORT_KEY+"Ascending",true);
        TaskUi.interactionWorker.execute(()->{
            AppDatabase db=AppDatabase.get(activity);
            Set<String> pins=CategoryCovers.modelPins(db);
            List<Card> rows=new ArrayList<>();
            for(AssistEngine engine:AssistEngine.values()){
                rows.add(resolveEngineCard(db,engine));
            }
            Comparator<Card> pinned=Comparator.comparing(card->!pins.contains(card.engine().id));
            Comparator<Card> name=Comparator.comparing(card->card.engine().shortTitle(),String.CASE_INSENSITIVE_ORDER);
            Comparator<Card> order=byCount?Comparator.comparingInt(Card::count):name;
            rows.sort(pinned.thenComparing(ascending?order:order.reversed()).thenComparing(name));
            activity.runOnUiThread(()->{
                if(token!=generation||activity.isFinishing()||activity.isDestroyed())return;
                pinnedEngines=pins;
                cards.clear();
                cards.addAll(rows);
                List<Bookmarks.Target> targets=new ArrayList<>(cards.size());
                for(Card card:cards)targets.add(new Bookmarks.Target(card.engine().shortTitle(),query(card.engine())));
                selection.rows(targets);
                ((BaseAdapter)getAdapter()).notifyDataSetChanged();
            });
        });
    }

    void sort(){
        ToolbarChoices.sort(activity,activity.findViewById(R.id.btnSort),SORT_KEY,
                new String[]{"name","count"},new String[]{"名称","媒体数量"},true,this::reload);
    }

    void presentation(){CategoryView.MODEL_RECOMMENDATIONS.show(activity,this::reload);}

    @Override protected void onDetachedFromWindow(){generation++;super.onDetachedFromWindow();}
}
