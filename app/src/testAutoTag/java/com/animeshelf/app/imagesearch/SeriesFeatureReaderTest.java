package com.animeshelf.app.imagesearch;

import org.junit.Test;

import static org.junit.Assert.*;

public class SeriesFeatureReaderTest {
    @Test public void pageNumberMayCrossDirectoriesButCommonCameraNamesDoNotLink() {
        int original=SeriesFeatureReader.hint("123456789_p0.png","Artwork/");
        assertNotEquals(0,original);
        assertEquals(original,SeriesFeatureReader.hint("123456789_p13_master1200.jpg","Download/"));
        assertNotEquals(original,SeriesFeatureReader.hint("123456788_p0.png","Artwork/"));
        assertEquals(0,SeriesFeatureReader.hint("IMG_0234.jpg","Camera/"));
        assertEquals(0,SeriesFeatureReader.hint("12345_001.png","Download/"));
    }

    @Test public void ordinarySequencesOnlyProvideAHintWithinTheSameDirectory() {
        int sequence=SeriesFeatureReader.hint("Mita_01.png","Set A/");
        assertNotEquals(0,sequence);
        assertEquals(sequence,SeriesFeatureReader.hint("mita (2).jpg","Set A/"));
        assertNotEquals(sequence,SeriesFeatureReader.hint("Mita_02.jpg","Set B/"));
        assertEquals(0,SeriesFeatureReader.hint("Mita_01.png",null));
        assertEquals(0,SeriesFeatureReader.hint("Mita.png","Set A/"));
    }
}
