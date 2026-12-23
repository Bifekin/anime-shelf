package com.animeshelf.app;

import android.content.Context;
import android.content.res.ColorStateList;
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
import androidx.recyclerview.widget.RecyclerView;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** An explicit wallpaper binding for one screen. All view mutations run on the main thread. */
final class ThemeSurface implements View.OnLayoutChangeListener {
    static final ExecutorService worker=TaskUi.serial("ThemeSurface");
    private static final Handler main=new Handler(Looper.getMainLooper());

    private final BaseGalleryActivity owner;
    private final ViewGroup root;
    private final View panel;
    private final TextView header;
    private final boolean drawer, settings;
    private int width, height, generation;
    private long revision;
    private ThemeSpec spec;
    private Future<?> pending;
    private boolean painted;
    private final ArrayList<Runnable> restoreInk=new ArrayList<>();

    private ThemeSurface(BaseGalleryActivity owner,ViewGroup root,View panel,TextView header,boolean drawer){
        this.owner=owner;
        this.root=root;
        this.panel=panel;
        this.header=header;
        this.drawer=drawer;
        this.settings=owner instanceof ToolsActivity;
    }

    private RecyclerView grid;
    private RecyclerView.OnScrollListener motion;

    static ThemeSurface home(MainActivity a,ViewGroup root,View photos,RecyclerView grid){
        ThemeSurface home=new ThemeSurface(a,root,photos,null,false);
        home.grid=grid;
        return home;
    }

    // During motion a full grid hides nearly the entire image. Keep both bars themed,
    // skip sampling the texture behind moving tiles, and restore it on the first idle frame.
    private void bindMotion(Ui.SystemBarBackground frame){
        if(grid==null)return;
        if(motion==null){
            motion=new RecyclerView.OnScrollListener(){
                @Override public void onScrollStateChanged(RecyclerView view,int state){
                    boolean moving=state!=RecyclerView.SCROLL_STATE_IDLE
                            && (view.canScrollVertically(1)||view.canScrollVertically(-1));
                    frame.setArtBottom(moving?root.getChildAt(0).getBottom():0);
                }
            };
            grid.addOnScrollListener(motion);
        }
        motion.onScrollStateChanged(grid,grid.getScrollState());
    }
    static ThemeSurface settings(ToolsActivity a,ViewGroup root,SettingsScroll scroll){
        return new ThemeSurface(a,root,scroll,null,false);
    }
    static ThemeSurface drawer(MainActivity a,ViewGroup scroll,ViewGroup body,TextView header){
        return new ThemeSurface(a,scroll,body,header,true);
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
        clear();
        if(!owner.themeActive()||!ThemeSpec.hasArt(owner,drawer)||!ThemeSpec.allowed(owner))return;
        revision=ThemeSpec.revision(owner);
        ThemeSpec current=owner.appearance();
        boolean banner=header!=null&&!current.headerId().isEmpty();
        if(!current.hasBackground()&&!banner)return;
        spec=current;
        if(banner)header.setVisibility(View.VISIBLE);
        root.addOnLayoutChangeListener(this);
        request();
    }

    @Override public void onLayoutChange(View v,int l,int t,int r,int b,int oldL,int oldT,int oldR,int oldB){
        request();
    }

