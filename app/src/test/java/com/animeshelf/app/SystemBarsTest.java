package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Insets;
import android.graphics.drawable.Drawable;
import android.view.*;
import android.widget.FrameLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34,35}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SystemBarsTest {
    WindowInsets insets(int top){return new WindowInsets.Builder().setSystemWindowInsets(Insets.of(0,top,0,0)).build();}
    @Test public void statusInsetMustAlsoPaintTheWindowBehindRestoredContent(){
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=activity.get();FrameLayout content=new FrameLayout(a);a.setContentView(content);Ui.blueChrome(a,content);content.dispatchApplyWindowInsets(insets(32));
            Drawable background=a.getWindow().getDecorView().getBackground();
            assertTrue("The window must paint the area behind restored content",background instanceof Ui.SystemBarBackground);
            int top=((Ui.SystemBarBackground)background).top;
            assertEquals(GalleryPalette.toolbar(a),top);
            assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(android.graphics.Color.WHITE,top)>=4.5);
            assertEquals(32,((Ui.SystemBarBackground)background).height);
        }
    }
    @Test public void redispatchingConsumedInsetsMustNotEraseTheStatusStrip(){
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=activity.get();FrameLayout content=new FrameLayout(a);a.setContentView(content);Ui.blueChrome(a,content);content.dispatchApplyWindowInsets(insets(32));content.dispatchApplyWindowInsets(insets(0));
            assertEquals(32,((Ui.SystemBarBackground)content.getBackground()).height);assertEquals(0,a.getWindow().getDecorView().getSystemUiVisibility()&View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
    }
}
