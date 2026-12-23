package com.animeshelf.app.security;

import android.app.AlertDialog;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.DisplayOptions;
import com.animeshelf.app.TagUi;
import com.animeshelf.app.Ui;

/** Authorization for the app-lock controls on the settings page. */
public final class AppLockSettings {
    private final BaseGalleryActivity activity;
    private final Runnable changed;
    private CancellationSignal prompt;
    private AlertDialog pinDialog;
    private volatile int session;

    public AppLockSettings(BaseGalleryActivity activity,Runnable changed) {
        this.activity=activity;
        this.changed=changed;
    }

    public void stop() {
        session++;
        if(prompt!=null){prompt.cancel();prompt=null;}
        if(pinDialog!=null)pinDialog.dismiss();
        activity.themePrivacyPrompt(false);
    }

    public void toggle() {
        if(!AppLockManager.isEnabled(activity)){pinForm(false,false);return;}
        if(AppLockManager.remainingCooldownMs()>0){Ui.toast(activity,AppLockManager.cooldownMessage());return;}
        if(AppLockManager.isBiometricEnabled(activity)&&AppLockManager.canUseBiometric(activity)) {
            biometricDisable();
        } else pinForm(true,true);
    }

    public void changePin() { if(AppLockManager.isEnabled(activity))pinForm(true,false); }

    private void biometricDisable() {
        if(prompt!=null)return;
        CancellationSignal signal=new CancellationSignal();
        prompt=signal;
        activity.themePrivacyPrompt(true);
        int request=session;
        Runnable fallback=()->{
            if(prompt!=signal||request!=session)return;
            prompt=null;
            signal.cancel();
            pinForm(true,true);
        };
        try {
            BiometricPrompt.Builder builder=new BiometricPrompt.Builder(activity).setTitle("关闭应用锁")
                    .setSubtitle("使用生物识别验证身份")
                    .setNegativeButton("改用 PIN 码",activity.getMainExecutor(),(dialog,which)->fallback.run());
            if(Build.VERSION.SDK_INT>=30)builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG|BiometricManager.Authenticators.BIOMETRIC_WEAK);
            builder.build().authenticate(signal,activity.getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult ignored){
                    if(prompt!=signal||request!=session||!active())return;
                    AppLockManager.PIN_WORKER.execute(()->{
                        if(request!=session)return;
                        String error=null;
                        try {
                            if(AppLockManager.remainingCooldownMs()>0)error=AppLockManager.cooldownMessage();
                            else AppLockManager.disable(activity);
                        } catch(RuntimeException failure){error=failure.getMessage();}
                        String result=error;
                        activity.runOnUiThread(()->{
                            if(prompt==signal){prompt=null;activity.themePrivacyPrompt(false);}
                            if(!active())return;
                            if(result==null)success("已关闭应用锁");else Ui.toast(activity,result);
                        });
                    });
                }

                @Override public void onAuthenticationError(int errorCode,CharSequence error){
                    if(prompt!=signal||request!=session||!active())return;
                    if(errorCode==BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                            ||errorCode==BiometricPrompt.BIOMETRIC_ERROR_CANCELED){
                        prompt=null;
                        activity.themePrivacyPrompt(false);
                    }
                    else fallback.run();
                }
            });
        }catch(RuntimeException unavailable){fallback.run();}
    }

    private void pinForm(boolean verify,boolean disable) {
        if(!active()||pinDialog!=null)return;
        String title=disable?"关闭应用锁":verify?"修改 PIN 码":"开启应用锁";
        LinearLayout form=TagUi.column(activity);
        int pad=Ui.dp(activity,20);
        form.setPadding(pad,Ui.dp(activity,8),pad,0);
        EditText old=verify?AppLockActivity.numericField(activity,"当前 PIN 码"):null;
        if(old!=null)form.addView(old);
        EditText newPin=disable?null:AppLockActivity.numericField(activity,"设置 4–8 位数字 PIN 码");
        EditText repeat=disable?null:AppLockActivity.numericField(activity,"再次输入 PIN 码");
        if(newPin!=null){form.addView(newPin);form.addView(repeat);}
        TextView feedback=Ui.muted(activity,"");
        form.addView(feedback);
        activity.themePrivacyPrompt(true);
        AlertDialog dialog=DisplayOptions.plain(new com.animeshelf.app.GalleryDialogBuilder(activity).setTitle(title).setView(form)
                .setPositiveButton(disable?"关闭":"保存",null).setNegativeButton("取消",null).show());
        pinDialog=dialog;
        android.widget.Button submit=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Runnable tick=new Runnable(){
            @Override public void run(){
                if(!dialog.isShowing())return;
                long remaining=verify?AppLockManager.remainingCooldownMs():0;
                submit.setEnabled(remaining==0);
                if(remaining>0){
                    feedback.setText(AppLockManager.cooldownMessage());
                    feedback.postDelayed(this,Math.min(remaining,1000));
                }else if(feedback.getText().toString().startsWith("尝试次数过多"))feedback.setText("");
            }
        };
        java.util.concurrent.atomic.AtomicBoolean showing=new java.util.concurrent.atomic.AtomicBoolean(true);
        dialog.setOnDismissListener(ignored->{
            if(pinDialog==dialog){pinDialog=null;activity.themePrivacyPrompt(false);}
            showing.set(false);
            feedback.removeCallbacks(tick);
        });
        tick.run();
        submit.setOnClickListener(v->{
            if(verify&&AppLockManager.remainingCooldownMs()>0){tick.run();return;}
            String current=old==null?null:old.getText().toString();
            String next=newPin==null?null:newPin.getText().toString();
            try{
                if(verify)AppLockManager.validatePinFormat(current);
                if(!disable){
                    AppLockManager.validatePinFormat(next);
                    if(!next.contentEquals(repeat.getText())){feedback.setText("两次输入的 PIN 码不一致");return;}
                }
            }catch(IllegalArgumentException invalid){feedback.setText(invalid.getMessage());return;}
            if(old!=null)old.setText("");
            submit.setEnabled(false);
            feedback.setText("正在验证…");
            int request=session;
            AppLockManager.PIN_WORKER.execute(()->{
                String error=null;
                if(!showing.get()||request!=session)return;
                try{
                    if(verify&&!AppLockManager.checkPin(activity,current)){
                        error=AppLockManager.remainingCooldownMs()>0?AppLockManager.cooldownMessage():"当前 PIN 码不正确";
                    }else if(showing.get()&&request==session){
                        if(disable)AppLockManager.disable(activity);
                        else {
                            AppLockManager.enablePin(activity,next);
                            if(request!=session)AppLockManager.lockNow();
                        }
                    }
                }catch(RuntimeException failure){error=failure.getMessage();}
                String result=error;
                activity.runOnUiThread(()->{
                    if(!dialog.isShowing()||!active()||request!=session)return;
                    if(result!=null){feedback.setText(result);tick.run();return;}
                    dialog.dismiss();
                    success(disable?"已关闭应用锁":verify?"PIN 码已更新":"已开启应用锁");
                });
            });
        });
    }

    private boolean active(){return !activity.isFinishing()&&!activity.isDestroyed();}

    private void success(String message) {
        activity.refreshScreenProtection();
        changed.run();
        Ui.toast(activity,message);
    }
}
