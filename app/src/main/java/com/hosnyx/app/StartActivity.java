package com.hosnyx.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Entry screen: asks for the permissions the floating bubble needs, starts it, and gets out of the way. */
public class StartActivity extends Activity {
    private static final int RC_OVERLAY = 1;
    private TextView msg;
    private boolean waitingAcc;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(48, 48, 48, 48);
        root.setLayoutDirection(LinearLayout.LAYOUT_DIRECTION_RTL);
        TextView t = new TextView(this);
        t.setText("♞");
        t.setTextSize(72);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        root.addView(t);
        msg = new TextView(this);
        msg.setTextColor(0xFF81B64C);
        msg.setTextSize(17);
        msg.setTypeface(Typeface.DEFAULT_BOLD);
        msg.setGravity(Gravity.CENTER);
        msg.setText("جاري التجهيز…");
        root.addView(msg);
        setContentView(root);
        proceed();
    }

    private void proceed() {
        if (!Settings.canDrawOverlays(this)) {
            msg.setText("فعّل «العرض فوق التطبيقات» لـ hosnyX ثم ارجع");
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())), RC_OVERLAY);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
            return;
        }
        needAccessibility();
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        needAccessibility(); // the notification is optional, continue either way
    }

    private boolean accEnabled() {
        if (HxAccessibilityService.instance != null) return true;
        String v = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return v != null && v.contains(getPackageName() + "/" + HxAccessibilityService.class.getName());
    }

    private void needAccessibility() {
        if (!accEnabled()) {
            waitingAcc = true;
            msg.setText("فعّل خدمة «hosnyX» من إمكانية الوصول ثم ارجع");
            Toast.makeText(this, "ابحث عن hosnyX وفعّلها", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        startBubble();
    }

    private void startBubble() {
        stopService(new Intent(this, OverlayService.class));
        Intent s = new Intent(this, OverlayService.class).putExtra("acc", true);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(s);
        else startService(s);
        Toast.makeText(this, "الفقاعة شغّالة ♞ افتح تطبيق الشطرنج واضغطها", Toast.LENGTH_LONG).show();
        finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (waitingAcc && accEnabled()) {
            waitingAcc = false;
            startBubble();
        }
    }

    @Override
    protected void onActivityResult(int rc, int res, Intent data) {
        super.onActivityResult(rc, res, data);
        if (rc == RC_OVERLAY) {
            if (Settings.canDrawOverlays(this)) proceed();
            else {
                Toast.makeText(this, "الإذن مطلوب لإظهار الفقاعة", Toast.LENGTH_LONG).show();
                finish();
            }
        }
    }
}
