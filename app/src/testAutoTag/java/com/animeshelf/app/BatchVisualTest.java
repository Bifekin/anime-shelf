package com.animeshelf.app;

import android.app.Dialog;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.net.Uri;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import com.animeshelf.app.imagesearch.SimilarImageClusters;
import com.animeshelf.app.imagesearch.SimilarImagesActivity;
import org.robolectric.util.ReflectionHelpers;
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
    private static Bitmap scene(){
        Bitmap bitmap=Bitmap.createBitmap(768,768,Bitmap.Config.ARGB_8888);
        bitmap.setHasAlpha(false);
        Canvas c=new Canvas(bitmap);Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        c.drawColor(0xfff6f1ec);
        for(int k=0;k<22;k++){
            p.setColor(Color.rgb(60,78+k*6,119+k*4));
            c.drawCircle(390,368,340-k*14,p);
        }
        p.setColor(Color.BLACK);
        c.drawOval(255,298,325,332,p);c.drawOval(450,298,520,332,p);
        c.drawRoundRect(325,448,444,466,8,8,p);
        return bitmap;
    }
    private long[] pair(String name,boolean reduced)throws Exception{
        Bitmap original=scene();
        long high=image(name+"-原图.jpg",original,97,0);
        Bitmap resized=reduced?Bitmap.createScaledBitmap(original,384,384,true):original;
        long low=image(name+"-副本.jpg",resized,reduced?90:65,high);
        store.db.addTagToMedia(low,"旅行","MANUAL",1);
        store.db.setRating(low,5);
        if(resized!=original)resized.recycle();
        original.recycle();
        return new long[]{high,low};
    }
    @Test public void quickReviewNeverOffersToRecycleRecompressedOrResizedImages()throws Exception{
        var a=pair("旅行",true);var b=pair("夜景",false);
        var quick=new QuickStack(store,SimilarImageClusters.gridQuery(),"visual",null,null,p->{});
        assertNull(quick.advance(null));
        quick.finish(0);
        assertNull(quick.error);
        assertEquals(2,quick.stacked);
        assertEquals(0,quick.trashed);
        for(var ids:List.of(a,b)){
            assertEquals(0,store.db.mediaState(ids[0]));
            assertEquals(0,store.db.mediaState(ids[1]));
            assertTrue(store.db.getMedia(ids[0]).stackId>0);
            assertEquals(store.db.getMedia(ids[0]).stackId,store.db.getMedia(ids[1]).stackId);
        }
    }
    @Test public void genericConfirmationNeverGrantsVisualAuthority()throws Exception{
        var ids=pair("海边",true);
        var r=ConfirmedBatchFixture.create(store,"visual",null,true);
        var g=store.group(r.batch,ids[0]);var p=new BatchPlan(g.plan());
        assertTrue(p.units.isEmpty());assertEquals(0,p.trash);
        r.execute(store.get(r.batch));
        assertEquals("DONE",store.group(r.batch,ids[0]).state());
        assertEquals(0,store.db.mediaState(ids[1]));
        assertTrue(store.db.getTagsForMedia(ids[0]).isEmpty());
        assertTrue(store.db.getMedia(ids[0]).stackId>0);
    }
    @Test public void restoredVisualChoicesNeverAuthorizeDifferentBytes()throws Exception{
        var ids=pair("旅行",true);
        var runner=ConfirmedBatchFixture.create(store,"visual",null,true);
        var g=store.group(runner.batch,ids[0]);
        var historical=new org.json.JSONObject().put("keep",ids[0]).put("donor",ids[1]).put("selected",true);
        var plan=g.plan();
        assertThrows(IOException.class,()->new BatchPlan(plan.put("manualUnit",historical)));
        plan.remove("manualUnit");
        plan.put("offers",new org.json.JSONArray().put(historical));
        store.sql.execSQL("UPDATE review_group SET [plan]=? WHERE batch=?",new Object[]{plan.toString(),runner.batch});
        runner.execute(store.get(runner.batch));
        assertEquals("FAILED",store.group(runner.batch,ids[0]).state());
        assertEquals(0,store.db.mediaState(ids[0]));
        assertEquals(0,store.db.mediaState(ids[1]));
        assertTrue(store.db.getTagsForMedia(ids[0]).isEmpty());
        assertEquals(0,android.database.DatabaseUtils.longForQuery(store.sql,"SELECT COUNT(*) FROM review_action",null));
    }
    @Test public void historicalUrlsAndPngParametersSurviveDonorPurge()throws Exception{
        Bitmap original=scene();
        long keeper=image("master.png",original,100,0);
        long donor=image("112233445_p0_master1200.png",original,100,keeper);
        original.recycle();
        var r=ConfirmedBatchFixture.create(store,"visual",null,true);
        r.execute(store.get(r.batch));
        var g=store.group(r.batch,keeper);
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
    private static void checkFilterLabel(TextView label){
        assertNotNull(label);
        assertTrue(label.getText().toString(),label.getHeight()>=30&&label.getHeight()<=34);
        int textWidth=(int)Math.ceil(label.getPaint().measureText(label.getText().toString()));
        assertTrue(label.getText().toString(),label.getWidth()>=textWidth&&label.getWidth()<=textWidth+20);
        assertEquals(1,label.getLineCount());
        assertEquals(0,label.getLayout().getEllipsisCount(0));
    }

    private static void settle(SimilarImagesActivity screen)throws Exception{
        java.util.concurrent.ExecutorService reader=ReflectionHelpers.getField(screen,"reader");
        PagedGrid pager=ReflectionHelpers.getField(screen,"pager");
        for(int pass=0;pass<3;pass++){
            reader.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    @Test public void similarPageFilterAndSelectionUseCompactActions()throws Exception{
        pair("相似组",true);
        try(var host=Robolectric.buildActivity(SimilarImagesActivity.class).setup().visible()){
            var screen=host.get();
            settle(screen);
            Button filter=ReflectionHelpers.getField(screen,"crossFilter");
            View content=screen.findViewById(android.R.id.content);
            draw("home-pending",content,390,844);
            Button range=ReflectionHelpers.getField(screen,"range");
            assertTrue(range.performClick());
            var scopeDialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            var controls=scopeDialog.getWindow().getDecorView();
            assertTrue(ActivitySmokeTest.text(controls,"排除文件夹").performClick());
            draw("scope-exclude",controls,360,720);
            assertFalse(scopeDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled());
            scopeDialog.cancel();
            var label=range.getText();
            range.setText("排除一个很长很长的文件夹名称 ▾");
            draw("scope-narrow",content,320,700);
            assertTrue(range.getWidth()<=Ui.dp(screen,148));
            range.setText(label);
            draw("home-restored",content,390,844);
            checkFilterLabel(filter);
            assertTrue(filter.isSelected());
            assertTrue(filter.performLongClick());
            settle(screen);
            draw("home-all",content,390,844);
            assertFalse(filter.isSelected());
            checkFilterLabel(filter);
            assertTrue(ActivitySmokeTest.text(content,"快速整理").performClick());
            settle(screen);
            draw("home-quick",content,390,844);
            PagedGrid pager=ReflectionHelpers.getField(screen,"pager");
            pager.selectAll();
            settle(screen);
            View actions=ReflectionHelpers.getField(screen,"reviewActions");
            draw("home-selection",actions,actions.getWidth(),100);
            TextView stack=ReflectionHelpers.getField(screen,"stackSelected");
            TextView ignore=ReflectionHelpers.getField(screen,"ignoreSelected");
            assertEquals(34,stack.getHeight());
            assertEquals(34,ignore.getHeight());
        }
    }

    @Test @Config(qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
    public void previewLight()throws Exception{
        var prefs=store.context.getSharedPreferences("display",0);
        String previous=prefs.getString("theme",null);
        prefs.edit().putString("theme","light").commit();
        try{preview(390,844,"light");}
        finally{prefs.edit().putString("theme",previous).commit();}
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
            var scope=new StackScopePanel(host.get(),new ImageSearchIndex(AppDatabase.get(host.get())),q->fail("Unexpected apply"));
            scope.show(new LibraryQuery());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(180));
            ActivitySmokeTest.drain();
            android.app.AlertDialog range=ReflectionHelpers.getField(scope,"dialog");
            var attrs=range.getWindow().getAttributes();
            assertEquals(Gravity.CENTER,attrs.gravity);
            assertEquals(Math.min(w,560),attrs.width);
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT,attrs.height);
            draw(key+"-range",range.getWindow().getDecorView(),attrs.width,h);
            checkDialogAction(range.getButton(-1));
            scope.close();
            var filter=SimilarFilterSheet.show(host.get(),new ScrollView(host.get()),2,LibraryQuery.CROSS|LibraryQuery.NAMED,(mask,state)->{});
            assertEquals(Gravity.CENTER,filter.getWindow().getAttributes().gravity);
            assertEquals(attrs.width,filter.getWindow().getAttributes().width);
            var panel=filter.getWindow().getDecorView();
            draw(key+"-filters",panel,attrs.width,h);
            for(String name:new String[]{"全部","待处理","已堆叠","已忽略","新建堆叠","补充已有堆叠","仅跨目录","仅同目录","同名","完全同图"})
                checkFilterLabel((TextView)ActivitySmokeTest.text(panel,name));
            View named=ActivitySmokeTest.text(panel,"同名");
            View exact=ActivitySmokeTest.text(panel,"完全同图");
            assertEquals(named.getTop(),exact.getTop());
            assertTrue(exact.getLeft()-named.getRight()>=4);
            assertTrue(exact.getWidth()>named.getWidth());
            assertTrue(exact.getRight()<((View)exact.getParent()).getWidth());
            assertTrue(((RadioButton)ActivitySmokeTest.text(panel,"已堆叠")).isChecked());
            assertTrue(((CheckBox)named).isChecked());
            int before=named.getWidth();
            assertTrue(exact.performClick());
            draw(key+"-both",panel,attrs.width,h);
            assertTrue(((CheckBox)named).isChecked());
            assertTrue(((CheckBox)exact).isChecked());
            checkFilterLabel((TextView)exact);
            assertEquals(before,named.getWidth());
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
            var move=wb.ask(new QuickStack.Prompt(QuickStack.Kind.MOVE,0,3,"Pictures/Illustration/作品集",false,true));
            var movePanel=move.getWindow().getDecorView();
            draw(key+"-append-move",movePanel,w,h);
            assertNotNull(ActivitySmokeTest.text(movePanel,"将 3 张图片移到已有堆叠的封面目录"));
            assertNotNull(ActivitySmokeTest.text(movePanel,"Pictures/Illustration/作品集"));
            checkDialogAction(move.getButton(-1));
            move.dismiss();
            var header=new MediaGroupHeader(host.get());
            header.bind("第 128 组",6,"",7);
            header.review(true,false,0,6,null,v->{},v->{});
            draw(key+"-header",header,w,48);
            TextView heading=(TextView)ActivitySmokeTest.text(header,"第 128 组");
            assertEquals(0,heading.getLayout().getEllipsisCount(0));
            var stack=ActivitySmokeTest.text(header,"堆叠");
            var ignore=ActivitySmokeTest.text(header,"忽略");
            assertTrue(stack.getWidth()>=68);
            assertEquals(34,stack.getHeight());
            assertEquals(34,ignore.getHeight());
            assertEquals(7,stack.getTop());
            assertEquals(stack.getTop(),ignore.getTop());
            assertTrue(ignore.getLeft()-stack.getRight()>=8);
            assertTrue(((View)ignore.getParent()).getRight()<=w);
            header.setRestoreIgnored(true);
            draw(key+"-restore",header,w,48);
            assertNotNull(ActivitySmokeTest.text(header,"取消忽略"));
            assertEquals(0,heading.getLayout().getEllipsisCount(0));
            assertEquals(34,ignore.getHeight());
            assertEquals(7,ignore.getTop());
            assertEquals(0,((TextView)ignore).getLayout().getEllipsisCount(0));
            assertTrue(((View)ignore.getParent()).getRight()<=w);
            header.bind("第 128 组",8,"",7,6);
            header.review(true,false,0,8,null,v->{},v->{});
            header.setRestoreIgnored(false);
            draw(key+"-append",header,w,48);
            assertTrue(header.getContentDescription().toString().contains("已有 6 · 新增 2"));
            assertSame(stack,ActivitySmokeTest.text(header,"补入"));
            assertEquals(34,stack.getHeight());
            assertTrue(((View)ignore.getParent()).getRight()<=w);
            header.bind("第 129 组",6,"",0);
            header.review(true,false,0,6,null,v->{},v->{});
            assertSame(stack,ActivitySmokeTest.text(header,"堆叠"));
            assertFalse(header.getContentDescription().toString().contains("新增"));
            header.review(false,false,0,0,null,null,null);
            assertEquals(34,header.getLayoutParams().height);
            wb.close();
        }
    }
}
