package com.animeshelf.app;
import android.os.Environment;
import java.io.File;
/** Primary is relative to the Android user running this process, never user 0. */
public final class StoragePaths {
 public static File root(String volume){return "primary".equalsIgnoreCase(volume)||"external_primary".equalsIgnoreCase(volume)?Environment.getExternalStorageDirectory():new File("/storage",volume);}
 public static String media(String volume,String relative,String name){return new File(new File(root(volume),relative==null?"":relative),name).getAbsolutePath();}
 static String relativeDirectory(String volume,File directory){String base=root(volume).getAbsolutePath(),path=directory.getAbsolutePath();if(path.equals(base))return "";return path.startsWith(base+File.separator)?path.substring(base.length()+1).replace('\\','/')+"/":path.replace('\\','/')+"/";}
}
