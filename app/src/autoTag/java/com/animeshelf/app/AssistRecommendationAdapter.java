package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** The text and actions of each recommendation are published together. */
final class AssistRecommendationAdapter extends RecyclerView.Adapter<AssistRecommendationAdapter.Holder> {
    private static final int INTRO=0, GROUP=1, PLAIN=2, ANNOTATED=3, SUBHEADING=4;
    private static final int INLINE_DIFF_LIMIT=256;

    record Line(String key,String text,boolean group,int tintEnd,String reference,String score,
                Runnable click,Runnable longClick,float proportion) {
        Line(String key,String text,boolean group,int tintEnd,String reference,String score,
                Runnable click,Runnable longClick){
            this(key,text,group,tintEnd,reference,score,click,longClick,-1f);
        }

        boolean browsable(){
            return key.startsWith("r:") || key.startsWith("p:rejected:")
                    || key.startsWith("p:localIgnored:") || key.startsWith("p:globalIgnored:");
        }

        int type() {
            if(group)return GROUP;
            if(key.startsWith("sub:"))return SUBHEADING;
            return reference!=null||score!=null ? ANNOTATED : PLAIN;
        }

        boolean sameContent(Line other) {
            return group==other.group&&tintEnd==other.tintEnd&&text.equals(other.text)&&proportion==other.proportion
                    &&Objects.equals(reference,other.reference)&&Objects.equals(score,other.score)
                    &&(click==null)==(other.click==null)&&(longClick==null)==(other.longClick==null);
        }
    }

    private final Activity activity;
    private final View introduction;
    private List<Line> lines=Collections.emptyList();
    private volatile int generation;

    AssistRecommendationAdapter(Activity activity,View introduction) {
        this.activity=activity;
        this.introduction=introduction;
        introduction.setLayoutParams(new RecyclerView.LayoutParams(-1,-2));
    }

    static TextView createGroupView(Context context) {
        TextView view=Ui.title(context,"",15);
        view.setMinHeight(Ui.dp(context,44));
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(Ui.dp(context,16),Ui.dp(context,6),Ui.dp(context,16),Ui.dp(context,6));
        view.setBackgroundColor(context.getColor(R.color.surface2));
        view.setAccessibilityHeading(true);
        return view;
    }

    List<Line> lines() { return lines; }

    /** Paint on the existing divider. No new view, touch target, or layout per tag. */
    final class DataLines extends RecyclerView.ItemDecoration {
        private final Paint paint=new Paint();
        private final int inset=Ui.dp(activity,16), stroke=Ui.dp(activity,1);

        DataLines(){
            paint.setColor(GalleryPalette.accent(activity));
            paint.setAlpha(64);
        }

        @Override public void onDraw(Canvas canvas,RecyclerView parent,RecyclerView.State state){
            boolean rtl=parent.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL;
            for(int i=0;i<parent.getChildCount();i++){
                View child=parent.getChildAt(i);
                int position=parent.getChildAdapterPosition(child);
                if(position<=0||position>lines.size())continue;
                float fraction=lines.get(position-1).proportion();
                if(fraction<=0)continue;
                int left=child.getLeft()+inset,right=child.getRight()-inset;
                int length=Math.round((right-left)*fraction);
                if(length<=0)continue;
                int bottom=parent.getLayoutManager().getDecoratedBottom(child)+Math.round(child.getTranslationY());
                canvas.drawRect(rtl?right-length:left,bottom-stroke,rtl?right:left+length,bottom,paint);
            }
        }
    }

    void submit(List<Line> next,Consumer<Runnable> publish) {
        List<Line> before=lines;
        int request=++generation;
        Runnable calculate=()->{
            if(request!=generation)return;
            DiffUtil.DiffResult diff=DiffUtil.calculateDiff(new DiffUtil.Callback(){
                @Override public int getOldListSize(){return before.size()+1;}
                @Override public int getNewListSize(){return next.size()+1;}
                @Override public boolean areItemsTheSame(int oldAt,int newAt){
                    if(oldAt==0||newAt==0)return oldAt==newAt;
                    return before.get(oldAt-1).key().equals(next.get(newAt-1).key());
                }
                @Override public boolean areContentsTheSame(int oldAt,int newAt){
                    return oldAt==0||before.get(oldAt-1).sameContent(next.get(newAt-1));
                }
            },false);
            activity.runOnUiThread(()->{
                if(request!=generation||activity.isFinishing()||activity.isDestroyed())return;
                publish.accept(()->{
                    lines=next;
                    diff.dispatchUpdatesTo(this);
                });
            });
        };
        if(Math.max(before.size(),next.size())<=INLINE_DIFF_LIMIT)calculate.run();
        else TaskUi.presentationWorker.execute(calculate);
    }

