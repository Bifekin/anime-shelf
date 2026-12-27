package com.animeshelf.app;
import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Shared optical geometry for small media badges and viewer metadata. */
final class MediaSymbols extends Drawable {
 final String kind;final boolean selected,thumbnail;final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);int alpha=255;
 // Avoid boxing a cache key on every draw. Never retain a bitmap across memory trims.
 Integer lastArtworkKey;
 static final Path STAR=new Path(),HEART=new Path(),TAG=new Path();
 static {for(int n=0;n<10;n++){double a=n*Math.PI/5-Math.PI/2;float r=n%2==0?10:4.5f,x=12+(float)Math.cos(a)*r,y=12+(float)Math.sin(a)*r;if(n==0)STAR.moveTo(x,y);else STAR.lineTo(x,y);}STAR.close();
  HEART.moveTo(12,21);HEART.cubicTo(10,19,2,13.5f,2,7.5f);HEART.cubicTo(2,2,8.5f,1,12,6);HEART.cubicTo(15.5f,1,22,2,22,7.5f);HEART.cubicTo(22,13.5f,14,19,12,21);HEART.close();
  TAG.moveTo(3,12);TAG.lineTo(12,3);TAG.lineTo(21,3);TAG.lineTo(21,12);TAG.lineTo(12,21);TAG.close();}
 MediaSymbols(String kind,boolean selected,boolean thumbnail){this.kind=kind;this.selected=selected;this.thumbnail=thumbnail;}
 public void draw(Canvas canvas){
  if(thumbnail&&canvas.isHardwareAccelerated()){
   Bitmap badge=ThumbnailGlyphs.get(this);
   if(badge!=null){
    Rect bounds=getBounds();
    canvas.drawBitmap(badge,bounds.left,bounds.top,null);
    return;
   }
  }
  drawVector(canvas);
 }
 void drawVector(Canvas canvas){int save=canvas.save();Rect b=getBounds();canvas.translate(b.left,b.top);canvas.scale(b.width()/24f,b.height()/24f);
  paint.setAlpha(alpha);paint.setStrokeJoin(Paint.Join.ROUND);paint.setStyle(Paint.Style.FILL);paint.setShadowLayer(.8f,0,.7f,0x99000000);
  if("tag".equals(kind)){paint.setColor(0xff167ed0);paint.setAlpha(alpha);canvas.drawPath(TAG,paint);paint.clearShadowLayer();paint.setColor(Color.WHITE);paint.setAlpha(alpha);canvas.drawCircle(17.7f,6.4f,1.3f,paint);line(canvas,7.7f,13.8f,13.8f,7.7f,1.5f);}
  else if("modelRead".equals(kind)){
   paint.clearShadowLayer();paint.setColor(0x5c181e30);paint.setAlpha(0x5c*alpha/255);
   canvas.drawRoundRect(2,2,22,22,5,5,paint);
   paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.5f);
   paint.setColor(Color.WHITE);paint.setAlpha(0xcc*alpha/255);
   canvas.drawRoundRect(7,7,17,17,2,2,paint);
   paint.setAlpha(0xb3*alpha/255);
   line(canvas,10,5,10,7,1.3f);line(canvas,14,5,14,7,1.3f);line(canvas,10,17,10,19,1.3f);line(canvas,14,17,14,19,1.3f);
   line(canvas,5,10,7,10,1.3f);line(canvas,5,14,7,14,1.3f);line(canvas,17,10,19,10,1.3f);line(canvas,17,14,19,14,1.3f);
   paint.setAlpha(0xd9*alpha/255);line(canvas,9.4f,12,11.3f,13.8f,1.4f);line(canvas,11.3f,13.8f,14.7f,10.3f,1.4f);
  }
  else if("sync".equals(kind)){
   paint.setColor(0xffd8147f);paint.setAlpha(alpha);paint.setStrokeWidth(3.2f);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStyle(Paint.Style.STROKE);
   canvas.drawArc(5,5,19,19,205,140,false,paint);canvas.drawArc(5,5,19,19,25,140,false,paint);
   line(canvas,19,4.5f,19,9.3f,2.5f);line(canvas,19,9.3f,14.2f,9.3f,2.5f);
   line(canvas,5,19.5f,5,14.7f,2.5f);line(canvas,5,14.7f,9.8f,14.7f,2.5f);
  }
  else if("saveConflict".equals(kind)||"saveFailed".equals(kind)){
   boolean failed="saveFailed".equals(kind);
   paint.setColor(failed?0xffd72444:0xffffc04e);paint.setAlpha(alpha);
   if(failed)canvas.drawCircle(12,12,10,paint);
   else canvas.drawRoundRect(2,2,22,22,5,5,paint);
   paint.clearShadowLayer();paint.setColor(failed?Color.WHITE:0xff312315);paint.setAlpha(alpha);
   paint.setStrokeCap(Paint.Cap.ROUND);line(canvas,12,6,12,13,2.6f);
   canvas.drawCircle(12,17.5f,1.5f,paint);
  }
  else if("offline".equals(kind)){
   paint.setColor(0xffefad42);paint.setAlpha(alpha);canvas.drawCircle(12,12,9.4f,paint);
   paint.clearShadowLayer();paint.setColor(0xff312315);paint.setAlpha(alpha);
   line(canvas,9,9,15,15,2.2f);line(canvas,15,9,9,15,2.2f);
  }
  else {boolean heart="heart".equals(kind);Path shape=heart?HEART:STAR;paint.setColor(selected?(heart?(thumbnail?0xffff382e:0xffa32620):0xffe9a530):0xff242424);paint.setAlpha(alpha);canvas.drawPath(shape,paint);paint.clearShadowLayer();paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(thumbnail||selected?.65f:1.15f);paint.setColor(selected?(heart?0x773b110c:0x88634b18):(thumbnail?0xff555555:0xffb6c1cc));paint.setAlpha(alpha);canvas.drawPath(shape,paint);}
  canvas.restoreToCount(save);
 }
 private void line(Canvas canvas,float x1,float y1,float x2,float y2,float width){
  paint.setStrokeWidth(width);paint.setStrokeCap(Paint.Cap.ROUND);
  canvas.drawLine(x1,y1,x2,y2,paint);
 }
 public void setAlpha(int value){alpha=value;invalidateSelf();}public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);}public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
