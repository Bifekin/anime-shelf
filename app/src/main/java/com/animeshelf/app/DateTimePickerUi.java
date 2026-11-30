package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.TimePicker;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

final class DateTimePickerUi {
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HH:mm:ss",Locale.ROOT);

    static void calendar(Activity activity,LocalDate seed,BooleanSupplier active,Consumer<LocalDate> selected,
                         Consumer<Dialog> register){
        DatePickerDialog dialog=new DatePickerDialog(activity,(picker,year,month,day)->{
            if(active.getAsBoolean())selected.accept(LocalDate.of(year,month+1,day));
        },seed.getYear(),seed.getMonthValue()-1,seed.getDayOfMonth());
        register.accept(dialog);
        dialog.show();
        style(dialog,activity);
    }

    static void modifiedTime(Activity activity,String name,long timestamp,LongConsumer saved){
        ZoneId zone=ZoneId.systemDefault();
        ZonedDateTime seed=timestamp>0?Instant.ofEpochMilli(timestamp).atZone(zone):ZonedDateTime.now(zone);
        LocalDate[] date={seed.toLocalDate()};
        LocalTime[] time={seed.toLocalTime().withNano(0)};
        LinearLayout body=RuleControls.dialogForm(activity);
        Button day=RuleControls.addAction(activity,body,"日期 · "+date[0]);
        Button clock=RuleControls.addAction(activity,body,"时间 · "+CLOCK.format(time[0]));
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("修改最近修改时间").setMessage(name)
                .setView(body).setPositiveButton("保存",null).setNegativeButton("取消",null).create();
        day.setOnClickListener(v->calendar(activity,date[0],dialog::isShowing,value->{
            date[0]=value;
            day.setText("日期 · "+value);
        },child->{}));
        clock.setOnClickListener(v->clock(activity,time[0],value->{
            if(!dialog.isShowing())return;
            time[0]=value;
            clock.setText("时间 · "+CLOCK.format(value));
        }));
        dialog.show();
        style(dialog,activity);
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            LocalDateTime local=date[0].atTime(time[0]);
            List<ZoneOffset> offsets=zone.getRules().getValidOffsets(local);
            if(offsets.isEmpty()){
                Ui.toast(activity,"设备时区在这个时刻跳时，请选择其他时间");
                return;
            }
            ZoneOffset offset=offsets.contains(seed.getOffset())?seed.getOffset():offsets.get(0);
            long result=local.toInstant(offset).toEpochMilli();
            if(result<=0){
                Ui.toast(activity,"文件修改时间须晚于 1970-01-01 00:00:00 UTC");
                return;
            }
            dialog.dismiss();
            saved.accept(result);
        });
    }

    private static void clock(Activity activity,LocalTime seed,Consumer<LocalTime> selected){
        LinearLayout body=RuleControls.dialogForm(activity);
        TimePicker clock=new TimePicker(activity);
        clock.setIs24HourView(true);
        clock.setHour(seed.getHour());
        clock.setMinute(seed.getMinute());
        body.addView(clock,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout detail=new LinearLayout(activity);
        detail.setGravity(Gravity.CENTER_VERTICAL|Gravity.CENTER_HORIZONTAL);
        detail.addView(Ui.title(activity,"秒",15));
        NumberPicker seconds=new NumberPicker(activity);
        seconds.setMinValue(0);
        seconds.setMaxValue(59);
        seconds.setFormatter(value->String.format(Locale.ROOT,"%02d",value));
        seconds.setValue(seed.getSecond());
        seconds.setContentDescription("秒");
        detail.addView(seconds,new LinearLayout.LayoutParams(Ui.dp(activity,64),Ui.dp(activity,86)));
        body.addView(detail);
        ScrollView scroll=new ScrollView(activity);
        scroll.addView(body);
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("选择时间").setView(scroll)
                .setPositiveButton("应用",(d,which)->{
                    clock.clearFocus();
                    seconds.clearFocus();
                    selected.accept(LocalTime.of(clock.getHour(),clock.getMinute(),seconds.getValue()));
                }).setNegativeButton("取消",null).show();
        style(dialog,activity);
    }

    static void style(AlertDialog dialog,Activity activity){
        DisplayOptions.plain(dialog);
        for(int action:new int[]{DialogInterface.BUTTON_POSITIVE,DialogInterface.BUTTON_NEGATIVE})
            dialog.getButton(action).setTextColor(activity.getColor(R.color.dialog_action));
    }
}
