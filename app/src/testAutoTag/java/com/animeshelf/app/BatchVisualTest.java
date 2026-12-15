package com.animeshelf.app;

import android.app.Dialog;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.net.Uri;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import com.animeshelf.app.imagesearch.SimilarImageClusters;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-mdpi")
public class BatchVisualTest {
    private BatchStore store;
    private File dir;
    @Before public void setup()throws Exception{
        Assume.assumeTrue(BuildConfig.IMAGE_SEARCH);
        new ActivitySmokeTest().setup();
        store=new BatchStore(RuntimeEnvironment.getApplication());
        store.sql.execSQL("INSERT INTO similar_image_state VALUES(1,'visual',4)");
        dir=new File(store.context.getFilesDir(),UUID.randomUUID().toString());
        assertTrue(dir.mkdir());
    }
    private long image(String name,Bitmap image,int quality,long leader)throws Exception{
        File file=new File(dir,name);
        try(FileOutputStream out=new FileOutputStream(file)){
            if(name.endsWith(".png")){
                ByteArrayOutputStream encoded=new ByteArrayOutputStream();
                assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,encoded));
                byte[] png=encoded.toByteArray();
                DataOutputStream chunks=new DataOutputStream(out);
                chunks.write(png,0,33);
                byte[] metadata=("tEXtparameters\0lighthouse https://danbooru.donmai.us/posts/7654321\n"
                        +"Negative prompt: blurry\nSteps: 20, Sampler: Euler, Seed: 123, Size: 768x768").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
                var crc=new java.util.zip.CRC32();crc.update(metadata);
                chunks.writeInt(metadata.length-4);chunks.write(metadata);chunks.writeInt((int)crc.getValue());
                chunks.write(png,33,png.length-33);
            }else assertTrue(image.compress(Bitmap.CompressFormat.JPEG,quality,out));
        }
        var m=new Models.MediaItem();
        m.name=name;m.uri=Uri.fromFile(file).toString();m.path=file.getPath();m.relativePath="Art/";
        m.width=image.getWidth();m.height=image.getHeight();m.mime=name.endsWith(".png")?"image/png":"image/jpeg";
        m.size=file.length();m.dateModified=file.lastModified();
        long id=store.db.upsertMedia(m);
        store.sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,sscd)"
                +" SELECT id,?,uri,size,date_modified,width,height,?,X'00',zeroblob(?) FROM media WHERE id=?",
                new Object[]{ImageSearchIndex.VERSION,StorageAccess.hash(java.nio.file.Files.readAllBytes(file.toPath())),ImageSearchIndex.SSCD_DIMS,id});
        store.sql.execSQL("INSERT INTO similar_image_members VALUES('visual',?,?)",new Object[]{id,leader==0?id:leader});
        return id;
    }
    private long[] pair(String name,boolean reduced)throws Exception{
        Bitmap original=FrameReviewTest.scene(1);
        long high=image(name+"-原图.jpg",original,97,0);
        Bitmap resized=reduced?Bitmap.createScaledBitmap(original,384,384,true):original;
        long low=image(name+"-副本.jpg",resized,reduced?90:65,high);
        store.db.addTagToMedia(low,"旅行","MANUAL",1);
        store.db.setRating(low,5);
        if(resized!=original)resized.recycle();
        original.recycle();
        return new long[]{high,low};
    }
    private BatchRunner scan()throws Exception{
        String id=store.freeze(SimilarImageClusters.gridQuery(),null,null,"visual",true);
        var r=new BatchRunner(store,id,x->{});
        r.scan(false);
        return r;
    }
    @Test public void genericConfirmationNeverGrantsVisualAuthority()throws Exception{
        var ids=pair("海边",true);
        var r=scan();var g=store.group(r.batch,ids[0]);var p=new BatchPlan(g.plan());
        assertEquals(g.reason(),1,p.offers);assertEquals(0,p.chosen);assertEquals(0,p.trash);
        r.execute(store.get(r.batch));
        assertEquals("DONE",store.group(r.batch,ids[0]).state());
        assertEquals(0,store.db.mediaState(ids[1]));
        assertTrue(store.db.getTagsForMedia(ids[0]).isEmpty());
        assertTrue(store.db.getMedia(ids[0]).stackId>0);
    }
    @Test public void explicitMultiplePairsKeepHighAndArchiveSources()throws Exception{
        var a=pair("旅行",true);var b=pair("夜景",false);
        var runner=scan();
        for(var ids:List.of(a,b)){
            var g=store.group(runner.batch,ids[0]);var p=new BatchPlan(g.plan());
            assertEquals(g.reason(),1,p.offers);
            p.doc.getJSONArray("offers").getJSONObject(0).put("selected",true);
            p.calculate();assertEquals(List.of(ids[0]),p.survivors);
            store.save(g,p,"READY","");
        }
        assertEquals(2,android.database.DatabaseUtils.longForQuery(store.sql,
                "SELECT SUM(chosen) FROM review_group WHERE batch=?",new String[]{runner.batch}));
        runner.execute(store.get(runner.batch));
        for(var ids:List.of(a,b)){
            var g=store.group(runner.batch,ids[0]);
            assertEquals(g.reason(),"DONE",g.state());
            assertEquals(0,store.db.mediaState(ids[0]));
            assertEquals(1,store.db.mediaState(ids[1]));
            assertEquals(5,store.db.getMedia(ids[0]).rating);
            assertEquals(1,store.db.getTagsForMedia(ids[0]).size());
        }
    }
    @Test public void historicalUrlsAndPngParametersSurviveDonorPurge()throws Exception{
        Bitmap original=FrameReviewTest.scene(1);
        long keeper=image("master.jpg",original,97,0);
        long donor=image("112233445_p0_master1200.png",original,100,keeper);
        original.recycle();
        var r=scan();var g=store.group(r.batch,keeper);
        BatchPlan p=new BatchPlan(g.plan());
        p.manual(List.of(keeper,donor),keeper);
        store.save(g,p,"READY","");
        r.execute(store.get(r.batch));
        g=store.group(r.batch,keeper);
        assertEquals(g.reason(),"DONE",g.state());
        String task=BatchRunner.request(g,0);
        var jobs=FileJobs.get(store.context);
        String purge=jobs.create("PURGE",List.of(donor),null);
        jobs.run(purge,x->{});
        assertNull(store.db.getMedia(donor));
        jobs.deleteCompleted();
        var info=MergeArchive.verified(store.sql,task,keeper,donor);
        assertTrue(info.getString("ai").contains("lighthouse"));
        assertTrue(info.getJSONArray("sourceUrls").toString().contains("112233445"));
        assertTrue(info.getJSONArray("sourceUrls").toString().contains("7654321"));
    }
    @Test public void previewPhone()throws Exception{preview(390,844,"phone");}
    @Test @Config(qualifiers="zh-rCN-w640dp-h360dp-land-mdpi")
    public void previewLandscape()throws Exception{preview(640,360,"land");}
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-mdpi")
    public void previewLargeType()throws Exception{
        RuntimeEnvironment.setFontScale(1.4f);
        try{preview(320,640,"large");}finally{RuntimeEnvironment.setFontScale(1f);}
    }
    private static void draw(String key,View view,int w,int h)throws Exception{
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,view instanceof MediaGroupHeader?View.MeasureSpec.EXACTLY:View.MeasureSpec.AT_MOST));
        h=view.getMeasuredHeight();
        view.layout(0,0,w,h);
        view.getViewTreeObserver().dispatchOnPreDraw();
        String path=System.getProperty("batchScreens");
        if(path==null)return;
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);b.eraseColor(0xff969eac);view.draw(new Canvas(b));
        File file=new File(path,key+".png");file.getParentFile().mkdirs();
        try(var out=new FileOutputStream(file)){assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out));}
        b.recycle();
    }
    @Test @Config(qualifiers="zh-rCN-w360dp-h720dp-night-mdpi")
    public void previewDark()throws Exception{preview(360,720,"dark");}

    private static void checkDialogAction(Button action){
        var lp=(ViewGroup.MarginLayoutParams)action.getLayoutParams();
        assertTrue(action.getHeight()>=36);
        assertTrue(action.getHeight()+lp.topMargin+lp.bottomMargin>=48);
        View bar=(View)action.getParent();
        assertNotNull(bar.getTouchDelegate());
        assertTrue(action.getTop()>=bar.getPaddingTop());
        assertTrue(action.getBottom()<=bar.getHeight()-bar.getPaddingBottom());
    }

    private void preview(int w,int h,String key)throws Exception{
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            var filter=SimilarFilterSheet.show(host.get(),new ScrollView(host.get()),2,LibraryQuery.CROSS|LibraryQuery.NAMED,(mask,state)->{});
            var panel=filter.getWindow().getDecorView();
            draw(key+"-filters",panel,w,h);
            assertTrue(((RadioButton)ActivitySmokeTest.text(panel,"已堆叠")).isChecked());
            assertTrue(((CheckBox)ActivitySmokeTest.text(panel,"同名")).isChecked());
            checkDialogAction(filter.getButton(-1));
            filter.getButton(-3).performClick();
            assertFalse(((RadioButton)ActivitySmokeTest.text(panel,"已堆叠")).isChecked());
            filter.dismiss();
            var wb=new BatchWorkbench(host.get(),0,()->{});
            var progress=new BatchProgressView(new SearchStyle(host.get()));
            progress.render(new QuickStack.Progress(6200,10000,6180,20,126,18,""),false);
            var progressDialog=new GalleryDialogBuilder(host.get()).setTitle("批量堆叠")
                    .setView(progress.root).setNegativeButton("停止",null).show();
            new SearchStyle(host.get()).dialog(progressDialog);
            draw(key+"-progress",progressDialog.getWindow().getDecorView(),w,h);
            assertNotNull(ActivitySmokeTest.text(progress.root,"62%"));
            assertNotNull(ActivitySmokeTest.text(progress.root,key.equals("large")?"6200 / 10000 组":"已处理 6200 / 10000 组"));
            progress.render(new QuickStack.Progress(5,10,5,0,0,0,""),true);
            assertNotNull(ActivitySmokeTest.text(progress.root,"50%"));
            progressDialog.dismiss();
            for(var kind:QuickStack.Kind.values()){
                var dialog=wb.ask(new QuickStack.Prompt(kind,2,3,"Pictures/Illustration/作品集",true));
                var root=dialog.getWindow().getDecorView();
                draw(key+"-"+kind,root,w,h);
                var button=dialog.getButton(-1);
                String label=kind==QuickStack.Kind.COPIES?"本批后续同图沿用本次选择":"本批后续跨目录组也执行移动";
                CheckBox remember=(CheckBox)ActivitySmokeTest.text(root,label);
                assertNotNull(remember.getButtonDrawable());
                assertFalse(remember.isChecked());
                assertTrue(remember.getHeight()>=48);
                remember.performClick();
                assertTrue(remember.isChecked());
                remember.performClick();
                assertFalse(remember.isChecked());
                assertTrue(button.getWidth()<w*.55f);
                assertTrue(button.getWidth()>0);
                checkDialogAction(button);
                assertNotNull(ActivitySmokeTest.text(root,kind==QuickStack.Kind.COPIES?"仅堆叠":"跳过本组"));
                dialog.dismiss();
            }
            var header=new MediaGroupHeader(host.get());
            header.bind("第 128 组",6,"",7);
            header.review(true,false,0,6,null,v->{},v->{});
            draw(key+"-header",header,w,48);
            var stack=ActivitySmokeTest.text(header,"堆叠");
            var ignore=ActivitySmokeTest.text(header,"忽略");
            assertTrue(stack.getWidth()>=68&&stack.getHeight()==48);
            assertTrue(ignore.getLeft()-stack.getRight()>=8);
            assertTrue(((View)ignore.getParent()).getRight()<=w);
            header.setRestoreIgnored(true);
            draw(key+"-restore",header,w,48);
            assertNotNull(ActivitySmokeTest.text(header,"取消忽略"));
            assertTrue(((View)ignore.getParent()).getRight()<=w);
            header.review(false,false,0,0,null,null,null);
            assertEquals(34,header.getLayoutParams().height);
            wb.close();
        }
    }
}
