package com.animeshelf.app;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class NestedAlbumGridTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();}
    @Test public void smartAlbumZeroMatchesStayReadyAndSilentAcrossRefreshes()throws Exception{
        SmartRule r=new SmartRule();
        r.conditions.add(new SmartRule.Condition("rating","gte","5"));
        long id=f.db.createAlbum("五星",null,true,r.toJson());
        Intent intent=new Intent(f.c,GalleryActivity.class).putExtra("mode","smart")
                .putExtra("id",id).putExtra("title","五星").putExtra("rule",r.toJson());
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            GalleryActivity a=host.get();
            PagedGrid pager=(PagedGrid)f.field(a,"pager");
            assertSmartCount(a,pager,0);
            f.db.setRating(f.first,5);
            a.onFilesChanged();
            assertSmartCount(a,pager,1);
            f.db.setRating(f.first,4);
            a.onFilesChanged();
            assertSmartCount(a,pager,0);
        }
    }
    private void assertSmartCount(GalleryActivity a,PagedGrid pager,int count)throws Exception{
        ActivitySmokeTest.drain();
        f.drain(pager);
        assertNull(ShadowToast.getTextOfLatestToast());
        assertTrue(pager.ready());
        assertEquals(count,pager.total);
        assertEquals(count,pager.adapter.getCount());
        assertEquals(BrowseIndexCache.revision(f.db),pager.searchRevision());
        assertEquals(new SearchStyle(a).count(count,count),((TextView)a.findViewById(R.id.subtitle)).getText().toString());
    }
    @Test public void missingSmartAlbumStillReportsAnError()throws Exception{
        Intent intent=new Intent(f.c,GalleryActivity.class).putExtra("mode","smart").putExtra("id",Long.MAX_VALUE);
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            ActivitySmokeTest.drain();
            f.drain((PagedGrid)f.field(host.get(),"pager"));
            assertTrue(String.valueOf(ShadowToast.getTextOfLatestToast()).contains("相册已失效"));
        }
    }
    @Test public void smartAlbumsShowScrollingChildrenEvenWithNoMatchingPhotos()throws Exception{
        SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("name","eq","never"));long parent=f.db.createAlbum("父智能",null,true,r.toJson());for(int i=0;i<30;i++)f.db.createAlbum("子"+i,parent,i%2==0,i%2==0?r.toJson():null);
        try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class,new Intent(f.c,GalleryActivity.class).putExtra("mode","smart").putExtra("id",parent).putExtra("title","父智能").putExtra("rule",r.toJson())).setup()){
            GalleryActivity a=h.get();ActivitySmokeTest.drain();PagedGrid p=(PagedGrid)f.field(a,"pager");f.drain(p);assertEquals(0,p.total);assertEquals(11,p.grid.prefixCount());assertEquals(View.VISIBLE,p.grid.getVisibility());assertEquals(View.GONE,a.findViewById(R.id.childScroll).getVisibility());assertEquals(View.GONE,a.findViewById(R.id.empty).getVisibility());MediaRecyclerAdapter ra=p.grid.recyclerAdapter();RecyclerView.ViewHolder h0=ra.onCreateViewHolder(p.grid,MediaRecyclerAdapter.TYPE_PREFIX);ra.onBindViewHolder(h0,0);assertTrue(((TextView)((ViewGroup)h0.itemView).getChildAt(0)).getText().toString().startsWith("相册"));RecyclerView.ViewHolder h1=ra.onCreateViewHolder(p.grid,MediaRecyclerAdapter.TYPE_PREFIX);ra.onBindViewHolder(h1,1);assertFalse(h1.itemView.isClickable());LinearLayout row=(LinearLayout)((ViewGroup)h1.itemView).getChildAt(0);row.getChildAt(0).performClick();Intent launch=Shadows.shadowOf(a).getNextStartedActivity();assertTrue(launch.getLongExtra("id",0)>0);assertEquals("smart",launch.getStringExtra("mode"));
            a.findViewById(R.id.btnSelect).performClick();
            PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            for(int i=0;i<menu.getMenu().size();i++)assertNotEquals("管理当前相册",menu.getMenu().getItem(i).getTitle());
            assertEquals("编辑规则",menu.getMenu().findItem(34).getTitle());
            assertTrue(menu.getMenu().performIdentifierAction(34,0));
            Intent existing=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(SmartAlbumActivity.class.getName(),existing.getComponent().getClassName());
            assertEquals(parent,existing.getLongExtra("albumId",0));menu.dismiss();
            a.findViewById(R.id.btnSelect).performClick();
            menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            MenuItem child=menu.getMenu().findItem(35);assertEquals("新建子相册",child.getTitle());
            assertTrue(child.getSubMenu().performIdentifierAction(31,0));
            Intent editor=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(SmartAlbumActivity.class.getName(),editor.getComponent().getClassName());
            assertEquals(parent,editor.getLongExtra("parentId",0));assertEquals(32,f.db.getAlbums().size());
        }
    }
    @Test public void childRowsDoNotShiftViewerIndicesOrJoinMediaSelection()throws Exception{
        f.db.createAlbum("子",f.album,false,null);LibraryQuery query=new LibraryQuery();query.mode="album";query.id=f.album;
        try(ActivityController<GalleryActivity> h=Robolectric.buildActivity(GalleryActivity.class,new Intent(f.c,GalleryActivity.class).putExtra("query",query.json()).putExtra("title","Album")).setup()){
            GalleryActivity a=h.get();ActivitySmokeTest.drain();PagedGrid p=(PagedGrid)f.field(a,"pager");f.drain(p);assertEquals(2,p.total);assertEquals(2,p.grid.prefixCount());MediaRecyclerAdapter ra=p.grid.recyclerAdapter();int position=p.grid.prefixCount();while(ra.getItemViewType(position)==MediaRecyclerAdapter.TYPE_HEADER)position++;RecyclerView.ViewHolder tile=ra.onCreateViewHolder(p.grid,MediaRecyclerAdapter.TYPE_MEDIA);ra.onBindViewHolder(tile,position);tile.itemView.performClick();Intent viewer=Shadows.shadowOf(a).getNextStartedActivity();assertEquals(0,viewer.getIntExtra("index",-1));assertEquals(p.adapter.getItem(0).id,viewer.getLongExtra("selectedId",0));p.selectAll();f.drain(p);assertEquals(2,p.adapter.getSelected().size());LibraryQuery filtered=LibraryQuery.parse(query.json());filtered.filename="no-result";p.filter(filtered);f.drain(p);assertFalse(p.grid.hasPrefix());assertFalse(a.isFinishing());
        }
    }
}
