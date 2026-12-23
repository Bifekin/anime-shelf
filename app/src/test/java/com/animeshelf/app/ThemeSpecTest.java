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
        assertEquals(68,original.mask);
        assertEquals(12,original.blur);
        assertEquals(85,original.opacity);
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
        assertEquals(-1,after.selectedPreset());
        assertEquals(0,after.blur);
        assertEquals(45,after.mask);
        assertEquals(70,after.opacity);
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
