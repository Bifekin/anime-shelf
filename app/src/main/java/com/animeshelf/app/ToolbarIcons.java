package com.animeshelf.app;
import android.app.Activity;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.widget.*;

public final class ToolbarIcons {
    public static ImageButton button(Activity a,String icon,String label,Runnable action){
        ImageButton b=new ImageButton(a);b.setImageDrawable(new Icon(icon,a.getColor(R.color.text)));ActionStyle.icon(b);b.setContentDescription(label);b.setTooltipText(label);b.setPadding(Ui.dp(a,12),Ui.dp(a,12),Ui.dp(a,12),Ui.dp(a,12));b.setOnClickListener(v->action.run());b.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48)));return b;
    }
    static void searchToggle(ImageButton button,boolean expanded,String subject){
        searchAction(button,expanded,"搜索"+subject);
    }
    static void searchAction(ImageButton button,boolean expanded,String hint){
        button.setImageDrawable(new Icon(expanded?"close":"search",Color.WHITE));
        String description=expanded?button.getContext().getString(R.string.studio_close_search):hint;
        button.setContentDescription(description);
        button.setTooltipText(button.getContext() instanceof MainActivity&&!expanded
                ?button.getContext().getString(R.string.studio_search_tip):description);
    }
    public static final class Icon extends Drawable {
        final String type;final Paint p=new Paint(3);public Icon(String t,int color){type=t;p.setColor(color);p.setStrokeWidth(1.8f);p.setStrokeCap(Paint.Cap.ROUND);}
        @Override public void draw(Canvas canvas){int save=canvas.save();float size=Math.min(getBounds().width(),getBounds().height());canvas.translate(getBounds().exactCenterX()-size/2,getBounds().exactCenterY()-size/2);canvas.scale(size/24f,size/24f);p.setStyle(Paint.Style.STROKE);
            if("ascending".equals(type)||"descending".equals(type)){
                if("descending".equals(type))canvas.rotate(180,12,12);
                canvas.drawLine(12,4,12,20,p);
                canvas.drawLine(5,11,12,4,p);
                canvas.drawLine(19,11,12,4,p);
            }else if("metadataUpdate".equals(type)){
                canvas.drawArc(3.5f,3.5f,20.5f,20.5f,200,140,false,p);
                canvas.drawLine(20,9,20,4.5f,p);canvas.drawLine(20,9,15.5f,9,p);
                canvas.drawArc(3.5f,3.5f,20.5f,20.5f,20,140,false,p);
                canvas.drawLine(4,15,4,19.5f,p);canvas.drawLine(4,15,8.5f,15,p);
            }
            else if("back".equals(type)){canvas.drawLine(20,12,4,12,p);canvas.drawLine(4,12,11,5,p);canvas.drawLine(4,12,11,19,p);}
            else if("play".equals(type)){canvas.drawRect(3,3,21,21,p);Path path=new Path();path.moveTo(10,7);path.lineTo(17,12);path.lineTo(10,17);path.close();p.setStyle(Paint.Style.FILL);canvas.drawPath(path,p);}
            else if("search".equals(type)){canvas.drawCircle(10,10,6,p);canvas.drawLine(14.5f,14.5f,21,21,p);}
            else if("shuffle".equals(type)){
                canvas.drawLine(3,6,6,6,p);
                canvas.drawLine(6,6,9.4f,9.4f,p);
                canvas.drawLine(14.6f,14.6f,18,18,p);
                canvas.drawLine(18,18,21,18,p);
                canvas.drawLine(3,18,6,18,p);
                canvas.drawLine(6,18,18,6,p);
                canvas.drawLine(18,6,21,6,p);
                for(int y=6;y<=18;y+=12){
                    canvas.drawLine(18,y-3,21,y,p);
                    canvas.drawLine(18,y+3,21,y,p);
                }
            }
            else if("insights".equals(type)){
                canvas.drawLine(3,21,21,21,p);
                p.setStrokeWidth(3);
                canvas.drawLine(6,17,6,11,p);
                canvas.drawLine(12,17,12,4,p);
                canvas.drawLine(18,17,18,8,p);
            }
            else if("imageStacks".equals(type)){
                canvas.drawLine(7,2,17,2,p);
                canvas.drawLine(4.5f,5,19.5f,5,p);
                canvas.drawRoundRect(2,8,22,22,2,2,p);
                canvas.drawCircle(7,12.5f,1,p);
                Path hills=new Path();
                hills.moveTo(4.5f,19);hills.lineTo(9,15.5f);hills.lineTo(12,18);
                hills.lineTo(16,13.5f);hills.lineTo(20,18.5f);
                canvas.drawPath(hills,p);
            }
            else if("onlineSearch".equals(type)){
                canvas.drawArc(2,2,18,18,90,270,false,p);
                canvas.drawArc(6.5f,2,13.5f,18,102,250,false,p);
                canvas.drawLine(2,10,10,10,p);
                canvas.drawCircle(15.3f,15.3f,4.25f,p);
                canvas.drawLine(18.4f,18.4f,22,22,p);
            }
            else if("imageSearch".equals(type)){
                Path frame=new Path();frame.moveTo(10,18);frame.lineTo(3,18);frame.lineTo(3,4);
                frame.lineTo(20,4);frame.lineTo(20,9);canvas.drawPath(frame,p);
                canvas.drawCircle(7.5f,8,1.2f,p);canvas.drawLine(5.5f,14,9,11,p);
                canvas.drawCircle(15.5f,14.5f,4,p);canvas.drawLine(18.5f,17.5f,22,21,p);
            }
            else if("moreHorizontal".equals(type)){p.setStyle(Paint.Style.FILL);for(int x=5;x<=19;x+=7)canvas.drawCircle(x,12,1.7f,p);}
            else if("filter".equals(type)){Path path=new Path();path.moveTo(3,4);path.lineTo(21,4);path.lineTo(14,12);path.lineTo(14,20);path.lineTo(10,18);path.lineTo(10,12);path.close();p.setStyle(Paint.Style.FILL);canvas.drawPath(path,p);}
            else if("add".equals(type)){canvas.drawLine(4,12,20,12,p);canvas.drawLine(12,4,12,20,p);}
            else if("smart".equals(type)){p.setStyle(Paint.Style.FILL);canvas.drawCircle(12,8,6.8f,p);canvas.drawRoundRect(8.5f,10,15.5f,18,1,1,p);p.setStyle(Paint.Style.STROKE);canvas.drawLine(9,21,15,21,p);}
            else if("check".equals(type)){canvas.drawLine(4,12,10,18,p);canvas.drawLine(10,18,21,5,p);}
            else if("close".equals(type)){canvas.drawLine(5,5,19,19,p);canvas.drawLine(19,5,5,19,p);}
            else if("down".equals(type)){Path path=new Path();path.moveTo(5,9);path.lineTo(19,9);path.lineTo(12,16);path.close();p.setStyle(Paint.Style.FILL);canvas.drawPath(path,p);}
            else if("submenu".equals(type)||"next".equals(type)){canvas.drawLine(9,6,15,12,p);canvas.drawLine(15,12,9,18,p);}
            else if("external".equals(type)){
                canvas.drawLine(5,19,19,5,p);
                canvas.drawLine(7,5,19,5,p);
                canvas.drawLine(19,5,19,17,p);
            }
            else if("appearance".equals(type)){
                canvas.drawArc(2.5f,2.5f,21.5f,21.5f,90,270,false,p);
                canvas.drawArc(16,9,21.5f,15,0,90,false,p);
                canvas.drawLine(18.75f,15,13.5f,15,p);
                canvas.drawArc(10.5f,15,16.5f,21.5f,90,180,false,p);
                canvas.drawLine(13.5f,21.5f,12,21.5f,p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(7,12.5f,1.2f,p);
                canvas.drawCircle(9.5f,8,1.2f,p);
                canvas.drawCircle(15,8,1.2f,p);
            }
            else if("browse".equals(type)){
                canvas.drawRoundRect(3,3,10,10,1,1,p);
                canvas.drawRoundRect(14,3,21,10,1,1,p);
                canvas.drawRoundRect(3,14,10,21,1,1,p);
                canvas.drawRoundRect(14,14,21,21,1,1,p);
            }
            else if("performance".equals(type)){
                canvas.drawArc(2,4,22,24,150,240,false,p);
                canvas.drawLine(12,14,16,9,p);
                canvas.drawCircle(12,14,1,p);
                canvas.drawLine(3.4f,19,20.6f,19,p);
            }
            else if("storage".equals(type)){
                canvas.drawRoundRect(3,3,21,10,2,2,p);
                canvas.drawRoundRect(3,14,21,21,2,2,p);
                canvas.drawPoint(17,6.5f,p);
                canvas.drawPoint(17,17.5f,p);
            }
            else if("organize".equals(type)){
                canvas.drawRoundRect(2,7,22,20,2,2,p);
                canvas.drawLine(3,8,3,5,p);
                canvas.drawLine(3,5,9,5,p);
                canvas.drawLine(9,5,11,7,p);
                canvas.drawLine(9,12,15,12,p);
            }
            else if("model".equals(type)){
                canvas.drawRoundRect(5,5,19,19,2,2,p);
                canvas.drawRoundRect(9,9,15,15,1,1,p);
                for(int t=9;t<=15;t+=6){
                    canvas.drawLine(t,2,t,5,p);canvas.drawLine(t,19,t,22,p);
                    canvas.drawLine(2,t,5,t,p);canvas.drawLine(19,t,22,t,p);
                }
            }
            else if("backup".equals(type)){
                canvas.drawRoundRect(2,3,22,8,1,1,p);
                canvas.drawLine(4,8,4,20,p);canvas.drawLine(4,20,20,20,p);
                canvas.drawLine(20,20,20,8,p);canvas.drawLine(10,12,14,12,p);
            }
            else if("notifications".equals(type)){
                canvas.drawArc(5.5f,4,18.5f,17,180,180,false,p);
                canvas.drawLine(5.5f,10.5f,5.5f,14,p);canvas.drawLine(5.5f,14,3,17,p);
                canvas.drawLine(3,17,21,17,p);canvas.drawLine(21,17,18.5f,14,p);
                canvas.drawLine(18.5f,14,18.5f,10.5f,p);
                canvas.drawLine(12,2,12,4,p);canvas.drawArc(10,17,14,21,15,150,false,p);
            }
            else if("help".equals(type)){
                canvas.drawCircle(12,12,9.5f,p);
                canvas.drawArc(9,6.5f,15,12.5f,190,260,false,p);
                canvas.drawLine(12,12.5f,12,14,p);canvas.drawPoint(12,17.5f,p);
            }
            else if("singleImage".equals(type))canvas.drawRoundRect(3,4,21,20,2,2,p);
            else if("copy".equals(type)){canvas.drawRoundRect(8,7,21,21,2,2,p);Path back=new Path();back.moveTo(16,4);back.lineTo(16,2);back.lineTo(3,2);back.lineTo(3,16);back.lineTo(5,16);canvas.drawPath(back,p);}
            else if("edit".equals(type)){Path path=new Path();path.moveTo(4,16);path.lineTo(16,4);path.lineTo(20,8);path.lineTo(8,20);path.lineTo(3,21);path.close();canvas.drawPath(path,p);canvas.drawLine(13,7,17,11,p);}
            else if("sort".equals(type)){canvas.drawLine(3,6,21,6,p);canvas.drawLine(3,12,16,12,p);canvas.drawLine(3,18,10,18,p);}
            else if("justifiedGrid".equals(type)){
                p.setStyle(Paint.Style.FILL);
                canvas.drawRect(2,4,14,11,p);canvas.drawRect(16,4,22,11,p);
                canvas.drawRect(2,13,8,20,p);canvas.drawRect(10,13,22,20,p);
            }
            else if("masonryGrid".equals(type)){
                p.setStyle(Paint.Style.FILL);
                canvas.drawRect(3,2,11,14,p);canvas.drawRect(13,2,21,8,p);
                canvas.drawRect(3,16,11,22,p);canvas.drawRect(13,10,21,22,p);
            }
            else if("aspectGrid".equals(type)){
                p.setStyle(Paint.Style.FILL);
                canvas.drawRect(3,3,10,8,p);canvas.drawRect(13,3,20,8,p);
                canvas.drawRect(3,11,8,21,p);canvas.drawRect(11,11,20,21,p);
            }
            else if("grid".equals(type)){p.setStyle(Paint.Style.FILL);for(int y=0;y<2;y++)for(int x=0;x<2;x++)canvas.drawRect(3+x*10,3+y*10,10+x*10,10+y*10,p);}
            else if("menu".equals(type)){for(int y=5;y<21;y+=7)canvas.drawLine(3,y,21,y,p);}
            else if("folder".equals(type)||"nested".equals(type)){if("nested".equals(type))canvas.drawRoundRect(2,3,18,17,1,1,p);p.setStyle(Paint.Style.FILL);canvas.drawRoundRect(4,7,22,21,1,1,p);canvas.drawRect(4,5,12,10,p);}
            else if("photos".equals(type)||"album".equals(type)){canvas.drawRoundRect(5,3,21,20,1,1,p);if("photos".equals(type)){canvas.drawLine(2,6,2,23,p);canvas.drawLine(2,23,18,23,p);}canvas.drawCircle(10,8,1.2f,p);canvas.drawLine(7,17,12,12,p);canvas.drawLine(12,12,16,17,p);canvas.drawLine(16,17,19,14,p);}
            else if("tag".equals(type)){Path path=new Path();path.moveTo(3,11);path.lineTo(11,3);path.lineTo(21,3);path.lineTo(21,13);path.lineTo(13,21);path.close();canvas.drawPath(path,p);canvas.drawCircle(17,7,1,p);}
            else if("modelRecommendations".equals(type)){
                Path tag=new Path();tag.moveTo(3,13);tag.lineTo(10,6);tag.lineTo(16,6);
                tag.lineTo(16,12);tag.lineTo(9,19);tag.close();canvas.drawPath(tag,p);
                canvas.drawCircle(13,9,.9f,p);
                canvas.drawLine(20,3,20,9,p);canvas.drawLine(17,6,23,6,p);
                canvas.drawLine(14,21,20,15,p);
            }
            else if("metadataTasks".equals(type)||"fileTasks".equals(type)||"modelTasks".equals(type)){
                canvas.drawRoundRect(4,2.5f,20,21.5f,2,2,p);
                if("metadataTasks".equals(type)){
                    Path tag=new Path();
                    tag.moveTo(7.5f,12.5f);tag.lineTo(12.5f,7.5f);tag.lineTo(16.5f,7.5f);
                    tag.lineTo(16.5f,11.5f);tag.lineTo(11.5f,16.5f);tag.close();
                    canvas.drawPath(tag,p);
                    canvas.drawPoint(14.2f,9.8f,p);
                }else if("modelTasks".equals(type)){
                    canvas.drawRoundRect(8,8,16,16,1,1,p);
                    for(int n:new int[]{10,14}){canvas.drawLine(n,6,n,8,p);canvas.drawLine(n,16,n,18,p);canvas.drawLine(6,n,8,n,p);canvas.drawLine(16,n,18,n,p);}
                }else{
                    for(int y:new int[]{9,15}){
                        canvas.drawLine(7,y,8.5f,y+1.4f,p);
                        canvas.drawLine(8.5f,y+1.4f,11,y-1.3f,p);
                        canvas.drawLine(14,y,17,y,p);
                    }
                }
            }
            else if("bookmark".equals(type)||"bookmarkOutline".equals(type)){Path path=new Path();path.moveTo(6,3);path.lineTo(18,3);path.lineTo(18,21);path.lineTo(12,16);path.lineTo(6,21);path.close();if("bookmark".equals(type))p.setStyle(Paint.Style.FILL);canvas.drawPath(path,p);}
            else if("restore".equals(type)){p.setStyle(Paint.Style.FILL);canvas.drawRoundRect(3,4,21,6,1,1,p);canvas.drawRoundRect(9,2,15,4,1,1,p);Path bin=new Path();bin.setFillType(Path.FillType.EVEN_ODD);bin.addRoundRect(5,7,19,22,1,1,Path.Direction.CW);bin.moveTo(12,9);bin.lineTo(7.5f,14);bin.lineTo(10,14);bin.lineTo(10,19);bin.lineTo(14,19);bin.lineTo(14,14);bin.lineTo(16.5f,14);bin.close();canvas.drawPath(bin,p);}
            else if("trash".equals(type)){canvas.drawLine(4,6,20,6,p);canvas.drawLine(9,3,15,3,p);canvas.drawRoundRect(6,7,18,21,1,1,p);canvas.drawLine(10,10,10,18,p);canvas.drawLine(14,10,14,18,p);}
            else if("star".equals(type)||"starOutline".equals(type)){Path path=new Path();for(int i=0;i<10;i++){double angle=Math.PI*i/5-Math.PI/2;float radius=i%2==0?10:4.4f;float x=12+(float)Math.cos(angle)*radius,y=12+(float)Math.sin(angle)*radius;if(i==0)path.moveTo(x,y);else path.lineTo(x,y);}path.close();if("star".equals(type))p.setStyle(Paint.Style.FILL);canvas.drawPath(path,p);}
            else if("heart".equals(type)){Path path=new Path();path.moveTo(12,21);path.cubicTo(8,17,2,13,2,7);path.cubicTo(2,1,9,1,12,6);path.cubicTo(15,1,22,1,22,7);path.cubicTo(22,13,16,17,12,21);p.setStyle(Paint.Style.FILL);canvas.drawPath(path,p);}
            else if("video".equals(type)){canvas.drawRoundRect(2,6,16,19,1,1,p);Path path=new Path();path.moveTo(16,10);path.lineTo(22,6);path.lineTo(22,19);path.lineTo(16,15);path.close();canvas.drawPath(path,p);}
            else if("hidden".equals(type)){
                android.graphics.Path eye=new android.graphics.Path();eye.moveTo(2,12);eye.quadTo(6,5,12,5);
                eye.quadTo(18,5,22,12);eye.quadTo(18,19,12,19);eye.quadTo(6,19,2,12);
                canvas.drawPath(eye,p);canvas.drawCircle(12,12,3,p);canvas.drawLine(3,3,21,21,p);
            }
            else if("offline".equals(type)){canvas.drawCircle(12,12,9,p);canvas.drawLine(8,8,16,16,p);canvas.drawLine(16,8,8,16,p);}
            else if("sync".equals(type)){canvas.drawArc(4,4,20,20,30,270,false,p);canvas.drawLine(20,5,20,11,p);canvas.drawLine(20,11,14,11,p);}
            else if("lock".equals(type)||"security".equals(type)){canvas.drawRoundRect(5,10,19,21,2,2,p);canvas.drawArc(8,3,16,13,180,180,false,p);canvas.drawLine(8,8,8,10,p);canvas.drawLine(16,8,16,10,p);canvas.drawLine(12,14,12,17,p);}
            else if("settings".equals(type)){canvas.drawCircle(12,12,6,p);canvas.drawCircle(12,12,2,p);for(int i=0;i<8;i++){double a=i*Math.PI/4;canvas.drawLine(12+(float)Math.cos(a)*7,12+(float)Math.sin(a)*7,12+(float)Math.cos(a)*10,12+(float)Math.sin(a)*10,p);}}
            else{p.setStyle(Paint.Style.FILL);for(int y=5;y<21;y+=7)canvas.drawCircle(12,y,1.7f,p);}canvas.restoreToCount(save);
        }
        @Override public void setAlpha(int a){p.setAlpha(a);}@Override public void setColorFilter(ColorFilter f){p.setColorFilter(f);}@Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
