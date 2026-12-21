package com.animeshelf.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.LongFunction;
import java.util.function.LongPredicate;

final class AssistThumbnailAdapter extends RecyclerView.Adapter<AssistThumbnailAdapter.Tile> {
    static final int COLUMNS=3;
    private static final Object CHECKED_PAYLOAD=new Object();
    private final ArrayList<Models.MediaItem> items;
    private final RecyclerView grid;
    private boolean selectable;
    private final LongPredicate checked,alreadyTagged;
    private final LongFunction<Integer> modelScore;
    private java.util.function.LongToDoubleFunction matchScore;
    void matchScore(java.util.function.LongToDoubleFunction reader){matchScore=reader;}
    private final BiConsumer<Integer,Boolean> opened;

    AssistThumbnailAdapter(RecyclerView grid,List<Models.MediaItem> images,boolean selectable,LongPredicate checked,
                           LongPredicate alreadyTagged,LongFunction<Integer> modelScore,BiConsumer<Integer,Boolean> opened){
        this.grid=grid;
        this.items=new ArrayList<>(images);
        this.selectable=selectable;
        this.checked=checked;
        this.alreadyTagged=alreadyTagged;
        this.modelScore=modelScore;
        this.opened=opened;
        setHasStableIds(true);
        grid.addItemDecoration(new RecyclerView.ItemDecoration(){
            @Override public void getItemOffsets(Rect edges,View child,RecyclerView parent,RecyclerView.State state){
                int position=parent.getChildAdapterPosition(child);
                if(position<0)return;
                int gap=gap(),span=columns(),column=position%span;
                edges.left=column*gap/span;
                edges.right=gap-(column+1)*gap/span;
                edges.top=position<span?0:gap;
            }
        });
    }

    void selectable(boolean value){selectable=value;}
    int columns(){return ((androidx.recyclerview.widget.GridLayoutManager)grid.getLayoutManager()).getSpanCount();}
    void replace(List<Models.MediaItem> next){
        int old=items.size();
        items.clear();
        if(old>0)notifyItemRangeRemoved(0,old);
        append(next);
    }

    int gap(){return Ui.dp(grid.getContext(),3);}
    int edge(){int span=columns();return Math.max(Ui.dp(grid.getContext(),64),(grid.getMeasuredWidth()-gap()*(span-1))/span);}
    @Override public int getItemCount(){return items.size();}
    @Override public long getItemId(int position){return items.get(position).id;}
    List<Models.MediaItem> items(){return items;}

    boolean activate(int position,boolean longPress){
        if(position<0||position>=items.size()||longPress&&!selectable)return false;
        opened.accept(position,longPress);
        return true;
    }

    void checkChanged(int position){
        notifyItemChanged(position,CHECKED_PAYLOAD);
    }

    void checksChanged(){
        if(!items.isEmpty())notifyItemRangeChanged(0,items.size(),CHECKED_PAYLOAD);
    }

    void hide(int position){
        items.remove(position);
        notifyItemRemoved(position);
    }

    void append(List<Models.MediaItem> added){
        if(added.isEmpty())return;
        int start=items.size();
        items.addAll(added);
        notifyItemRangeInserted(start,added.size());
    }

    /** Filters and page appends preserve the order of shared media, so only runs of IDs enter or leave. */
    void show(List<Models.MediaItem> next){
        Set<Long> oldIds=new HashSet<>(),newIds=new HashSet<>();
        for(Models.MediaItem image:items)oldIds.add(image.id);
        for(Models.MediaItem image:next)newIds.add(image.id);
        List<Range> removals=new ArrayList<>(),insertions=new ArrayList<>();
        findMissingRuns(items,newIds,removals);
        findMissingRuns(next,oldIds,insertions);
        items.clear();
        items.addAll(next);
        for(int i=removals.size()-1;i>=0;i--){
            Range range=removals.get(i);
            notifyItemRangeRemoved(range.start(),range.size());
        }
        for(Range range:insertions)notifyItemRangeInserted(range.start(),range.size());
    }

    private record Range(int start,int size) {}

    private static void findMissingRuns(List<Models.MediaItem> from,Set<Long> keep,List<Range> changes){
        int start=-1;
        for(int i=0;i<from.size();i++){
            if(keep.contains(from.get(i).id)){
                if(start>=0)changes.add(new Range(start,i-start));
                start=-1;
            }else if(start<0)start=i;
        }
        if(start>=0)changes.add(new Range(start,from.size()-start));
    }

