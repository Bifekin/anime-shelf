package com.animeshelf.app;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/** Shared collection presentation. */
public final class CoverCards {
    static final class Holder{int mode,targetHeight;long itemId;String itemKey;ImageView image,badge;TextView name,detail,extra;}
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

    static int cardHeight(Context c,ViewGroup parent,int mode,int columns){
        int safeCols=Math.max(1,columns);
        int width=(parent!=null&&parent.getWidth()>0)?parent.getWidth():c.getResources().getDisplayMetrics().widthPixels;
        if(mode==CategoryView.LIST){
            var metrics=c.getResources().getDisplayMetrics();
            int lines=Math.round(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,38,metrics));
            return Math.max(Ui.dp(c,80),lines+Ui.dp(c,28));
        }
        return Math.max(Ui.dp(c,64),mode==CategoryView.LARGE?Ui.dp(c,280):(width-Ui.dp(c,2*(safeCols+1)))/safeCols);
    }

    static int coverSizeBucket(int height){
        if(height<=256)return 256;
        if(height<=384)return 384;
        return 480;
    }

    public static View bind(Context c,View recycled,ViewGroup parent,int mode,String name,String detail,String uri){
        return bind(c,recycled,parent,mode,name,"",detail,uri,parentColumns(parent,2),false);
    }

    private static View bind(Context c,View recycled,ViewGroup parent,int mode,String name,String suffix,String detail,String uri,int columns,boolean collectionStyle){
        Holder h=recycled!=null&&recycled.getTag() instanceof Holder?(Holder)recycled.getTag():null;View root=recycled;
        if(h==null||h.mode!=mode){h=new Holder();h.mode=mode;h.image=new ImageView(c);h.image.setScaleType(ImageView.ScaleType.CENTER_CROP);LinearLayout caption=new LinearLayout(c);caption.setOrientation(LinearLayout.VERTICAL);caption.setPadding(Ui.dp(c,10),Ui.dp(c,8),Ui.dp(c,10),Ui.dp(c,8));
            h.name=new Caption(c);h.name.setTextColor(mode==1?c.getColor(R.color.text):Color.WHITE);h.detail=text(c,12,mode==1?c.getColor(R.color.muted):0xffdddddd);caption.addView(h.name);caption.addView(h.detail);
            if(mode==CategoryView.LIST){
                h.extra=text(c,12,c.getColor(R.color.muted));caption.addView(h.extra);
                LinearLayout row=new LinearLayout(c);row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Ui.dp(c,12),Ui.dp(c,6),Ui.dp(c,12),Ui.dp(c,6));
                row.addView(h.image,new LinearLayout.LayoutParams(Ui.dp(c,64),Ui.dp(c,64)));
                row.addView(caption,new LinearLayout.LayoutParams(0,-2,1));root=row;
                // Only the list caption faces the wallpaper. Never tint a cover or its photo caption.
                int surface=GalleryTone.of(c).card;
                Ui.themeOverlay(row,surface);
                Ui.themeText(h.name,surface);
                Ui.themeText(h.detail,surface);
                Ui.themeText(h.extra,surface);
            }
            else{
                FrameLayout card=new FrameLayout(c);
                card.addView(h.image,new FrameLayout.LayoutParams(-1,-1));
                if(collectionStyle&&!suffix.isEmpty()){
                    var shade=new GradientDrawable();
                    shade.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
                    shade.setColors(new int[]{0x00000000,0x99000000,0xc6000000},new float[]{0,.27f,1});
                    caption.setBackground(shade);
                }else caption.setBackgroundColor(0xa6000000);
                card.addView(caption,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
                root=card;
            }
            root.setTag(h);
        }
        int height=cardHeight(c,parent,mode,columns);
        h.targetHeight=height;
        if(root.getParent() instanceof FrameLayout){
            ViewGroup.LayoutParams lp=root.getLayoutParams();
            if(!(lp instanceof FrameLayout.LayoutParams)
                    ||lp.width!=ViewGroup.LayoutParams.MATCH_PARENT
                    ||lp.height!=ViewGroup.LayoutParams.MATCH_PARENT){
                root.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }else if(parent instanceof RecyclerView){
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
            ViewGroup.LayoutParams lp=root.getLayoutParams();
            if(!(lp instanceof AbsListView.LayoutParams)||lp.height!=height||lp.width!=-1){
                root.setLayoutParams(new AbsListView.LayoutParams(-1,height));
            }
        }
        int padH,padV;
        float nameSize,detailSize;
        if(collectionStyle&&mode==CategoryView.GRID){
            int compact=Math.min(4,Math.max(2,columns))-2;
            nameSize=16-2*compact;
            detailSize=13-compact;
            padH=Ui.dp(c,6-compact);
            padV=padH;
        }else{
            nameSize=16;
            detailSize=12;
            padH=Ui.dp(c,10);
            padV=Ui.dp(c,8);
        }
        boolean photoTitle=collectionStyle&&!suffix.isEmpty()&&mode!=CategoryView.LIST;
        int top=photoTitle?padV+Ui.dp(c,4):padV;
        View captionView=(View)h.name.getParent();
        if(captionView.getPaddingLeft()!=padH||captionView.getPaddingTop()!=top
                ||captionView.getPaddingRight()!=padH||captionView.getPaddingBottom()!=padV){
            captionView.setPadding(padH,top,padH,padV);
        }
        root.setForeground(null);root.setActivated(false);
        h.name.setCompoundDrawables(null,null,null,null);
        if(h.badge!=null)h.badge.setVisibility(View.GONE);
        if(h.extra!=null)h.extra.setVisibility(View.GONE);
        h.name.setTextSize(nameSize);
        int nameGravity=photoTitle?Gravity.CENTER:Gravity.START;
        if(h.name.getGravity()!=nameGravity)h.name.setGravity(nameGravity);
        h.detail.setTextSize(detailSize);
        Caption captionText=(Caption)h.name;
        int maxLines=photoTitle&&columns<=3&&captionText.getLineHeight()*2+top+padV<=height/2?2:1;
        if(captionText.getMaxLines()!=maxLines)captionText.setMaxLines(maxLines);
        captionText.setSuffixColor(mode==CategoryView.LIST?c.getColor(R.color.muted):Caption.DEFAULT_SUFFIX_COLOR);
        captionText.bind(name,suffix);
        if(!TextUtils.equals(h.detail.getText(),detail))h.detail.setText(detail);
        h.detail.setVisibility(detail.isEmpty()?View.GONE:View.VISIBLE);
        root.setContentDescription(name+"，"+detail);
        h.image.setBackgroundColor(uri==null?c.getColor(R.color.media_placeholder):c.getColor(R.color.surface2));
        showCover(c,root,uri);
        return root;
    }
    static void showCover(Context context,View card,String uri){
        Holder h=(Holder)card.getTag();
        ImageView image=h.image;
        if(uri==null){
            ThumbnailLoader.get(context).cancel(image);
            image.setImageDrawable(null);
            return;
        }
        int height=h.targetHeight;
        if(height<=0)height=card.getHeight();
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
        int size=height<=0?160:coverSizeBucket(height);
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
        ((Caption)h.name).bind(name," "+album.countLabel());
        String listDetail=mode==CategoryView.LIST?detail:"";
        h.detail.setText(listDetail);
        h.detail.setVisibility(listDetail.isEmpty()?View.GONE:View.VISIBLE);
        card.setContentDescription(name+"，"+album.countLabel()+(detail.isEmpty()?"":"，"+detail));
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
        return bind(c,recycled,parent,mode,name,"",detail,uri,cols,true);
    }
    static View collection(Context c,View recycled,ViewGroup parent,int mode,String name,int count,String detail,String uri){
        return collection(c,recycled,parent,mode,name,count,detail,uri,parentColumns(parent,3));
    }
    static View collection(Context c,View recycled,ViewGroup parent,int mode,String name,int count,String detail,String uri,int columns){
        View card=bind(c,recycled,parent,mode,name," "+count,detail,uri,columns,true);
        card.setContentDescription(name+"，"+count+(detail.isEmpty()?"":"，"+detail));
        return card;
    }
    static View album(Context c,View recycled,ViewGroup parent,int mode,Models.Album album){
        return album(c,recycled,parent,mode,album,parentColumns(parent,3));
    }
    static View album(Context c,View recycled,ViewGroup parent,int mode,Models.Album album,int columns){
        String name=(album.depth>0?"↳ ":"")+album.name;
        String detail=(album.smart?"智能相册":"")+(album.childCount>0?(album.smart?" · ":"")+album.childCount+" 个子相册":"");
        View root=collection(c,recycled,parent,mode,name,album.count,mode==CategoryView.LIST?detail:"",album.coverUri,columns);Holder h=(Holder)root.getTag();
        if(album.statsStale||album.statsProblem!=null)updateAlbumStats(c,root,mode,album);
        if(mode!=CategoryView.LIST&&!detail.isEmpty())root.setContentDescription(root.getContentDescription()+"，"+detail);
        if(root instanceof FrameLayout){if(h.badge==null){h.badge=new ImageView(c);h.badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);h.badge.setImageDrawable(new ToolbarIcons.Icon("smart",0xffffd54f));FrameLayout.LayoutParams badge=new FrameLayout.LayoutParams(Ui.dp(c,22),Ui.dp(c,22),Gravity.TOP|Gravity.START);badge.topMargin=Ui.dp(c,3);badge.leftMargin=Ui.dp(c,3);((FrameLayout)root).addView(h.badge,badge);}h.badge.setVisibility(album.smart?View.VISIBLE:View.GONE);}
        else if(album.smart){ToolbarIcons.Icon icon=new ToolbarIcons.Icon("smart",c.getColor(R.color.smart_badge_list));icon.setBounds(0,0,Ui.dp(c,20),Ui.dp(c,20));h.name.setCompoundDrawablePadding(Ui.dp(c,5));h.name.setCompoundDrawables(icon,null,null,null);}
        return root;
    }

    private static final class Caption extends TextView {
        private static final float SUFFIX_SCALE=0.75f;
        private static final int DEFAULT_SUFFIX_COLOR=0xCCFFFFFF;
        private String name="",suffix="";
        private int suffixColor=DEFAULT_SUFFIX_COLOR;
        private String lastRendered;
        private int lastRenderedColor;
        Caption(Context c){
            super(c);
            setMaxLines(1);
            setIncludeFontPadding(false);
            setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
            setHorizontallyScrolling(false);
            setEllipsize(TextUtils.TruncateAt.END);
            setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        }
        void setSuffixColor(int color){
            this.suffixColor=color;
        }
        void bind(String name,String suffix){
            name=name.replace('\n',' ').replace('\r',' ');
            if(this.name.equals(name)&&this.suffix.equals(suffix)&&lastRenderedColor==suffixColor)return;
            this.name=name;
            this.suffix=suffix;
            applyRendered(this.name+suffix);
        }
        private void applyRendered(String text){
            if(text.equals(lastRendered)&&suffixColor==lastRenderedColor)return;
            lastRendered=text;
            lastRenderedColor=suffixColor;
            if(suffix.isEmpty()||!text.endsWith(suffix)){
                setText(text);
                return;
            }
            int start=text.length()-suffix.length();
            SpannableString spanned=new SpannableString(text);
            spanned.setSpan(new RelativeSizeSpan(SUFFIX_SCALE),start,text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            spanned.setSpan(new ForegroundColorSpan(suffixColor),start,text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            setText(spanned);
        }
        @Override protected void onMeasure(int width,int height){
            String text=name+suffix;
            if(!suffix.isEmpty()&&View.MeasureSpec.getMode(width)!=View.MeasureSpec.UNSPECIFIED){
                int available=View.MeasureSpec.getSize(width)-getCompoundPaddingLeft()-getCompoundPaddingRight();
                float countWidth=(float)Math.ceil(getPaint().measureText(suffix)*SUFFIX_SCALE);
                float remaining=available-countWidth;
                text=caption(available,remaining);
            }
            applyRendered(text);
            super.onMeasure(width,height);
        }
        private String caption(int width,float lastWidth){
            if(lastWidth<getPaint().measureText("…"))return suffix.trim();
            String first="",last=name;
            if(getMaxLines()>1){
                float total=getPaint().measureText(name);
                if(total<=lastWidth)return name+suffix;
                // Balance short titles; reserve the count on the last line before truncating.
                float target=Math.min(width-1,(total+width-lastWidth)/2);
                int end=getPaint().breakText(name,true,target,null);
                if(end>0&&end<name.length()){
                    if(Character.isLowSurrogate(name.charAt(end)))end--;
                    first=name.substring(0,end).trim()+"\n";
                    last=name.substring(end).trim();
                }
            }
            int[] end={last.length()};
            TextUtils.ellipsize(last,getPaint(),lastWidth,TextUtils.TruncateAt.END,false,
                    (start,stop)->{if(stop>start)end[0]=start;});
            return first+(end[0]==last.length()?last:last.substring(0,end[0])+"…")+suffix;
        }
    }
}