    @Override public int getItemCount(){return lines.size()+1;}
    @Override public int getItemViewType(int position){return position==0?INTRO:lines.get(position-1).type();}

    boolean activate(int position,boolean longPress){
        if(position<=0||position>=getItemCount())return false;
        Line line=lines.get(position-1);
        Runnable action=longPress?line.longClick():line.click();
        if(action==null)return false;
        action.run();
        return true;
    }

    @Override public Holder onCreateViewHolder(ViewGroup parent,int type){
        if(type==INTRO)return new Holder(introduction);
        Context context=parent.getContext();
        View content;
        if(type==GROUP)content=createGroupView(context);
        else if(type==ANNOTATED)content=new AnnotatedRow(context);
        else if(type==SUBHEADING){
            TextView heading=Ui.muted(context,"");
            heading.setPadding(Ui.dp(context,16),Ui.dp(context,8),Ui.dp(context,16),Ui.dp(context,4));
            heading.setAccessibilityHeading(true);
            content=heading;
        }else content=plainRow(context,parent);
        content.setLayoutParams(new RecyclerView.LayoutParams(-1,-2));
        Holder holder=new Holder(content);
        content.setOnClickListener(v->activate(holder.getBindingAdapterPosition(),false));
        content.setOnLongClickListener(v->activate(holder.getBindingAdapterPosition(),true));
        return holder;
    }

    private static TextView plainRow(Context context,ViewGroup parent) {
        TextView view=(TextView)LayoutInflater.from(context).inflate(android.R.layout.simple_list_item_1,parent,false);
        view.setTextColor(context.getColor(R.color.text));
        view.setSingleLine(false);
        view.setEllipsize(null);
        return view;
    }

    @Override public void onBindViewHolder(Holder holder,int position){
        if(position==0)return;
        Line row=lines.get(position-1);
        CharSequence label=row.text();
        if(row.tintEnd()>0){
            SpannableString styled=new SpannableString(label);
            styled.setSpan(new ForegroundColorSpan(activity.getColor(R.color.dialog_action)),
                    0,row.tintEnd(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            label=styled;
        }
        holder.itemView.setClickable(row.click()!=null);
        holder.itemView.setLongClickable(row.longClick()!=null);
        if(holder.itemView instanceof AnnotatedRow annotated)annotated.bind(label,row.reference(),row.score());
        else ((TextView)holder.itemView).setText(label);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        Holder(View view){super(view);}
    }

    private static final class AnnotatedRow extends LinearLayout {
        private final TextView title,reference,confidence;
        private final int inset,gap,vertical;

        AnnotatedRow(Context context){
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            setBaselineAligned(false);
            inset=Ui.dp(context,16);
            gap=Ui.dp(context,4);
            vertical=Ui.dp(context,8);
            title=plainRow(context,this);
            title.setPaddingRelative(inset,vertical,gap,vertical);
            addView(title,new LinearLayout.LayoutParams(0,-2,2));
            reference=Ui.muted(context,"");
            reference.setGravity(Gravity.END);
            addView(reference,new LinearLayout.LayoutParams(0,-2,1));
            confidence=Ui.muted(context,"");
            confidence.setTextSize(11);
            confidence.setSingleLine(true);
            confidence.setTextColor(context.getColor(R.color.recommendation_confidence));
            confidence.setPaddingRelative(gap,vertical,inset,vertical);
            addView(confidence,new LinearLayout.LayoutParams(-2,-2));
        }

        void bind(CharSequence label,String translated,String score){
            title.setText(label);
            reference.setText(translated);
            reference.setPaddingRelative(gap,vertical,score==null?inset:gap,vertical);
            reference.setVisibility(translated==null?View.GONE:View.VISIBLE);
            confidence.setText(score);
            confidence.setContentDescription(score==null?null:"平均置信度 "+score);
            confidence.setVisibility(score==null?View.GONE:View.VISIBLE);
        }
    }
}
