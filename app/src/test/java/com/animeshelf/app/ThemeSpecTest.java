package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.UUID;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ThemeSpecTest {
    Context app;
    SharedPreferences display;

    @Before public void start() {
        app=RuntimeEnvironment.getApplication();
        display=app.getSharedPreferences("display",0);
        display.edit().clear().apply();
    }

    @Test public void openingIsReadOnlyAndUsesAllExistingPreferences() {
        ThemeSpec original=ThemeSpec.load(app);
        assertTrue(original.same(ThemeSpec.defaults()));
        assertEquals(20,original.mask);
        assertEquals(0,original.blur);
        assertEquals(35,original.opacity);
        assertTrue(original.enhance);
        assertFalse(original.allPages);
        assertFalse(ThemeSpec.hasArt(app,true));
        assertEquals(-1,original.selectedPreset());
        assertTrue(display.getAll().isEmpty());
        display.edit().putString("theme","system").putString(GalleryPalette.PREF,"#FF7240")
                .putString(GalleryTone.PREF,"fstop").apply();
        ThemeSpec existing=ThemeSpec.load(app);
        assertEquals("system",existing.mode);
        assertEquals("#FF7240",existing.accent);
        assertEquals("fstop",existing.tone);
        assertEquals(-1,existing.selectedPreset());
        ThemeSpec draft=existing.copy();
        draft.preset(4);
        assertEquals("system",draft.mode);
        assertTrue(ThemeSpec.load(app).same(existing));
    }

    @Test public void wallpaperScopeIsOptInAndIndependentOfImagesAndPresets() throws Exception {
        String key="themeWallpaperScope";
        display.edit().putString(key,"unknown").apply();
        assertFalse(ThemeSpec.load(app).allPages);
        display.edit().putInt(key,1).apply();
        ThemeSpec old=ThemeSpec.load(app);
        assertFalse(old.allPages);
        ThemeSpec next=old.copy();
        next.allPages=true;
        assertFalse(next.same(old));
        assertTrue(next.copy().allPages);
        next.save(app);
        assertEquals("all",display.getString(key,""));
        assertFalse(ThemeSpec.deviceOnly(key));
        long rev=ThemeSpec.revision(app);
        next.copy().save(app);
        assertEquals(rev,ThemeSpec.revision(app));
        for(int i=0;i<ThemeSpec.NAMES.length;i++){
            next.preset(i);
            assertTrue(next.allPages);
        }
        next.save(app);
        ThemeSpec.detachImages(app);
        assertTrue(ThemeSpec.load(app).allPages);
        ThemeSpec.defaults().save(app);
        assertEquals("browse",display.getString(key,""));
        assertFalse(ThemeSpec.load(app).allPages);
    }

    @Test public void recipesPreserveDayNightAndCustomEditsRoundTrip() throws Exception {
        int[] night={0xff101218,0xff1b141d,0xff101e1c,0xff161324,Color.BLACK,0xff303f79};
        int[] day={0xfff8fafc,0xfffff5f7,0xffeaf4ef,0xfff5f3ff,Color.WHITE,0xffeef1fb};
        ThemeSpec s=ThemeSpec.defaults();
        for(int i=0;i<6;i++){
            s.mode="dark";
            s.preset(i);
            assertEquals(i,s.selectedPreset());
            assertEquals(night[i],s.palette(app).tone.page);
            s.mode="light";
            assertEquals(day[i],s.palette(app).tone.page);
            s.save(app);
            s.save(app);
            assertEquals(i+1,ThemeSpec.revision(app));
            assertTrue(s.same(ThemeSpec.load(app)));
        }
        s.blur=0;s.opacity=70;s.mask=45;
        s.save(app);
        ThemeSpec after=ThemeSpec.load(app);
        assertTrue(after.same(s));
        assertEquals(5,after.selectedPreset());
        assertEquals(0,after.blur);
        assertEquals(45,after.mask);
        assertEquals(70,after.opacity);
    }

    @Test public void upgradingOldImagesAndRecipesKeepsExplicitValuesAndRestoresMissingOnes() {
        String id=UUID.randomUUID().toString();
        display.edit().putString("themeBackgroundId",id).putBoolean("themeLocalEnabled",true)
                .putFloat("themeLocalX",.76f).putFloat("themeLocalHeadX",.34f).apply();
        ThemeSpec old=ThemeSpec.load(app);
        assertEquals(id,old.background);
        assertFalse(old.allPages);
        assertFalse(ThemeSpec.hasScope(app));
        assertEquals(68,old.mask);
        assertEquals(12,old.blur);
        assertEquals(85,old.opacity);
        assertEquals(.76f,old.bgX,0f);
        assertEquals(.34f,old.headX,0f);
        assertFalse(display.contains("themeEnhance"));
        display.edit().putInt("themeRecipe",5).apply();
        ThemeSpec sparse=ThemeSpec.load(app);
        assertEquals(5,sparse.selectedPreset());
        assertEquals(72,sparse.mask);
        assertEquals(92,sparse.opacity);
        assertEquals(12,sparse.blur);
        display.edit().putInt("themeMask",0).putInt("themeOpacity",0).putInt("themeBlur",0).apply();
        ThemeSpec transparent=ThemeSpec.load(app);
        assertEquals(0,transparent.mask);
        assertEquals(0,transparent.opacity);
        assertEquals(0,transparent.blur);
        assertEquals(5,transparent.selectedPreset());
    }

    @Test public void colorsNeverRewriteWallpaperAndAllPercentagesRoundTrip() throws Exception {
        ThemeSpec s=ThemeSpec.defaults();
        ThemeSpec changed=s.copy();
        changed.enhance=false;
        assertFalse(s.same(changed));
        changed.save(app);
        assertTrue(changed.same(ThemeSpec.load(app)));
        assertFalse(ThemeSpec.deviceOnly("themeEnhance"));
        s.headerMode=1;
        for(int i:new int[]{1,5,0,2,3}){
            s.preset(i);
            assertEquals(20,s.mask);
            assertEquals(35,s.opacity);
            assertEquals(0,s.blur);
            assertEquals(1,s.headerMode);
            assertEquals(i,s.selectedPreset());
        }
        s.blur=19;
        for(int v:new int[]{0,1,50,99,100}){
            s.mask=v;
            s.opacity=100-v;
            s.preset(5);
            s.save(app);
            ThemeSpec saved=ThemeSpec.load(app);
            assertEquals(v,saved.mask);
            assertEquals(100-v,saved.opacity);
            assertEquals(19,saved.blur);
            assertEquals(5,saved.selectedPreset());
        }
    }

    @Test public void restoringDisplayInvalidatesAnyOutstandingEditor() {
        long revision=ThemeSpec.revision(app);
        ThemeSpec old=ThemeSpec.load(app);
        old.preset(2);
        ThemeSpec.detachImages(app);
        assertThrows(IOException.class,()->old.save(app,revision));
        assertTrue(ThemeSpec.defaults().same(ThemeSpec.load(app)));
    }

    @Test public void missingReplacementCannotPublishPartOfADraft() throws Exception {
        ThemeSpec s=ThemeSpec.load(app);
        s.preset(2);
        s.save(app);
        ThemeSpec other=s.copy();
        other.preset(1);
        other.enabled=true;
        other.background=UUID.randomUUID().toString();
        assertThrows(IOException.class,()->other.save(app));
        assertTrue(s.same(ThemeSpec.load(app)));
        assertEquals(1,ThemeSpec.revision(app));
    }

    @Test public void independentBannerDoesNotBecomeTheFallbackWhenFollowHasNoImage() throws Exception {
        ThemeSpec s=ThemeSpec.defaults();
        s.background=UUID.randomUUID().toString();
        s.header=UUID.randomUUID().toString();
        s.headerMode=2;s.headY=.78f;s.bgY=.12f;
        assertFalse(s.hasBackground());
        assertEquals(s.header,s.headerId());
        s.headerMode=1;
        assertEquals("",s.headerId());
        s.enabled=true;
        assertEquals(s.background,s.headerId());
        s.preset(4);
        s.save(app);
        assertEquals("",s.headerId());
        assertFalse(s.enabled);
        assertTrue(s.same(ThemeSpec.load(app)));
        assertNotEquals(s.header,s.background);
    }
}
