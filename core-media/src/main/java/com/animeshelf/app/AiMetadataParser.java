package com.animeshelf.app;

import androidx.exifinterface.media.ExifInterface;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.InflaterInputStream;
import org.json.JSONObject;

/**
 * Parses AI image-generation parameters (Automatic1111 / Forge / ComfyUI / NovelAI)
 * from PNG text chunks, WebP/JPEG EXIF UserComment, and extracts artwork source links
 * (Pixiv, X/Twitter, Danbooru, Gelbooru, Yande.re, ArtStation).
 */
public final class AiMetadataParser {
    private static final byte[] PNG_SIG = new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    private static final int MAX_CHUNK_BYTES = 2 * 1024 * 1024;
    private static final Pattern URL_PATTERN = Pattern.compile("https?://[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+");
    private static final Pattern PIXIV_FILENAME = Pattern.compile("(?:^|[^0-9])(\\d{6,10})_p\\d+(?:[_.-]|$)");
    private static final Pattern PIXIV_ILLUST_ID = Pattern.compile("(?i)(?:pixiv[^0-9]{0,16}|illust_id[=:]?)(\\d{6,10})");

    private AiMetadataParser() {}

    public static final class AiParams {
        public final String generator;
        public final String positivePrompt;
        public final String negativePrompt;
        public final String model;
        public final String sampler;
        public final String steps;
        public final String cfgScale;
        public final String seed;
        public final String size;
        public final String rawParameters;

        public AiParams(String generator, String positivePrompt, String negativePrompt,
                        String model, String sampler, String steps, String cfgScale,
                        String seed, String size, String rawParameters) {
            this.generator = nonNull(generator);
            this.positivePrompt = nonNull(positivePrompt);
            this.negativePrompt = nonNull(negativePrompt);
            this.model = nonNull(model);
            this.sampler = nonNull(sampler);
            this.steps = nonNull(steps);
            this.cfgScale = nonNull(cfgScale);
            this.seed = nonNull(seed);
            this.size = nonNull(size);
            this.rawParameters = nonNull(rawParameters);
        }

        public boolean isEmpty() {
            return positivePrompt.isEmpty() && negativePrompt.isEmpty()
                    && model.isEmpty() && seed.isEmpty() && rawParameters.isEmpty();
        }

        public String summaryLine() {
            List<String> parts = new ArrayList<>();
            if (!generator.isEmpty()) parts.add(generator);
            if (!model.isEmpty()) parts.add(model);
            if (!seed.isEmpty()) parts.add("Seed " + seed);
            if (!steps.isEmpty()) parts.add(steps + " steps");
            return String.join(" · ", parts);
        }
    }

    public static AiParams parseFile(File file) {
        if (file == null || !file.isFile()) return null;
        if (hasPngSignature(file)) {
            try {
                Map<String, String> chunks = readPngTextChunksFast(file);
                AiParams png = parsePngChunks(chunks);
                if (png != null && !png.isEmpty()) return png;
            } catch (IOException ignored) {
            }
            return null;
        }
        try (InputStream raw = new BufferedInputStream(new FileInputStream(file))) {
            ExifInterface exif = new ExifInterface(raw);
            String userComment = exif.getAttribute(ExifInterface.TAG_USER_COMMENT);
            String desc = exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION);
            AiParams fromExif = parseRawParameters(userComment);
            if (fromExif != null && !fromExif.isEmpty()) return fromExif;
            return parseRawParameters(desc);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static boolean hasPngSignature(File file) {
        if (file.length() < 8L) return false;
        byte[] sig = new byte[8];
        try (FileInputStream fis = new FileInputStream(file)) {
            if (readFullySafe(fis, sig) < 8) return false;
            for (int i = 0; i < 8; i++) {
                if (sig[i] != PNG_SIG[i]) return false;
            }
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    static Map<String, String> readPngTextChunksFast(File file) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        long fileLen = file.length();
        if (fileLen < 8L) return out;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] sig = new byte[8];
            raf.readFully(sig);
            for (int i = 0; i < 8; i++) {
                if (sig[i] != PNG_SIG[i]) return out;
            }
            byte[] header = new byte[8];
            while (raf.getFilePointer() + 8L <= fileLen) {
                raf.readFully(header);
                int length = ((header[0] & 0xFF) << 24)
                        | ((header[1] & 0xFF) << 16)
                        | ((header[2] & 0xFF) << 8)
                        | (header[3] & 0xFF);
                String type = new String(header, 4, 4, StandardCharsets.US_ASCII);
                if ("IEND".equals(type) || length < 0 || length > MAX_CHUNK_BYTES) break;
                long nextPos = raf.getFilePointer() + (long) length + 4L;
                if (nextPos > fileLen) break;
                if ("tEXt".equals(type) || "zTXt".equals(type) || "iTXt".equals(type)) {
                    byte[] data = new byte[length];
                    raf.readFully(data);
                    raf.seek(nextPos); // skip 4-byte CRC in O(1)
                    decodePngTextChunk(type, data, out);
                } else {
                    // Jump directly over IDAT / ICCP / other binary chunks in O(1)
                    raf.seek(nextPos);
                }
            }
        }
        return out;
    }

