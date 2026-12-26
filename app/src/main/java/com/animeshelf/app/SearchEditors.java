package com.animeshelf.app;

import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.*;
import static com.animeshelf.app.SearchDraft.*;

final class SearchEditors {
    private final SearchFilters panel;
    private final GlobalSearchActivity host;
    private final SearchStyle ui;
    private final SearchDraft d;
    private final SearchSpec spec;
    private final List<Runnable> bindings=new ArrayList<>();
    private final String[] sorts={"modified","taken","takenModified","name","rating","size","path"};
    private final String[] groups={"none","day","week","month","year"};
    private String lastUnit;
    private Button originButton;
    void originsChanged(){
        if(originButton!=null)originButton.setVisibility(host.originsEnabled?View.VISIBLE:View.GONE);
        if(!host.originsEnabled&&scopeType.equals("origin")){stopLookup();scopeType="";}
    }
    private CancellationSignal request;
    private String scopeType="",dateKey="minDate";
    private YearMonth month;
    private boolean updating;

    SearchEditors(SearchFilters panel,Bundle state){
        this.panel=panel;host=panel.host;ui=panel.ui;d=panel.draft;spec=d.spec;
        lastUnit="none".equals(spec.grouping)?"day":spec.grouping;
        if(state!=null){
            lastUnit=state.getString("lastUnit",lastUnit);
            scopeType=state.getString("scope","");
            dateKey=state.getString("endpoint","minDate");
            if(state.containsKey("month"))month=YearMonth.parse(state.getString("month"));
        }
    }
    void save(Bundle state){
        state.putString("lastUnit",lastUnit);
        state.putString("scope",scopeType);
        state.putString("endpoint",dateKey);if(month!=null)state.putString("month",month.toString());
    }
    void stopLookup(){
        if(request!=null)request.cancel();
        if(picker!=null){picker.dismiss();picker=null;}
        request=null;
    }
    void cancel(){
        stopLookup();originButton=null;bindings.clear();
    }
    void reset(){scopeType="";month=null;dateKey="minDate";}
    private void refresh(){
        if(updating)return;
        updating=true;
        try{for(Runnable bind:bindings)bind.run();panel.refresh();}
        finally{updating=false;}
    }
    private String str(int id){return ui.str(id);}
    private void caption(LinearLayout box,String title){
        TextView t=ui.text(title,13,ui.ink,true);t.setPadding(0,ui.dp(10),0,ui.dp(4));box.addView(t);
    }
    private LinearLayout line(LinearLayout parent){
        LinearLayout row=ui.row();parent.addView(row);return row;
    }
    private void equal(View v,int gap){
        var p=new LinearLayout.LayoutParams(0,-2,1);
        p.leftMargin=ui.dp(gap);v.setLayoutParams(p);
    }
    private void compact(Button b,int size){
        b.setPadding(0,ui.dp(2),0,ui.dp(2));b.setTextSize(size);
        ActionStyle.compactSize(b,0,32);
    }
    private SearchWrap section(LinearLayout box,String title){
        if(title!=null){
            var header=line(box);
            caption(header,title);
            if(!panel.display){
                TextView hint=ui.text(title.equals(ui.title("stack"))?"单选":"可多选",11,ui.muted,false);
                hint.setGravity(Gravity.END);
                header.addView(hint,new LinearLayout.LayoutParams(0,-2,1));
            }else if(title.equals(str(R.string.sf_sort))){
                TextView hint=ui.text("单选",11,ui.muted,false);
                hint.setGravity(Gravity.END);
                header.addView(hint,new LinearLayout.LayoutParams(0,-2,1));
            }
        }
        SearchWrap wrap=new SearchWrap(host);box.addView(wrap);
        return wrap;
    }
    private CompoundButton option(SearchWrap row,String tag,String label,boolean multiple,
                                  BooleanSupplier selected,Runnable change){
        CompoundButton b=multiple?new CheckBox(host):new RadioButton(host);
        b.setTag(tag);b.setText(label);b.setTextSize(13);b.setGravity(Gravity.CENTER);
        b.setButtonDrawable(null);b.setStateListAnimator(null);b.setIncludeFontPadding(false);
        b.setOnClickListener(v->{change.run();refresh();});
        row.addView(b,new LinearLayout.LayoutParams(-2,-2));
        bindings.add(new Runnable(){
            Boolean last;
            public void run(){
                boolean value=selected.getAsBoolean();
                if(last!=null&&last==value&&b.isChecked()==value)return;
                last=value;
                if(multiple)ui.choice(b,value);
                else ui.radio((RadioButton)b,value);
            }
        });
        return b;
    }
    private void flag(LinearLayout box,String key){
        CheckBox check=new CheckBox(host);check.setText(ui.title(key));
        check.setOnClickListener(v->{d.edit(key,check.isChecked()?"1":"");refresh();});
        bindings.add(new Runnable(){
            Boolean last,lastEnabled;
            public void run(){
                boolean active=spec.filters.containsKey(key);
                boolean enabled=true;
                if(key.equals("any")||key.equals("children")){
                    String prefix=key.equals("any")?"tag:":"folder:";
                    enabled=spec.filters.keySet().stream().anyMatch(k->k.startsWith(prefix));
                }
                if(lastEnabled==null||lastEnabled!=enabled){lastEnabled=enabled;check.setEnabled(enabled);}
                if(last!=null&&last==active&&check.isChecked()==active)return;
                last=active;
                ui.choice(check,active);
            }
        });
        box.addView(check,new LinearLayout.LayoutParams(-2,-2));
    }
    void open(LinearLayout box,String key){
        presets=null;
        switch(key){
            case COMMON -> common(box);
            case SCOPE -> scope(box);
            case FIELDS -> fields(box);
            case DISPLAY -> display(box);

            case "Date" -> dates(box);
            case "Size","Tags" -> numeric(box,key);
            case "Dimensions" -> {
                endpoints(box,key);
                preset(box,str(R.string.sv_full),key,"1920","1080");
                preset(box,"2K",key,"2560","1440");preset(box,"4K",key,"3840","2160");
            }
            case "Extension" -> {
                input(line(box),"extension",str(R.string.sv_format),"");
                for(String ext:List.of("JPG","PNG","WEBP","GIF","MP4"))
                    preset(box,ext,key,ext.toLowerCase(Locale.ROOT),"");
            }
        }
        if(presets!=null){
            Button clear=ui.action(presets,str(R.string.sf_clear),()->{
                d.clear(key);if(key.equals("Date")){month=YearMonth.now();dateKey="minDate";}
                refresh();
            });
            clear.setTag("clear:"+key);clear.setTextColor(ui.accent);compact(clear,12);
            clear.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
            clear.setPadding(ui.dp(8),0,ui.dp(8),0);
        }
        refresh();
    }
    private void common(LinearLayout box){
        SearchWrap flags=section(box,null);
        for(String key:List.of("favorite","untagged","pending")){
            option(flags,"flag:"+key,ui.title(key),true,()->spec.filters.containsKey(key),
                    ()->d.edit(key,spec.filters.containsKey(key)?"":"1"));
        }
        for(String key:SearchSets.KEYS){
            SearchWrap row=section(box,key.equals("type")?str(R.string.sv_media):ui.title(key));
            for(String value:SearchSets.options(key)){
                String label=key.equals("rating")?ui.rating(value):value.equals("image")?str(R.string.studio_still):value.equals("gif")?"GIF":ui.title(value);
                option(row,key+":"+value,label,true,()->SearchSets.selected(spec,key).contains(value),
                        ()->SearchSets.toggle(spec,key,value));
            }
            TextView invalid=ui.text("至少选择一项",13,0xffd9473b,false);
            box.addView(invalid);
            bindings.add(()->invalid.setVisibility(SearchSets.selected(spec,key).isEmpty()?View.VISIBLE:View.GONE));
        }
        SearchWrap stacks=section(box,ui.title("stack"));
        for(String state:List.of("","stacked","none","cover"))
            option(stacks,"stack:"+state,ui.title(state),false,()->state.equals(d.input("stack")),()->d.edit("stack",state));
        SearchStyle.radioGroup(stacks,ui.title("stack"));
    }
    String fieldSummary(){
        if(spec.hasOcr()||spec.fields.contains(GlobalSearch.Category.MODEL_FEATURES)||spec.fields.contains(GlobalSearch.Category.MODELS))
            return spec.fieldLabel();
        StringJoiner join=new StringJoiner(" · ");
        for(var value:spec.fields)join.add(value.label);
        return join.toString();
    }
    private SearchWrap choices(LinearLayout box){
        SearchWrap wrap=new SearchWrap(host);box.addView(wrap);
        return wrap;
    }