    private void request(){
        int w=root.getWidth(),h=root.getHeight();
        if(spec==null||w<=0||h<=0||w==width&&h==height)return;
        width=w;
        height=h;
        if(pending!=null)pending.cancel(false);
        // A drawer borrows the screen-sized wallpaper. Only its independent banner needs a
        // separate crop. Its scroll position never enters the cache key.
        View window=owner.getWindow().getDecorView();
        int pageWidth=drawer&&window.getWidth()>0?window.getWidth():w;
        int pageHeight=drawer&&window.getHeight()>0?window.getHeight():h;
        int headHeight=header==null?0:header.getLayoutParams().height;
        int token=++generation;
        // A hot drawer can paint its first frame without a background-thread round trip.
        boolean needsHeader=headHeight>0&&!spec.headerId().isEmpty();
        Bitmap banner=needsHeader?ThemeImages.peek(owner,spec.headerId(),w,headHeight,spec.headX,spec.headY,0):null;
        Bitmap wall=spec.hasBackground()?ThemeImages.peek(owner,spec.background,pageWidth,pageHeight,
                spec.bgX,spec.bgY,spec.blur):null;
        if((!needsHeader||banner!=null)&&(!spec.hasBackground()||wall!=null)){
            accept(token,wall,banner);
            return;
        }
        pending=render(owner.getApplicationContext(),new WeakReference<>(this),spec,token,
                pageWidth,pageHeight,w,headHeight);
    }