    private static AiParams parsePngChunks(Map<String, String> chunks) {
        if (chunks == null || chunks.isEmpty()) return null;
        String parameters = chunks.get("parameters");
        if (parameters != null && !parameters.trim().isEmpty()) {
            return parseA1111(parameters);
        }
        String software = chunks.getOrDefault("Software", "");
        String comment = chunks.get("Comment");
        if (comment != null && comment.trim().startsWith("{")) {
            AiParams nai = parseNovelAi(software, chunks.getOrDefault("Description", ""), comment);
            if (nai != null && !nai.isEmpty()) return nai;
        }
        String comfyPrompt = chunks.get("prompt");
        if (comfyPrompt != null && comfyPrompt.trim().startsWith("{")) {
            AiParams comfy = parseComfyUi(comfyPrompt);
            if (comfy != null && !comfy.isEmpty()) return comfy;
        }
        String description = chunks.get("Description");
        if (description != null && description.contains("Steps:")) {
            return parseA1111(description);
        }
        return null;
    }

    public static AiParams parsePngStream(InputStream in) throws IOException {
        return parsePngChunks(readPngTextChunks(in));
    }

    public static AiParams parseRawParameters(String raw) {
        if (raw == null) return null;
        String cleaned = stripExifPrefix(raw).trim();
        if (cleaned.isEmpty()) return null;
        if (cleaned.startsWith("{")) {
            AiParams comfy = parseComfyUi(cleaned);
            if (comfy != null && !comfy.isEmpty()) return comfy;
            AiParams nai = parseNovelAi("NovelAI", "", cleaned);
            if (nai != null && !nai.isEmpty()) return nai;
        }
        if (cleaned.contains("Steps:") || cleaned.contains("Negative prompt:")
                || cleaned.contains("Sampler:") || cleaned.contains("CFG scale:")) {
            return parseA1111(cleaned);
        }
        return null;
    }

    public static AiParams parseA1111(String raw) {
        if (raw == null) return null;
        String text = raw.replace("\r\n", "\n").trim();
        if (text.isEmpty()) return null;

        String positive = text;
        String negative = "";
        String metaLine = "";

        int stepsIdx = findStepsBlockStart(text);
        String promptSection = stepsIdx >= 0 ? text.substring(0, stepsIdx).trim() : text;
        if (stepsIdx >= 0) {
            metaLine = text.substring(stepsIdx).trim();
        }
        int negIdx = promptSection.indexOf("Negative prompt:");
        if (negIdx >= 0) {
            positive = promptSection.substring(0, negIdx).trim();
            negative = promptSection.substring(negIdx + "Negative prompt:".length()).trim();
        } else {
            positive = promptSection.trim();
        }

        Map<String, String> kv = parseKeyValueLine(metaLine);
        String model = firstNonEmpty(kv.get("Model"), kv.get("Checkpoint"), kv.get("Model hash"));
        String sampler = firstNonEmpty(kv.get("Sampler"), kv.get("Schedule type"));
        String steps = nonNull(kv.get("Steps"));
        String cfg = firstNonEmpty(kv.get("CFG scale"), kv.get("Distilled CFG Scale"));
        String seed = nonNull(kv.get("Seed"));
        String size = nonNull(kv.get("Size"));
        return new AiParams("Automatic1111 / WebUI", positive, negative, model, sampler, steps, cfg, seed, size, text);
    }

