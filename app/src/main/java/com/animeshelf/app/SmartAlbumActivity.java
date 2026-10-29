package com.animeshelf.app;
import android.app.*;
import android.os.Bundle;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

public class SmartAlbumActivity extends BaseGalleryActivity {
    String invalidOriginal;
    AppDatabase db;long albumId;EditText name;GroupEditor editor;LinearLayout body;TextView preview;
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);db=AppDatabase.get(this);albumId=getIntent().getLongExtra("id",getIntent().getLongExtra("albumId",0));
        Models.Album album=albumId>0?db.getAlbum(albumId):null;
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(getColor(R.color.ink));root.setFitsSystemWindows(true);
        root.addView(Ui.toolbar(this,"智能相册","保存",this::save));Ui.blueChrome(this,root);
        ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(Ui.dp(this,12),8,Ui.dp(this,12),32);scroll.addView(body);
        name=new EditText(this);name.setSingleLine(true);name.setHint("相册名称");name.setTextColor(getColor(R.color.text));
        if(album!=null)name.setText(album.name);body.addView(name);
        TextView help=Ui.muted(this,"全部满足：每项都符合。任意满足：符合一项即可。排除组：去掉符合该组的图片。");
        body.addView(help);
        SmartRule r=album==null?new SmartRule():SmartRule.fromJson(album.ruleJson);
        if(album==null&&getIntent().hasExtra("sourceQuery")){try{r=SmartSource.convert(LibraryQuery.parse(getIntent().getStringExtra("sourceQuery")));}catch(Exception e){Ui.toast(this,e.getMessage());finish();return;}}

        if(r.error!=null){Ui.toast(this,r.describe());invalidOriginal=album==null?null:album.ruleJson;r=new SmartRule();}
        if(r.conditions.isEmpty()&&r.groups.isEmpty())r.conditions.add(new SmartRule.Condition("favorite","eq","1"));
        SmartRule.Group g=new SmartRule.Group();g.match=r.match;g.not=r.not;g.conditions.addAll(r.conditions);g.groups.addAll(r.groups);
        editor=new GroupEditor(g,0,null);body.addView(editor.root);
        preview=Ui.title(this,"",14);body.addView(preview);
        Button count=Ui.button(this,"预览结果");count.setOnClickListener(v->preview());body.addView(count);
        Button raw=Ui.button(this,"查看／编辑规则文本");raw.setOnClickListener(v->raw());body.addView(raw);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
    }
    SmartRule collect(){
        SmartRule.Group g=editor.value();SmartRule r=new SmartRule();r.match=g.match;r.not=g.not;r.conditions.addAll(g.conditions);r.groups.addAll(g.groups);r.validate();return r;
    }
    void save(){
        if(invalidOriginal!=null){Ui.toast(this,"请先修复原有规则文本");raw();return;}
        try{SmartRule r=collect();String title=name.getText().toString().trim();if(title.isEmpty())throw new IllegalArgumentException("请填写相册名称");
            if(albumId>0)db.updateSmartAlbum(albumId,title,r.toJson());else db.createAlbum(title,null,true,r.toJson());
            Ui.toast(this,"已保存");finish();
        }catch(Exception e){Ui.toast(this,SidecarManager.message(e));}
    }
    void preview(){
        try{SmartRule r=collect();preview.setText("正在查询…");worker.execute(()->{
            int n=db.countSmartPublic(r);runOnUiThread(()->{if(isFinishing())return;preview.setText("命中 "+n+" 张");
                Intent it=new Intent(this,GalleryActivity.class);it.putExtra("mode","smart");it.putExtra("rule",r.toJson());it.putExtra("title","规则预览 · "+n+" 张");startActivity(it);});
        });}catch(Exception e){preview.setText(SidecarManager.message(e));}
    }
    void raw(){
        EditText text=new EditText(this);text.setTextColor(getColor(R.color.text));text.setMinLines(8);
        try{text.setText(invalidOriginal==null?collect().toJson():invalidOriginal);}catch(Exception e){text.setText("");}
        AlertDialog d=new AlertDialog.Builder(this).setTitle("规则文本").setView(text).setPositiveButton("应用",null).setNegativeButton("取消",null).create();
        d.setOnShowListener(v->d.getButton(-1).setOnClickListener(x->{
            SmartRule r=SmartRule.fromJson(text.getText().toString());try{r.validate();}catch(Exception e){text.setError(e.getMessage());return;}
            SmartRule.Group g=new SmartRule.Group();g.match=r.match;g.not=r.not;g.conditions.addAll(r.conditions);g.groups.addAll(r.groups);
            int position=body.indexOfChild(editor.root);body.removeView(editor.root);editor=new GroupEditor(g,0,null);body.addView(editor.root,position);invalidOriginal=null;d.dismiss();
        }));d.show();
    }
    Spinner spinner(String[] labels){
        Spinner s=new Spinner(this);ArrayAdapter<String>a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,labels);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);s.setAdapter(a);return s;
    }
    class GroupEditor {
        final LinearLayout root=new LinearLayout(SmartAlbumActivity.this),children=new LinearLayout(SmartAlbumActivity.this);
        final Spinner mode=spinner(new String[]{"全部满足","任意满足"});
        final CheckBox exclude=new CheckBox(SmartAlbumActivity.this);
        final List<ConditionEditor> cs=new ArrayList<>();final List<GroupEditor> gs=new ArrayList<>();final int depth;
        GroupEditor(SmartRule.Group g,int d,GroupEditor parent){
            depth=d;root.setOrientation(LinearLayout.VERTICAL);root.setPadding(Ui.dp(SmartAlbumActivity.this,8),12,4,12);root.setBackgroundResource(R.drawable.bg_card);
            LinearLayout top=new LinearLayout(SmartAlbumActivity.this);mode.setSelection("any".equals(g.match)?1:0);top.addView(mode,new LinearLayout.LayoutParams(0,Ui.dp(SmartAlbumActivity.this,48),1));
            if(parent!=null){Button del=Ui.button(SmartAlbumActivity.this,"×");del.setOnClickListener(v->{parent.gs.remove(this);parent.children.removeView(root);});top.addView(del);}
            root.addView(top);exclude.setText("排除符合本组的图片");exclude.setTextColor(getColor(R.color.text));exclude.setChecked(g.not);root.addView(exclude);
            children.setOrientation(LinearLayout.VERTICAL);root.addView(children);
            LinearLayout actions=new LinearLayout(SmartAlbumActivity.this);Button add=Ui.button(SmartAlbumActivity.this,"＋ 条件");
            add.setOnClickListener(v->add(new SmartRule.Condition("tag","has","")));actions.addView(add);
            Button tags=Ui.button(SmartAlbumActivity.this,"多标签");tags.setOnClickListener(v->SmartChoices.tags(SmartAlbumActivity.this,this::addGroup));actions.addView(tags);
            Button group=Ui.button(SmartAlbumActivity.this,"＋ 子组");group.setOnClickListener(v->{if(depth>=8){Ui.toast(SmartAlbumActivity.this,"最多 8 层");return;}addGroup(new SmartRule.Group());});actions.addView(group);root.addView(actions);
            for(SmartRule.Condition c:g.conditions)add(c);for(SmartRule.Group sub:g.groups)addGroup(sub);
        }
        void add(SmartRule.Condition c){ConditionEditor row=new ConditionEditor(c,this);cs.add(row);children.addView(row.root);}
        void addGroup(SmartRule.Group g){GroupEditor sub=new GroupEditor(g,depth+1,this);gs.add(sub);children.addView(sub.root);}
        SmartRule.Group value(){SmartRule.Group g=new SmartRule.Group();g.match=mode.getSelectedItemPosition()==0?"all":"any";g.not=exclude.isChecked();
            for(ConditionEditor c:cs)g.conditions.add(c.value());for(GroupEditor sub:gs)g.groups.add(sub.value());return g;}
    }
    class ConditionEditor {
        final LinearLayout root=new LinearLayout(SmartAlbumActivity.this);
        final Spinner field=spinner(Arrays.copyOf(SmartRule.FIELD_LABELS,SmartRule.FIELD_LABELS.length-1)),op=spinner(new String[]{"等于"});
        final EditText value=new EditText(SmartAlbumActivity.this);
        String[] ops;boolean initializing=true;final String sourceScope;
        ConditionEditor(SmartRule.Condition c,GroupEditor parent){
            sourceScope="queryScope".equals(c.field)?c.value:null;root.setOrientation(LinearLayout.VERTICAL);LinearLayout line=new LinearLayout(SmartAlbumActivity.this);
            for(int i=0;i<SmartRule.FIELD_KEYS.length-1;i++)if(SmartRule.FIELD_KEYS[i].equals(c.field))field.setSelection(i);
            line.addView(field,new LinearLayout.LayoutParams(0,Ui.dp(SmartAlbumActivity.this,48),1));
            Button del=Ui.button(SmartAlbumActivity.this,"×");del.setOnClickListener(v->{parent.cs.remove(this);parent.children.removeView(root);});line.addView(del);root.addView(line);
            LinearLayout bottom=new LinearLayout(SmartAlbumActivity.this);bottom.addView(op,new LinearLayout.LayoutParams(0,Ui.dp(SmartAlbumActivity.this,48),1));
            value.setTextColor(getColor(R.color.text));value.setText(c.value);value.setTextSize(14);bottom.addView(value,new LinearLayout.LayoutParams(0,Ui.dp(SmartAlbumActivity.this,52),1));root.addView(bottom);
            update(c.op);
            field.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> p,View v,int position,long id){update(initializing?c.op:null);initializing=false;}
                public void onNothingSelected(AdapterView<?> p){}
            });
            Button choose=Ui.button(SmartAlbumActivity.this,"选择值");root.addView(choose);choose.setOnClickListener(v->{String key=SmartRule.FIELD_KEYS[field.getSelectedItemPosition()];
                if(key.startsWith("date")){String operator=ops[op.getSelectedItemPosition()];if(operator.startsWith("last"))TagUi.input(SmartAlbumActivity.this,"最近时段","数量（1–9999）",value.getText().toString(),value::setText);else{java.time.LocalDate date=java.time.LocalDate.now();try{date=java.time.LocalDate.parse(value.getText().toString());}catch(Exception ignored){}new DatePickerDialog(SmartAlbumActivity.this,(picker,y,m,d)->value.setText(java.time.LocalDate.of(y,m+1,d).toString()),date.getYear(),date.getMonthValue()-1,date.getDayOfMonth()).show();}return;}
                if("rating".equals(key)){SmartChoices.ratings(SmartAlbumActivity.this,value.getText().toString(),selected->{for(int i=0;i<ops.length;i++)if("in".equals(ops[i]))op.setSelection(i);value.setText(selected);});return;}
                if("tag".equals(key)){TagPicker.choose(SmartAlbumActivity.this,tag->value.setText(tag));return;}
                if("albumId".equals(key)){java.util.List<Models.Album> albums=Models.flattenAlbums(db.getAlbums());albums.removeIf(a->a.smart);String[] names=new String[albums.size()];for(int i=0;i<names.length;i++)names[i]=albums.get(i).name;new AlertDialog.Builder(SmartAlbumActivity.this).setTitle("选择普通相册").setItems(names,(x,n)->value.setText(""+albums.get(n).id)).show();return;}
                String[] names,values;if(java.util.Arrays.asList("favorite","video","offline").contains(key)){names=new String[]{"是","否"};values=new String[]{"1","0"};}else if("rating".equals(key)){names=new String[]{"未评分","1 星","2 星","3 星","4 星","5 星"};values=new String[]{"0","1","2","3","4","5"};}else if("orientation".equals(key)){names=new String[]{"竖图","横图","方图"};values=new String[]{"portrait","landscape","square"};}else{value.requestFocus();return;}new AlertDialog.Builder(SmartAlbumActivity.this).setTitle("选择条件值").setItems(names,(x,n)->value.setText(values[n])).show();
            });
            if("queryScope".equals(c.field)){field.setVisibility(View.GONE);bottom.setVisibility(View.GONE);choose.setVisibility(View.GONE);TextView scope=Ui.muted(SmartAlbumActivity.this,SmartSource.describe(SmartSource.parse(c.value)));root.addView(scope,0);}
            value.setOnLongClickListener(v->{
                if(!"tag".equals(SmartRule.FIELD_KEYS[field.getSelectedItemPosition()]))return false;
                TagPicker.choose(SmartAlbumActivity.this,tag->value.setText(tag));return true;
            });
        }
        void update(String preferred){
            String f=SmartRule.FIELD_KEYS[field.getSelectedItemPosition()];ops=SmartRule.opsFor(f);
            String[] labels=new String[ops.length];int selected=0;for(int i=0;i<ops.length;i++){labels[i]=SmartRule.opLabel(ops[i]);if(ops[i].equals(preferred))selected=i;}
            ArrayAdapter<String>a=new ArrayAdapter<>(SmartAlbumActivity.this,android.R.layout.simple_spinner_item,labels);a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);op.setAdapter(a);op.setSelection(selected);value.setHint(SmartRule.fieldHint(f));
        }
        SmartRule.Condition value(){if(sourceScope!=null)return new SmartRule.Condition("queryScope","eq",sourceScope);return new SmartRule.Condition(SmartRule.FIELD_KEYS[field.getSelectedItemPosition()],ops[Math.max(0,op.getSelectedItemPosition())],value.getText().toString().trim());}
    }
    @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
}
