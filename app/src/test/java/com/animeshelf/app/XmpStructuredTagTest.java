package com.animeshelf.app;

import org.junit.Test;
import org.w3c.dom.Element;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static com.animeshelf.app.XmpTagExtensionsTest.*;
import static org.junit.Assert.*;

public class XmpStructuredTagTest {
    static final String RESOURCE = "<rdf:li rdf:parseType='Resource'><rdf:value>sky</rdf:value>"
            + "<art:role>character</art:role></rdf:li>";
    static final String DESCRIPTION = "<rdf:li><rdf:Description><rdf:value>sky</rdf:value>"
            + "<xmp:Rating>1</xmp:Rating><fstop:favorite>1</fstop:favorite></rdf:Description></rdf:li>";
    static final String COLLISION = "<rdf:li>skycharacter</rdf:li>";
    static final String UNKNOWN = "<rdf:li rdf:resource='urn:tag:sky'/>";
    static final String INDIRECT = "<rdf:li rdf:parseType='Resource'><rdf:value rdf:resource='urn:tag:sky'/>"
            + "<art:role>character</art:role></rdf:li>";

    static final String INDEXED = "<dc:subject><rdf:Bag rdf:_1='sky'/></dc:subject>";
    static final String VALUE_ATTRIBUTE = "<dc:subject rdf:value='sky'/>";
    static final String MIXED_INDEX = "<dc:subject><rdf:Bag rdf:_2='sea'><rdf:li>sky</rdf:li></rdf:Bag></dc:subject>";
    static final String MEDIA_TAGS = "<dc:subject><rdf:Bag><rdf:li>media</rdf:li></rdf:Bag></dc:subject>";

    static String nestedSubject(String items) {
        return "<art:detail><rdf:Description><dc:subject><rdf:Bag>" + items
                + "</rdf:Bag></dc:subject></rdf:Description></art:detail>";
    }

    @Test public void attributeValuesCannotAuthorizeClearOrPartialSync() throws Exception {
        for (String fields : List.of(INDEXED, VALUE_ATTRIBUTE, MIXED_INDEX,
                "<dc:subject><rdf:Seq art:role='ok' xmlns:r='" + XmpCodec.RDF + "' r:_42='sea'/></dc:subject>",
                "<dc:subject><rdf:Bag rdf:value='sea'><rdf:li>sky</rdf:li></rdf:Bag></dc:subject>",
                "<dc:subject><rdf:Bag><rdf:li rdf:value='sea'>sky</rdf:li></rdf:Bag></dc:subject>")) {
            byte[] raw = document(fields);
            var data = XmpCodec.read(raw);
            assertTrue(fields, data.hasUnreadableTags());
            assertFalse(fields, data.updatesTags());
            assertFalse(data.tags.contains("sea"));
            assertThrows(XmpCodec.IncompleteTags.class, () -> XmpCodec.readForSync(raw));
            assertThrows(XmpCodec.IncompleteTags.class, () -> XmpCodec.writeForSync(raw, data.tags, 4, false));
            byte[] saved = XmpCodec.write(raw, data, data.tags, 4, false);
            assertFalse(new String(saved, StandardCharsets.UTF_8).contains("tagsCleared"));
            assertTrue(XmpCodec.preservesExtensions(raw, saved));
            assertFalse(XmpCodec.read(saved).updatesTags());
        }
    }

    @Test public void attributeNamesInOtherNamespacesRemainSafeExtensions() throws Exception {
        byte[] raw = document("<dc:subject art:value='meta'><rdf:Bag art:_1='attribute'>" + SKY
                + "</rdf:Bag></dc:subject>");
        var data = XmpCodec.readForSync(raw);
        assertEquals(Set.of("sky"), data.tags);
        assertTrue(data.updatesTags());
        assertTrue(XmpCodec.preservesExtensions(raw, XmpCodec.writeForSync(raw, data.tags, 4, true)));
    }

