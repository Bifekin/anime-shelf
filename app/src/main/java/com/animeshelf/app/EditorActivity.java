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
    private record EditorSource(Bitmap bitmap,int width,int height,String proof){}
    private String sourceProof;
    private long libraryEpoch;
    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);media=AppDatabase.get(this).getMedia(getIntent().getLongExtra("id",0));if(media==null||media.video){finish();return;}
        libraryEpoch=FileJobs.epoch(this);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(getColor(R.color.ink));root.setFitsSystemWindows(true);
        root.addView(Ui.toolbar(this,"裁剪与旋转","预览",this::render));Ui.blueChrome(this,root);TextView hint=Ui.muted(this,"拖动边角调整裁剪范围，保存时另存副本");hint.setPadding(Ui.dp(this,16),Ui.dp(this,12),Ui.dp(this,16),Ui.dp(this,12));root.addView(hint);
        FrameLayout frame=new FrameLayout(this);preview=new ImageView(this);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);crop=new CropOverlay(this);
        frame.addView(preview,new FrameLayout.LayoutParams(-1,-1));frame.addView(crop,new FrameLayout.LayoutParams(-1,-1));root.addView(frame,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout buttons=new LinearLayout(this);
        add(buttons,"全部",()->{crop.selection.set(0,0,1,1);crop.invalidate();});
        add(buttons,"正方形",()->{if(sourceWidth==0)return;float aspect=(float)sourceWidth/sourceHeight;if(aspect>1)crop.selection.set((1-1/aspect)/2,0,(1+1/aspect)/2,1);else crop.selection.set(0,(1-aspect)/2,1,(1+aspect)/2);crop.invalidate();});
        add(buttons,"旋转",()->{angle=(angle+90)%360;Ui.toast(this,"输出将旋转 "+angle+"°");});
        add(buttons,"预览",this::render);add(buttons,"返回",this::finish);root.addView(buttons);setContentView(root);
        TaskUi.load(this,"读取图片",()->{
            FileOperations files=new FileOperations(getApplicationContext());
            String proof=files.sourceSnapshot(media).toString();
            int[] dimensions=new int[2];
            Bitmap decoded=ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(),Uri.parse(media.uri)),(decoder,info,source)->{
                dimensions[0]=info.getSize().getWidth();
                dimensions[1]=info.getSize().getHeight();
                float scale=Math.min(1,1600f/Math.max(dimensions[0],dimensions[1]));
                decoder.setTargetSize(Math.max(1,Math.round(dimensions[0]*scale)),Math.max(1,Math.round(dimensions[1]*scale)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
            try{
                files.requireSourceSnapshot(media,proof);
                return new EditorSource(decoded,dimensions[0],dimensions[1],proof);
            }catch(Exception error){decoded.recycle();throw error;}
        },result->{
            overview=result.bitmap();
            sourceWidth=result.width();
            sourceHeight=result.height();
            sourceProof=result.proof();
            preview.setImageBitmap(overview);
            crop.invalidate();
        });
    }
    void add(LinearLayout bar,String text,Runnable action){Button b=Ui.button(this,text);bar.addView(b,new LinearLayout.LayoutParams(0,Ui.dp(this,48),1));b.setOnClickListener(v->action.run());}
    void render(){
        if(overview==null)return;RectF selected=new RectF(crop.selection);int rotate=angle;
        TaskUi.load(this,"生成副本预览",()->{
            new FileOperations(getApplicationContext()).requireSourceSnapshot(media,sourceProof);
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
            boolean[] saving={false};
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("输出 "+bitmap.getWidth()+" × "+bitmap.getHeight()).setView(image)
                .setMessage((media.hidden?"新副本对外可见，原图保持隐藏。":"原图保持不变。")
                        +"输出最多 800 万像素，标签、评分和收藏复制到新 XMP。")
                .setPositiveButton("保存副本",(d,n)->{saving[0]=true;save(bitmap);}).setNegativeButton("返回修改",null).create();
            dialog.setOnDismissListener(d->{image.setImageDrawable(null);if(!saving[0])bitmap.recycle();});
            dialog.show();
        });
    }
    void save(Bitmap bitmap){
        Context app=getApplicationContext();
        TaskUi.run(this,"保存副本",progress->{
            try{
                Models.MediaItem copy=saveCopy(app,media,libraryEpoch,sourceProof,bitmap,progress);
                app.sendBroadcast(new Intent(app.getPackageName()+".FILES_CHANGED").setPackage(app.getPackageName()));
                return "已保存 "+copy.name;
            }finally{bitmap.recycle();}
        },null);
    }

    static Models.MediaItem saveCopy(Context context,Models.MediaItem original,long epoch,String proof,Bitmap bitmap,
                                     TaskUi.Progress progress)throws Exception{
        synchronized(SidecarManager.LOCK){
            progress.check();
            AppDatabase db=AppDatabase.get(context);
            Models.MediaItem current=db.getMedia(original.id);
            if(epoch!=FileJobs.epoch(context)||current==null||db.mediaState(original.id)!=0||current.offline
                    ||!Objects.equals(current.uri,original.uri)||!Objects.equals(current.path,original.path))
                throw new IOException("源图片位置或图库已变化，请重新打开图片");
            FileOperations files=new FileOperations(context);
            files.requireSourceSnapshot(current,proof);

            StorageAccess storage=new StorageAccess(context);
            if(com.animeshelf.app.hidden.HiddenStore.protects(db.getReadableDatabase(),current.id))
                throw new IOException("图片的隐藏操作尚未完成");
            StorageAccess.Ref dir;
            if(current.hidden){
                File target=new com.animeshelf.app.hidden.HiddenRepository(db).originalDirectory(current);
                if(!target.isDirectory()&&!target.mkdirs())throw new IOException("无法创建原文件夹");
                dir=new StorageAccess.Ref(null,target);
            }else dir=storage.writableDirectory(current);
            Map<String,StorageAccess.Ref> members=storage.list(dir);
            String stem=SidecarManager.baseName(current.name);
            StorageAccess.Ref existing=new SidecarManager(context,db).findSidecar(current);
            byte[] previous=existing==null?null:storage.read(existing,16*1024*1024);
            List<String> tags=new ArrayList<>();
            for(Models.Tag tag:db.getTagsForMedia(current.id))tags.add(tag.name);
            byte[] metadata=XmpCodec.write(previous,tags,current.rating,current.favorite);

            long now=System.currentTimeMillis();
            String name=stem+".edited-"+now+".png",sidecarName=SidecarManager.baseName(name)+".xmp";
            files.requireUnique(members,name);
            files.requireUnique(members,sidecarName);
            progress.check();
            StorageAccess.Ref image=storage.create(dir,name,"image/png"),sidecar=null;
            try{
                OutputStream output=image.file==null?context.getContentResolver().openOutputStream(image.uri,"rwt"):new FileOutputStream(image.file);
                if(output==null)throw new IOException("无法写入图片");
                CountedOutput counted=new CountedOutput(output);
                try(counted){
                    if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,counted)||counted.bytes==0)
                        throw new IOException("图片编码失败");
                }
                progress.check();
                sidecar=storage.save(dir,sidecarName,null,metadata);
                progress.check();
                files.requireSourceSnapshot(current,proof);

                Models.MediaItem next=files.location(current,dir,image,name);
                next.mime="image/png";
                next.width=bitmap.getWidth();
                next.height=bitmap.getHeight();
                next.dateAdded=now;
                next.dateModified=image.modified()>0?image.modified():now;
                next.size=counted.bytes;
                android.database.sqlite.SQLiteDatabase sql=db.getWritableDatabase();
                sql.beginTransaction();
                try{
                    next.id=db.upsertMedia(next);
                    if(!new SidecarManager(context,db).importSidecar(next,true))
                        throw new IOException("无法写入副本标注");
                    sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
                return next;
            }catch(Exception error){
                if(sidecar!=null)removeCopyMember(storage,sidecar,error);
                removeCopyMember(storage,image,error);
                throw error;
            }
        }
    }

    private static void removeCopyMember(StorageAccess storage,StorageAccess.Ref ref,Exception failure){
        try{storage.delete(ref);}
        catch(Exception cleanup){failure.addSuppressed(cleanup);}
    }

    private static final class CountedOutput extends FilterOutputStream {
        long bytes;
        CountedOutput(OutputStream out){super(out);}
        @Override public void write(int value)throws IOException{out.write(value);bytes++;}
        @Override public void write(byte[] buffer,int offset,int count)throws IOException{
            out.write(buffer,offset,count);
            bytes+=count;
        }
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