    private void fields(LinearLayout box){
        SearchWrap wrap=choices(box);wrap.setTag("fieldChoices");
        for(var value:spec.choices(false)){
            if(value==GlobalSearch.Category.IMAGE_TEXT&&!host.allowOcrField())continue;
            CheckBox chip=new CheckBox(host);
            chip.setButtonDrawable(null);chip.setStateListAnimator(null);
            chip.setText(value.label);chip.setTextSize(13);chip.setGravity(Gravity.CENTER);
            chip.setTag("field:"+value.name());
            chip.setIncludeFontPadding(false);
            chip.setOnLongClickListener(v->{
                boolean reset=spec.fields.size()==1&&spec.fields.contains(value);
                spec.fields.clear();
                if(reset)spec.fields.addAll(GlobalSearch.Category.regular());
                else spec.fields.add(value);
                refresh();
                return true;
            });

            chip.setOnClickListener(v->{
                if(chip.isChecked())spec.fields.add(value);else spec.fields.remove(value);
                refresh();
            });
            bindings.add(new Runnable(){
                Boolean last;
                public void run(){
                    boolean checked=spec.fields.contains(value);
                    if(last!=null&&last==checked&&chip.isChecked()==checked)return;
                    last=checked;
                    ui.choice(chip,checked);
                }
            });
            wrap.addView(chip,new LinearLayout.LayoutParams(-2,-2));
        }

        String help=spec.legacy?"长按只选该字段，再次长按恢复常规字段。切换新版后可查模型特征。"
                :"可多选。长按只选一项，再长按恢复常规字段。\n模型特征查原文和中文译名，无需先打标。";
        if(!spec.legacy&&host.allowOcrField())
            help+="\n图片内文字仅查已识别的同一行，不记录搜索历史。";
        TextView tip=ui.text(help,12,ui.muted,false);
        tip.setPadding(0,ui.dp(6),0,ui.dp(2));
        box.addView(tip);
    }
    void resetDisplay(){lastUnit="day";refresh();}
    private void display(LinearLayout box){
        SearchWrap order=section(box,str(R.string.sf_sort));
        String[] labels=str(R.string.sf_sorts).split(",");
        for(int i=0;i<sorts.length;i++){
            String key=sorts[i];
            option(order,"sort:"+key,labels[i],false,()->key.equals(spec.sort),()->spec.sort=key);
        }
        SearchStyle.radioGroup(order,str(R.string.sf_sort));
        SearchWrap direction=section(box,str(R.string.sf_direction));
        option(direction,"desc",str(R.string.sf_desc),false,()->!spec.ascending,()->spec.ascending=false);
        option(direction,"asc",str(R.string.sf_asc),false,()->spec.ascending,()->spec.ascending=true);
        SearchStyle.radioGroup(direction,str(R.string.sf_direction));
        SearchWrap grouping=section(box,str(R.string.sf_group));
        String[] units=str(R.string.sf_groups).split(",");
        for(int i=0;i<groups.length;i++){
            String unit=groups[i];
            var b=option(grouping,"group:"+unit,units[i],false,()->unit.equals(spec.grouping),()->{
                spec.grouping=unit;
                if(!unit.equals("none"))lastUnit=unit;
            });
            if(i>0)bindings.add(()->b.setVisibility(MediaSections.chronological(spec.sort)?View.VISIBLE:View.GONE));
        }
        // For non-date sorts any non-none value enables the sort's own grouping.
        // Preserve the stored date unit so returning to a date sort restores it.
        var bySort=option(grouping,"group:bySort","",false,()->!"none".equals(spec.grouping),()->spec.grouping=lastUnit);
        bindings.add(()->{
            int label=switch(spec.sort){
                case "name"->R.string.sf_by_name;case "rating"->R.string.sf_by_rating;
                case "size"->R.string.sf_by_size;case "path"->R.string.sf_by_folder;
                default->0;
            };
            bySort.setVisibility(label==0?View.GONE:View.VISIBLE);
            if(label!=0)bySort.setText(label);
        });
        SearchStyle.radioGroup(grouping,str(R.string.sf_group));
        SearchWrap stacks=section(box,str(R.string.sf_stack_mode));
        option(stacks,"fold",str(R.string.live_search_fold),false,()->spec.fold,()->spec.fold=true);
        option(stacks,"plain",str(R.string.live_search_plain),false,()->!spec.fold,()->spec.fold=false);
        SearchStyle.radioGroup(stacks,str(R.string.sf_stack_mode));
    }
    private LinearLayout presets;
    private void preset(LinearLayout box,String title,String group,String min,String max){
        if(presets==null){
            presets=new SearchWrap(host);
            presets.setPadding(0,ui.dp(6),0,0);
            box.addView(presets);
        }
        var keys=keys(group);
        Button b=ui.action(presets,title,()->{
            if(group.equals("Extension"))d.edit("extension",min);
            else d.range(group,min,max);
            if(group.equals("Date"))month=YearMonth.from(LocalDate.parse(max));
            refresh();
        });
        compact(b,13);
        b.setPadding(ui.dp(9),ui.dp(3),ui.dp(9),ui.dp(3));
        b.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        bindings.add(()->{
            boolean match=group.equals("Extension")?min.equals(spec.filters.get("extension")):
                    min.equals(d.input(keys.get(0)))&&max.equals(d.input(keys.get(1)));
            ui.mark(b,match,ui.bg,3);
        });
    }