    @Test public void nestedListsNeitherSupplyMediaTagsNorRequestAClear() throws Exception {
        for (String field : List.of(nestedSubject(""), nestedSubject("<rdf:li>nested</rdf:li>"),
                "<art:detail>" + MEDIA_TAGS + "</art:detail>",
                "<art:detail><rdf:RDF>" + nestedSubject("<rdf:li>nested</rdf:li>") + "</rdf:RDF></art:detail>",
                "<art:detail><rdf:Description xmlns:a='https://animeshelf.app/xmp/1.0/' a:tagsCleared='1'>"
                        + VALUE_ATTRIBUTE + "</rdf:Description></art:detail>")) {
            byte[] raw = document(field);
            var data = XmpCodec.readForSync(raw);
            assertFalse(field, data.tagsPresent);
            assertFalse(field, data.updatesTags());
            assertTrue(data.tags.isEmpty());
            byte[] saved = XmpCodec.writeForSync(raw, data.tags, 4, true);
            var updated = XmpCodec.readForSync(saved);
            assertEquals(Integer.valueOf(4), updated.rating);
            assertFalse(field, updated.updatesTags());
            assertTrue(XmpCodec.preservesExtensions(raw, saved));
        }
    }

    @Test public void onlyTheMediaDescriptionControlsTagReplacement() throws Exception {
        String inner = nestedSubject("<rdf:li>nested</rdf:li>");
        for (String fields : List.of(inner + MEDIA_TAGS, MEDIA_TAGS + inner,
                nestedSubject("") + MEDIA_TAGS, MEDIA_TAGS + nestedSubject(""))) {
            byte[] raw = document(fields);
            var data = XmpCodec.readForSync(raw);
            assertEquals(Set.of("media"), data.tags);
            assertTrue(data.updatesTags());
            byte[] saved = XmpCodec.writeForSync(raw, data.tags, 3, false);
            assertTrue(XmpCodec.preservesExtensions(raw, saved));
            assertEquals(Set.of("media"), XmpCodec.readForSync(saved).tags);
        }
        var empty = XmpCodec.readForSync(document(inner + "<dc:subject><rdf:Bag/></dc:subject>"));
        assertTrue(empty.updatesTags());
        assertTrue(empty.tags.isEmpty());
        byte[] marked = new String(document(inner), StandardCharsets.UTF_8)
                .replace("art:author='Alice'", "xmlns:a='https://animeshelf.app/xmp/1.0/' a:tagsCleared='1'")
                .getBytes(StandardCharsets.UTF_8);
        var cleared = XmpCodec.readForSync(marked);
        assertTrue(cleared.updatesTags());
        assertTrue(cleared.tags.isEmpty());
    }

    @Test public void ordinarySyncStillUsesTheFastTemplate() throws Exception {
        for (List<String> names : List.of(List.<String>of(), List.of("sky"), List.of("sky", "海 & 空", "blue"))) {
            byte[] raw = XmpCodec.writeForSync(null, names, 2, false);
            assertArrayEquals(XmpCodec.writeFast(names, 2, false), raw);
            var data = XmpCodec.readForSync(raw);
            assertFalse(data.hasUnknownFields);
            assertTrue(data.updatesTags());
            assertEquals(Set.copyOf(names), data.tags);
            byte[] saved = XmpCodec.writeForSync(raw, names, 4, true);
            assertArrayEquals(XmpCodec.writeFast(names, 4, true), saved);
            assertEquals(Set.copyOf(names), XmpCodec.readForSync(saved).tags);
        }
    }

    @Test public void resourceUsesValueOnlyAndKeepsAnActualSameSpellingTag() throws Exception {
        var data = XmpCodec.read(packet(RESOURCE + COLLISION));
        assertEquals(Set.of("sky", "skycharacter"), data.tags);
        assertTrue(data.updatesTags());
    }

    @Test public void nestedRatingAndFavoriteAreNeitherTextNorFileFields() throws Exception {
        byte[] raw = new String(packet(DESCRIPTION), StandardCharsets.UTF_8)
                .replace("xmp:Rating='2' fstop:favorite='0'", "").getBytes(StandardCharsets.UTF_8);
        var data = XmpCodec.read(raw);
        assertEquals(Set.of("sky"), data.tags);
        assertNull(data.rating);
        assertNull(data.favorite);
        assertTrue(data.updatesTags());
    }

