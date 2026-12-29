package com.animeshelf.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.InsetDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.List;

final class BookmarkPanel {

    private final Activity activity;
    private final Dialog drawer;
    private static final int SLIDE_DURATION_MS=170;
    private final LinearLayout body;
    private final SlidingBody slidingBody;
    private ValueAnimator slide;
    private final View header;
    private final ImageView arrow;
    private final TextView count;
    private static boolean expandedInProcess;
    private boolean expanded=expandedInProcess;
    private int generation;
    private FileTaskMedia.Stamp displayed;
    private boolean suspended;

    BookmarkPanel(Activity a,Dialog drawer,LinearLayout root,LinearLayout header,TextView count){
        activity=a;
        this.drawer=drawer;
        this.header=header;
        this.count=count;
        body=TagUi.column(a);
        slidingBody=new SlidingBody(a,expanded);
        slidingBody.addView(body,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        arrow=new ImageView(a);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams arrowSize=new LinearLayout.LayoutParams(Ui.dp(a,18),Ui.dp(a,18));
        arrowSize.setMarginStart(Ui.dp(a,8));
        header.addView(arrow,arrowSize);
        root.addView(header);
        root.addView(slidingBody,new LinearLayout.LayoutParams(-1,-2));
        header.setOnClickListener(v->{
            expanded=!expanded;
            expandedInProcess=expanded;
            updateHeader();
            if(!expanded||body.getChildCount()>0)slideBody(expanded);
            reload();
        });
        updateHeader();
    }

    void suspend(){
        suspended=true;
        generation++;
        displayed=null;
        body.removeAllViews();
    }

    void resume(){
        if(!suspended)return;
        suspended=false;
        if(drawer.isShowing())reload();
    }

    void reload(){
        if(suspended)return;
        int token=++generation;
        boolean show=expanded;
        if(displayed!=null&&!displayed.current(activity)){
            body.removeAllViews();
            displayed=null;
        }
        TaskUi.worker.execute(()->{
            AppDatabase db=AppDatabase.get(activity);
            try{
                var stamp=FileTaskMedia.stamp(activity);
                List<Bookmarks.Card> cards=show?Bookmarks.cards(db):null;
                int total=show?cards.size():Bookmarks.rows(db.getReadableDatabase()).size();
                if(show)cards.add(0,PictureBookmarks.card(db));
                activity.runOnUiThread(()->{
                    if(token!=generation||!drawer.isShowing()||activity.isFinishing()||activity.isDestroyed())return;
                    if(!stamp.current(activity)){reload();return;}
                    // The badge counts user-created collections. The fixed card shows its own photo count.
                    count.setText(total==0?"":activity.getString(R.string.bookmark_collection_count,total));
                    updateHeader();
                    if(show){
                        displayed=stamp;
                        render(cards);
                        if(slidingBody.getVisibility()==View.GONE)slideBody(true);
                    }
                });
            }catch(Exception error){activity.runOnUiThread(()->{
                if(token==generation&&drawer.isShowing())Ui.toast(activity,SidecarManager.message(error));
            });}
        });
    }

    private void updateHeader(){
        arrow.setImageDrawable(new ToolbarIcons.Icon("down",activity.getColor(R.color.drawer_icon)));
        arrow.setRotation(expanded?180:0);
        header.setContentDescription("书签"+(count.length()==0?"":"，"+count.getText())+(expanded?"，已展开":"，已折叠"));
    }

    private void slideBody(boolean show){
        if(slide!=null){
            slide.removeAllListeners();
            slide.cancel();
            slide=null;
        }
        if(!show&&slidingBody.getVisibility()==View.GONE)return;
        slidingBody.setVisibility(View.VISIBLE);
        slidingBody.setImportantForAccessibility(show?View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                :View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        slide=ValueAnimator.ofFloat(slidingBody.fraction,show?1f:0f);
        slide.setDuration(SLIDE_DURATION_MS);
        slide.addUpdateListener(animation->slidingBody.reveal((float)animation.getAnimatedValue()));
        slide.addListener(new AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(Animator animation){
                slide=null;
                if(!show)slidingBody.setVisibility(View.GONE);
            }
        });
        slide.start();
    }

    private static final class SlidingBody extends FrameLayout {
        private float fraction;

        SlidingBody(Activity activity,boolean expanded){
            super(activity);
            fraction=expanded?1f:0f;
            setVisibility(expanded?View.VISIBLE:View.GONE);
        }

        void reveal(float fraction){
            this.fraction=fraction;
            requestLayout();
            invalidate();
        }

        @Override protected void onMeasure(int width,int height){
            // Measure the cards at their full height before revealing them from the top.
            super.onMeasure(width,MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
            setMeasuredDimension(getMeasuredWidth(),Math.round(getMeasuredHeight()*fraction));
        }

        @Override protected void dispatchDraw(Canvas canvas){
            int saved=canvas.save();
            canvas.clipRect(0,0,getWidth(),getHeight());
            super.dispatchDraw(canvas);
            canvas.restoreToCount(saved);
        }
    }

    private void render(List<Bookmarks.Card> cards){
        body.removeAllViews();
        boolean empty=cards.size()==1&&PictureBookmarks.page(cards.get(0).row().query())&&cards.get(0).count()==0;
        int size=Ui.dp(activity,88),gap=Ui.dp(activity,4);
        for(int i=0;i<cards.size();i+=3){
            LinearLayout row=new LinearLayout(activity);
            row.setPadding(0,gap,0,0);
            row.setGravity(Gravity.CENTER_VERTICAL);
            body.addView(row);
            for(int col=0;col<3;col++){
                if(empty&&col==1){
                    // Use the two free cells for instructions. Allow the row to grow with font scale.
                    TextView note=Ui.muted(activity,activity.getString(R.string.bookmark_empty_help));
                    int muted=activity.getColor(R.color.drawer_muted);
                    note.setTextColor(activity instanceof MainActivity a&&a.drawerArt!=null
                            ?a.drawerArt.drawerInk(muted):muted);
                    note.setLineSpacing(Ui.dp(activity,2),1);
                    note.setPadding(gap,gap,gap,gap);
                    var helpSize=new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,2);
                    helpSize.setMargins(gap,0,gap,0);
                    row.addView(note,helpSize);
                    break;
                }
                Bookmarks.Card card=i+col<cards.size()?cards.get(i+col):null;
                View tile=card==null?new Space(activity):tile(activity,row,card);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,size,1);
                if(col>0)lp.setMarginStart(gap);
                row.addView(tile,lp);
                if(card==null)continue;
                tile.setFocusable(true);
                tile.setOnClickListener(v->{
                    if(displayed==null||!displayed.current(activity)){reload();return;}
                    if(expanded&&Bookmarks.open(activity,card.row()))drawer.dismiss();
                });
                if(PictureBookmarks.page(card.row().query()))continue;
                tile.setOnLongClickListener(v->{if(expanded)menu(card.row());return true;});
            }
        }
    }

