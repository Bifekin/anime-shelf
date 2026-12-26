package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** An explicit wallpaper binding for one screen. All view mutations run on the main thread. */
final class ThemeSurface implements View.OnLayoutChangeListener {
    static final ExecutorService worker=TaskUi.serial("ThemeSurface");
    private static final Handler main=new Handler(Looper.getMainLooper());

    private final BaseGalleryActivity owner;
    private final ViewGroup root;
    private final TextView header;
    private final boolean drawer;
    private final Drawable initial;
    private int width,height,headerWidth,generation;
    private long revision;
    private ThemeSpec spec,active;
    private Future<?> pending;
    private Bitmap wall;
    private boolean listening,painted;
    private BottomEdge edge;

    private ThemeSurface(BaseGalleryActivity owner,ViewGroup root,TextView header,boolean drawer){
        this.owner=owner;
        this.root=root;
        this.header=header;
        this.drawer=drawer;
        initial=root.getBackground();
    }

    static ThemeSurface page(BaseGalleryActivity a,ViewGroup root){
        return new ThemeSurface(a,root,null,false);
    }
    static ThemeSurface drawer(MainActivity a,ViewGroup scroll,ViewGroup body,TextView header){
        return new ThemeSurface(a,scroll,header,true);
    }
    boolean owns(ViewGroup view){
        return root==view && (initial==view.getBackground() || painted&&!(view.getBackground() instanceof Ui.SystemBarBackground));
    }
    boolean hasWall(){return active!=null;}
    boolean light(){return Ui.isLight(owner);}
    ThemeSpec displayed(){return active;}

    static int panelColor(ThemeSpec spec,int color,boolean light){
        return spec==null?color:layer(color,spec.opacity);
    }
    static void protectLabel(TextView text,ThemeSpec spec,int surface,boolean light){
        ThemeInk.protect(text,spec,surface,light);
    }
    static void protectIcon(android.widget.ImageView icon,ThemeSpec spec,int surface,boolean light){
        ThemeInk.protect(icon,spec,surface,light);
    }

    static int layer(int solid,int percent){
        return ColorUtils.setAlphaComponent(solid,Math.round(255*percent/100f));
    }

    /** Bound the least legible pixel without inspecting or sampling the actual illustration. */
    static int limit(int background,int mask,int panel,int opacity,boolean light){
        int extreme=light?Color.BLACK:Color.WHITE;
        int masked=ColorUtils.compositeColors(layer(background,mask),extreme);
        return ColorUtils.compositeColors(layer(panel,opacity),masked);
    }

    void refresh(){
        if(!owner.allowsWallpaper(drawer)){
            clear();
            return;
        }
        ThemeSpec next=owner.appearance();
        boolean banner=header!=null&&!next.headerId().isEmpty();
        if(!next.hasBackground()&&!banner){clear();return;}
        long rev=ThemeSpec.revision(owner);
        if(spec!=null&&revision==rev&&spec==next){request();return;}
        if(!next.hasBackground()||active!=null&&!next.background.equals(active.background))resetWall();
        if(header!=null){
            if(!banner||spec==null||!spec.headerId().equals(next.headerId()))header.setBackground(null);
            header.setVisibility(banner?View.VISIBLE:View.GONE);
        }
        revision=rev;
        spec=next;
        width=height=0;
        if(!listening){listening=true;root.addOnLayoutChangeListener(this);}
        request();
    }

    @Override public void onLayoutChange(View v,int l,int t,int r,int b,int oldL,int oldT,int oldR,int oldB){
        if(width==0||r-l!=oldR-oldL||b-t!=oldB-oldT)request();
    }

    private void request(){
        if(spec==null||!root.isAttachedToWindow()||root.getWidth()<=0||root.getHeight()<=0)return;
        // Use the same window reference even while adjustResize changes the foreground.
        View decor=owner.getWindow().getDecorView();
        int w=decor.getWidth(),h=decor.getHeight();
        if(android.os.Build.VERSION.SDK_INT>=30){
            Rect bounds=owner.getWindowManager().getCurrentWindowMetrics().getBounds();
            if(!bounds.isEmpty()){w=bounds.width();h=bounds.height();}
        }
        if(w==0||h==0){w=root.getWidth();h=root.getHeight();}
        int hw=header==null?0:root.getWidth();
        if(w==width&&h==height&&hw==headerWidth)return;
        width=w;height=h;headerWidth=hw;
        if(pending!=null)pending.cancel(false);
        int headHeight=header==null?0:header.getLayoutParams().height;
        int token=++generation;
        boolean needsHeader=headHeight>0&&!spec.headerId().isEmpty();
        boolean needsWall=spec.hasBackground()&&spec.mask<100;
        Bitmap banner=needsHeader?ThemeImages.peek(owner,spec.headerId(),hw,headHeight,spec.headX,spec.headY,0):null;
        Bitmap cached=needsWall?ThemeImages.peek(owner,spec.background,w,h,spec.bgX,spec.bgY,spec.blur):null;
        if((!needsHeader||banner!=null)&&(!needsWall||cached!=null)){
            accept(token,cached,banner);
            return;
        }
        pending=render(owner.getApplicationContext(),new WeakReference<>(this),spec,token,w,h,hw,headHeight);
    }

