package ru.samokhin.voicekey;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Отдельная активность для «Фото» из плавающей панели: открывается поверх
 * блокировки, сразу запускает камеру и кладёт снимок в текущую сессию архива.
 */
public class PhotoActivity extends Activity {

    private static final int REQ_PHOTO = 61;
    private static final String PREFS = "camera_pending";

    private Uri target;
    private File targetFile;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        launchCamera();
    }

    private void launchCamera() {
        try {
            File dir = new File(getExternalCacheDir(), "camera");
            if (!dir.exists() && !dir.mkdirs()) {
                toast("Нет доступа к кэшу приложения");
                finish();
                return;
            }
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File out = new File(dir, "photo_" + stamp + ".jpg");
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", out);
            Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(i, 0);
            if (ri == null || ri.activityInfo == null) {
                toast("Камера не найдена на устройстве");
                finish();
                return;
            }
            grantUriPermission(ri.activityInfo.packageName, uri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(android.content.ClipData.newRawUri("", uri));
            target = uri;
            targetFile = out;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("pending_uri", uri.toString())
                    .putString("pending_path", out.getAbsolutePath())
                    .apply();
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
                    if (km != null && km.isKeyguardLocked()) {
                        km.requestDismissKeyguard(this, null);
                    }
                } catch (Exception ignored) {
                }
            }
            startActivityForResult(i, REQ_PHOTO);
        } catch (Exception e) {
            toast("Камера недоступна: " + e.getClass().getSimpleName());
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PHOTO) {
            return;
        }
        // Камера могла выгрузить активность: восстанавливаем состояние из prefs.
        if (target == null) {
            SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
            String savedUri = p.getString("pending_uri", null);
            String savedPath = p.getString("pending_path", null);
            if (savedUri != null) {
                target = Uri.parse(savedUri);
            }
            if (savedPath != null) {
                targetFile = new File(savedPath);
            }
        }
        if (resultCode == RESULT_OK) {
            try {
                String rel = SessionStore.current(this);
                String fileName = targetFile != null ? targetFile.getName()
                        : "photo_" + System.currentTimeMillis() + ".jpg";
                byte[] bytes = readAll(target);
                SessionStore.writeFile(this, rel, fileName, "image/jpeg", bytes);
                SessionStore.refreshMeta(this);
                toast("Снимок добавлен в запись");
            } catch (Exception e) {
                toast("Не смог сохранить снимок: " + e.getClass().getSimpleName());
            }
        } else {
            toast("Снимок отменён");
        }
        if (targetFile != null) {
            //noinspection ResultOfMethodCallIgnored
            targetFile.delete();
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().clear().apply();
        finish();
    }

    private byte[] readAll(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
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

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
