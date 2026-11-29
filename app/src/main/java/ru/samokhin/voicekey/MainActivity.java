package ru.samokhin.voicekey;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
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
    private static final String CAMERA_PREFS = "camera_pending";
    /** Панель записи просит сразу открыть камеру. */
    public static final String EXTRA_QUICK_PHOTO = "quick_photo";

    private Uri pendingPhoto;
    private Uri pendingCameraFile;
    private java.io.File pendingCameraPath;
    private TextView status;
    private TextView bigStatus;
    private TextView timerText;
    private TextView pathText;
    private TextView uploadStatus;
    private Button rec;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateStatus();
            ui.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // «Фото» из плавающей панели должно открываться поверх экрана блокировки.
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }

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

        bigStatus = new TextView(this);
        bigStatus.setTextSize(28);
        bigStatus.setPadding(0, dp(6), 0, dp(2));
        root.addView(bigStatus);

        timerText = new TextView(this);
        timerText.setTextSize(22);
        root.addView(timerText);

        pathText = new TextView(this);
        pathText.setTextSize(13);
        pathText.setPadding(0, dp(4), 0, dp(10));
        root.addView(pathText);

        try {
            startForegroundService(new Intent(this, StandbyService.class));
        } catch (Exception ignored) {
        }
        UploadJobService.schedule(this);

        // Старые сессии (плоские voice_*.m4a и папки без meta.json) — в общую очередь.
        new Thread(() -> {
            SessionStore.migrateLegacyIfNeeded(this);
            runOnUiThread(this::updateUploadStatus);
        }, "legacy-migrate").start();

        rec = new Button(this);
        rec.setText("Начать запись");
        rec.setTextSize(18);
        rec.setOnClickListener(v -> {
            Intent i = new Intent(this, RecordService.class);
            i.setAction(RecordService.ACTION_TOGGLE);
            startForegroundService(i);
            ui.postDelayed(this::updateStatus, 400);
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

        TextView upHeader = new TextView(this);
        upHeader.setText("Отправка на сервер");
        upHeader.setTextSize(18);
        upHeader.setPadding(0, dp(24), 0, dp(8));
        root.addView(upHeader);

        TextView upHint = new TextView(this);
        upHint.setTextSize(13);
        upHint.setText("Сессии уходят на VPS по Wi-Fi и мобильной сети. После ответа сервера сессия удаляется с телефона.");
        root.addView(upHint);

        TextView lockHint = new TextView(this);
        lockHint.setTextSize(13);
        lockHint.setPadding(0, dp(8), 0, dp(4));
        lockHint.setText("HyperOS: чтобы «Холст» и «Фото» из плавающей панели открывались поверх блокировки, "
                + "разрешите приложению «Отображать на экране блокировки» и «Всплывающие окна в фоне» "
                + "в настройках разрешений.");
        root.addView(lockHint);

        EditText urlField = new EditText(this);
        urlField.setHint("https://ai2sound.aptupass.com");
        urlField.setText(UploadConfig.url(this));
        urlField.setSingleLine(true);
        urlField.setTextSize(14);
        root.addView(urlField, wideEdit());

        EditText tokenField = new EditText(this);
        tokenField.setHint("Bearer-токен");
        tokenField.setText(UploadConfig.token(this));
        tokenField.setSingleLine(true);
        tokenField.setTextSize(14);
        root.addView(tokenField, wideEdit());

        Button saveUp = new Button(this);
        saveUp.setText("Сохранить адрес и токен");
        saveUp.setOnClickListener(v -> {
            boolean ok = UploadConfig.save(this, urlField.getText().toString(), tokenField.getText().toString());
            urlField.setText(UploadConfig.url(this));
            tokenField.setText(UploadConfig.token(this));
            if (!ok) {
                toast("Не удалось записать настройки в память приложения");
            } else if (!UploadConfig.configured(this)) {
                toast(UploadConfig.hasUrl(this)
                        ? "Адрес сохранён, а токен пустой — вставьте токен"
                        : "Пустой адрес сервера — введите ai2sound.aptupass.com");
            } else {
                toast("Сохранено: " + UploadConfig.url(this));
            }
            UploadJobService.schedule(this);
            updateUploadStatus();
        });
        root.addView(saveUp, wide());

        Button sendNow = new Button(this);
        sendNow.setText("Отправить сейчас");
        sendNow.setOnClickListener(v -> {
            if (!UploadConfig.configured(this)) {
                toast("Сначала сохраните адрес и токен");
                updateUploadStatus();
                return;
            }
            UploadJobService.runNow(this);
            toast("Отправка запущена");
        });
        root.addView(sendNow, wide());

        uploadStatus = new TextView(this);
        uploadStatus.setTextSize(13);
        uploadStatus.setPadding(0, dp(8), 0, 0);
        root.addView(uploadStatus);

        setContentView(scroll);

        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_QUICK_PHOTO, false)) {
            getIntent().removeExtra(EXTRA_QUICK_PHOTO);
            ui.postDelayed(this::launchCamera, 350);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_QUICK_PHOTO, false)) {
            intent.removeExtra(EXTRA_QUICK_PHOTO);
            ui.postDelayed(this::launchCamera, 350);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
        updateUploadStatus();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(tick);
    }

    private void updateStatus() {
        if (status == null || bigStatus == null) {
            return;
        }
        boolean acc = isAccessibilityEnabled();
        boolean isRec = RecordService.recording;
        android.content.SharedPreferences p = getSharedPreferences(KeyService.PREFS, MODE_PRIVATE);
        StringBuilder sb = new StringBuilder();
        sb.append(acc ? "Перехват кнопки: ВКЛ" : "Перехват кнопки: ВЫКЛ — включите «2» ниже");
        sb.append("\nДежурный сервис: ").append(StandbyService.running ? "работает" : "остановлен");
        sb.append("\nНажатий Volume Down: ").append(fmt(p.getLong(KeyService.KEY_LAST_PRESS, 0)));
        sb.append("\nЗапуск записи: ").append(fmt(p.getLong(KeyService.KEY_LAST_TRIGGER, 0)));
        status.setText(sb.toString());

        bigStatus.setText(isRec ? "● ИДЁТ ЗАПИСЬ" : "○ ОЖИДАНИЕ");
        bigStatus.setTextColor(isRec ? 0xFFD32F2F : 0xFF37474F);
        if (isRec && RecordService.startedAt > 0) {
            long s = (System.currentTimeMillis() - RecordService.startedAt) / 1000;
            timerText.setText(String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
                    + "   (стоп: «громкость вверх»)");
        } else {
            timerText.setText("Таймер: —");
        }
        String active = SessionStore.activeName(this);
        String folder = RecordService.lastFolder;
        if (folder == null) {
            folder = active == null ? "пока нет сессий" : SessionStore.folder(active);
        }
        pathText.setText("Папка: " + folder);
        if (isRec) {
            rec.setText("Остановить запись");
        } else {
            rec.setText("Начать запись");
        }
        updateUploadStatus();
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

    private LinearLayout.LayoutParams wideEdit() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(2), 0, dp(2));
        return lp;
    }

    private void updateUploadStatus() {
        if (uploadStatus == null) {
            return;
        }
        java.util.List<String> all = SessionStore.sessions(this);
        int pending = 0;
        int rejected = 0;
        for (String s : all) {
            String st = UploadConfig.status(this, s);
            if (st == null) {
                pending++;
            } else if (st.startsWith("rejected:")) {
                rejected++;
            }
        }
        StringBuilder sb = new StringBuilder();
        if (UploadConfig.configured(this)) {
            sb.append("Сервер: ").append(UploadConfig.url(this))
                    .append(" (токен: ").append(UploadConfig.token(this).length()).append(" симв.)");
        } else {
            sb.append("Сервер не настроен: ")
                    .append(!UploadConfig.hasUrl(this) ? "нет адреса" : "нет токена");
        }
        sb.append("\nСессий на телефоне: ").append(all.size()).append(", ждут отправки: ").append(pending);
        if (rejected > 0) {
            sb.append(", отклонено сервером: ").append(rejected);
        }
        uploadStatus.setText(sb.toString());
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
            java.io.File dir = new java.io.File(getExternalCacheDir(), "camera");
            if (!dir.exists() && !dir.mkdirs()) {
                toast("Нет доступа к кэшу приложения");
                return;
            }
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            java.io.File out = new java.io.File(dir, "photo_" + stamp + ".jpg");
            Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    this, getPackageName() + ".files", out);
            Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(i, 0);
            if (ri == null || ri.activityInfo == null) {
                toast("Камера не найдена на устройстве");
                return;
            }
            grantUriPermission(ri.activityInfo.packageName, uri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(android.content.ClipData.newRawUri("", uri));
            pendingCameraFile = uri;
            pendingCameraPath = out;
            pendingPhoto = null;
            getSharedPreferences(CAMERA_PREFS, MODE_PRIVATE).edit()
                    .putString("pending_uri", uri.toString())
                    .putString("pending_path", out.getAbsolutePath())
                    .apply();
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                try {
                    android.app.KeyguardManager km =
                            (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
                    if (km != null && km.isKeyguardLocked()) {
                        km.requestDismissKeyguard(this, null);
                    }
                } catch (Exception ignored) {
                }
            }
            startActivityForResult(i, REQ_PHOTO);
        } catch (Exception e) {
            toast("Камера недоступна: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
    }

    private byte[] readAll(Uri uri) throws Exception {
        try (java.io.InputStream in = getContentResolver().openInputStream(uri);
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            if (in == null) {
                throw new IllegalStateException("пустой снимок");
            }
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PHOTO) {
            return;
        }
        // HyperOS мог выгрузить Activity: поля пусты — восстанавливаем из prefs.
        if (pendingCameraFile == null) {
            android.content.SharedPreferences cp = getSharedPreferences(CAMERA_PREFS, MODE_PRIVATE);
            String savedUri = cp.getString("pending_uri", null);
            String savedPath = cp.getString("pending_path", null);
            if (savedUri != null) {
                pendingCameraFile = Uri.parse(savedUri);
            }
            if (savedPath != null) {
                pendingCameraPath = new java.io.File(savedPath);
            }
        }
        if (resultCode == RESULT_OK) {
            try {
                String name = SessionStore.activeName(this);
                if (name == null) {
                    SessionStore.current(this);
                    name = SessionStore.activeName(this);
                }
                String fileName = pendingCameraPath != null
                        ? pendingCameraPath.getName()
                        : "photo_" + System.currentTimeMillis() + ".jpg";
                byte[] bytes = readAll(pendingCameraFile);
                SessionStore.writeFile(this, name, fileName, "image/jpeg", bytes);
                SessionStore.refreshMeta(this);
                toast("Снимок сохранён: " + SessionStore.folder(name));
            } catch (Exception e) {
                toast("Не смог сохранить снимок: " + e.getClass().getSimpleName());
            }
            if (pendingCameraPath != null) {
                pendingCameraPath.delete();
            }
        } else if (pendingPhoto != null) {
            try {
                getContentResolver().delete(pendingPhoto, null, null);
            } catch (Exception ignored) {
            }
            toast("Снимок отменён");
        }
        pendingPhoto = null;
        pendingCameraFile = null;
        pendingCameraPath = null;
        getSharedPreferences(CAMERA_PREFS, MODE_PRIVATE).edit().clear().apply();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
