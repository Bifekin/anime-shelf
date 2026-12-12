package com.animeshelf.app;
import android.app.*;
import android.os.Bundle;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

public class SmartAlbumActivity extends BaseGalleryActivity {
    String invalidOriginal,baseline;boolean loading=true,saving,started;int previewGeneration;ConditionForm activeForm;GroupEditor activeParent;ConditionEditor activeRow;RulePage activeDialog;
    AppDatabase db;long albumId;Long parentId;CheckBox parentOnly;EditText name;Button repair;GroupEditor editor;LinearLayout body;TextView preview;
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);db=AppDatabase.get(this);albumId=getIntent().getLongExtra("id",getIntent().getLongExtra("albumId",0));
        Models.Album album=albumId>0?AlbumRules.definition(db,albumId):null;
        if(albumId>0&&(album==null||!album.smart)){Ui.toast(this,"智能相册已不存在");finish();return;}
        parentId=album==null?(getIntent().getLongExtra("parentId",0)>0?getIntent().getLongExtra("parentId",0):null):album.parentId;
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(getColor(R.color.ink));root.setFitsSystemWindows(true);
        LinearLayout toolbar=Ui.toolbar(this,"智能相册",null,null);
        toolbar.addView(ToolbarIcons.button(this,"check","保存智能相册",this::save));
        ImageButton pageMore=ToolbarIcons.button(this,"more","智能相册更多操作",()->{});
        pageMore.setOnClickListener(v->pageMenu(v));
        toolbar.addView(pageMore);
        toolbar.getChildAt(0).setOnClickListener(v->onBackPressed());
        root.addView(toolbar);
        Ui.blueChrome(this,root);
        ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(Ui.dp(this,12),Ui.dp(this,12),Ui.dp(this,12),Ui.dp(this,24));scroll.addView(body);
        TextView nameLabel=Ui.muted(this,"智能相册名称：");nameLabel.setTextSize(12);body.addView(nameLabel);
        name=new EditText(this);name.setTextSize(16);name.setMinimumHeight(Ui.dp(this,48));name.setSingleLine(true);name.setHint("相册名称");name.setTextColor(getColor(R.color.text));
        if(album!=null){name.setText(album.name);name.setFocusable(false);name.setCursorVisible(false);}body.addView(name);
        SmartRule r=album==null?new SmartRule():SmartRule.fromJson(album.ruleJson);
        if(album==null&&getIntent().hasExtra("sourceQuery")){try{r=SmartSource.convert(LibraryQuery.parse(getIntent().getStringExtra("sourceQuery")));}catch(Exception e){Ui.toast(this,e.getMessage());finish();return;}}

        if(r.error!=null){Ui.toast(this,r.describe());invalidOriginal=album==null?null:album.ruleJson;r=new SmartRule();}
        if(saved!=null&&saved.containsKey("draft")){r=SmartRule.fromJson(saved.getString("draft"));r.error=null;invalidOriginal=saved.getString("invalidOriginal");name.setText(saved.getString("name",""));}
        parentOnly=new CheckBox(this);parentOnly.setText("仅使用上级相册的图片");parentOnly.setTextSize(14);parentOnly.setMinimumHeight(Ui.dp(this,48));parentOnly.setTextColor(getColor(R.color.text));parentOnly.setChecked(r.parentOnly);parentOnly.setVisibility(parentId!=null||r.parentOnly?View.VISIBLE:View.GONE);parentOnly.setOnCheckedChangeListener((button,checked)->changed());body.addView(parentOnly);

        SmartRule.Group g=new SmartRule.Group();g.match=r.match;g.not=r.not;g.conditions.addAll(r.conditions);g.groups.addAll(r.groups);
        editor=new GroupEditor(g,0,null);body.addView(editor.root);
        repair=Ui.button(this,"重新设置条件");repair.setVisibility(invalidOriginal==null?View.GONE:View.VISIBLE);repair.setOnClickListener(v->TagUi.confirm(this,"重新设置条件","放弃原有无效规则，重新选择条件；只有保存后才更新相册。",()->{int position=body.indexOfChild(editor.root);body.removeView(editor.root);editor=new GroupEditor(new SmartRule.Group(),0,null);editor.mode.setSelection(0);body.addView(editor.root,position);invalidOriginal=null;repair.setVisibility(View.GONE);changed();}));body.addView(repair);
        preview=Ui.muted(this,"");preview.setTextSize(14);preview.setPadding(Ui.dp(this,4),Ui.dp(this,12),Ui.dp(this,4),0);preview.setVisibility(View.GONE);body.addView(preview);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
        baseline=saved==null?snapshot():saved.getString("baseline",snapshot());loading=false;
        name.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int start,int before,int count){changed();}public void afterTextChanged(android.text.Editable e){}});
        if(saved!=null&&saved.containsKey("form"))try{org.json.JSONObject state=new org.json.JSONObject(saved.getString("form"));GroupEditor parent=editor;org.json.JSONArray path=state.getJSONArray("path");for(int i=0;i<path.length();i++)parent=parent.gs.get(path.getInt(i));int index=state.getInt("index");ConditionEditor row=index<0?null:parent.cs.get(index);openCondition(parent,row,new SmartRule.Condition(state.getString("field"),state.getString("op"),state.getString("value")));}catch(Exception e){Ui.toast(this,"条件表单恢复失败，已保留相册草稿");}

    }
    SmartRule draft(){
        SmartRule.Group g=editor.value();SmartRule r=new SmartRule();r.match=g.match;r.not=g.not;r.parentOnly=parentOnly.isChecked();r.conditions.addAll(g.conditions);r.groups.addAll(g.groups);return r;
    }
    SmartRule collect(){
        SmartRule r=draft();r.validate();return r;
    }
    String snapshot(){return name.getText().toString()+"\n"+draft().toJson()+"\n"+String.valueOf(invalidOriginal);}
    PopupMenu pageMenu(View anchor){PopupMenu menu=new PopupMenu(this,anchor);menu.getMenu().add(0,1,0,"预览结果");menu.getMenu().add(0,2,1,"规则文本");menu.setOnMenuItemClickListener(item->{if(item.getItemId()==1)preview();else if(item.getItemId()==2)raw();else return false;return true;});menu.show();return menu;}
    void previewMessage(String text){preview.setText(text);preview.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);}
    void changed(){if(loading)return;previewGeneration++;if(preview!=null)previewMessage("");}
    void save(){
        if(saving)return;if(invalidOriginal!=null){Ui.toast(this,"请先修复原有规则文本");raw();return;}
        try{SmartRule r=collect();String title=name.getText().toString().trim();if(title.isEmpty())throw new IllegalArgumentException("请填写相册名称");saving=true;
            worker.execute(()->{try{android.database.sqlite.SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();try{AlbumRules.draft(db,r,parentId,albumId);if(albumId>0){Models.Album original=AlbumRules.definition(db,albumId);if(original==null||!original.smart||!Objects.equals(parentId,original.parentId))throw new IllegalArgumentException("原相册或上级已变化，请返回重试");db.updateSmartAlbum(albumId,original.name,r.toJson());}else if(db.createAlbum(title,parentId,true,r.toJson())<=0)throw new IllegalStateException("无法创建相册");sql.setTransactionSuccessful();}finally{sql.endTransaction();}runOnUiThread(()->{if(!isDestroyed()){Ui.toast(this,albumId>0?"规则已保存":"已创建智能相册");sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));finish();}});}catch(Exception e){runOnUiThread(()->{saving=false;if(!isDestroyed())Ui.toast(this,SidecarManager.message(e));});}});

        }catch(Exception e){saving=false;Ui.toast(this,SidecarManager.message(e));}
    }
    void preview(){
        try{SmartRule r=collect();String version=draft().toJson();int token=++previewGeneration;previewMessage("正在查询…");worker.execute(()->{try{SmartRule effective=AlbumRules.draft(db,r,parentId,albumId);int n=db.countSmartPublic(effective);runOnUiThread(()->{if(isFinishing()||isDestroyed()||!started||token!=previewGeneration||!version.equals(draft().toJson()))return;previewMessage("命中 "+n+" 张");startActivity(new Intent(this,GalleryActivity.class).putExtra("mode","smart").putExtra("rule",effective.toJson()).putExtra("title","规则预览 · "+n+" 张"));});}catch(Exception error){runOnUiThread(()->{if(token==previewGeneration&&!isDestroyed())previewMessage(SidecarManager.message(error));});}});
        }catch(Exception e){previewMessage(SidecarManager.message(e));}
    }
    @Override public void onBackPressed(){if(saving)return;if(baseline!=null&&!baseline.equals(snapshot()))TagUi.confirm(this,"放弃智能相册草稿？","本次名称和条件尚未保存。",this::finish);else super.onBackPressed();}
    @Override protected void onStart(){super.onStart();started=true;}
    @Override protected void onStop(){started=false;previewGeneration++;super.onStop();}
    @Override protected void onSaveInstanceState(Bundle out){if(editor!=null){out.putString("draft",draft().toJson());out.putString("name",name.getText().toString());out.putString("baseline",baseline);out.putString("invalidOriginal",invalidOriginal);if(activeForm!=null)try{org.json.JSONArray path=new org.json.JSONArray();java.util.LinkedList<Integer> indices=new java.util.LinkedList<>();GroupEditor group=activeParent;while(group.parent!=null){indices.addFirst(group.parent.gs.indexOf(group));group=group.parent;}for(int index:indices)path.put(index);SmartRule.Condition c=activeForm.value();out.putString("form",new org.json.JSONObject().put("path",path).put("index",activeRow==null?-1:activeParent.cs.indexOf(activeRow)).put("field",c.field).put("op",c.op).put("value",c.value).toString());}catch(Exception ignored){}}super.onSaveInstanceState(out);}
    void openCondition(GroupEditor parent,ConditionEditor row,SmartRule.Condition seed){
        changed();ConditionForm form=new ConditionForm(seed);activeForm=form;activeParent=parent;activeRow=row;android.widget.ScrollView scroll=new android.widget.ScrollView(this);scroll.addView(form.root);RulePage dialog=new RulePage(this,"智能相册",scroll);activeDialog=dialog;dialog.show();dialog.getButton(-1).setOnClickListener(v->{try{SmartRule.Condition c=form.conditionForSave();SmartRule check=new SmartRule();check.conditions.add(c);check.validate();if(row==null)parent.add(c);else{row.condition=c;row.render();}changed();clearForm(form);dialog.dismiss();}catch(Exception e){form.value.setError(SidecarManager.message(e));Ui.toast(this,SidecarManager.message(e));}});dialog.getButton(-2).setOnClickListener(v->{clearForm(form);dialog.dismiss();});dialog.setOnCancelListener(d->clearForm(form));dialog.setOnDismissListener(d->clearForm(form));
    }
    void clearForm(ConditionForm form){form.pickerGeneration++;for(Dialog dialog:new ArrayList<>(form.dialogs))if(dialog.isShowing())dialog.dismiss();form.dialogs.clear();if(activeForm==form){activeForm=null;activeParent=null;activeRow=null;activeDialog=null;}}
    void raw(){
        changed();
        EditText text=new EditText(this);text.setTextColor(getColor(R.color.text));text.setMinLines(8);
        try{text.setText(invalidOriginal==null?draft().toJson():invalidOriginal);}catch(Exception e){text.setText("");}
        AlertDialog d=new AlertDialog.Builder(this).setTitle("规则文本").setView(text).setPositiveButton("应用",null).setNegativeButton("取消",null).create();
        d.setOnShowListener(v->d.getButton(-1).setOnClickListener(x->{
            SmartRule r=SmartRule.fromJson(text.getText().toString());try{r.validate();}catch(Exception e){text.setError(e.getMessage());return;}
            SmartRule.Group g=new SmartRule.Group();g.match=r.match;g.not=r.not;g.conditions.addAll(r.conditions);g.groups.addAll(r.groups);
            int position=body.indexOfChild(editor.root);body.removeView(editor.root);editor=new GroupEditor(g,0,null);body.addView(editor.root,position);parentOnly.setChecked(r.parentOnly);parentOnly.setVisibility(parentId!=null||r.parentOnly?View.VISIBLE:View.GONE);invalidOriginal=null;repair.setVisibility(View.GONE);changed();d.dismiss();
        }));d.show();
    }
    Spinner spinner(String[] labels){
        Spinner s=new Spinner(this);ArrayAdapter<String>a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,labels);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);s.setAdapter(a);return s;
    }
    private String editorField(SmartRule.Condition condition){
        if("folder".equals(condition.field)&&!condition.value.isEmpty())try{
            if(SmartValues.folderScope(condition).descendants)return "nestedFolder";
        }catch(IllegalArgumentException ignored){}
        return condition.field;
    }
    class GroupEditor {
        final LinearLayout root=new LinearLayout(SmartAlbumActivity.this),children=new LinearLayout(SmartAlbumActivity.this);
        final Spinner mode=spinner(new String[]{"全部满足","任意满足"});
        final Button add=Ui.button(SmartAlbumActivity.this,"添加新的条件");
        final ImageButton more=ToolbarIcons.button(SmartAlbumActivity.this,"moreHorizontal","条件组操作",()->{});
        final List<ConditionEditor> cs=new ArrayList<>();final List<GroupEditor> gs=new ArrayList<>();final int depth;final GroupEditor parent;boolean excluded;
        GroupEditor(SmartRule.Group g,int d,GroupEditor parent){
            this.parent=parent;depth=d;excluded=g.not;root.setOrientation(LinearLayout.VERTICAL);root.setPadding(d==0?0:Ui.dp(SmartAlbumActivity.this,8),Ui.dp(SmartAlbumActivity.this,8),d==0?0:Ui.dp(SmartAlbumActivity.this,4),Ui.dp(SmartAlbumActivity.this,8));if(d>0){android.graphics.drawable.GradientDrawable background=new android.graphics.drawable.GradientDrawable();background.setColor(getColor(R.color.surface));background.setCornerRadius(Ui.dp(SmartAlbumActivity.this,3));background.setStroke(Ui.dp(SmartAlbumActivity.this,1),getColor(R.color.line));root.setBackground(background);}
            mode.setSelection("any".equals(g.match)?1:0);logicLabels();LinearLayout top=new LinearLayout(SmartAlbumActivity.this);top.setGravity(Gravity.CENTER_VERTICAL);top.addView(mode,new LinearLayout.LayoutParams(0,Ui.dp(SmartAlbumActivity.this,48),1));top.addView(more);root.addView(top);more.setOnClickListener(v->menu());
            mode.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int n,long id){changed();}public void onNothingSelected(AdapterView<?> p){}});
            LinearLayout actions=new LinearLayout(SmartAlbumActivity.this);actions.setTag("smartGroupActions");android.graphics.drawable.GradientDrawable fill=new android.graphics.drawable.GradientDrawable();fill.setColor(getColor(R.color.surface2));fill.setCornerRadius(Ui.dp(SmartAlbumActivity.this,2));add.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff),fill,null));add.setTextSize(14);add.setOnClickListener(v->openCondition(this,null,new SmartRule.Condition("folder","in","")));LinearLayout.LayoutParams addSize=new LinearLayout.LayoutParams(-1,Ui.dp(SmartAlbumActivity.this,48));addSize.topMargin=Ui.dp(SmartAlbumActivity.this,4);addSize.bottomMargin=Ui.dp(SmartAlbumActivity.this,8);actions.addView(add,addSize);root.addView(actions);children.setOrientation(LinearLayout.VERTICAL);root.addView(children);
            for(SmartRule.Condition c:g.conditions)add(c);for(SmartRule.Group sub:g.groups)addGroup(sub);
        }
        void logicLabels(){int selected=Math.max(0,mode.getSelectedItemPosition());String prefix=excluded?"排除 · ":"";ArrayAdapter<String> adapter=new ArrayAdapter<>(SmartAlbumActivity.this,android.R.layout.simple_spinner_item,new String[]{prefix+"全部满足",prefix+"任意满足"});adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);mode.setAdapter(adapter);mode.setSelection(selected);more.setContentDescription(excluded?"排除条件组操作":"条件组操作");}
        PopupMenu menu(){PopupMenu menu=new PopupMenu(SmartAlbumActivity.this,more);SubMenu groups=menu.getMenu().addSubMenu(0,1,0,"添加条件组");groups.add(1,11,0,"全部满足（且）");groups.add(1,12,1,"任意满足（或）");groups.add(1,13,2,"排除条件组");groups.getItem().setEnabled(depth<8);menu.getMenu().add(0,2,1,"排除符合本组的图片").setCheckable(true).setChecked(excluded);if(parent!=null)menu.getMenu().add(0,3,2,"删除条件组");menu.setOnMenuItemClickListener(item->{int id=item.getItemId();if(id>=11&&id<=13){if(depth>=8)return true;SmartRule.Group group=new SmartRule.Group();group.match=id==12?"any":"all";group.not=id==13;addGroup(group);changed();}else if(id==2){excluded=!excluded;logicLabels();changed();}else if(id==3&&parent!=null){Runnable remove=()->{parent.gs.remove(this);parent.children.removeView(root);changed();};if(cs.isEmpty()&&gs.isEmpty())remove.run();else TagUi.confirm(SmartAlbumActivity.this,"删除条件组？","本组及其中条件将从当前草稿移除，保存后才更新相册。",remove);}else return false;return true;});menu.show();return menu;}
        void add(SmartRule.Condition c){ConditionEditor row=new ConditionEditor(c,this);cs.add(row);children.addView(row.root);}
        void addGroup(SmartRule.Group g){GroupEditor sub=new GroupEditor(g,depth+1,this);gs.add(sub);LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,-2);size.topMargin=Ui.dp(SmartAlbumActivity.this,8);children.addView(sub.root,size);}
        SmartRule.Group value(){SmartRule.Group g=new SmartRule.Group();g.match=mode.getSelectedItemPosition()==0?"all":"any";g.not=excluded;for(ConditionEditor c:cs)g.conditions.add(c.value());for(GroupEditor sub:gs)g.groups.add(sub.value());return g;}
    }
    class ConditionEditor {
        final LinearLayout root=new LinearLayout(SmartAlbumActivity.this);final TextView summary=Ui.title(SmartAlbumActivity.this,"",14);final GroupEditor parent;final ImageButton more;SmartRule.Condition condition;
        ConditionEditor(SmartRule.Condition c,GroupEditor parent){this.parent=parent;condition=new SmartRule.Condition(c.field,c.op,c.value);root.setGravity(Gravity.CENTER_VERTICAL);root.setPadding(Ui.dp(SmartAlbumActivity.this,4),Ui.dp(SmartAlbumActivity.this,12),0,Ui.dp(SmartAlbumActivity.this,12));root.setMinimumHeight(Ui.dp(SmartAlbumActivity.this,72));root.setBackground(new RuleDivider());summary.setTypeface(android.graphics.Typeface.DEFAULT);root.addView(summary,new LinearLayout.LayoutParams(0,-2,1));Runnable edit=()->{if(editable()&&parent.cs.contains(this))openCondition(parent,this,condition);};summary.setOnClickListener(v->edit.run());root.setOnClickListener(v->edit.run());more=ToolbarIcons.button(SmartAlbumActivity.this,"moreHorizontal","条件操作",()->menu());root.addView(more);root.setOnLongClickListener(v->{menu();return true;});render();}
        boolean editable(){return !"unavailable".equals(condition.field);}
        PopupMenu menu(){PopupMenu menu=new PopupMenu(SmartAlbumActivity.this,more);if(editable()){menu.getMenu().add(0,1,0,"编辑条件");menu.getMenu().add(0,3,1,"复制条件");}menu.getMenu().add(0,2,2,"删除条件");menu.setOnMenuItemClickListener(item->{if(!parent.cs.contains(this))return true;if(item.getItemId()==1&&editable())openCondition(parent,this,condition);else if(item.getItemId()==3&&editable()){int csIndex=parent.cs.indexOf(this),viewIndex=parent.children.indexOfChild(root);ConditionEditor copy=new ConditionEditor(value(),parent);if(csIndex>=0)parent.cs.add(csIndex+1,copy);else parent.cs.add(copy);if(viewIndex>=0)parent.children.addView(copy.root,viewIndex+1);else parent.children.addView(copy.root);changed();}else if(item.getItemId()==2){parent.cs.remove(this);parent.children.removeView(root);changed();}else return false;return true;});menu.show();return menu;}
        void render(){
            String field=editorField(condition),operator=condition.op,label=SmartValues.display(condition),title=SmartRule.fieldLabel(field),op=SmartRule.opLabel(operator);
            if("origin".equals(field)){
                title=getString(R.string.origin_label);
                op=getString(R.string.origin_belongs);
                label=OriginUi.names(SmartAlbumActivity.this,db,condition.value);
            }
            if((SmartValues.isFolder(field)||Arrays.asList("extension","tagId","albumId","albumRef").contains(field))&&Arrays.asList("in","notIn","eq","neq").contains(operator))op=Arrays.asList("notIn","neq").contains(operator)?"不包括":"包括";
            if("rating".equals(field)){title="评级";if(Arrays.asList("in","notIn").contains(operator))op="in".equals(operator)?"是":"不是";}
            if("tagCount".equals(field))title="标签数";if("megapixels".equals(field))title="像素（MP）";
            if("orientation".equals(field))op=Arrays.asList("neq","notIn").contains(operator)?"不包括":"";
            if("video".equals(field)){title="媒体类型";if("eq".equals(operator))op="";}
            if("favorite".equals(field)){title="收藏夹";boolean yes="1".equals(condition.value)||"true".equalsIgnoreCase(condition.value);if("neq".equals(operator))yes=!yes;op="";label=yes?"属于收藏夹":"不属于收藏夹";}
            if("dateModified".equals(field)){title="最后修改日期";if("eq".equals(operator)&&condition.value.matches("\\d{4}-\\d{2}-\\d{2}"))op="当天";else if("lt".equals(operator))op="之前";else if("gt".equals(operator))op="之后";else if(operator.startsWith("last"))op="最近";}
            try{if(SmartTagRules.matches(condition))label=SmartTagRules.label(db,condition.value);else if("queryScope".equals(field)){op="";label=SmartSource.describe(SmartSource.parse(condition.value));}else if("unavailable".equals(field)){title="条件暂不可用";op="";label=condition.value;}else if("tagId".equals(field)){title="标签";Models.Tag tag=db.getTag(Long.parseLong(condition.value));label=tag==null?"已删除的标签":tag.name;}else if("albumId".equals(field)||"albumRef".equals(field)){Models.Album album=AlbumRules.definition(db,Long.parseLong(condition.value));label=album==null?"已删除的相册":album.name;}}catch(Exception ignored){}
            String heading=title+(op.isEmpty()?"":" · "+op),text=heading+(label.isEmpty()?"":"\n"+label);android.text.SpannableString styled=new android.text.SpannableString(text);styled.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),0,heading.length(),0);if(text.length()>heading.length())styled.setSpan(new android.text.style.ForegroundColorSpan(getColor(R.color.muted)),heading.length(),text.length(),0);summary.setMaxLines(5);summary.setEllipsize(android.text.TextUtils.TruncateAt.END);summary.setLineSpacing(Ui.dp(SmartAlbumActivity.this,4),1);summary.setText(styled);summary.setContentDescription(text);more.setContentDescription("条件操作："+heading);
        }
        SmartRule.Condition value(){return new SmartRule.Condition(condition.field,condition.op,condition.value);}
    }
    class ConditionForm {
        final LinearLayout root=new LinearLayout(SmartAlbumActivity.this);
        final String[] keys;final Spinner field;final Spinner op=spinner(new String[]{"等于"});
        final EditText value=new EditText(SmartAlbumActivity.this);
        final TextView folderPreview=Ui.title(SmartAlbumActivity.this,"",14);
        final TextView inputHint=Ui.muted(SmartAlbumActivity.this,"");
        final LinearLayout scopeHost=TagUi.column(SmartAlbumActivity.this);
        SmartSource.Fields scopeFields;
        final LinearLayout inlineChoices=new LinearLayout(SmartAlbumActivity.this);
        final LinearLayout relativeDate=new LinearLayout(SmartAlbumActivity.this);
        final EditText dateQuantity=new EditText(SmartAlbumActivity.this);
        final Spinner dateUnit=spinner(new String[]{"年","月","日"});
        final Button choose=RuleControls.style(SmartAlbumActivity.this,Ui.button(SmartAlbumActivity.this,"选择值"));
        final Button readGps=RuleControls.style(SmartAlbumActivity.this,Ui.button(SmartAlbumActivity.this,"读取 GPS 有无状态"));
        String[] ops;int lastField,pickerGeneration;String lastOp,inputFamily;final List<Dialog> dialogs=new ArrayList<>();
        ConditionForm(SmartRule.Condition c){
            dateUnit.setSelection(2);
            String initialField=editorField(c);List<String> visible=new ArrayList<>(Arrays.asList("folder","nestedFolder","albumRef","queryScope","tag","tagCount","rating","orientation","video","extension","name","fullPath","megapixels","favorite","dateModified","origin"));if(!visible.contains(initialField))visible.add(initialField);keys=visible.toArray(new String[0]);String[] labels=new String[keys.length];String[] common={"文件夹","嵌套文件夹","来源相册","图库范围","标签","标签数","评级","方向","媒体类型","扩展名","文件名","完整路径","像素（MP）","收藏夹","最后修改日期",getString(R.string.origin_label)};for(int n=0;n<keys.length;n++)labels[n]=n<common.length?common[n]:SmartRule.fieldLabel(keys[n])+"（已有条件）";field=spinner(labels);

            root.setPadding(Ui.dp(SmartAlbumActivity.this,12),0,Ui.dp(SmartAlbumActivity.this,12),0);root.setOrientation(LinearLayout.VERTICAL);
            for(int i=0;i<keys.length;i++)if(keys[i].equals(initialField))field.setSelection(i);
            root.addView(field,new LinearLayout.LayoutParams(-1,Ui.dp(SmartAlbumActivity.this,48)));
            LinearLayout bottom=new LinearLayout(SmartAlbumActivity.this);bottom.setOrientation(LinearLayout.VERTICAL);bottom.addView(op,new LinearLayout.LayoutParams(-1,Ui.dp(SmartAlbumActivity.this,48)));
            value.setTextColor(getColor(R.color.text));value.setText(c.value);value.setTextSize(14);
            value.setMinimumHeight(Ui.dp(SmartAlbumActivity.this,52));
            bottom.addView(value,new LinearLayout.LayoutParams(-1,-2));root.addView(bottom);
            root.addView(scopeHost);
            lastField=field.getSelectedItemPosition();update(c.op);
            field.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> p,View v,int position,long id){
                    if(position==lastField)return;
                    inputFamily=null;
                    value.setText("");
                    lastField=position;
                    update(null);
                }
                public void onNothingSelected(AdapterView<?> p){}
            });
            inlineChoices.setOrientation(LinearLayout.VERTICAL);root.addView(inlineChoices);dateQuantity.setSingleLine(true);dateQuantity.setTextSize(14);dateQuantity.setTextColor(getColor(R.color.text));dateQuantity.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);dateQuantity.setHint("数量（1–9999）");relativeDate.addView(dateQuantity,new LinearLayout.LayoutParams(0,Ui.dp(SmartAlbumActivity.this,48),1));relativeDate.addView(dateUnit,new LinearLayout.LayoutParams(0,Ui.dp(SmartAlbumActivity.this,48),2));root.addView(relativeDate);
            dateQuantity.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int count,int after){}public void onTextChanged(CharSequence s,int st,int before,int count){if(!s.toString().equals(value.getText().toString()))value.setText(s);}public void afterTextChanged(android.text.Editable e){}});dateUnit.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int n,long id){refreshValue();}public void onNothingSelected(AdapterView<?> p){}});
            root.addView(readGps);readGps.setOnClickListener(v->GpsMetadataUi.read(SmartAlbumActivity.this));
            root.addView(folderPreview,new LinearLayout.LayoutParams(-1,-2));
            LinearLayout.LayoutParams buttonSize=new LinearLayout.LayoutParams(-2,-2);
            buttonSize.topMargin=Ui.dp(SmartAlbumActivity.this,8);
            root.addView(choose,buttonSize);
            inputHint.setTextSize(13);
            inputHint.setPadding(0,Ui.dp(SmartAlbumActivity.this,6),0,Ui.dp(SmartAlbumActivity.this,12));
            root.addView(inputHint);
            choose.setOnClickListener(v->{int generation=++pickerGeneration;String key=keys[field.getSelectedItemPosition()],operator=ops[Math.max(0,op.getSelectedItemPosition())];
                java.util.function.BooleanSupplier active=()->activeForm==this&&!isDestroyed()&&!isFinishing()&&generation==pickerGeneration&&key.equals(keys[field.getSelectedItemPosition()])&&operator.equals(ops[Math.max(0,op.getSelectedItemPosition())]);java.util.function.Consumer<String> apply=selected->{if(active.getAsBoolean())value.setText(selected);};
                if("origin".equals(key)){OriginUi.pick(SmartAlbumActivity.this,db,value.getText().toString(),active,apply,this::watchDialog);return;}
                if(SmartValues.isFolder(key)){FolderRulePicker.show(SmartAlbumActivity.this,value.getText().toString(),"nestedFolder".equals(key),active,apply,this::watchDialog);return;}
                if("hasGps".equals(key)){new AlertDialog.Builder(SmartAlbumActivity.this).setTitle("GPS 信息").setItems(new String[]{"带有 GPS 信息","不带 GPS 信息","尚未确认"},(d,n)->{if(!active.getAsBoolean())return;if(n==2){value.setText("");selectOp("isEmpty");}else{value.setText(n==0?"1":"0");if(Arrays.asList("isEmpty","isNotEmpty").contains(operator))selectOp("eq");}}).show();return;}
                if(key.startsWith("date")){SmartValues.chooseDate(SmartAlbumActivity.this,operator,value.getText().toString(),active,apply,this::watchDialog);return;}
                if("rating".equals(key)&&"between".equals(operator)){SmartValues.chooseNumber(SmartAlbumActivity.this,key,operator,value.getText().toString(),apply);return;}
                if(Arrays.asList("size","duration","megapixels","width","height","tagCount","aspectRatio","iso","aperture","exposure","focalLength").contains(key)&&!Arrays.asList("in","notIn").contains(operator)){SmartValues.chooseNumber(SmartAlbumActivity.this,key,operator,value.getText().toString(),apply);return;}
                if("extension".equals(key)){SmartValues.chooseFormats(SmartAlbumActivity.this,value.getText().toString(),active,selected->{if(active.getAsBoolean()){if(!"notIn".equals(operator))selectOp("in");value.setText(selected);}},this::watchDialog);return;}
                if("rating".equals(key)){SmartChoices.ratings(SmartAlbumActivity.this,value.getText().toString(),active,selected->{if(active.getAsBoolean()){if(!"notIn".equals(operator))selectOp("in");value.setText(selected);}},this::watchDialog);return;}
                if("tag".equals(key)){if(SmartTagRules.operator(operator))SmartTagRules.choose(SmartAlbumActivity.this,db,value.getText().toString(),active,apply,this::watchDialog);else TagPicker.choose(SmartAlbumActivity.this,apply);return;}
                if("tagId".equals(key)){TagPicker.choose(SmartAlbumActivity.this,tag->{if(!active.getAsBoolean())return;try(android.database.Cursor cursor=db.getReadableDatabase().rawQuery("SELECT id FROM tags WHERE name=?",new String[]{tag})){if(cursor.moveToFirst())value.setText(""+cursor.getLong(0));}});return;}
                if("albumId".equals(key)||"albumRef".equals(key)){SmartAlbumReferences.choose(SmartAlbumActivity.this,db,"albumId".equals(key),albumId,value.getText().toString(),active,apply,this::watchDialog);return;}
                String[] names,values;if(java.util.Arrays.asList("favorite","video","offline").contains(key)){names="video".equals(key)?new String[]{"视频","图片"}:new String[]{"是","否"};values=new String[]{"1","0"};}else if("orientation".equals(key)){names=new String[]{"竖图","横图","方图"};values=new String[]{"portrait","landscape","square"};}else{value.requestFocus();return;}new AlertDialog.Builder(SmartAlbumActivity.this).setTitle("选择条件值").setItems(names,(x,n)->apply.accept(values[n])).show();
            });
            value.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int after){}public void onTextChanged(CharSequence s,int st,int before,int count){refreshValue();}public void afterTextChanged(android.text.Editable e){}});
            op.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int n,long id){refreshValue();}public void onNothingSelected(AdapterView<?> p){}});refreshValue();
            value.setOnLongClickListener(v->{
                if(!"tag".equals(keys[field.getSelectedItemPosition()]))return false;
                choose.performClick();return true;
            });
        }
        void watchDialog(Dialog dialog){dialogs.add(dialog);dialog.setOnDismissListener(d->dialogs.remove(dialog));}
        void update(String preferred){
            pickerGeneration++;
            String f=keys[field.getSelectedItemPosition()];
            ops=SmartRule.opsFor(f);
            scopeHost.removeAllViews();
            scopeFields="queryScope".equals(f)?new SmartSource.Fields(SmartAlbumActivity.this,db,value.getText().toString()):null;
            scopeHost.setVisibility(scopeFields==null?View.GONE:View.VISIBLE);
            if(scopeFields!=null)scopeHost.addView(scopeFields.root);
            if("tag".equals(f)){
                List<String> choices=new ArrayList<>(Arrays.asList("allTags","anyTags","noTags","contains","notContains","startsWith","notStartsWith","endsWith","notEndsWith"));
                if(preferred!=null&&!choices.contains(preferred))choices.add(preferred);
                ops=choices.toArray(new String[0]);
            }
            if(Arrays.asList("tagCount","name","megapixels").contains(f)){
                String current=preferred;
                ops=Arrays.stream(ops).filter(candidate->candidate.equals(current)
                        ||!Arrays.asList("isEmpty","isNotEmpty").contains(candidate)).toArray(String[]::new);
            }
            if("dateModified".equals(f)){List<String> choices=new ArrayList<>(Arrays.asList("eq","lt","gt","recent","between"));if(preferred!=null&&preferred.startsWith("last")){dateUnit.setSelection("lastYears".equals(preferred)?0:"lastMonths".equals(preferred)?1:2);preferred="recent";}if(preferred!=null&&!choices.contains(preferred))choices.add(preferred);ops=choices.toArray(new String[0]);}
            if("extension".equals(f)){List<String> choices=new ArrayList<>(Arrays.asList("in","notIn"));if(preferred!=null&&!choices.contains(preferred))choices.add(preferred);ops=choices.toArray(new String[0]);}
            if(preferred==null&&Arrays.asList("rating","orientation","extension").contains(f))preferred="in";
            if(preferred==null&&Arrays.asList("name","fullPath").contains(f))preferred="contains";
            if(preferred==null&&Arrays.asList("favorite","video").contains(f)&&value.getText().length()==0)value.setText("0");
            String[] labels=new String[ops.length];int selected=0;
            for(int i=0;i<ops.length;i++){
                labels[i]="origin".equals(f)?getString(R.string.origin_belongs):(SmartValues.isFolder(f)||"extension".equals(f))&&Arrays.asList("in","notIn").contains(ops[i])?("in".equals(ops[i])?"包括":"不包括"):"albumRef".equals(f)?("eq".equals(ops[i])?"包括":"不包括"):"dateModified".equals(f)?("eq".equals(ops[i])?"当天":"lt".equals(ops[i])?"之前":"gt".equals(ops[i])?"之后":"recent".equals(ops[i])?"最近":SmartRule.opLabel(ops[i])):SmartRule.opLabel(ops[i]);
                if("none".equals(ops[i])||Arrays.asList("tagCount","name","megapixels").contains(f)
                        &&Arrays.asList("isEmpty","isNotEmpty").contains(ops[i]))labels[i]+="（旧规则）";
                if(ops[i].equals(preferred))selected=i;
            }
            ArrayAdapter<String>a=new ArrayAdapter<>(SmartAlbumActivity.this,android.R.layout.simple_spinner_item,labels);a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);op.setAdapter(a);op.setSelection(selected);
            refreshValue();
        }
        void selectOp(String key){if("dateModified".equals(keys[field.getSelectedItemPosition()])&&key.startsWith("last")){dateUnit.setSelection("lastYears".equals(key)?0:"lastMonths".equals(key)?1:2);key="recent";}for(int i=0;i<ops.length;i++)if(ops[i].equals(key))op.setSelection(i);}
        void refreshValue(){
            if(ops==null||lastField!=field.getSelectedItemPosition())return;SmartRule.Condition c=value();String family="tag".equals(c.field)?(SmartTagRules.matches(c)?"tagSet":"tagText"):c.field.startsWith("date")?(c.op.startsWith("last")?"relativeDate":"between".equals(c.op)?"dateRange":Arrays.asList("in","notIn").contains(c.op)?"dateList":"calendarDate"):c.field;
            if(inputFamily!=null&&!inputFamily.equals(family)&&((inputFamily.startsWith("tag")&&family.startsWith("tag"))||(Arrays.asList("relativeDate","dateRange","dateList","calendarDate").contains(inputFamily)&&Arrays.asList("relativeDate","dateRange","dateList","calendarDate").contains(family)))){inputFamily=family;value.setText("relativeDate".equals(family)?"7":"");c=value();}inputFamily=family;if(!Objects.equals(lastOp,c.op)){lastOp=c.op;pickerGeneration++;}
            boolean relative=c.field.startsWith("date")&&c.op.startsWith("last"),dateList=c.field.startsWith("date")&&Arrays.asList("in","notIn").contains(c.op);relativeDate.setVisibility(relative?View.VISIBLE:View.GONE);if(relative&&!dateQuantity.getText().toString().equals(c.value))dateQuantity.setText(c.value);
            boolean inline=Arrays.asList("favorite","video","orientation").contains(c.field),rating="rating".equals(c.field)&&Arrays.asList("eq","in","notIn").contains(c.op);
            op.setVisibility("queryScope".equals(c.field)||(inline||rating)&&Arrays.asList("eq","in").contains(c.op)?View.GONE:View.VISIBLE);
            readGps.setVisibility("hasGps".equals(c.field)?View.VISIBLE:View.GONE);readGps.setText(GpsPresence.allowed(SmartAlbumActivity.this)?"更新 GPS 有无状态":"读取 GPS 有无状态");
            boolean empty=Arrays.asList("none","isEmpty","isNotEmpty").contains(c.op),typed="origin".equals(c.field)||SmartTagRules.matches(c)||Arrays.asList("folder","nestedFolder","queryScope","favorite","video","offline","hasGps","orientation","albumId","albumRef","tagId").contains(c.field)||(c.field.startsWith("date")&&!dateList)||rating||("extension".equals(c.field)&&Arrays.asList("in","notIn").contains(c.op));
            boolean directNumber=!rating&&Arrays.asList("tagCount","megapixels","rating").contains(c.field)&&!Arrays.asList("between","in","notIn").contains(c.op);
            boolean text=Arrays.asList("name","fullPath").contains(c.field)||("tag".equals(c.field)&&!SmartTagRules.matches(c)&&!Arrays.asList("has","notHas").contains(c.op));
            value.setVisibility(empty||typed?View.GONE:View.VISIBLE);
            choose.setVisibility(empty||inline||directNumber||text||relative||dateList||"queryScope".equals(c.field)
                    ||isListInput(c)?View.GONE:View.VISIBLE);
            updateInput(c,empty);
            renderInline(c);
            String label=SmartTagRules.matches(c)?SmartTagRules.label(db,c.value):SmartValues.display(c);if("albumId".equals(c.field)||"albumRef".equals(c.field))try{Models.Album album=AlbumRules.definition(db,Long.parseLong(c.value));label=album==null?"已删除的相册":album.name;}catch(Exception ignored){}if("tagId".equals(c.field))try{Models.Tag tag=db.getTag(Long.parseLong(c.value));label=tag==null?"已删除的标签":tag.name;}catch(Exception ignored){}
            if("origin".equals(c.field))label=OriginUi.names(SmartAlbumActivity.this,db,c.value);
            boolean formats="extension".equals(c.field)&&Arrays.asList("in","notIn").contains(c.op),calendar=c.field.startsWith("date")&&!relative&&!dateList;
            String action="origin".equals(c.field)?getString(R.string.origin_choose):SmartValues.isFolder(c.field)?"选择"+SmartRule.fieldLabel(c.field):"albumRef".equals(c.field)?"选择来源相册":"tag".equals(c.field)?"选择标签":rating?"选择评级":formats?"选择扩展名":calendar?("between".equals(c.op)?"选择日期范围":"选择日期"):"选择值";
            boolean preview="origin".equals(c.field)||SmartValues.isFolder(c.field)||rating||formats||SmartTagRules.matches(c)||calendar;
            folderPreview.setVisibility(preview&&!empty&&!c.value.isEmpty()?View.VISIBLE:View.GONE);
            if(SmartValues.isFolder(c.field))try{folderPreview.setText(SmartValues.folderScope(c).display(true));}catch(IllegalArgumentException e){folderPreview.setText("");}else folderPreview.setText(label);
            choose.setText(preview||label.isEmpty()?action:action+" · "+label);
        }
        void renderInline(SmartRule.Condition c){
            inlineChoices.removeAllViews();boolean direction="orientation".equals(c.field),radio=Arrays.asList("video","favorite").contains(c.field);inlineChoices.setVisibility(direction||radio?View.VISIBLE:View.GONE);
            if(direction){Set<String> checked=new LinkedHashSet<>();try{checked.addAll(SmartRule.orientationValues(c));}catch(Exception ignored){}String[] keys={"portrait","landscape","square"},names={"纵向","横向","方形"};for(int n=0;n<keys.length;n++){String key=keys[n];CheckBox box=new CheckBox(SmartAlbumActivity.this);box.setText(names[n]);box.setTextSize(14);box.setTextColor(getColor(R.color.text));box.setChecked(checked.contains(key));inlineChoices.addView(box,new LinearLayout.LayoutParams(-1,Ui.dp(SmartAlbumActivity.this,48)));box.setOnCheckedChangeListener((b,on)->{Set<String> selected=new LinkedHashSet<>(checked);if(on)selected.add(key);else selected.remove(key);org.json.JSONArray array=new org.json.JSONArray();for(String item:keys)if(selected.contains(item))array.put(item);selectOp(Arrays.asList("neq","notIn").contains(c.op)?"notIn":"in");value.setText(array.toString());});}return;}
            if(radio){RadioGroup group=new RadioGroup(SmartAlbumActivity.this);String[] labels="video".equals(c.field)?new String[]{"图片","视频"}:new String[]{"属于收藏夹","不属于收藏夹"};String[] values="video".equals(c.field)?new String[]{"0","1"}:new String[]{"1","0"};for(int n=0;n<2;n++){RadioButton button=new RadioButton(SmartAlbumActivity.this);button.setId(View.generateViewId());button.setText(labels[n]);button.setTextSize(14);button.setTextColor(getColor(R.color.text));group.addView(button,new RadioGroup.LayoutParams(-1,Ui.dp(SmartAlbumActivity.this,48)));if(values[n].equals(c.value)||("true".equalsIgnoreCase(c.value)&&"1".equals(values[n]))||("false".equalsIgnoreCase(c.value)&&"0".equals(values[n])))button.setChecked(true);String selected=values[n];button.setOnClickListener(v->value.setText(selected));}inlineChoices.addView(group);}
        }
        private boolean isListInput(SmartRule.Condition condition){
            return Arrays.asList("tagCount","name","fullPath").contains(condition.field)
                    &&Arrays.asList("in","notIn").contains(condition.op);
        }

        private void updateInput(SmartRule.Condition condition,boolean empty){
            String key=condition.field;
            boolean list=isListInput(condition),multiline=list&&!"tagCount".equals(key);
            int input=android.text.InputType.TYPE_CLASS_TEXT;
            if(multiline)input|=android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            else if(list)input|=android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            else if(SmartRule.NUM.containsKey(key)&&!key.startsWith("date")){
                input=android.text.InputType.TYPE_CLASS_NUMBER;
                if(!"tagCount".equals(key))input|=android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL;
            }
            if(value.getInputType()!=input){
                value.setInputType(input);
                value.setSingleLine(!multiline);
                value.setMaxLines(multiline?5:1);
            }
            value.setHint("megapixels".equals(key)?"百万像素（MP）":"tagCount".equals(key)?
                    (list?"例如 0, 2, 5":"标签数量"):SmartRule.fieldHint(key));
            String hint="";
            if("tagCount".equals(key)&&list)hint="输入多个标签数，用逗号或空格分隔，例如 0, 2, 5。";
            if("name".equals(key)&&list)hint="每行输入一个完整文件名，包含扩展名，例如 DSC_0001.jpg。";
            if("fullPath".equals(key))hint=list?"每行输入一个完整路径，包含目录、文件名和扩展名。"
                    :"匹配包含目录和文件名的完整路径，例如 /storage/emulated/0/Pictures/示例.jpg。也可以用「包含」匹配一段路径。";
            inputHint.setText(hint);
            inputHint.setVisibility(empty||hint.isEmpty()?View.GONE:View.VISIBLE);
        }

        SmartRule.Condition value(){
            String key=keys[field.getSelectedItemPosition()];
            String operator=ops[Math.min(ops.length-1,Math.max(0,op.getSelectedItemPosition()))];
            if("recent".equals(operator))operator=dateUnit.getSelectedItemPosition()==0?"lastYears":dateUnit.getSelectedItemPosition()==1?"lastMonths":"lastDays";
            String raw="queryScope".equals(key)&&scopeFields!=null?scopeFields.json():value.getText().toString().trim();
            return new SmartRule.Condition(key,operator,raw);
        }

        SmartRule.Condition conditionForSave(){
            SmartRule.Condition result=value();
            if(isListInput(result))result.value=SmartValues.listInput(result.field,result.value);
            return result;
        }
    }
    static final class RuleDivider extends android.graphics.drawable.Drawable {
        final android.graphics.Paint paint=new android.graphics.Paint();public void draw(android.graphics.Canvas canvas){paint.setColor(0xff393939);canvas.drawRect(getBounds().left,getBounds().bottom-1,getBounds().right,getBounds().bottom,paint);}public void setAlpha(int alpha){paint.setAlpha(alpha);}public void setColorFilter(android.graphics.ColorFilter filter){paint.setColorFilter(filter);}public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){super.onRequestPermissionsResult(request,permissions,grants);if(request==GpsMetadataUi.REQUEST){if(GpsPresence.allowed(this))ScanService.beginGps(this);else Ui.toast(this,"未允许读取，未确认的 GPS 状态保持未知");if(activeForm!=null)activeForm.refreshValue();}}
    @Override protected void onDestroy(){previewGeneration++;if(activeDialog!=null)activeDialog.dismiss();worker.shutdownNow();super.onDestroy();}
}
