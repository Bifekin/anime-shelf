package com.animeshelf.app;

import android.app.*;
import android.database.Cursor;
import android.text.InputType;
import android.widget.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;

/** Typed rule values. Pickers never write album definitions or media metadata. */
final class SmartValues {
    static String folders(Collection<String> paths,boolean descendants){
        return new FolderScope(paths,Collections.emptySet(),descendants).serialize();
    }
    static LinkedHashSet<String> paths(String value){return FolderScope.read(value).paths;}
    static boolean isFolder(String field){return "folder".equals(field)||"nestedFolder".equals(field);}
    static FolderScope folderScope(SmartRule.Condition condition){
        FolderScope scope=FolderScope.read(condition.value);
        if(!scope.descendants&&"nestedFolder".equals(condition.field))throw new IllegalArgumentException("嵌套文件夹条件包含子目录");
        if(!scope.descendants&&!scope.patterns.isEmpty())
            throw new IllegalArgumentException("请在嵌套文件夹条件中选择通配路径");
        return scope;
    }

    static final class FolderScope {
        final LinkedHashSet<String> paths,patterns;
        final boolean descendants;

        FolderScope(Collection<String> paths,Collection<String> patterns,boolean descendants){
            this.paths=new LinkedHashSet<>(paths);
            this.patterns=new LinkedHashSet<>(patterns);
            this.descendants=descendants;
            int count=this.paths.size()+this.patterns.size();
            if(count<1||count>200)throw new IllegalArgumentException("请选择 1–200 个文件夹或通配路径");
            for(String path:this.paths)requirePath(path);
            for(String pattern:this.patterns){
                requirePath(pattern);
                int separator=pattern.indexOf('|');
                if(separator<=0||hasWildcard(pattern.substring(0,separator))||!hasWildcard(pattern.substring(separator+1)))
                    throw new IllegalArgumentException("通配符只能写在存储卷下的目录名中");
                String folder=pattern.substring(separator+1);
                if(folder.split("/",-1).length>64||!folder.equals(FolderUtils.normalize(folder)))
                    throw new IllegalArgumentException("通配路径无效或层级过多");
                requireDirectoryComponents(folder);
            }
        }

        private static void requirePath(String path){
            if(path==null||path.trim().isEmpty()||path.length()>4096||path.indexOf('\0')>=0)
                throw new IllegalArgumentException("文件夹路径无效");
        }

        static FolderScope read(String value){
            try{
                JSONObject object=new JSONObject(value);
                List<String> patterns=object.has("patterns")?entries(object.getJSONArray("patterns")):Collections.emptyList();
                return new FolderScope(entries(object.getJSONArray("paths")),patterns,object.getBoolean("descendants"));
            }catch(JSONException e){throw new IllegalArgumentException("请选择文件夹范围",e);}
        }

        private static List<String> entries(JSONArray values)throws JSONException{
            if(values.length()>200)throw new IllegalArgumentException("最多选择 200 个文件夹或通配路径");
            List<String> out=new ArrayList<>();
            for(int i=0;i<values.length();i++){
                Object value=values.get(i);
                if(!(value instanceof String))throw new IllegalArgumentException("文件夹路径无效");
                out.add((String)value);
            }
            return out;
        }

        String serialize(){
            try{
                JSONObject value=new JSONObject().put("paths",new JSONArray(paths)).put("descendants",descendants);
                if(!patterns.isEmpty())value.put("patterns",new JSONArray(patterns));
                return value.toString();
            }catch(JSONException e){throw new IllegalArgumentException("文件夹范围无效",e);}
        }

        String display(boolean fullPath){
            String separator=fullPath?"\n":"、";
            List<String> labels=new ArrayList<>();
            for(String path:paths)labels.add(folderLabel(path));
            for(String pattern:patterns)labels.add("通配 · "+folderLabel(pattern));
            return String.join(separator,labels)+(fullPath?separator:"")
                    +(descendants?"（含子目录）":"（仅直属媒体）");
        }
    }