    public static AiParams parseNovelAi(String software, String description, String commentJson) {
        try {
            JSONObject obj = new JSONObject(commentJson);
            String positive = firstNonEmpty(obj.optString("prompt", ""), description);
            String negative = firstNonEmpty(obj.optString("uc", ""), obj.optString("negative_prompt", ""));
            String steps = obj.has("steps") ? String.valueOf(obj.opt("steps")) : "";
            String sampler = obj.optString("sampler", "");
            String seed = obj.has("seed") ? String.valueOf(obj.opt("seed")) : "";
            String cfg = obj.has("scale") ? String.valueOf(obj.opt("scale")) : "";
            String size = (obj.has("width") && obj.has("height"))
                    ? obj.optInt("width") + "x" + obj.optInt("height") : "";
            String gen = software != null && !software.isEmpty() ? software : "NovelAI";
            if (positive.isEmpty() && negative.isEmpty() && seed.isEmpty()) return null;
            return new AiParams(gen, positive, negative, gen, sampler, steps, cfg, seed, size, commentJson);
        } catch (Exception ignored) {
            return null;
        }
    }

    public static AiParams parseComfyUi(String promptJson) {
        try {
            JSONObject graph = new JSONObject(promptJson);
            List<String> textPrompts = new ArrayList<>();
            String model = "", sampler = "", steps = "", cfg = "", seed = "";
            var keys = graph.keys();
            while (keys.hasNext()) {
                String id = keys.next();
                JSONObject node = graph.optJSONObject(id);
                if (node == null) continue;
                String classType = node.optString("class_type", "");
                JSONObject inputs = node.optJSONObject("inputs");
                if (inputs == null) continue;
                if (classType.contains("CLIPTextEncode") || inputs.has("text")) {
                    Object t = inputs.opt("text");
                    if (t instanceof String s && !s.trim().isEmpty()) {
                        textPrompts.add(s.trim());
                    }
                }
                if (classType.contains("CheckpointLoader") || inputs.has("ckpt_name")) {
                    String ckpt = inputs.optString("ckpt_name", "");
                    if (!ckpt.isEmpty()) model = ckpt;
                }
                if (classType.contains("KSampler") || inputs.has("sampler_name")) {
                    if (steps.isEmpty() && inputs.has("steps")) steps = String.valueOf(inputs.opt("steps"));
                    if (cfg.isEmpty() && inputs.has("cfg")) cfg = String.valueOf(inputs.opt("cfg"));
                    if (seed.isEmpty() && inputs.has("seed")) seed = String.valueOf(inputs.opt("seed"));
                    if (sampler.isEmpty()) sampler = inputs.optString("sampler_name", "");
                }
            }
            String positive = textPrompts.isEmpty() ? "" : textPrompts.get(0);
            String negative = textPrompts.size() > 1 ? textPrompts.get(1) : "";
            if (positive.isEmpty() && model.isEmpty() && seed.isEmpty()) return null;
            return new AiParams("ComfyUI", positive, negative, model, sampler, steps, cfg, seed, "", promptJson);
        } catch (Exception ignored) {
            return null;
        }
    }

    public static List<String> extractSourceUrls(String fileName, String... metadataTexts) {
        Set<String> urls = new LinkedHashSet<>();
        if (metadataTexts != null) {
            for (String text : metadataTexts) {
                if (text == null || text.isEmpty()) continue;
                Matcher m = URL_PATTERN.matcher(text);
                while (m.find()) {
                    String found = trimTrailingPunctuation(m.group());
                    if (isSupportedArtworkUrl(found)) urls.add(found);
                }
                Matcher pixiv = PIXIV_ILLUST_ID.matcher(text);
                while (pixiv.find()) {
                    urls.add("https://www.pixiv.net/artworks/" + pixiv.group(1));
                }
            }
        }
        if (fileName != null && !fileName.isEmpty()) {
            Matcher pm = PIXIV_FILENAME.matcher(fileName);
            if (pm.find()) {
                urls.add("https://www.pixiv.net/artworks/" + pm.group(1));
            }
        }
        return new ArrayList<>(urls);
    }

    private static boolean isSupportedArtworkUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static String trimTrailingPunctuation(String s) {
        int end = s.length();
        while (end > 0) {
            char c = s.charAt(end - 1);
            if (c == '.' || c == ',' || c == ')' || c == ']' || c == '>' || c == '"' || c == '\'') end--;
            else break;
        }
        return s.substring(0, end);
    }

