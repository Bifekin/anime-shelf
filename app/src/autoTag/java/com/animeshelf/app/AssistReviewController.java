package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Menu;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.zip.Inflater;

/** Owns candidate review sheets, accept/reject/ignore flows, tag association, and viewer handoff. */
final class AssistReviewController {
    private record LinkedReview(AssistRank.Row row, Models.Tag tag, AssistStore.ReviewImages images) {}

    private final AssistActivity activity;
    private final AssistStateHolder state;

    private AssistImageSheet reviewingSheet;
    private final Map<String, LinkedReview> readyAssociations = new LinkedHashMap<>();
    private boolean associationRunning;
    private volatile int previewTicket;
    private LinearLayout associationBar;
    private TextView associationStatus;
    private Button associationReview;

    AssistReviewController(AssistActivity activity, AssistStateHolder state) {
        this.activity = activity;
        this.state = state;
    }

    void bindAssociationBar(LinearLayout bar, TextView status, Button review) {
        this.associationBar = bar;
        this.associationStatus = status;
        this.associationReview = review;
        review.setOnClickListener(this::openAssociation);
    }

    boolean isAssociationRunning() {
        return associationRunning;
    }

    void clearAssociations() {
        readyAssociations.clear();
        updateAssociation(null);
    }

    void syncGlobalIgnores(List<AssistStore.Ignore> rules, Map<String, Long> links) {
        state.globalIgnores = rules;
        state.ignored.values().removeIf(row -> rules.stream().anyMatch(rule -> rule.matches(row)
                || (rule.tag() > 0 && row.feature != null && links.getOrDefault(row.feature.key(), 0L) == rule.tag())));
        AssistRank.Result current = activity.currentResult();
        int stagedCount = state.staged.size();
        for (var group : List.of(current.known, current.novel, current.characters, current.artists, current.ratings)) {
            for (var row : group) {
                if (rules.stream().anyMatch(rule -> rule.matches(row))) state.staged.remove(row.key());
            }
        }
        if (stagedCount != state.staged.size()) activity.persistReviewDraft();
    }

    void chooseKnown(AssistRank.Row row) {
        String key = row.feature != null && (AssistRank.role(row.feature)
                || AssistRank.artist(row.feature) || AssistRank.ratingCandidate(row.feature))
                ? row.feature.key() : null;
        choose(row, row.tag, key, row.title);
    }

    void discover(AssistRank.Row row) {
        if (row.tag > 0 || AssistRank.ratingCandidate(row.feature)) { chooseKnown(row); return; }
        AssistSelectionIndex index = activity.index();
        AssistStore store=activity.currentStore();
        int request=++previewTicket;
        AssistRank.Result current=activity.currentResult();
        TaskUi.interactionWorker.execute(()->{
            if(request!=previewTicket)return;
            try{
                var revision=AssistRecommendationCache.reviewRevision(store);
                var found=store.reviewImages(index.candidates(row,Set.of()),0,row.feature.key(),ignored->{});
                index.sort(found.eligible(),row,false);
                activity.runOnUiThread(()->{
                    if(request==previewTicket&&activity.alive()&&activity.index()==index&&current==activity.currentResult()
                            &&revision.sameVisibility(store)&&!activity.workflow().reviewing())
                        previewCandidate(row,found.eligible());
                });
            }catch(RuntimeException error){
                activity.runOnUiThread(()->{if(request==previewTicket&&activity.alive())Ui.toast(activity,SidecarManager.message(error));});
            }
        });
    }

    void cancelPreview(){previewTicket++;}

    private void previewCandidate(AssistRank.Row row,List<Models.MediaItem> matches) {
        AssistImageSheet sheet = candidateSheet(row, row.title + " · 推荐图片", matches, null).browseProgress().copyTitle(row.title);
        boolean artist = AssistRank.artist(row.feature);
        String create = artist ? "新建画师标签" : AssistRank.role(row.feature) ? "新建角色标签" : "新建标签";
        sheet.reviewButton(()->activity.workflow().fromPreview(row,sheet));
        sheet.open("新建标签", () -> AssistDialogs.input(activity, sheet.navigation, create, row.title, (form, value) -> {
            String name = value.trim();
            if (name.isEmpty()) { Ui.toast(activity, "请输入标签名称"); return; }
            activity.work(() -> activity.currentStore().createLinkedTag(row.feature.key(), name), created -> {
                Models.Tag tag = created.tag();
                if (created.created()) state.createdTags.add(tag.id);
                boolean continueReview = form.isShowing();
                if (continueReview) form.dismiss();
                activity.definitionChanged(continueReview
                        ? () -> { if (sheet.dialog.isShowing()) choose(row, tag.id, row.feature.key(), tag.name, sheet.navigation); }
                        : null);
            });
        }));
        sheet.open("关联标签", () -> chooseExisting(artist, sheet.navigation, (form, tag) -> associate(row, tag, sheet.navigation)))
                .popup("忽略标签", anchor -> ignoreMenu(row, false, anchor, sheet.dialog::dismiss))
                .open("不符合", () -> rejectCandidate(row, matches, sheet.navigation));
        sheet.show();
    }

