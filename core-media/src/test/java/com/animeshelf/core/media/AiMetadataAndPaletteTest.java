package com.animeshelf.core.media;

import com.animeshelf.app.AiMetadataParser;
import com.animeshelf.app.DominantPalette;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import org.junit.Test;
import static org.junit.Assert.*;

public class AiMetadataAndPaletteTest {

    @Test
    public void parsesAutomatic1111PngTextChunk() throws Exception {
        String raw = "1girl, silver hair, glowing blue eyes, masterpiece, best quality\n"
                + "Negative prompt: lowres, bad anatomy, watermark\n"
                + "Steps: 28, Sampler: DPM++ 2M Karras, CFG scale: 7, Seed: 123456789, Size: 832x1216, Model: animagineXL_v31";
        byte[] png = buildPngWithChunk("tEXt", concatZero("parameters", raw.getBytes(StandardCharsets.UTF_8)));

        AiMetadataParser.AiParams params = AiMetadataParser.parsePngStream(new ByteArrayInputStream(png));
        assertNotNull(params);
        assertFalse(params.isEmpty());
        assertEquals("Automatic1111 / WebUI", params.generator);
        assertEquals("1girl, silver hair, glowing blue eyes, masterpiece, best quality", params.positivePrompt);
        assertEquals("lowres, bad anatomy, watermark", params.negativePrompt);
        assertEquals("animagineXL_v31", params.model);
        assertEquals("DPM++ 2M Karras", params.sampler);
        assertEquals("28", params.steps);
        assertEquals("7", params.cfgScale);
        assertEquals("123456789", params.seed);
        assertEquals("832x1216", params.size);
    }

    @Test
    public void parsesCompressedZtxtA1111ChunkFromFile() throws Exception {
        String raw = "sakura trees, sunset\nNegative prompt: blurry\nSteps: 28, Sampler: Euler a, CFG scale: 6, Seed: 987654, Size: 832x1216, Model: pastelMix";
        ByteArrayOutputStream zPayload = new ByteArrayOutputStream();
        zPayload.write("parameters".getBytes(StandardCharsets.ISO_8859_1));
        zPayload.write(0);
        zPayload.write(0); // zlib method
        zPayload.write(deflate(raw.getBytes(StandardCharsets.UTF_8)));

        File temp = File.createTempFile("a1111_ztxt", ".png");
        try {
            try (FileOutputStream fos = new FileOutputStream(temp)) {
                fos.write(buildPngWithChunk("zTXt", zPayload.toByteArray()));
            }
            AiMetadataParser.AiParams parsed = AiMetadataParser.parseFile(temp);
            assertNotNull(parsed);
            assertEquals("sakura trees, sunset", parsed.positivePrompt);
            assertEquals("blurry", parsed.negativePrompt);
            assertEquals("987654", parsed.seed);
            assertEquals("pastelMix", parsed.model);
            assertEquals("832x1216", parsed.size);
        } finally {
            assertTrue(temp.delete());
        }
    }

    @Test
    public void extractsPixivAndTwitterSourceUrls() {
        List<String> urls = AiMetadataParser.extractSourceUrls(
                "112233445_p0_master1200.jpg",
                "Source: https://x.com/artist_demo/status/1800000000000000000, https://danbooru.donmai.us/posts/7654321.");
        assertTrue(urls.contains("https://www.pixiv.net/artworks/112233445"));
        assertTrue(urls.contains("https://x.com/artist_demo/status/1800000000000000000"));
        assertTrue(urls.contains("https://danbooru.donmai.us/posts/7654321"));
    }

    @Test
    public void dominantPaletteHandlesNullAndFormatsHex() {
        assertEquals(0, DominantPalette.extract(null, 5).length);
        assertEquals("#DC283C", DominantPalette.toHex(0xFFDC283C));
        assertEquals("#000A0F", DominantPalette.toHex(0xFF000A0F));
    }


    @Test
    public void parsesPngTextChunkAfterLargeIdatViaFastSeek() throws Exception {
        String raw = "1girl, blue ribbon\n"
                + "Negative prompt: worst quality\n"
                + "Steps: 20, Sampler: Euler, CFG scale: 7, Seed: 42, Size: 512x512, Model: fastSeekTest";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(bos);
        dos.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        // Write a 256 KB dummy IDAT chunk before tEXt to exercise RandomAccessFile seek
        writeChunk(dos, "IDAT", new byte[256 * 1024]);
        writeChunk(dos, "tEXt", concatZero("parameters", raw.getBytes(StandardCharsets.UTF_8)));
        writeChunk(dos, "IEND", new byte[0]);

        File temp = File.createTempFile("a1111_after_idat", ".png");
        try {
            try (FileOutputStream fos = new FileOutputStream(temp)) {
                fos.write(bos.toByteArray());
            }
            AiMetadataParser.AiParams parsed = AiMetadataParser.parseFile(temp);
            assertNotNull(parsed);
            assertEquals("1girl, blue ribbon", parsed.positivePrompt);
            assertEquals("42", parsed.seed);
            assertEquals("fastSeekTest", parsed.model);
        } finally {
            assertTrue(temp.delete());
        }
    }

    private static byte[] concatZero(String key, byte[] val) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(key.getBytes(StandardCharsets.ISO_8859_1));
        out.write(0);
        out.write(val);
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] input) {
        Deflater deflater = new Deflater();
        deflater.setInput(input);
        deflater.finish();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        while (!deflater.finished()) {
            int n = deflater.deflate(buf);
            bos.write(buf, 0, n);
        }
        deflater.end();
        return bos.toByteArray();
    }

    private static byte[] buildPngWithChunk(String type, byte[] data) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(bos);
        dos.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        writeChunk(dos, type, data);
        writeChunk(dos, "IEND", new byte[0]);
        return bos.toByteArray();
    }

    private static void writeChunk(DataOutputStream dos, String type, byte[] data) throws Exception {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        dos.writeInt(data.length);
        dos.write(typeBytes);
        dos.write(data);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        dos.writeInt((int) crc.getValue());
    }
}
