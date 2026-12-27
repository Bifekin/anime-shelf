package com.animeshelf.app;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.widget.EditText;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import static com.animeshelf.app.AssistReviewTest.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PersonalVisualTest {
    private final AssistReviewTest f=new AssistReviewTest();
    private final MappingVisualTest visual=new MappingVisualTest();
    private long id,second;
    private Models.MediaItem one,two,match;

    @Before public void start()throws Exception{
        f.setup();
        id=f.db.createTag("地雷系");second=f.db.createTag("古典洛丽塔");
        one=picture(1,"dress","bow","black_dress");
        two=picture(2,"dress","bow","frills");
        match=picture(3,"dress","bow","black_dress","frills");
        var negative=picture(4,"blue_sky","lake");
        f.store.index.exclude(id,List.of(negative),false);
        var tags=new ArrayList<Long>();
        tags.add(id);tags.add(second);
        for(String name:List.of("日系制服","夏日祭典","星空与夜景","水彩插画","和风庭院","雨天","白色连衣裙","光影 · 逆光下的午后")){
            tags.add(f.db.createTag(name));
        }
        for(long tag:tags){
            f.db.addTagToMedia(one.id,tag,"MANUAL",1);
            if(tag!=second)f.db.addTagToMedia(two.id,tag,"MANUAL",1);
        }
        f.store.map("dress",id);
        f.db.createTag("新标签");
        f.db.createTag("冬日");
        f.db.createTag("夏日");
        f.db.createTag("R18");
        PersonalSettings.save(f.store,tags,true,null);
    }

    @After public void stop(){f.stop();}

    private Models.MediaItem picture(int n,String... features)throws Exception{
        File path=new File(f.context.getFilesDir(),"sample-"+n+".png");
        var bitmap=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888);
        var canvas=new Canvas(bitmap);
        canvas.drawColor(new int[]{0,0xff46294e,0xff516283,0xffac627a,0xff548691}[n]);
        var paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xffd9bdcd);
        canvas.drawCircle(29+n*10,44,30,paint);
        paint.setColor(0xff926885);
        canvas.drawCircle(86,132,82,paint);
        try(var out=new FileOutputStream(path)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));}
        bitmap.recycle();
        var item=new Models.MediaItem();
        item.name=path.getName();item.uri=android.net.Uri.fromFile(path).toString();
        item.path=path.getAbsolutePath();item.mime="image/png";item.width=item.height=128;
        item.size=path.length();item.dateModified=10;
        item=f.db.getMedia(f.db.upsertMedia(item));
        var vocabulary=AssistRank.load(f.context);
        byte[] raw=new byte[vocabulary.size()];
        for(String key:features){
            var feature=vocabulary.stream().filter(x->x.key.equals(key)).findFirst().orElseThrow();
            raw[feature.id]=(byte)240;
        }
        assertTrue(f.store.cache(item,item.name,AssistStore.pack(raw),"fixtures"));
        return item;
    }

    private Intent intent(){
        return new Intent(f.context,PersonalActivity.class).putExtra("libraryEpoch",f.db.fileEpoch())
                .putExtra("selection",SelectionStore.save(f.context,List.of(match.id)));
    }
    private void layout(View root,int w,int h){
        settle();settle();GalleryInteractionTest.layout(root,w,h);settle();
    }

    private void exercise(String name,String theme,int w,int h)throws Exception{
        f.context.getSharedPreferences("display",0).edit().putString("theme",theme).commit();
        try(var host=Robolectric.buildActivity(PersonalActivity.class,intent()).setup()){
            var a=host.get();
            View root=a.findViewById(android.R.id.content);
            layout(root,w,h);
            visual.capture("personal-"+name+"-home",root,w,h);
            assertEquals(10,a.list.getCount());
            assertNotNull(containing(root,"生效 9 项"));
            row(a.list,"name=地雷系,");
            layout(root,w,h);
            visual.capture("personal-"+name+"-detail",root,w,h);
            assertNotNull(containing(root,"已确认 2 张 · 有效 2 张 · 参考 2 张"));
            assertNotNull(containing(root,"排除 1 张 · 参考 1 张"));
            assertTrue(ActivitySmokeTest.text(root,"宽松").performClick());
            layout(root,w,h);
            assertEquals(2,PersonalSettings.load(f.store).get(id).level());
            if(name.equals("phone")){
                assertTrue(ActivitySmokeTest.text(root,"查看推荐图片").performClick());
                settle();settle();
                assertNotNull(containing(dialog().getWindow().getDecorView(),"本批候选  1 / 1 张"));
                dialog().dismiss();settle();
            }
            a.onBackPressed();layout(root,w,h);
            assertTrue(ActivitySmokeTest.text(root,"可启用").performClick());
            layout(root,w,h);
            assertEquals(3,a.list.getCount());
            var field=child(root,EditText.class);
            field.setText("冬日");layout(root,w,h);
            assertEquals(1,a.list.getCount());
            assertTrue(a.list.getOnItemLongClickListener().onItemLongClick(a.list,a.list.getChildAt(0),0,a.list.getItemIdAtPosition(0)));
            field.setText("夏日");layout(root,w,h);
            assertNotNull(containing(root,"筛选外 1 项"));
            row(a.list,"name=夏日,");layout(root,w,h);
            visual.capture("personal-"+name+"-batch",root,w,h);
            assertNotNull(containing(root,"已选 2 项"));
            var apply=ActivitySmokeTest.text(a.findViewById(R.id.selectionBar),"开启");
            assertTrue(apply.performClick());layout(root,w,h);
            assertEquals(12,PersonalSettings.load(f.store).size());
        }
    }

    @Test public void phone()throws Exception{exercise("phone","light",390,844);}
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
    public void narrow()throws Exception{exercise("narrow","dark",320,640);}
    @Test @Config(qualifiers="zh-rCN-w740dp-h390dp-land-notnight-mdpi")
    public void landscape()throws Exception{exercise("land","light",740,390);}
    @Test @Config(qualifiers="zh-rCN-w800dp-h1000dp-night-mdpi")
    public void tablet()throws Exception{exercise("tablet","dark",800,1000);}
    @Test @Config(qualifiers="zh-rCN-w360dp-h780dp-night-mdpi")
    public void large()throws Exception{
        RuntimeEnvironment.setFontScale(1.3f);
        try{exercise("large","dark",360,780);}finally{RuntimeEnvironment.setFontScale(1);}
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi",fontScale=1.5f)
    public void narrowSortKeepsLongFieldsReadableAndRemembersDirection()throws Exception{
        try(var host=Robolectric.buildActivity(PersonalActivity.class,intent()).setup()){
            var a=host.get();
            View root=a.findViewById(android.R.id.content);
            layout(root,320,640);
            View trigger=description(root,"排序");
            assertTrue(trigger.performClick());
            var app=Shadows.shadowOf(RuntimeEnvironment.getApplication());
            var popup=app.getLatestPopupWindow();
            var panel=popup.getContentView();
            assertTrue(popup.getWidth()>0&&popup.getWidth()<=320);
            visual.capture("personal-sort-filters",panel,popup.getWidth(),520);
            for(String label:List.of("图库标签名称","已识别图片数","排除数量","升序","降序")){
                var field=(android.widget.TextView)ActivitySmokeTest.text(panel,label);
                assertNotNull(label,field);
                assertNotNull(label,field.getLayout());
                for(int line=0;line<field.getLineCount();line++)
                    assertEquals(label,0,field.getLayout().getEllipsisCount(line));
            }
            assertTrue(ActivitySmokeTest.text(panel,"图库标签名称").isSelected());
            assertTrue(ActivitySmokeTest.text(panel,"排除数量").performClick());
            assertTrue(popup.isShowing());
            assertTrue(ActivitySmokeTest.text(panel,"降序").performClick());
            assertFalse(popup.isShowing());
            layout(root,320,640);
            assertEquals(id,a.list.getAdapter().getItemId(0));
            assertTrue(trigger.performClick());
            var reopened=app.getLatestPopupWindow();
            assertTrue(ActivitySmokeTest.text(reopened.getContentView(),"排除数量").isSelected());
            assertTrue(ActivitySmokeTest.text(reopened.getContentView(),"降序").isSelected());
            reopened.dismiss();
        }
    }

    @Test public void changesSurviveRotationAndUndoDoesNotDropLevel()throws Exception{
        PersonalSettings.save(f.store,List.of(id),true,1);
        try(var host=Robolectric.buildActivity(PersonalActivity.class,intent()).setup()){
            var a=host.get();
            View root=a.findViewById(android.R.id.content);
            layout(root,390,844);
            a.save(Set.of(id),false,null);
            host.recreate();
            root=host.get().findViewById(android.R.id.content);
            layout(root,390,844);
            assertFalse(PersonalSettings.load(f.store).get(id).enabled());
            assertTrue(ActivitySmokeTest.text(root,"撤销").performClick());
            settle();settle();
            assertEquals(new PersonalSettings.Config(true,1),PersonalSettings.load(f.store).get(id));
        }
    }

    @Test public void invalidTokenCannotExpandScopeAndHiddenFilesDropFromCounts()throws Exception{
        f.store.db().execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{one.id});
        var data=new PersonalCatalog(f.store);
        assertEquals(1,data.counts(()->false).get(id).cached());
        assertEquals(List.of(two.id),data.detail(id,()->false).valid());
        try{data.hits(id,"invalid",()->false);fail("invalid scope");}catch(IOException expected){}
        assertTrue(data.page(List.of(one.id),()->false).isEmpty());
    }

    @Test public void rapidEditsKeepLastChoiceWithoutChangingLabels()throws Exception{
        try(var host=Robolectric.buildActivity(PersonalActivity.class,intent()).setup()){
            var a=host.get();
            layout(a.findViewById(android.R.id.content),390,844);
            for(int i=0;i<20;i++)a.save(Set.of(id),i%2!=0,null);
            settle();settle();settle();
            assertTrue(PersonalSettings.load(f.store).get(id).enabled());
            assertEquals(2,a.data.detail(id,()->false).valid().size());
            assertTrue(f.db.getTagsForMedia(match.id).isEmpty());
        }
    }

    @Test public void tenThousandTagNamesAndAliasesRemainSearchable()throws Exception{
        f.store.db().execSQL("WITH RECURSIVE tagsToInsert(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM tagsToInsert WHERE i<10000)"
                +" INSERT INTO tags(name) SELECT '衣装-'||i FROM tagsToInsert");
        long before=System.nanoTime();
        var data=new PersonalCatalog(f.store);
        long elapsed=System.nanoTime()-before;
        long[] timings=new long[30];
        for(int i=0;i<timings.length;i++){
            long start=System.nanoTime();
            var page=data.search("衣装-"+(1000+i),2,"name",true,Map.of());
            timings[i]=System.nanoTime()-start;
            assertEquals(i==0?2:1,page.labels().size());
        }
        Arrays.sort(timings);
        System.out.println("Personal catalog 10000 tags loadMs="+elapsed/1e6+" searchP95Ms="+timings[28]/1e6);
        assertTrue(data.search("dress",2,"name",true,Map.of()).labels().stream().anyMatch(l->l.id()==id));
        assertTrue(data.search("连衣裙",2,"name",true,Map.of()).labels().stream().anyMatch(l->l.name().contains("连衣裙")));
    }
}
