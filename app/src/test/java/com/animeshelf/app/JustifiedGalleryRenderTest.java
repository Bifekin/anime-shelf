package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import com.animeshelf.app.grid.MediaRecyclerView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="zh-rCN-w390dp-h820dp-night-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class JustifiedGalleryRenderTest {
    private static final int[][] SHAPES = {
            {3,4},{5,3},{1,1},{2,3},{16,9},{4,5},{3,2},{1,2},{0,0},{12,1},{1,12},{4,3}
    };

    // A small set of synthetic posters. Vary the horizon and skyline to make unintended crops visible.
    private static Bitmap poster(int index, int w, int h) {
        if (w==0 || h==0) w=h=1;
        float scale=220f/Math.max(w,h);
        int width=Math.round(w*scale), height=Math.round(h*scale);
        var bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        int[][] skies={{0xff485eaa,0xffffa789},{0xff207495,0xffb7ecd6},
                {0xff312d61,0xffb990dd},{0xffc55a6f,0xffffcf82},{0xff183161,0xff71adcf}};
        int[] sky=skies[index%skies.length];
        var canvas=new Canvas(bitmap);
        var p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0,0,width*.22f,height*.8f,sky[0],sky[1],Shader.TileMode.CLAMP));
        canvas.drawRect(0,0,width,height,p);
        p.setShader(null);
        float x=width*(.25f+.17f*(index%4)), y=height*(.27f+.09f*(index%3));
        float radius=Math.min(width,height)*.13f;
        p.setColor(0x22fff6d6);
        canvas.drawCircle(x,y,radius*1.45f,p);
        p.setColor(0xfffff3cf);
        canvas.drawCircle(x,y,radius,p);
        for(int layer=0;layer<3;layer++) {
            var ridge=new Path();
            ridge.moveTo(0,height);
            for(int k=0;k<=14;k++) {
                double edge=.52+layer*.13+.09*Math.sin(k*.62+index+layer*3)+.03*Math.cos(k*2.5+index);
                ridge.lineTo(k*width/14f,(float)(height*edge));
            }
            ridge.lineTo(width,height);
            ridge.close();
            p.setColor(layer==0?0x8054568d:layer==1?0xb3224d68:0xff162b48);
            canvas.drawPath(ridge,p);
        }
        return bitmap;
    }

    static List<Models.MediaItem> sample(Activity host,int count) {
        var rows=new ArrayList<Models.MediaItem>();
        for(int i=0;i<count;i++) {
            int id=i%SHAPES.length;
            var m=new Models.MediaItem();
            m.id=i+1;
            m.uri="content://justified-preview/"+id;
            m.name=(id==0?"山海之间_海风与薄暮_长文件名_差分":"月色")+m.id+(id==4?".mp4":".png");
            m.width=SHAPES[id][0]*300;
            m.height=SHAPES[id][1]*300;
            m.video=id==4;
            m.favorite=id%3==0;
            m.hasTags=id%3==1;
            m.rating=5-id%4;
            m.dateModified=1798416000000L-id/6*86400000L;
            m.size=894321;
            if(i<SHAPES.length) {
                Bitmap bitmap=poster(id,m.width,m.height);
                for(int size:new int[]{200,320,512})
                    ThumbnailLoader.get(host).memory.put(
                            ThumbnailLoader.key(m.uri,size,ThumbnailLoader.mediaVersion(m),m.video),bitmap);
            }
            rows.add(m);
        }
        return rows;
    }

    private static MediaRecyclerView grid(Activity host,List<Models.MediaItem> rows,int gap,int dp,boolean grouped) {
        host.getSharedPreferences("display",0).edit().clear()
                .putString(GalleryTone.PREF,grouped?"fstop":"original")
                .putString(GalleryPalette.PREF,grouped?"graphite":"jade").commit();
        Ui.prepare(host);
        new MediaPresentation("justified",3,false,false,gap,grouped).save(host);
        MediaPresentation.saveGalleryHeight(host,dp);
        var view=new MediaRecyclerView(host);
        view.setBackgroundColor(GalleryTone.of(host).page);
        view.setItemAnimator(null);
        // Install the expansion capability before the Activity can bind its first frame.
        if (grouped) view.recyclerAdapter().setOnStackClick(item -> {});
        var data=new MediaAdapter(host);
        data.setItems(rows);
        view.setMediaAdapter(data);
        var q=new LibraryQuery();
        q.grouping=grouped?"day":"none";
        q.sort="modified";
        view.configure(q);
        host.setContentView(view);
        assertEquals("justified",view.layoutMode());
        return view;
    }

    private static void layout(MediaRecyclerView grid, int width, int height) {
        GalleryInteractionTest.layout(grid,width,height);
        GalleryInteractionTest.layout(grid,width,height);
    }

    private static void capture(MediaRecyclerView grid,String name) throws Exception {
        var bitmap=Bitmap.createBitmap(grid.getWidth(),grid.getHeight(),Bitmap.Config.ARGB_8888);
        try {
            grid.draw(new Canvas(bitmap));
            File dir=new File("build/reports/gallery355");
            assertTrue(dir.isDirectory()||dir.mkdirs());
            try(var out=new FileOutputStream(new File(dir,"justified-"+name+".png"))) {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
            }
        } finally { bitmap.recycle(); }
    }

    /** Inspect independent RecyclerView children in reading order, including partially visible rows. */
    private static void check(MediaRecyclerView grid,int gap,boolean varying) {
        boolean mixed=false;
        View previous=null;
        int last=-1;
        for(int pos=grid.firstVisibleAdapterPosition();pos<=grid.lastVisibleAdapterPosition();pos++) {
            View child=grid.gridLayoutManager().findViewByPosition(pos);
            assertNotNull("Missing tile "+pos,child);
            assertTrue(child.getWidth()>0&&child.getHeight()>0);
            assertTrue(child.getLeft()>=0&&child.getRight()<=grid.getWidth());
            var entry=grid.recyclerAdapter().getItem(pos);
            if(entry.isMedia()) {
                if(last>=0)assertEquals(last+1,entry.mediaIndex);
                last=entry.mediaIndex;
                assertEquals(entry.media.id,child.getTag());
                ImageView image=child.findViewById(R.id.image);
                assertEquals(ImageView.ScaleType.FIT_CENTER,image.getScaleType());
                assertTrue("Missing cached poster "+pos,image.getDrawable() instanceof BitmapDrawable);
                var expected=ThumbnailLoader.get(grid.getContext()).memory.get(ThumbnailLoader.key(
                        entry.media.uri,200,ThumbnailLoader.mediaVersion(entry.media),entry.media.video));
                assertSame(expected,((BitmapDrawable)image.getDrawable()).getBitmap());
            } else {
                assertEquals(grid.getWidth()-grid.getPaddingLeft()-grid.getPaddingRight(),child.getWidth());
            }
            if(previous!=null) {
                if(previous.getTop()==child.getTop()) {
                    assertEquals(previous.getHeight(),child.getHeight());
                    assertTrue(previous.getRight()<=child.getLeft());
                    assertEquals(gap,child.getLeft()-previous.getRight(),1);
                    mixed|=Math.abs(previous.getWidth()-child.getWidth())>4;
                } else {
                    assertTrue(previous.getBottom()<=child.getTop());
                    assertEquals(gap,child.getTop()-previous.getBottom(),1);
                }
            }
            previous=child;
        }
        assertTrue(last>=0);
        if(varying)assertTrue("Expected distinct image widths within a row",mixed);
    }

    @Test public void lookaheadReadsTheSameBucketAsTheFinalTile()throws Exception{
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();
            var loader=ThumbnailLoader.get(a);
            for(int dp:new int[]{100,148}){
                var data=sample(a,96);
                for(int i=42;i<60;i++){
                    var m=data.get(i);
                    var file=new File(a.getFilesDir(),"poster-"+dp+"-"+i+".png");
                    var art=poster(i%SHAPES.length,m.width,m.height);
                    try(var output=new FileOutputStream(file)){
                        assertTrue(art.compress(Bitmap.CompressFormat.PNG,100,output));
                    }finally{art.recycle();}
                    m.uri=android.net.Uri.fromFile(file).toString();m.video=false;
                }
                var grid=grid(a,data,2,dp,true);
                layout(grid,360,540);
                assertTrue(grid.lastMediaPosition()<42);
                grid.prefetchMediaRange(42,60);
                long until=System.nanoTime()+10_000_000_000L;
                while(System.nanoTime()<until){
                    synchronized(loader.requests){
                        if(loader.requests.isEmpty())break;
                    }
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                    Thread.sleep(5);
                }
                int hits=0,baseline=0;
                var adapter=grid.recyclerAdapter();
                for(int p=0;p<adapter.getItemCount();p++){
                    var item=adapter.getItem(p);
                    if(!item.isMedia()||item.mediaIndex<42||item.mediaIndex>=60)continue;
                    int bind=ReflectionHelpers.callInstanceMethod(adapter,"thumbnailBucket",
                            ReflectionHelpers.ClassParameter.from(int.class,p));
                    if(bind==MediaAdapter.thumbBucket(grid.thumbnailSide()))baseline++;
                    if(loader.peek(item.media,bind)!=null)hits++;
                }
                System.out.println("prefetch dp="+dp+" rows=18 uniformMatches="+baseline+" actualHits="+hits);
                assertEquals(18,hits);
            }
        }
    }
    @Test public void mixedPostersKeepIdentityAcrossFarSeekAndReversal() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var data=sample(host.get(),245);
            var view=grid(host.get(),data,2,148,false);
            layout(view,390,710);
            check(view,2,true);
            capture(view,"mixed");
            view.scrollToMedia(122,false,false);
            layout(view,390,710);
            assertTrue(view.firstMediaPosition()<=122&&view.lastMediaPosition()>=122);
            check(view,2,false);
            view.scrollToMedia(244,false,true);
            layout(view,390,710);
            assertEquals(244,view.lastMediaPosition());
            check(view,2,false);
            capture(view,"end");
            for(int dy:new int[]{-460,-220,250,-320}) {
                view.scrollBy(0,dy);
                layout(view,390,710);
                check(view,2,false);
            }
            view.scrollToMedia(0,true,false);
            layout(view,390,710);
            assertEquals(0,view.firstMediaPosition());
            check(view,2,true);
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h710dp-night-mdpi",fontScale=1.3f)
    public void groupedStacksRemainInteractiveWithSelectionAndBottomText() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var all=sample(host.get(),24);
            var base=new ArrayList<>(all);
            base.subList(1,3).clear();
            var cover=all.get(0);
            for(var item:all.subList(0,3))item.stackId=77;
            cover.stackVisibleCount=3;
            var view=grid(host.get(),base,4,100,true);
            var actions=new ArrayList<Long>();
            view.recyclerAdapter().setOnStackClick(item->actions.add(item.id));
            view.recyclerAdapter().setOnStackOpen(actions::add);
            layout(view,320,640);
            check(view,4,true);
            View tile=view.findViewWithTag(cover.id);
            View hit=ReflectionHelpers.getField(view.getChildViewHolder(tile),"stackBadgeHit");
            assertTrue(hit.performLongClick());
            assertTrue(hit.performClick());
            assertEquals(List.of(77L,cover.id),actions);
            capture(view,"folded");
            view.setInlineStacks(base,Map.of(77L,all.subList(0,3)));
            var bridge=view.mediaAdapter();
            bridge.setItems(all);
            bridge.setSelectionMode(true);
            bridge.toggle(2);
            layout(view,320,640);
            check(view,4,true);
            tile=view.findViewWithTag(cover.id);
            assertNotNull(tile.getForeground());
            assertEquals(View.VISIBLE,view.findViewWithTag(2L).findViewById(R.id.selectionOverlay).getVisibility());
            TextView caption=tile.findViewById(R.id.mediaFilename);
            View rating=tile.findViewById(R.id.badgeRating);
            assertEquals(View.VISIBLE,caption.getVisibility());
            assertEquals(View.VISIBLE,rating.getVisibility());
            assertEquals(tile.getHeight(),caption.getBottom());
            assertTrue(rating.getBottom()<=caption.getTop());
            capture(view,"expanded");
            MediaPresentation.saveGalleryHeight(host.get(),208);
            view.refreshPresentation();
            layout(view,320,640);
            assertEquals(Set.of(2L),bridge.getSelected());
            check(view,4,false);
            tile=view.findViewWithTag(cover.id);
            var holder=view.getChildViewHolder(tile);
            TextView badge=ReflectionHelpers.getField(holder,"stackBadge");
            assertEquals("−",badge.getText().toString());
            View collapse=ReflectionHelpers.getField(holder,"stackBadgeHit");
            assertTrue(collapse.performClick());
            assertEquals(List.of(77L,cover.id,cover.id),actions);
        }
    }

    @Test @Config(qualifiers="zh-rCN-w840dp-h480dp-land-notnight-mdpi")
    public void wideGalleryKeepsZeroGapAndGridColumnPreference() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var view=grid(host.get(),sample(host.get(),36),0,208,false);
            layout(view,840,452);
            check(view,0,true);
            capture(view,"wide");
            MediaPresentation.saveGalleryHeight(host.get(),280);
            view.refreshPresentation();
            layout(view,840,452);
            check(view,0,true);
            assertEquals(3,MediaPresentation.read(host.get()).columns());
        }
    }
}