    static SmartRule.Sql folderSql(SmartRule.Condition condition,boolean exclude){
        List<String> args=new ArrayList<>(),clauses=new ArrayList<>();
        FolderScope scope=folderScope(condition);
        for(String path:scope.paths){
            int separator=path.indexOf('|');
            String folder=path.substring(separator+1),clause="(";
            if(separator>=0){clause+="m.volume=? COLLATE NOCASE AND ";args.add(path.substring(0,separator));}
            if(folder.isEmpty()){
                clauses.add(clause+(scope.descendants?"1=1":"COALESCE(m.relative_path,'')=''")+")");
                continue;
            }
            if(scope.descendants){
                // Single contiguous B-tree range [folder, folder+"0") covers exact folder and folder+"/*"
                // while inner guard excludes sibling names whose char after folder is < '/' (e.g. '-', ' ').
                clause+="m.folder_key>=? AND m.folder_key<? AND (m.folder_key=? OR m.folder_key>=?)";
                args.add(folder);args.add(folder+"0");args.add(folder);args.add(folder+"/");
            }else{
                clause+="m.folder_key=?";
                args.add(folder);
            }
            if("未分类".equals(folder))clause+=" AND COALESCE(m.relative_path,'')<>''";
            clauses.add(clause+")");
        }
        for(String pattern:scope.patterns)clauses.add(patternClause(pattern,args));
        return new SmartRule.Sql((exclude?"NOT ":"")+"("+String.join(" OR ",clauses)+")",args);
    }