    @Test public void structuredItemsStayBoundWhenEditingPlainLabelsRepeatedly() throws Exception {
        byte[] original = packet(RESOURCE + COLLISION + DESCRIPTION + "<rdf:li>old</rdf:li>");
        byte[] bytes = original;
        for (int i = 0; i < 4; ++i) {
            var old = XmpCodec.read(bytes);
            bytes = XmpCodec.write(bytes, old, List.of("fresh", "skycharacter", "sky"), i+1, i%2 == 0);
            var data = XmpCodec.read(bytes);
            assertEquals(Set.of("sky", "skycharacter", "fresh"), data.tags);
            assertEquals(Integer.valueOf(i+1), data.rating);
            assertEquals(i%2 == 0, data.favorite);
            assertTrue(XmpCodec.preservesExtensions(original, bytes));
            var doc = XmpCodec.parse(bytes);
            assertEquals(4, doc.getElementsByTagNameNS(XmpCodec.RDF, "li").getLength());
            assertEquals(2, doc.getElementsByTagNameNS(XmpCodec.RDF, "value").getLength());
            var role = doc.getElementsByTagNameNS(ART, "role").item(0);
            assertEquals("character", role.getTextContent());
            assertEquals("Resource", ((Element) role.getParentNode()).getAttributeNS(XmpCodec.RDF, "parseType"));
            assertEquals("1", doc.getElementsByTagNameNS(XmpCodec.XMP, "Rating").item(0).getTextContent());
            assertEquals("1", doc.getElementsByTagNameNS(XmpCodec.FSTOP, "favorite").item(0).getTextContent());
        }
        assertThrows(IOException.class, () -> XmpCodec.write(original, Set.of("skycharacter"), 4, false));
    }

    @Test public void qualifierSubtreesDoNotContributeLabelsOrAttribution() throws Exception {
        byte[] raw = packet("<rdf:li rdf:parseType='Resource'><art:other><rdf:Bag>"
                + "<rdf:li>nested</rdf:li></rdf:Bag><rdf:value>wrong</rdf:value></art:other>"
                + "<dc:source>https://example.com/file</dc:source>"
                + "<rdf:value xml:lang='zh'> 雪<![CDATA[ & 空]]> </rdf:value></rdf:li>"
                + "<rdf:li>sky<![CDATA[ & sea]]></rdf:li>");
        var data = XmpCodec.read(raw);
        assertEquals(Set.of("雪 & 空", "sky & sea"), data.tags);
        assertTrue(data.sourceHosts.isEmpty());
        assertTrue(data.updatesTags());
        byte[] after = XmpCodec.write(raw, data, Set.of("雪 & 空", "add"), 3, true);
        assertEquals(Set.of("雪 & 空", "add"), XmpCodec.read(after).tags);
        assertTrue(XmpCodec.preservesExtensions(raw, after));
    }

    @Test public void resourceIsNeverAnExplicitClearEvenAfterRatingEdit() throws Exception {
        for (String item : List.of(UNKNOWN, INDIRECT)) {
            byte[] raw = packet(item);
            var data = XmpCodec.read(raw);
            assertTrue(data.tagsPresent);
            assertFalse(data.updatesTags());
            assertTrue(data.tags.isEmpty());
            assertTrue(data.hasUnknownFields);
            assertFalse(XmpCodec.isEmptyShell(raw));
            byte[] after = XmpCodec.write(raw, data, data.tags, 4, true);
            assertFalse(new String(after, StandardCharsets.UTF_8).contains("tagsCleared"));
            assertTrue(XmpCodec.preservesExtensions(raw, after));
            var check = XmpCodec.read(after);
            assertEquals(Integer.valueOf(4), check.rating);
            assertFalse(check.updatesTags());
            assertTrue(check.tags.isEmpty());
        }
    }

    @Test public void incompleteSetNeverAuthorizesReplacementOrPartialClear() throws Exception {
        byte[] raw = packet(COLLISION + UNKNOWN + RESOURCE);
        var data = XmpCodec.read(raw);
        assertFalse(data.updatesTags());
        assertEquals(Set.of("sky", "skycharacter"), data.tags);
        byte[] after = XmpCodec.write(raw, data, data.tags, 4, false);
        assertTrue(XmpCodec.preservesExtensions(raw, after));
        assertFalse(XmpCodec.read(after).updatesTags());
        assertThrows(IOException.class, () -> XmpCodec.write(raw, data, Set.of(), 3, true));
        assertThrows(IOException.class, () -> XmpCodec.write(raw, data, Set.of("new"), 3, true));
    }

