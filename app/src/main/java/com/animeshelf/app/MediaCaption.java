package com.animeshelf.app;

import android.content.Context;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.Calendar;

import static com.animeshelf.app.MediaOverlay.*;

/** Text for the existing translucent bottom overlay. Never alters the media or grid measurements. */
public final class MediaCaption {
    private static final String UNKNOWN = "—";
    private final int fields, horizontalInset, normalFont, minFont;
    private int width;
    private final boolean path;
    private final Calendar calendar;
    private final StringBuilder buffer = new StringBuilder(80);
    private int lines;

    public MediaCaption(Context context, int fields, boolean path) {
        this.fields = fields;
        this.path = path;
        // Match item_media's 10sp and 2dp insets. Limit only the very smallest artwork.
        horizontalInset = 2 * Ui.dp(context, 2) + Ui.dp(context, 6);
        normalFont = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10,
                context.getResources().getDisplayMetrics()));
        minFont = Ui.dp(context, 9);
        calendar = has(DATES) ? Calendar.getInstance() : null;
    }

    private boolean has(int field) { return (fields & field) != 0; }

    /** Return the actual overlay height, used only to keep stars above the text. */
    public int bind(TextView label, Models.MediaItem item, int imageHeight, int side) {
        width = Math.max(1, side - horizontalInset);
        int fontPx = Math.min(normalFont, Math.max(minFont, side / 5));
        if (label.getTextSize() != fontPx) label.setTextSize(TypedValue.COMPLEX_UNIT_PX, fontPx);
        if (label.getTag(R.id.mediaFilename) != this) {
            label.setTag(R.id.mediaFilename, this);
            label.setFallbackLineSpacing(false);
        }
        int lineHeight = Math.max(1, label.getLineHeight());
        // A short panorama may not even have room for one legible line.
        if (lineHeight > imageHeight / 2) {
            clear(label, false);
            return 0;
        }
        int maxLines = Math.max(1, has(NAME) && (path || fields == NAME)
                ? imageHeight / (2 * lineHeight) : imageHeight * 2 / (5 * lineHeight));
        String value = format(item, label.getPaint(), maxLines);
        if (label.getMaxLines() != lines) {
            label.setMaxLines(lines);
            label.setEllipsize(lines == 1 ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END);
        }
        int height = lines * lineHeight;
        var lp = (FrameLayout.LayoutParams) label.getLayoutParams();
        if (lp.height != height) {
            lp.height = height;
            label.setLayoutParams(lp);
        }
        label.setText(value);
        label.setVisibility(View.VISIBLE);
        return height;
    }

    /** Pooled gallery holders may later be borrowed by a picker with automatic wrapping. */
    public static void clear(TextView label, boolean legacy) {
        if (legacy && label.getTag(R.id.mediaFilename) != null) {
            label.setTag(R.id.mediaFilename, null);
            label.setTextSize(10);
            label.setFallbackLineSpacing(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            var lp = (FrameLayout.LayoutParams) label.getLayoutParams();
            lp.height = FrameLayout.LayoutParams.WRAP_CONTENT;
            label.setLayoutParams(lp);
        }
        if (label.getVisibility() != View.GONE) {
            label.setText(null);
            label.setVisibility(View.GONE);
        }
    }

    private static String line(String text) {
        if (text == null || text.isEmpty()) return UNKNOWN;
        return text.indexOf('\n') < 0 && text.indexOf('\r') < 0 ? text
                : text.replace('\n', ' ').replace('\r', ' ');
    }

    private void appendLine(String text, TextPaint paint) {
        if (lines++ > 0) buffer.append('\n');
        if (paint.measureText(text) <= width) {
            buffer.append(text);
            return;
        }
        // Keep each field on its own line so a long CJK name cannot displace the date.
        float space = Math.max(0, width - paint.measureText("…"));
        int end = text.length() - paint.breakText(text, false, space * .54f, null);
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end++;
        float spare = Math.max(0, space - paint.measureText(text, end, text.length()));
        int start = Math.min(end, paint.breakText(text, true, spare, null));
        if (start > 0 && Character.isHighSurrogate(text.charAt(start - 1))) start--;
        buffer.append(text, 0, start).append('…').append(text, end, text.length());
    }

    private void appendName(String text, TextPaint paint, int available) {
        int start = 0;
        // Use only as many lines as needed. Keep the extension on the last visible line.
        while (available-- > 1) {
            int end = start + paint.breakText(text, start, text.length(), true, width, null);
            if (end == text.length()) {
                if (lines++ > 0) buffer.append('\n');
                buffer.append(text, start, end);
                return;
            }
            if (end > start && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            if (end == start) break;
            if (lines++ > 0) buffer.append('\n');
            buffer.append(text, start, end);
            start = end;
        }
        appendLine(start == 0 ? text : text.substring(start), paint);
    }

    private String format(Models.MediaItem item, TextPaint paint, int limit) {
        // Keep the complete original text for accessibility and let TextView ellipsize one line.
        lines = 1;
        if (has(NAME) && !path && limit == 1) return line(item.name);
        if (path && (limit == 1 || fields == 0)) return line(MediaAdapter.shortPath(item));
        buffer.setLength(0);
        lines = 0;
        if (path) {
            String value = line(MediaAdapter.shortPath(item));
            int slash = value.lastIndexOf('/');
            if (!has(NAME)) appendLine(value, paint);
            else if (slash >= 0) appendLine(value.substring(0, slash + 1), paint);
        }
        if (has(NAME)) {
            // In the combined overlay leave room for the other requested fields.
            int reserved = Integer.bitCount(fields & (RESOLUTION | SIZE | DATES));
            appendName(line(item.name), paint, limit - lines - reserved);
        }
        if (lines < limit) {
            int start = lines;
            float used = 0;
            float space = paint.measureText("  ");
            for (int flag = RESOLUTION; flag <= DATE; flag <<= 1) {
                if (!has(flag == DATE ? DATES : flag)) continue;
                String value = switch (flag) {
                    case RESOLUTION -> item.width > 0 && item.height > 0 ? item.width + "×" + item.height : UNKNOWN;
                    case SIZE -> item.size > 0 ? bytes(item.size) : UNKNOWN;
                    default -> {
                        long ms = timestamp(item, fields);
                        yield ms > 0 ? day(ms, paint) : UNKNOWN;
                    }
                };
                float length = paint.measureText(value);
                if (lines > start && used + length + space <= width) {
                    buffer.append("  ").append(value);
                    used += length + space;
                } else if (lines < limit) {
                    appendLine(value, paint);
                    used = length;
                } else break;
            }
        }
        String result = buffer.toString();
        buffer.setLength(0);
        return result;
    }

    static String bytes(long value) {
        if (value < 1024) return value + " B";
        if (value < 1048576) return (value + 512) / 1024 + " KB";
        boolean gb = value >= 1073741824L;
        long tenths = Math.round(value / (gb ? 1073741824.0 : 1048576.0) * 10);
        return (tenths / 10) + "." + (tenths % 10) + (gb ? " GB" : " MB");
    }

    private String day(long ms, TextPaint paint) {
        calendar.setTimeInMillis(ms);
        int y = calendar.get(Calendar.YEAR), m = calendar.get(Calendar.MONTH) + 1, d = calendar.get(Calendar.DAY_OF_MONTH);
        return (paint.measureText("2026-12-28") > width ? two(y % 100) : Integer.toString(y))
                + "-" + two(m) + "-" + two(d);
    }

    private static String two(int value) { return value < 10 ? "0" + value : Integer.toString(value); }
}