    void ignoreMenu(AssistRank.Row row, boolean rating, View anchor, Runnable close) {
        PopupMenu popup = new PopupMenu(activity, anchor);
        ignoreChoices(popup.getMenu(), row, rating, close);
        popup.show();
    }

    private void ignoreChoices(Menu menu, AssistRank.Row row, boolean rating, Runnable close) {
        menu.add(0, 101, 0, "本次忽略").setOnMenuItemClickListener(item -> {
            if (!activity.requireRecommendations()) return true;
            close.run();
            state.ignored.put(row.key(), row);
            AssistStore.Confirmation previous=state.staged.remove(row.key());
            if(previous!=null)activity.persistReviewDraft();
            activity.render();
            String impact=previous==null?"":"，已移出 "+previous.images.size()+" 张待应用标注";
            ActionSnackbar.showUndo(activity,"本次已忽略「"+row.title+"」"+impact,()->{
                if(!activity.alive()||!activity.requireRecommendations()
                        ||!state.ignored.remove(row.key(),row))return;
                if(previous!=null&&state.globalIgnores.stream().noneMatch(rule->rule.matches(row))){
                    state.staged.putIfAbsent(row.key(),previous);
                    activity.persistReviewDraft();
                }
                activity.render();
            });
            return true;
        });
        menu.add(0, 102, 0, "全局忽略").setOnMenuItemClickListener(item -> {
            ignoreGlobally(new AssistStore.Ignore(rating ? 0 : row.tag,
                    row.feature == null ? null : row.feature.key(), row.title), close);
            return true;
        });
    }

    private void ignoreGlobally(AssistStore.Ignore rule, Runnable close) {
        AssistStore currentStore = activity.currentStore();
        int before=state.staged.values().stream().mapToInt(c->c.images.size()).sum();
        activity.work(() -> { currentStore.ignore(rule, true); return currentStore.ignores(); }, saved -> {
            close.run();
            syncGlobalIgnores(saved, activity.currentResult().links);
            activity.render();
            activity.refresh();
            int removed=before-state.staged.values().stream().mapToInt(c->c.images.size()).sum();
            Ui.toast(activity, "已全局忽略「" + rule.label() + "」"+(removed>0?"，移出 "+removed+" 张待应用标注":""));
        });
    }

    void manageIgnores() {
        if (activity.requireRecommendations()) AssistIgnoreManager.open(activity, state, this);
    }

    private List<Models.MediaItem> matches(AssistRank.Row row) {
        List<Models.MediaItem> selected = new ArrayList<>();
        for (var image : activity.currentImages()) {
            if (row.scores.containsKey(image.id)) selected.add(image);
        }
        return selected;
    }

    void restoreLocalIgnore(AssistRank.Row row) {
        sheet(row.title + " · 本次忽略", matches(row), null)
                .action("重新加入候选", () -> {
                    state.ignored.remove(row.key());
                    activity.render();
                    Ui.toast(activity, "已取消本次忽略");
                }).show();
    }

