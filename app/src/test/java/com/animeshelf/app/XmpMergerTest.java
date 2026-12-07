package com.animeshelf.app;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class XmpMergerTest {

    @Test
    public void mergeComputesTagUnionFavoriteOrAndMaxRating() throws Exception {
        XmpCodec.Data a = XmpMerger.fromLibrary(Arrays.asList(" 少女 ", "夜景", "重复"), 2, false);
        XmpCodec.Data b = XmpMerger.fromLibrary(Arrays.asList("重复", "樱花", "  "), 5, true);

        XmpMerger.MergedResult merged = XmpMerger.merge(a, b);
        assertEquals(Arrays.asList("少女", "夜景", "重复", "樱花"), new java.util.ArrayList<>(merged.tags));
        assertEquals(5, merged.rating);
        assertTrue(merged.favorite);

        byte[] written = merged.toBytes();
        XmpCodec.Data parsed = XmpCodec.read(written);
        assertTrue(merged.matchesData(parsed));
        assertEquals(Integer.valueOf(5), parsed.rating);
        assertEquals(Boolean.TRUE, parsed.favorite);
        assertEquals(4, parsed.tags.size());
    }

    @Test
    public void mergePreservesThirdPartyNamespacesFromRicherTemplate() throws Exception {
        String thirdPartyXmp = "<?xpacket begin=\"\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">\n"
                + "  <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n"
                + "    <rdf:Description rdf:about=\"\"\n"
                + "        xmlns:dc=\"http://purl.org/dc/elements/1.1/\"\n"
                + "        xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\"\n"
                + "        xmlns:fstop=\"http://www.fstopapp.com/xmp/\"\n"
                + "        xmlns:crs=\"http://ns.adobe.com/camera-raw-settings/1.0/\"\n"
                + "        xmp:Rating=\"3\"\n"
                + "        fstop:favorite=\"0\"\n"
                + "        crs:Exposure2012=\"+0.55\">\n"
                + "      <dc:title><rdf:Alt><rdf:li xml:lang=\"x-default\">Sunset Illustration</rdf:li></rdf:Alt></dc:title>\n"
                + "      <dc:subject><rdf:Bag><rdf:li>外部标签</rdf:li></rdf:Bag></dc:subject>\n"
                + "    </rdf:Description>\n"
                + "  </rdf:RDF>\n"
                + "</x:xmpmeta>\n"
                + "<?xpacket end=\"w\"?>";
        byte[] rawExternal = thirdPartyXmp.getBytes(StandardCharsets.UTF_8);
        XmpCodec.Data parsedExternal = XmpCodec.read(rawExternal);
        assertTrue(parsedExternal.hasUnknownFields);
        assertFalse(XmpCodec.isEmptyShell(rawExternal));

        byte[] rawSimple = XmpCodec.write(null, Collections.singletonList("本地标签"), 4, true);
        XmpCodec.Data parsedSimple = XmpCodec.read(rawSimple);

        XmpMerger.MergedResult merged = XmpMerger.merge(parsedSimple, rawSimple, parsedExternal, rawExternal);
        byte[] outBytes = merged.toBytes();
        String outText = new String(outBytes, StandardCharsets.UTF_8);

        assertTrue("Must preserve dc:title", outText.contains("Sunset Illustration"));
        assertTrue("Must preserve crs:Exposure2012", outText.contains("+0.55"));

        XmpCodec.Data verified = XmpCodec.read(outBytes);
        assertTrue(verified.tags.contains("本地标签"));
        assertTrue(verified.tags.contains("外部标签"));
        assertEquals(Integer.valueOf(4), verified.rating);
        assertEquals(Boolean.TRUE, verified.favorite);
    }

    @Test
    public void diffSeparatesLibraryOnlyExternalOnlyAndCommonTags() {
        XmpCodec.Data library = XmpMerger.fromLibrary(Arrays.asList("共同A", "共同B", "仅图库"), 4, true);
        XmpCodec.Data external = XmpMerger.fromLibrary(Arrays.asList("共同B", "仅外部", "共同A"), 2, false);

        XmpMerger.DiffSummary diff = XmpMerger.diff(library, external);
        assertEquals(Collections.singletonList("仅图库"), diff.onlyInLibraryTags);
        assertEquals(Collections.singletonList("仅外部"), diff.onlyInExternalTags);
        assertEquals(2, diff.commonTagCount);
        assertTrue(diff.ratingDiff);
        assertEquals(4, diff.libraryRating);
        assertEquals(2, diff.externalRating);
        assertTrue(diff.favoriteDiff);
        assertTrue(diff.libraryFavorite);
        assertFalse(diff.externalFavorite);
        assertTrue(diff.hasAnyDiff());

        XmpMerger.DiffSummary same = XmpMerger.diff(library, library);
        assertFalse(same.hasAnyDiff());
        assertEquals(3, same.commonTagCount);
    }

    @Test
    public void pairedDisambiguatesByteIdenticalCanonicalAndLegacySidecars() throws Exception {
        File dir = new File(RuntimeEnvironment.getApplication().getFilesDir(), "paired-" + UUID.randomUUID());
        assertTrue(dir.mkdirs());
        byte[] xmp = XmpCodec.write(null, Collections.singletonList("相同"), 3, true);
        File canonical = new File(dir, "art.xmp");
        File legacy = new File(dir, "art.jpg.xmp");
        Files.write(canonical.toPath(), xmp);
        Files.write(legacy.toPath(), xmp);

        StorageAccess storage = new StorageAccess(RuntimeEnvironment.getApplication());
        StorageAccess.Ref canonicalRef = new StorageAccess.Ref(null, canonical);
        StorageAccess.Ref legacyRef = new StorageAccess.Ref(null, legacy);
        StorageAccess.Ref resolved = SidecarManager.paired(storage, canonicalRef, legacyRef);
        assertNotNull(resolved);
        assertNotNull(resolved.file);
        assertEquals("art.xmp", resolved.file.getName());

        // Once contents diverge, ambiguity Conflict must be thrown.
        Files.write(legacy.toPath(), XmpCodec.write(null, Collections.singletonList("不同"), 5, false));
        assertThrows(SidecarManager.Conflict.class, () -> SidecarManager.paired(storage, canonicalRef, legacyRef));
    }
}
