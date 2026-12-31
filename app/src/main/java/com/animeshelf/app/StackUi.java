package com.animeshelf.app;

import android.app.Activity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public final class StackUi {
    static CheckBox copyOption(Activity activity) {
        CheckBox toggle = new CheckBox(activity);
        toggle.setText("与原图组成版本堆叠");
        ActionStyle.toggle(toggle);
        toggle.setChecked(activity.getSharedPreferences("display",0).getBoolean("stackEditedCopy",false));
        return toggle;
    }

    static boolean copyPreference(Activity a, CheckBox toggle) {
        boolean group = toggle.getVisibility() == View.VISIBLE && toggle.isChecked();
        a.getSharedPreferences("display",0).edit().putBoolean("stackEditedCopy",toggle.isChecked()).apply();
        return group;
    }

    static void groupEditedCopy(android.content.Context context, Models.MediaItem source, Models.MediaItem copy) {
        try {
            LibraryQuery query = new LibraryQuery();
            if (source.hidden && copy.hidden) query.filter = "hidden";
            new StackRepository(AppDatabase.get(context)).group(List.of(source.id,copy.id),query);
            StackRepository.changed(context);
        } catch (Exception failure) {
            android.util.Log.w("AnimeShelf","Saved edit copy could not join stack",failure);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(()->Ui.toast(context,"副本已保存，版本堆叠未建立"));
        }
    }

    static void autoGroup(Activity a) {
        StackRepository repository = new StackRepository(AppDatabase.get(a));
        TaskUi.loadRead(a,a.getString(R.string.auto_stack_find),repository::sameNameCandidates, groups -> {
            var content=TagUi.column(a);
            int side=Ui.dp(a,24);
            content.setPaddingRelative(side,Ui.dp(a,12),side,Ui.dp(a,4));
            var summary=new android.widget.TextView(a);
            summary.setText(a.getString(R.string.auto_stack_summary,groups.size()));
            summary.setTextSize(15);
            summary.setTextColor(a.getColor(R.color.text));
            content.addView(summary,new android.widget.LinearLayout.LayoutParams(-1,-2));
            CheckBox automatic = new CheckBox(a);
            automatic.setText(R.string.auto_stack_scan);
            ActionStyle.toggle(automatic);
            automatic.setSingleLine(false);
            automatic.setPaddingRelative(Ui.dp(a,6),0,0,0);
            content.addView(automatic,new android.widget.LinearLayout.LayoutParams(-1,-2));
            var prefs = a.getSharedPreferences("display",0);
            automatic.setChecked(prefs.getBoolean("autoStackSameName",false));
            automatic.setOnCheckedChangeListener((b,checked)->prefs.edit().putBoolean("autoStackSameName",checked).apply());
            new GalleryDialogBuilder(a).setTitle(R.string.auto_stack_title)
                    .setView(content).setNegativeButton(R.string.common_close,null).setPositiveButton(R.string.auto_stack_all,(d,which)->{
                        if(groups.isEmpty()) return;
                        TaskUi.notice(a,a.getString(R.string.auto_stack_progress),progress->{
                            int added=repository.groupCandidates(groups,progress);
                            if(added>0)StackRepository.changed(a);
                            return a.getString(R.string.auto_stack_done,added);
                        },null);
                    }).show();
        });
    }

    static StackSelection.Targets targets(List<Long> ids) {
        return ids instanceof StackSelection.Targets targets ? targets : null;
    }

    static boolean wholeGroupEnabled(android.content.Context activity) {
        return activity.getSharedPreferences("display",0).getBoolean("selectionStackWholeGroup",true);
    }

    static void setWholeGroupEnabled(Activity activity, boolean whole) {
        activity.getSharedPreferences("display",0).edit().putBoolean("selectionStackWholeGroup",whole).apply();
    }

    static String scopeSummary(Activity a,boolean whole,int count){
        return a.getString(whole?R.string.selection_stack_total:R.string.selection_single_total,count);
    }
    static boolean sameScope(Activity a,boolean whole){
        if(wholeGroupEnabled(a)==whole)return true;
        Ui.toast(a,a.getString(R.string.selection_scope_changed));
        return false;
    }

    static void withScope(Activity activity, List<Long> ids, LibraryQuery query, Consumer<List<Long>> action) {
        StackSelection.Targets selection = targets(ids);
        boolean search=query!=null&&"globalSearch".equals(query.mode)&&activity.getIntent().getBooleanExtra("searchManage",false);
        boolean whole=wholeGroupEnabled(activity);
        if(search){
            if(ids.isEmpty())return;
            LibraryQuery frozen=LibraryQuery.parse(query.json());
            boolean expand=whole&&selection!=null;
            int expected=expand?selection.expandedSize:ids.size();
            TaskUi.interactionWorker.execute(()->{
                try{
                    AppDatabase db=AppDatabase.get(activity);
                    var resolved=new StackRepository(db).expand(ids,expand?selection.stacks:List.of(),frozen);
                    boolean valid=resolved.size()==expected&&new java.util.HashSet<>(resolved).containsAll(ids);
                    activity.runOnUiThread(()->{
                        if(activity.isFinishing()||activity.isDestroyed()||!sameScope(activity,whole))return;
                        if(!valid){
                            if(activity instanceof GalleryActivity gallery)gallery.refreshSelection();
                            Ui.toast(activity,"所选图片或堆叠已变化，已刷新当前页，请核对后继续");
                            return;
                        }
                        action.accept(resolved);
                    });
                }catch(Exception failure){
                    activity.runOnUiThread(()->{if(!activity.isDestroyed())Ui.toast(activity,SidecarManager.message(failure));});
                }
            });
            return;
        }
        if (selection == null || !whole) {
            action.accept(selection == null ? ids : new java.util.ArrayList<>(ids));
            return;
        }
        LibraryQuery scope = LibraryQuery.parse(query.json());
        TaskUi.interactionWorker.execute(() -> {
            try {
                List<Long> resolved = new StackRepository(AppDatabase.get(activity)).expand(ids, selection.stacks, scope);
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()||!sameScope(activity,true)) return;
                    if (resolved.isEmpty()) Ui.toast(activity, "所选版本已变化，请刷新后重试");
                    else action.accept(resolved);
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) Ui.toast(activity,SidecarManager.message(error));
                });
            }
        });
    }

    static void openStackGrid(Activity activity, long stack, LibraryQuery source) {
        if (stack <= 0) return;
        LibraryQuery query = new LibraryQuery();
        query.mode = "stack";
        query.id = stack;
        query.filter = "hidden".equals(source.filter)?"hidden":"all";
        query.sort = "stack";
        query.grouping = "none";
        activity.startActivity(new android.content.Intent(activity,GalleryActivity.class)
                .putExtra("query",query.json()).putExtra("title","版本组"));
    }

    static void confirmDissolve(Activity a,StackSelection.Targets selected,LibraryQuery query,Runnable done){
        confirmDissolve(a,selected,query,done,null);
    }
    static void confirmDissolve(Activity a,StackSelection.Targets selected,LibraryQuery query,Runnable done,ShuffleGrant grant){
        var repo=new StackRepository(AppDatabase.get(a));
        String title=a.getString(R.string.stack_dissolve);
        TaskUi.loadRead(a,title,()->{
            var target=repo.previewDissolve(selected,query);
            if(grant!=null&&target.total()!=selected.expandedSize)throw ShuffleGrant.incomplete();
            return target;
        },target->
                Ui.confirm(a,title,a.getString(R.string.stack_dissolve_confirm,target.stacks().size(),target.total())+outsideNotice(target.outside()),
                        ()->TaskUi.load(a,title,()->{
                            if(grant!=null)grant.verify(a);
                            repo.dissolveConfirmed(target);
                            StackRepository.changed(a);
                            return target.cards();
                        },cards->{
                            BaseGalleryActivity.clearSubmittedSelection(a,cards);
                            if(done!=null)done.run();
                        })));
    }

    static void dissolve(Activity activity, List<Long> stacks, Runnable done) {
        TaskUi.notice(activity,"解散版本组",progress -> {
            new StackRepository(AppDatabase.get(activity)).dissolve(stacks);
            StackRepository.changed(activity);
            return "已解散版本组";
        },done);
    }

    static Button action(Activity a, String label, Runnable action) {
        Button button = Ui.button(a, label);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    static ImageView thumbnail(Activity a, Models.MediaItem image, int size) {
        ImageView view = new ImageView(a);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setContentDescription(image.name);
        ThumbnailLoader.get(a).load(image, view, size);
        return view;
    }

    static String description(Models.MediaItem image) {
        return image.name + "\n" + image.width + " × " + image.height + " · " + Ui.size(image.size)
                + "\n" + Ui.date(image.dateModified);
    }

    static void cover(Activity a, long stack, long image, LibraryQuery query, Runnable done) {
        cover(a,stack,image,query,done,null);
    }

    static void cover(Activity a,long stack,long image,LibraryQuery query,Runnable done,ShuffleGrant grant) {
        TaskUi.worker.execute(() -> {
            try {
                if(grant!=null)grant.verify(a);
                new StackRepository(AppDatabase.get(a)).covers(Map.of(stack, image), query);
                StackRepository.changed(a);
                a.runOnUiThread(() -> {
                    if (a.isFinishing() || a.isDestroyed()) return;
                    Ui.toast(a, "已设置主图");
                    if (done != null) done.run();
                });
            } catch (Exception failure) {
                a.runOnUiThread(() -> { if (!a.isDestroyed()) Ui.toast(a, SidecarManager.message(failure)); });
            }
        });
    }

    private static String outsideNotice(int count){
        return count==0?"":"\n其中 "+count+" 张在当前搜索结果之外。仅调整这些图片的堆叠关系，不移动或删除文件。";
    }

    static void form(Activity a, List<Long> ids, LibraryQuery query, Runnable done) {
        boolean manage=query!=null&&"globalSearch".equals(query.mode)&&a.getIntent().getBooleanExtra("searchManage",false);
        var repo=new StackRepository(AppDatabase.get(a));
        String title="堆叠为版本组";
        Runnable completed=()->{
            Ui.toast(a,"已组成版本堆叠");
            if(a instanceof GalleryActivity gallery)gallery.continueMerging();
            if(done!=null)done.run();
        };
        TaskUi.load(a,title,()->{
            if(ids instanceof ShuffleGrant grant){
                grant.verify(a);
                grant.requireCompleteStacks(a);
                var closure=repo.previewMerge(ids,query);
                if(closure.membership().size()!=ids.size())throw ShuffleGrant.incomplete();
                repo.groupConfirmed(ids,query,closure);
            }else if(manage){
                var scope=repo.previewMerge(ids,query);
                if(scope.outside()>0)return scope;
                repo.groupConfirmed(ids,query,scope);
            }else repo.group(ids,query);
            StackRepository.changed(a);
            return null;
        },scope->{
            if(scope==null){completed.run();return;}
            Ui.confirm(a,title,"将合并 "+scope.membership().size()+" 张图片的堆叠关系。"
                    +outsideNotice(scope.outside()),()->TaskUi.load(a,title,()->{
                        long stack=repo.groupConfirmed(ids,query,scope);
                        StackRepository.changed(a);
                        return stack;
                    },ignored->completed.run()));
        });
    }

    static void removeMembers(Activity a,List<Long> ids,LibraryQuery query,
                              StackRepository.MemberTarget target,Runnable done){
        Runnable apply=()->TaskUi.load(a,a.getString(R.string.similar_unstack),()->{
            ShuffleGrant.require(a,ids);
            new StackRepository(AppDatabase.get(a)).removeMembers(ids,query,target);
            StackRepository.changed(a);
            return ids.size();
        },count->{
            BaseGalleryActivity.clearSubmittedSelection(a,ids);
            Ui.toast(a,a.getString(R.string.similar_removed,count));
            if(done!=null)done.run();
        });
        if(target.size()-ids.size()>=2){apply.run();return;}
        String title=a.getString(R.string.similar_unstack);
        Runnable confirm=()->Ui.confirm(a,title,a.getString(R.string.similar_break_stack,ids.size(),target.size()),apply);
        if((LibraryInsights.MODE.equals(query.mode)||query.checkMediaGrants)&&target.size()==ids.size()+1){
            TaskUi.loadRead(a,title,()->{
                new StackRepository(AppDatabase.get(a)).checkRemainder(new java.util.HashSet<>(ids),query,target);
                return null;
            },ignored->confirm.run());
        }else confirm.run();
    }

    static void remove(Activity a, List<Long> ids, LibraryQuery query, Runnable done) {
        TaskUi.load(a, "更新版本堆叠", () -> {
            new StackRepository(AppDatabase.get(a)).remove(ids, query);
            StackRepository.changed(a);
            return ids.size();
        }, result -> {
            Ui.toast(a, "已更新版本堆叠");
            if (done != null) done.run();
        });
    }
}
