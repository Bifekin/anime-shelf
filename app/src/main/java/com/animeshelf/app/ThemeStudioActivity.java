package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

import static com.animeshelf.app.ThemeStudioSession.IO;
import static com.animeshelf.app.ThemeStudioSession.MAIN;

/** Native, draft-only appearance editor. Only the sample follows uncommitted mode and color changes. */
public final class ThemeStudioActivity extends BaseGalleryActivity {
    private static final int PICK_BACKGROUND = 1, PICK_HEADER = 2;
    private final ArrayList<Runnable> bindings = new ArrayList<>();
    private ThemeStudioSession visit;
    private SearchStyle s;
    private GalleryPalette editorPalette;
    private final Button[] recipes = new Button[ThemeSpec.NAMES.length];
    private int activeRecipe = -2;
    private ThemePreview preview;
    private LinearLayout parameters;
    private Button apply, reset;
    private TextView status, selected;
    private SearchWrap samples;
    private AlertDialog crop;
    private Future<?> cropTask;
    private int cropTicket, stageHeight;
    private boolean tracking;
    private final Runnable drawFinal = () -> {
        if (themeActive()) {
            preview.finishAdjustment();
            showState();
        }
    };
    ScrollView editor;

    ThemeSpec draft() { return visit.draft; }

    @Override protected void onCreate(Bundle state) {
        Ui.prepare(this);
        super.onCreate(state);
        visit = getLastNonConfigurationInstance() instanceof ThemeStudioSession previous
                ? previous : new ThemeStudioSession(this);
        s = new SearchStyle(this);
        var cfg = getResources().getConfiguration();
        boolean sideBySide = cfg.screenWidthDp >= 680 ||
                (cfg.screenWidthDp >= 560 && cfg.screenHeightDp < 480);
        LinearLayout root = vertical();
        root.setFitsSystemWindows(true);
        LinearLayout toolbar = Ui.toolbar(this, "外观与主题", "恢复默认", this::resetDraft);
        toolbar.getChildAt(0).setOnClickListener(v -> leave());
        reset = (Button) toolbar.getChildAt(2);
        root.addView(toolbar);
        LinearLayout work = vertical();
        if (sideBySide) work.setOrientation(LinearLayout.HORIZONTAL);
        work.setBackgroundColor(s.bg);
        root.addView(work, Ui.lp(-1, 0, 1));
        LinearLayout stage = vertical();
        stage.setPadding(s.side, 0, s.side, s.dp(5));
        stage.setBackgroundColor(s.field);
        work.addView(stage, sideBySide ? Ui.lp(0, -1, .90f) : Ui.lp(-1, -2));
        LinearLayout tabBar = s.row();
        tabBar.setPadding(0, s.dp(8), 0, 0);
        stage.addView(tabBar, -1, -2);
        SearchWrap tabs = new SearchWrap(this);
        tabBar.addView(tabs, Ui.lp(0, -2, 1));
        String[] names = {"图库", "主菜单", "设置", "整理"};
        for (int i = 0; i < names.length; i++) {
            int index = i;
            Button tab = choice(tabs, names[i], () -> !visit.collapsed && visit.page == index,
                    () -> selectPreview(index));
            tab.setContentDescription("预览" + names[i]);
        }
        Button fold = action(tabBar, "收起预览", () -> {
            visit.collapsed = !visit.collapsed;
            refresh();
        });
        fold.setTextColor(s.muted);
        boolean compact = s.narrow || s.large || sideBySide;
        bindings.add(() -> {
            String label = visit.collapsed ? "展开" : "收起";
            fold.setText(compact ? label : label + "预览");
            fold.setContentDescription(label + "预览");
        });
        preview = new ThemePreview(this, this::showState);
        if (!sideBySide && state == null && getLastNonConfigurationInstance() == null
                && cfg.screenHeightDp < 500) visit.collapsed = true;
        // In a short landscape window use the exact space below the wrapping tabs.
        // screenHeightDp includes system bars on edge-to-edge devices.
        stageHeight = sideBySide
                ? (cfg.screenHeightDp < 530 ? LinearLayout.LayoutParams.MATCH_PARENT : s.dp(248))
                : s.dp(cfg.screenHeightDp < 620 ? 124 : 150);
        var stageLp = Ui.lp(-1, stageHeight);
        stageLp.topMargin = s.dp(8);
        stage.addView(preview, stageLp);
        editor = new ScrollView(this);
        editor.setClipToPadding(false);
        parameters = vertical();
        parameters.setPadding(s.side, 0, s.side, s.dp(18));
        editor.addView(parameters, -1, -2);
        work.addView(editor, sideBySide ? Ui.lp(0, -1, 1.1f) : Ui.lp(-1, 0, 1));
        setupPalette();
        setupBackground();
        setupHeader();
        s.line(root, 0);
        LinearLayout footer = s.row();
        footer.setBackgroundColor(s.field);
        footer.setPadding(s.side, s.dp(8), s.side, s.dp(8));
        status = s.text("", 12, s.muted, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        footer.addView(status, Ui.lp(0, -2, 1));
        Button cancel = Ui.button(this, "取消");
        cancel.setOnClickListener(v -> leave());
        ActionStyle.compactSize(cancel, 0, 36);
        bindings.add(() -> cancel.setTextColor(editorPalette.accent));
        footer.addView(cancel);
        apply = Ui.button(this, "应用");
        bindings.add(() -> {
            ActionStyle.tinted(apply, editorPalette.fill, true, true);
            ActionStyle.compactSize(apply, 66, 36);
            apply.setTextSize(14);
        });
        apply.setOnClickListener(v -> { if (apply.isEnabled()) visit.apply(); });
        var buttonLp = Ui.lp(-2, -2);
        buttonLp.leftMargin = s.dp(8);
        footer.addView(apply, buttonLp);
        root.addView(footer, -1, -2);
        setContentView(root);
        Ui.blueChrome(this, root);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::leave);
        }
        refresh();
        if (visit.scroll > 0) editor.post(() -> editor.scrollTo(0, visit.scroll));
    }

    private LinearLayout vertical() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    private SearchWrap flow(LinearLayout parent) {
        SearchWrap flow = new SearchWrap(this, Gravity.START, 7);
        flow.setPadding(0, s.dp(8), 0, 0);
        parent.addView(flow, -1, -2);
        return flow;
    }

    private TextView section(String title) {
        LinearLayout row = s.row();
        row.setPadding(0, s.dp(15), 0, 0);
        TextView caption = s.text(title, 15, s.ink, true);
        caption.setAccessibilityHeading(true);
        row.addView(caption, Ui.lp(0, -2, 1));
        TextView detail = s.text("", 12, s.muted, false);
        row.addView(detail, -2, -2);
        parameters.addView(row, -1, -2);
        return detail;
    }

    private TextView hint(String message) {
        TextView hint = s.text(message, 12, s.muted, false);
        hint.setPadding(0, s.dp(7), 0, 0);
        parameters.addView(hint, -1, -2);
        return hint;
    }

    private Button action(LinearLayout host, String label, Runnable run) {
        Button button = Ui.button(this, label);
        button.setTextSize(13);
        ActionStyle.compactSize(button, 0, 32);
        button.setOnClickListener(v -> {
            if (!visit.busy() && cropTask == null) run.run();
        });
        host.addView(button, -2, -2);
        return button;
    }

    private Button choice(LinearLayout host, String label, BooleanSupplier active, Runnable run) {
        Button button = action(host, label, run);
        bindings.add(() -> styleChoice(button, active.getAsBoolean(), 0));
        return button;
    }

    private void styleChoice(Button button, boolean active, int minWidth) {
        ActionStyle.choice(button, active);
        if (active) {
            s.surface(button, editorPalette.soft, 4, editorPalette.accent);
            button.setTextColor(editorPalette.onSoft);
        }
        ActionStyle.compactSize(button, minWidth, 32);
    }

    private void syncRecipe() {
        int active = draft().selectedPreset();
        if (active == activeRecipe) return;
        activeRecipe = active;
        selected.setText(active < 0 ? "自定义" : ThemeSpec.NAMES[active]);
        for (int i = 0; i < recipes.length; i++) {
            Button card = recipes[i];
            styleChoice(card, active == i, 90);
            if (s.large || s.narrow) {
                card.setPadding(s.dp(5), 0, s.dp(5), 0);
                card.setCompoundDrawablePadding(s.dp(4));
            }
        }
    }

    private void setupPalette() {
        section("明暗模式");
        SearchWrap modes = flow(parameters);
        String[] labels = {getString(R.string.settings_theme_system), getString(R.string.settings_theme_light),
                getString(R.string.settings_theme_dark)};
        int i = 0;
        for (String key : new String[]{"system", "light", "dark"}) {
            choice(modes, labels[i++], () -> key.equals(draft().mode), () -> {
                draft().mode = key;
                refresh();
            });
        }
        selected = section(getString(R.string.settings_theme));
        SearchWrap styles = flow(parameters);
        for (int index = 0; index < ThemeSpec.NAMES.length; index++) {
            int preset = index;
            ThemeSpec recipe = draft().copy();
            recipe.preset(index);
            Button card = action(styles, ThemeSpec.NAMES[index], () -> {
                draft().preset(preset);
                refresh();
            });
            recipes[index] = card;
            swatch(card, ThemeColors.seed(recipe.accent), 14);
        }
        section("自定义配色");
        SearchWrap colors = flow(parameters);
        Button accent = action(colors, "主题色", () -> ThemeColors.show(this, false));
        Button tone = action(colors, "背景色调", () -> ThemeColors.show(this, true));
        bindings.add(() -> {
            ActionStyle.outline(accent, false);
            ActionStyle.outline(tone, false);
            swatch(accent, ThemeColors.seed(draft().accent), 18);
            swatch(tone, draft().palette(this).tone.page, 18);
        });
    }

    void swatch(Button button, int color, int size) {
        GradientDrawable dot = s.shape(color, 4, s.outline);
        dot.setBounds(0, 0, s.dp(size), s.dp(size));
        button.setCompoundDrawables(dot, null, null, null);
        button.setCompoundDrawablePadding(s.dp(6));
    }

    private void setupBackground() {
        TextView state = section("应用壁纸");
        SearchWrap controls = flow(parameters);
        choice(controls, "关闭", () -> !draft().enabled, () -> {
            draft().enabled = false;
            refresh();
        });
        Button enable = choice(controls, "开启", () -> draft().enabled, () -> {
            if (draft().background.isEmpty()) pick(false);
            else {
                draft().enabled = true;
                selectPreview(0);
            }
        });
        Button replace = action(controls, "选择图片", () -> pick(false));
        Button adjust = action(controls, "调整位置", () -> position(false));
        Button remove = action(controls, "移除", () -> remove(false));
        ActionStyle.danger(remove, false);
        ActionStyle.compactSize(remove, 0, 32);
        SearchWrap scope = flow(parameters);
        TextView scopeTitle = s.text("壁纸显示范围", 13, s.ink, false);
        scopeTitle.setAccessibilityHeading(true);
        scope.addView(scopeTitle, -2, -2);
        choice(scope, "仅浏览界面", () -> !draft().allPages, () -> chooseScope(false));
        choice(scope, "全部常规界面", () -> draft().allPages, () -> chooseScope(true));
        boolean upgrading = visit.original.hasBackground() && !ThemeSpec.hasScope(this);
        TextView reason = hint("");
        samples = flow(parameters);
        LinearLayout sliders = vertical();
        parameters.addView(sliders, -1, -2);
        slider(sliders, "背景遮罩", 100, "%", () -> draft().mask, v -> draft().mask = v);
        // The stored and rendered value remains opacity, including after a backup restore.
        slider(sliders, "面板透明度", 100, "%", () -> 100 - draft().opacity, v -> draft().opacity = 100 - v);
        LinearLayout readability = settingRow(sliders, "自动增强文字可读性");
        Button enhance = action(readability, "开启", () -> {
            draft().enhance = !draft().enhance;
            refresh();
        });
        LinearLayout advanced = settingRow(sliders, "高级设置");
        TextView summary = s.text("", 12, s.muted, false);
        summary.setPadding(0, 0, s.dp(8), 0);
        advanced.addView(summary, -2, -2);
        Button toggle = action(advanced, "展开", () -> {
            visit.advanced = !visit.advanced;
            refresh();
        });
        LinearLayout effects = vertical();
        sliders.addView(effects, -1, -2);
        slider(effects, "背景模糊", 24, " dp", () -> draft().blur, v -> draft().blur = v);
        bindings.add(() -> {
            styleChoice(enhance, draft().enhance, 48);
            enhance.setText(draft().enhance ? "开启" : "关闭");
            enhance.setContentDescription("自动增强文字可读性，" + enhance.getText());
            enhance.setEnabled(!visit.busy());
            effects.setVisibility(visit.advanced ? View.VISIBLE : View.GONE);
            summary.setVisibility(visit.advanced ? View.GONE : View.VISIBLE);
            summary.setText(draft().blur == 0 ? "模糊关闭"
                    : "模糊 " + getString(R.string.theme_adjustment, draft().blur, " dp"));
            styleChoice(toggle, false, 48);
            toggle.setText(visit.advanced ? "收起" : "展开");
            toggle.setContentDescription(toggle.getText() + "高级设置");
            toggle.setEnabled(!visit.busy());
        });
        bindings.add(() -> {
            boolean has = !draft().background.isEmpty();
            boolean allowed = ThemeSpec.allowed(this);
            state.setText(has ? "已选图片" : "未选图片");
            replace.setText(has ? "更换图片" : "选择图片");
            replace.setVisibility(has ? View.VISIBLE : View.GONE);
            enable.setEnabled(allowed);
            enable.setText(has ? "开启" : "选择图片");
            replace.setEnabled(allowed);
            adjust.setVisibility(has ? View.VISIBLE : View.GONE);
            adjust.setEnabled(allowed && draft().hasBackground());
            if (allowed) replace.setTextColor(editorPalette.accent);
            if (adjust.isEnabled()) adjust.setTextColor(editorPalette.accent);
            remove.setVisibility(has ? View.VISIBLE : View.GONE);
            boolean enabled = allowed && draft().hasBackground();
            sliders.setVisibility(enabled ? View.VISIBLE : View.GONE);
            scope.setVisibility(enabled ? View.VISIBLE : View.GONE);
            reason.setVisibility(enabled || !allowed ? View.VISIBLE : View.GONE);
            if (!allowed) reason.setText("隐私保护已开启，仅显示纯色，暂时无法选图。");
            else if (draft().allPages) reason.setText("整理和编辑页也显示壁纸。原图画布及隐私页面除外。");
            else if (upgrading) reason.setText("升级后整理页默认使用纯色。选「全部常规界面」可恢复旧版范围。");
            else reason.setText("图库和搜索等页面显示壁纸，整理和编辑页使用纯色。");
        });
    }

    private void chooseScope(boolean allPages) {
        draft().allPages = allPages;
        selectPreview(ThemePreview.ORGANIZE);
    }

    private LinearLayout settingRow(LinearLayout host, String title) {
        LinearLayout row = s.row();
        row.setPadding(0, s.dp(8), 0, 0);
        row.addView(s.text(title, 13, s.ink, false), Ui.lp(0, -2, 1));
        host.addView(row, -1, -2);
        return row;
    }

    private void slider(LinearLayout host, String label, int to, String unit,
                        IntSupplier get, IntConsumer set) {
        LinearLayout row = settingRow(host, label);
        TextView value = s.text("", 13, s.accent, true);
        row.addView(value, -2, -2);
        SeekBar bar = new SeekBar(this);
        bar.setContentDescription(label);
        bar.setMax(to);
        bar.setPadding(s.dp(10), 0, s.dp(10), 0);
        host.addView(bar, -1, s.dp(30));
        bindings.add(() -> {
            bar.setProgressTintList(ColorStateList.valueOf(editorPalette.fill));
            bar.setThumbTintList(ColorStateList.valueOf(editorPalette.accent));
            bar.setProgress(get.getAsInt());
            value.setTextColor(editorPalette.accent);
            value.setText(getString(R.string.theme_adjustment, get.getAsInt(), unit));
            if (Build.VERSION.SDK_INT >= 30) bar.setStateDescription(value.getText());
            bar.setEnabled(!visit.busy());
        });
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar b) { tracking = true; }
            @Override public void onStopTrackingTouch(SeekBar b) {
                tracking = false;
                MAIN.removeCallbacks(drawFinal);
                drawFinal.run();
            }
            @Override public void onProgressChanged(SeekBar b, int progress, boolean user) {
                if (!user || visit.busy()) return;
                set.accept(progress);
                value.setText(getString(R.string.theme_adjustment, progress, unit));
                if (Build.VERSION.SDK_INT >= 30) b.setStateDescription(value.getText());
                preview.adjust();
                apply.setEnabled(false);
                MAIN.removeCallbacks(drawFinal);
                if (!tracking) MAIN.postDelayed(drawFinal, 150);
            }
        });
    }

    private void setupHeader() {
        TextView state = section("主菜单头图");
        SearchWrap modes = flow(parameters);
        String[] labels = {"关闭", "跟随壁纸", "独立选图"};
        for (int i = 0; i < labels.length; i++) {
            int mode = i;
            Button option = choice(modes, labels[i], () -> draft().headerMode == mode, () -> {
                if (mode == 2 && draft().header.isEmpty()) pick(true);
                else {
                    draft().headerMode = mode;
                    selectPreview(1);
                }
            });
            if (mode != 0) bindings.add(() -> option.setEnabled(ThemeSpec.allowed(this)));
        }
        Button move = action(modes, "调整位置", () -> position(true));
        SearchWrap controls = flow(parameters);
        Button replace = action(controls, "更换头图", () -> pick(true));
        Button remove = action(controls, "移除头图", () -> remove(true));
        ActionStyle.danger(remove, false);
        ActionStyle.compactSize(remove, 0, 32);
        TextView help = hint("");
        bindings.add(() -> {
            boolean has = !draft().header.isEmpty();
            boolean shown = !draft().headerId().isEmpty();
            boolean allowed = ThemeSpec.allowed(this);
            state.setText(has && draft().headerMode != 2 ? "已保留独立头图" : "");
            controls.setVisibility(has ? View.VISIBLE : View.GONE);
            replace.setVisibility(has ? View.VISIBLE : View.GONE);
            replace.setEnabled(allowed);
            move.setVisibility(shown ? View.VISIBLE : View.GONE);
            move.setEnabled(allowed);
            if (allowed) {
                move.setTextColor(editorPalette.accent);
                replace.setTextColor(editorPalette.accent);
            }
            remove.setVisibility(has ? View.VISIBLE : View.GONE);
            help.setText(draft().headerMode == 1 && !shown ? "请先开启应用壁纸，或改用独立选图。"
                    : "头图可单独调整位置，关闭后保留素材。");
        });
    }

    void selectPreview(int page) {
        visit.page = page;
        visit.collapsed = false;
        refresh();
    }

    void refresh() {
        if (visit.saved) {
            finish();
            return;
        }
        visit.discardUnused();
        if (visit.message != null && themeActive()) {
            Ui.toast(this, visit.message);
            visit.message = null;
        }
        // Follow the draft accent for editing feedback, keeping the applied day/night mode intact.
        editorPalette = new GalleryPalette(this, draft().accent, palette.tone.key);
        activeRecipe = -2;
        for (var bind : bindings) bind.run();
        preview.setVisibility(visit.collapsed ? View.INVISIBLE : View.VISIBLE);
        var lp = (LinearLayout.LayoutParams) preview.getLayoutParams();
        if (lp.height != (visit.collapsed ? 0 : stageHeight)) {
            lp.height = visit.collapsed ? 0 : stageHeight;
            lp.topMargin = visit.collapsed ? 0 : s.dp(8);
            preview.setLayoutParams(lp);
        }
        preview.show(draft(), visit.page, themeActive());
        showState();
    }

    private void showState() {
        syncRecipe();
        boolean working = visit.busy() || cropTask != null;
        boolean changed = visit.dirty();
        boolean privacy = !ThemeSpec.allowed(this)
                && (draft().hasBackground() || !draft().headerId().isEmpty());
        apply.setEnabled(changed && !working && !preview.loading && !preview.failed && !tracking && !privacy);
        reset.setEnabled(!working);
        status.setText(visit.saving ? "正在应用…" : visit.importing ? "正在读取图片…"
                : cropTask != null ? "正在读取原图…" : preview.loading ? "正在生成预览…"
                : privacy ? "隐私保护中，请先关闭图片"
                : preview.failed ? "预览失败，请重选或关闭图片"
                : changed ? "尚未应用" : "当前外观");
        status.setTextColor(preview.failed ? SettingsUi.dangerColor(this) : s.muted);
        samples.removeAllViews();
        boolean displayColors = themeActive() && ThemeSpec.allowed(this) && preview.colors.length > 0;
        samples.setVisibility(displayColors ? View.VISIBLE : View.GONE);
        if (displayColors) {
            samples.addView(s.text("从壁纸取色", 13, s.ink, false), s.large || s.narrow ? -1 : -2, -2);
            for (int color : preview.colors) {
                String key = ThemeColors.hex(color);
                Button swatch = action(samples, key, () -> {
                    draft().accent = ThemeColors.accentKey(color);
                    refresh();
                });
                swatch.setContentDescription("设为主题色 " + key);
                styleChoice(swatch, color == ThemeColors.seed(draft().accent), 0);
                swatch.setTextSize(11);
                swatch(swatch, color, 16);
            }
        }
    }

    private void resetDraft() {
        if (visit.busy()) return;
        visit.draft = ThemeSpec.defaults();
        refresh();
        Ui.toast(this, "已预览默认外观，应用后才会清除主题副本");
    }

    private void remove(boolean header) {
        if (header) {
            draft().header = "";
            if (draft().headerMode == 2) draft().headerMode = 0;
        } else {
            draft().background = "";
            draft().enabled = false;
        }
        refresh();
        Ui.toast(this, "应用后移除主题副本，不影响图库原图");
    }

    private void pick(boolean header) {
        AlertDialog notice = new AlertDialog.Builder(this)
                .setTitle(header ? "选择主菜单头图" : "选择应用壁纸")
                .setMessage("将保存独立的主题副本，移动或删除图库原图不会移除该副本。动态图片仅保留静帧。")
                .setNegativeButton("取消", null)
                .setPositiveButton("选择图片", (d, i) -> {
                    if (!ThemeSpec.allowed(this) || visit.busy()) return;
                    Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        visit.picking = true;
                        startActivityForResult(picker, header ? PICK_HEADER : PICK_BACKGROUND);
                    } catch (android.content.ActivityNotFoundException | SecurityException e) {
                        visit.picking = false;
                        Ui.toast(this, "无法打开系统图片选择器");
                    }
                }).show();
        ActionStyle.dialog(notice, false);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_BACKGROUND && request != PICK_HEADER) return;
        Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
        visit.select(uri, request == PICK_HEADER);
        showState();
    }

    private void position(boolean header) {
        if (!ThemeSpec.allowed(this)) return;
        String id = header ? draft().headerId() : draft().background;
        if (id.isEmpty()) return;
        int token = ++cropTicket;
        var app = getApplicationContext();
        cropTask = IO.submit(() -> {
            try {
                Bitmap source = ThemeImages.source(app, id, 1280);
                MAIN.post(() -> {
                    if (token != cropTicket) return;
                    cropTask = null;
                    showState();
                    if (!themeActive() || !ThemeSpec.allowed(this)) return;
                    ThemeSpec d = draft();
                    crop = ThemeCrop.show(this, source, header, header ? d.headX : d.bgX,
                            header ? d.headY : d.bgY, (x, y) -> {
                                if (header) {
                                    d.headX = x;
                                    d.headY = y;
                                } else {
                                    d.bgX = x;
                                    d.bgY = y;
                                }
                                selectPreview(header ? 1 : 0);
                            });
                });
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                MAIN.post(() -> {
                    if (token != cropTicket) return;
                    cropTask = null;
                    showState();
                    Ui.toast(this, "图片不可用，请重新选择");
                });
            }
        });
        showState();
    }

    private void hideImages() {
        cropTicket++;
        if (cropTask != null) cropTask.cancel(false);
        cropTask = null;
        if (crop != null) {
            crop.dismiss();
            crop = null;
        }
        samples.removeAllViews();
        preview.hideImages();
    }

    @Override void onThemePrivacyChanged() {
        if (!ThemeSpec.allowed(this)) hideImages();
        refresh();
    }

    @Override protected void onResume() {
        visit.listener = this::refresh;
        super.onResume();
    }

    @Override protected void onPause() {
        visit.listener = null;
        visit.scroll = editor.getScrollY();
        tracking = false;
        MAIN.removeCallbacks(drawFinal);
        hideImages();
        super.onPause();
    }

    @Override public Object onRetainNonConfigurationInstance() { return visit; }

    @Override protected void onDestroy() {
        if (!isChangingConfigurations()) visit.close();
        super.onDestroy();
    }

    @Override public void onBackPressed() { leave(); }

    private void leave() {
        if (visit.saving) return;
        if (!visit.dirty() && !visit.importing) {
            finish();
            return;
        }
        AlertDialog prompt = new AlertDialog.Builder(this)
                .setTitle("放弃尚未应用的更改？")
                .setNegativeButton("继续编辑", null)
                .setPositiveButton("放弃更改", (d, i) -> finish()).show();
        ActionStyle.dialog(prompt, true);
    }
}
