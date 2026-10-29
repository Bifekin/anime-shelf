package com.animeshelf.app;
import android.app.*;
import android.Manifest;

final class GpsMetadataUi {
    static final int REQUEST=537;
    static void read(Activity a){if(GpsPresence.allowed(a)){ScanService.beginGps(a);Ui.toast(a,"已开始读取 GPS 有无状态");return;}
        new AlertDialog.Builder(a).setTitle("读取照片的 GPS 信息")
            .setMessage("用于判断文件是否带有 GPS 信息，只保存有无状态，坐标不入库。需要系统允许读取原始位置元数据；未允许或来源不支持时保持未知。")
            .setPositiveButton("继续",(dialog,n)->a.requestPermissions(new String[]{Manifest.permission.ACCESS_MEDIA_LOCATION},REQUEST)).setNegativeButton("取消",null).show();
    }
}
