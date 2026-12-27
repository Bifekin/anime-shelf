package com.animeshelf.app;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Locale;

/** Read-only list presentation. The existing media tile remains the thumbnail and stack hit target. */
public final class MediaInfoRow extends FrameLayout {
    private static final String[] STARS = {"未评级", "★", "★★", "★★★", "★★★★", "★★★★★"};

    /** Measured once per options change, not per item. Shared by the adapter and its scroll estimates. */
    public static final class Style {
        public final int height, side;
        final int titleHeight, lineHeight, background, secondary, accent, edge, star, warning, error;
        final boolean path, wide;
        final SimpleDateFormat date;
        final int dateField;
        final String dateLabel;

        public Style(Context c, int dateField, boolean showPath, boolean wide) {
            this.dateField = dateField;
            boolean showDate = dateField != 0;
            dateLabel = switch (dateField) {
                case MediaOverlay.COLLECTED -> "收录";
                case MediaOverlay.TAKEN -> "拍摄";
                default -> "修改";
            };
            GalleryPalette palette = GalleryPalette.of(c);
            background = palette.tone.card;
            edge = palette.tone.edge;
            boolean light = Ui.isLight(c);
            secondary = GalleryPalette.readable(c.getColor(R.color.muted), background, light);
            accent = GalleryPalette.readable(palette.accent, background, light);
            star = light ? 0xff945400 : 0xffffc762;
            warning = light ? 0xff984c00 : 0xffffbb6e;
            error = light ? 0xffb2273f : 0xffff8995;
            path = showPath;
            this.wide = wide;
            date = showDate ? new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT) : null;
            titleHeight = line(c, 15);
            lineHeight = line(c, 12);
            height = Math.max(Ui.dp(c, 96), Ui.dp(c, 12) + titleHeight
                    + (3 + (showDate && !wide ? 1 : 0) + (path && !wide ? 1 : 0)) * lineHeight);
            side = Math.min(Ui.dp(c, 104), height - Ui.dp(c, 12));
        }

