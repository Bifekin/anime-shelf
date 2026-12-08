package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TitleCountLayoutTest {
    private LibraryDatabaseTest fixture;

    @Before
    public void setup() throws Exception {
        fixture = new LibraryDatabaseTest();
        fixture.setup();
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void shortTitleSitsFlushAndLongTitleMarqueesWithoutClippingCount() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            TitleCountLayout layout = new TitleCountLayout(activity);
            TextView title = new TextView(activity);
            title.setId(R.id.title);
            title.setTextSize(18);
            MarqueeTitleUi.enable(title);
            TextView count = new TextView(activity);
            count.setId(R.id.titleCount);
            count.setTextSize(18);
            count.setSingleLine(true);
            layout.addView(title);
            layout.addView(count);

            // 1. Short title: flush adjacent, count immediately follows title
            title.setText("壁纸");
            count.setText(" (128)");
            GalleryInteractionTest.layout(layout, 240, 56);
            assertEquals(0, title.getLeft());
            assertEquals(title.getRight(), count.getLeft());
            assertTrue(count.getMeasuredWidth() > 0);
            assertTrue(count.getRight() < 240);

            // 2. Long title: count keeps full width pinned at trailing edge, title gets exact remainder
            int fullCountWidth = count.getMeasuredWidth();
            title.setText("这是一个非常非常非常非常非常长的相册标题需要跑马灯循环展示");
            GalleryInteractionTest.layout(layout, 240, 56);
            assertEquals(fullCountWidth, count.getMeasuredWidth());
            assertEquals(240 - fullCountWidth, title.getMeasuredWidth());
            assertEquals(title.getRight(), count.getLeft());
            assertEquals(240, count.getRight());
            assertEquals(TextUtils.TruncateAt.MARQUEE, title.getEllipsize());
            assertEquals(-1, title.getMarqueeRepeatLimit());
            assertTrue(title.isSelected());
            assertTrue(title.isHorizontalFadingEdgeEnabled());
        }
    }

    @Test
    public void galleryActivityPinsCountAndTogglesMarqueeBetweenNormalAndSelectionModes() throws Exception {
        Models.MediaItem m1 = fixture.media("alpha.jpg");
        Models.MediaItem m2 = fixture.media("beta.jpg");
        long tagId = fixture.db.createTag("超长测试标签名称用于验证跑马灯与固定数量");
        fixture.db.addTagToMedia(m1.id, tagId, "MANUAL", 1);
        fixture.db.addTagToMedia(m2.id, tagId, "MANUAL", 1);

        Intent intent = new Intent(fixture.context, GalleryActivity.class)
                .putExtra("mode", "tag")
                .putExtra("id", tagId)
                .putExtra("title", "# 超长测试标签名称用于验证跑马灯与固定数量");
        try (ActivityController<GalleryActivity> host = Robolectric.buildActivity(GalleryActivity.class, intent).setup()) {
            GalleryActivity activity = host.get();
            java.lang.reflect.Field pagerField = GalleryActivity.class.getDeclaredField("pager");
            pagerField.setAccessible(true);
            PagedGrid pager = (PagedGrid) pagerField.get(activity);
            for (int i = 0; i < 3; i++) {
                pager.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
            }

            TextView title = activity.findViewById(R.id.title);
            TextView titleCount = activity.findViewById(R.id.titleCount);
            View container = activity.findViewById(R.id.titleContainer);
            assertNotNull(container);
            assertTrue(container instanceof TitleCountLayout);
            assertEquals("# 超长测试标签名称用于验证跑马灯与固定数量", title.getText().toString());
            assertEquals(" (2)", titleCount.getText().toString());
            assertEquals(View.VISIBLE, titleCount.getVisibility());
            assertEquals(TextUtils.TruncateAt.MARQUEE, title.getEllipsize());
            assertTrue(title.isSelected());

            // Expanding filename search hides the whole TitleCountLayout container
            activity.findViewById(R.id.btnSearch).performClick();
            assertEquals(View.GONE, container.getVisibility());
            activity.findViewById(R.id.btnSearch).performClick();
            assertEquals(View.VISIBLE, container.getVisibility());

            // Entering selection mode hides titleCount and disables marquee
            java.lang.reflect.Field dragField = GalleryActivity.class.getDeclaredField("drag");
            dragField.setAccessible(true);
            ((SelectionDrag) dragField.get(activity)).begin(0);
            assertEquals(View.GONE, titleCount.getVisibility());
            assertEquals(TextUtils.TruncateAt.END, title.getEllipsize());
            assertEquals("1/2", title.getText().toString());

            // Exiting selection mode restores titleCount and marquee
            activity.onBackPressed();
            assertEquals(View.VISIBLE, titleCount.getVisibility());
            assertEquals(" (2)", titleCount.getText().toString());
            assertEquals(TextUtils.TruncateAt.MARQUEE, title.getEllipsize());
            assertTrue(title.isSelected());
        }
    }

    @Test
    public void viewerActivityEnablesMarqueeOnFilenameTitle() throws Exception {
        Models.MediaItem item = fixture.media("super_long_anime_illustration_wallpaper_2026_final_v2.png");
        Intent intent = new Intent(fixture.context, ViewerActivity.class)
                .putExtra("ids", new long[]{item.id})
                .putExtra("index", 0);
        try (ActivityController<ViewerActivity> host = Robolectric.buildActivity(ViewerActivity.class, intent).setup()) {
            ViewerActivity activity = host.get();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            TextView title = activity.findViewById(R.id.title);
            assertEquals(item.name, title.getText().toString());
            assertEquals(TextUtils.TruncateAt.MARQUEE, title.getEllipsize());
            assertEquals(-1, title.getMarqueeRepeatLimit());
            assertTrue(title.isSelected());
            assertTrue(title.isHorizontalFadingEdgeEnabled());
        }
    }
}
