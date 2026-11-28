package ru.samokhin.voicekey;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Панель фиксации: голос, холст, фото. Всё падает в Download/hermes-inbox. */
public class MainActivity extends Activity {

    private static final int REQ_PERMS = 42;
    private static final int REQ_PHOTO = 43;

    private Uri pendingPhoto;
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        root.setGravity(Gravity.TOP);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("Фиксация");
        title.setTextSize(26);
        root.addView(title);

        TextView info = new TextView(this);
        info.setTextSize(15);
        info.setPadding(0, dp(8), 0, dp(16));
        info.setText("Голос, рисунок и фото складываются в одну папку встречи:\n"
                + "Download/hermes-inbox/session_ГГГГММДД_ЧЧММСС\n\n"
                + "Двойное нажатие «громкость вниз» — начать/остановить запись в любой момент, "
                + "даже когда приложение закрыто.");
        root.addView(info);

        status = new TextView(this);
        status.setTextSize(14);
        status.setPadding(0, 0, 0, dp(14));
        root.addView(status);

        try {
            startForegroundService(new Intent(this, StandbyService.class));
        } catch (Exception ignored) {
        }

        Button rec = new Button(this);
        rec.setText("Запись голоса (вкл/выкл)");
        rec.setTextSize(17);
        rec.setOnClickListener(v -> {
            Intent i = new Intent(this, RecordService.class);
            i.setAction(RecordService.ACTION_TOGGLE);
            startForegroundService(i);
        });
        root.addView(rec, wide());

        Button draw = new Button(this);
        draw.setText("Холст — рисовать");
        draw.setTextSize(17);
        draw.setOnClickListener(v -> startActivity(new Intent(this, DrawActivity.class)));
        root.addView(draw, wide());

        Button photo = new Button(this);
        photo.setText("Фото — снимок");
        photo.setTextSize(17);
        photo.setOnClickListener(v -> launchCamera());
        root.addView(photo, wide());

        TextView header = new TextView(this);
        header.setText("Настройка (один раз)");
        header.setTextSize(18);
        header.setPadding(0, dp(24), 0, dp(8));
        root.addView(header);

        Button perm = new Button(this);
        perm.setText("1. Разрешить микрофон и уведомления");
        perm.setOnClickListener(v -> askPermissions());
        root.addView(perm, wide());

        Button acc = new Button(this);
        acc.setText("2. Включить перехват кнопки громкости");
        acc.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });
        root.addView(acc, wide());

        Button autostart = new Button(this);
        autostart.setText("3. Автозапуск (HyperOS)");
        autostart.setOnClickListener(v -> {
            try {
                Intent i = new Intent();
                i.setComponent(new android.content.ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"));
                startActivity(i);
            } catch (Exception e) {
                toast("Откройте вручную: Настройки → Приложения → Ai-2sound → Автозапуск");
            }
        });
        root.addView(autostart, wide());

        Button battery = new Button(this);
        battery.setText("4. Батарея: без ограничений");
        battery.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                i.setData(android.net.Uri.parse("package:" + getPackageName()));
                startActivity(i);
                toast("Выберите «Батарея» → «Без ограничений»");
            } catch (Exception e) {
                toast("Откройте настройки приложения вручную");
            }
        });
        root.addView(battery, wide());

        TextView tileHint = new TextView(this);
        tileHint.setTextSize(13);
        tileHint.setPadding(0, dp(12), 0, 0);
        tileHint.setText("Плитка в шторке: опустите шторок дважды → «Изменить плитки» → перетащите «Запись Ai-2sound».");
        root.addView(tileHint);

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
    }

    private void updateStatus() {
        if (status == null) {
            return;
        }
        boolean acc = isAccessibilityEnabled();
        android.content.SharedPreferences p = getSharedPreferences(KeyService.PREFS, MODE_PRIVATE);
        StringBuilder sb = new StringBuilder();
        sb.append(acc ? "Перехват кнопки: ВКЛ" : "Перехват кнопки: ВЫКЛ — включите «2» ниже");
        sb.append("\nДежурный сервис: ").append(StandbyService.running ? "работает" : "остановлен");
        sb.append("\nНажатий Volume Down: ").append(fmt(p.getLong(KeyService.KEY_LAST_PRESS, 0)));
        sb.append("\nЗапуск записи: ").append(fmt(p.getLong(KeyService.KEY_LAST_TRIGGER, 0)));
        status.setText(sb.toString());
    }

    private boolean isAccessibilityEnabled() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) {
                return false;
            }
            String a = getPackageName() + "/" + KeyService.class.getName();
            String b = getPackageName() + "/.KeyService";
            return enabled.contains(a) || enabled.contains(b);
        } catch (Exception e) {
            return false;
        }
    }

    private String fmt(long ms) {
        if (ms <= 0) {
            return "не было";
        }
        return new SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault()).format(new Date(ms));
    }

    private LinearLayout.LayoutParams wide() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(64));
        lp.setMargins(0, dp(4), 0, dp(4));
        return lp;
    }

    private void askPermissions() {
        java.util.ArrayList<String> need = new java.util.ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_PERMS);
        } else {
            Toast.makeText(this, "Разрешения уже выданы", Toast.LENGTH_SHORT).show();
        }
    }

    private void launchCamera() {
        try {
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, "photo_" + stamp + ".jpg");
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            cv.put(MediaStore.Images.Media.RELATIVE_PATH, SessionStore.current(this));
            Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                toast("Не удалось создать файл для снимка");
                return;
            }
            pendingPhoto = uri;
            Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(i, REQ_PHOTO);
        } catch (Exception e) {
            toast("Камера недоступна: " + e.getClass().getSimpleName());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PHOTO) {
            return;
        }
        if (resultCode == RESULT_OK) {
            SessionStore.refreshMeta(this);
            toast("Снимок сохранён в папку текущей сессии");
        } else if (pendingPhoto != null) {
            try {
                getContentResolver().delete(pendingPhoto, null, null);
            } catch (Exception ignored) {
            }
            toast("Снимок отменён");
        }
        pendingPhoto = null;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
