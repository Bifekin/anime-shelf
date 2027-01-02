package com.animeshelf.app;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.*;
import android.util.AttributeSet;
import android.widget.Button;

/** Fixed optical icon size with a full native button touch/ripple target. */
public final class ViewerButton extends Button {
    Drawable icon;String kind="more";
    public ViewerButton(Context c){this(c,null);}public ViewerButton(Context c,AttributeSet attrs){super(c,attrs);setMinWidth(0);setMinimumWidth(0);setMinHeight(0);setMinimumHeight(0);setPadding(0,0,0,0);ActionStyle.icon(this);}
    void glyph(String type,boolean selected){glyph(type,selected,Color.WHITE);}
    void glyph(String type,boolean selected,int ink){kind=type;icon=new Glyph(type,selected,ink);invalidate();}
    private String caption;
    private int captionWidth;
    private boolean showCaption;

    // Only the batch bar supplies captions. The viewer keeps its original glyph metrics.
    void caption(String label){
        caption=label;
        setTextSize(13);
        setAllCaps(false);
        setLetterSpacing(0);
        setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        captionWidth=(int)Math.ceil(getPaint().measureText(label));
    }
    int labelledWidth(){
        // Keep neighbouring actions fixed when the selection changes the favorite verb.
        int width="favoriteAction".equals(kind)?(int)Math.ceil(getPaint().measureText("取消收藏")):captionWidth;
        return Math.max(Ui.dp(getContext(),48),Ui.dp(getContext(),44)+width);
    }
    void labelVisible(boolean visible){
        if(showCaption!=visible){showCaption=visible;invalidate();}
    }

    @Override protected void onDraw(Canvas canvas){
        if(icon==null)icon=new Glyph(kind,false);
        int side=Ui.dp(getContext(),showCaption?20:kind.startsWith("quick")?30:kind.equals("favoriteAction")?22:24);
        int x=(getWidth()-side)/2,y=(getHeight()-side)/2;
        // The network shortcut fades as one layer, even when a pending read revokes input.
        int alpha=isEnabled()||"onlineSearch".equals(kind)?255:90;
        if(showCaption){
            int gap=Ui.dp(getContext(),6);
            int start=(getWidth()-side-captionWidth-gap)/2;
            boolean rtl=getLayoutDirection()==LAYOUT_DIRECTION_RTL;
            x=rtl?start+captionWidth+gap:start;
            Paint p=getPaint();
            p.setColor(Color.WHITE);p.setAlpha(alpha);
            canvas.drawText(caption,rtl?start:x+side+gap,(getHeight()-p.ascent()-p.descent())/2f,p);
        }
        icon.setBounds(x,y,x+side,y+side);icon.setAlpha(alpha);icon.draw(canvas);
    }
    static final class Glyph extends Drawable {
        final String type;final boolean selected;final Paint p=new Paint(3);int alpha=255;final Drawable delegate;final MediaSymbols symbol;
        final int ink;
        Glyph(String type,boolean selected){this(type,selected,Color.WHITE);}
        Glyph(String type,boolean selected,int ink){this.ink=ink;this.type=type;this.selected=selected;symbol=type.startsWith("quick")?new MediaSymbols(type.equals("quickHeart")?"heart":"star",selected,false):null;delegate=new ToolbarIcons.Icon(type,ink);p.setStrokeWidth(1.8f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);}
        public void draw(Canvas c){
            if(symbol!=null){
                symbol.setBounds(getBounds());
                symbol.setAlpha(alpha);
                symbol.draw(c);
                return;
            }
            int save=c.save();
            c.translate(getBounds().left,getBounds().top);
            c.scale(getBounds().width()/24f,getBounds().height()/24f);
            boolean action="favoriteAction".equals(type)||"ratingAction".equals(type);
            p.setColor(selected&&!action?0xffffd166:ink);
            p.setAlpha(alpha);
            p.setStyle(Paint.Style.STROKE);
            switch(type){
                case "rename":
                    p.setStyle(Paint.Style.FILL);
                    p.setTypeface(Typeface.DEFAULT_BOLD);
                    p.setTextSize(13);
                    p.setTextAlign(Paint.Align.CENTER);
                    c.drawText("abc",12,12-(p.ascent()+p.descent())/2,p);
                    break;
                case "trash":p.setStyle(Paint.Style.FILL);c.drawRect(5,7,19,21,p);c.drawRect(3,4,21,6,p);c.drawRect(9,2,15,4,p);break;
                case "share":c.drawCircle(5,12,2.5f,p);c.drawCircle(19,5,2.5f,p);c.drawCircle(19,19,2.5f,p);path(c,7.5f,10.7f,16.5f,6.3f);path(c,7.5f,13.3f,16.5f,17.7f);break;
                case "back":path(c,19,12,5,12,11,6);path(c,5,12,11,18);break;
                case "previous":path(c,15,5,8,12,15,19);break;case "next":path(c,9,5,16,12,9,19);break;
                case "panel":c.drawRoundRect(3,3,21,15,1,1,p);path(c,5,12,10,7,14,12,18,8);for(int x=3;x<22;x+=7)c.drawRect(x,18,x+4,21,p);break;
                case "info":c.drawCircle(12,12,9,p);c.drawCircle(12,7,.7f,p);path(c,12,11,12,17);break;
                case "play":c.drawRoundRect(3,3,21,21,1,1,p);path(c,10,7,17,12,10,17,10,7);break;
                case "videoPlay":p.setStyle(Paint.Style.FILL);Path triangle=new Path();triangle.moveTo(7,3);triangle.lineTo(21,12);triangle.lineTo(7,21);triangle.close();c.drawPath(triangle,p);break;
                case "pause":p.setStyle(Paint.Style.FILL);c.drawRect(5,3,10,21,p);c.drawRect(14,3,19,21,p);break;
                case "favoriteAction":case "quickHeart":case "heart":Path heart=new Path();heart.moveTo(12,21);heart.cubicTo(8,17,2,13,2,7);heart.cubicTo(2,1,9,1,12,6);heart.cubicTo(15,1,22,1,22,7);heart.cubicTo(22,13,16,17,12,21);if(selected)p.setStyle(Paint.Style.FILL_AND_STROKE);c.drawPath(heart,p);break;
                case "ratingAction":case "quickStar":case "star":Path star=new Path();for(int n=0;n<10;n++){double a=n*Math.PI/5-Math.PI/2;float r=n%2==0?10:4.5f,x=12+(float)Math.cos(a)*r,y=12+(float)Math.sin(a)*r;if(n==0)star.moveTo(x,y);else star.lineTo(x,y);}star.close();if(selected)p.setStyle(Paint.Style.FILL_AND_STROKE);c.drawPath(star,p);break;
                case "more":p.setStyle(Paint.Style.FILL);for(int y=4;y<23;y+=8)c.drawCircle(12,y,1.6f,p);break;
                default:delegate.setAlpha(alpha);delegate.setBounds(0,0,24,24);delegate.draw(c);
            }c.restoreToCount(save);
        }
        void path(Canvas c,float... xy){Path path=new Path();path.moveTo(xy[0],xy[1]);for(int n=2;n<xy.length;n+=2)path.lineTo(xy[n],xy[n+1]);c.drawPath(path,p);}
        public void setAlpha(int a){alpha=a;p.setAlpha(a);}public void setColorFilter(ColorFilter f){p.setColorFilter(f);}public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
