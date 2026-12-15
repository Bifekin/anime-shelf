package com.animeshelf.app;

import android.app.*;
import android.content.Context;
import android.content.res.ColorStateList;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** Shared compact surfaces for tag actions, forms and searchable staged selections. */
public final class TagUi {
    public static LinearLayout column(Context c){LinearLayout v=new LinearLayout(c);v.setOrientation(LinearLayout.VERTICAL);return v;}
    static AlertDialog.Builder dialog(Activity a,String title,String subtitle){
        return new GalleryDialogBuilder(a).setTitle(title).setMessage(subtitle);
    }
    static EditText field(Activity a,String hint){
        EditText text=new EditText(a);
        text.setTextSize(15);
        text.setTextColor(a.getColor(R.color.text));
        text.setHintTextColor(a.getColor(R.color.muted));
        text.setHint(hint);
        text.setSingleLine(true);
        text.setBackgroundTintList(ColorStateList.valueOf(GalleryPalette.action(a)));
        text.setMinimumHeight(Ui.dp(a,46));
        return text;
    }
    static AlertDialog input(Activity a,String title,String hint,String initial,Consumer<String> saved){
        return input(a,title,hint,initial,null,saved);
    }
    static AlertDialog input(Activity a,String title,String hint,String initial,String note,Consumer<String> saved){
        LinearLayout body=column(a);body.setPadding(Ui.dp(a,20),Ui.dp(a,4),Ui.dp(a,20),Ui.dp(a,8));EditText text=field(a,hint);text.setText(initial);body.addView(text);
        if(note!=null){TextView explanation=Ui.muted(a,note);explanation.setPadding(0,Ui.dp(a,8),0,0);body.addView(explanation);}
        AlertDialog dialog=new GalleryDialogBuilder(a).setTitle(title).setView(body).setPositiveButton("保存",null).setNegativeButton("取消",null).create();dialog.show();
        dialog.getButton(-1).setOnClickListener(v->{String value=text.getText().toString().trim();if(value.isEmpty()){text.setError("请输入内容");return;}try{saved.accept(value);dialog.dismiss();}catch(Exception e){text.setError(SidecarManager.message(e));}});
        if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);return dialog;
    }
    static void confirm(Activity a,String title,String message,Runnable yes){
        dialog(a,title,message).setPositiveButton("确定",(x,n)->yes.run()).setNegativeButton("取消",null).show();
    }
    static void openTagGallery(Activity activity,View hapticAnchor,long tagId,String tagName){
        if(activity==null||activity.isFinishing()||activity.isDestroyed()||tagId<=0)return;
        if(hapticAnchor!=null)Haptics.perform(hapticAnchor,HapticFeedbackConstants.LONG_PRESS);
        LibraryQuery query=new LibraryQuery();
        query.mode="tag";
        query.id=tagId;
        activity.startActivity(new android.content.Intent(activity,GalleryActivity.class)
                .putExtra("query",query.json())
                .putExtra("title","# "+(tagName==null?"":tagName)));
    }
    static final class Choice {
        final long id;final String name,hint,search;final int depth;
        Choice(long id,String name,String hint){this(id,name,hint,0);}
        Choice(long id,String name,String hint,int depth){
            this.id=id;this.name=name;this.hint=hint;this.depth=depth;
            search=(name+" "+hint).toLowerCase(Locale.ROOT);
        }
    }
    static final class ChoiceViews {LinearLayout row;TextView name,hint;CompoundButton check;boolean multi;}
    static View choiceRow(Activity a,Choice choice,boolean selected,boolean multi){return choiceRow(a,choice,selected,multi,null);}
    static View choiceRow(Activity a,Choice choice,boolean selected,boolean multi,View recycled){
        ChoiceViews h=recycled!=null&&recycled.getTag() instanceof ChoiceViews?(ChoiceViews)recycled.getTag():null;
        if(h==null||h.multi!=multi){h=new ChoiceViews();h.multi=multi;h.row=new LinearLayout(a);h.row.setOrientation(LinearLayout.HORIZONTAL);h.row.setGravity(Gravity.CENTER_VERTICAL);h.row.setPadding(Ui.dp(a,12),Ui.dp(a,8),Ui.dp(a,8),Ui.dp(a,8));h.row.setMinimumHeight(Ui.dp(a,54));h.row.setTag(h);
            LinearLayout labels=column(a);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);h.row.addView(labels,p);h.name=Ui.title(a,"",15);h.name.setTypeface(h.name.getTypeface(),android.graphics.Typeface.NORMAL);labels.addView(h.name);h.hint=Ui.muted(a,"");h.hint.setPadding(0,Ui.dp(a,3),0,0);labels.addView(h.hint);
            h.check=multi?new CheckBox(a):new RadioButton(a);h.check.setClickable(false);h.check.setFocusable(false);h.check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);h.row.addView(h.check,new LinearLayout.LayoutParams(Ui.dp(a,40),Ui.dp(a,40)));
        }
        h.row.setPaddingRelative(Ui.dp(a,12+Math.min(choice.depth,8)*14),Ui.dp(a,8),Ui.dp(a,8),Ui.dp(a,8));
        h.name.setText(choice.depth>0?"↳ "+choice.name:choice.name);h.hint.setText(choice.hint);h.hint.setVisibility(choice.hint==null||choice.hint.isEmpty()?View.GONE:View.VISIBLE);h.check.setChecked(selected);h.check.setButtonTintList(ColorStateList.valueOf(selected?GalleryPalette.action(a):a.getColor(R.color.muted)));h.row.setContentDescription(choice.name+(choice.hint==null||choice.hint.isEmpty()?"":"，"+choice.hint)+(selected?"，已选":"，未选"));h.row.setActivated(selected);return h.row;
    }
    static final class Chooser {
        final Activity activity;final List<Choice> all,visible=new ArrayList<>();final Set<Long> selected;final boolean multi;
        private SearchStyle compact;
        final EditText search;final ListView list;final TextView empty;final BaseAdapter adapter;final AlertDialog dialog;
        Chooser(Activity a,String title,String subtitle,List<Choice> choices,Collection<Long> initial,boolean multiple,String primary,Consumer<Set<Long>> saved,String extra,Consumer<Set<Long>> extraAction){
            activity=a;all=new ArrayList<>(choices);visible.addAll(all);selected=new LinkedHashSet<>(initial);multi=multiple;
            LinearLayout body=column(a);body.setPadding(Ui.dp(a,12),0,Ui.dp(a,12),Ui.dp(a,4));search=field(a,"搜索名称");body.addView(search,new LinearLayout.LayoutParams(-1,Ui.dp(a,46)));
            FrameLayout frame=new FrameLayout(a);LinearLayout.LayoutParams area=new LinearLayout.LayoutParams(-1,Ui.dp(a,Math.max(80,Math.min(Math.min(320,a.getResources().getConfiguration().screenHeightDp-280),Math.max(108,choices.size()*58)))));area.topMargin=Ui.dp(a,8);body.addView(frame,area);
            list=new ListView(a);list.setId(android.R.id.list);list.setDivider(null);frame.addView(list,new FrameLayout.LayoutParams(-1,-1));empty=Ui.muted(a,choices.isEmpty()?"还没有可选项目":"没有匹配结果");empty.setGravity(Gravity.CENTER);frame.addView(empty,new FrameLayout.LayoutParams(-1,-1));list.setEmptyView(empty);
            adapter=new BaseAdapter(){public int getCount(){return visible.size();}public Choice getItem(int n){return visible.get(n);}public long getItemId(int n){return getItem(n).id;}public View getView(int n,View old,ViewGroup parent){Choice c=getItem(n);return row(c,old);}};list.setAdapter(adapter);
            AlertDialog.Builder builder=TagUi.dialog(a,title,subtitle).setView(body).setNegativeButton("取消",null);
            if(multi)builder.setPositiveButton(primary,null);if(extra!=null)builder.setNeutralButton(extra,(d,n)->extraAction.accept(new LinkedHashSet<>(selected)));dialog=builder.create();
            list.setOnItemClickListener((p,v,n,id)->{long key=visible.get(n).id;if(multi){if(!selected.remove(key))selected.add(key);adapter.notifyDataSetChanged();}else{Set<Long> value=new LinkedHashSet<>();value.add(key);saved.accept(value);dialog.dismiss();}});
            search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int count,int after){}public void afterTextChanged(Editable e){}public void onTextChanged(CharSequence s,int st,int before,int count){String q=s.toString().trim().toLowerCase(Locale.ROOT);visible.clear();for(Choice c:all)if(q.isEmpty()||c.search.contains(q))visible.add(c);adapter.notifyDataSetChanged();empty.setText(all.isEmpty()?"还没有可选项目":"没有匹配结果");}});
            dialog.setOnShowListener(d->{if(multi)dialog.getButton(-1).setOnClickListener(v->{try{saved.accept(new LinkedHashSet<>(selected));dialog.dismiss();}catch(Exception e){search.setError(SidecarManager.message(e));}});if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);});
        }
        private View row(Choice choice, View old) {
            boolean active = selected.contains(choice.id);
            View row = choiceRow(activity,choice,active,multi,old);
            if(compact != null) {
                ChoiceViews views = (ChoiceViews) row.getTag();
                views.check.setVisibility(View.GONE);
                views.name.setTextColor(active ? compact.onFill : compact.ink);
                views.hint.setTextColor(active ? compact.onFill : compact.muted);
                row.setMinimumHeight(compact.dp(48));
                row.setBackground(active ? compact.shape(compact.fill,4,0) : null);
            }
            return row;
        }
        void showCompact(SearchStyle ui) {
            compact = ui;
            ui.searchField(search);
            search.getLayoutParams().height = ui.dp(48);
            View frame = (View) list.getParent();
            int height = activity.getResources().getConfiguration().screenHeightDp;
            int rows = Math.max(1, Math.min(6, Math.min(all.size(), height / (3 * 48))));
            frame.getLayoutParams().height = ui.dp(rows * 48);
            dialog.show();
            ui.dialog(dialog);
            for (int index = 0; index < visible.size(); index++) {
                if (selected.contains(visible.get(index).id)) {
                    if (index >= rows) list.setSelection(index - rows + 1);
                    break;
                }
            }
        }
        void show(){dialog.show();}
    }
}
