package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class Ui {

    private Ui() {}
    public static void prepareViewer(Activity a){a.setTheme(R.style.AppTheme);}
    public static boolean isLight(Context c){
        return (c.getResources().getConfiguration().uiMode
                &android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                ==android.content.res.Configuration.UI_MODE_NIGHT_NO;
    }
    public static int themeRes(Context c){
        return isLight(c)?R.style.AppThemeLight:R.style.AppTheme;
    }
    public static void prepare(Activity a){
        a.setTheme(themeRes(a));
    }

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static TextView chip(Context c, String text, boolean selected) {
        TextView tv = new TextView(c);
        tv.setText(text);
        ActionStyle.choice(tv,selected);
        tv.setSingleLine(true);
        return tv;
    }

    public static TextView title(Context c, String text, int size) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextColor(c.getColor(R.color.text));
        tv.setTextSize(size);
        tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
        return tv;
    }

    public static TextView muted(Context c, String text) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextColor(c.getColor(R.color.muted));
        tv.setTextSize(12);
        return tv;
    }

    public static Button button(Context c, String text) {
        Button b = new Button(c);
        b.setText(text);
        if(text==null||text.isEmpty())ActionStyle.icon(b);
        else ActionStyle.secondary(b);
        return b;
    }

    public static Button dialogActionButton(Context context,String label){
        Button button=new Button(context,null,android.R.attr.buttonBarButtonStyle);
        button.setText(label);
        ActionStyle.secondary(button);
        button.setTextColor(GalleryPalette.action(context));
        button.setSingleLine(true);
        button.setMinHeight(dp(context,52));
        button.setMinimumHeight(dp(context,52));
        button.setPadding(dp(context,6),0,dp(context,6),0);
        button.setAutoSizeTextTypeUniformWithConfiguration(12,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        return button;
    }

    public static LinearLayout toolbar(Activity a,String text,String action,Runnable callback){
        LinearLayout bar=new LinearLayout(a);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setBackgroundColor(GalleryPalette.toolbar(a));bar.setLayoutParams(new LinearLayout.LayoutParams(-1,dp(a,56)));
        Button back=button(a,"");back.setContentDescription(a.getString(R.string.common_back));back.setLayoutParams(new LinearLayout.LayoutParams(dp(a,48),dp(a,48)));setVectorIcon(back,R.drawable.ic_nav_back);back.setOnClickListener(v->a.finish());bar.addView(back);
        TextView title=new MarqueeTitleView(a);title.setText(text);title.setTextSize(18);title.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));title.setAccessibilityHeading(true);title.setTextColor(Color.WHITE);bar.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        if(action!=null){Button end=button(a,action);ActionStyle.toolbar(end);end.setOnClickListener(v->callback.run());bar.addView(end,new LinearLayout.LayoutParams(-2,-1));}return bar;
    }

    public static void setVectorIcon(TextView view,int drawableRes){
        setVectorIcon(view,drawableRes,24,Color.WHITE);
    }

    public static void setVectorIcon(TextView view,int drawableRes,int sizeDp,int tintColor){
        if(view==null)return;
        android.graphics.drawable.Drawable icon=view.getContext().getDrawable(drawableRes);
        int size=dp(view.getContext(),sizeDp);
        if(icon!=null){
            icon=icon.mutate();
            icon.setTint(tintColor);
            icon.setBounds(0,0,size,size);
        }
        ActionStyle.icon(view);
        view.setText("");
        view.setTextSize(0f);
        view.setIncludeFontPadding(false);
        view.setGravity(Gravity.CENTER);
        view.setCompoundDrawablePadding(0);
        view.setCompoundDrawablesRelative(null,icon,null,null);
        centerVectorIconVertically(view,size);
        Object existing=view.getTag(R.drawable.ic_nav_menu);
        if(existing instanceof View.OnLayoutChangeListener){
            view.removeOnLayoutChangeListener((View.OnLayoutChangeListener)existing);
        }
        View.OnLayoutChangeListener listener=(v,l,t,r,b,ol,ot,or,ob)->centerVectorIconVertically(v,size);
        view.setTag(R.drawable.ic_nav_menu,listener);
        view.addOnLayoutChangeListener(listener);
    }

    private static void centerVectorIconVertically(View view,int iconSizePx){
        int height=view.getHeight();
        if(height<=0&&view.getLayoutParams()!=null&&view.getLayoutParams().height>0){
            height=view.getLayoutParams().height;
        }
        if(height<=0)height=dp(view.getContext(),48);
        int top=Math.max(0,(height-iconSizePx)/2);
        if(view.getPaddingLeft()!=0||view.getPaddingTop()!=top||view.getPaddingRight()!=0||view.getPaddingBottom()!=0){
            view.setPadding(0,top,0,0);
        }
    }

    public static void clearVectorIcon(TextView view){
        if(view==null)return;
        Object existing=view.getTag(R.drawable.ic_nav_menu);
        if(existing instanceof View.OnLayoutChangeListener){
            view.removeOnLayoutChangeListener((View.OnLayoutChangeListener)existing);
            view.setTag(R.drawable.ic_nav_menu,null);
        }
        view.setCompoundDrawablesRelative(null,null,null,null);
        view.setIncludeFontPadding(true);
    }

    public static void setFullscreen(android.view.Window window,boolean fullscreen){
        if(window==null)return;
        if(android.os.Build.VERSION.SDK_INT>=30){
            android.view.WindowInsetsController controller=window.getInsetsController();
            if(controller!=null){
                controller.setSystemBarsBehavior(
                        android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if(fullscreen){
                    controller.hide(android.view.WindowInsets.Type.statusBars());
                }else{
                    controller.show(android.view.WindowInsets.Type.statusBars());
                }
                return;
            }
        }
        if(fullscreen){
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }else{
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
    }

    public static android.os.Bundle viewerTransitionBundle(Activity activity,View source){
        if(activity==null||source==null||source.getWidth()<=0||source.getHeight()<=0)return null;
        try{
            return android.app.ActivityOptions.makeScaleUpAnimation(
                    source,0,0,source.getWidth(),source.getHeight()).toBundle();
        }catch(Exception ignored){
            return null;
        }
    }

    /** Paint the status inset as well as the toolbar on Android's edge-to-edge windows. */
    public static void blueChrome(Activity a,View root){blueChrome(a,a.getWindow(),root);}
    static void blueChrome(Activity a,android.view.Window window,View root){
        blueChrome(a,window,root,R.color.ink);
    }
    static void blueChrome(Activity a,android.view.Window window,View root,int background){
        GalleryTone tone=GalleryTone.of(a);
        int base=background==R.color.ink?tone.page:
                background==R.color.settings_background?tone.settings:a.getColor(background);
        pageChrome(a,window,root,base);
    }
    static void pageChrome(Activity a,android.view.Window window,View root,int base){
        pageChrome(a,window,root,base,GalleryPalette.toolbar(a));
    }
    static void pageChrome(Activity a,android.view.Window window,View root,int base,int topColor){
        if(root instanceof ViewGroup group&&group.getChildAt(0) instanceof SelectionToolbar bar)
            bar.setBackgroundColor(topColor);
        window.setStatusBarColor(topColor);window.setNavigationBarColor(base);
        applySystemBarContrast(window,false,Color.luminance(base)>0.5f);
        int dimension=a.getResources().getIdentifier("status_bar_height","dimen","android");final int[] height={dimension>0?a.getResources().getDimensionPixelSize(dimension):dp(a,24)};
        SystemBarBackground frame=new SystemBarBackground(base,topColor,height[0]);
        root.setBackground(frame);
        SystemBarBackground fallback=new SystemBarBackground(base,topColor,height[0]);
        window.setBackgroundDrawable(fallback);
        java.util.function.IntConsumer paint=top->{
            // Restored content may begin below a transparent Android 15 status bar.
            fallback.height=top;
            fallback.invalidateSelf();
            frame.height=top;
            frame.invalidateSelf();
        };
        paint.accept(height[0]);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            frame.bottom=insets.getSystemWindowInsetBottom();
            int top=statusInset(insets);if(top<=0&&v.getRootWindowInsets()!=null)top=statusInset(v.getRootWindowInsets());
            if(top>0)height[0]=top;paint.accept(height[0]);return v.onApplyWindowInsets(insets);
        });root.requestApplyInsets();
        if(a instanceof BaseGalleryActivity host && window==a.getWindow())host.chromeReady(root);
    }
    public static void themePanel(View v,int color){ThemeLayers.panel(v,color,ThemeLayers.PANEL);}
    public static void themeContent(View v,int color){ThemeLayers.panel(v,color,ThemeLayers.CONTENT);}
    public static void themeOverlay(View v,int color){ThemeLayers.panel(v,color,ThemeLayers.OVERLAY);}
    public static void themeSheet(View v,int color){ThemeLayers.panel(v,color,ThemeLayers.SHEET);}
    public static void themeText(TextView v,int surface){ThemeLayers.text(v,surface);}
    static void applySystemBarContrast(android.view.Window window,boolean lightStatus,boolean lightNav){
        View decor=window.getDecorView();
        int flags=decor.getSystemUiVisibility();
        if(lightStatus)flags|=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        else flags&=~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if(lightNav)flags|=View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        else flags&=~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility(flags);
        if(android.os.Build.VERSION.SDK_INT>=30){
            android.view.WindowInsetsController controller=window.getInsetsController();
            if(controller!=null){
                int mask=android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        |android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                int value=(lightStatus?android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS:0)
                        |(lightNav?android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS:0);
                controller.setSystemBarsAppearance(value,mask);
            }
        }
    }
    private static int statusInset(android.view.WindowInsets insets){int top=insets.getSystemWindowInsetTop();if(android.os.Build.VERSION.SDK_INT>=30)top=Math.max(top,insets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top);return top;}
    static final class SystemBarBackground extends android.graphics.drawable.Drawable{
        final int base,top;
        int height,bottom;
        private android.graphics.drawable.Drawable art;
        final android.graphics.Paint paint=new android.graphics.Paint();
        SystemBarBackground(int b,int t,int h){base=b;top=t;height=h;}
        void setArt(android.graphics.drawable.Drawable next){art=next;invalidateSelf();}
        public void draw(android.graphics.Canvas c){
            if(art==null)c.drawColor(base);
            if(art!=null){
                art.setBounds(getBounds());
                int save=c.save();
                // Keep the original crop, but don't sample pixels hidden under opaque bars.
                android.graphics.Rect bounds=getBounds();
                int from=Color.alpha(top)==255?bounds.top+height:bounds.top;
                int to=bounds.bottom-(Color.alpha(base)==255?bottom:0);
                if(c.clipRect(bounds.left,from,bounds.right,to))art.draw(c);
                c.restoreToCount(save);
                if(bottom>0){
                    paint.setColor(base);
                    c.drawRect(getBounds().left,getBounds().bottom-bottom,getBounds().right,getBounds().bottom,paint);
                }
            }
            paint.setColor(top);
            c.drawRect(getBounds().left,getBounds().top,getBounds().right,getBounds().top+height,paint);
        }
        public void setAlpha(int alpha){}public void setColorFilter(android.graphics.ColorFilter filter){}public int getOpacity(){return android.graphics.PixelFormat.OPAQUE;}
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static void margins(View v, int l, int t, int r, int b) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) p).setMargins(l, t, r, b);
            v.setLayoutParams(p);
        }
    }

    static String integer(long value) {
        return java.text.NumberFormat.getIntegerInstance(Locale.SIMPLIFIED_CHINESE).format(value);
    }

    public static String size(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0);
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0);
    }

    static String operationTime(long ms){
        return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.ROOT).format(new java.util.Date(ms));
    }
    public static String date(long ms) {
        if (ms <= 0) return "未知";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(ms));
    }

    public static String pct(double v) {
        return Math.round(v * 100) + "%";
    }

    public static void toast(Context c, String s) {
        Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
    }

    public static void confirm(Activity a, String title, String message, Runnable yes) {
        confirm(a,title,message,yes,false);
    }

    public static void confirmDanger(Activity a,String title,String message,Runnable yes){
        confirm(a,title,message,yes,true);
    }

    private static void confirm(Activity a,String title,String message,Runnable yes,boolean danger){
        new GalleryDialogBuilder(a,danger)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(a.getString(R.string.common_ok), (d, w) -> yes.run())
                .setNegativeButton(a.getString(R.string.common_cancel), null)
                .show();
    }

    public static void input(Activity a, String title, String hint, String initial, InputCallback cb) {
        EditText et = new EditText(a);
        et.setHint(hint);
        et.setText(initial == null ? "" : initial);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setTextColor(a.getColor(R.color.text));
        et.setHintTextColor(a.getColor(R.color.muted));
        int pad = dp(a, 20);
        et.setPadding(pad, dp(a, 8), pad, dp(a, 8));
        new GalleryDialogBuilder(a)
                .setTitle(title)
                .setView(et)
                .setPositiveButton(a.getString(R.string.common_ok), (d, w) -> cb.onInput(et.getText().toString().trim()))
                .setNegativeButton(a.getString(R.string.common_cancel), null)
                .show();
    }

    public interface InputCallback {
        void onInput(String value);
    }

    public static GradientDrawable roundRect(int color, int radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(GalleryTone.of(c).edge);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 1));
        p.topMargin = dp(c, 8);
        p.bottomMargin = dp(c, 8);
        v.setLayoutParams(p);
        return v;
    }

    public static TextView badge(Context c, String text, int color) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(10);
        tv.setTextColor(color);
        tv.setBackgroundResource(R.drawable.bg_badge);
        tv.setPadding(dp(c, 6), dp(c, 2), dp(c, 6), dp(c, 2));
        return tv;
    }

    public static void bg(View v, int color, float radiusDp) {
        v.setBackground(roundRect(color, dp(v.getContext(), radiusDp)));
    }

    public static int alpha(int color, int a) {
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }
}
