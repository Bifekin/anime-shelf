package com.animeshelf.app;

import org.junit.Test;
import org.w3c.dom.Element;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class XmpTagExtensionsTest {
    static final String ART = "urn:art";
    static final String XML = "http://www.w3.org/XML/1998/namespace";
    static final String SKY = "<rdf:li xml:lang='en'>sky</rdf:li>";
    static final String BLUE = "<rdf:li art:role='character'>blue</rdf:li>";

    static byte[] packet(String items) {
        return document("<dc:subject><rdf:Bag>" + items + "</rdf:Bag></dc:subject>");
    }

    static byte[] document(String fields) {
        String s = "<x:xmpmeta xmlns:x='adobe:ns:meta/'><rdf:RDF xmlns:rdf='" + XmpCodec.RDF + "'>"
                + "<rdf:Description xmlns:xmp='" + XmpCodec.XMP + "' xmlns:fstop='" + XmpCodec.FSTOP
                + "' xmlns:dc='" + XmpCodec.DC + "' xmlns:art='" + ART
                + "' xmp:Rating='2' fstop:favorite='0' art:author='Alice'>"
                + fields + "</rdf:Description></rdf:RDF></x:xmpmeta>";
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static Element item(byte[] packet, String tag) throws Exception {
        var items = XmpCodec.parse(packet).getElementsByTagNameNS(XmpCodec.RDF, "li");
        for (int i = 0; i < items.getLength(); i++) {
            Element element = (Element) items.item(i);
            if (tag.equals(element.getTextContent().trim())) return element;
        }
        throw new AssertionError("Missing tag " + tag);
    }

    private static void changeRating(String attribute, String ns, String name, String value) throws Exception {
        byte[] raw = packet("<rdf:li" + attribute + ">sky</rdf:li>");
        XmpCodec.Data old = XmpCodec.read(raw);
        byte[] updated = XmpCodec.write(raw, old, old.tags, 4, old.favorite);
        XmpCodec.Data saved = XmpCodec.read(updated);
        assertEquals(Integer.valueOf(4), saved.rating);
        assertEquals(Boolean.FALSE, saved.favorite);
        assertEquals(Set.of("sky"), saved.tags);
        Element desc = (Element) XmpCodec.parse(updated).getElementsByTagNameNS(XmpCodec.RDF, "Description").item(0);
        assertEquals("Alice", desc.getAttributeNS(ART, "author"));
        assertEquals(value, item(updated, "sky").getAttributeNS(ns, name));
        assertTrue(XmpCodec.preservesExtensions(raw, updated));
    }

    @Test public void plainTagAndForeignAuthorSurviveRatingEdit() throws Exception {
        changeRating("", ART, "role", "");
    }

    @Test public void languageSurvivesRatingEdit() throws Exception {
        changeRating(" xml:lang='en'", XML, "lang", "en");
    }

    @Test public void roleSurvivesRatingEdit() throws Exception {
        changeRating(" art:role='character'", ART, "role", "character");
    }

    @Test public void tagEditsKeepOriginalBindingsAndDoNotDonateAttributes() throws Exception {
        byte[] raw = document("<dc:subject art:scope='work'><rdf:Bag art:source='A'>" + SKY
                + "<rdf:li>remove</rdf:li>" + BLUE + "</rdf:Bag></dc:subject>");
        byte[] out = XmpCodec.write(raw, List.of("blue", "new & fresh", " sky ", "blue"), 3, true);
        assertEquals(Set.of("blue", "sky", "new & fresh"), XmpCodec.read(out).tags);
        assertEquals("en", item(out, "sky").getAttributeNS(XML, "lang"));
        assertEquals("character", item(out, "blue").getAttributeNS(ART, "role"));
        assertFalse(item(out, "new & fresh").hasAttributeNS(ART, "role"));
        assertFalse(item(out, "new & fresh").hasAttributeNS(XML, "lang"));
        assertTrue(XmpCodec.preservesExtensions(raw, out));
        var bag = (Element) item(out, "sky").getParentNode();
        assertEquals("A", bag.getAttributeNS(ART, "source"));
        assertEquals("work", ((Element) bag.getParentNode()).getAttributeNS(ART, "scope"));
    }

    @Test public void duplicateLabelsKeepEachLanguageAndOriginalSpelling() throws Exception {
        byte[] raw = packet(SKY + "<rdf:li xml:lang='fr'> sky </rdf:li>" + BLUE);
        byte[] out = XmpCodec.write(raw, List.of("blue", "sky"), 2, true);
        var items = XmpCodec.parse(out).getElementsByTagNameNS(XmpCodec.RDF, "li");
        assertEquals(3, items.getLength());
        assertEquals("en", ((Element) items.item(0)).getAttributeNS(XML, "lang"));
        assertEquals("fr", ((Element) items.item(1)).getAttributeNS(XML, "lang"));
        assertEquals(" sky ", items.item(1).getTextContent());
        assertTrue(XmpCodec.preservesExtensions(raw, out));
    }

    @Test public void extensionComparisonDetectsWrongOwnerEvenWithIdenticalAttributes() throws Exception {
        byte[] a = packet(SKY + BLUE);
        byte[] b = packet("<rdf:li xml:lang='en'>blue</rdf:li><rdf:li art:role='character'>sky</rdf:li>");
        assertFalse(XmpCodec.preservesExtensions(a, b));
        assertFalse(XmpCodec.preservesExtensions(packet(SKY), document(
                "<dc:subject><rdf:Bag xml:lang='en'><rdf:li>sky</rdf:li></rdf:Bag></dc:subject>")));
        assertTrue(XmpCodec.preservesExtensions(a, packet(SKY + "<rdf:li>new</rdf:li>" + BLUE)));
        assertTrue(XmpCodec.preservesExtensions(a, packet(SKY
                + "<rdf:li xmlns:z='urn:art' z:role='character'>blue</rdf:li>")));
    }

    @Test public void deletingOrRenamingQualifiedItemCannotSilentlyDiscardItsMetadata() {
        byte[] raw = packet(SKY + "<rdf:li>clear</rdf:li>");
        assertThrows(IOException.class, () -> XmpCodec.write(raw, List.of("clear", "new"), 3, false));
        assertThrows(IOException.class, () -> XmpCodec.write(raw, List.of(), 0, false));
    }

    @Test public void complexTemplateCanChangeRatingWithoutFlatteningMultipleSubjects() throws Exception {
        byte[] raw = document("<dc:subject><rdf:Bag>" + SKY + "</rdf:Bag></dc:subject>"
                + "<dc:subject><rdf:Bag>" + BLUE + "</rdf:Bag></dc:subject>");
        byte[] saved = XmpCodec.write(raw, List.of("blue", "sky"), 5, false);
        assertTrue(XmpCodec.preservesExtensions(raw, saved));
        assertEquals(2, XmpCodec.parse(saved).getElementsByTagNameNS(XmpCodec.DC, "subject").getLength());
        assertThrows(IOException.class, () -> XmpCodec.write(raw, List.of("new", "blue", "sky"), 4, true));
    }

    @Test public void outputGuardRejectsLossOfUnrelatedQualifiersBeforeReturningBytes() {
        byte[] raw = document("<xmp:Rating art:source='editor'>2</xmp:Rating>"
                + "<dc:subject><rdf:Bag><rdf:li>sky</rdf:li></rdf:Bag></dc:subject>");
        assertThrows(IOException.class, () -> XmpCodec.write(raw, List.of("sky"), 3, false));
    }

    @Test public void soleQualifierInBareRdfSurvivesRepeatedSaving() throws Exception {
        String base = "<r:RDF xmlns:r='" + XmpCodec.RDF + "'><r:Description xmlns:d='" + XmpCodec.DC + "'>"
                + "<d:subject><r:Bag><r:li xml:lang='en'>sky</r:li></r:Bag></d:subject></r:Description></r:RDF>";
        byte[] original = base.getBytes(StandardCharsets.UTF_8);
        byte[] bytes = original;
        for (int i = 0; i < 4; i++) {
            var parsed = XmpCodec.read(bytes);
            assertTrue(parsed.hasUnknownFields);
            bytes = XmpCodec.write(bytes, parsed, parsed.tags, i + 1, i % 2 == 0);
            assertEquals("en", item(bytes, "sky").getAttributeNS(XML, "lang"));
            assertTrue(XmpCodec.preservesExtensions(original, bytes));
        }
    }

    @Test public void sameLocalNameInNestedTagDescriptionBelongsToTheTag() throws Exception {
        byte[] raw = packet("<rdf:li><rdf:Description xmp:Rating='1' fstop:favorite='1'>"
                + "<rdf:value>sky</rdf:value></rdf:Description></rdf:li>");
        byte[] saved = XmpCodec.write(raw, List.of("sky"), 4, false);
        var nested = (Element) item(saved, "sky").getElementsByTagNameNS(XmpCodec.RDF, "Description").item(0);
        assertEquals("1", nested.getAttributeNS(XmpCodec.XMP, "Rating"));
        assertEquals("1", nested.getAttributeNS(XmpCodec.FSTOP, "favorite"));
        assertEquals(Integer.valueOf(4), XmpCodec.read(saved).rating);
        assertTrue(XmpCodec.preservesExtensions(raw, saved));
    }

    @Test public void aQualifiedTagDoesNotSupplyMissingFileRatingOrFavorite() throws Exception {
        byte[] nested = packet("<rdf:li><rdf:Description xmp:Rating='1' fstop:favorite='1'>"
                + "<rdf:value>sky</rdf:value></rdf:Description></rdf:li>");
        byte[] raw = new String(nested, StandardCharsets.UTF_8)
                .replace("xmp:Rating='2' fstop:favorite='0'", "").getBytes(StandardCharsets.UTF_8);
        var parsed = XmpCodec.read(raw);
        assertEquals(Set.of("sky"), parsed.tags);
        assertNull(parsed.rating);
        assertNull(parsed.favorite);
        assertTrue(XmpCodec.preservesExtensions(raw, XmpCodec.write(raw, parsed, parsed.tags, 4, false)));
    }

    @Test public void aliasesCannotStealAForeignPrefixWhenUpdatingRating() throws Exception {
        String base = "<r:RDF xmlns:r='" + XmpCodec.RDF + "'><r:Description xmlns:d='" + XmpCodec.DC + "' "
                + "xmlns:q='" + XmpCodec.XMP + "' q:Rating='2' xmlns:xmp='urn:art' xmp:author='Alice'>"
                + "<d:subject><r:Bag><r:li xmp:role='character'>blue</r:li></r:Bag></d:subject></r:Description></r:RDF>";
        byte[] raw = base.getBytes(StandardCharsets.UTF_8);
        byte[] saved = XmpCodec.write(raw, List.of("blue", "sky"), 5, true);
        assertEquals(Integer.valueOf(5), XmpCodec.read(saved).rating);
        assertEquals("character", item(saved, "blue").getAttributeNS(ART, "role"));
        assertTrue(XmpCodec.preservesExtensions(raw, saved));
    }

    @Test public void simpleEditsAndExplicitClearStillWorkWithOrWithoutForeignAuthor() throws Exception {
        for (byte[] raw : List.of(XmpCodec.writeFast(List.of("old"), 2, false), packet("<rdf:li>old</rdf:li>"))) {
            byte[] added = XmpCodec.write(raw, List.of("one", "two", "two"), 2, false);
            assertEquals(Set.of("one", "two"), XmpCodec.read(added).tags);
            byte[] empty = XmpCodec.write(added, List.of(), 0, false);
            var data = XmpCodec.read(empty);
            assertTrue(data.updatesTags());
            assertTrue(data.tags.isEmpty());
            assertFalse(data.tagsPresent);
            assertTrue(XmpCodec.preservesExtensions(raw, empty));
        }
    }
}
