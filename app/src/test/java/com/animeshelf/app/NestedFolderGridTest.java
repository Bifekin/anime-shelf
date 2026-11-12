package com.animeshelf.app;
import android.content.*;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class NestedFolderGridTest {
    MediaBrowseTest f;
    @Before public void setup()throws Exception{f=new MediaBrowseTest();f.setup();for(int i=0;i<30;i++){Models.MediaItem m=new Models.MediaItem();m.name="child"+i+".png";m.uri="content://nested/"+i;m.relativePath="Pictures/Sub"+String.format("%02d",i)+"/";f.db.upsertMedia(m);}}
    Intent intent(){return new Intent(f.c,GalleryActivity.class).putExtra("mode","folder").putExtra("folderPath","primary|Pictures").putExtra("disableCategoryCover",true).putExtra("title","Pictures");}
    @Test public void flatFolderShowsAndSelectsOnlyDirectMedia()throws Exception{
        Models.MediaItem media=new Models.MediaItem();
        media.name="direct.png";media.uri="content://nested/direct";media.relativePath="Pictures/";
        long direct=f.db.upsertMedia(media);
        Intent flat=intent().putExtra(GalleryActivity.NESTED_FOLDER,false);
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,flat).setup()){
            GalleryActivity a=host.get();
            PagedGrid pager=(PagedGrid)f.field(a,"pager");f.drain(pager);
            assertFalse(pager.grid.hasPrefix());assertNull(a.breadcrumb);
            assertEquals(java.util.Collections.singletonList(direct),pager.query.ids(f.db));

            TextView title=a.findViewById(R.id.title);
            java.util.List<String> folders=java.util.Collections.singletonList("primary|Pictures");
            FolderSelection flatSelection=new FolderSelection(a,title,()->{},()->{},false);
            FolderSelection nestedSelection=new FolderSelection(a,title,()->{},()->{},true);
            assertEquals(java.util.Collections.singletonList(direct),flatSelection.media(folders,false));
            java.util.Set<Long> expectedChildren=new java.util.HashSet<>(nestedSelection.media(folders,false));
            assertTrue(expectedChildren.remove(direct));
            FolderOps.exclude(a,folders,false);
            assertFalse(new LibraryQuery().ids(f.db).contains(direct));
            assertEquals(expectedChildren,new java.util.HashSet<>(FolderSelection.query("primary|Pictures",true).ids(f.db)));
        }
    }
    @Test public void storageRootAndFolderNamedUncategorizedStaySeparate(){
        Models.MediaItem media=new Models.MediaItem();
        media.name="root.png";media.uri="content://nested/root";
        long root=f.db.upsertMedia(media);
        media.name="named.png";media.uri="content://nested/named";media.relativePath="未分类/";
        long named=f.db.upsertMedia(media);
        assertEquals(java.util.Collections.singletonList(root),FolderSelection.query("primary|",false).ids(f.db));
        assertEquals(java.util.Collections.singletonList(named),FolderSelection.query("primary|未分类",false).ids(f.db));
        FolderOps.exclude(f.c,java.util.Collections.singletonList("primary|未分类"),false);
        assertEquals(java.util.Collections.singletonList(root),FolderSelection.query("primary|",false).ids(f.db));
        assertTrue(FolderSelection.query("primary|未分类",false).ids(f.db).isEmpty());
    }
    @Test public void directoriesShareScrollingRowsAndRemainVisibleWithoutDirectPhotos()throws Exception{
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,intent()).setup()){
            GalleryActivity a=host.get();PagedGrid pager=(PagedGrid)f.field(a,"pager");f.drain(pager);MediaGridView grid=pager.grid;assertEquals(0,pager.total);assertTrue(grid.hasPrefix());assertEquals(View.GONE,a.findViewById(R.id.childScroll).getVisibility());assertEquals(View.GONE,a.findViewById(R.id.empty).getVisibility());assertEquals(View.VISIBLE,grid.getVisibility());assertEquals(12,grid.prefixCount());assertEquals(grid.prefixCount(),grid.getAdapter().getCount());View first=grid.getAdapter().getView(0,null,grid);assertTrue(((TextView)first).getText().toString().startsWith("文件夹"));assertFalse(grid.getAdapter().isEnabled(1));View row=grid.getAdapter().getView(1,null,grid);((LinearLayout)row).getChildAt(0).performClick();assertNull(Shadows.shadowOf(a).getNextStartedActivity());assertTrue(a.getIntent().getStringExtra("folderPath").startsWith("primary|Pictures/"));
            LibraryQuery filtered=LibraryQuery.parse(pager.query.json());filtered.filename="no-match";pager.filter(filtered);f.drain(pager);assertFalse(grid.hasPrefix());assertEquals(0,grid.getAdapter().getCount());assertEquals(AdapterView.INVALID_ROW_ID,grid.getAdapter().getItemId(0));
        }
    }
    @Test public void mediaIndicesSelectionAndAnchorsExcludeAllDirectoryRows()throws Exception{
        Models.MediaItem m=new Models.MediaItem();m.name="sibling.png";m.uri="content://nested/direct";m.relativePath="Pictures/";f.db.upsertMedia(m);for(int i=1;i<20;i++){m.uri="content://nested/direct"+i;f.db.upsertMedia(m);}
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,intent()).setup()){
            GalleryActivity a=host.get();PagedGrid pager=(PagedGrid)f.field(a,"pager");f.drain(pager);MediaGridView grid=pager.grid;assertEquals(20,pager.total);long id=pager.adapter.getItem(0).id;int prefix=grid.prefixCount();assertEquals(12,prefix);int mediaRow=prefix;while(grid.getAdapter().getItemViewType(mediaRow)==0)mediaRow++;assertEquals(id,grid.getAdapter().getItemId(mediaRow));assertEquals(0,grid.firstMediaPosition());
            GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);grid.setSelectionFromTop(mediaRow,0);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);assertTrue(grid.getFirstVisiblePosition()>=prefix);long[] anchor=grid.scrollAnchor();assertNotNull(anchor);assertEquals(id,anchor[0]);grid.restoreAnchor(anchor);View row=grid.getAdapter().getView(mediaRow,null,grid);((LinearLayout)row).getChildAt(0).performClick();Intent viewer=Shadows.shadowOf(a).getNextStartedActivity();assertEquals(id,viewer.getLongExtra("selectedId",0));assertEquals(0,viewer.getIntExtra("index",-1));pager.selectAll();f.drain(pager);assertEquals(new java.util.HashSet<>(pager.query.ids(f.db)),pager.adapter.getSelected());assertEquals(20,pager.adapter.getSelected().size());assertEquals(-1,grid.mediaPositionAt(-1,-1));
        }
    }
}