    void restoreGlobalIgnore(AssistStore.Ignore rule) {
        AssistStore currentStore = activity.currentStore();
        AssistEngine engine = activity.currentEngine();
        List<Models.MediaItem> scope = activity.currentImages();
        activity.work(() -> {
            List<AssistRank.Feature> features = AssistRank.load(activity, engine);
            Set<Long> matched = new HashSet<>();
            if (rule.feature() == null) {
                var all = AssistRank.recommend(currentStore, features, scope, () -> !activity.alive(), false);
                for (var group : List.of(all.known, all.novel, all.characters, all.artists, all.ratings)) {
                    for (var row : group) if (rule.matches(row)) matched.addAll(row.scores.keySet());
                }
            } else {
                AssistRank.Feature feature = AssistRank.ratingFeature(rule.feature());
                if (feature == null) {
                    for (var candidate : features) {
                        if (candidate.key().equals(rule.feature())) { feature = candidate; break; }
                    }
                }
                if (feature != null) {
                    byte[] raw = new byte[features.size()];
                    Inflater inflater = new Inflater();
                    try {
                        for (int offset = 0; offset < scope.size(); offset += BulkMetadataEdit.PAGE) {
                            if (!activity.alive()) break;
                            List<Models.MediaItem> page = scope.subList(offset, Math.min(offset + BulkMetadataEdit.PAGE, scope.size()));
                            AssistStore.RecommendationBatch batch = currentStore.recommendationBatch(page);
                            for (var image : page) {
                                if (!AssistStore.unpackInto(batch.scores().get(image.id), raw, inflater)) continue;
                                if (AssistRank.ratingCandidate(feature) || AssistRank.artist(feature)) {
                                    for (var prediction : AssistRank.predictions(engine, features, raw)) {
                                        if (prediction.feature().key().equals(feature.key())) { matched.add(image.id); break; }
                                    }
                                } else if (AssistRank.value(raw, feature.id) >= (AssistRank.role(feature) ? engine.role : engine.general)) {
                                    matched.add(image.id);
                                }
                            }
                        }
                    } finally {
                        inflater.end();
                    }
                }
            }
            List<Models.MediaItem> selected = new ArrayList<>();
            for (var image : scope) if (matched.contains(image.id)) selected.add(image);
            return selected;
        }, selected -> sheet(rule.label() + " · 全局忽略", selected, null)
                .details("缩略图为本批识别缓存中的匹配图片。取消全局忽略会恢复整个图库的推荐资格，仍按识别门槛和不符合记录筛选。")
                .action("取消全局忽略", () -> activity.work(() -> { currentStore.ignore(rule, false); return true; }, done -> {
                    activity.refresh();
                    Ui.toast(activity, "已取消全局忽略");
                })).show());
    }

    AssistImageSheet sheet(String title, List<Models.MediaItem> items, Set<Long> checked) {
        return new AssistImageSheet(activity, title, items, checked, id -> preview(items, id));
    }

    static boolean scoredCandidate(AssistRank.Row row) {
        return row.feature != null && !row.scores.isEmpty() && AssistRank.linkable(row.feature);
    }

    private AssistImageSheet candidateSheet(AssistRank.Row row, String title, List<Models.MediaItem> items, Set<Long> checked) {
        AssistImageSheet page = sheet(title, items, checked);
        if (state.showConfidence && scoredCandidate(row)) page.rawScores=row.scores;
        return page;
    }

    void rejectCandidate(AssistRank.Row row, List<Models.MediaItem> matches, AssistDialogs.Navigator parent) {
        AssistImageSheet review = candidateSheet(row, row.title + " · 标记不符合", matches, new LinkedHashSet<>());
        review.open("记为不符合", () -> reject(row, review.picked(), review)).show(parent);
    }