    static Map<String, String> readPngTextChunks(InputStream raw) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        DataInputStream in = new DataInputStream(raw);
        byte[] sig = new byte[8];
        if (readFullySafe(in, sig) < 8) return out;
        for (int i = 0; i < 8; i++) {
            if (sig[i] != PNG_SIG[i]) return out;
        }
        while (true) {
            byte[] header = new byte[8];
            if (readFullySafe(in, header) < 8) break;
            int length = ((header[0] & 0xFF) << 24)
                    | ((header[1] & 0xFF) << 16)
                    | ((header[2] & 0xFF) << 8)
                    | (header[3] & 0xFF);
            String type = new String(header, 4, 4, StandardCharsets.US_ASCII);
            if ("IEND".equals(type) || length < 0 || length > MAX_CHUNK_BYTES) break;
            if ("tEXt".equals(type) || "zTXt".equals(type) || "iTXt".equals(type)) {
                byte[] data = new byte[length];
                if (readFullySafe(in, data) < length) break;
                skipSafe(in, 4); // CRC
                decodePngTextChunk(type, data, out);
            } else {
                skipSafe(in, (long) length + 4L);
            }
        }
        return out;
    }

    private static void decodePngTextChunk(String type, byte[] data, Map<String, String> out) {
        int sep = indexOfZero(data, 0);
        if (sep <= 0 || sep >= data.length - 1) return;
        String key = new String(data, 0, sep, StandardCharsets.ISO_8859_1);
        if ("tEXt".equals(type)) {
            out.put(key, new String(data, sep + 1, data.length - sep - 1, StandardCharsets.UTF_8));
        } else if ("zTXt".equals(type)) {
            if (sep + 2 >= data.length) return;
            String inflated = inflate(data, sep + 2, data.length - sep - 2);
            if (inflated != null) out.put(key, inflated);
        } else if ("iTXt".equals(type)) {
            if (sep + 3 >= data.length) return;
            int compressionFlag = data[sep + 1] & 0xFF;
            int langEnd = indexOfZero(data, sep + 3);
            if (langEnd < 0) return;
            int transEnd = indexOfZero(data, langEnd + 1);
            if (transEnd < 0 || transEnd + 1 >= data.length) return;
            int textStart = transEnd + 1;
            if (compressionFlag == 1) {
                String inflated = inflate(data, textStart, data.length - textStart);
                if (inflated != null) out.put(key, inflated);
            } else {
                out.put(key, new String(data, textStart, data.length - textStart, StandardCharsets.UTF_8));
            }
        }
    }

    private static String inflate(byte[] data, int offset, int length) {
        try (InflaterInputStream zis = new InflaterInputStream(
                new java.io.ByteArrayInputStream(data, offset, length));
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = zis.read(buf)) >= 0) {
                bos.write(buf, 0, n);
                if (bos.size() > MAX_CHUNK_BYTES) break;
            }
            return bos.toString(StandardCharsets.UTF_8.name());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int indexOfZero(byte[] data, int from) {
        for (int i = from; i < data.length; i++) if (data[i] == 0) return i;
        return -1;
    }

    private static int readFullySafe(InputStream in, byte[] dst) throws IOException {
        int off = 0;
        while (off < dst.length) {
            int n = in.read(dst, off, dst.length - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    private static void skipSafe(InputStream in, long bytes) throws IOException {
        long remaining = bytes;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                if (in.read() < 0) break;
                remaining--;
            } else {
                remaining -= skipped;
            }
        }
    }

    private static int findStepsBlockStart(String text) {
        int lineStart = text.lastIndexOf("\nSteps:");
        if (lineStart >= 0) return lineStart + 1;
        if (text.startsWith("Steps:")) return 0;
        return -1;
    }

    private static Map<String, String> parseKeyValueLine(String line) {
        Map<String, String> map = new LinkedHashMap<>();
        if (line == null || line.isEmpty()) return map;
        String[] tokens = line.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)");
        for (String token : tokens) {
            int colon = token.indexOf(':');
            if (colon <= 0) continue;
            String k = token.substring(0, colon).trim();
            String v = token.substring(colon + 1).trim();
            if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) {
                v = v.substring(1, v.length() - 1);
            }
            map.put(k, v);
        }
        return map;
    }

    private static String stripExifPrefix(String s) {
        if (s.startsWith("UNICODE\0")) return s.substring(8);
        if (s.startsWith("ASCII\0\0\0")) return s.substring(8);
        return s;
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    private static String nonNull(String s) {
        return s == null ? "" : s.trim();
    }
}
