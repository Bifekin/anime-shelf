package com.animeshelf.app;

import android.app.Dialog;
import android.view.KeyEvent;
import java.time.Duration;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class HomeBackTest {
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();}
    private static Dialog menu(){
        Dialog menu=ShadowDialog.getLatestDialog();
        assertTrue(menu.isShowing());assertNotNull(menu.findViewById(R.id.navigationAll));return menu;
    }
    private static void back(Dialog menu){
        menu.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BACK));
        menu.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_BACK));
        assertFalse(menu.isShowing());
    }
    @Test public void consecutiveBackOpensMenuThenExits(){
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity main=host.get();main.onBackPressed();Dialog drawer=menu();
            assertEquals("再按一次返回退出",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
            assertFalse(main.isFinishing());ShadowSystemClock.advanceBy(Duration.ofMillis(900));back(drawer);
            assertFalse(drawer.isShowing());assertTrue(main.isFinishing());
        }
    }
    @Test public void lingeringInMenuDisarmsExitAndNextBackStartsAgain(){
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity main=host.get();main.onBackPressed();Dialog drawer=menu();
            ShadowSystemClock.advanceBy(Duration.ofMillis(MainActivity.BACK_EXIT_INTERVAL_MS+1));back(drawer);
            assertFalse(main.isFinishing());assertFalse(drawer.isShowing());
            main.onBackPressed();back(menu());assertTrue(main.isFinishing());
        }
    }
    @Test public void iconOpenedMenuAndOutsideTapNeverExit(){
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity main=host.get();main.findViewById(R.id.btnNavigation).performClick();back(menu());
            assertFalse(main.isFinishing());
            main.onBackPressed();menu().cancel();assertFalse(main.isFinishing());
            main.findViewById(R.id.btnNavigation).performClick();back(menu());assertFalse(main.isFinishing());
        }
    }
    @Test public void returningFromBackgroundDoesNotReuseAnExitGesture(){
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity main=host.get();main.onBackPressed();Dialog drawer=menu();
            host.pause().resume();back(drawer);assertFalse(main.isFinishing());
        }
    }
}
