package com.animeshelf.app;
import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/** Shared collection presentation. */
public final class CoverCards {
    static final class Holder{int mode;long itemId;String itemKey;ImageView image,badge;TextView name,detail,extra;}
    // Keep the final column width: singleLine's horizontal scrolling can retain
    // the first GridView probe's scroll offset and move its caption out of view.
    static TextView text(Context c,int size,int color){TextView t=new TextView(c);t.setTextColor(color);t.setTextSize(size);t.setMaxLines(1);t.setHorizontallyScrolling(false);t.setEllipsize(TextUtils.TruncateAt.END);return t;}

    private static int parentColumns(ViewGroup parent,int fallback){
        if(parent instanceof GridView)return Math.max(1,((GridView)parent).getNumColumns());
        if(parent instanceof RecyclerView){
            RecyclerView.LayoutManager lm=((RecyclerView)parent).getLayoutManager();
            if(lm instanceof GridLayoutManager)return Math.max(1,((GridLayoutManager)lm).getSpanCount());
        }
        return fallback;
    }

    public static View bind(Context c,View recycled,ViewGroup parent,int mode,String name,String detail,String uri){
        return bind(c,recycled,parent,mode,name,detail,uri,parentColumns(parent,2));
    }

    private static View bind(Context c,View recycled,ViewGroup parent,int mode,String name,String detail,String uri,int columns){
        Holder h=recycled!=null&&recycled.getTag() instanceof Holder?(Holder)recycled.getTag():null;View root=recycled;
        if(h==null||h.mode!=mode){h=new Holder();h.mode=mode;h.image=new ImageView(c);h.image.setScaleType(ImageView.ScaleType.CENTER_CROP);LinearLayout caption=new LinearLayout(c);caption.setOrientation(LinearLayout.VERTICAL);caption.setPadding(Ui.dp(c,10),Ui.dp(c,8),Ui.dp(c,10),Ui.dp(c,8));
            h.name=new Caption(c);h.name.setTextColor(mode==1?c.getColor(R.color.text):Color.WHITE);h.detail=text(c,12,mode==1?c.getColor(R.color.muted):0xffdddddd);caption.addView(h.name);caption.addView(h.detail);
            if(mode==1){h.extra=text(c,12,c.getColor(R.color.muted));caption.addView(h.extra);LinearLayout row=new LinearLayout(c);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(Ui.dp(c,12),Ui.dp(c,6),Ui.dp(c,12),Ui.dp(c,6));row.addView(h.image,new LinearLayout.LayoutParams(Ui.dp(c,64),Ui.dp(c,64)));row.addView(caption,new LinearLayout.LayoutParams(0,-2,1));root=row;}
            else{FrameLayout card=new FrameLayout(c);card.addView(h.image,new FrameLayout.LayoutParams(-1,-1));caption.setBackgroundColor(0xa6000000);card.addView(caption,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));root=card;}root.setTag(h);
        }
        int safeCols=Math.max(1,columns);
        int width=(parent!=null&&parent.getWidth()>0)?parent.getWidth():c.getResources().getDisplayMetrics().widthPixels;
        int height=Math.max(Ui.dp(c,64),mode==1?Ui.dp(c,80):mode==2?Ui.dp(c,280):(width-Ui.dp(c,2*(safeCols+1)))/safeCols);
        if(parent instanceof RecyclerView){
            ViewGroup.LayoutParams lp=root.getLayoutParams();
            if(lp instanceof RecyclerView.LayoutParams){
                if(lp.height!=height||lp.width!=ViewGroup.LayoutParams.MATCH_PARENT){
                    lp.width=ViewGroup.LayoutParams.MATCH_PARENT;
                    lp.height=height;
                    root.setLayoutParams(lp);
                }
            }else{
                root.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,height));
            }
        }else{
            root.setLayoutParams(new AbsListView.LayoutParams(-1,height));
        }
        ((View)h.name.getParent()).setPadding(Ui.dp(c,10),Ui.dp(c,8),Ui.dp(c,10),Ui.dp(c,8));root.setForeground(null);root.setActivated(false);h.name.setCompoundDrawables(null,null,null,null);if(h.badge!=null)h.badge.setVisibility(View.GONE);if(h.extra!=null)h.extra.setVisibility(View.GONE);h.name.setTextSize(16);h.name.setGravity(Gravity.START);h.detail.setTextSize(12);h.detail.setVisibility(View.VISIBLE);((Caption)h.name).bind(name,"");h.detail.setText(detail);h.detail.setVisibility(detail.isEmpty()?View.GONE:View.VISIBLE);root.setContentDescription(name+"，"+detail);h.image.setBackgroundColor(uri==null?c.getColor(R.color.media_placeholder):c.getColor(R.color.surface2));showCover(c,root,uri);return root;
    }
    static void showCover(Context context,View card,String uri){
        ImageView image=((Holder)card.getTag()).image;
        if(uri==null){
            ThumbnailLoader.get(context).cancel(image);
            image.setImageDrawable(null);
            return;
        }
        int height=card.getHeight();
        ViewGroup.LayoutParams lp=card.getLayoutParams();
        if(height<=0&&lp!=null&&lp.height>0){
            height=lp.height;
        }
        if(height<=0&&card.getParent() instanceof View){
            View p=(View)card.getParent();
            height=p.getHeight();
            if(height<=0&&p.getLayoutParams()!=null&&p.getLayoutParams().height>0){
                height=p.getLayoutParams().height;
            }
        }
        int size=Math.min(720,Math.max(160,height));
        ThumbnailLoader.get(context).loadUri(uri,false,image,size);
    }
    static void updateCover(Context c,View card,String uri){
        Holder h=card!=null&&card.getTag() instanceof Holder?(Holder)card.getTag():null;
        if(h==null)return;
        h.image.setBackgroundColor(uri==null?c.getColor(R.color.media_placeholder):c.getColor(R.color.surface2));
        showCover(c,card,uri);
    }
    static void updateAlbumStats(Context c,View card,int mode,Models.Album album){
        Holder h=card!=null&&card.getTag() instanceof Holder?(Holder)card.getTag():null;
        if(h==null)return;
        String name=(album.depth>0?"↳ ":"")+album.name;
        String detail=(album.smart?"智能相册":"")+(album.childCount>0?(album.smart?" · ":"")+album.childCount+" 个子相册":"");
        ((Caption)h.name).bind(name," "+album.count);
        String listDetail=mode==CategoryView.LIST?detail:"";
        h.detail.setText(listDetail);
        h.detail.setVisibility(listDetail.isEmpty()?View.GONE:View.VISIBLE);
        card.setContentDescription(name+"，"+album.count+(detail.isEmpty()?"":"，"+detail));
    }
    static void updateTagCount(Context c,View card,int mode,Models.Tag tag){
        Holder h=card!=null&&card.getTag() instanceof Holder?(Holder)card.getTag():null;
        if(h==null)return;
        ((Caption)h.name).bind(tag.name," "+tag.count);
        if(mode==CategoryView.LIST){
            String groups=tag.groupNames==null||tag.groupNames.isEmpty()?"未分组":tag.groupNames;
            card.setContentDescription(tag.name+"，"+tag.count+"，"+groups);
        }else{
            card.setContentDescription(tag.name+"，"+tag.count);
        }
    }
    static void updateFolderCount(View card,int mode,Models.FolderNode folder,boolean nested){
        Holder h=card!=null&&card.getTag() instanceof Holder?(Holder)card.getTag():null;
        if(h==null)return;
        int count=nested?folder.totalCount:folder.directCount;
        ((Caption)h.name).bind(folder.name," "+count);
        String detail=mode==CategoryView.LIST?folder.path:"";
        card.setContentDescription(folder.name+"，"+count+(detail.isEmpty()?"":"，"+detail));
    }
    static View collection(Context c,View recycled,ViewGroup parent,int mode,String name,String detail,String uri){
        int cols=parentColumns(parent,3);
        View card=bind(c,recycled,parent,mode,name,detail,uri,cols);
        gridCaption(c,card,mode,cols);
        return card;
    }
    static View collection(Context c,View recycled,ViewGroup parent,int mode,String name,int count,String detail,String uri){
        return collection(c,recycled,parent,mode,name,count,detail,uri,parentColumns(parent,3));
    }
    static View collection(Context c,View recycled,ViewGroup parent,int mode,String name,int count,String detail,String uri,int columns){
        View card=bind(c,recycled,parent,mode,name,detail,uri,columns);
        gridCaption(c,card,mode,columns);
        Holder h=(Holder)card.getTag();
        if(mode!=CategoryView.LIST)h.name.setGravity(Gravity.CENTER);
        ((Caption)h.name).bind(name," "+count);
        card.setContentDescription(name+"，"+count+(detail.isEmpty()?"":"，"+detail));
        return card;
    }
    private static void gridCaption(Context c,View card,int mode,int columns){
        if(mode!=CategoryView.GRID)return;
        Holder h=(Holder)card.getTag();
        int compact=Math.min(4,Math.max(2,columns))-2;
        h.name.setTextSize(16-2*compact);
        h.detail.setTextSize(13-compact);
        int padding=Ui.dp(c,6-compact);
        ((View)h.name.getParent()).setPadding(padding,padding,padding,padding);
    }
    static View album(Context c,View recycled,ViewGroup parent,int mode,Models.Album album){
        return album(c,recycled,parent,mode,album,parentColumns(parent,3));
    }
    static View album(Context c,View recycled,ViewGroup parent,int mode,Models.Album album,int columns){
        String name=(album.depth>0?"↳ ":"")+album.name;
        String detail=(album.smart?"智能相册":"")+(album.childCount>0?(album.smart?" · ":"")+album.childCount+" 个子相册":"");
        View root=collection(c,recycled,parent,mode,name,album.count,mode==CategoryView.LIST?detail:"",album.coverUri,columns);Holder h=(Holder)root.getTag();
        if(mode!=CategoryView.LIST&&!detail.isEmpty())root.setContentDescription(root.getContentDescription()+"，"+detail);
        if(root instanceof FrameLayout){if(h.badge==null){h.badge=new ImageView(c);h.badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);h.badge.setImageDrawable(new ToolbarIcons.Icon("smart",0xffffd54f));FrameLayout.LayoutParams badge=new FrameLayout.LayoutParams(Ui.dp(c,22),Ui.dp(c,22),Gravity.TOP|Gravity.START);badge.topMargin=Ui.dp(c,3);badge.leftMargin=Ui.dp(c,3);((FrameLayout)root).addView(h.badge,badge);}h.badge.setVisibility(album.smart?View.VISIBLE:View.GONE);}
        else if(album.smart){ToolbarIcons.Icon icon=new ToolbarIcons.Icon("smart",c.getColor(R.color.smart_badge_list));icon.setBounds(0,0,Ui.dp(c,20),Ui.dp(c,20));h.name.setCompoundDrawablePadding(Ui.dp(c,5));h.name.setCompoundDrawables(icon,null,null,null);}
        return root;
    }

    private static final class Caption extends TextView {
        private String name="",suffix="";
        Caption(Context c){
            super(c);
            setMaxLines(1);
            setHorizontallyScrolling(false);
            setEllipsize(TextUtils.TruncateAt.END);
            setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        }
        void bind(String name,String suffix){
            this.name=name.replace('\n',' ').replace('\r',' ');
            this.suffix=suffix;
            setText(this.name+suffix);
        }
        @Override protected void onMeasure(int width,int height){
            String text=name+suffix;
            if(!suffix.isEmpty()&&View.MeasureSpec.getMode(width)!=View.MeasureSpec.UNSPECIFIED){
                int available=View.MeasureSpec.getSize(width)-getCompoundPaddingLeft()-getCompoundPaddingRight();
                float nameWidth=available-getPaint().measureText(suffix);
                text=caption(nameWidth);
            }
            if(!TextUtils.equals(getText(),text))setText(text);
            super.onMeasure(width,height);
        }
        private String caption(float nameWidth){
            if(nameWidth<getPaint().measureText("…"))return suffix.trim();
            int[] end={name.length()};
            TextUtils.ellipsize(name,getPaint(),nameWidth,TextUtils.TruncateAt.END,false,
                    (start,stop)->{if(stop>start)end[0]=start;});
            return end[0]==name.length()?name+suffix:name.substring(0,end[0])+"…"+suffix;
        }
    }
}
