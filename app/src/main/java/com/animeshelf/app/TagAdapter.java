package com.animeshelf.app;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class TagAdapter extends BaseAdapter {
    final Context context;final ThumbnailLoader loader;final List<Models.Tag> items=new ArrayList<>();int mode,columns=2;
    final Set<Long> selected=new LinkedHashSet<>();boolean selecting;
    public TagAdapter(Context c){context=c;loader=ThumbnailLoader.get(c);}
    public void presentation(int value,int count){mode=value;columns=count;}
    public void setItems(List<Models.Tag> rows){items.clear();items.addAll(rows);notifyDataSetChanged();}
    public int getCount(){return items.size();}public Models.Tag getItem(int position){return items.get(position);}public long getItemId(int position){return getItem(position).id;}
    static final class Holder {int mode;long id;ImageView cover;TextView name,meta,groups,check;View root,shade;}
    void selection(Holder h){boolean chosen=selected.contains(h.id);h.shade.setVisibility(chosen?View.VISIBLE:View.GONE);h.check.setVisibility(selecting&&h.id>0?View.VISIBLE:View.GONE);h.check.setText(chosen?"✓":"○");h.root.setActivated(chosen);}
    void refreshSelection(GridView grid){for(int i=0;i<grid.getChildCount();i++){Object tag=grid.getChildAt(i).getTag();if(tag instanceof Holder)selection((Holder)tag);}}
    TextView label(int size,int color){TextView t=new TextView(context);t.setTextSize(size);t.setTextColor(color);t.setMaxLines(1);t.setEllipsize(TextUtils.TruncateAt.END);return t;}
    Holder create(){
        Holder h=new Holder();h.mode=mode;h.cover=new ImageView(context);h.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if(mode==0||mode==3){
            FrameLayout card=new FrameLayout(context);h.root=card;card.addView(h.cover,new FrameLayout.LayoutParams(-1,-1));
            LinearLayout caption=new LinearLayout(context);caption.setOrientation(LinearLayout.VERTICAL);caption.setPadding(Ui.dp(context,10),Ui.dp(context,8),Ui.dp(context,8),Ui.dp(context,8));caption.setBackgroundColor(0xB0000000);
            h.name=label(mode==0?16:19,Color.WHITE);h.meta=label(12,0xFFE0E0E0);h.groups=label(11,0xFFCCCCCC);caption.addView(h.name);caption.addView(h.meta);h.groups.setVisibility(View.GONE);caption.addView(h.groups);
            FrameLayout.LayoutParams bottom=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);card.addView(caption,bottom);
        }else{
            LinearLayout row=new LinearLayout(context);h.root=row;row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(Ui.dp(context,12),Ui.dp(context,8),Ui.dp(context,12),Ui.dp(context,8));row.setBackgroundColor(context.getColor(R.color.surface));
            int size=Ui.dp(context,mode==2?88:56);row.addView(h.cover,new LinearLayout.LayoutParams(size,size));LinearLayout labels=new LinearLayout(context);labels.setOrientation(LinearLayout.VERTICAL);labels.setPadding(Ui.dp(context,14),0,0,0);
            h.name=label(16,context.getColor(R.color.text));h.meta=label(13,context.getColor(R.color.muted));h.groups=label(12,context.getColor(R.color.muted));labels.addView(h.name);labels.addView(h.meta);labels.addView(h.groups);row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        }
        FrameLayout frame=new FrameLayout(context);frame.addView(h.root,new FrameLayout.LayoutParams(-1,-1));h.root=frame;
        h.shade=new View(context);h.shade.setBackgroundColor(0x5548A9F8);frame.addView(h.shade,new FrameLayout.LayoutParams(-1,-1));
        h.check=label(22,Color.WHITE);h.check.setGravity(Gravity.CENTER);h.check.setBackgroundColor(0xCC1769AA);FrameLayout.LayoutParams badge=new FrameLayout.LayoutParams(Ui.dp(context,34),Ui.dp(context,34),Gravity.TOP|Gravity.END);badge.setMargins(0,Ui.dp(context,6),Ui.dp(context,6),0);frame.addView(h.check,badge);
        h.root.setTag(h);return h;
    }
    @Override public View getView(int position,View recycled,ViewGroup parent){
        Holder h=recycled!=null&&recycled.getTag() instanceof Holder?(Holder)recycled.getTag():null;if(h==null||h.mode!=mode)h=create();Models.Tag t=getItem(position);
        int width=parent.getWidth()>0?parent.getWidth():context.getResources().getDisplayMetrics().widthPixels;
        int height=mode==0?(width-Ui.dp(context,4+2*(columns-1)))/Math.max(1,columns):Ui.dp(context,mode==3?280:mode==2?104:76);
        h.root.setLayoutParams(new AbsListView.LayoutParams(-1,Math.max(Ui.dp(context,64),height)));h.name.setText(t.name);h.meta.setText(t.count+" 张");h.groups.setText(t.groupNames==null?"未分组":t.groupNames);h.groups.setVisibility(mode==2?View.VISIBLE:View.GONE);
        h.id=t.id;selection(h);h.root.setContentDescription(t.name+"，"+t.count+" 张");int seed=t.name.hashCode();int[] colors={0xFF344B64,0xFF47446B,0xFF38595B,0xFF5F4D47};int color=colors[(seed&0x7fffffff)%colors.length];h.cover.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{color,0xFF20242B}));
        h.cover.setImageDrawable(null);if(t.coverUri==null)h.cover.setTag("empty-"+t.id);else loader.loadUri(t.coverUri,false,h.cover,Math.min(720,Math.max(height,160)));return h.root;
    }
}
