package com.animeshelf.app.security;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import com.animeshelf.app.BaseGalleryActivity;
import com.animeshelf.app.DisplayOptions;
import com.animeshelf.app.R;
import com.animeshelf.app.SettingsUi;
import com.animeshelf.app.TagUi;
import com.animeshelf.app.Ui;

/** Full-screen privacy unlock screen & settings dialog for App Lock. */
public final class AppLockActivity extends BaseGalleryActivity {
    public EditText pinInput;
    public TextView feedback;
    public Button unlockButton;
    public Button biometricButton;
    private CancellationSignal biometricCancel;
    private boolean biometricAutoPrompted;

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
        if (!biometricAutoPrompted
                && AppLockManager.isBiometricEnabled(this)
                && AppLockManager.canUseBiometric(this)) {
            biometricAutoPrompted = true;
            startBiometricPrompt();
        }
    }

    @Override
    protected void onPause() {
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
        long cooldown = AppLockManager.remainingCooldownMs();
        if (cooldown > 0L) {
            long sec = (cooldown + 999L) / 1000L;
            feedback.setText("尝试次数过多，请 " + sec + " 秒后重试");
            return;
        }
        String pin = pinInput.getText() == null ? "" : pinInput.getText().toString().trim();
        if (AppLockManager.verifyPin(this, pin)) {
            pinInput.setText("");
            finish();
            return;
        }
        pinInput.setText("");
        long nextCooldown = AppLockManager.remainingCooldownMs();
        if (nextCooldown > 0L) {
            feedback.setText("错误次数过多，已暂停验证 " + ((nextCooldown + 999L) / 1000L) + " 秒");
        } else {
            feedback.setText("PIN 码不正确，请重试");
        }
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

    public static void showSettingsDialog(Activity activity) {
        boolean enabled = AppLockManager.isEnabled(activity);
        LinearLayout form = TagUi.column(activity);
        int pad = Ui.dp(activity, 20);
        form.setPadding(pad, Ui.dp(activity, 8), pad, 0);

        TextView stateNote = Ui.muted(activity, enabled
                ? "应用锁已开启。修改 PIN 码或关闭应用锁时需先验证当前 PIN。"
                : "设置 4–8 位数字 PIN 码保护整个图库，可配合生物识别快速解锁。");
        form.addView(stateNote);

        EditText currentPin = null;
        if (enabled) {
            currentPin = numericField(activity, "当前 PIN 码");
            form.addView(currentPin);
        }

        EditText newPin = numericField(activity, enabled ? "新 PIN 码（留空则保持不变）" : "设置 4–8 位数字 PIN 码");
        EditText confirmPin = numericField(activity, enabled ? "确认新 PIN 码" : "再次输入 PIN 码");
        form.addView(newPin);
        form.addView(confirmPin);

        CheckBox biometric = new CheckBox(activity);
        biometric.setText("允许生物识别解锁");
        biometric.setTextColor(activity.getColor(R.color.text));
        boolean canBio = AppLockManager.canUseBiometric(activity);
        biometric.setEnabled(canBio);
        biometric.setChecked(canBio && AppLockManager.isBiometricEnabled(activity));
        if (!canBio) biometric.setText("允许生物识别解锁（设备未录入）");
        form.addView(biometric);

        CheckBox secureScreen = new CheckBox(activity);
        secureScreen.setText("防截屏与后台缩略图遮罩");
        secureScreen.setTextColor(activity.getColor(R.color.text));
        secureScreen.setChecked(AppLockManager.isSecureScreenEnabled(activity));
        form.addView(secureScreen);

        TextView timeoutLabel = Ui.muted(activity, "自动锁定延迟");
        timeoutLabel.setPadding(0, Ui.dp(activity, 8), 0, Ui.dp(activity, 4));
        form.addView(timeoutLabel);
        Spinner timeoutSpinner = DisplayOptions.choices(activity, AppLockManager.TIMEOUT_LABELS);
        timeoutSpinner.setSelection(AppLockManager.timeoutIndex(activity));
        form.addView(timeoutSpinner);

        final EditText currentPinField = currentPin;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle("应用锁与隐私保护")
                .setView(form)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null);
        if (enabled) {
            builder.setNeutralButton("关闭应用锁", null);
        }
        AlertDialog dialog = DisplayOptions.plain(builder.show());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String enteredNew = newPin.getText().toString().trim();
            String enteredConfirm = confirmPin.getText().toString().trim();
            if (enabled) {
                if (!enteredNew.isEmpty()) {
                    if (!AppLockManager.verifyPin(activity, currentPinField.getText().toString().trim())) {
                        Ui.toast(activity, "当前 PIN 码不正确");
                        return;
                    }
                    if (!enteredNew.equals(enteredConfirm)) {
                        Ui.toast(activity, "两次输入的新 PIN 码不一致");
                        return;
                    }
                    try {
                        AppLockManager.enablePin(activity, enteredNew);
                    } catch (IllegalArgumentException e) {
                        Ui.toast(activity, e.getMessage());
                        return;
                    }
                }
            } else {
                if (!enteredNew.equals(enteredConfirm)) {
                    Ui.toast(activity, "两次输入的 PIN 码不一致");
                    return;
                }
                try {
                    AppLockManager.enablePin(activity, enteredNew);
                } catch (IllegalArgumentException e) {
                    Ui.toast(activity, e.getMessage());
                    return;
                }
            }
            AppLockManager.setBiometricEnabled(activity, canBio && biometric.isChecked());
            AppLockManager.setSecureScreenEnabled(activity, secureScreen.isChecked());
            int tIdx = Math.max(0, Math.min(AppLockManager.TIMEOUT_VALUES_MS.length - 1, timeoutSpinner.getSelectedItemPosition()));
            AppLockManager.setTimeoutMs(activity, AppLockManager.TIMEOUT_VALUES_MS[tIdx]);
            Ui.toast(activity, "隐私与锁屏设置已保存");
            dialog.dismiss();
        });
        if (enabled) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                if (!AppLockManager.verifyPin(activity, currentPinField.getText().toString().trim())) {
                    Ui.toast(activity, "请输入当前 PIN 码后再关闭应用锁");
                    return;
                }
                AppLockManager.disable(activity);
                AppLockManager.setSecureScreenEnabled(activity, false);
                Ui.toast(activity, "已关闭应用锁");
                dialog.dismiss();
            });
        }
    }

    private static EditText numericField(Activity activity, String hint) {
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
