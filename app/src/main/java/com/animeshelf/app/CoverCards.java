package com.animeshelf.app;
import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

/** Shared collection presentation. */
public final class CoverCards {
    static final class Holder{int mode;ImageView image;TextView name,detail;}
    static TextView text(Context c,int size,int color){TextView t=new TextView(c);t.setTextColor(color);t.setTextSize(size);t.setSingleLine(true);t.setEllipsize(TextUtils.TruncateAt.END);return t;}
    public static View bind(Context c,View recycled,ViewGroup parent,int mode,String name,String detail,String uri){
        Holder h=recycled!=null&&recycled.getTag() instanceof Holder?(Holder)recycled.getTag():null;View root=recycled;
        if(h==null||h.mode!=mode){h=new Holder();h.mode=mode;h.image=new ImageView(c);h.image.setScaleType(ImageView.ScaleType.CENTER_CROP);LinearLayout caption=new LinearLayout(c);caption.setOrientation(LinearLayout.VERTICAL);caption.setPadding(Ui.dp(c,10),Ui.dp(c,8),Ui.dp(c,10),Ui.dp(c,8));
            h.name=text(c,16,mode==1?c.getColor(R.color.text):Color.WHITE);h.detail=text(c,12,mode==1?c.getColor(R.color.muted):0xffdddddd);caption.addView(h.name);caption.addView(h.detail);
            if(mode==1){LinearLayout row=new LinearLayout(c);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(Ui.dp(c,12),Ui.dp(c,6),Ui.dp(c,12),Ui.dp(c,6));row.addView(h.image,new LinearLayout.LayoutParams(Ui.dp(c,64),Ui.dp(c,64)));row.addView(caption,new LinearLayout.LayoutParams(0,-2,1));root=row;}
            else{FrameLayout card=new FrameLayout(c);card.addView(h.image,new FrameLayout.LayoutParams(-1,-1));caption.setBackgroundColor(0xa6000000);card.addView(caption,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));root=card;}root.setTag(h);
        }
        int columns=parent instanceof GridView?Math.max(1,((GridView)parent).getNumColumns()):2;int width=parent.getWidth()>0?parent.getWidth():c.getResources().getDisplayMetrics().widthPixels;
        int height=mode==1?Ui.dp(c,80):mode==2?Ui.dp(c,280):(width-Ui.dp(c,2*(columns+1)))/columns;root.setLayoutParams(new AbsListView.LayoutParams(-1,Math.max(Ui.dp(c,64),height)));
        h.name.setText(name);h.detail.setText(detail);root.setContentDescription(name+"，"+detail);h.image.setBackgroundColor(c.getColor(R.color.surface2));if(uri!=null)ThumbnailLoader.get(c).loadUri(uri,false,h.image,Math.min(720,Math.max(160,height)));else{h.image.setTag(null);h.image.setImageDrawable(null);}return root;
    }
}
