package com.animeshelf.app.security;

import android.app.Activity;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.R;
import com.animeshelf.app.SettingsUi;
import com.animeshelf.app.Ui;

/** Full-screen privacy unlock screen for App Lock. */
public final class AppLockActivity extends BaseGalleryActivity {
    public EditText pinInput;
    public TextView feedback;
    public Button unlockButton;
    public Button biometricButton;
    private CancellationSignal biometricCancel;
    private boolean biometricAutoPrompted;
    private int pinRequest;
    private final Runnable cooldownTick = this::updateCooldown;

    public static void launch(Activity host) {
        if (host == null || host instanceof AppLockActivity || host.isFinishing()) return;
        Intent intent = new Intent(host, AppLockActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        host.startActivity(intent);
    }

    @Override
    protected boolean allowsAutoScan() {
        return false;
    }

    @Override
    protected void onCreate(Bundle saved) {
        Ui.prepare(this);
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);

        if (!AppLockManager.isEnabled(this)) {
            AppLockManager.markUnlocked();
            finish();
            return;
        }

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        page.setBackgroundColor(getColor(R.color.ink));
        int pad = Ui.dp(this, 24);
        page.setPadding(pad, Ui.dp(this, 64), pad, pad);

        TextView title = new TextView(this);
        title.setText("次元相册已锁定");
        title.setTextSize(22);
        title.setTextColor(getColor(R.color.text));
        title.setGravity(Gravity.CENTER);
        page.addView(title);

        TextView subtitle = Ui.muted(this, "输入应用锁 PIN 码或验证生物识别后继续浏览");
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 24));
        page.addView(subtitle);

        pinInput = new EditText(this);
        pinInput.setHint("4–8 位数字 PIN 码");
        pinInput.setTextColor(getColor(R.color.text));
        pinInput.setHintTextColor(getColor(R.color.muted));
        pinInput.setGravity(Gravity.CENTER);
        pinInput.setSingleLine(true);
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pinInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(Ui.dp(this, 220), Ui.dp(this, 48));
        page.addView(pinInput, inputLp);

        feedback = new TextView(this);
        feedback.setTextSize(13);
        feedback.setTextColor(getColor(R.color.accent));
        feedback.setGravity(Gravity.CENTER);
        feedback.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 16));
        page.addView(feedback);

        unlockButton = Ui.button(this, "解锁");
        unlockButton.setOnClickListener(v -> submitPin());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(Ui.dp(this, 220), Ui.dp(this, 44));
        page.addView(unlockButton, btnLp);

        biometricButton = new Button(this);
        biometricButton.setText("使用生物识别解锁");
        biometricButton.setAllCaps(false);
        biometricButton.setTextColor(getColor(R.color.accent));
        biometricButton.setBackgroundColor(getColor(R.color.surface));
        biometricButton.setOnClickListener(v -> startBiometricPrompt());
        boolean showBio = AppLockManager.isBiometricEnabled(this) && AppLockManager.canUseBiometric(this);
        biometricButton.setVisibility(showBio ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams bioLp = new LinearLayout.LayoutParams(Ui.dp(this, 220), Ui.dp(this, 44));
        bioLp.topMargin = Ui.dp(this, 12);
        page.addView(biometricButton, bioLp);

        setContentView(page);
        SettingsUi.chrome(this, page);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!AppLockManager.isEnabled(this)) {
            AppLockManager.markUnlocked();
            finish();
            return;
        }
        updateCooldown();
        if (!biometricAutoPrompted
                && AppLockManager.isBiometricEnabled(this)
                && AppLockManager.canUseBiometric(this)) {
            biometricAutoPrompted = true;
            startBiometricPrompt();
        }
    }

    @Override
    protected void onPause() {
        pinRequest++;
        if (feedback != null) feedback.removeCallbacks(cooldownTick);
        if (biometricCancel != null) {
            biometricCancel.cancel();
            biometricCancel = null;
        }
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        moveTaskToBack(true);
    }

    public void submitPin() {
        if (!unlockButton.isEnabled() || AppLockManager.remainingCooldownMs()>0) {
            updateCooldown();
            return;
        }
        String pin=pinInput.getText().toString().trim();
        try { AppLockManager.validatePinFormat(pin); }
        catch(IllegalArgumentException invalid) { feedback.setText(invalid.getMessage()); return; }
        pinInput.setText("");
        unlockButton.setEnabled(false);
        biometricButton.setEnabled(false);
        feedback.setText("正在验证…");
        int request=++pinRequest;
        AppLockManager.PIN_WORKER.execute(() -> {
            boolean matched;
            try { matched=AppLockManager.checkPin(this,pin); }
            catch(RuntimeException error) { matched=false; }
            boolean success=matched;
            runOnUiThread(() -> {
                if(isFinishing() || isDestroyed() || pinRequest!=request)return;
                if(success){AppLockManager.markUnlocked();finish();return;}
                feedback.setText("PIN 码不正确，请重试");
                updateCooldown();
            });
        });
    }

    private void updateCooldown() {
        if (feedback==null) return;
        feedback.removeCallbacks(cooldownTick);
        long remaining=AppLockManager.remainingCooldownMs();
        unlockButton.setEnabled(remaining==0);
        biometricButton.setEnabled(true);
        if(remaining>0) {
            feedback.setText(AppLockManager.cooldownMessage());
            feedback.postDelayed(cooldownTick,Math.min(remaining,1000));
        } else if(feedback.getText().toString().startsWith("尝试次数过多")) feedback.setText("");
    }

    private void startBiometricPrompt() {
        if (!AppLockManager.canUseBiometric(this)) return;
        if (biometricCancel != null) biometricCancel.cancel();
        biometricCancel = new CancellationSignal();
        BiometricPrompt.Builder builder = new BiometricPrompt.Builder(this)
                .setTitle("解锁次元相册")
                .setSubtitle("验证身份以继续访问图库")
                .setNegativeButton("使用 PIN 码", getMainExecutor(), (d, w) -> {});
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG | BiometricManager.Authenticators.BIOMETRIC_WEAK);
        }
        builder.build().authenticate(biometricCancel, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
            @Override
            public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                if (isFinishing() || isDestroyed()) return;
                AppLockManager.markUnlocked();
                finish();
            }

            @Override
            public void onAuthenticationError(int errorCode, CharSequence errString) {
                if (isFinishing() || isDestroyed()) return;
                if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                        && errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED) {
                    feedback.setText(errString != null ? errString.toString() : "生物识别验证失败");
                }
            }
        });
    }

    static EditText numericField(Activity activity, String hint) {
        EditText input = new EditText(activity);
        input.setHint(hint);
        input.setSingleLine(true);
        input.setTextColor(activity.getColor(R.color.text));
        input.setHintTextColor(activity.getColor(R.color.muted));
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        return input;
    }
}