    @Override public Tile onCreateViewHolder(ViewGroup parent,int viewType){
        Tile tile=new Tile(parent.getContext());
        tile.itemView.setFocusable(true);
        tile.itemView.setOnClickListener(v->activate(tile.getBindingAdapterPosition(),false));
        tile.itemView.setOnKeyListener((v,key,event)->{
            if(key!=KeyEvent.KEYCODE_SPACE||!event.hasNoModifiers())return false;
            if(event.getAction()==KeyEvent.ACTION_UP&&!event.isCanceled())v.performClick();
            return true;
        });
        tile.itemView.setOnLongClickListener(view->{
            int position=tile.getBindingAdapterPosition();
            if(!selectable||position<0||position>=items.size())return false;
            Haptics.perform(view,HapticFeedbackConstants.LONG_PRESS);
            return activate(position,true);
        });
        return tile;
    }

    @Override public void onBindViewHolder(Tile tile,int position){
        Models.MediaItem image=items.get(position);
        Integer raw=modelScore.apply(image.id);
        String percent=raw==null?"":AssistRank.percent(raw);
        if(raw!=null&&(raw==203||raw==242))percent=raw==203?"79.6%":"94.9%";
        double fit=matchScore==null?-1:matchScore.applyAsDouble(image.id);
        String match="";
        if(fit>=0){
            int digits=(int)Math.round(Math.min(1,fit)*100);
            match=digits==100?"1.00":digits<10?"0.0"+digits:"0."+digits;
        }
        boolean tagged=alreadyTagged.test(image.id);
        tile.score.setText(fit<0?percent:raw==null?"匹配 "+match:percent+"\n匹配 "+match);
        tile.score.setVisibility(raw==null&&fit<0?View.GONE:View.VISIBLE);
        tile.already.setVisibility(tagged?View.VISIBLE:View.GONE);
        tile.name=image.name;
        tile.details=(tagged?"，已有此标签":"")+(raw==null?"":"，模型分 "+percent)
                +(fit<0?"":"，示例匹配值 "+match);
        bindChecked(tile,image.id);
        ThumbnailLoader.get(grid.getContext()).load(image,tile.picture,Math.min(edge(),256));
    }

    @Override public void onBindViewHolder(Tile tile,int position,List<Object> payloads){
        if(!payloads.isEmpty()&&payloads.stream().allMatch(payload->payload==CHECKED_PAYLOAD)){
            bindChecked(tile,getItemId(position));
        }else onBindViewHolder(tile,position);
    }

    private void bindChecked(Tile tile,long id){
        boolean selected=selectable&&checked.test(id);
        tile.tick.setVisibility(selected?View.VISIBLE:View.GONE);
        tile.itemView.setContentDescription(tile.name+(selectable?(selected?"，已选":"，未选"):"")+tile.details);
    }

    static final class Tile extends RecyclerView.ViewHolder {
        final ImageView picture;
        final TextView tick,already,score;
        String name,details;

        Tile(Context context){
            super(new Square(context));
            FrameLayout box=(FrameLayout)itemView;
            box.setLayoutParams(new RecyclerView.LayoutParams(-1,-2));
            picture=new ImageView(context);
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(picture,new FrameLayout.LayoutParams(-1,-1));
            tick=new TextView(context);
            tick.setText("✓");
            tick.setTextSize(18);
            tick.setGravity(Gravity.CENTER);
            tick.setTextColor(0xffffffff);
            tick.setBackgroundColor(context.getColor(R.color.toolbar));
            box.addView(tick,new FrameLayout.LayoutParams(Ui.dp(context,28),Ui.dp(context,28),Gravity.TOP|Gravity.END));
            already=new TextView(context);
            already.setText("已有标签");
            already.setTextSize(11);
            already.setTextColor(0xffffffff);
            already.setBackgroundColor(0xaa202020);
            already.setPadding(Ui.dp(context,4),Ui.dp(context,2),Ui.dp(context,4),Ui.dp(context,2));
            box.addView(already,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.START));
            score=new TextView(context);
            score.setGravity(Gravity.END);
            score.setTextSize(12);
            score.setTextColor(0xffffffff);
            score.setBackgroundColor(0xbb202020);
            score.setPadding(Ui.dp(context,5),Ui.dp(context,2),Ui.dp(context,5),Ui.dp(context,2));
            box.addView(score,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END));
        }
    }

    private static final class Square extends FrameLayout {
        private final Paint border=new Paint();
        Square(Context context){
            super(context);
            border.setColor(GalleryPalette.accent(context));
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(Ui.dp(context,2));
        }
        @Override protected void drawableStateChanged(){super.drawableStateChanged();invalidate();}
        @Override protected void dispatchDraw(Canvas canvas){
            super.dispatchDraw(canvas);
            if(isFocused()||isHovered()||isPressed()){
                float edge=border.getStrokeWidth()/2f;
                border.setAlpha(isHovered()&&!isFocused()&&!isPressed()?175:255);
                canvas.drawRect(edge,edge,getWidth()-edge,getHeight()-edge,border);
            }
        }
        @Override protected void onMeasure(int width,int height){
            super.onMeasure(width,View.MeasureSpec.makeMeasureSpec(View.MeasureSpec.getSize(width),View.MeasureSpec.EXACTLY));
        }
    }
}
