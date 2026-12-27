package com.animeshelf.app;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.File;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w360dp-h800dp-mdpi")
public class MediaPresentationTest {
    Context context;
    SharedPreferences prefs;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        prefs = context.getSharedPreferences("display", 0);
        prefs.edit().clear().commit();
    }

    @Test public void oldBorderlessKeepsColumnsAndFitEvenAfterPinch() {
        prefs.edit().putString("layoutMode", "borderless").putInt("columns", 5)
                .putBoolean("fit", true).putBoolean("showFilenames", true).commit();
        var before = MediaPresentation.read(context);
        assertEquals(new MediaPresentation("grid", 5, true, true, 0, true), before);
        assertEquals(5, before.resolvedColumns(context, 360));
        assertFalse(prefs.contains(MediaPresentation.GAP));
        MediaPresentation.saveColumns(context, 1);
        assertEquals(new MediaPresentation("grid", 1, false, true, 0, true), MediaPresentation.read(context));
        assertEquals(2, MediaPresentation.compactColumns(context));
    }

    @Test public void oldOneColumnStaysSingleAndOriginalLayoutStaysNatural() {
        prefs.edit().putInt("columns", 1).commit();
        assertEquals(1, MediaPresentation.read(context).resolvedColumns(context, 1280));
        prefs.edit().putInt("columns", 2).putString("layoutMode", "waterfall").commit();
        assertEquals(new MediaPresentation("waterfall", 2, true, false, 2, false), MediaPresentation.read(context));
    }

    @Test public void actualWidthLimitsManualChoiceWithoutOverwritingIt() {
        var normal = MediaPresentation.DEFAULT;
        assertEquals(3, normal.resolvedColumns(context, 360));
        assertEquals(4, normal.resolvedColumns(context, 600));
        assertEquals(5, normal.resolvedColumns(context, 840));
        MediaPresentation.saveColumns(context, 12);
        var manual = MediaPresentation.read(context);
        assertEquals(6, manual.resolvedColumns(context, 360));
        assertEquals(8, manual.resolvedColumns(context, 600));
        assertEquals(10, manual.resolvedColumns(context, 840));
        assertEquals(12, MediaPresentation.read(context).resolvedColumns(context, 1200));
        assertEquals(6, MediaPresentation.compactColumns(context));
    }

    @Test public void masonryColumnsAutoAdaptAndFixedChoiceSurvivesNarrowLayouts() {
        var grid = new MediaPresentation("waterfall", 5, false, true, 4, false);
        grid.save(context);
        var masonry = new MediaPresentation("masonry", 5, false, true, 4, false);
        masonry.save(context);
        assertEquals(masonry, MediaPresentation.forHost(context, true));
        assertEquals(grid, MediaPresentation.forHost(context, false));
        assertEquals(5, MediaPresentation.compactColumns(context));
        assertEquals(5, MediaPresentation.read(context).resolvedColumns(context, 360));
        assertEquals(2, MediaPresentation.masonryColumns(context, 360));
        assertEquals(3, MediaPresentation.masonryColumns(context, 600));
        assertEquals(4, MediaPresentation.masonryColumns(context, 840));
        assertEquals(5, MediaPresentation.masonryColumns(context, 1200));
        MediaPresentation.saveMasonryColumns(context, 1);
        assertEquals(1, MediaPresentation.masonryColumns(context, 1280));
        assertEquals(5, MediaPresentation.compactColumns(context));
        MediaPresentation.saveMasonryColumns(context, 10);
        assertEquals(6, MediaPresentation.masonryColumns(context, 360));
        assertEquals(10, MediaPresentation.masonryColumns(context, 1200));
        MediaPresentation.saveMasonryColumns(context, 0);
        assertEquals(2, MediaPresentation.masonryColumns(context, 360));
        assertEquals(masonry, MediaPresentation.read(context));
    }

    @Test public void fallbackIsReadOnlyAndIndependentOfMasonryDensity() {
        prefs.edit().putString("layoutMode", "masonry").putString("mediaMasonryColumns", "bad").commit();
        var before = prefs.getAll();
        assertEquals("waterfall", MediaPresentation.forHost(context, false).layout());
        assertEquals(2, MediaPresentation.masonryColumns(context, 360));
        assertEquals(before, prefs.getAll());
        var gallery = new MediaPresentation("justified", 4, false, false, 2, true);
        gallery.save(context);
        var masonry = new MediaPresentation("masonry", 4, false, false, 2, true);
        masonry.save(context);
        MediaPresentation.saveMasonryColumns(context, 3);
        assertEquals(gallery, MediaPresentation.forHost(context, false));
        var adjusted = new MediaPresentation("masonry", 4, false, false, 0, true);
        adjusted.save(context);
        assertEquals("justified", MediaPresentation.fallbackLayout(context));
        new MediaPresentation("grid", 5, false, true, 4, true).save(context, false);
        assertEquals("grid", MediaPresentation.forHost(context, false).layout());
        assertEquals(new MediaPresentation("masonry", 5, false, true, 4, true), MediaPresentation.read(context));
        assertEquals(3, MediaPresentation.masonryColumns(context, 360));
    }

    @Test public void galleryStepsAreBoundedAndIndependentOfGridSettings() {
        var gallery = new MediaPresentation("justified", 5, false, true, 4, true);
        gallery.save(context);
        assertEquals(gallery, MediaPresentation.read(context));
        assertEquals(148, MediaPresentation.galleryHeightDp(context));
        int[] targets = {100,148,208,280};
        for (int i = 0; i < targets.length; i++) {
            int current = targets[i];
            MediaPresentation.saveGalleryHeight(context, current);
            assertEquals(current, MediaPresentation.galleryHeightDp(context));
            assertEquals(current, MediaPresentation.stepGalleryHeight(current, 0));
            assertEquals(targets[Math.min(3, i + 1)], MediaPresentation.stepGalleryHeight(current, 1));
            assertEquals(targets[Math.max(0, i - 1)], MediaPresentation.stepGalleryHeight(current, -1));
            assertEquals(gallery, MediaPresentation.read(context));
        }
        MediaPresentation.saveColumns(context, 2);
        assertEquals(280, MediaPresentation.galleryHeightDp(context));
        assertEquals(2, MediaPresentation.compactColumns(context));
    }

    @Test public void invalidGalleryPreferencesUseStandardDensity() {
        prefs.edit().putString(MediaPresentation.GALLERY_HEIGHT, "broken").commit();
        assertEquals(148, MediaPresentation.galleryHeightDp(context));
        prefs.edit().putInt(MediaPresentation.GALLERY_HEIGHT, 99).commit();
        assertEquals(148, MediaPresentation.galleryHeightDp(context));
        MediaPresentation.saveGalleryHeight(context, Integer.MAX_VALUE);
        assertEquals(148, MediaPresentation.galleryHeightDp(context));
        assertEquals(MediaPresentation.DEFAULT, MediaPresentation.read(context));
    }

    @Test public void infoListPreservesGridChoiceAndDoesNotAffectSpecialistScreens() {
        var list = new MediaPresentation("info", 4, false, true, 2, true);
        list.save(context);
        assertEquals(list, MediaPresentation.read(context));
        assertEquals(4, MediaPresentation.compactColumns(context));
        assertFalse(MediaPresentation.listDate(context));
        assertFalse(MediaPresentation.listPath(context));
        MediaPresentation.saveListDetails(context, true, false);
        assertTrue(MediaPresentation.listDate(context));
        assertFalse(MediaPresentation.listPath(context));
        prefs.edit().putString("mediaListDate", "invalid").putLong("mediaListPath", 3).commit();
        assertFalse(MediaPresentation.listDate(context));
        assertFalse(MediaPresentation.listPath(context));
    }

    @Test public void damagedPreferencesAndResetLeaveThemeAndSortIntact() {
        prefs.edit().putInt("layoutMode", 3).putString("fit","bad").putInt("columns", Integer.MAX_VALUE)
                .putInt(MediaPresentation.GAP, -100).putString("showFilenames","bad")
                .putString("sort", "rating").putString(GalleryPalette.PREF,"jade").commit();
        assertEquals(MediaPresentation.DEFAULT, MediaPresentation.read(context));
        MediaPresentation.DEFAULT.save(context);
        assertEquals("rating", prefs.getString("sort",""));
        assertEquals("jade", prefs.getString(GalleryPalette.PREF,""));
    }

    @Test public void backupRoundTripClearsNewKeysForLegacyDisplayAndKeepsNewManualChoice() throws Exception {
        var f = new LibraryDatabaseTest();
        f.setup();
        f.media("panel.jpg");
        prefs.edit().clear().putInt("columns", 4).putString("layoutMode","borderless")
                .putBoolean("showFilenames",true).commit();
        var old = Uri.fromFile(File.createTempFile("legacy-grid-", ".zip", context.getCacheDir()));
        LibraryBackup.export(context, old, false);
        var manual = new MediaPresentation("waterfall", 9, false, true, 4, false);
        manual.save(context);
        MediaPresentation.saveMasonryColumns(context, 3);
        MediaPresentation.saveGalleryHeight(context, 208);
        MediaPresentation.saveListDetails(context, false, true);
        var current = Uri.fromFile(File.createTempFile("fixed-grid-", ".zip", context.getCacheDir()));
        LibraryBackup.export(context, current, false);
        LibraryBackup.restore(context, LibraryBackup.inspect(context, old));
        assertEquals(new MediaPresentation("grid", 4, true, false, 0, true), MediaPresentation.read(context));
        assertFalse(MediaPresentation.listPath(context));
        assertEquals(0, MediaPresentation.masonrySelection(context));
        assertEquals(148, MediaPresentation.galleryHeightDp(context));
        LibraryBackup.restore(context, LibraryBackup.inspect(context, current));
        assertEquals(3, MediaPresentation.masonrySelection(context));
        assertEquals(208, MediaPresentation.galleryHeightDp(context));
        assertTrue(MediaPresentation.listPath(context));
        assertEquals(manual, MediaPresentation.read(context));
    }
}