    void reject(AssistRank.Row row, List<Models.MediaItem> rejected, AssistImageSheet parent) {
        if (rejected.isEmpty() || !activity.requireRecommendations()) return;
        boolean byFeature = row.feature != null && (AssistRank.artist(row.feature) || AssistRank.ratingCandidate(row.feature) || row.tag == 0);
        long tag = byFeature ? 0 : row.tag;
        String feature = row.feature == null ? null : row.feature.key();
        AssistStore currentStore = activity.currentStore();
        AlertDialog confirm = new GalleryDialogBuilder(activity).setTitle("记为不符合？")
                .setMessage("这 " + rejected.size() + " 张不会再推荐此标签，可在“忽略与不符合”中恢复。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> activity.work(() -> currentStore.reject(feature, tag, rejected, false), done -> {
                    if(done.isEmpty()){Ui.toast(activity,"图片已变化，未新增不符合记录");return;}
                    List<Models.MediaItem> changed=new ArrayList<>();
                    for(var image:rejected)if(done.contains(image.id))changed.add(image);
                    activity.workflow().exclude(row,changed);
                    parent.navigation.close();
                    activity.refresh();
                })).create();
        parent.navigation.push(confirm);
    }

    void restoreRejected(AssistStore.Rejection rejection) {
        AssistStore currentStore = activity.currentStore();
        AssistImageSheet review = sheet(rejection.title() + " · 不符合标签", rejection.images(), new LinkedHashSet<>(mediaIds(rejection.images())));
        review.action("重新加入候选", () -> {
            List<Models.MediaItem> chosen = review.picked();
            if (chosen.isEmpty()) return;
            activity.work(() -> currentStore.reject(rejection.feature(), rejection.tag(), chosen, true).size(), count -> {
                activity.refresh();
                Ui.toast(activity, "已恢复 " + count + " 张的候选资格");
            });
        }).show();
    }

    void chooseExisting(boolean artist, AssistDialogs.Navigator nav, BiConsumer<AlertDialog, Models.Tag> selected) {
        AssistStore currentStore = activity.currentStore();
        activity.read(() -> {
            TagDraft draft = TagDraft.load(currentStore.library, Collections.emptyList());
            Set<Long> unavailable = artist ? AssistRank.characterTags(currentStore) : AssistRank.manualOnly(currentStore, draft);
            List<Models.Tag> tags = new ArrayList<>(draft.tags.values());
            tags.removeIf(t -> unavailable.contains(t.id) || AssistRank.reservedRating(t.name));
            return tags;
        }, items -> {
            AlertDialog[] form = {null};
            form[0] = AssistDialogs.search(activity, nav, "关联已有标签", "选择当前模型标签要关联的图库标签。",
                    items, t -> t.name, tag -> selected.accept(form[0], tag));
        });
    }

    static <T> void searchable(Activity a, String title, List<T> values, Function<T, String> name, Consumer<T> selected) {
        LinearLayout body = TagUi.column(a);
        EditText query = TagUi.field(a, "搜索");
        query.setSingleLine(true);
        body.addView(query);
        ListView list = new ListView(a);
        body.addView(list, new LinearLayout.LayoutParams(-1, Ui.dp(a, 350)));
        AlertDialog dialog = new GalleryDialogBuilder(a).setTitle(title).setView(body).setNegativeButton("取消", null).create();
        List<T> visible = new ArrayList<>();
        AtomicInteger generation = new AtomicInteger();
        Runnable filter = () -> {
            String q = query.getText().toString().trim().toLowerCase(Locale.ROOT);
            int request = generation.incrementAndGet();
            Runnable collect = () -> {
                if (generation.get() != request) return;
                List<T> matched = new ArrayList<>();
                List<String> labels = new ArrayList<>();
                for (T t : values) {
                    if (generation.get() != request) return;
                    String label = name.apply(t);
                    if (label.toLowerCase(Locale.ROOT).contains(q)) {
                        matched.add(t);
                        labels.add(label);
                        if (matched.size() >= 160) break;
                    }
                }
                a.runOnUiThread(() -> {
                    if (dialog.isShowing() && generation.get() == request) {
                        visible.clear();
                        visible.addAll(matched);
                        list.setAdapter(new ArrayAdapter<>(a, android.R.layout.simple_list_item_1, labels));
                    }
                });
            };
            if (!q.isEmpty() && values.size() > 1500) {
                list.setAdapter(null);
                visible.clear();
                TaskUi.worker.execute(collect);
            } else {
                collect.run();
            }
        };
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { filter.run(); }
            @Override public void afterTextChanged(Editable editable) {}
        });
        list.setOnItemClickListener((p, v, pos, id) -> { T item = visible.get(pos); dialog.dismiss(); selected.accept(item); });
        dialog.setOnDismissListener(d -> generation.incrementAndGet());
        dialog.show();
        filter.run();
    }

    private void choose(AssistRank.Row row, long tag, String feature, String name) {
        choose(row, tag, feature, name, new AssistDialogs.Navigator());
    }

    private void choose(AssistRank.Row row, long tag, String feature, String name, AssistDialogs.Navigator navigation) {
        if (name.isEmpty()) { Ui.toast(activity, "请输入标签名称"); return; }
        AssistStore current = activity.currentStore();
        String stageKey = AssistRank.rowKey(tag, row.feature);
        AssistStore.Confirmation prior = state.staged.get(stageKey);
        Set<Long> retained = AssistWorkflow.extras(activity.workflow().memory.edits.get(row.key()), prior);
        String draft = state.reviewDrafts.getString(reviewKey(stageKey, name));
        AssistSelectionIndex index=activity.index();
        activity.read(() -> {
            Set<Long> extra = new HashSet<>(retained);
            if (draft != null) {
                try { extra.addAll(SelectionStore.read(activity, draft)); }
                catch (IOException unavailable) { /* The review reports an expired draft when it opens. */ }
            }
            return prepareReview(current, index, row, tag, feature, extra, ignored -> {});
        }, found -> { if(activity.index()==index&&navigation.active())showReview(row, tag, feature, name, found, navigation); });
    }

    private static AssistStore.ReviewImages prepareReview(AssistStore current, AssistSelectionIndex index,
                                                          AssistRank.Row row, long tag, String feature,
                                                          Set<Long> retained, IntConsumer progress) {
        return current.reviewImages(index.candidates(row,retained),tag,row.tag>0?null:feature,progress);
    }

    String reviewKey(String stageKey, String name) {
        return activity.currentEngine().id + "|" + stageKey + "|" + name;
    }

    void loadRemaining(AssistImageSheet sheet, AssistRank.Row row, long tag, String feature) {
        List<Models.MediaItem> scope = activity.currentImages();
        if (AssistRank.ratingCandidate(row.feature) || (row.feature != null && AssistRank.artist(row.feature))
                || row.scores.size() >= scope.size()) return;
        Set<Long> loaded = new HashSet<>(mediaIds(sheet.images));
        AssistStore current = activity.currentStore();
        int[] offset = {0};
        record Page(AssistStore.ReviewImages found, int end) {}
        int version=sheet.pane==null?0:sheet.pane.version;
        sheet.more(() -> activity.read(() -> {
            int end = offset[0];
            List<Models.MediaItem> page = new ArrayList<>();
            while (end < scope.size()) {
                Models.MediaItem image = scope.get(end);
                if (!row.scores.containsKey(image.id) && !loaded.contains(image.id)) {
                    if (page.size() == 128) break;
                    page.add(image);
                }
                end++;
            }
            AssistStore.ReviewImages found = current.reviewImages(page, tag, row.tag > 0 ? null : feature, count -> {});
            return new Page(found, end);
        }, page -> {
            // Only commit the cursor if this exact sheet can still consume its page.
            if (!sheet.dialog.isShowing() || !sheet.navigation.active() || current != activity.currentStore()) return;
            if(sheet.pane!=null&&sheet.pane.version!=version)return;
            sheet.append(page.found(), page.end() < scope.size());
            offset[0] = page.end();
        }));
    }

    private void showReview(AssistRank.Row row, long tag, String feature, String name,
                            AssistStore.ReviewImages found, AssistDialogs.Navigator navigation) {
        if (activity.workflow().reviewing()) return;
        boolean artist = row.feature != null && AssistRank.artist(row.feature);
        boolean rating = AssistRank.ratingCandidate(row.feature);
        if ((!rating && AssistRank.reservedRating(name)) || (!artist && AssistRank.artistPrefix(name))) {
            Ui.toast(activity, "请使用对应的候选类型确认标签");
            return;
        }
        String stageKey = AssistRank.rowKey(tag, row.feature);
        String draftKey = reviewKey(stageKey,name);
        Set<Long> checked=null;
        String draft = state.reviewDrafts.getString(draftKey);
        if (draft != null) {
            try {
                List<Long> restored = SelectionStore.read(activity, draft);
                checked=new LinkedHashSet<>(restored);
            } catch (IOException unavailable) {
                Ui.toast(activity, "暂存的核对选择已失效");
            } finally {
                state.reviewDrafts.remove(draftKey);
            }
        }
        activity.workflow().detail(row,tag,name,found,navigation,checked);
    }

    private void associate(AssistRank.Row row, Models.Tag tag, AssistDialogs.Navigator navigation) {
        if (!activity.requireRecommendations()) return;
        AssistStore current = activity.currentStore();
        AssistSelectionIndex index=activity.index();
        int total = row.scores.size();
        navigation.close();
        associationRunning = true;
        activity.render();
        updateAssociation("正在关联「" + tag.name + "」…");
        TaskUi.associationWorker.execute(() -> {
            boolean saved = false;
            try {
                current.link(row.feature.key(), tag.id);
                saved = true;
                activity.sendBroadcast(new Intent(activity.getPackageName() + ".FILES_CHANGED").setPackage(activity.getPackageName()));
                activity.runOnUiThread(() -> { if (activity.alive()) updateAssociation("正在准备「" + tag.name + "」 · 0 / " + total + " 张"); });
                long[] lastUpdate = {0};
                AssistStore.ReviewImages found = prepareReview(current, index, row, tag.id, row.feature.key(), Set.of(), done -> {
                    long now = SystemClock.elapsedRealtime();
                    if (done != total && now - lastUpdate[0] < 150) return;
                    lastUpdate[0] = now;
                    activity.runOnUiThread(() -> {
                        if (activity.alive()) updateAssociation("正在准备「" + tag.name + "」 · " + done + " / " + total + " 张");
                    });
                });
                activity.runOnUiThread(() -> finishAssociation(true, new LinkedReview(row, tag, found), null));
            } catch (Exception error) {
                boolean linked = saved;
                activity.runOnUiThread(() -> finishAssociation(linked, null, SidecarManager.message(error)));
            }
        });
    }

    private void finishAssociation(boolean saved, LinkedReview ready, String error) {
        if (!activity.alive()) return;
        associationRunning = false;
        if (saved) { activity.reportChange(); activity.refresh(); }
        if (ready != null) readyAssociations.put(ready.row().feature.key(), ready);
        updateAssociation(error == null ? null : (saved ? "标签已关联，读取核对图片失败 · " : "关联失败 · ") + error);
        activity.render();
        activity.resumeQueuedRefresh();
    }

    void updateAssociation(String status) {
        if (associationBar == null) return;
        boolean ready = !readyAssociations.isEmpty();
        associationStatus.setText(status != null ? status : readyAssociations.size() + " 项关联待核对");
        associationBar.setVisibility(status != null || ready ? View.VISIBLE : View.GONE);
        associationReview.setVisibility(ready ? View.VISIBLE : View.GONE);
    }

    private void openAssociation(View anchor) {
        if (readyAssociations.isEmpty() || !activity.requireRecommendations()) return;
        if (readyAssociations.size() == 1) { openAssociation(readyAssociations.keySet().iterator().next()); return; }
        PopupMenu menu = new PopupMenu(activity, anchor);
        readyAssociations.forEach((key, value) -> menu.getMenu().add(value.tag().name + " · " + value.row().title)
                .setOnMenuItemClickListener(item -> { openAssociation(key); return true; }));
        menu.show();
    }

    private void openAssociation(String key) {
        if (!activity.requireRecommendations()) return;
        LinkedReview ready = readyAssociations.remove(key);
        if (ready == null) return;
        if (!associationRunning) updateAssociation(null);
        showReview(ready.row(), ready.tag().id, key, ready.tag().name, ready.images(), new AssistDialogs.Navigator());
    }

    private static List<Long> mediaIds(List<Models.MediaItem> items) {
        List<Long> out = new ArrayList<>();
        for (Models.MediaItem m : items) out.add(m.id);
        return out;
    }

    void openReviewViewer(AssistImageSheet sheet, String key, String label, long id) {
        try {
            // Keep the whole decision, but only page through the images actually on screen.
            String selectionToken = SelectionStore.save(activity, mediaIds(sheet.thumbnails.items()));
            String picks = SelectionStore.save(activity, new ArrayList<>(sheet.checked));
            reviewingSheet = sheet;
            state.reviewingKey = key;
            activity.startActivityForResult(new Intent(activity, ViewerActivity.class).putExtra("selectedId", id)
                    .putExtra("readOnlyReview", true).putExtra("selection", selectionToken)
                    .putExtra(ViewerActivity.REVIEW_SELECTION, picks)
                    .putExtra(ViewerActivity.REVIEW_LABEL, label), AssistActivity.REVIEW_VIEWER);
        } catch (IllegalStateException error) {
            Ui.toast(activity, SidecarManager.message(error));
        }
    }

    void applyViewerSelection(int result, Intent data) {
        String key = state.reviewingKey;
        AssistImageSheet sheet = reviewingSheet;
        state.reviewingKey = null;
        reviewingSheet = null;
        if (result != Activity.RESULT_OK || data == null || key == null) return;
        String picks = data.getStringExtra(ViewerActivity.REVIEW_SELECTION);
        if (picks == null) return;
        if (sheet == null || !sheet.dialog.isShowing()) {
            state.reviewDrafts.putString(key, picks);
            return;
        }
        try { sheet.select(SelectionStore.read(activity, picks)); }
        catch (IOException unavailable) { Ui.toast(activity, "无法恢复大图核对选择"); }
    }

    private void preview(List<Models.MediaItem> items, long id) {
        activity.startActivity(new Intent(activity, ViewerActivity.class).putExtra("selectedId", id)
                .putExtra("readOnlyReview", true)
                .putExtra("selection", SelectionStore.save(activity, mediaIds(items))));
    }
}
