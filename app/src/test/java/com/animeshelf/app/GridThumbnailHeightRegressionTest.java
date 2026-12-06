package com.animeshelf.app;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;
import androidx.recyclerview.widget.RecyclerView;
import java.util.Arrays;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

/**
 * Regression tests for recycled ViewHolder height halving / shrinking in
 * TagAdapter, FolderAdapter, AlbumAdapter, and CoverCards.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "w360dp-h800dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class GridThumbnailHeightRegressionTest {
    private Context ctx;

    @Before
    public void setUp() {
        ctx = RuntimeEnvironment.getApplication();
    }

    private int expectedGridHeight(int parentWidth, int columns) {
        int safeCols = Math.max(1, columns);
        return Math.max(Ui.dp(ctx, 64), (parentWidth - Ui.dp(ctx, 2 * (safeCols + 1))) / safeCols);
    }

    private List<Models.Tag> sampleTags() {
        Models.Tag t1 = new Models.Tag();
        t1.id = 1L;
        t1.name = "Tag A";
        t1.count = 12;
        Models.Tag t2 = new Models.Tag();
        t2.id = 2L;
        t2.name = "Tag B";
        t2.count = 34;
        return Arrays.asList(t1, t2);
    }

    private List<Models.FolderNode> sampleFolders() {
        Models.FolderNode f1 = new Models.FolderNode();
        f1.path = "primary|Pictures/A";
        f1.name = "Folder A";
        f1.directCount = 10;
        f1.totalCount = 10;
        Models.FolderNode f2 = new Models.FolderNode();
        f2.path = "primary|Pictures/B";
        f2.name = "Folder B";
        f2.directCount = 20;
        f2.totalCount = 20;
        return Arrays.asList(f1, f2);
    }

    private List<Models.Album> sampleAlbums() {
        Models.Album a1 = new Models.Album();
        a1.id = 101L;
        a1.name = "Album A";
        a1.count = 5;
        Models.Album a2 = new Models.Album();
        a2.id = 102L;
        a2.name = "Album B";
        a2.count = 8;
        return Arrays.asList(a1, a2);
    }

    @Test
    public void tagAdapterDetachedAndAttachedRecycleKeepsConsistentGridHeight() {
        TagAdapter adapter = new TagAdapter(ctx);
        adapter.presentation(CategoryView.GRID, 2);
        adapter.setItems(sampleTags());

        // Scenario A: detached ViewHolder recycled after prior single-column layout
        FrameLayout dummyParent = new FrameLayout(ctx);
        TagAdapter.Holder holder = adapter.onCreateViewHolder(dummyParent, CategoryView.GRID);
        adapter.onBindViewHolder(holder, 0);
        int initialHeight = holder.container.getLayoutParams().height;
        assertEquals(expectedGridHeight(ctx.getResources().getDisplayMetrics().widthPixels, 2), initialHeight);

        holder.container.layout(0, 0, initialHeight, initialHeight);
        assertNull(holder.container.getParent());
        adapter.onBindViewHolder(holder, 1);
        assertEquals("Detached recycled TagAdapter holder must not halve height",
                initialHeight, holder.container.getLayoutParams().height);

        // Scenario B: attached to RecyclerView with width 1080, recycled holder has width 540 & parent == null
        RecyclerView rv = new RecyclerView(ctx);
        rv.layout(0, 0, 1080, 1920);
        adapter.onAttachedToRecyclerView(rv);

        holder.container.layout(0, 0, 540, 540);
        assertNull(holder.container.getParent());
        adapter.onBindViewHolder(holder, 0);
        assertEquals("Attached recycled TagAdapter holder must use RecyclerView width (1080)",
                expectedGridHeight(1080, 2), holder.container.getLayoutParams().height);

        // After detaching, falls back safely to screen width (never holder.container's 540px)
        adapter.onDetachedFromRecyclerView(rv);
        holder.container.layout(0, 0, 540, 540);
        adapter.onBindViewHolder(holder, 1);
        assertEquals(initialHeight, holder.container.getLayoutParams().height);
    }

    @Test
    public void folderAdapterDetachedAndAttachedRecycleKeepsConsistentGridHeight() {
        FolderAdapter adapter = new FolderAdapter(ctx);
        adapter.presentation(CategoryView.GRID, true, 2);
        adapter.setItems(sampleFolders());

        // Scenario A: detached recycle
        FrameLayout dummyParent = new FrameLayout(ctx);
        FolderAdapter.Holder holder = adapter.onCreateViewHolder(dummyParent, CategoryView.GRID);
        adapter.onBindViewHolder(holder, 0);
        int initialHeight = holder.container.getLayoutParams().height;
        assertEquals(expectedGridHeight(ctx.getResources().getDisplayMetrics().widthPixels, 2), initialHeight);

        holder.container.layout(0, 0, initialHeight, initialHeight);
        assertNull(holder.container.getParent());
        adapter.onBindViewHolder(holder, 1);
        assertEquals("Detached recycled FolderAdapter holder must not halve height",
                initialHeight, holder.container.getLayoutParams().height);

        // Scenario B: attached RecyclerView (width 1080) with recycled single-column holder (width 540)
        RecyclerView rv = new RecyclerView(ctx);
        rv.layout(0, 0, 1080, 1920);
        adapter.onAttachedToRecyclerView(rv);

        holder.container.layout(0, 0, 540, 540);
        assertNull(holder.container.getParent());
        adapter.onBindViewHolder(holder, 0);
        assertEquals("Attached recycled FolderAdapter holder must use RecyclerView width (1080)",
                expectedGridHeight(1080, 2), holder.container.getLayoutParams().height);

        adapter.onDetachedFromRecyclerView(rv);
    }

    @Test
    public void albumAdapterDetachedAndAttachedRecycleKeepsConsistentGridHeight() {
        AlbumAdapter adapter = new AlbumAdapter(ctx, null);
        adapter.presentation(CategoryView.GRID, 2);
        adapter.setItems(sampleAlbums());

        // Scenario A: detached recycle
        FrameLayout dummyParent = new FrameLayout(ctx);
        AlbumAdapter.Holder holder = adapter.onCreateViewHolder(dummyParent, CategoryView.GRID);
        adapter.onBindViewHolder(holder, 0);
        int initialHeight = holder.container.getLayoutParams().height;
        assertEquals(expectedGridHeight(ctx.getResources().getDisplayMetrics().widthPixels, 2), initialHeight);

        holder.container.layout(0, 0, initialHeight, initialHeight);
        assertNull(holder.container.getParent());
        adapter.onBindViewHolder(holder, 1);
        assertEquals("Detached recycled AlbumAdapter holder must not halve height",
                initialHeight, holder.container.getLayoutParams().height);

        // Scenario B: attached RecyclerView (width 1080) with recycled single-column holder (width 540)
        RecyclerView rv = new RecyclerView(ctx);
        rv.layout(0, 0, 1080, 1920);
        adapter.onAttachedToRecyclerView(rv);

        holder.container.layout(0, 0, 540, 540);
        assertNull(holder.container.getParent());
        adapter.onBindViewHolder(holder, 0);
        assertEquals("Attached recycled AlbumAdapter holder must use RecyclerView width (1080)",
                expectedGridHeight(1080, 2), holder.container.getLayoutParams().height);

        adapter.onDetachedFromRecyclerView(rv);
    }

    @Test
    public void threeColumnGridAndModeSwitchDoNotShrinkHeightToOneThird() {
        RecyclerView rv = new RecyclerView(ctx);
        rv.layout(0, 0, 1080, 1920);
        int expected3Col = expectedGridHeight(1080, 3);
        int expectedList = Ui.dp(ctx, 80);

        // TagAdapter 3 columns + mode switch
        TagAdapter tagAdapter = new TagAdapter(ctx);
        tagAdapter.presentation(CategoryView.GRID, 3);
        tagAdapter.setItems(sampleTags());
        tagAdapter.onAttachedToRecyclerView(rv);
        TagAdapter.Holder tagHolder = tagAdapter.onCreateViewHolder(rv, CategoryView.GRID);
        tagAdapter.onBindViewHolder(tagHolder, 0);
        assertEquals(expected3Col, tagHolder.container.getLayoutParams().height);
        tagHolder.container.layout(0, 0, expected3Col, expected3Col);
        tagAdapter.onBindViewHolder(tagHolder, 1);
        assertEquals("3-col recycled TagAdapter must not shrink to 1/3",
                expected3Col, tagHolder.container.getLayoutParams().height);

        tagAdapter.presentation(CategoryView.LIST, 1);
        tagAdapter.onBindViewHolder(tagHolder, 0);
        assertEquals(expectedList, tagHolder.container.getLayoutParams().height);
        tagAdapter.presentation(CategoryView.GRID, 3);
        tagHolder.container.layout(0, 0, expected3Col, expected3Col);
        tagAdapter.onBindViewHolder(tagHolder, 1);
        assertEquals(expected3Col, tagHolder.container.getLayoutParams().height);

        // FolderAdapter 3 columns
        FolderAdapter folderAdapter = new FolderAdapter(ctx);
        folderAdapter.presentation(CategoryView.GRID, false, 3);
        folderAdapter.setItems(sampleFolders());
        folderAdapter.onAttachedToRecyclerView(rv);
        FolderAdapter.Holder folderHolder = folderAdapter.onCreateViewHolder(rv, CategoryView.GRID);
        folderAdapter.onBindViewHolder(folderHolder, 0);
        folderHolder.container.layout(0, 0, expected3Col, expected3Col);
        folderAdapter.onBindViewHolder(folderHolder, 1);
        assertEquals("3-col recycled FolderAdapter must not shrink to 1/3",
                expected3Col, folderHolder.container.getLayoutParams().height);

        // AlbumAdapter 3 columns
        AlbumAdapter albumAdapter = new AlbumAdapter(ctx, null);
        albumAdapter.presentation(CategoryView.GRID, 3);
        albumAdapter.setItems(sampleAlbums());
        albumAdapter.onAttachedToRecyclerView(rv);
        AlbumAdapter.Holder albumHolder = albumAdapter.onCreateViewHolder(rv, CategoryView.GRID);
        albumAdapter.onBindViewHolder(albumHolder, 0);
        albumHolder.container.layout(0, 0, expected3Col, expected3Col);
        albumAdapter.onBindViewHolder(albumHolder, 1);
        assertEquals("3-col recycled AlbumAdapter must not shrink to 1/3",
                expected3Col, albumHolder.container.getLayoutParams().height);
    }

    @Test
    public void coverCardsAllowsNullParentWithoutNpe() {
        int screenWidth = ctx.getResources().getDisplayMetrics().widthPixels;

        View collectionCard = CoverCards.collection(ctx, null, null, CategoryView.GRID, "Tag", 5, "", null, 2);
        assertNotNull(collectionCard);
        assertEquals(expectedGridHeight(screenWidth, 2), collectionCard.getLayoutParams().height);

        Models.Album album = sampleAlbums().get(0);
        View albumCard = CoverCards.album(ctx, null, null, CategoryView.GRID, album, 3);
        assertNotNull(albumCard);
        assertEquals(expectedGridHeight(screenWidth, 3), albumCard.getLayoutParams().height);

        View boundCard = CoverCards.bind(ctx, null, null, CategoryView.GRID, "Item", "Detail", null);
        assertNotNull(boundCard);
        assertEquals(expectedGridHeight(screenWidth, 2), boundCard.getLayoutParams().height);
    }
}
