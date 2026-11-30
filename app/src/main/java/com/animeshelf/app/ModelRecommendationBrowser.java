package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** One collection per model; a photo can appear in multiple collections. */
final class ModelRecommendationBrowser extends GridView {
    private static final String SORT_KEY="modelRecommendations";
    private final Activity activity;
    final CollectionBookmarkSelection selection;
    private final List<Card> cards=new ArrayList<>();
    private int generation,mode;

    private record Card(AssistEngine engine,int count,String cover) {}

    ModelRecommendationBrowser(Activity activity){
        super(activity);
        this.activity=activity;
        selection=new CollectionBookmarkSelection(activity,()->((BaseAdapter)getAdapter()).notifyDataSetChanged());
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
            if(selection.active())selection.toggle(new Bookmarks.Target(engine.shortTitle(),query(engine)));
            else activity.startActivity(new Intent(activity,GalleryActivity.class)
                    .putExtra("query",query(engine).json()).putExtra("title",engine.shortTitle()));
        });
        setOnItemLongClickListener((parent,view,index,id)->{
            AssistEngine engine=cards.get(index).engine();
            selection.toggle(new Bookmarks.Target(engine.shortTitle(),query(engine)));
            return true;
        });
        reload();
    }

    static LibraryQuery query(AssistEngine engine){
        LibraryQuery query=new LibraryQuery();
        query.mode="modelRecommendations";
        query.rule=engine.id;
        query.categoryCover=false;
        return query;
    }

    void reload(){
        int token=++generation;
        mode=CategoryView.MODEL_RECOMMENDATIONS.configure(this);
        SharedPreferences prefs=activity.getSharedPreferences("display",0);
        boolean byCount="count".equals(prefs.getString(SORT_KEY+"Sort","name"));
        boolean ascending=prefs.getBoolean(SORT_KEY+"Ascending",true);
        TaskUi.worker.execute(()->{
            AppDatabase db=AppDatabase.get(activity);
            List<Card> rows=new ArrayList<>();
            for(AssistEngine engine:AssistEngine.values()){
                LibraryQuery query=query(engine);
                int count=query.count(db);
                rows.add(new Card(engine,count,count==0?null:db.firstCover(query)));
            }
            Comparator<Card> name=Comparator.comparing(card->card.engine().shortTitle(),String.CASE_INSENSITIVE_ORDER);
            Comparator<Card> order=byCount?Comparator.comparingInt(Card::count):name;
            rows.sort((ascending?order:order.reversed()).thenComparing(name));
            activity.runOnUiThread(()->{
                if(token!=generation||activity.isFinishing()||activity.isDestroyed())return;
                cards.clear();
                cards.addAll(rows);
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
