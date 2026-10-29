package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/** Small crop/rotate editor. Originals are never overwritten. */
public class EditorActivity extends BaseGalleryActivity {
    Models.MediaItem media;ImageView preview;CropOverlay crop;Bitmap overview;int sourceWidth,sourceHeight,angle;
    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);media=AppDatabase.get(this).getMedia(getIntent().getLongExtra("id",0));if(media==null||media.video){finish();return;}
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(getColor(R.color.ink));root.setFitsSystemWindows(true);
        root.addView(Ui.toolbar(this,"裁剪与旋转","预览",this::render));Ui.blueChrome(this,root);TextView hint=Ui.muted(this,"拖动边角调整裁剪范围，保存时另存副本");hint.setPadding(Ui.dp(this,16),Ui.dp(this,12),Ui.dp(this,16),Ui.dp(this,12));root.addView(hint);
        FrameLayout frame=new FrameLayout(this);preview=new ImageView(this);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);crop=new CropOverlay(this);
        frame.addView(preview,new FrameLayout.LayoutParams(-1,-1));frame.addView(crop,new FrameLayout.LayoutParams(-1,-1));root.addView(frame,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout buttons=new LinearLayout(this);
        add(buttons,"全部",()->{crop.selection.set(0,0,1,1);crop.invalidate();});
        add(buttons,"正方形",()->{if(sourceWidth==0)return;float aspect=(float)sourceWidth/sourceHeight;if(aspect>1)crop.selection.set((1-1/aspect)/2,0,(1+1/aspect)/2,1);else crop.selection.set(0,(1-aspect)/2,1,(1+aspect)/2);crop.invalidate();});
        add(buttons,"旋转",()->{angle=(angle+90)%360;Ui.toast(this,"输出将旋转 "+angle+"°");});
        add(buttons,"预览",this::render);add(buttons,"返回",this::finish);root.addView(buttons);setContentView(root);
        TaskUi.load(this,"读取图片",()->ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(),Uri.parse(media.uri)),(decoder,info,source)->{
            sourceWidth=info.getSize().getWidth();sourceHeight=info.getSize().getHeight();float scale=Math.min(1,1600f/Math.max(sourceWidth,sourceHeight));
            decoder.setTargetSize(Math.max(1,Math.round(sourceWidth*scale)),Math.max(1,Math.round(sourceHeight*scale)));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        }),bitmap->{overview=bitmap;preview.setImageBitmap(bitmap);crop.invalidate();});
    }
    void add(LinearLayout bar,String text,Runnable action){Button b=Ui.button(this,text);bar.addView(b,new LinearLayout.LayoutParams(0,Ui.dp(this,48),1));b.setOnClickListener(v->action.run());}
    void render(){
        if(overview==null)return;RectF selected=new RectF(crop.selection);int rotate=angle;
        TaskUi.load(this,"生成副本预览",()->{
            int x=Math.round(selected.left*sourceWidth),y=Math.round(selected.top*sourceHeight);
            int w=Math.max(1,Math.round(selected.width()*sourceWidth)),h=Math.max(1,Math.round(selected.height()*sourceHeight));
            float scale=Math.min(1,(float)Math.sqrt(8_000_000.0/((long)w*h)));
            Bitmap bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(),Uri.parse(media.uri)),(decoder,info,source)->{
                int tw=Math.max(1,Math.round(sourceWidth*scale)),th=Math.max(1,Math.round(sourceHeight*scale));decoder.setTargetSize(tw,th);
                int left=Math.min(tw-1,Math.round(x*scale)),top=Math.min(th-1,Math.round(y*scale));
                decoder.setCrop(new Rect(left,top,Math.min(tw,left+Math.max(1,Math.round(w*scale))),Math.min(th,top+Math.max(1,Math.round(h*scale)))));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
            if(rotate!=0){Matrix m=new Matrix();m.postRotate(rotate);Bitmap out=Bitmap.createBitmap(bitmap,0,0,bitmap.getWidth(),bitmap.getHeight(),m,true);if(out!=bitmap)bitmap.recycle();bitmap=out;}
            return bitmap;
        },bitmap->{
            ImageView image=new ImageView(this);image.setAdjustViewBounds(true);image.setMaxHeight(Ui.dp(this,360));image.setImageBitmap(bitmap);
            new AlertDialog.Builder(this).setTitle("输出 "+bitmap.getWidth()+" × "+bitmap.getHeight()).setView(image)
                .setMessage("原图保持不变。此轻量编辑器输出最多 800 万像素；标签、评分和收藏复制到新 XMP。")
                .setPositiveButton("保存副本",(d,n)->save(bitmap)).setNegativeButton("返回修改",(d,n)->bitmap.recycle()).show();
        });
    }
    void save(Bitmap bitmap){
        TaskUi.run(this,"保存副本",p->{
            StorageAccess storage=new StorageAccess(this);StorageAccess.Ref dir=storage.directory(media);
            String name=SidecarManager.baseName(media.name)+".edited-"+System.currentTimeMillis()+".png";new FileOperations(this).requireUnique(storage.list(dir),name);
            StorageAccess.Ref image=storage.create(dir,name,"image/png"),sidecar=null;boolean recorded=false;
            try{
                try(OutputStream out=image.file==null?getContentResolver().openOutputStream(image.uri,"rwt"):new FileOutputStream(image.file)){
                    if(out==null||!bitmap.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException("图片编码失败");
                }
                byte[] old=null;StorageAccess.Ref original=StorageAccess.named(storage.list(dir),SidecarManager.baseName(media.name)+".xmp");
                if(original!=null)old=storage.read(original,16*1024*1024);
                List<String> tags=new ArrayList<>();for(Models.Tag t:AppDatabase.get(this).getTagsForMedia(media.id))tags.add(t.name);
                byte[] data=XmpCodec.write(old,tags,media.rating,media.favorite);
                sidecar=storage.save(dir,SidecarManager.baseName(name)+".xmp",null,data);
                Models.MediaItem next=new FileOperations(this).location(media,dir,image,name);next.width=bitmap.getWidth();next.height=bitmap.getHeight();
                next.dateAdded=System.currentTimeMillis();next.dateModified=next.dateAdded;
                try(InputStream in=image.file==null?getContentResolver().openInputStream(image.uri):new FileInputStream(image.file)){long size=0;byte[] bytes=new byte[65536];int n;while((n=in.read(bytes))!=-1)size+=n;next.size=size;}
                next.id=AppDatabase.get(this).upsertMedia(next);recorded=true;new SidecarManager(this,AppDatabase.get(this)).importSidecar(next,true);
                return "已保存 "+name;
            }catch(Exception e){if(!recorded){storage.delete(image);if(sidecar!=null)storage.delete(sidecar);}throw e;}
            finally{bitmap.recycle();}
        },null);
    }
    class CropOverlay extends View {
        final RectF selection=new RectF(0,0,1,1);final Paint paint=new Paint(3);RectF imageRect=new RectF();
        float startX,startY;RectF before;int corner;
        CropOverlay(android.content.Context c){super(c);}
        @Override protected void onDraw(Canvas canvas){
            if(overview==null)return;float scale=Math.min((float)getWidth()/overview.getWidth(),(float)getHeight()/overview.getHeight());
            float w=overview.getWidth()*scale,h=overview.getHeight()*scale;imageRect.set((getWidth()-w)/2,(getHeight()-h)/2,(getWidth()+w)/2,(getHeight()+h)/2);
            RectF box=box();paint.setStyle(Paint.Style.STROKE);paint.setColor(0xffffffff);paint.setStrokeWidth(3);canvas.drawRect(box,paint);
            paint.setStyle(Paint.Style.FILL);for(float x:new float[]{box.left,box.right})for(float y:new float[]{box.top,box.bottom})canvas.drawCircle(x,y,10,paint);
        }
        RectF box(){return new RectF(imageRect.left+selection.left*imageRect.width(),imageRect.top+selection.top*imageRect.height(),imageRect.left+selection.right*imageRect.width(),imageRect.top+selection.bottom*imageRect.height());}
        @Override public boolean onTouchEvent(MotionEvent e){
            if(imageRect.isEmpty())return false;
            if(e.getActionMasked()==MotionEvent.ACTION_DOWN){
                startX=e.getX();startY=e.getY();before=new RectF(selection);RectF b=box();corner=0;
                if(Math.abs(startX-b.left)<64&&Math.abs(startY-b.top)<64)corner=1;
                else if(Math.abs(startX-b.right)<64&&Math.abs(startY-b.top)<64)corner=2;
                else if(Math.abs(startX-b.left)<64&&Math.abs(startY-b.bottom)<64)corner=3;
                else if(Math.abs(startX-b.right)<64&&Math.abs(startY-b.bottom)<64)corner=4;
            }else if(e.getActionMasked()==MotionEvent.ACTION_MOVE){
                float dx=(e.getX()-startX)/imageRect.width(),dy=(e.getY()-startY)/imageRect.height();selection.set(before);
                if(corner==0){dx=Math.max(-before.left,Math.min(1-before.right,dx));dy=Math.max(-before.top,Math.min(1-before.bottom,dy));selection.offset(dx,dy);}
                else{
                    if(corner==1||corner==3)selection.left=Math.max(0,Math.min(before.right-.02f,before.left+dx));else selection.right=Math.min(1,Math.max(before.left+.02f,before.right+dx));
                    if(corner==1||corner==2)selection.top=Math.max(0,Math.min(before.bottom-.02f,before.top+dy));else selection.bottom=Math.min(1,Math.max(before.top+.02f,before.bottom+dy));
                }invalidate();
            }return true;
        }
    }
    @Override protected void onDestroy(){if(overview!=null)overview.recycle();super.onDestroy();}
}
