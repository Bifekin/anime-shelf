package com.animeshelf.app;

import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import androidx.core.graphics.ColorUtils;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class GalleryPaletteTest {
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();}
    @Test public void presetsAndCustomColorsStayLegibleInBothModes(){
        var prefs=RuntimeEnvironment.getApplication().getSharedPreferences("display",0);
        for(String theme:List.of("light","dark")){
            prefs.edit().putString("theme",theme).commit();
            try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
                var a=host.get();
                assertEquals(theme.equals("light"),Ui.isLight(a));
                var keys=new ArrayList<>(List.of("#FFFFFF","#000000","#00FF00","#D92853","#888888"));
                for(var p:GalleryPalette.OPTIONS)keys.add(p.key());
                for(String key:keys){
                    var colors=new GalleryPalette(a,key);
                    assertEquals(key,colors.key);
                    assertTrue(theme+key,ColorUtils.calculateContrast(colors.onFill,colors.fill)>=4.5);
                    if(!colors.classic)assertTrue(theme+key,ColorUtils.calculateContrast(colors.fill,a.getColor(R.color.ink))>=1.85);
                    assertTrue(theme+key,ColorUtils.calculateContrast(Color.WHITE,colors.bar)>=4.5);
                    if(!colors.classic)assertTrue(theme+key,ColorUtils.calculateContrast(colors.accent,a.getColor(R.color.surface2))>=4.5);
                }
                assertTrue(new GalleryPalette(a,"#broken").classic);
            }
        }
    }
    @Test public void choiceRemainsCheckableWithoutAVisibleCheckAndDoesNotResize(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();a.showFilters("common");
            View page=a.panel.sheet.findViewById(android.R.id.content);
            CheckBox score=page.findViewWithTag("rating:2");
            assertTrue(score.isChecked());assertNull(score.getButtonDrawable());
            for(var drawable:score.getCompoundDrawablesRelative())assertNull(drawable);
            score.measure(0,0);int size=score.getMeasuredWidth();
            assertEquals(Math.max(Ui.dp(a,30),score.getLineHeight()+Ui.dp(a,6)),score.getMeasuredHeight());
            int text=score.getCurrentTextColor();
            score.performClick();score.measure(0,0);
            assertFalse(score.createAccessibilityNodeInfo().isChecked());
            assertNotEquals(text,score.getCurrentTextColor());assertEquals(size,score.getMeasuredWidth());
            score.performClick();assertTrue(score.createAccessibilityNodeInfo().isChecked());
            assertFalse(a.panel.draft.spec.filters.containsKey("ratingSet"));
        }
    }
    @Test public void catalogAndTagSearchHaveIdenticalUntintedBackgrounds(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();var ui=new SearchStyle(a);
            for(var field:List.of(new EditText(a),TagUi.field(a,"搜索名称或路径"))){
                ui.searchField(field);assertNull(field.getBackgroundTintList());
                assertEquals(ui.tone,((android.graphics.drawable.GradientDrawable)field.getBackground()).getColor().getDefaultColor());
                assertEquals(ui.ink,field.getCurrentTextColor());assertEquals(ui.muted,field.getCurrentHintTextColor());
            }
        }
    }
    @Test public void selectingAPresetIsStagedAndInvalidHexCannotCommit(){
        try(var host=Robolectric.buildActivity(ToolsActivity.class).setup()){
            var a=host.get();var original=GalleryPalette.stored(a);
            GalleryPalette.choose(a);
            AlertDialog d=(AlertDialog)ShadowDialog.getLatestDialog();
            d.findViewById(android.R.id.content).findViewWithTag("graphite").performClick();
            d.cancel();assertEquals(original,GalleryPalette.stored(a));
            GalleryPalette.choose(a);d=(AlertDialog)ShadowDialog.getLatestDialog();
            EditText input=d.findViewById(android.R.id.content).findViewWithTag("customAccent");
            input.setText("z1");d.getButton(-1).performClick();
            assertTrue(d.isShowing());assertNotNull(input.getError());assertEquals(original,GalleryPalette.stored(a));
            input.setText("ffaa22");d.getButton(-1).performClick();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals("#FFAA22",GalleryPalette.stored(host.get()));
            assertEquals("#FFAA22",GalleryPalette.of(host.get()).key);
        }
    }
}