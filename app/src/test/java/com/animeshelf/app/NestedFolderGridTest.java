package com.animeshelf.app;
import android.content.*;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;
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
    @Test public void subtreeKeepsNestedCountsAndNeverIncludesSiblingPathsOrOtherVolumes(){
        addMedia("primary","Pictures/Trips%_/West/Day1/","west");
        addMedia("primary","Pictures/Trips%_/East/","east");
        addMedia("primary","Pictures/Trips%_old/Other/","sibling");
        addMedia("primary","Pictures/Trips%_/","parent");
        addMedia("ABCD","Pictures/Trips%_/Other/","card");
        addMedia("primary","Pictures/TripsXz/Wrong/","wildcard");

        java.util.List<Models.FolderNode> children=f.db.getChildFolders("primary|Pictures/Trips%_");
        assertEquals(2,children.size());
        Models.FolderNode west=children.stream().filter(folder->folder.name.equals("West")).findFirst().get();
        assertEquals(0,west.directCount);
        assertEquals(1,west.totalCount);
        assertEquals("Day1",west.children.get(0).name);
        assertEquals(1,f.db.getChildFolders("ABCD|Pictures/Trips%_").size());
        assertTrue(f.db.getChildFolders("abcd|Pictures/Trips%_").isEmpty());
        assertTrue(f.db.getChildFolders("primary|Pictures/Trips%_/East").isEmpty());
    }

    private void addMedia(String volume,String relativePath,String name){
        Models.MediaItem media=new Models.MediaItem();
        media.volume=volume;
        media.relativePath=relativePath;
        media.name=name+".png";
        media.uri="content://nested/"+name;
        f.db.upsertMedia(media);
    }

    private PagedGrid loadNestedGrid(GalleryActivity activity)throws Exception{
        java.util.concurrent.ExecutorService folders=(java.util.concurrent.ExecutorService)f.field(activity,"io");
        folders.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        TaskUi.interactionWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        TaskUi.drainAlbumReads();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        PagedGrid pager=(PagedGrid)f.field(activity,"pager");
        f.drain(pager);
        return pager;
    }

    @Test public void directoriesShareScrollingRowsAndRemainVisibleWithoutDirectPhotos()throws Exception{
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,intent()).setup()){
            GalleryActivity a=host.get();PagedGrid pager=loadNestedGrid(a);MediaRecyclerView grid=pager.grid;assertEquals(0,pager.total);assertTrue(grid.hasPrefix());assertEquals(View.GONE,a.findViewById(R.id.childScroll).getVisibility());assertEquals(View.GONE,a.findViewById(R.id.empty).getVisibility());assertEquals(View.VISIBLE,grid.getVisibility());assertEquals(12,grid.prefixCount());assertEquals(grid.prefixCount(),grid.recyclerAdapter().getItemCount());
            MediaRecyclerAdapter recyclerAdapter=grid.recyclerAdapter();
            RecyclerView.ViewHolder firstHolder=recyclerAdapter.onCreateViewHolder(grid,MediaRecyclerAdapter.TYPE_PREFIX);recyclerAdapter.onBindViewHolder(firstHolder,0);View first=((ViewGroup)firstHolder.itemView).getChildAt(0);assertTrue(((TextView)first).getText().toString().startsWith("文件夹"));
            RecyclerView.ViewHolder rowHolder=recyclerAdapter.onCreateViewHolder(grid,MediaRecyclerAdapter.TYPE_PREFIX);recyclerAdapter.onBindViewHolder(rowHolder,1);View row=((ViewGroup)rowHolder.itemView).getChildAt(0);assertFalse(rowHolder.itemView.isClickable());((LinearLayout)row).getChildAt(0).performClick();assertNull(Shadows.shadowOf(a).getNextStartedActivity());assertTrue(a.getIntent().getStringExtra("folderPath").startsWith("primary|Pictures/"));
            a.findViewById(R.id.btnSearch).performClick();
            ((MediaBrowseUi)f.field(a,"browseUi")).input.setText("no-match");
            pager=loadNestedGrid(a);
            assertEquals(a.getIntent().getStringExtra("folderPath"),pager.query.folder);
            assertEquals("no-match",pager.query.filename);
            assertFalse(grid.hasPrefix());
            assertEquals(0,grid.recyclerAdapter().getItemCount());
            assertEquals(RecyclerView.NO_ID,grid.recyclerAdapter().getItemId(0));
        }
    }
    @Test public void mediaIndicesSelectionAndAnchorsExcludeAllDirectoryRows()throws Exception{
        Models.MediaItem m=new Models.MediaItem();m.name="sibling.png";m.uri="content://nested/direct";m.relativePath="Pictures/";f.db.upsertMedia(m);for(int i=1;i<20;i++){m.uri="content://nested/direct"+i;f.db.upsertMedia(m);}
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,intent()).setup()){
            GalleryActivity a=host.get();PagedGrid pager=loadNestedGrid(a);MediaRecyclerView grid=pager.grid;assertEquals(20,pager.total);long id=pager.adapter.getItem(0).id;int prefix=grid.prefixCount();assertEquals(12,prefix);int mediaRow=prefix;while(grid.recyclerAdapter().getItemViewType(mediaRow)==MediaRecyclerAdapter.TYPE_HEADER)mediaRow++;assertEquals(id,grid.recyclerAdapter().getItemId(mediaRow));assertEquals(0,grid.firstMediaPosition());
            GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);grid.setSelectionFromTop(mediaRow,0);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();GalleryInteractionTest.layout(a.findViewById(android.R.id.content),360,800);assertTrue(grid.firstVisibleAdapterPosition()>=prefix);long[] anchor=grid.scrollAnchor();assertNotNull(anchor);assertEquals(id,anchor[0]);grid.restoreAnchor(anchor);
            RecyclerView.ViewHolder tile=grid.findViewHolderForAdapterPosition(mediaRow);assertNotNull(tile);tile.itemView.performClick();
            Intent viewer=Shadows.shadowOf(a).getNextStartedActivity();assertEquals(id,viewer.getLongExtra("selectedId",0));assertEquals(0,viewer.getIntExtra("index",-1));pager.selectAll();f.drain(pager);assertEquals(new java.util.HashSet<>(pager.query.ids(f.db)),pager.adapter.getSelected());assertEquals(20,pager.adapter.getSelected().size());assertEquals(-1,grid.mediaPositionAt(-1,-1));
        }
    }
}
