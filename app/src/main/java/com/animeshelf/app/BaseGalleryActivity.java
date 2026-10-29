package com.animeshelf.app;
import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;

/** Apply resource configuration before Activity creation can touch theme resources. */
public abstract class BaseGalleryActivity extends Activity {
    private String appliedTheme;
    private boolean filesRegistered;
    private final android.content.BroadcastReceiver filesReceiver=new android.content.BroadcastReceiver(){@Override public void onReceive(Context context,android.content.Intent intent){if(!isFinishing()&&!isDestroyed())onFilesChanged();}};
    protected void onFilesChanged(){}
    @Override protected void onStart(){super.onStart();android.content.IntentFilter filter=new android.content.IntentFilter(getPackageName()+".FILES_CHANGED");if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(filesReceiver,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(filesReceiver,filter);filesRegistered=true;}
    @Override protected void onStop(){if(filesRegistered){unregisterReceiver(filesReceiver);filesRegistered=false;}super.onStop();}
    @Override protected void attachBaseContext(Context base){
        Configuration configuration=new Configuration(base.getResources().getConfiguration());
        String mode=base.getSharedPreferences("display",0).getString("theme","dark");
        appliedTheme=mode;
        int night=configuration.uiMode&Configuration.UI_MODE_NIGHT_MASK;
        if(this instanceof ViewerActivity||"dark".equals(mode))night=Configuration.UI_MODE_NIGHT_YES;
        else if("light".equals(mode))night=Configuration.UI_MODE_NIGHT_NO;
        configuration.uiMode=(configuration.uiMode&~Configuration.UI_MODE_NIGHT_MASK)|night;
        super.attachBaseContext(base.createConfigurationContext(configuration));
    }
    @Override protected void onResume(){
        super.onResume();String mode=getSharedPreferences("display",0).getString("theme","dark");
        if(!(this instanceof ViewerActivity)&&!java.util.Objects.equals(appliedTheme,mode)&&!isFinishing()){appliedTheme=mode;recreate();}
    }
}
