package com.animeshelf.app;

import android.app.Activity;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class StackUiTest {
    @Test public void scopePillKeepsItsTouchTargetAndPaddingInLightTheme(){
        verifyScopePill();
    }

    @Test @Config(qualifiers="night")
    public void scopePillKeepsItsTouchTargetAndPaddingInDarkTheme(){
        verifyScopePill();
    }

    private static void verifyScopePill(){
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            StackUi.setWholeGroupEnabled(activity,true);
            StackSelection selection=new StackSelection();
            selection.use(Map.of(1L,new StackSelection.Card(9L,7)));
            selection.add(1L);
            LinearLayout bar=SelectionUi.top(activity,()->List.of(1L),LibraryQuery::new);
            FrameLayout button=(FrameLayout)bar.getChildAt(0);
            TextView label=(TextView)button.getChildAt(0);
            var params=(LinearLayout.LayoutParams)button.getLayoutParams();
            assertEquals(Ui.dp(activity,44),params.height);
            assertEquals(Ui.dp(activity,4),params.getMarginEnd());
            assertTrue(button.isClickable());
            assertFalse(label.isClickable());

            SelectionUi.updateScope(bar,selection);
            assertEquals("7",label.getText().toString());
            assertEquals(activity.getString(R.string.stack_scope_whole,7),button.getContentDescription());
            verifyLabel(activity,button,label,0xebffffff,GalleryPalette.toolbar(activity));
            Drawable wholeShape=label.getBackground();
            Drawable wholeIcon=label.getCompoundDrawablesRelative()[0];
            selection.add(2L);
            SelectionUi.updateScope(bar,selection);
            assertEquals("8",label.getText().toString());
            assertSame(wholeShape,label.getBackground());
            assertSame(wholeIcon,label.getCompoundDrawablesRelative()[0]);

            assertTrue(button.performClick());
            assertFalse(StackUi.wholeGroupEnabled(activity));
            assertEquals("2",label.getText().toString());
            assertEquals(activity.getString(R.string.stack_scope_single,2),button.getContentDescription());
            verifyLabel(activity,button,label,0x38000000,0xe0ffffff);
            assertNotSame(wholeShape,label.getBackground());

            selection.remove(1L);
            SelectionUi.updateScope(bar,selection);
            assertEquals(View.GONE,button.getVisibility());
        }
    }

    private static void verifyLabel(Activity activity,FrameLayout button,TextView label,int background,int color){
        assertEquals(Ui.dp(activity,30),label.getLayoutParams().height);
        assertEquals(Ui.dp(activity,8),label.getPaddingStart());
        assertEquals(Ui.dp(activity,8),label.getPaddingEnd());
        assertNull(label.getCompoundDrawablesRelative()[0]);
        assertFalse(label.getIncludeFontPadding());
        var fill=((GradientDrawable)label.getBackground()).getColor();
        assertNotNull(fill);
        assertEquals(background,fill.getDefaultColor());
        assertEquals(color,label.getCurrentTextColor());
        int backing=androidx.core.graphics.ColorUtils.compositeColors(background,GalleryPalette.toolbar(activity));
        assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(label.getCurrentTextColor(),backing)>=4.5);
        assertTrue(button.getMinimumWidth()>=Ui.dp(activity,44));
        button.forceLayout();
        label.forceLayout();
        button.measure(View.MeasureSpec.UNSPECIFIED,
                View.MeasureSpec.makeMeasureSpec(Ui.dp(activity,44),View.MeasureSpec.EXACTLY));
        assertEquals(Ui.dp(activity,30),label.getMeasuredHeight());
        assertEquals(1,label.getLayout().getLineCount());
        int contentWidth=label.getMeasuredWidth()-label.getCompoundPaddingLeft()-label.getCompoundPaddingRight();
        assertTrue(label.getLayout().getLineWidth(0)<=contentWidth+1);
        assertTrue(label.getMeasuredWidth()<=button.getMeasuredWidth());
    }
}
