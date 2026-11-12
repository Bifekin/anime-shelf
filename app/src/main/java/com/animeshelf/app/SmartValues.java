package com.animeshelf.app;

import android.app.*;
import android.content.DialogInterface;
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
        if(paths.isEmpty()||paths.size()>200)throw new IllegalArgumentException("请选择 1–200 个文件夹");
        try{JSONArray array=new JSONArray();for(String path:new LinkedHashSet<>(paths)){if(path==null||path.trim().isEmpty()||path.length()>4096)throw new IllegalArgumentException("文件夹路径无效");array.put(path);}return new JSONObject().put("paths",array).put("descendants",descendants).toString();}catch(JSONException e){throw new IllegalArgumentException("文件夹范围无效",e);}
    }
    static LinkedHashSet<String> paths(String value){
        try{JSONObject object=new JSONObject(value);JSONArray array=object.getJSONArray("paths");LinkedHashSet<String> paths=new LinkedHashSet<>();for(int n=0;n<array.length();n++){Object item=array.get(n);if(!(item instanceof String))throw new IllegalArgumentException("文件夹路径无效");paths.add((String)item);}folders(paths,object.getBoolean("descendants"));return paths;}catch(JSONException e){throw new IllegalArgumentException("请选择文件夹范围",e);}
    }
    static boolean descendants(String value){try{return new JSONObject(value).getBoolean("descendants");}catch(Exception e){return false;}}
    static SmartRule.Sql folderSql(String value,boolean exclude){
        List<String> args=new ArrayList<>(),clauses=new ArrayList<>();boolean descendants=descendants(value);
        for(String path:paths(value)){int separator=path.indexOf('|');String volume=separator<0?null:path.substring(0,separator),folder=separator<0?path:path.substring(separator+1);String clause="(";
            if(volume!=null){clause+="m.volume=? COLLATE NOCASE AND ";args.add(volume);}if(folder.isEmpty()){clauses.add(clause+(descendants?"1=1":"COALESCE(m.relative_path,'')=''")+")");continue;}clause+="(m.folder_key=?";args.add(folder);
            if(descendants){clause+=" OR instr(m.folder_key,?)=1";args.add(folder.isEmpty()?"":folder+"/");}clauses.add(clause+"))");
        }return new SmartRule.Sql((exclude?"NOT ":"")+"("+String.join(" OR ",clauses)+")",args);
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
            if("folder".equals(c.field)){List<String> names=new ArrayList<>();for(String path:paths(v))names.add(folderLabel(path));return String.join("、",names)+(descendants(v)?"（含子目录）":"（仅此目录）");}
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
    static void chooseFolders(Activity a,String original,java.util.function.BooleanSupplier active,Consumer<String> selected){chooseFolders(a,original,active,selected,dialog->{});}
    static String folderLabel(String key){int split=key.indexOf('|');if(split<0)return key;String volume=key.substring(0,split),path=key.substring(split+1);return StoragePaths.root(volume).getAbsolutePath()+(path.isEmpty()?"":"/"+path);}
    static String folderKey(String input){String path=input.trim().replace('\\','/');String volume,relative;if(path.equals("/sdcard")||path.startsWith("/sdcard/")){volume="primary";relative=path.substring(7);}else if(path.equals(StoragePaths.root("primary").getAbsolutePath().replace('\\','/'))||path.startsWith(StoragePaths.root("primary").getAbsolutePath().replace('\\','/')+"/")){volume="primary";relative=path.substring(StoragePaths.root("primary").getAbsolutePath().replace('\\','/').length());}else if(path.startsWith("/storage/")){String rest=path.substring(9);int slash=rest.indexOf('/');volume=slash<0?rest:rest.substring(0,slash);relative=slash<0?"":rest.substring(slash);if(volume.isEmpty()||".".equals(volume)||"..".equals(volume)||"emulated".equals(volume))throw new IllegalArgumentException("请输入本机或存储卡的完整目录路径");}else throw new IllegalArgumentException("请输入 /storage/ 或 /sdcard/ 下的完整目录路径");
        if(path.length()>4096||path.indexOf('*')>=0||path.indexOf('?')>=0||path.indexOf('\n')>=0||path.indexOf('\r')>=0)throw new IllegalArgumentException("请选择明确目录，是否包含子目录由复选项控制");for(String component:relative.split("/"))if("..".equals(component)||".".equals(component))throw new IllegalArgumentException("目录不能包含 . 或 ..");return volume+"|"+(relative.replace("/","").isEmpty()?"":FolderUtils.normalize(relative));
    }
    static void chooseFolders(Activity a,String original,java.util.function.BooleanSupplier active,Consumer<String> selected,Consumer<android.app.Dialog> register){
        TaskUi.load(a,"读取文件夹",()->AppDatabase.get(a).getFolderTree(),roots->{if(!active.getAsBoolean())return;LinkedHashMap<String,String> choices=new LinkedHashMap<>();flatten(roots,choices);LinkedHashSet<String> checked=new LinkedHashSet<>();try{checked.addAll(paths(original));}catch(Exception ignored){}for(String path:checked)choices.putIfAbsent(path,folderLabel(path));
            LinearLayout body=TagUi.column(a);body.setPadding(Ui.dp(a,8),0,Ui.dp(a,8),0);LinearLayout entry=new LinearLayout(a);EditText path=new EditText(a);path.setSingleLine(true);path.setTextSize(14);path.setHint("添加文件夹完整路径");entry.addView(path,new LinearLayout.LayoutParams(0,Ui.dp(a,48),1));android.widget.ImageButton add=ToolbarIcons.button(a,"add","添加文件夹路径",()->{});entry.addView(add);body.addView(entry);CheckBox include=new CheckBox(a);include.setText("包含所选文件夹的子目录");include.setChecked(original.isEmpty()||descendants(original));include.setTextColor(a.getColor(R.color.text));body.addView(include);
            List<String> keys=new ArrayList<>(choices.keySet()),labels=new ArrayList<>();for(String key:keys)labels.add(folderLabel(key));ListView list=new ListView(a);list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);android.widget.ArrayAdapter<String> adapter=new android.widget.ArrayAdapter<>(a,android.R.layout.simple_list_item_multiple_choice,labels);list.setAdapter(adapter);body.addView(list,new LinearLayout.LayoutParams(-1,0,1));Runnable render=()->{adapter.notifyDataSetChanged();for(int n=0;n<keys.size();n++)list.setItemChecked(n,checked.contains(keys.get(n)));};render.run();list.setOnItemClickListener((p,v,n,id)->{String key=keys.get(n);if(list.isItemChecked(n))checked.add(key);else checked.remove(key);});add.setOnClickListener(v->{try{String key=folderKey(path.getText().toString());if(!keys.contains(key)){keys.add(key);labels.add(folderLabel(key));}checked.add(key);path.setText("");render.run();}catch(Exception e){path.setError(e.getMessage());}});
            RulePage page=new RulePage(a,"选择文件夹",body);register.accept(page);page.getButton(-1).setOnClickListener(v->{if(!active.getAsBoolean()){page.cancel();return;}try{selected.accept(folders(new ArrayList<>(checked),include.isChecked()));page.dismiss();}catch(Exception e){Ui.toast(a,e.getMessage());}});page.show();
        });
    }
    static void flatten(List<Models.FolderNode> nodes,Map<String,String> out){for(Models.FolderNode n:nodes){out.put(n.path,n.path.replace('|',':'));flatten(n.children,out);}}
    static void chooseDate(Activity a,String op,String original,Consumer<String> selected){chooseDate(a,op,original,()->true,selected,dialog->{});}
    static void calendar(Activity a,LocalDate seed,java.util.function.BooleanSupplier active,Consumer<LocalDate> selected,Consumer<Dialog> register){
        DatePickerDialog dialog=new DatePickerDialog(a,(p,y,m,d)->{if(active.getAsBoolean())selected.accept(LocalDate.of(y,m+1,d));},seed.getYear(),seed.getMonthValue()-1,seed.getDayOfMonth());
        register.accept(dialog);
        dialog.show();
        DisplayOptions.plain(dialog);
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(a.getColor(R.color.dialog_action));
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setTextColor(a.getColor(R.color.dialog_action));
    }
    static void chooseDate(Activity a,String op,String original,java.util.function.BooleanSupplier active,Consumer<String> selected,Consumer<Dialog> register){
        if(op.startsWith("last")){TagUi.input(a,SmartRule.opLabel(op),"数量（1–9999）",original,value->{if(active.getAsBoolean())selected.accept(value);});return;}
        LocalDate today=LocalDate.now();if(!"between".equals(op)){try{today=LocalDate.parse(original);}catch(Exception ignored){}calendar(a,today,active,date->selected.accept(date.toString()),register);return;}
        LocalDate[] range={today,today};try{JSONArray array=new JSONArray(original);for(int n=0;n<2;n++)range[n]=Instant.ofEpochMilli(array.getLong(n)).atZone(ZoneId.systemDefault()).toLocalDate();}catch(Exception ignored){}
        LinearLayout form=new LinearLayout(a);form.setOrientation(LinearLayout.VERTICAL);Button from=Ui.button(a,"开始日期 · "+range[0]),to=Ui.button(a,"结束日期 · "+range[1]);form.addView(from);form.addView(to);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle("日期范围（包含首尾两天）").setView(form).setPositiveButton("应用",null).setNegativeButton("取消",null).create();register.accept(dialog);Button[] buttons={from,to};for(int n=0;n<2;n++){int index=n;buttons[n].setOnClickListener(v->calendar(a,range[index],()->active.getAsBoolean()&&dialog.isShowing(),date->{range[index]=date;buttons[index].setText((index==0?"开始日期 · ":"结束日期 · ")+date);},register));}
        dialog.show();dialog.getButton(-1).setOnClickListener(v->{if(!active.getAsBoolean()){dialog.dismiss();return;}try{selected.accept(dateRange(range[0],range[1]));dialog.dismiss();}catch(Exception e){Ui.toast(a,e.getMessage());}});
    }
    static void chooseNumber(Activity a,String field,String op,String original,Consumer<String> selected){
        boolean range="between".equals(op);LinearLayout form=new LinearLayout(a);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(Ui.dp(a,20),0,Ui.dp(a,20),0);EditText low=new EditText(a),high=new EditText(a);for(EditText input:new EditText[]{low,high}){input.setSingleLine(true);input.setTextColor(a.getColor(R.color.text));input.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);}low.setHint(range?"下限":"数值");high.setHint("上限");form.addView(low);if(range)form.addView(high);Spinner units=new Spinner(a);long[] factors="size".equals(field)?new long[]{1,1024,1048576,1073741824}:"duration".equals(field)?new long[]{1,1000,60000}:new long[]{1};String[] labels="size".equals(field)?new String[]{"B","KB","MB","GB"}:"duration".equals(field)?new String[]{"毫秒","秒","分钟"}:new String[]{"megapixels".equals(field)?"MP":"数值"};units.setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_spinner_dropdown_item,labels));form.addView(units);
        try{if(range){JSONArray values=new JSONArray(original);low.setText(values.getString(0));high.setText(values.getString(1));}else low.setText(original);}catch(Exception ignored){}
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle(SmartRule.fieldLabel(field)+" · "+SmartRule.opLabel(op)).setView(form).setPositiveButton("应用",null).setNegativeButton("取消",null).create();dialog.show();dialog.getButton(-1).setOnClickListener(v->{try{selected.accept(numericValue(low.getText().toString(),high.getText().toString(),factors[units.getSelectedItemPosition()],range));dialog.dismiss();}catch(Exception e){low.setError(e.getMessage());}});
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
