package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.function.Consumer;

/** Shared controls for actual media results, independent of their category. */
public final class MediaBrowseUi {
    final TextView title;
    final View titleSlot;
    final ImageButton button;
    final EditText input;
    private boolean expanded, selecting;

    public MediaBrowseUi(Activity a, TextView title, ImageButton button, String value, boolean expanded, Consumer<String> changed) {
        this(a,title,button,value,expanded,R.string.action_search_filename,R.string.studio_files_desc,changed);
        input.setId(R.id.mediaFilenameFilter);
    }

    public MediaBrowseUi(Activity a,TextView title,ImageButton button,String value,boolean expanded,String subject,
                  String description,Consumer<String> changed) {
        this(a,title,button,expanded,searchInput(a,subject,description,value),changed);
    }

    MediaBrowseUi(Activity a,TextView title,ImageButton button,String value,boolean expanded,
                  int hint,int description,Consumer<String> changed) {
        this(a,title,button,expanded,localizedInput(a,hint,description,value),changed);
    }

    private MediaBrowseUi(Activity a,TextView title,ImageButton button,boolean expanded,EditText field,Consumer<String> changed) {
        this.title=title;this.titleSlot=TitleCountLayout.slotOf(title);this.button=button;this.expanded=expanded;
        input=field;
        LinearLayout row=(LinearLayout)titleSlot.getParent();row.addView(input,row.indexOfChild(titleSlot)+1,new LinearLayout.LayoutParams(0,Ui.dp(a,40),1));
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){changed.accept(s.toString());}
            public void afterTextChanged(Editable text){}
        });
        input.setOnEditorActionListener((v,action,event)->{hideKeyboard();input.clearFocus();return true;});
        button.setOnClickListener(v->toggle());render();
    }

    static EditText searchInput(Activity a,String subject,String description,String value){
        return field(a,"搜索"+subject,description,value);
    }

    static EditText localizedInput(Activity a,int hint,int description,String value){
        return field(a,a.getString(hint),a.getString(description),value);
    }

    private static EditText field(Activity a,String hint,String description,String value){
        EditText input=new EditText(a);input.setSingleLine(true);
        input.setTextSize(14);input.setTextColor(Color.WHITE);input.setHintTextColor(0xffdce2ff);
        input.setHint(hint);input.setContentDescription(description);
        input.setBackgroundTintList(null);
        var field=Ui.roundRect(0x24ffffff,Ui.dp(a,5));
        field.setStroke(Ui.dp(a,1),new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_focused},{android.R.attr.state_hovered},{}},
                new int[]{0xb3ffffff,0x80ffffff,0x38ffffff}));
        input.setBackground(field);
        Ui.themeText(input,GalleryPalette.toolbar(a));
        input.setPaddingRelative(Ui.dp(a,10),0,Ui.dp(a,10),0);
        input.setMinimumWidth(0);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                |android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
                |android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setText(value);
        return input;
    }

    public boolean expanded(){return expanded;}
    public void toggle(){
        if(selecting)return;
        expanded=!expanded;
        if(!expanded){hideKeyboard();input.setText("");input.clearFocus();}
        render();
        if(expanded)focusSearch(input);
    }
    public void selecting(boolean value){if(value&&!selecting){hideKeyboard();input.clearFocus();}selecting=value;render();}
    static void focusSearch(EditText field){
        if(!field.requestFocus())return;
        field.post(()->{
            if(field.isShown()&&field.hasFocus()&&field.hasWindowFocus()){
                field.getContext().getSystemService(InputMethodManager.class)
                        .showSoftInput(field,InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    static void hideSearchKeyboard(EditText field){
        field.getContext().getSystemService(InputMethodManager.class)
                .hideSoftInputFromWindow(field.getWindowToken(),0);
    }

    private void hideKeyboard(){hideSearchKeyboard(input);}
    private void render(){
        titleSlot.setVisibility(expanded&&!selecting?View.GONE:View.VISIBLE);
        input.setVisibility(expanded&&!selecting?View.VISIBLE:View.GONE);
        button.setVisibility(selecting?View.GONE:View.VISIBLE);
        ToolbarIcons.searchAction(button,expanded,input.getHint().toString());
    }
    public void close(){hideKeyboard();titleSlot.setVisibility(View.VISIBLE);((ViewGroup)input.getParent()).removeView(input);}

    static void saveAction(Activity a,boolean visible){
        ImageButton save=a.findViewById(R.id.btnSaveMetadata);
        if(save==null&&visible){save=ToolbarIcons.button(a,"metadataUpdate","保存全部元数据",()->MetadataSave.confirm(a));save.setId(R.id.btnSaveMetadata);save.setImageDrawable(new ToolbarIcons.Icon("metadataUpdate",Color.WHITE));View sort=a.findViewById(R.id.btnSort);LinearLayout bar=(LinearLayout)sort.getParent();bar.addView(save,bar.indexOfChild(sort));}
        if(save!=null)save.setVisibility(visible?View.VISIBLE:View.GONE);
    }
    /** Live search has its own temporary display controls. Ordinary galleries use MediaViewPanel. */
    static void stackMenu(Menu items,PagedGrid pager,Consumer<Runnable> dispatch){
        var expand=items.addSubMenu(4,94,5,"展开所有堆叠");
        expand.getItem().setContentDescription("展开所有堆叠，当前"+pager.stackLabel());
        expand.add(4,90,1,"原地展开所有堆叠").setEnabled(!pager.isInlineExpandAll())
                .setOnMenuItemClickListener(item->{dispatch.accept(pager::expandAllInlineStacks);return true;});
        expand.add(4,93,2,"按原位置平铺堆叠").setEnabled(pager.query.foldStacks)
                .setOnMenuItemClickListener(item->{dispatch.accept(pager::expandAllFlatStacks);return true;});
        items.add(4,91,6,"收起所有堆叠").setEnabled(pager.hasExpandedStacks())
                .setOnMenuItemClickListener(item->{dispatch.accept(pager::collapseAllStacks);return true;});
    }

    static void shuffleMenu(Menu items,LibraryQuery query,Runnable open){
        boolean all="filter".equals(query.mode) && "all".equals(query.filter) && query.filename.isEmpty()
                && query.text.isEmpty() && query.volume.isEmpty() && query.stackScope.isEmpty() && query.matchedStack==0;
        int label="favorites".equals(query.filter)?R.string.shuffle_favorites:
                all?R.string.shuffle_browse:R.string.shuffle_in_scope;
        items.add(2,R.id.navigationShuffle,10,label).setOnMenuItemClickListener(item->{
            open.run();
            return true;
        });
    }

    private static String source(Activity host,LibraryQuery query){
        String title;
        if("globalSearch".equals(query.mode))title="搜索结果";
        else if(!"filter".equals(query.mode)){
            TextView heading=host.findViewById(R.id.title);
            title=heading==null?"当前范围":heading.getText().toString();
        }else title=switch(query.filter){
            case "favorites"->"收藏夹";
            case "rated"->"已评分";
            case "untagged"->"无标签";
            case "large"->"大文件";
            default->"全部图片";
        };
        return query.filename.isEmpty()?title:title+" · 文件名含「"+query.filename+"」";
    }

    public static PopupMenu menu(Activity a,View anchor,LibraryQuery query,Runnable presentation,Runnable customOrder){
        return menu(a,anchor,query,presentation,customOrder,null);
    }
    public static PopupMenu menu(Activity a,View anchor,LibraryQuery query,Runnable presentation,Runnable customOrder,Consumer<PopupMenu> customize){
        return menu(a,anchor,query,presentation,customOrder,null,customize);
    }
    static PopupMenu menu(Activity a,View anchor,LibraryQuery query,Runnable presentation,Runnable customOrder,
                          PagedGrid pager,Consumer<PopupMenu> customize){
        PopupMenu popup=new PopupMenu(a,anchor);
        Menu items=popup.getMenu();
        items.setGroupDividerEnabled(true);
        items.add(1,0,1,"更改视图");
        items.add(1,2,3,"设置自定义排序");
        items.add(1,8,4,com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp()
                ?"隐藏已隐藏媒体":"显示已隐藏媒体");

        if(pager!=null && pager.canShuffle(query))
            shuffleMenu(items,query,()->{
                if(a.isFinishing()||a.isDestroyed()||!pager.canShuffle(query))return;
                ShuffleGridActivity.open(a,query,source(a,query));
            });
        if(query.id>0&&"tag".equals(query.mode))
            items.add(2,7,21,"查找待补标图片");
        if("offline".equals(query.filter)){
            items.add(2,96,20,"重新检查全部离线媒体").setOnMenuItemClickListener(item->{
                OfflineMedia.start(a,false,null,false);return true;
            });
            items.add(2,97,21,"完整检查媒体").setOnMenuItemClickListener(item->{
                OfflineMedia.start(a,true,null,false);return true;
            });
        }
        if("offline".equals(query.filter)||"trash".equals(query.filter)){
            boolean trash="trash".equals(query.filter);
            String title=trash?"回收站说明":"离线媒体说明";
            items.add(2,98,23,title).setOnMenuItemClickListener(item->{
                ContextHelp.explain(a,title,trash
                        ?"默认按删除时间从新到旧排列。还原时会核对原目录及重名冲突。文件身份不符或清理记录损坏时，会保留问题项。\n\n永久删除无法撤销。图库备份不包含回收站媒体，卸载或清除应用数据会丢失回收项。"
                        :"接回存储或恢复授权后，下拉复查已记录的离线图片。要查找新离线项，请用「完整检查媒体」。\n\n有历史摘要时会核对内容。暂时无法读取时保留原记录，稍后可重试。缺少摘要时需核对大小和修改时间。",
                        trash?AppGuideActivity.Topic.VAULT:AppGuideActivity.Topic.LIBRARY);
                return true;
            });
        }
        if("pending".equals(query.filter)){
            items.add(2,5,22,"元数据任务");
        }
        if(query.id>0&&("album".equals(query.mode)||"smart".equals(query.mode)))
            items.add(3,6,32,"保存为智能相册");
        popup.setOnMenuItemClickListener(item->{
            if(item.hasSubMenu())return false;
            int n=item.getItemId();
            if(n==0)DisplayOptions.views(a,pager==null?anchor:pager.grid,presentation);
            else if(n==2)customOrder.run();
            else if(n==8)com.animeshelf.app.hidden.HiddenUi.toggle(a);
            else if(n==5)a.startActivity(new android.content.Intent(a,MetadataStatusActivity.class));
            else if(n==6)a.startActivity(new android.content.Intent(a,SmartAlbumActivity.class).putExtra("sourceQuery",query.json()));
            else if(n==7)a.startActivity(new android.content.Intent(a,com.animeshelf.app.AutoTagActivity.class).putExtra("tag",query.id));
            return true;
        });if(customize!=null)customize.accept(popup);popup.show();return popup;
    }
}
