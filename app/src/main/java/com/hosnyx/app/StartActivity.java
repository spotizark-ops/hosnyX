package com.hosnyx.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Entry screen: asks for the two permissions the floating bubble needs, starts it, and gets out of the way. */
public class StartActivity extends Activity {
    private static final int RC_OVERLAY = 1, RC_PROJ = 2;
    private TextView msg;
    private LinearLayout root;
    private boolean waitingAcc;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        root = new LinearLayout(this);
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
        chooseMethod();
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        chooseMethod(); // the notification is optional, continue either way
    }

    private boolean accEnabled() {
        if (HxAccessibilityService.instance != null) return true;
        String v = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return v != null && v.contains(getPackageName() + "/" + HxAccessibilityService.class.getName());
    }

    private Button btn(String t, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        root.addView(b);
        return b;
    }

    private void chooseMethod() {
        msg.setText("اختر الطريقة");
        btn("بدون تصوير نهائياً (رقعة افتراضية — أنت تدخل النقلات)", v -> startVirtual());
        if (Build.VERSION.SDK_INT >= 30) btn("لقطة عند الحاجة (خدمة إمكانية الوصول)", v -> startAcc());
        btn("مشاركة الشاشة (الطريقة القديمة)", v -> askProjection());
    }

    private void startVirtual() {
        stopService(new Intent(this, OverlayService.class));
        Intent s = new Intent(this, OverlayService.class).putExtra("acc", true);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(s);
        else startService(s);
        Toast.makeText(this, "الفقاعة شغّالة ♞ حدّد الرقعة ثم «ابدأ لعبة جديدة»", Toast.LENGTH_LONG).show();
        finish();
    }

    private void startAcc() {
        if (!accEnabled()) {
            waitingAcc = true;
            msg.setText("فعّل خدمة «hosnyX» من إمكانية الوصول ثم ارجع");
            Toast.makeText(this, "ابحث عن hosnyX وفعّلها", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        stopService(new Intent(this, OverlayService.class));
        Intent s = new Intent(this, OverlayService.class).putExtra("acc", true);
        startForegroundService(s);
        Toast.makeText(this, "الفقاعة شغّالة ♞ افتح تطبيق الشطرنج واضغطها", Toast.LENGTH_LONG).show();
        finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (waitingAcc && accEnabled()) {
            waitingAcc = false;
            startAcc();
        }
    }

    private void askProjection() {
        msg.setText("اسمح بتسجيل/مشاركة الشاشة ليقدر التطبيق يقرأ الرقعة");
        MediaProjectionManager m = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(m.createScreenCaptureIntent(), RC_PROJ);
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
        } else if (rc == RC_PROJ) {
            if (res == RESULT_OK && data != null) {
                stopService(new Intent(this, OverlayService.class));
                Intent s = new Intent(this, OverlayService.class).putExtra("code", res).putExtra("data", data);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(s);
                else startService(s);
                Toast.makeText(this, "الفقاعة شغّالة ♞ افتح تطبيق الشطرنج واضغطها", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "لازم تسمح بمشاركة الشاشة", Toast.LENGTH_LONG).show();
            }
            finish();
        }
    }
}
