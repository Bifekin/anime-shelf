package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

import com.animeshelf.app.grid.MediaRecyclerView;

import java.util.function.IntConsumer;

/** Presentation changes apply to the existing window. Sort and query state stay with the host. */
final class MediaViewPanel {
    private final Activity host;
    private final Runnable refresh;
    private final SearchStyle ui;
    private final AlertDialog dialog;
    private final LinearLayout adaptation, columnSection, gallerySection, gridDetails, cleanRow, listSection;
    private static final java.util.List<String> LAYOUTS = java.util.List.of(
            MediaRecyclerView.LAYOUT_GRID, MediaRecyclerView.LAYOUT_WATERFALL,
            MediaRecyclerView.LAYOUT_JUSTIFIED, MediaRecyclerView.LAYOUT_MASONRY,
            MediaRecyclerView.LAYOUT_INFO);
    private static final String[] GRID_GAPS = {"无间距", "紧凑", "标准"};
    private int galleryHeight, masonryColumns;
    private final boolean supportsMasonry;
    private SearchWrap galleryDensity;
    private final boolean split;
    private final SearchWrap layouts, counts, scaling, spacing;
    private record Field(int bit, String label) {}
    private static final Field[] BADGES = {
            new Field(MediaOverlay.FAVORITE, "收藏"), new Field(MediaOverlay.RATING, "评分"),
            new Field(MediaOverlay.TAGS, "已有标签"), new Field(MediaOverlay.MODEL, "模型识别"),
            new Field(MediaOverlay.METADATA, "元数据状态"), new Field(MediaOverlay.STACK, "堆叠数量"),
            new Field(MediaOverlay.VIDEO, "视频标记")
    };
    private static final Field[] CAPTIONS = {
            new Field(MediaOverlay.NAME, "文件名"), new Field(MediaOverlay.RESOLUTION, "分辨率"),
            new Field(MediaOverlay.SIZE, "文件大小")
    };
    private final ScrollView scroll;
    private final CheckBox clean;
    private static final int[] DATE_FIELDS = {0, MediaOverlay.COLLECTED, MediaOverlay.DATE, MediaOverlay.TAKEN};
    private static final String[] DATE_LABELS = {"不显示", "收录日期", "最后修改日期", "拍摄日期"};
    private CheckBox priority, listPath;
    private SearchWrap captionDates, listDates;
    private int listDateField;
    private boolean pathEnabled;

    private final SearchSection badges, captions;
    private MediaOverlay overlay;
    private SearchSection open;
    private LinearLayout editor;
    private SearchWrap options;
    private Button showAll, hideAll;
    private final Button reset;
    private final TextView columnHint;
    private final int width;
    private MediaPresentation value;
    private final PagedGrid pager;
    private final SearchWrap stackChoices;
    private static final String[] STACK_LABELS={"堆叠","平铺","原地展开"};

    static AlertDialog open(Activity host, View anchor, Runnable refresh) {
        View grid = anchor instanceof MediaRecyclerView ? anchor : host.findViewById(R.id.grid);
        PagedGrid pager=grid instanceof MediaRecyclerView g && g.pagedHost() instanceof PagedGrid p
                && p.supportsStackView()?p:null;
        return new MediaViewPanel(host, pager, grid == null ? 0 : grid.getWidth(),
                grid instanceof MediaRecyclerView media && media.supportsMasonry(), refresh).dialog;
    }