    private static Future<?> render(Context app,WeakReference<ThemeSurface> target,ThemeSpec spec,
                                    int token,int width,int height,int headWidth,int headHeight){
        return worker.submit(()->{
            Bitmap banner=headHeight>0&&!spec.headerId().isEmpty()
                    ?image(app,spec.headerId(),headWidth,headHeight,spec.headX,spec.headY,0):null;
            Bitmap wall=spec.hasBackground()&&spec.mask<100
                    ?image(app,spec.background,width,height,spec.bgX,spec.bgY,spec.blur):null;
            main.post(()->{
                ThemeSurface view=target.get();
                if(view!=null)view.accept(token,wall,banner);
            });
        });
    }

    private static Bitmap image(Context app,String id,int w,int h,float x,float y,int blur){
        try{return ThemeImages.render(app,id,w,h,x,y,blur);}
        catch(IOException|RuntimeException invalid){return null;}
        catch(OutOfMemoryError pressure){ThemeImages.trim();return null;}
    }

    private void accept(int token,Bitmap background,Bitmap banner){
        if(token!=generation||spec==null)return;
        pending=null;
        if(!root.isAttachedToWindow()||!owner.allowsWallpaper(drawer)||ThemeSpec.revision(owner)!=revision){
            clear();
            return;
        }
        if(header!=null){
            if(banner==null)header.setVisibility(View.GONE);
            else drawBanner(banner);
        }
        if(!spec.hasBackground()||background==null&&spec.mask!=100){resetWall();return;}
        active=spec;
        wall=background;
        painted=true;
        GalleryTone tone=owner.palette.tone;
        if(drawer){
            root.setBackground(sheet(tone.drawer));
            if(root.getChildAt(0) instanceof ViewGroup body)
                for(int i=0;i<body.getChildCount();i++){
                    View child=drawerLabel(body.getChildAt(i));
                    if(child!=header&&child instanceof TextView label)
                        protectLabel(label,active,tone.drawer,light());
                }
            return;
        }
        Drawable wallpaper=art(tone.page,layer(tone.page,active.mask));
        if(initial instanceof Ui.SystemBarBackground frame)frame.setArt(wallpaper);
        else root.setBackground(wallpaper);
        owner.layers.show(this);
        refreshControls();
    }

    private Drawable art(int base,int overlay){
        return wall==null?new android.graphics.drawable.ColorDrawable(base):
                new Backdrop(wall,base,overlay,width,height);
    }

    Drawable sheet(int surface){
        int mask=layer(owner.palette.tone.page,active.mask);
        return art(owner.palette.tone.page,ColorUtils.compositeColors(layer(surface,active.opacity),mask));
    }

    void refreshControls(){
        if(active==null||drawer)return;
        if(root.getChildAt(0) instanceof LinearLayout bar && bar.getOrientation()==LinearLayout.HORIZONTAL
                && bar.getBackground() instanceof android.graphics.drawable.ColorDrawable bg){
            int solid=ColorUtils.setAlphaComponent(bg.getColor(),255);
            Ui.themePanel(bar,solid);
            protectControls(bar,solid);
        }
        if(owner instanceof MainActivity){
            LinearLayout nav=owner.findViewById(R.id.bottomNav);
            if(nav==null)return;
            Ui.themePanel(nav,owner.palette.tone.card);
            protectControls(nav,owner.palette.tone.card);
            Ui.themeText(owner.findViewById(R.id.metadataShortcutLabel),owner.palette.tone.card);
            if(edge==null&&nav.getOrientation()==LinearLayout.HORIZONTAL){
                edge=new BottomEdge(owner.findViewById(R.id.content),owner.findViewById(R.id.bottomNavContainer));
            }
        }
    }

    private void protectControls(ViewGroup group,int color){
        for(int i=0;i<group.getChildCount();i++){
            View child=group.getChildAt(i);
            if(child instanceof TitleCountLayout counts)protectControls(counts,color);
            else if(child instanceof TextView label)
                Ui.themeText(label,color);
            else if(child instanceof android.widget.ImageView image)
                ThemeLayers.icon(image,color);
        }
    }