    @Test public void unsupportedOrAmbiguousValuesCannotTurnIntoTextOrEmptyLists() throws Exception {
        for (String item : List.of("<rdf:li><art:role>sky</art:role></rdf:li>",
                "<rdf:li><rdf:value>sky</rdf:value><rdf:value>sea</rdf:value></rdf:li>",
                "<rdf:li>mixed<rdf:value>sky</rdf:value></rdf:li>",
                "<rdf:li><rdf:value><art:text>sky</art:text></rdf:value></rdf:li>",
                "<rdf:li rdf:nodeID='abc'/>", "<rdf:li rdf:parseType='Resource'/>",
                "<rdf:li><rdf:Description><rdf:value rdf:resource='urn:x'/></rdf:Description></rdf:li>")) {
            var data = XmpCodec.read(packet(item));
            assertFalse(item, data.updatesTags());
            assertTrue(item, data.tags.isEmpty());
        }
        for (String field : List.of("<dc:subject rdf:resource='urn:tag:sky'/>",
                "<dc:subject>unsupported literal</dc:subject>", "<dc:subject><art:tags/></dc:subject>",
                "<dc:subject><rdf:Bag><art:tag>new</art:tag></rdf:Bag></dc:subject>"))
            assertFalse(field, XmpCodec.read(document(field)).updatesTags());
    }

    @Test public void aQualifierWithEmbeddedRdfCannotLoseItsOwnRating() throws Exception {
        byte[] source = packet("<rdf:li rdf:parseType='Resource'><rdf:value>sky</rdf:value>"
                + "<art:detail><rdf:RDF><rdf:Description xmp:Rating='1' fstop:favorite='1'/>"
                + "</rdf:RDF></art:detail></rdf:li>");
        var data = XmpCodec.read(source);
        assertEquals(Set.of("sky"), data.tags);
        byte[] saved = XmpCodec.write(source, data, data.tags, 4, false);
        var doc = XmpCodec.parse(saved);
        var nested = (Element) doc.getElementsByTagNameNS(XmpCodec.RDF, "Description").item(1);
        assertEquals("1", nested.getAttributeNS(XmpCodec.XMP, "Rating"));
        assertEquals("1", nested.getAttributeNS(XmpCodec.FSTOP, "favorite"));
        assertEquals(Integer.valueOf(4), XmpCodec.read(saved).rating);
        assertTrue(XmpCodec.preservesExtensions(source, saved));
    }

    @Test public void mergeCannotTreatAReadableSubsetAsComplete() throws Exception {
        byte[] raw = packet(COLLISION + UNKNOWN);
        var data = XmpCodec.read(raw);
        assertTrue(data.hasUnreadableTags());
        assertThrows(XmpCodec.IncompleteTags.class, () -> XmpCodec.readForSync(raw));
        assertThrows(IllegalArgumentException.class, () -> XmpMerger.merge(data, raw,
                XmpMerger.fromLibrary(List.of("skycharacter"), 4, true), null));
    }

    @Test public void ambiguousMarkerOrAttributeCannotAuthorizeAClear() throws Exception {
        for (String attr : List.of("xmlns:ashelf='https://animeshelf.app/xmp/1.0/' ashelf:tagsCleared='1'",
                "dc:subject='external'")) {
            byte[] raw = new String(packet(UNKNOWN), StandardCharsets.UTF_8)
                    .replace("art:author='Alice'", attr).getBytes(StandardCharsets.UTF_8);
            var data = XmpCodec.read(raw);
            assertTrue(data.hasUnreadableTags());
            assertFalse(data.updatesTags());
            assertThrows(XmpCodec.IncompleteTags.class, () -> XmpCodec.writeForSync(raw, data.tags, 4, false));
        }
    }

    @Test public void absenceEmptyBagAndApplicationClearRemainDistinct() throws Exception {
        var absent = XmpCodec.read(document(""));
        assertFalse(absent.tagsPresent);
        assertFalse(absent.updatesTags());
        var empty = XmpCodec.read(packet(""));
        assertTrue(empty.tagsPresent);
        assertTrue(empty.updatesTags());
        assertTrue(empty.tags.isEmpty());
        var cleared = XmpCodec.read(XmpCodec.writeFast(Set.of(), 4, true));
        assertFalse(cleared.tagsPresent);
        assertTrue(cleared.updatesTags());
        var simple = XmpCodec.read(XmpCodec.writeFast(Set.of("sky"), 4, true));
        assertFalse(simple.hasUnknownFields);
        assertTrue(simple.updatesTags());
        assertEquals(Set.of("sky"), simple.tags);
    }
}