    private static String patternClause(String key,List<String> args){
        int separator=key.indexOf('|');
        String folder=key.substring(separator+1);
        int depth=folder.split("/").length;
        // SQLite treats '[' as the start of a character class. Only '*' and '?' are wildcards here.
        String glob=folder.replace("[","[[]");
        args.add(key.substring(0,separator));
        args.add(glob+"*");
        args.add(glob);
        // Test the ancestor at the pattern's depth so a wildcard cannot span '/'.
        return "(m.volume=? COLLATE NOCASE AND COALESCE(m.relative_path,'')<>'' AND m.folder_key GLOB ?"
                +" AND EXISTS (WITH RECURSIVE segments(tail,depth) AS ("
                +"SELECT m.folder_key||'/',0 UNION ALL "
                +"SELECT substr(tail,instr(tail,'/')+1),depth+1 FROM segments WHERE tail<>'' AND depth<"+depth+") "
                +"SELECT 1 FROM segments WHERE depth="+depth+" AND substr(m.folder_key,1,length(m.folder_key)-length(tail)) GLOB ?))";
    }
    static String dateRange(LocalDate from,LocalDate to){
        if(from.isAfter(to))throw new IllegalArgumentException("结束日期不能早于开始日期");ZoneId zone=ZoneId.systemDefault();return new JSONArray().put(from.atStartOfDay(zone).toInstant().toEpochMilli()).put(to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()-1).toString();
    }
    static String number(String text,long multiplier){
        try{BigDecimal n=new BigDecimal(text.trim()).multiply(BigDecimal.valueOf(multiplier));if(n.signum()<0||n.compareTo(BigDecimal.valueOf(Long.MAX_VALUE))>0)throw new Exception();return n.stripTrailingZeros().toPlainString();}catch(Exception e){throw new IllegalArgumentException("请输入有效的非负数值");}
    }
    static String numericValue(String first,String second,long multiplier,boolean range){
        String low=number(first,multiplier);if(!range)return low;String high=number(second,multiplier);if(new BigDecimal(low).compareTo(new BigDecimal(high))>0)throw new IllegalArgumentException("上限不能小于下限");try{return new JSONArray().put(new BigDecimal(low)).put(new BigDecimal(high)).toString();}catch(Exception e){throw new IllegalArgumentException(e);}
    }
    static String display(SmartRule.Condition c){
        if("hasGps".equals(c.field)){if("isEmpty".equals(c.op))return "尚未确认";if("isNotEmpty".equals(c.op))return "已确认";if(c.value==null||c.value.isEmpty())return "";return "1".equals(c.value)||"true".equalsIgnoreCase(c.value)?"带有 GPS 信息":"不带 GPS 信息";}
        String v=c.value;if(v==null||v.isEmpty())return "";try{
            if(SmartTagRules.matches(c))return SmartTagRules.ids(c.value).size()+" 个标签";
            if("stack".equals(c.field))return "cover".equals(v)?"仅正式主图":"none".equals(v)?"未堆叠":"已堆叠";
            if("pending".equals(c.field))return "有待保存的元数据";
            if("mediaText".equals(c.field))return v.isEmpty()?"":QueryDefinition.textSpec(v).term;
            if("calendarDays".equals(c.op))return v+" 个自然日（含今天）";
            if("rollingDays".equals(c.op))return v+" × 24 小时";
            if(isFolder(c.field))return folderScope(c).display(false);
            if("queryScope".equals(c.field))return SmartSource.describe(SmartSource.parse(v));
            if(c.field.startsWith("date")&&"between".equals(c.op)){JSONArray range=new JSONArray(v);ZoneId zone=ZoneId.systemDefault();return Instant.ofEpochMilli(range.getLong(0)).atZone(zone).toLocalDate()+" 至 "+Instant.ofEpochMilli(range.getLong(1)).atZone(zone).toLocalDate();}
            if("orientation".equals(c.field)){List<String> labels=new ArrayList<>();for(String direction:SmartRule.orientationValues(c))labels.add("portrait".equals(direction)?"纵向":"landscape".equals(direction)?"横向":"方形");return String.join("、",labels);}
            if("in".equals(c.op)||"notIn".equals(c.op)){JSONArray list=new JSONArray(v);List<String> labels=new ArrayList<>();for(int n=0;n<list.length();n++)labels.add("rating".equals(c.field)?(list.getInt(n)==0?"未评分":list.get(n)+" 星"):list.getString(n));return String.join("、",labels);}
            if("between".equals(c.op)){JSONArray range=new JSONArray(v);return amount(c.field,range.getString(0))+" 至 "+amount(c.field,range.getString(1));}
            if(Arrays.asList("favorite","offline","video").contains(c.field)){boolean yes="1".equals(v)||"true".equalsIgnoreCase(v);return "video".equals(c.field)?(yes?"视频":"图片"):(yes?"是":"否");}
            if("orientation".equals(c.field))return "portrait".equals(v)?"竖图":"landscape".equals(v)?"横图":"square".equals(v)?"方图":v;
            if(Arrays.asList("none","isEmpty","isNotEmpty").contains(c.op))return "";
            if(c.op.startsWith("last"))return v+("lastDays".equals(c.op)?" 天":"lastMonths".equals(c.op)?" 个月":" 年");
            return amount(c.field,v);
        }catch(Exception e){return v==null?"":v;}
    }
    static String amount(String field,String value){
        if("size".equals(field)||"duration".equals(field)){long[] units="size".equals(field)?new long[]{1073741824,1048576,1024,1}:new long[]{60000,1000,1};String[] labels="size".equals(field)?new String[]{"GB","MB","KB","B"}:new String[]{"分钟","秒","毫秒"};BigDecimal n=new BigDecimal(value);for(int i=0;i<units.length;i++)if(n.compareTo(BigDecimal.valueOf(units[i]))>=0||i==units.length-1)return n.divide(BigDecimal.valueOf(units[i]),2,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()+" "+labels[i];}
        if("megapixels".equals(field))return value+" MP";return value;
    }
    static String folderLabel(String key){int split=key.indexOf('|');if(split<0)return key;String volume=key.substring(0,split),path=key.substring(split+1);return StoragePaths.root(volume).getAbsolutePath()+(path.isEmpty()?"":"/"+path);}
    static boolean hasWildcard(String path){return path.indexOf('*')>=0||path.indexOf('?')>=0;}

    private static void requireDirectoryComponents(String relative){
        for(String component:relative.split("/"))
            if("..".equals(component)||".".equals(component))throw new IllegalArgumentException("目录不能包含 . 或 ..");
    }

    static String folderKey(String input){
        String path=input.trim().replace('\\','/');
        if(path.length()>4096||path.indexOf('\0')>=0||path.indexOf('\n')>=0||path.indexOf('\r')>=0)
            throw new IllegalArgumentException("请输入一条有效的文件夹路径");
        String primary=StoragePaths.root("primary").getAbsolutePath().replace('\\','/');
        String volume,relative;
        if(path.equals("/sdcard")||path.startsWith("/sdcard/")){
            volume="primary";relative=path.substring(7);
        }else if(path.equals(primary)||path.startsWith(primary+"/")){
            volume="primary";relative=path.substring(primary.length());
        }else if(path.startsWith("/storage/")){
            String rest=path.substring(9);
            int slash=rest.indexOf('/');
            volume=slash<0?rest:rest.substring(0,slash);
            relative=slash<0?"":rest.substring(slash);
            if(volume.isEmpty()||".".equals(volume)||"..".equals(volume)||"emulated".equals(volume)||volume.indexOf('|')>=0||hasWildcard(volume))
                throw new IllegalArgumentException("请输入本机或存储卡的完整目录路径，存储卷须明确");
        }else throw new IllegalArgumentException("请输入 /storage/ 或 /sdcard/ 下的完整目录路径");
        requireDirectoryComponents(relative);
        return volume+"|"+(relative.replace("/","").isEmpty()?"":FolderUtils.normalize(relative));
    }

    static void chooseFolders(Activity activity,String original,boolean nested,
                              java.util.function.BooleanSupplier active,Consumer<String> selected,
                              Consumer<Dialog> register){
        FolderRulePicker.show(activity,original,nested,active,selected,register);
    }

    static String listInput(String field,String input){
        boolean numeric="tagCount".equals(field);
        if(input.startsWith("[")&&(numeric||input.substring(1).trim().startsWith("\""))){
            try{return new JSONArray(input).toString();}
            catch(JSONException invalid){if(numeric)throw new IllegalArgumentException("请输入数字列表，例如 0, 2, 5");}
        }
        JSONArray values=new JSONArray();
        for(String part:input.split(numeric?"[,，、\\s]+":"\\r?\\n")){
            String item=part.trim();
            if(item.isEmpty())continue;
            if(!numeric){values.put(item);continue;}
            try{
                long number=Long.parseLong(item);
                if(number<0)throw new NumberFormatException();
                values.put(number);
            }catch(NumberFormatException invalid){
                throw new IllegalArgumentException("标签数须为非负整数，例如 0, 2, 5");
            }
        }
        return values.toString();
    }

    static void chooseDate(Activity a,String op,String original,Consumer<String> selected){
        chooseDate(a,op,original,()->true,selected,dialog->{});
    }
    static void chooseDate(Activity a,String op,String original,java.util.function.BooleanSupplier active,
                           Consumer<String> selected,Consumer<Dialog> register){
        if(op.startsWith("last")){
            TagUi.input(a,SmartRule.opLabel(op),"数量（1–9999）",original,value->{if(active.getAsBoolean())selected.accept(value);});
            return;
        }
        LocalDate today=LocalDate.now();
        if(!"between".equals(op)){
            try{today=LocalDate.parse(original);}catch(Exception ignored){}
            DateTimePickerUi.calendar(a,today,active,date->selected.accept(date.toString()),register);
            return;
        }
        LocalDate[] range={today,today};
        try{
            JSONArray array=new JSONArray(original);
            for(int n=0;n<range.length;n++)range[n]=Instant.ofEpochMilli(array.getLong(n)).atZone(ZoneId.systemDefault()).toLocalDate();
        }catch(Exception ignored){}
        LinearLayout form=RuleControls.dialogForm(a);
        String[] labels={"开始日期 · ","结束日期 · "};
        AlertDialog dialog=new GalleryDialogBuilder(a).setTitle("日期范围（包含首尾两天）").setView(form)
                .setPositiveButton("应用",null).setNegativeButton("取消",null).create();
        for(int n=0;n<range.length;n++){
            int index=n;
            Button button=RuleControls.addAction(a,form,labels[index]+range[index]);
            button.setOnClickListener(v->DateTimePickerUi.calendar(a,range[index],
                    ()->active.getAsBoolean()&&dialog.isShowing(),date->{
                        range[index]=date;
                        button.setText(labels[index]+date);
                    },register));
        }
        register.accept(dialog);
        dialog.show();
        DateTimePickerUi.style(dialog,a);
        dialog.getButton(-1).setOnClickListener(v->{
            if(!active.getAsBoolean()){dialog.dismiss();return;}
            try{selected.accept(dateRange(range[0],range[1]));dialog.dismiss();}
            catch(IllegalArgumentException error){Ui.toast(a,error.getMessage());}
        });
    }
    static void chooseNumber(Activity a,String field,String op,String original,Consumer<String> selected){
        boolean range="between".equals(op);LinearLayout form=new LinearLayout(a);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(Ui.dp(a,20),0,Ui.dp(a,20),0);EditText low=new EditText(a),high=new EditText(a);for(EditText input:new EditText[]{low,high}){input.setSingleLine(true);input.setTextColor(a.getColor(R.color.text));input.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);}low.setHint(range?"下限":"数值");high.setHint("上限");form.addView(low);if(range)form.addView(high);long[] factors="size".equals(field)?new long[]{1,1024,1048576,1073741824}:"duration".equals(field)?new long[]{1,1000,60000}:new long[]{1};String[] labels="size".equals(field)?new String[]{"B","KB","MB","GB"}:"duration".equals(field)?new String[]{"毫秒","秒","分钟"}:new String[]{"megapixels".equals(field)?"MP":"数值"};
        SearchStyle ui=new SearchStyle(a);
        RuleChoice units=new RuleChoice(ui,labels);
        form.addView(units,new LinearLayout.LayoutParams(-1,-2));
        try{if(range){JSONArray values=new JSONArray(original);low.setText(values.getString(0));high.setText(values.getString(1));}else low.setText(original);}catch(Exception ignored){}
        AlertDialog dialog=new GalleryDialogBuilder(a).setTitle(SmartRule.fieldLabel(field)+" · "+SmartRule.opLabel(op)).setView(form).setPositiveButton("应用",null).setNegativeButton("取消",null).create();dialog.show();ui.dialog(dialog);dialog.getButton(-1).setOnClickListener(v->{try{selected.accept(numericValue(low.getText().toString(),high.getText().toString(),factors[units.getSelectedItemPosition()],range));dialog.dismiss();}catch(Exception e){low.setError(e.getMessage());}});
    }
    static void chooseFormats(Activity a,String original,java.util.function.BooleanSupplier active,Consumer<String> selected){
        chooseFormats(a,original,active,selected,dialog->{});
    }
    static void chooseFormats(Activity a,String original,java.util.function.BooleanSupplier active,Consumer<String> selected,Consumer<Dialog> register){
        TaskUi.load(a,"读取图片格式",()->{TreeSet<String> formats=new TreeSet<>(Arrays.asList("jpg","jpeg","png","webp","gif","bmp","heic","avif","mp4"));try(Cursor c=AppDatabase.get(a).getReadableDatabase().rawQuery("SELECT DISTINCT LOWER(extension) FROM media WHERE extension<>''",null)){while(c.moveToNext())formats.add(c.getString(0));}return formats;},formats->{if(!active.getAsBoolean())return;Set<String> checked=new HashSet<>();try{JSONArray array=new JSONArray(original);for(int i=0;i<array.length();i++)checked.add(array.getString(i).replaceFirst("^\\.","").toLowerCase(Locale.ROOT));}catch(Exception ignored){if(!original.isEmpty())checked.add(original.replaceFirst("^\\.","").toLowerCase(Locale.ROOT));}formats.addAll(checked);String[] keys=formats.toArray(new String[0]),labels=new String[keys.length];for(int n=0;n<keys.length;n++)labels[n]=keys[n].toUpperCase(Locale.ROOT);
            ListView list=new ListView(a);list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);list.setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_list_item_multiple_choice,labels));for(int n=0;n<keys.length;n++)list.setItemChecked(n,checked.contains(keys[n]));RulePage dialog=new RulePage(a,"选择扩展名",list);register.accept(dialog);dialog.show();dialog.confirm.setOnClickListener(v->{if(!active.getAsBoolean()){dialog.dismiss();return;}JSONArray result=new JSONArray();for(int n=0;n<keys.length;n++)if(list.isItemChecked(n))result.put(keys[n]);if(result.length()==0){Ui.toast(a,"请选择扩展名");return;}selected.accept(result.toString());dialog.dismiss();});
        });
    }
}