    /** Reveal the actual fixed wallpaper under the moving bar. The grid still lays out at
     * full height and keeps its scroll anchor. Only the visible bottom edge changes. */
    private static final class BottomEdge implements android.view.ViewTreeObserver.OnPreDrawListener {
        private final View content,nav;
        private final Rect bounds=new Rect();
        private int height=-1;
        BottomEdge(View content,View nav){
            this.content=content;this.nav=nav;
            content.getViewTreeObserver().addOnPreDrawListener(this);
            onPreDraw();
        }
        @Override public boolean onPreDraw(){
            int bottom=nav.getVisibility()!=View.VISIBLE?content.getHeight():
                    Math.min(content.getHeight(),Math.max(0,Math.round(nav.getY())-content.getTop()));
            if(bottom!=bounds.bottom||content.getWidth()!=bounds.right||content.getHeight()!=height){
                height=content.getHeight();
                bounds.set(0,0,content.getWidth(),bottom);
                content.setClipBounds(bottom==content.getHeight()?null:bounds);
            }
            return true;
        }
        void remove(){
            android.view.ViewTreeObserver tree=content.getViewTreeObserver();
            if(tree.isAlive())tree.removeOnPreDrawListener(this);
            content.setClipBounds(null);
        }
    }

    /** A window has its own drawable state, never its own copy of shared pixels. */
    private static final class Backdrop extends Drawable {
        private final Bitmap image;
        private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect destination;
        Backdrop(Bitmap image,int base,int overlay,int width,int height){
            this.image=image;
            destination=new Rect(0,0,width,height);
            paint.setColor(base);
            if(Color.alpha(overlay)>0)
                paint.setColorFilter(new PorterDuffColorFilter(overlay,PorterDuff.Mode.SRC_OVER));
        }
        @Override public void draw(Canvas canvas){
            if(image.hasAlpha())canvas.drawRect(getBounds(),paint);
            canvas.drawBitmap(image,null,destination,paint);
        }
        @Override public void setAlpha(int a){}
        @Override public void setColorFilter(ColorFilter f){}
        @Override public int getOpacity(){return PixelFormat.OPAQUE;}
    }

    int drawerInk(int original){
        if(spec==null||!spec.hasBackground())return original;
        int bg=GalleryTone.of(owner).drawer;
        boolean light=Ui.isLight(owner);
        return GalleryPalette.readable(original,limit(bg,spec.mask,bg,spec.opacity,light),light);
    }

    private void drawBanner(Bitmap content){
        int base=GalleryTone.of(owner).drawer;
        BitmapDrawable photo=new BitmapDrawable(owner.getResources(),content);
        photo.setGravity(Gravity.FILL);
        photo.setFilterBitmap(true);
        header.setBackground(new LayerDrawable(new Drawable[]{photo,bannerShade(base,header)}));
        header.setVisibility(View.VISIBLE);
    }

    /** Keep faces above the caption clear. Only its actual lower corner receives extra contrast. */
    static Drawable bannerShade(int base,TextView title){
        float size=title.getTextSize();
        int padding=title.getPaddingBottom();
        float right=title.getPaddingStart()+title.getPaint().measureText(title.getText().toString());
        GradientDrawable fade=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{layer(base,0),layer(base,0),layer(base,0),layer(base,0),layer(base,15),layer(base,57),base});
        Drawable corner=new Drawable(){
            final Paint ink=new Paint();
            @Override protected void onBoundsChange(Rect bounds){
                if(bounds.isEmpty())return;
                float line=bounds.bottom-padding-size*1.2f;
                var floor=new LinearGradient(0,line-size,0,line,layer(base,0),layer(base,84),Shader.TileMode.CLAMP);
                var taper=new LinearGradient(right,0,right+size*2,0,Color.WHITE,Color.TRANSPARENT,Shader.TileMode.CLAMP);
                ink.setShader(new ComposeShader(floor,taper,PorterDuff.Mode.DST_IN));
            }
            @Override public void draw(Canvas canvas){canvas.drawRect(getBounds(),ink);}
            @Override public void setAlpha(int alpha){ink.setAlpha(alpha);}
            @Override public void setColorFilter(ColorFilter f){ink.setColorFilter(f);}
            @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        };
        return new LayerDrawable(new Drawable[]{fade,corner});
    }

    private static View drawerLabel(View child){
        // The browse heading shares its row with a self-contained shuffle button.
        return child instanceof ViewGroup row && row.getChildCount()>0 && row.getChildAt(0).isAccessibilityHeading()
                ?row.getChildAt(0):child;
    }

    private void resetWall(){
        if(!painted)return;
        painted=false;
        active=null;
        wall=null;
        if(edge!=null){edge.remove();edge=null;}
        if(drawer){
            if(root.getChildAt(0) instanceof ViewGroup body)
                for(int i=0;i<body.getChildCount();i++)ThemeInk.restore(drawerLabel(body.getChildAt(i)));
        }else owner.layers.show(null);
        if(initial instanceof Ui.SystemBarBackground frame)frame.setArt(null);
        else if(!(root.getBackground() instanceof Ui.SystemBarBackground))root.setBackground(initial);
    }

    void clear(){
        generation++;
        spec=null;
        if(pending!=null)pending.cancel(false);
        pending=null;
        if(listening){root.removeOnLayoutChangeListener(this);listening=false;}
        width=height=0;
        resetWall();
        if(header!=null){
            header.setBackground(null);
            header.setVisibility(View.GONE);
        }
    }
}
