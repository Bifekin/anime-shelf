package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
public class SafeFastScrollListViewTest {
    private LibraryDatabaseTest fixture;

    @Before
    public void setup() throws Exception {
        fixture = new LibraryDatabaseTest();
        fixture.setup();
    }

    @Test
    public void trailingButtonLeftOf24dpGutterReceivesClicksWhileGutterAllowsFastScroll() {
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            AtomicInteger deleteClicks = new AtomicInteger(0);
            AtomicBoolean fastScrollIntercepted = new AtomicBoolean(false);

            SafeFastScrollListView list = new SafeFastScrollListView(activity) {
                @Override
                public boolean onInterceptTouchEvent(MotionEvent ev) {
                    boolean intercepted = super.onInterceptTouchEvent(ev);
                    if (isAllowingFastScrollGesture() && ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        fastScrollIntercepted.set(true);
                    }
                    return intercepted;
                }
            };
            list.setFastScrollEnabled(true);
            list.setAdapter(new BaseAdapter() {
                @Override public int getCount() { return 50; }
                @Override public Object getItem(int position) { return "row-" + position; }
                @Override public long getItemId(int position) { return position; }
                @Override public View getView(int position, View convertView, ViewGroup parent) {
                    LinearLayout row = new LinearLayout(activity);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Ui.dp(activity, 12), 0,
                            Ui.dp(activity, SafeFastScrollListView.FAST_SCROLL_GUTTER_DP), 0);
                    row.setMinimumHeight(Ui.dp(activity, 64));
                    View spacer = new View(activity);
                    row.addView(spacer, new LinearLayout.LayoutParams(0, Ui.dp(activity, 64), 1));
                    ImageButton delete = new ImageButton(activity);
                    delete.setTag(position == 0 ? "delete_btn" : "delete_" + position);
                    delete.setOnClickListener(v -> deleteClicks.incrementAndGet());
                    row.addView(delete, new LinearLayout.LayoutParams(Ui.dp(activity, 48), Ui.dp(activity, 48)));
                    return row;
                }
            });

            FrameLayout container = new FrameLayout(activity);
            container.addView(list, new FrameLayout.LayoutParams(360, 600));
            activity.setContentView(container);
            container.measure(
                    View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
            container.layout(0, 0, 360, 600);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            View deleteBtn = list.findViewWithTag("delete_btn");
            assertNotNull(deleteBtn);
            // At mdpi (1dp == 1px), row has 24px right padding and delete button is 48px wide -> [288, 336]
            assertEquals(360 - 24, deleteBtn.getRight());
            assertEquals(360 - 24 - 48, deleteBtn.getLeft());

            // 1. Tap at x = 332px (within Android's 48dp [312, 360] zone, but left of 24dp [336, 360] gutter)
            float buttonRightInside = deleteBtn.getRight() - 4f; // 332px
            float buttonCenterY = (deleteBtn.getTop() + deleteBtn.getBottom()) / 2f;
            assertFalse(list.isInFastScrollGutter(buttonRightInside));
            assertTrue(buttonRightInside >= 360 - 48);

            long now = SystemClock.uptimeMillis();
            MotionEvent downBtn = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, buttonRightInside, buttonCenterY, 0);
            MotionEvent upBtn = MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, buttonRightInside, buttonCenterY, 0);
            try {
                assertTrue(list.shouldMaskFastScroller(downBtn));
                assertTrue(list.dispatchTouchEvent(downBtn));
                assertFalse(list.isAllowingFastScrollGesture());
                assertTrue(list.dispatchTouchEvent(upBtn));
            } finally {
                downBtn.recycle();
                upBtn.recycle();
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, deleteClicks.get());
            assertFalse(fastScrollIntercepted.get());

            // 2. Touch inside the rightmost 24dp gutter [336, 360] hands off to native FastScroller
            float gutterX = 360 - 8f; // 352px
            assertTrue(list.isInFastScrollGutter(gutterX));
            MotionEvent downGutter = MotionEvent.obtain(now + 100, now + 100, MotionEvent.ACTION_DOWN, gutterX, buttonCenterY, 0);
            MotionEvent upGutter = MotionEvent.obtain(now + 100, now + 140, MotionEvent.ACTION_UP, gutterX, buttonCenterY, 0);
            try {
                list.dispatchTouchEvent(downGutter);
                assertTrue(fastScrollIntercepted.get());
                assertTrue(list.isAllowingFastScrollGesture());
                assertFalse(list.shouldMaskFastScroller(downGutter));
                list.dispatchTouchEvent(upGutter);
                assertFalse(list.isAllowingFastScrollGesture());
            } finally {
                downGutter.recycle();
                upGutter.recycle();
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, deleteClicks.get());
        }
    }

    @Test
    public void tagScreensAdoptSafeFastScrollListViewWith24dpRightGutter() throws Exception {
        fixture.db.createTag("测试标签");
        Models.MediaItem item = fixture.media("sample.jpg");

        try (ActivityController<TagManagementActivity> host =
                     Robolectric.buildActivity(TagManagementActivity.class).setup()) {
            TagManagementActivity activity = host.get();
            TaskUi.interactionWorker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(activity.list instanceof SafeFastScrollListView);
            assertTrue(((SafeFastScrollListView) activity.list).isFastScrollActive());
            View row = activity.adapter.getView(0, null, activity.list);
            assertEquals(Ui.dp(activity, SafeFastScrollListView.FAST_SCROLL_GUTTER_DP), row.getPaddingRight());
        }

        String token = SelectionStore.save(fixture.context, Collections.singletonList(item.id));
        try (ActivityController<TagEditorActivity> host = Robolectric.buildActivity(
                TagEditorActivity.class,
                new android.content.Intent(fixture.context, TagEditorActivity.class).putExtra("selection", token)).setup()) {
            TagEditorActivity activity = host.get();
            TaskUi.interactionWorker.submit(() -> {}).get(10, TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(activity.list instanceof SafeFastScrollListView);
            assertEquals(Ui.dp(activity, SafeFastScrollListView.FAST_SCROLL_GUTTER_DP), activity.list.getPaddingRight());
        }

        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = host.get();
            TagGroupEditor.Data data = new TagGroupEditor.Data(fixture.db, 0);
            TagGroupEditor editor = new TagGroupEditor(activity, 0, data, id -> {});
            assertTrue(editor.list instanceof SafeFastScrollListView);
            assertEquals(Ui.dp(activity, SafeFastScrollListView.FAST_SCROLL_GUTTER_DP), editor.list.getPaddingRight());
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }
}
