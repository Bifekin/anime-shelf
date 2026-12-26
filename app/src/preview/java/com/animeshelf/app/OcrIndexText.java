package com.animeshelf.app;

import android.graphics.RectF;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

/** One bounded, lossless UTF-8 body per image. Derived keys and display offsets share the same folding. */
final class OcrIndexText {
    static final int MAX_BYTES = 256 * 1024;
    private static final int MAX_LINES = 8192;
    private static final int MAX_KEYS = 32768;
    private static final int HEADER = 16, LINE = 16, TRAILER = 4;
    private static final int FORMAT = 1;
    private static final String LARGE = "文字过长，请手动处理";

    private OcrIndexText() {}

    // Fold only ASCII width/case and spaces. Never remove punctuation or guess similar glyphs.
    static String fold(String text, int[] positions) {
        StringBuilder result = new StringBuilder(text.length());
        boolean space = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= '\uff01' && ch <= '\uff5e') ch -= 0xfee0;
            if (ch >= 'A' && ch <= 'Z') ch += 'a' - 'A';
            if (Character.isSpaceChar(ch) || Character.isWhitespace(ch)) {
                if (space) continue;
                space = true;
                ch = ' ';
            } else space = false;
            if (positions != null) positions[result.length()] = i;
            result.append(ch);
        }
        if (positions != null) positions[result.length()] = text.length();
        return result.toString();
    }

    static String query(String text) {
        String normalized = fold(text, null);
        int start = normalized.startsWith(" ") ? 1 : 0;
        int end = normalized.endsWith(" ") ? normalized.length() - 1 : normalized.length();
        return end <= start ? "" : normalized.substring(start, end);
    }

    static int[] match(String text, String term) {
        String needle = query(term);
        if (needle.isEmpty()) return null;
        int[] offsets = new int[text.length() + 1];
        int start = fold(text, offsets).indexOf(needle);
        if (start < 0) return null;
        return new int[]{offsets[start], offsets[start + needle.length()]};
    }

    // Singles fit in 21 bits. The high component of every adjacent pair is strictly positive.
    private static int append(long[] keys, int at, String text, boolean singles) {
        int previous = -1;
        for (int i = 0; i < text.length();) {
            int point = text.codePointAt(i);
            if (singles) keys[at++] = point + 1L;
            if (previous >= 0) keys[at++] = ((previous + 1L) << 21) | point;
            previous = point;
            i += Character.charCount(point);
        }
        return at;
    }

    private static long[] unique(long[] keys, int count) {
        Arrays.sort(keys, 0, count);
        int used = 0;
        for (int i = 0; i < count; i++) {
            if (used == 0 || keys[i] != keys[used - 1]) keys[used++] = keys[i];
        }
        if (used > MAX_KEYS) throw new IllegalArgumentException(LARGE);
        return Arrays.copyOf(keys, used);
    }

    static long[] queryKeys(String normalized) {
        long[] keys = new long[normalized.length()];
        return unique(keys, append(keys, 0, normalized, normalized.codePointCount(0, normalized.length()) == 1));
    }

    static long[] keys(List<OcrSession.Line> lines) {
        int length = 0;
        for (OcrSession.Line line : lines) {
            if (line.text().length() > MAX_BYTES - length) throw new IllegalArgumentException(LARGE);
            length += line.text().length();
        }
        long[] keys = new long[length * 2];
        int count = 0;
        for (OcrSession.Line line : lines) count = append(keys, count, fold(line.text(), null), true);
        return unique(keys, count);
    }

    static byte[] encode(List<OcrSession.Line> lines, int width, int height) {
        if (lines.isEmpty()) return new byte[0];
        if (lines.size() > MAX_LINES) throw new IllegalArgumentException(LARGE);
        int total = HEADER + lines.size() * LINE + TRAILER;
        byte[][] texts = new byte[lines.size()][];
        for (int i = 0; i < lines.size(); i++) {
            String text = lines.get(i).text();
            if (text.length() > MAX_BYTES - total) throw new IllegalArgumentException(LARGE);
            total += (texts[i] = text.getBytes(StandardCharsets.UTF_8)).length;
            if (total > MAX_BYTES) throw new IllegalArgumentException(LARGE);
        }
        ByteBuffer out = ByteBuffer.allocate(total);
        out.putInt(FORMAT).putInt(width).putInt(height).putInt(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            OcrSession.Line line = lines.get(i);
            out.putInt(line.block());
            RectF box = line.box();
            if (box == null || box.isEmpty()) out.putLong(0);
            else out.putShort(unit(box.left)).putShort(unit(box.top))
                    .putShort(unit(box.right)).putShort(unit(box.bottom));
            out.putInt(texts[i].length).put(texts[i]);
        }
        out.putInt(checksum(out.array()));
        return out.array();
    }

    private static int checksum(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data, 0, data.length - TRAILER);
        return (int)crc.getValue();
    }

    private static short unit(float value) {
        return (short)Math.round(Math.min(1f, Math.max(0f, value)) * 65535f);
    }

    private static float unit(ByteBuffer in) {
        return (in.getShort() & 65535) / 65535f;
    }

    /** Verify all record boundaries even when the first line matches. Search allocates no boxes. */
    static boolean decode(byte[] data, String needle, List<OcrSession.Line> output) {
        ByteBuffer in = ByteBuffer.wrap(data);
        if (data.length < HEADER + TRAILER || data.length > MAX_BYTES
                || in.getInt(data.length - TRAILER) != checksum(data) || in.getInt() != FORMAT)
            throw new OcrIndex.Corrupt();
        in.limit(data.length - TRAILER);
        in.position(HEADER - 4);
        int count = in.getInt();
        if (count < 1 || count > MAX_LINES) throw new OcrIndex.Corrupt();
        boolean found = false;
        for (int i = 0; i < count; i++) {
            if (in.remaining() < LINE) throw new OcrIndex.Corrupt();
            int block = in.getInt();
            RectF box = null;
            if (output != null) box = new RectF(unit(in), unit(in), unit(in), unit(in));
            else in.getLong();
            int size = in.getInt();
            if (size < 0 || size > in.remaining()) throw new OcrIndex.Corrupt();
            if (output != null || !found) {
                String text = new String(data, in.position(), size, StandardCharsets.UTF_8);
                if (output != null) output.add(new OcrSession.Line(block, text, box.isEmpty() ? null : box));
                if (needle != null && fold(text, null).contains(needle)) found = true;
            }
            in.position(in.position() + size);
        }
        if (in.hasRemaining()) throw new OcrIndex.Corrupt();
        return found;
    }

    static List<OcrSession.Line> lines(byte[] data) {
        ArrayList<OcrSession.Line> result = new ArrayList<>();
        decode(data, null, result);
        return result;
    }
}
