package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.ref.WeakReference;

/** An independent help target. Only the current anchor owns a transient window. */
public final class ContextHelp extends ImageButton {
    private static WeakReference<ContextHelp> active=new WeakReference<>(null);
    private PopupWindow bubble;
    private final String message;
    private final Runnable hover=()->{
        if(isHovered()&&bubble==null)showBubble(false);
    };

    public static ContextHelp tip(Context c,String name,String message){
        return new ContextHelp(c,name,message,null);
    }

    public static ContextHelp guide(Activity a,String name,String message,AppGuideActivity.Topic topic){
        return new ContextHelp(a,name,null,()->explain(a,name,message,topic));
    }

    static void explain(Activity a,String name,String message,AppGuideActivity.Topic topic){
        if(a.isFinishing()||a.isDestroyed())return;
        var dialog=new GalleryDialogBuilder(a).setTitle(name).setMessage(message);
        if(topic!=null)dialog.setNeutralButton("查看 APP 指南",(d,i)->a.startActivity(
                new Intent(a,AppGuideActivity.class).putExtra("guideTopic",topic.name())));
        dialog.setPositiveButton("知道了",null).show();
    }

    // Wrap content keeps the mark beside the text. Only the label yields space at large fonts.
    static LinearLayout beside(TextView label,ContextHelp help){
        var row=new LinearLayout(label.getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBaselineAligned(false);
        row.addView(label,Ui.lp(-2,-2,1));
        row.addView(help);
        row.setLayoutParams(Ui.lp(-2,-2));
        return row;
    }

    private ContextHelp(Context c,String name,String message,Runnable details){
        super(c,null,0);
        this.message=message;
        int accent=GalleryPalette.action(c);
        int muted=GalleryPalette.readable(c.getColor(R.color.muted),GalleryTone.of(c).card,Ui.isLight(c));
        setImageDrawable(new ToolbarIcons.Icon("help",muted));
        setImageTintList(new android.content.res.ColorStateList(new int[][]{
                {android.R.attr.state_hovered},{android.R.attr.state_focused},
                {android.R.attr.state_pressed},{android.R.attr.state_selected},{}},
                new int[]{accent,accent,accent,accent,muted}));
        setContentDescription(name+"使用说明");
        setBackground(ActionStyle.feedback(Ui.roundRect(Color.TRANSPARENT,dp(6)),Color.TRANSPARENT,accent,dp(6)));
        setScaleType(ScaleType.FIT_CENTER);
        // Keep the small mark close to its label without shrinking the hit target.
        int target=dp(32),mark=dp(10),start=dp(5),top=(target-mark)/2;
        setPaddingRelative(start,top,target-mark-start,target-mark-top);
        setLayoutParams(Ui.lp(target,target));
        setFocusable(true);
        setPointerIcon(PointerIcon.getSystemIcon(c,PointerIcon.TYPE_HAND));
        if(details!=null)setTooltipText(name+"使用说明");
        setOnClickListener(v->{
            removeCallbacks(hover);
            if(!isAttachedToWindow()||!isShown())return;
            if(bubble!=null){bubble.dismiss();return;}
            if(details==null)showBubble(true);
            else{dismissActive();details.run();}
        });
    }

    private int dp(int n){return Ui.dp(getContext(),n);}

    @Override public boolean onHoverEvent(MotionEvent event){
        if(message!=null&&event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)){
            if(event.getActionMasked()==MotionEvent.ACTION_HOVER_ENTER)postDelayed(hover,350);
            if(event.getActionMasked()==MotionEvent.ACTION_HOVER_EXIT)removeCallbacks(hover);
        }
        return super.onHoverEvent(event);
    }

    private static void dismissActive(){
        var previous=active.get();
        if(previous!=null&&previous.bubble!=null)previous.bubble.dismiss();
    }

    private void showBubble(boolean focus){
        if(!isAttachedToWindow()||!isShown())return;
        dismissActive();
        Rect frame=new Rect();
        getWindowVisibleDisplayFrame(frame);
        int[] at=new int[2];
        getLocationOnScreen(at);
        int gap=dp(4),edge=dp(8);
        int limit=Math.min(dp(300),frame.width()-2*edge);
        int above=at[1]-frame.top-gap-edge,below=frame.bottom-at[1]-getHeight()-gap-edge;
        if(limit<=0||Math.max(above,below)<=0)return;
        Context c=getContext();
        var tone=GalleryTone.of(c);
        var text=new TextView(c);
        text.setText(message);
        text.setTextSize(13);
        text.setTextColor(GalleryPalette.opaqueBlend(tone.card,GalleryPalette.foreground(tone.card),.92f));
        text.setLineSpacing(dp(2),1);
        text.setPadding(dp(12),dp(12),dp(12),dp(12));
        text.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        var content=new ScrollView(c);
        content.addView(text);
        content.measure(MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(Math.max(above,below),MeasureSpec.AT_MOST));
        int w=content.getMeasuredWidth(),h=content.getMeasuredHeight();
        int left=Math.max(frame.left+edge,Math.min(at[0]+(getWidth()-w)/2,frame.right-edge-w));
        int top=below>=h?at[1]+getHeight()+gap:at[1]-gap-h;
        PopupWindow window=new PopupWindow(content,w,h,focus);
        var card=Ui.roundRect(tone.card,dp(7));
        card.setStroke(Math.max(1,dp(1)),tone.edge);
        window.setBackgroundDrawable(card);
        window.setElevation(dp(5));
        window.setAnimationStyle(0);
        window.setOutsideTouchable(true);
        window.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        window.setIsLaidOutInScreen(true);
        window.setOnDismissListener(()->{
            if(active.get()==this)active.clear();
            bubble=null;
            setSelected(false);
        });
        // Screen coordinates also work for a dialog or a sort popup. Never request parent scrolling.
        View parent=this;
        // A panel cannot attach another sub-window to its own window token.
        if(getWindowToken()!=getApplicationWindowToken()&&c instanceof Activity activity)
            parent=activity.getWindow().getDecorView();
        window.showAtLocation(parent,Gravity.TOP|Gravity.LEFT,left,top);
        bubble=window;
        active=new WeakReference<>(this);
        setSelected(true);
        content.setAccessibilityPaneTitle(getContentDescription());
    }

    @Override protected void onDetachedFromWindow(){
        removeCallbacks(hover);
        if(bubble!=null)bubble.dismiss();
        super.onDetachedFromWindow();
    }
}