    private MediaViewPanel(Activity host, PagedGrid pager, int width, boolean supportsMasonry, Runnable refresh) {
        this.pager=pager;
        this.host = host;
        this.width = width;
        this.supportsMasonry = supportsMasonry;
        this.refresh = refresh;
        value = MediaPresentation.forHost(host, supportsMasonry);
        masonryColumns = supportsMasonry ? MediaPresentation.masonrySelection(host) : 0;
        overlay = MediaOverlay.read(host);
        galleryHeight = MediaPresentation.galleryHeightDp(host);
        listDateField = MediaPresentation.listDateField(host);
        pathEnabled = MediaPresentation.listPath(host);
        ui = new SearchStyle(host);
        dialog = new AlertDialog.Builder(host).create();
        LinearLayout root = TagUi.column(host);
        root.setTag("media-view-panel");
        var header = ui.row();
        header.setPaddingRelative(ui.side, 0, 0, 0);
        TextView title = ui.text("更改视图", 17, ui.ink, true);
        title.setAccessibilityHeading(true);
        header.addView(title, Ui.lp(0, -2, 1));
        reset = ui.action(header, "恢复默认", () -> {
            if(pager!=null && pager.stackViewNeedsReset())pager.chooseStackView(PagedGrid.StackView.FOLDED);
            apply(MediaPresentation.DEFAULT, MediaOverlay.DEFAULT, MediaPresentation.DEFAULT_GALLERY_HEIGHT_DP, 0, false, 0);
            render();
        });
        ActionStyle.secondary(reset);
        reset.setTextSize(13);
        ActionStyle.compactSize(reset, 0, 34);
        ui.icon(header, "close", "关闭", ui.muted, dialog::dismiss);
        root.addView(header);
        ui.line(root, 0);
        scroll = new ScrollView(host);
        var config = host.getResources().getConfiguration();
        split = config.screenWidthDp >= 600 && config.screenHeightDp < 480 && config.fontScale <= 1.2f;
        var fields = TagUi.column(host);
        var density = fields;
        if (split) {
            var pane = new LinearLayout(host);
            pane.setPaddingRelative(ui.side, 0, ui.side, ui.dp(4));
            density = TagUi.column(host);
            pane.addView(fields, Ui.lp(0, -2, 0.42f));
            pane.addView(density, Ui.lp(0, -2, 0.58f));
            scroll.addView(pane);
        } else {
            fields.setPaddingRelative(ui.side, 0, ui.side, ui.dp(6));
            scroll.addView(fields);
        }
        root.addView(scroll, Ui.lp(-1, -2, 1));

        layouts = choices(fields, "布局", new String[]{"网格", "原比例网格", "等高画廊", "瀑布流", "信息列表"}, i ->
                apply(new MediaPresentation(LAYOUTS.get(i), value.columns(), value.automatic(), value.fit(),
                        value.gapDp(), value.filenames())));
        layoutIcon(0, "grid");
        layoutIcon(1, "aspectGrid");
        layoutIcon(2, "justifiedGrid");
        if (supportsMasonry) layoutIcon(3, "masonryGrid");
        else layouts.getChildAt(3).setVisibility(View.GONE);
        layoutIcon(4, "menu");
        stackChoices=pager==null?null:choices(fields,"堆叠显示",STACK_LABELS,index->{
            pager.chooseStackView(PagedGrid.StackView.values()[index]);
            render();
        });
        if(pager!=null){
            pager.observeStackView(this::render);
            dialog.setOnDismissListener(ignored->pager.observeStackView(null));
        }
        columnSection = TagUi.column(host);
        gallerySection = TagUi.column(host);
        density.addView(columnSection);
        density.addView(gallerySection);
        int max = MediaPresentation.maxColumns(host, width);
        String[] labels = new String[max + 1];
        labels[0] = "自动";
        for (int i = 1; i <= max; i++) labels[i] = Integer.toString(i);
        columnHint = ui.text("", 12, ui.muted, false);
        counts = choices(columnSection, "列数", labels, i -> {
            if (MediaRecyclerView.LAYOUT_MASONRY.equals(value.layout()))
                apply(value, overlay, galleryHeight, listDateField, pathEnabled, i);
            else apply(new MediaPresentation(value.layout(), i == 0 ? 3 : i, i == 0, value.fit(),
                    value.gapDp(), value.filenames()));
        }, columnHint);
        adaptation = TagUi.column(host);
        fields.addView(adaptation);
        scaling = choices(adaptation, "图片适配", new String[]{"裁切填充", "完整显示"}, i ->
                apply(new MediaPresentation(value.layout(), value.columns(), value.automatic(), i == 1,
                        value.gapDp(), value.filenames())));
        gridDetails = TagUi.column(host);
        density.addView(gridDetails);
        listSection = TagUi.column(host);
        density.addView(listSection);
        spacing = choices(gridDetails, "图片间距", GRID_GAPS, i ->
                apply(new MediaPresentation(value.layout(), value.columns(), value.automatic(), value.fit(),
                        i * 2, value.filenames())));
        clean = new CheckBox(host);
        clean.setText("纯净浏览");
        ui.compactOption(clean, 9);
        clean.setOnClickListener(v -> apply(new MediaOverlay(overlay.badges(), overlay.captions(),
                clean.isChecked(), overlay.namePriority())));
        cleanRow = ui.row();
        cleanRow.setPadding(0, ui.dp(split ? 4 : 13), 0, ui.dp(split ? 0 : 10));
        cleanRow.addView(clean, Ui.lp(-2, -2));
        cleanRow.addView(ContextHelp.tip(host, "纯净浏览",
                "临时隐藏可选角标、缩略图信息和短路径，保留离线状态、多选和堆叠入口。关闭后恢复原有显示设置。"));
        (split ? fields : gridDetails).addView(cleanRow);
        if (split) {
            var divider = Ui.lp(-1, ui.dp(1));
            divider.topMargin = ui.dp(5);
            var line = new View(host);
            line.setBackgroundColor(ui.rule);
            gridDetails.addView(line, divider);
        } else ui.line(gridDetails, 0);
        badges = section(gridDetails, "badges", "starOutline", "角标显示", true);
        captions = section(gridDetails, "captions", "file", "缩略图信息", false);
        captions.root.getChildAt(1).setVisibility(View.GONE);
        // Changing window bounds can shrink the scroll viewport after the disclosure first opens.
        scroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (open == null || b - t >= oldB - oldT) return;
            int top = SearchSection.top(scroll, open.bar);
            int below = top + open.root.getHeight() - scroll.getHeight();
            if (below > scroll.getScrollY()) scroll.scrollTo(0, Math.min(top, below));
        });
        render();
        dialog.setView(root);
        dialog.show();
        ui.centeredPanel(dialog);
        if (split) dialog.getWindow().setLayout(
                Math.min(ui.dp(680), host.getResources().getDisplayMetrics().widthPixels), -2);
    }

    private SearchSection section(LinearLayout parent, String key, String icon, String title, boolean badge) {
        var section = new SearchSection(ui, parent, key, icon, title, () -> toggle(badge ? badges : captions));
        section.bar.setPadding(0, 0, 0, 0);
        section.bar.addView(ContextHelp.tip(host, title, badge
                ? "可单独选择角标。隐藏可选角标仍保留离线状态、多选和堆叠入口。开启文件名优先时暂时隐藏评分。"
                : "文字叠加在缩略图底部。文件名、分辨率和大小可组合，日期只能选一种。纯净浏览开启时请先关闭它。"), 2);
        section.bar.setMinimumHeight(ui.dp(split ? 30 : 41));
        if (ui.narrow && ui.large) {
            section.title.setTextSize(14);
            section.title.setPaddingRelative(ui.dp(6), ui.dp(6), ui.dp(4), ui.dp(6));
            section.title.setMaxWidth(ui.dp(145));
        }
        if (split) {
            section.title.setPaddingRelative(ui.dp(8), 0, ui.dp(6), 0);
            section.value.setPaddingRelative(0, 0, ui.dp(6), 0);
        }
        section.title.setPaddingRelative(section.title.getPaddingStart(), section.title.getPaddingTop(),
                0, section.title.getPaddingBottom());
        return section;
    }

    private void collapse() {
        if (open == null) return;
        open.root.removeView(editor);
        open = null;
        editor = null;
        options = null;
        captionDates = null;
    }

    private void toggle(SearchSection section) {
        if (overlay.clean()) return;
        boolean expand = open != section;
        collapse();
        if (expand) {
            open = section;
            editor = TagUi.column(host);
            editor.setPadding(0, ui.dp(2), 0, ui.dp(8));
            open.root.addView(editor, 1, Ui.lp(-1, -2));
            options = new SearchWrap(host, Gravity.START, ui.narrow ? 4 : 6);
            editor.addView(options, Ui.lp(-1, -2));
            boolean badge = open == badges;
            for (Field field : badge ? BADGES : CAPTIONS) {
                var button = new CheckBox(host);
                button.setText(field.label());
                ui.compactOption(button, ui.narrow && ui.large ? 6 : 9);
                button.setOnClickListener(v -> {
                    if (open != section || overlay.clean()) return;
                    apply(badge ? new MediaOverlay(overlay.badges() ^ field.bit(), overlay.captions(), false, overlay.namePriority())
                            : new MediaOverlay(overlay.badges(), overlay.captions() ^ field.bit(), false, false));
                });
                options.addView(button, Ui.lp(-2, -2));
            }
            if (badge) {
                var bulk = new SearchWrap(host, Gravity.START, 4);
                bulk.setPadding(0, ui.dp(4), 0, 0);
                editor.addView(bulk, Ui.lp(-1, -2));
                showAll = ui.action(bulk, "全部显示", () -> allBadges(MediaOverlay.ALL));
                hideAll = ui.action(bulk, "隐藏可选角标", () -> allBadges(0));
                for (Button button : new Button[]{showAll, hideAll}) {
                    ActionStyle.secondary(button);
                    button.setTextSize(13);
                    ActionStyle.compactSize(button, 0, 30);
                }
            } else {
                var row = ui.row();
                row.setPadding(0, ui.dp(8), 0, 0);
                captionDates = choices(editor, "日期", DATE_LABELS, i -> {
                    if (open != captions || overlay.clean() || overlay.namePriority()) return;
                    int fields = (overlay.captions() & ~MediaOverlay.DATES) | DATE_FIELDS[i];
                    apply(new MediaOverlay(overlay.badges(), fields, false));
                });
                priority = new CheckBox(host);
                priority.setText("文件名优先");
                ui.compactOption(priority, 9);
                priority.setOnClickListener(v -> apply(new MediaOverlay(overlay.badges(), overlay.captions(),
                        false, priority.isChecked())));
                row.addView(priority, Ui.lp(-2, -2));
                row.addView(ContextHelp.tip(host, "文件名优先",
                        "暂时隐藏评分和其他底部信息，尽量显示完整文件名。文字最多占缩略图的一半，关闭后恢复原选择。"));
                editor.addView(row);
            }
            // Show as many options as the window allows, keeping the disclosure in view.
            section.reveal(scroll, 0, () -> open == section && dialog.isShowing());
        }
        renderDetails();
    }

    private void allBadges(int mask) {
        if (open == badges && !overlay.clean()) apply(new MediaOverlay(mask, overlay.captions(), false, overlay.namePriority()));
    }

    private void renderDetails() {
        if (overlay.clean()) collapse();
        clean.setChecked(overlay.clean());
        clean.setSelected(overlay.clean());
        details(badges, BADGES, overlay.visibleBadges());
        details(captions, CAPTIONS, overlay.visibleCaptions());
        if (open == badges) {
            showAll.setEnabled(overlay.badges() != MediaOverlay.ALL);
            hideAll.setEnabled(overlay.badges() != 0);
        } else if (open == captions) {
            mark(captionDates, dateIndex(overlay.captions()));
            for (int i = 0; i < captionDates.getChildCount(); i++)
                captionDates.getChildAt(i).setEnabled(!overlay.namePriority());
            captionDates.setAlpha(overlay.namePriority() ? .55f : 1f);
            priority.setChecked(overlay.namePriority());
            priority.setSelected(overlay.namePriority());
        }
    }

    private void details(SearchSection section, Field[] fields, int mask) {
        var names = new java.util.StringJoiner(" · ");
        for (int i = 0; i < fields.length; i++) {
            boolean active = (mask & fields[i].bit()) != 0;
            if (active) names.add(fields[i].label());
            if (open == section) {
                var button = (CheckBox) options.getChildAt(i);
                button.setChecked(active);
                button.setSelected(active);
                boolean masked = overlay.namePriority() && (section == captions || fields[i].bit() == MediaOverlay.RATING);
                button.setEnabled(!masked);
                button.setAlpha(masked ? .55f : 1f);
            }
        }
        if (section == captions && (mask & MediaOverlay.DATES) != 0)
            names.add(DATE_LABELS[dateIndex(mask)]);
        int count = Integer.bitCount(mask);
        String countLabel = "已选 " + count + " 项";
        String label = overlay.clean() ? "暂时隐藏" : section == captions && overlay.namePriority() ? "文件名优先" : count == 0 ? "不显示"
                : section == badges && count == fields.length ? "全部显示" : count <= 2 ? names.toString() : countLabel;
        String fallback = !overlay.clean() && count > 0 && count < fields.length ? countLabel : null;
        section.bar.setEnabled(!overlay.clean());
        section.arrow.setVisibility(overlay.clean() ? View.INVISIBLE : View.VISIBLE);
        section.bind(label, fallback, count > 0 && !overlay.clean(), open == section, false, null);
    }

    private void layoutIcon(int index, String type) {
        var icon = new StateListDrawable();
        icon.addState(new int[]{android.R.attr.state_checked}, new ToolbarIcons.Icon(type, ui.onFill));
        icon.addState(new int[]{}, new ToolbarIcons.Icon(type, ui.ink));
        icon.setBounds(0, 0, ui.dp(16), ui.dp(16));
        var button = (RadioButton) layouts.getChildAt(index);
        button.setCompoundDrawablesRelative(icon, null, null, null);
        button.setCompoundDrawablePadding(ui.dp(split ? 4 : 5));
        if (split) button.setPaddingRelative(ui.dp(6), button.getPaddingTop(), ui.dp(6), button.getPaddingBottom());
    }

    private LinearLayout heading(LinearLayout parent, String label, TextView hint) {
        var row = ui.row();
        row.setPadding(0, ui.dp(split ? 5 : 12), 0, ui.dp(split ? 4 : 6));
        var title = ui.text(label, 14, ui.ink, true);
        title.setAccessibilityHeading(true);
        row.addView(title, Ui.lp(-2, -2));
        if (hint != null) {
            hint.setGravity(Gravity.END);
            row.addView(hint, Ui.lp(0, -2, 1));
        }
        parent.addView(row);
        return row;
    }

    private SearchWrap choices(LinearLayout parent, String label, String[] options, IntConsumer choose) {
        return choices(parent, label, options, choose, null);
    }

    private SearchWrap choices(LinearLayout parent, String label, String[] options, IntConsumer choose, TextView hint) {
        var header=heading(parent, label, hint);
        if(options==STACK_LABELS)header.addView(ContextHelp.tip(host,label,
                "堆叠每组只显示一张，点角标可临时展开，再选「堆叠」收起全部。平铺让每张图按当前排序显示。原地展开在代表图的位置按组内顺序连续显示当前范围的成员。"
                +(pager.temporaryStackView()?"本页临时生效。":"普通图库共用此设置。")
                +"单叠命中过多时本次改用平铺。"));
        SearchWrap row = new SearchWrap(host, Gravity.START, ui.narrow || split ? 4 : 6);
        for (int i = 0; i < options.length; i++) {
            int index = i;
            RadioButton button = new RadioButton(host);
            button.setText(options[i]);
            ui.compactOption(button, options == DATE_LABELS || (hint != null && i != 0) ? 6 : 9);
            if (hint != null && i != 0) {
                ActionStyle.compactSize(button, ui.narrow || split ? 30 : 34, 30);
                button.setContentDescription(i + " 列");
            }
            button.setOnClickListener(v -> {
                if (!button.isSelected() || options==STACK_LABELS && index==0) choose.accept(index);
            });
            row.addView(button, Ui.lp(-2, -2));
        }
        SearchStyle.radioGroup(row, label);
        parent.addView(row, Ui.lp(-1, -2));
        return row;
    }

    private void apply(MediaPresentation next) {
        apply(next, overlay, galleryHeight);
    }

    private void apply(MediaOverlay next) {
        apply(value, next, galleryHeight);
    }

    private void apply(MediaPresentation next, MediaOverlay details, int height) {
        apply(next, details, height, listDateField, pathEnabled, masonryColumns);
    }

    private void apply(MediaPresentation next, MediaOverlay details, int height, int date, boolean path, int masonry) {
        if (!dialog.isShowing() || host.isFinishing() || host.isDestroyed()) return;
        if (value.equals(next) && overlay.equals(details) && height == galleryHeight
                && listDateField == date && pathEnabled == path && masonry == masonryColumns) return;
        if (masonryColumns != masonry) {
            MediaPresentation.saveMasonryColumns(host, masonry);
            masonryColumns = masonry;
        }
        if (listDateField != date || pathEnabled != path) {
            MediaPresentation.saveListDetails(host, date, path);
            listDateField = date;
            pathEnabled = path;
        }
        if (galleryHeight != height) {
            MediaPresentation.saveGalleryHeight(host, height);
            galleryHeight = height;
        }
        if (!value.equals(next)) next.save(host, supportsMasonry);
        if (!overlay.equals(details)) details.save(host);
        // The filename flag is also consumed by legacy display settings and specialist screens.
        value = MediaPresentation.forHost(host, supportsMasonry);
        overlay = details;
        render();
        refresh.run();
    }

    private void mark(SearchWrap row, int selected) {
        for (int i = 0; i < row.getChildCount(); i++) {
            RadioButton button = (RadioButton) row.getChildAt(i);
            button.setChecked(i == selected);
            button.setSelected(i == selected);
        }
    }

    private static int dateIndex(int mask) {
        for (int i = 1; i < DATE_FIELDS.length; i++)
            if ((mask & DATE_FIELDS[i]) != 0) return i;
        return 0;
    }

    private void renderList() {
        if (listDates == null) {
            listDates = choices(listSection, "日期", DATE_LABELS, i ->
                    apply(value, overlay, galleryHeight, DATE_FIELDS[i], pathEnabled, masonryColumns));
            listPath = new CheckBox(host);
            listPath.setText("简短路径");
            ui.compactOption(listPath, 9);
            var params = Ui.lp(-2, -2);
            params.topMargin = ui.dp(10);
            listSection.addView(listPath, params);
            listPath.setOnClickListener(v -> apply(value, overlay, galleryHeight, listDateField,
                    listPath.isChecked(), masonryColumns));
        }
        mark(listDates, dateIndex(listDateField));
        listPath.setChecked(pathEnabled);
        listPath.setSelected(pathEnabled);
    }

    private void render() {
        boolean masonry = MediaRecyclerView.LAYOUT_MASONRY.equals(value.layout());
        boolean gallery = MediaRecyclerView.LAYOUT_JUSTIFIED.equals(value.layout());
        boolean list = MediaRecyclerView.LAYOUT_INFO.equals(value.layout());
        mark(layouts, LAYOUTS.indexOf(value.layout()));
        if(stackChoices!=null)mark(stackChoices,pager.stackView().ordinal());
        columnSection.setVisibility(gallery || list ? View.GONE : View.VISIBLE);
        gallerySection.setVisibility(gallery ? View.VISIBLE : View.GONE);
        adaptation.setVisibility(MediaRecyclerView.LAYOUT_GRID.equals(value.layout()) ? View.VISIBLE : View.GONE);
        gridDetails.setVisibility(list ? View.GONE : View.VISIBLE);
        cleanRow.setVisibility(list ? View.GONE : View.VISIBLE);
        listSection.setVisibility(list ? View.VISIBLE : View.GONE);
        reset.setEnabled(!value.equals(MediaPresentation.DEFAULT) || !overlay.equals(MediaOverlay.DEFAULT)
                || galleryHeight != MediaPresentation.DEFAULT_GALLERY_HEIGHT_DP || listDateField != 0 || pathEnabled
                || masonryColumns != 0 || pager!=null && pager.stackViewNeedsReset());
        if (list) {
            collapse();
            renderList();
            return;
        }
        if (gallery) {
            if (galleryDensity == null) {
                galleryDensity = choices(gallerySection, "图片大小", new String[]{"小图", "中图", "大图", "超大图"},
                        i -> apply(value, overlay, MediaPresentation.galleryHeightAt(i)));
            }
            mark(galleryDensity, MediaPresentation.galleryHeightIndex(galleryHeight));
        }
        int selected = masonry ? masonryColumns : value.automatic() ? 0 : value.columns();
        mark(counts, selected);
        int actual = masonry ? MediaPresentation.masonryColumns(host, width) : value.resolvedColumns(host, width);
        columnHint.setText(selected > 0 && actual != selected
                ? "已设 " + selected + " 列，当前 " + actual + " 列" : "当前 " + actual + " 列");
        mark(scaling, value.fit() ? 1 : 0);
        mark(spacing, value.gapDp() / 2);
        renderDetails();
    }
}