    private TextWatcher watch(Consumer<String> change){
        return new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable text){if(!updating)change.accept(text.toString());}
        };
    }
    private void endpoints(LinearLayout box,String group){
        boolean px=group.equals("Dimensions");
        String unit=px?"px":group.equals("Size")?"MB":str(R.string.sf_pieces);
        LinearLayout pair=line(box);
        var config=host.getResources().getConfiguration();
        boolean wrap=px&&(ui.large||ui.narrow)||config.fontScale>1.35f&&config.screenWidthDp<420;
        if(wrap)pair.setOrientation(LinearLayout.VERTICAL);
        List<String> names=keys(group);
        input(pair,names.get(0),str(px?R.string.sv_minwidth:R.string.sv_min),unit);
        if(!wrap){
            TextView divider=ui.text(px?"×":"–",14,ui.muted,false);divider.setGravity(Gravity.CENTER);
            pair.addView(divider,new LinearLayout.LayoutParams(ui.dp(22),-2));
        }
        input(pair,names.get(1),str(px?R.string.sv_minheight:R.string.sv_max),unit);
    }
    private void input(LinearLayout parent,String key,String hint,String unit){
        LinearLayout box=ui.row();
        boolean stacked=parent.getOrientation()==LinearLayout.VERTICAL;
        var lp=new LinearLayout.LayoutParams(stacked?-1:0,-2,stacked?0:1);
        if(stacked&&parent.getChildCount()>0)lp.topMargin=ui.dp(6);
        parent.addView(box,lp);
        int pad=ui.dp(ui.narrow?6:10);box.setPadding(pad,0,pad,0);
        box.setBackground(ui.shape(ui.bg,10,ui.rule));box.addView(ui.text(hint,12,ui.muted,false));
        EditText field=new EditText(host);field.setTag(key);field.setSingleLine(true);
        field.setTextColor(ui.ink);field.setBackground(null);field.setPadding(ui.dp(2),0,ui.dp(2),0);
        field.setGravity(Gravity.CENTER);field.setTextSize(16);
        field.setOnFocusChangeListener((v,on)->box.setBackground(ui.shape(ui.bg,10,on?ui.accent:ui.rule)));
        field.setMinHeight(ui.dp(44));field.setContentDescription(hint+" "+unit);
        if(!key.equals("extension"))field.setRawInputType(InputType.TYPE_CLASS_NUMBER|
                (key.endsWith("Size")?InputType.TYPE_NUMBER_FLAG_DECIMAL:0));
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        field.addTextChangedListener(watch(v->{d.edit(key,v);refresh();}));
        bindings.add(()->{
            String next=d.input(key);
            if(!next.contentEquals(field.getText())){field.setText(next);field.setSelection(field.length());}
        });
        box.addView(field,new LinearLayout.LayoutParams(0,-2,1));
        if(!unit.isEmpty())box.addView(ui.text(unit,12,ui.muted,false));
    }
    private int ticks(String key,int scale){
        try{return new BigDecimal(d.input(key)).multiply(BigDecimal.valueOf(scale))
                .min(BigDecimal.valueOf(Integer.MAX_VALUE)).max(BigDecimal.ZERO).intValue();}
        catch(NumberFormatException e){return 0;}
    }
    private void numeric(LinearLayout box,String group){
        boolean size=group.equals("Size");int scale=size?2:1;
        endpoints(box,group);
        SearchRange range=new SearchRange(ui);box.addView(range,new LinearLayout.LayoutParams(-1,ui.dp(44)));
        List<String> keys=keys(group);
        for(String key:keys){
            String hint=str(key.startsWith("min")?R.string.sf_low:R.string.sf_high)+(size?" MB":"");
            SeekBar bar=range.thumb(key.startsWith("min")?0:1);bar.setContentDescription(ui.title(group)+" "+hint);bar.setTag("slider:"+key);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onStartTrackingTouch(SeekBar b){}
                public void onStopTrackingTouch(SeekBar b){}
                public void onProgressChanged(SeekBar b,int value,boolean user){
                    if(updating)return;
                    d.edit(key,BigDecimal.valueOf(value).divide(BigDecimal.valueOf(scale)).toPlainString());refresh();
                }
            });
            bindings.add(()->{
                int max=Math.max(size?40:30,Math.max(ticks(keys.get(0),scale),ticks(keys.get(1),scale)));
                bar.setMax(max);bar.setKeyProgressIncrement(1);
                bar.setContentDescription(ui.title(group)+" "+hint+" "+(d.input(key).isEmpty()?str(R.string.sf_any):d.input(key)));
                bar.setProgress(d.input(key).isEmpty()&&key.startsWith("max")?max:ticks(key,scale));
            });
        }
        bindings.add(range::update);
        String unit=size?" MB":" "+str(R.string.sf_pieces);
        preset(box,size?"≤ 1 MB":str(R.string.sf_untagged),group,size?"":"0",size?"1":"0");
        preset(box,"1–5"+unit,group,"1","5");
        preset(box,"≥ 10"+unit,group,"10","");
    }
    private LocalDate date(String key){
        try{return LocalDate.parse(d.input(key));}catch(DateTimeException ignored){return null;}
    }
    private void dates(LinearLayout box){
        if(month==null){
            LocalDate value=date(dateKey);
            if(value==null)value=date("maxDate");
            month=value==null?YearMonth.now():YearMonth.from(value);
        }
        LinearLayout endpoints=line(box);
        for(String endpoint:keys("Date")){
            String title=str(endpoint.startsWith("min")?R.string.sf_start:R.string.sf_end);
            if(endpoint.startsWith("max")){
                TextView to=ui.text(str(R.string.sv_to),13,ui.ink,false);to.setGravity(Gravity.CENTER);
                endpoints.addView(to,new LinearLayout.LayoutParams(ui.dp(28),-2));
            }
            Button b=ui.action(endpoints,title,()->{
                dateKey=endpoint;if(date(endpoint)!=null)month=YearMonth.from(date(endpoint));refresh();
            });
            b.setOnLongClickListener(v->{d.edit(endpoint,"");dateKey=endpoint;refresh();return true;});
            compact(b,13);equal(b,0);
            bindings.add(()->{
                String value=d.input(endpoint).replace('-','.');
                b.setText(value.isEmpty()?title:value);b.setContentDescription(title+" "+value);
                boolean selected=dateKey.equals(endpoint);b.setSelected(selected);
                b.setTextColor(selected?ui.accent:ui.ink);ui.surface(b,ui.bg,8,selected?ui.accent:0);
            });
        }
        LinearLayout nav=line(box);
        ui.icon(nav,"left",str(R.string.sf_prev),ui.ink,17,44,()->{month=month.minusMonths(1);refresh();});
        TextView title=ui.text("",14,ui.ink,true);title.setGravity(Gravity.CENTER);
        nav.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        ui.icon(nav,"left",str(R.string.sf_next),ui.ink,17,44,()->{month=month.plusMonths(1);refresh();}).setRotation(180);
        Locale locale=Locale.SIMPLIFIED_CHINESE;
        LinearLayout weeks=TagUi.column(host);box.addView(weeks);
        LinearLayout days=line(weeks);days.setTag("weekdays");
        for(DayOfWeek day:DayOfWeek.values()){
            TextView label=ui.text(day.getDisplayName(java.time.format.TextStyle.NARROW,locale),12,ui.muted,false);
            label.setGravity(Gravity.CENTER);label.setMinHeight(ui.dp(23));days.addView(label);
            equal(label,day==DayOfWeek.MONDAY?0:4);
        }
        List<Button> cells=new ArrayList<>();
        for(int week=0;week<6;week++){
            LinearLayout line=ui.row();weeks.addView(line);
            for(int day=0;day<7;day++){
                Button b=ui.action(line,"",()->{});compact(b,13);
                equal(b,day==0?0:4);cells.add(b);
            }
        }
        bindings.add(()->{
            title.setText(month.format(DateTimeFormatter.ofPattern("uuuu 年 M 月",locale)));
            LocalDate start=date("minDate"),end=date("maxDate");
            int first=month.atDay(1).getDayOfWeek().getValue()-1;
            for(int i=0;i<cells.size();i++){
                Button b=cells.get(i);int day=i-first+1;
                boolean show=day>0&&day<=month.lengthOfMonth();
                b.setVisibility(show?View.VISIBLE:View.INVISIBLE);
                if(i%7==0)((View)b.getParent()).setVisibility(day>month.lengthOfMonth()?View.GONE:View.VISIBLE);
                if(!show)continue;
                LocalDate value=month.atDay(day);
                b.setText(ui.number(day));b.setContentDescription(value.toString());
                boolean edge=value.equals(start)||value.equals(end);
                boolean between=start!=null&&end!=null&&value.isAfter(start)&&value.isBefore(end);
                b.setSelected(edge);b.setTextColor(edge?ui.onFill:between?ui.accent:ui.ink);
                ui.surface(b,edge?ui.fill:between?ui.tint:ui.bg,3,0);
                b.setOnClickListener(v->{
                    d.edit(dateKey,value.toString());
                    if(dateKey.equals("minDate"))dateKey="maxDate";
                    refresh();
                });
            }
        });
        LocalDate today=LocalDate.now();
        for(int daysBack:new int[]{7,30,0}){
            int label=daysBack==7?R.string.sf_week:daysBack==30?R.string.sf_month:R.string.sf_year;
            preset(box,str(label),"Date",(daysBack==0?today.withDayOfYear(1):today.minusDays(daysBack-1)).toString(),today.toString());
            presets.getChildAt(presets.getChildCount()-1).setTag(daysBack==7?"week":daysBack==30?"month":"year");
        }
    }
    private void scope(LinearLayout box){
        LinearLayout types=choices(box);
        SearchWrap flags=choices(box);flags.setTag("scopeFlags");
        flags.setPadding(0,ui.dp(6),0,0);
        flag(flags,"children");flag(flags,"any");
        TextView selected=ui.text("",13,ui.muted,false);selected.setMaxLines(4);
        selected.setEllipsize(TextUtils.TruncateAt.END);box.addView(selected);
        Runnable render=()->{
            StringJoiner summary=new StringJoiner(" · ");
            spec.filters.forEach((k,v)->{if(k.contains(":"))summary.add(ui.label(d,k));});
            selected.setText(summary.toString());
        };
        bindings.add(render);
        for(String type:List.of("tag","exclude","album","folder","origin")){
            int kind=switch(type){case "album"->3;case "folder"->4;case "origin"->5;default->2;};
            Button b=ui.action(types,ui.title(type),()->{
                scopeType=type;browse(type);refresh();
            });
            b.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
            bindings.add(()->{
                b.setSelected(type.equals(scopeType));
                ui.choice(b,b.isSelected());
            });
            b.setTag("lookup:"+(type.equals("exclude")?"exclude":kind));
            if(type.equals("origin")){
                originButton=b;b.setVisibility(host.originsEnabled?View.VISIBLE:View.GONE);
            }

        }
    }
    private android.app.Dialog picker;
    private void browse(String type){
        stopLookup();
        CancellationSignal token=request=new CancellationSignal();
        BooleanSupplier active=()->!token.isCanceled()&&panel.sheet.isShowing()&&!host.isDestroyed();
        String prefix=type+":";
        Map<String,String> initial=new LinkedHashMap<>();
        spec.filters.forEach((key,value)->{if(key.startsWith(prefix))initial.put(key.substring(prefix.length()),value);});
        if(type.equals("tag")||type.equals("exclude")){
            List<Long> ids=initial.keySet().stream().map(Long::parseLong).collect(java.util.stream.Collectors.toList());
            String mode=type.equals("exclude")?"noTags":spec.filters.containsKey("any")?"anyTags":"allTags";
            QueryTagPicker.show(host,AppDatabase.get(host),ids.isEmpty()?"":SmartTagRules.value(ids),mode,active,(op,names)->{
                if(!active.getAsBoolean())return;
                boolean exclude=op.equals("noTags");
                String target=exclude?"exclude:":"tag:";
                spec.filters.keySet().removeIf(k->k.startsWith(prefix));
                if(!exclude)d.edit("any",op.equals("anyTags")?"1":"");
                names.forEach((id,label)->{
                    spec.filters.remove((exclude?"tag:":"exclude:")+id);
                    spec.filters.put(target+id,label);
                });
                if(!exclude&&op.equals("anyTags"))spec.filters.put("any","1");
                normalize(spec);refresh();
            },dialog->picker=dialog,true);
            return;
        }
        TaskUi.loadRead(host,"读取目录",()->ScopeCatalog.load(AppDatabase.get(host),type),roots->{
            if(!active.getAsBoolean())return;
            new ScopeCatalog(host,ui.title(type),roots,initial,false,active,chosen->{
                if(!active.getAsBoolean())return;
                spec.filters.keySet().removeIf(k->k.startsWith(prefix));
                chosen.forEach((key,name)->spec.filters.put(prefix+key,name));
                normalize(spec);refresh();
            },dialog->picker=dialog);
        });
    }
}
