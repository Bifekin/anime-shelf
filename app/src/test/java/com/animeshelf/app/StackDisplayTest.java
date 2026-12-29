package com.animeshelf.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.view.ViewGroup;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class StackDisplayTest {
    static final List<String> LAYOUTS=List.of(MediaRecyclerView.LAYOUT_GRID,MediaRecyclerView.LAYOUT_WATERFALL,
            MediaRecyclerView.LAYOUT_JUSTIFIED,MediaRecyclerView.LAYOUT_MASONRY,MediaRecyclerView.LAYOUT_INFO);

    private static MediaRecyclerView create(Activity activity,MediaAdapter data,String layout,int columns){
        var grid=new MediaRecyclerView(activity);
        grid.setMasonrySupported(true);
        grid.setLayoutMode(layout);
        grid.setMediaColumns(columns);
        grid.setItemAnimator(null);
        grid.setMediaAdapter(data);
        activity.setContentView(grid,new ViewGroup.LayoutParams(360,720));
        return grid;
    }

    private static void layout(PagedGrid pager)throws Exception {
        new MediaBrowseTest().drain(pager);
        GalleryInteractionTest.layout(pager.grid,360,720);
    }

    private static int indexOf(MediaAdapter data,long id){
        for(int i=0;i<data.getCount();i++)if(data.getItem(i).id==id)return i;
        fail("missing "+id);
        return -1;
    }

    private static LibraryQuery ordered(){
        var q=new LibraryQuery();q.sort="modified";q.ascending=true;q.grouping="none";
        return q;
    }

    private static void fill(Activity a,int count,int per){
        var sql=AppDatabase.get(a).getWritableDatabase();
        sql.beginTransaction();
        try{
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            sql.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<"+count+")"
                    +" INSERT INTO media(id,uri,name,date_modified,folder_key,relative_path,volume,width,height,mime)"
                    +" SELECT n,'content://dense/'||n,'photo-'||n||'.jpg',1700000000000+n*60000,"
                    +" 'Dense','Dense/','primary',320,320,'image/jpeg' FROM seq");
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            if(per>0){
                sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                        +" SELECT (id-1)/"+per+"+1,id,0,0 FROM media WHERE (id-1)%"+per+"=0");
                sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order)"
                        +" SELECT id,(id-1)/"+per+"+1,(id-1)%"+per+" FROM media");
                LibrarySchema.bumpStackRevision(sql);
            }
            LibrarySchema.bumpLibraryRevision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    private static void edge(PagedGrid pager,boolean before)throws Exception{
        var grid=pager.grid;
        grid.setSelectionFromTop(before?8:pager.loadedItems()-12,0);
        GalleryInteractionTest.layout(grid,360,720);
        int start=grid.firstVisibleAdapterPosition(),end=grid.lastVisibleAdapterPosition();
        pager.onMediaScroll(start,end-start+1,grid.recyclerAdapter().getItemCount(),false);
        layout(pager);
        assertTrue(pager.loadedItems()<=PagedGrid.MAX_INLINE_DISPLAY);
    }

    @Test public void firstWindowUsesSavedViewWithoutPublishingFoldedRowsFirst()throws Exception{
        var f=new StackRepositoryTest();f.prepare();
        long album=f.db.createAlbum("今日",null,false,null);
        long tag=f.db.createTag("画集");
        var ids=new ArrayList<Long>();
        for(int i=0;i<5;i++){
            var m=f.image("frame"+i+".jpg","Test/",100L+i,360,660,42);
            f.db.addTagToMedia(m.id,tag,"MANUAL",1);f.db.setRating(m.id,4);
            ids.add(m.id);
        }
        f.db.addToAlbum(album,ids);
        var rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("rating","gte","4"));
        long smart=f.db.createAlbum("已评分",null,true,rule.toJson());
        long stack=f.stacks.group(List.of(ids.get(0),ids.get(2),ids.get(4)),null);
        for(var view:PagedGrid.StackView.values()){
            try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
                var data=new MediaAdapter(host.get());
                var grid=create(host.get(),data,MediaRecyclerView.LAYOUT_GRID,3);
                try(var p=new PagedGrid(host.get(),grid,data,n->{})){
                    var empty=ordered();empty.filename="missing";p.load(empty);layout(p);
                    assertEquals(0,data.getCount());assertTrue(p.supportsStackView());
                    p.chooseStackView(view);layout(p);
                }
            }
            List<Long> expected=switch(view){
                case FOLDED -> List.of(ids.get(0),ids.get(1),ids.get(3));
                case FLAT -> ids;
                case INLINE -> List.of(ids.get(0),ids.get(2),ids.get(4),ids.get(1),ids.get(3));
            };
            for(String mode:List.of("filter","folder","album","tag","smart")){
                try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
                    var q=ordered();q.mode=mode;
                    q.id=switch(mode){case "tag"->tag;case "album"->album;case "smart"->smart;default->0;};
                    if(mode.equals("folder"))q.folder="primary|Test";
                    var data=new MediaAdapter(host.get());
                    var grid=create(host.get(),data,MediaRecyclerView.LAYOUT_GRID,3);
                    var published=new ArrayList<List<Long>>();
                    try(var p=new PagedGrid(host.get(),grid,data,n->{
                        if(n>0)published.add(data.getItems().stream().map(m->m.id).toList());
                    })){
                        p.load(q);layout(p);
                        assertEquals(mode+" "+view,List.of(expected),published);
                        assertEquals(view,p.stackView());
                        for(String ll:LAYOUTS){
                            grid.setLayoutMode(ll);layout(p);
                            assertEquals(ll,expected,data.getItems().stream().map(m->m.id).toList());
                        }
                        if(mode.equals("smart")){
                            p.albumView(true);p.reorder(q);layout(p);
                            assertEquals(PagedGrid.StackView.FLAT,p.stackView());
                            p.chooseStackView(PagedGrid.StackView.FOLDED);layout(p);
                            p.albumView(null);p.reorder(q);layout(p);
                            assertEquals(view,p.stackView());
                        }
                        if(mode.equals("tag")){
                            var search=ordered();search.mode="globalSearch";search.rule="saved";
                            p.load(search);layout(p);
                            assertEquals(PagedGrid.StackView.FLAT,p.stackView());
                            p.chooseStackView(PagedGrid.StackView.FOLDED);layout(p);
                            p.load(q);layout(p);
                            assertEquals(view,p.stackView());
                        }
                    }
                }
            }
            assertEquals(3,StackRepository.memberCount(f.db.getReadableDatabase(),stack));
        }
    }

    @Test public void largeStackFallbackOnlyAffectsThatScreen()throws Exception{
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();fill(a,962,481);
            var data=new MediaAdapter(a);
            var grid=create(a,data,MediaRecyclerView.LAYOUT_GRID,3);
            try(var p=new PagedGrid(a,grid,data,n->{})){
                p.load(ordered());layout(p);
                p.chooseStackView(PagedGrid.StackView.INLINE);layout(p);
                assertEquals(PagedGrid.StackView.FLAT,p.stackView());
                var db=AppDatabase.get(a);
                db.getWritableDatabase().execSQL("DELETE FROM media_stack_items WHERE media_id IN(481,962)");
                LibrarySchema.bumpStackRevision(db.getWritableDatabase());
                p.load(ordered());layout(p);
                assertEquals(PagedGrid.StackView.INLINE,p.stackView());
                assertEquals(962,p.displayedTotal());
                assertEquals(480,StackRepository.memberCount(db.getReadableDatabase(),1));
            }
        }
    }

    @Test public void dragAcrossTheInlineWindowIsIndependentOfLayout()throws Exception{
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            fill(host.get(),6000,5);
            host.visible();
            for(String ll:LAYOUTS){
                var data=new MediaAdapter(host.get());
                var grid=create(host.get(),data,ll,3);
                var drag=new SelectionDrag(grid,data,()->{});
                try(var pager=new PagedGrid(host.get(),grid,data,n->{})){
                    pager.load(ordered());
                    layout(pager);
                    pager.expandAllInlineStacks();layout(pager);
                    int start=data.getCount()-23;
                    long first=data.getItem(start).id;
                    var expected=new ArrayList<Long>();
                    drag.begin(start);
                    int next=start;
                    for(int page=0;page<2;page++){
                        int end=data.getCount()-12;
                        for(int i=next;i<=end;i++)expected.add(data.getItem(i).id);
                        drag.move(end);
                        long held=data.getItem(end).id;
                        edge(pager,false);
                        next=indexOf(data,held)+1;
                        for(int j=0;j<9;j++)expected.add(data.getItem(next++).id);
                        drag.move(next-1);
                        assertTrue(ll,drag.isActive());
                        if(page==0)assertEquals(ll,21,expected.size());
                        assertEquals(ll,expected,data.getSelectedList());
                        assertEquals(Set.copyOf(expected),data.getSelected());
                    }
                    assertFalse(grid.isMediaVisible(first));
                    drag.move(8);long pivot=data.getItem(8).id;
                    edge(pager,true);
                    int through=indexOf(data,pivot)-1;
                    assertTrue(through>=0);
                    drag.move(through);
                    assertTrue(ll,drag.isActive());
                    int last=expected.indexOf(data.getItem(through).id);
                    assertTrue(last>0);
                    assertEquals(expected.subList(0,last+1),data.getSelectedList());
                    pager.seek(1100);layout(pager);
                    drag.move(0);
                    assertFalse(ll,drag.isActive());
                    assertEquals(expected.subList(0,last+1),data.getSelectedList());
                }
            }
        }
    }

    @Test public void dateBubbleUsesExactDayWhenColdEvenBetweenSamples()throws Exception{
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            fill(host.get(),1301,0);
            var sql=AppDatabase.get(host.get()).getWritableDatabase();
            sql.execSQL("UPDATE media SET date_modified=CASE WHEN id>1250 THEN 0 ELSE 1700000000000+(id/7)*86400000 END");
            var data=new MediaAdapter(host.get());
            var grid=create(host.get(),data,MediaRecyclerView.LAYOUT_GRID,3);
            host.visible();
            try(var pager=new PagedGrid(host.get(),grid,data,n->{})){
                var q=ordered();
                for(String unit:List.of("day","week","month","year","none")){
                    q.grouping=unit;
                    pager.load(q);layout(pager);
                    var formatter=new java.text.SimpleDateFormat(switch(unit){
                        case "month" -> "yyyy/MM";case "year" -> "yyyy";default -> "yyyy/MM/dd";
                    },java.util.Locale.ROOT);
                    for(int p:new int[]{0,255,256,511,512,1001,1249,1250,1300}){
                        long id=pager.searchOrder().get(p);
                        String expected=id>1250?"时间未知":formatter.format(new java.util.Date(1700000000000L+id/7*86400000));
                        assertEquals(unit+" @"+p,expected,pager.label(p));
                    }
                }
            }
        }
    }

    @Test public void folderPositionRetainsPartiallyVisibleTileFromOneToSixColumns()throws Exception{
        new ActivitySmokeTest().setup();
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            var a=host.get();fill(a,1600,0);host.visible();
            a.getSharedPreferences("display",0).edit().putBoolean("rememberFolderPosition",true).commit();
            String folder="Dense";
            long target;
            var q=ordered();
            for(int columns:new int[]{1,6}){
                var data=new MediaAdapter(a);
                var grid=create(a,data,MediaRecyclerView.LAYOUT_GRID,columns);
                try(var pager=new PagedGrid(a,grid,data,n->{})){
                    pager.load(q,FolderPosition.read(a,folder,false));layout(pager);
                    if(columns==1){
                        pager.seek(420);layout(pager);
                        target=pager.searchOrder().get(420);
                        grid.setSelectionFromTop(indexOf(data,target),-191);
                        layout(pager);
                        var pos=pager.position();
                        assertEquals(target,pos.ids()[0]);
                        assertTrue(pos.offset() < -150);
                        FolderPosition.save(a,folder,false,pos);
                    }else{
                        target=pager.searchOrder().get(420);
                        assertTrue("first visible="+pager.firstVisibleIndex(),grid.isMediaVisible(target));
                        var tile=grid.findViewWithTag(target);
                        assertEquals(-191f/360,(tile.getTop()-grid.getPaddingTop())/(float)tile.getHeight(),0.05f);
                    }
                }
            }
        }
    }
}
