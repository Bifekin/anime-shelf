package com.animeshelf.app;

import static org.junit.Assert.*;
import static com.animeshelf.app.MediaOverlay.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="zh-rCN-w360dp-h740dp-night-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MediaOverlayTest {
    private static final int FULL = NAME | RESOLUTION | SIZE | DATE;

    private static Models.MediaItem image(int i) {
        var item = new Models.MediaItem();
        item.id = i + 1;
        item.name = i % 3 == 0 ? "海边的蓝色时光_海风与云_差分_高清版.png" : "Star_" + (i+1) + ".jpg";
        item.uri = "content://invalid/sample/" + i;
        item.offline = true;
        item.modelRead = item.hasTags = item.favorite = true;
        item.metadataPending = true;
        item.metadataSaveState = switch (i % 3) {
            case 0 -> "PENDING";
            case 1 -> "CONFLICT";
            default -> "FAILED";
        };
        item.rating = 5 - i % 4;
        item.width = 2160;
        item.height = 3840;
        item.size = 8598323;
        var day = Calendar.getInstance();
        day.set(2026, 11, 28, 12, 0, 0);
        item.dateModified = day.getTimeInMillis();
        day.set(2024, 4, 21, 12, 0, 0);
        item.dateCollected = day.getTimeInMillis();
        day.set(2021, 8, 19, 12, 0, 0);
        item.dateTaken = day.getTimeInMillis();
        item.stackId = 28;
        item.stackVisibleCount = 24;
        return item;
    }

    private static MediaRecyclerView grid(Activity host, int columns) {
        host.getSharedPreferences("display",0).edit().clear().putInt("columns",columns).apply();
        MediaPresentation.saveColumns(host, columns);
        var grid = new MediaRecyclerView(host);
        grid.setItemAnimator(null);
        grid.recyclerAdapter().setOnStackClick(item -> {});
        var data = new MediaAdapter(host);
        var items = new ArrayList<Models.MediaItem>();
        for (int i = 0; i < 120; i++) items.add(image(i));
        data.setItems(items);
        grid.setMediaAdapter(data);
        var query = new LibraryQuery();
        query.grouping = "none";
        grid.configure(query);
        host.setContentView(grid);
        GalleryInteractionTest.layout(grid,360,520);
        // The first visible Activity layout can also schedule a full-window layout.
        GalleryInteractionTest.layout(grid,360,520);
        return grid;
    }

    private static List<String> visible(MediaRecyclerView grid) {
        var bounds = new ArrayList<String>();
        for (int i = 0; i < grid.getChildCount(); i++) {
            View tile = grid.getChildAt(i);
            if (tile.getBottom() <= 0 || tile.getTop() >= grid.getHeight()) continue;
            bounds.add(tile.getTag()+"@"+tile.getLeft()+","+tile.getTop()+","+tile.getRight()+","+tile.getBottom());
        }
        return bounds;
    }

    private static void refresh(MediaRecyclerView grid, MediaOverlay opts) {
        opts.save(grid.getContext());
        grid.refreshPresentation();
        GalleryInteractionTest.layout(grid,360,520);
    }

    private static void capture(MediaRecyclerView grid, String name) throws Exception {
        for (int i = 0; i < grid.getChildCount(); i++) {
            ImageView image = grid.getChildAt(i).findViewById(R.id.image);
            int color = Color.HSVToColor(new float[]{(196+27*i)%360, .45f, .90f});
            image.setImageDrawable(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{color,0xff455276,0xff937d92}));
        }
        var bmp = Bitmap.createBitmap(grid.getWidth(),grid.getHeight(),Bitmap.Config.ARGB_8888);
        try {
            grid.draw(new Canvas(bmp));
            var dir = new File("build/reports/gallery356");
            assertTrue(dir.isDirectory() || dir.mkdirs());
            try (var out = new FileOutputStream(new File(dir,name + ".png"))) {
                assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,out));
            }
        } finally {
            bmp.recycle();
        }
    }

    @Test public void togglesDoNotReplaceMediaResubmitWindowOrChangeDensity() throws Exception {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var grid = grid(host.get(),3);
            var a = grid.recyclerAdapter();
            var original = a.getCurrentList();
            var bounds = visible(grid);
            View tile = grid.getChildAt(0);
            int height = tile.getHeight();
            var art = (ImageView)tile.findViewById(R.id.image);
            var before = art.getDrawable();
            var all = new MediaOverlay(ALL,FULL,false);
            refresh(grid,all);
            assertSame(original,a.getCurrentList());
            assertSame(before,art.getDrawable());
            assertSame(tile,grid.getChildAt(0));
            assertEquals(bounds,visible(grid));
            assertEquals(height,tile.getHeight());
            assertEquals(height,art.getHeight());
            TextView name=tile.findViewById(R.id.mediaFilename);
            assertEquals(height,name.getBottom());
            assertTrue(name.getText().toString().contains(".png"));
            assertTrue(name.getText().toString().contains("2160×3840"));
            assertTrue(name.getText().toString().contains("8.2 MB"));
            assertTrue(name.getText().toString().contains("2026-12-28"));
            assertTrue(name.getTop() >= tile.findViewById(R.id.badgeRating).getBottom());
            capture(grid,"overlay-three");
            assertTrue(name.getText().toString().contains("…"));
            assertEquals(name.getText().toString().indexOf('\n')+1,name.getLayout().getLineStart(1));

            var actions = new ArrayList<String>();
            a.setOnStackClick(m->actions.add("click"+m.id));
            a.setOnStackOpen(id->actions.add("open"+id));
            a.setSelectionState(true, Set.of(1L));
            refresh(grid,new MediaOverlay(ALL,FULL,true));
            assertEquals(bounds,visible(grid));
            assertEquals(height,art.getHeight());
            assertEquals(View.VISIBLE,tile.findViewById(R.id.selectionOverlay).getVisibility());
            assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeOffline).getVisibility());
            assertEquals(View.GONE,tile.findViewById(R.id.badgeRating).getVisibility());
            assertEquals(View.GONE,name.getVisibility());
            var holder=grid.getChildViewHolder(tile);
            TextView badge=ReflectionHelpers.getField(holder,"stackBadge");
            View hit=ReflectionHelpers.getField(holder,"stackBadgeHit");
            assertEquals("⧉",badge.getText().toString());
            assertTrue(hit.performClick());
            assertTrue(hit.performLongClick());
            assertEquals(List.of("click1","open28"),actions);
            capture(grid,"overlay-clean");
            refresh(grid,all);
            assertEquals("⧉ 24",badge.getText().toString());
            assertEquals(View.VISIBLE,name.getVisibility());
            assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeRating).getVisibility());
            refresh(grid,DEFAULT);
            assertEquals(View.GONE,name.getVisibility());
            assertEquals(art.getBottom(),tile.findViewById(R.id.badgeRating).getBottom());
        }
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h740dp-notnight-mdpi",fontScale=1.5f)
    public void narrowImagesKeepSubjectAndOneBottomLine() throws Exception {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var grid = grid(host.get(),6);
            var bounds = visible(grid);
            refresh(grid,new MediaOverlay(ALL,FULL,false));
            assertEquals(bounds,visible(grid));
            View tile=grid.getChildAt(0);
            TextView caption=tile.findViewById(R.id.mediaFilename);
            assertEquals(1,caption.getLineCount());
            assertEquals(tile.getHeight(),caption.getBottom());
            assertTrue(caption.getHeight()<tile.getHeight()/2);
            assertTrue(caption.getTop()>=tile.findViewById(R.id.badgeRating).getBottom());
            assertTrue(caption.getText().toString().endsWith(".png"));
            capture(grid,"overlay-six");
        }
    }

    @Test public void individualFieldsDoNotLeakOtherValuesAndNameOnlyStaysAtBottom() throws Exception {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var grid=grid(host.get(),2);
            View tile=grid.getChildAt(0);
            TextView caption=tile.findViewById(R.id.mediaFilename);
            int[] fields={NAME,SIZE,RESOLUTION,DATE,COLLECTED,TAKEN};
            String[] expected={image(0).name,"8.2 MB","2160×3840","2026-12-28","2024-05-21","2021-09-19"};
            for (int i=0;i<fields.length;i++) {
                refresh(grid,new MediaOverlay(0,fields[i],false));
                assertEquals(expected[i],caption.getText().toString().replace("\n",""));
                if (fields[i]!=NAME) assertEquals(1,caption.getLineCount());
                assertTrue(caption.getHeight()*2<=tile.getHeight());
                assertEquals(tile.getHeight(),caption.getBottom());
                assertEquals(View.GONE,tile.findViewById(R.id.badgeFav).getVisibility());
                if (i==0) capture(grid,"overlay-name");
            }
            refresh(grid,new MediaOverlay(ALL,FULL,false));
            assertEquals(caption.getText().toString().split("\n").length,caption.getLineCount());
            assertTrue(caption.getText().toString().contains("2160×3840  8.2 MB  2026-12-28"));
            capture(grid,"overlay-two");
            assertEquals(caption.getText().toString().indexOf('\n')+1,caption.getLayout().getLineStart(1));
            grid.setPresentationEnabled(false);
            GalleryInteractionTest.layout(grid,360,520);
            assertEquals(image(0).name,caption.getText().toString());
            assertEquals(View.GONE,tile.findViewById(R.id.badgeRating).getVisibility());
        }
    }

    @Test public void filenamesWrapAtThreeColumnsAndPriorityTemporarilyMasksOtherBottomFields() throws Exception {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var grid=grid(host.get(),3);
            var bounds=visible(grid);
            var tile=grid.getChildAt(0);
            TextView caption=tile.findViewById(R.id.mediaFilename);
            refresh(grid,new MediaOverlay(ALL,NAME,false));
            assertTrue(caption.getLineCount()>1);
            assertEquals(image(0).name,caption.getText().toString().replace("\n",""));
            assertEquals(tile.getHeight(),caption.getBottom());
            assertTrue(caption.getHeight()*2<=tile.getHeight());
            assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeRating).getVisibility());
            capture(grid,"overlay-name-three");

            var priority=new MediaOverlay(ALL,DATE|SIZE,false,true);
            refresh(grid,priority);
            assertEquals(bounds,visible(grid));
            assertEquals(priority,MediaOverlay.read(host.get()));
            assertEquals(image(0).name,caption.getText().toString().replace("\n",""));
            assertEquals(View.GONE,tile.findViewById(R.id.badgeRating).getVisibility());
            assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeOffline).getVisibility());
            assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeFav).getVisibility());
            capture(grid,"overlay-name-priority");
            refresh(grid,new MediaOverlay(ALL,DATE|SIZE,true,true));
            assertEquals(View.GONE,caption.getVisibility());
            refresh(grid,new MediaOverlay(ALL,DATE|SIZE,false));
            assertEquals(View.VISIBLE,tile.findViewById(R.id.badgeRating).getVisibility());
            assertFalse(caption.getText().toString().contains(".png"));
            assertTrue(caption.getText().toString().contains("2026-12-28"));
        }
    }

    @Test public void longNamesFitHalfTheTileAndRetainSuffixWithoutSplittingSurrogates() throws Exception {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var grid=grid(host.get(),3);
            var data=grid.mediaAdapter();
            var item=image(0);
            item.name="海🎐风".repeat(36)+"_012.webp";
            data.setItems(List.of(item));
            refresh(grid,new MediaOverlay(ALL,FULL,false,true));
            View tile=grid.getChildAt(0);
            TextView caption=tile.findViewById(R.id.mediaFilename);
            var text=caption.getText().toString();
            assertTrue(text,text.contains("…"));
            assertTrue(text,text.endsWith(".webp"));
            assertFalse(text.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff));
            assertTrue(caption.getHeight()*2<=tile.getHeight());
            assertTrue(caption.getLineCount()>1);
            assertEquals(tile.getHeight(),caption.getBottom());
            capture(grid,"overlay-long-name");
        }
    }

    @Test public void shortVideoKeepsStarsAndNameClearOfPlayGlyph() throws Exception {
        try (var host=Robolectric.buildActivity(Activity.class).setup().visible()) {
            var grid=grid(host.get(),6);
            var data=grid.mediaAdapter();
            var item=image(0);
            item.video=true;
            item.offline=false;
            item.width=1920;
            item.height=1080;
            // Give this synthetic item a cached poster. No provider or decoder is required.
            var loader=ThumbnailLoader.get(host.get());
            loader.memory.put(ThumbnailLoader.key(item.uri,MediaAdapter.thumbBucket(grid.mediaSide()),
                    ThumbnailLoader.mediaVersion(item),true),Bitmap.createBitmap(60,36,Bitmap.Config.ARGB_8888));
            data.setItems(List.of(item));
            new MediaPresentation("waterfall",6,false,false,2,true).save(host.get());
            refresh(grid,new MediaOverlay(ALL,FULL,false));
            View tile=grid.getChildAt(0);
            View video=tile.findViewById(R.id.badgeVideo);
            View stars=tile.findViewById(R.id.badgeRating);
            View row=tile.findViewById(R.id.badgeStateRow);
            assertEquals(View.VISIBLE,video.getVisibility());
            assertTrue(video.getLeft()>=row.getRight()||video.getTop()>=row.getBottom());
            assertTrue(video.getBottom()<=stars.getTop());
            assertTrue(stars.getBottom()<=tile.findViewById(R.id.mediaFilename).getTop());
            refresh(grid,DEFAULT);
            assertTrue(video.getTop()>=row.getBottom());
            assertEquals(0,((android.widget.FrameLayout.LayoutParams)stars.getLayoutParams()).bottomMargin);
        }
    }

    @Test public void backupRoundTripPreservesOptInsAndLegacyNameKey() throws Exception {
        var f = new LibraryDatabaseTest();
        f.setup();
        f.media("caption.jpg");
        var c = f.context;
        var prefs=c.getSharedPreferences("display",0);
        prefs.edit().clear().putBoolean("showFilenames",true).commit();
        var old=Uri.fromFile(File.createTempFile("before-captions-", ".zip",c.getCacheDir()));
        LibraryBackup.export(c,old,false);
        var picked=new MediaOverlay(TAGS|MODEL,DATE|RESOLUTION,true,true);
        picked.save(c);
        MediaPresentation.saveListDetails(c, COLLECTED, true);
        var current=Uri.fromFile(File.createTempFile("captions-", ".zip",c.getCacheDir()));
        LibraryBackup.export(c,current,false);
        LibraryBackup.restore(c,LibraryBackup.inspect(c,old));
        assertEquals(new MediaOverlay(ALL,NAME,false),MediaOverlay.read(c));
        LibraryBackup.restore(c,LibraryBackup.inspect(c,current));
        assertEquals(picked,MediaOverlay.read(c));
        assertEquals(COLLECTED,MediaPresentation.listDateField(c));
        prefs.edit().putBoolean("showFilenames",true).commit();
        assertEquals(new MediaOverlay(TAGS|MODEL,DATE|RESOLUTION|NAME,true,true),MediaOverlay.read(c));
    }

    @Test public void malformedMasksReturnToSafeDefaults() {
        var c = RuntimeEnvironment.getApplication();
        c.getSharedPreferences("display",0).edit().clear().putLong("mediaOptionalBadges",1)
                .putInt("mediaCaptionDetails",-1).putString("mediaCleanBrowsing","bad").commit();
        assertEquals(DEFAULT,MediaOverlay.read(c));
    }
}