        private static int line(Context c, int sp) {
            float px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp,
                    c.getResources().getDisplayMetrics());
            return (int)Math.ceil(px * 1.36f) + Ui.dp(c, 2);
        }

        public boolean matches(int field, boolean showPath, boolean wide) {
            return field == dateField && showPath == path && this.wide == wide;
        }
    }

    public final FrameLayout tile;
    private final LinearLayout columns, body, extra;
    private final TextView title, dimensions, rating, tags, status, modified, folder;
    private final MediaSymbols heart = new MediaSymbols("heart", true, true);
    private final View divider;
    private Style style;

    public MediaInfoRow(Context c) {
        super(c);
        setId(R.id.mediaTile);
        tile = (FrameLayout)android.view.LayoutInflater.from(c).inflate(R.layout.item_media, this, false);
        tile.setId(NO_ID);
        addView(tile, new LayoutParams(1, 1, Gravity.START | Gravity.CENTER_VERTICAL));
        columns = new LinearLayout(c);
        columns.setGravity(Gravity.CENTER_VERTICAL);
        columns.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        addView(columns, new LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        columns.addView(body);
        extra = new LinearLayout(c);
        extra.setOrientation(LinearLayout.VERTICAL);
        columns.addView(extra);
        title = label(body,15);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setTextColor(c.getColor(R.color.text));
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        int icon = Ui.dp(c,18);
        heart.setBounds(0,0,icon,icon);
        title.setCompoundDrawablePadding(Ui.dp(c,6));
        dimensions = label(body,12);
        var details = new LinearLayout(c);
        body.addView(details,new LinearLayout.LayoutParams(-1,-2));
        rating = label(details,12);
        rating.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        tags = label(details,12);
        tags.setPaddingRelative(Ui.dp(c,10),0,0,0);
        status = label(body,12);
        modified = label(extra,12);
        folder = label(extra,12);
        folder.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        divider = new View(c);
        addView(divider, new LayoutParams(-1,1,Gravity.BOTTOM));
    }

    private static TextView label(LinearLayout parent, int size) {
        var view = new TextView(parent.getContext());
        view.setTextSize(size);
        view.setIncludeFontPadding(false);
        view.setMaxLines(1);
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        view.setEllipsize(TextUtils.TruncateAt.END);
        parent.addView(view,new LinearLayout.LayoutParams(-1,-2));
        return view;
    }

    private void apply(Style s) {
        if (style == s) return;
        style = s;
        columns.setOrientation(s.wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        body.setLayoutParams(new LinearLayout.LayoutParams(s.wide ? 0 : -1, -2, s.wide ? 3 : 0));
        extra.setLayoutParams(new LinearLayout.LayoutParams(s.wide ? 0 : -1, -2, s.wide ? 2 : 0));
        extra.setPaddingRelative(s.wide ? Ui.dp(getContext(),20) : 0,0,0,0);
        extra.setVisibility(s.path || s.date != null ? VISIBLE : GONE);
        int inset = Ui.dp(getContext(),8);
        var lp = (LayoutParams)tile.getLayoutParams();
        lp.width = lp.height = s.side;
        lp.setMarginStart(inset);
        tile.setLayoutParams(lp);
        columns.setPaddingRelative(s.side + inset + Ui.dp(getContext(),12),0,inset*2,0);
        title.setMinHeight(s.titleHeight);
        for (TextView line : new TextView[]{dimensions,rating,tags,status,modified,folder}) {
            line.setMinHeight(s.lineHeight);
            line.setTextColor(s.secondary);
        }
        setBackgroundColor(s.background);
        divider.setBackgroundColor(s.edge);
    }

    public void bind(Models.MediaItem m, Style s) {
        apply(s);
        title.setText(m.name);
        title.setCompoundDrawablesRelative(null,null,m.favorite ? heart : null,null);
        String pixels = m.width > 0 && m.height > 0 ? m.width+" × "+m.height : "尺寸未知";
        String spec = pixels+"  ·  "+(m.size > 0 ? MediaCaption.bytes(m.size) : "大小未知");
        dimensions.setText(spec);
        int stars = Math.max(0,Math.min(5,m.rating));
        rating.setText(STARS[stars]);
        rating.setTextColor(stars == 0 ? s.secondary : s.star);
        String count = m.tagCount+" 个标签";
        tags.setText(count);
        String state = "FAILED".equals(m.metadataSaveState) ? "保存失败"
                : "CONFLICT".equals(m.metadataSaveState) ? "元数据冲突"
                : m.metadataPending ? "待保存" : "";
        status.setTextColor("FAILED".equals(m.metadataSaveState) ? s.error
                : "CONFLICT".equals(m.metadataSaveState) ? s.warning : s.accent);
        if (m.stackVisibleCount > 1)
            state += (state.isEmpty() ? "" : "  ·  ")+m.stackVisibleCount+" 个版本";
        status.setVisibility(state.isEmpty() ? GONE : VISIBLE);
        status.setText(state);
        modified.setVisibility(s.date == null ? GONE : VISIBLE);
        if (s.date != null) {
            long ms = MediaOverlay.timestamp(m, s.dateField);
            modified.setText(ms > 0 ? s.dateLabel + "于 " + s.date.format(ms) : s.dateLabel + "时间未知");
        }
        folder.setVisibility(s.path ? VISIBLE : GONE);
        if (s.path) {
            String path = MediaAdapter.shortPath(m);
            int slash = path == null ? -1 : path.lastIndexOf('/');
            folder.setText(slash > 0 ? path.substring(0,slash) : "—");
        }
        setContentDescription(m.name + (m.favorite ? "，已收藏" : "") + (m.offline ? "，离线" : "")
                + (m.video ? "，视频" : "") + "，" + spec + "，" + stars + " 星，"
                + count + (state.isEmpty() ? "" : "，" + state)
                + (s.date == null ? "" : "，" + modified.getText()) + (s.path ? "，" + folder.getText() : ""));
    }
}