    private static Future<?> render(Context app,WeakReference<ThemeSurface> target,ThemeSpec spec,
                                    int token,int width,int height,int headWidth,int headHeight){
        return worker.submit(()->{
            Bitmap banner=headHeight>0&&!spec.headerId().isEmpty()
                    ?image(app,spec.headerId(),headWidth,headHeight,spec.headX,spec.headY,0):null;
            Bitmap wall=spec.hasBackground()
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

    private void accept(int token,Bitmap wall,Bitmap banner){
        if(token!=generation||!root.isAttachedToWindow()||!owner.themeActive())return;
        pending=null;
        if(!ThemeSpec.allowed(owner)||ThemeSpec.revision(owner)!=revision){
            clear();
            return;
        }
        if(header!=null){
            if(banner==null)header.setVisibility(View.GONE);
            else drawBanner(banner);
        }
        if(wall==null){
            resetWall();
            return;
        }
        var palette=GalleryPalette.of(owner);
        var tone=palette.tone;
        boolean light=Ui.isLight(owner);
        int base=settings?tone.settings:drawer?tone.drawer:tone.page;
        if(drawer){
            int overlay=ColorUtils.compositeColors(layer(base,spec.opacity),layer(base,spec.mask));
            root.setBackground(new Backdrop(wall,base,overlay,Gravity.CENTER));
            int bound=limit(base,spec.mask,base,spec.opacity,light);
            ViewGroup body=(ViewGroup)panel;
            for(int i=0;i<body.getChildCount();i++)protect(body.getChildAt(i),bound,light);
        }else if(root.getBackground() instanceof Ui.SystemBarBackground frame){
            frame.setArt(new Backdrop(wall,base,layer(base,spec.mask),Gravity.CENTER));
            root.getChildAt(0).setBackgroundColor(bar(palette.bar,base,spec.mask,spec.opacity));
            if(settings){
                panel.setBackgroundColor(layer(base,spec.opacity));
                int bound=limit(base,spec.mask,base,spec.opacity,light);
                ViewGroup body=((SettingsScroll)panel).body;
                for(int i=0;i<body.getChildCount();i++){
                    View item=body.getChildAt(i);
                    protect(item,bound,light);
                    if(item instanceof ViewGroup row){
                        for(int j=0;j<row.getChildCount();j++)protect(row.getChildAt(j),bound,light);
                    }
                }
            }else{
                panel.setBackgroundColor(Color.TRANSPARENT);
                bindMotion(frame);
                LinearLayout nav=owner.findViewById(R.id.bottomNav);
                // Reuse a strip of the wallpaper, so moving thumbnails never show through labels.
                int edge=nav.getOrientation()==LinearLayout.VERTICAL?Gravity.START:Gravity.BOTTOM;
                owner.findViewById(R.id.bottomNavContainer).setBackground(
                        new Backdrop(wall,base,layer(base,spec.mask),edge));
                nav.setBackgroundColor(layer(tone.card,spec.opacity));
                int bound=limit(base,spec.mask,tone.card,spec.opacity,light);
                for(int i=0;i<nav.getChildCount();i++){
                    View tab=nav.getChildAt(i);
                    protect(tab,tab.isSelected()?palette.soft:bound,light);
                }
                protect(owner.findViewById(R.id.metadataShortcutLabel),bound,light);
            }
        }
        painted=true;
    }

    private static int bar(int color,int base,int mask,int opacity){
        // A search field can add a white overlay atop the bar, including in day mode.
        while(opacity<100){
            int surface=limit(base,mask,color,opacity,false);
            if(ColorUtils.calculateContrast(0xffdce2ff,
                    ColorUtils.compositeColors(0x24ffffff,surface))>=4.6)break;
            opacity++;
        }
        return layer(color,opacity);
    }

    private void protect(View candidate,int bound,boolean light){
        if(!(candidate instanceof TextView label)||candidate==header)return;
        int foreground=label.getCurrentTextColor();
        int safe=GalleryPalette.readable(foreground,bound,light);
        if(safe==foreground)return;
        ColorStateList original=label.getTextColors();
        label.setTextColor(safe);
        Drawable icon=label.getCompoundDrawablesRelative()[1];
        if(icon!=null)icon.setColorFilter(safe,PorterDuff.Mode.SRC_IN);
        restoreInk.add(()->{
            label.setTextColor(original);
            if(icon!=null)icon.clearColorFilter();
        });
    }

    /** Crop the shared wallpaper to the drawer, navigation strip or rail without a bitmap copy. */
    private static final class Backdrop extends Drawable {
        private final Bitmap image;
        private final int edge;
        private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect source=new Rect();
        Backdrop(Bitmap image,int base,int overlay,int edge){
            this.image=image;
            this.edge=edge;
            paint.setColor(base);
            // Combine the scrim and texture in a single draw, without a second full-screen
            // blend every time the grid scrolls. The unmodified bitmap is shared by all pages.
            paint.setColorFilter(new PorterDuffColorFilter(overlay,PorterDuff.Mode.SRC_OVER));
        }
        @Override protected void onBoundsChange(Rect bounds){
            if(bounds.isEmpty())return;
            int w=image.getWidth(),h=image.getHeight();
            float scale=Math.max((float)bounds.width()/w,(float)bounds.height()/h);
            int dx=Math.max(0,(w-Math.round(bounds.width()/scale))/2);
            int dy=Math.max(0,(h-Math.round(bounds.height()/scale))/2);
            source.set(dx,dy,w-dx,h-dy);
            if(edge==Gravity.BOTTOM)source.offset(0,dy);
            if(edge==Gravity.START)source.offset(-dx,0);
        }
        @Override public void draw(Canvas canvas){
            if(image.hasAlpha())canvas.drawRect(getBounds(),paint);
            canvas.drawBitmap(image,source,getBounds(),paint);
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

    private void resetWall(){
        if(!painted)return;
        painted=false;
        if(motion!=null){
            grid.removeOnScrollListener(motion);
            motion=null;
        }
        for(Runnable restore:restoreInk)restore.run();
        restoreInk.clear();
        var palette=GalleryPalette.of(owner);
        if(drawer)root.setBackgroundColor(palette.tone.drawer);
        else{
            if(root.getBackground() instanceof Ui.SystemBarBackground frame)frame.setArt(null);
            root.getChildAt(0).setBackgroundColor(palette.bar);
            if(settings)panel.setBackground(null);
            else{
                panel.setBackgroundColor(palette.tone.page);
                owner.findViewById(R.id.bottomNavContainer).setBackground(null);
                owner.findViewById(R.id.bottomNav).setBackgroundColor(palette.tone.card);
            }
        }
    }

    void clear(){
        if(spec==null)return;
        generation++;
        spec=null;
        if(pending!=null)pending.cancel(false);
        pending=null;
        root.removeOnLayoutChangeListener(this);
        width=height=0;
        resetWall();
        if(header!=null){
            header.setBackground(null);
            header.setVisibility(View.GONE);
        }
    }
}