    static View tile(Activity a,ViewGroup parent,Bookmarks.Card card){
        FrameLayout tile=(FrameLayout)CoverCards.collection(a,null,parent,CategoryView.GRID,
                Bookmarks.displayName(card.row()),card.count(),"",card.cover(),3);
        ((CoverCards.Holder)tile.getTag()).name.setTextSize(NavigationMenu.TILE_LABEL_SP);
        ImageView icon=new ImageView(a);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        icon.setBackgroundColor(0x66000000);
        icon.setImageDrawable(new InsetDrawable(new ToolbarIcons.Icon(Bookmarks.icon(card.row().query()),Color.WHITE),Ui.dp(a,3)));
        int size=Ui.dp(a,23);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(size,size,Gravity.TOP|Gravity.START);
        lp.setMarginStart(Ui.dp(a,3));
        lp.topMargin=Ui.dp(a,3);
        tile.addView(icon,lp);
        return tile;
    }

    private void menu(Bookmarks.Row row){
        String[] choices={"删除该书签","重命名该书签","自定义排序"};
        DisplayOptions.plain(new GalleryDialogBuilder(activity).setTitle("书签").setItems(choices,(d,n)->{
            AppDatabase db=AppDatabase.get(activity);
            if(n==0)TaskUi.load(activity,"删除书签",()->{Bookmarks.remove(db,row);return true;},ok->reload());
            else if(n==1)TagUi.input(activity,"重命名该书签","书签名称",row.name(),name->{
                Bookmarks.rename(db,row,name);
                reload();
            });
            else activity.startActivity(new Intent(activity,BookmarkOrderActivity.class));
        }).show());
    }
}
