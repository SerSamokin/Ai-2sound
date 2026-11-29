package ru.samokhin.voicekey;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Html;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Настройки: разрешения, realme UI, офлайн-модель, путь архива. */
public class SettingsActivity extends Activity {

    private static final int REQ_PERMS = 51;

    private static final int BG = 0xFFF4F5F7;
    private static final int TEXT = 0xFF1B1B1F;
    private static final int MUTED = 0xFF6B7280;
    private static final int ACCENT = 0xFF2F6FED;

    private LinearLayout root;
    private TextView accStatus;
    private TextView modelStatus;
    private TextView permsStatus;
    private TextView overlayStatus;
    private TextView diagView;
    private LinearLayout tagsList;
    private TextView whisperStatusView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(28));
        scroll.addView(root);

        Button back = smallButton("‹ Назад");
        back.setOnClickListener(v -> finish());
        root.addView(back);

        TextView title = new TextView(this);
        title.setText("Настройки");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        title.setPadding(0, dp(12), 0, dp(4));
        root.addView(title);

        permsStatus = new TextView(this);
        permsStatus.setTextSize(13);
        permsStatus.setTextColor(MUTED);
        root.addView(permsStatus);

        section("Разрешения");
        root.addView(hint("Микрофон и уведомления нужны для записи; доступ к медиа — чтобы читать уже сохранённые файлы архива."));
        Button perms = bigButton("Выдать разрешения");
        perms.setOnClickListener(v -> askPermissions());
        root.addView(perms);
        Button appSettings = bigButton("Настройки приложения");
        appSettings.setOnClickListener(v -> openAppSettings());
        root.addView(appSettings);

        section("Запись кнопкой громкости");
        accStatus = new TextView(this);
        accStatus.setTextSize(13);
        accStatus.setTextColor(MUTED);
        root.addView(accStatus);
        root.addView(hint("Двойное нажатие «громкость вниз» — начать/остановить запись, одно «громкость вверх» — стоп."));
        Button acc = bigButton("Открыть «Специальные возможности»");
        acc.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Exception e) {
                toast("Откройте Настройки → Специальные возможности вручную");
            }
        });
        root.addView(acc);

        section("Живучесть на realme UI");
        root.addView(hint(checklist()));

        final android.widget.Switch screenOff = new android.widget.Switch(this);
        screenOff.setText("Перехват при выключенном экране (всегда готов)");
        screenOff.setTextSize(14);
        screenOff.setTextColor(TEXT);
        screenOff.setPadding(0, dp(10), 0, dp(2));
        screenOff.setChecked(getSharedPreferences(KeyService.PREFS, MODE_PRIVATE)
                .getBoolean(StandbyService.KEY_SCREEN_OFF, true));
        screenOff.setOnCheckedChangeListener((b, checked) -> {
            getSharedPreferences(KeyService.PREFS, MODE_PRIVATE).edit()
                    .putBoolean(StandbyService.KEY_SCREEN_OFF, checked).apply();
            try {
                Intent i = new Intent(this, StandbyService.class);
                i.setAction(StandbyService.ACTION_APPLY);
                startForegroundService(i);
            } catch (Exception ignored) {
            }
            toast(checked ? "Режим сна: перехват включён" : "Режим сна: перехват выключен");
        });
        root.addView(screenOff);
        root.addView(hint("При погашенном экране система не отдаёт кнопки службе доступности. "
                + "В этом режиме работают MediaSession и тихий аудиопоток, поэтому телефон "
                + "держит частичный WakeLock и расходует батарею чуть больше. "
                + "Выключите тумблер, если это не нужно."));

        overlayStatus = new TextView(this);
        overlayStatus.setTextSize(13);
        overlayStatus.setTextColor(MUTED);
        overlayStatus.setPadding(0, dp(10), 0, dp(2));
        root.addView(overlayStatus);
        Button overlay = bigButton("Разрешить «поверх других приложений»");
        overlay.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                toast("Настройки → Приложения → Ai-2sound → Поверх других приложений");
            }
        });
        root.addView(overlay);
        root.addView(hint("Без этого разрешения Android 14 может не дать поднять запись "
                + "из фона при погашенном экране."));
        Button battery = bigButton("Батарея: без ограничений");
        battery.setOnClickListener(v -> requestIgnoreBattery());
        root.addView(battery);
        Button autostart = bigButton("Автозапуск приложения");
        autostart.setOnClickListener(v -> openAutostart());
        root.addView(autostart);
        Button lockScreen = bigButton("Отображение на экране блокировки");
        lockScreen.setOnClickListener(v -> openAppSettings());
        root.addView(lockScreen);

        section("Теги");
        root.addView(hint("Теги хранятся в meta.json каждой записи внутри Download/Ai2sound-Archive — "
                + "переживают копирование архива на ПК."));
        tagsList = new LinearLayout(this);
        tagsList.setOrientation(LinearLayout.VERTICAL);
        root.addView(tagsList);
        Button newTag = bigButton("Новый тег");
        newTag.setOnClickListener(v -> editTagDialog(null));
        root.addView(newTag);

        section("Диагностика запуска");
        diagView = new TextView(this);
        diagView.setTextSize(13);
        diagView.setTextColor(MUTED);
        diagView.setPadding(0, dp(4), 0, dp(4));
        root.addView(diagView);
        Button clearDiag = bigButton("Сбросить отметку о сбое");
        clearDiag.setOnClickListener(v -> {
            Diag.clear(this);
            refresh();
        });
        root.addView(clearDiag);
        Button restartStandby = bigButton("Перезапустить дежурный сервис");
        restartStandby.setOnClickListener(v -> {
            StandbyService.ensureRunning(this);
            toast("Дежурный сервис перезапущен");
        });
        root.addView(restartStandby);

        section("Whisper (офлайн, по кнопке)");
        whisperStatusView = new TextView(this);
        whisperStatusView.setTextSize(13);
        whisperStatusView.setTextColor(MUTED);
        root.addView(whisperStatusView);
        root.addView(hint("base q5_1 (~57 МБ) уже в приложении — работает сразу после установки. "
                + "small q5_1 (~181 МБ) точнее, но в 2–3 раза медленнее; скачивается один раз по Wi-Fi, "
                + "дальше распознавание идёт без сети."));
        Button dl = bigButton("Скачать small q5_1 (Wi-Fi)");
        dl.setOnClickListener(v -> {
            ModelDownloadService.start(this);
            toast("Загрузка пошла — прогресс в шторке");
        });
        root.addView(dl);
        Button delModel = bigButton("Удалить small q5_1");
        delModel.setOnClickListener(v -> {
            WhisperModels.delete(this, WhisperModels.SMALL);
            refresh();
            toast("Модель small удалена");
        });
        root.addView(delModel);

        section("Офлайн-распознавание");
        modelStatus = new TextView(this);
        modelStatus.setTextSize(13);
        modelStatus.setTextColor(MUTED);
        root.addView(modelStatus);
        root.addView(hint("Модель Vosk (русский, ~46 МБ) лежит внутри приложения и работает без интернета."));
        Button prepare = bigButton("Подготовить модель сейчас");
        prepare.setOnClickListener(v -> prepareModel());
        root.addView(prepare);

        section("Архив");
        root.addView(hint("Записи хранятся на телефоне:\n" + SessionStore.ROOT
                + "/ГГГГ-ММ/session_ГГГГММДД_ЧЧММСС/"));

        TextView version = new TextView(this);
        version.setTextSize(12);
        version.setTextColor(MUTED);
        version.setPadding(0, dp(16), 0, 0);
        version.setText("Версия " + versionName() + " · офлайн-режим, без сервера");
        root.addView(version);

        setContentView(scroll);
        refresh();
        if (Asr.unpacked(this)) {
            modelStatus.setText("Модель готова в памяти приложения");
        }
    }

    private void refresh() {
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        boolean media = true;
        if (Build.VERSION.SDK_INT >= 33) {
            media = checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED;
        } else {
            media = checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        }
        permsStatus.setText("Микрофон: " + (mic ? "да" : "нет")
                + " · Уведомления: " + (notif ? "да" : "нет")
                + " · Чтение архива: " + (media ? "да" : "нет"));
        accStatus.setText("Перехват кнопки: " + (isAccessibilityEnabled() ? "ВКЛ" : "ВЫКЛ"));
        accStatus.setTextColor(isAccessibilityEnabled() ? 0xFF2E7D32 : 0xFFC62828);
        renderTags();
        if (whisperStatusView != null) {
            boolean base = WhisperModels.ready(this, WhisperModels.BASE);
            boolean small = WhisperModels.ready(this, WhisperModels.SMALL);
            long smallMb = WhisperModels.file(this, WhisperModels.SMALL).length() / (1024 * 1024);
            whisperStatusView.setText("base: " + (base ? "готова" : "распакуется при первом запуске")
                    + " · small: " + (small ? "скачана (" + smallMb + " МБ)" : "не скачана"));
        }
        if (diagView != null) {
            String last = Diag.last(this);
            long press = getSharedPreferences(KeyService.PREFS, MODE_PRIVATE)
                    .getLong(KeyService.KEY_LAST_PRESS, 0L);
            String source = getSharedPreferences(KeyService.PREFS, MODE_PRIVATE)
                    .getString("last_press_source", "");
            StringBuilder sb = new StringBuilder();
            sb.append(press > 0
                    ? "Последнее нажатие кнопки: " + new java.text.SimpleDateFormat("HH:mm:ss",
                    java.util.Locale.US).format(new java.util.Date(press))
                    + (source.isEmpty() ? "" : " (" + source + ")")
                    : "Нажатий кнопки ещё не было");
            if (!last.isEmpty()) {
                sb.append("\nПоследний сбой: ").append(last);
            }
            diagView.setText(sb.toString());
        }
        if (overlayStatus != null) {
            boolean overlay = android.provider.Settings.canDrawOverlays(this);
            overlayStatus.setText("Поверх других приложений: " + (overlay ? "разрешено" : "запрещено"));
            overlayStatus.setTextColor(overlay ? 0xFF2E7D32 : 0xFFC62828);
        }
        if (Asr.unpacked(this)) {
            long mb = Asr.unpackedBytes(this) / (1024 * 1024);
            modelStatus.setText("Модель готова: " + mb + " МБ в памяти приложения");
        } else {
            modelStatus.setText("Модель ещё не распакована — сделается при первой расшифровке");
        }
    }

    private String checklist() {
        return "realme UI (Realme C75):\n"
                + "1. Автозапуск — разрешить.\n"
                + "2. Батарея — «Без ограничений».\n"
                + "3. «Отображать на экране блокировки» — разрешить.\n"
                + "4. «Всплывающие окна в фоне» — разрешить.\n"
                + "5. Не выгружать приложение из «Недавних».\n\n"
                + "Без этих пунктов система гасит службу кнопки и панель записи.";
    }

    private void askPermissions() {
        java.util.ArrayList<String> need = new java.util.ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.READ_MEDIA_AUDIO);
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.READ_MEDIA_IMAGES);
            }
        } else if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        if (need.isEmpty()) {
            toast("Все разрешения уже выданы");
            refresh();
            return;
        }
        requestPermissions(need.toArray(new String[0]), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refresh();
    }

    private void prepareModel() {
        modelStatus.setText("Распаковка модели…");
        new Thread(() -> {
            try {
                Asr.model(this);
                runOnUiThread(this::refresh);
            } catch (Exception e) {
                runOnUiThread(() -> {
                    modelStatus.setText("Не удалось: " + e.getMessage());
                    toast("Модель не распаковалась: " + e.getClass().getSimpleName());
                });
            }
        }, "model-prepare").start();
    }

    private void requestIgnoreBattery() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            openAppSettings();
        }
    }

    private void openAutostart() {
        String[][] candidates = {
                {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
                {"com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"},
                {"com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"},
        };
        for (String[] c : candidates) {
            try {
                Intent i = new Intent();
                i.setComponent(new ComponentName(c[0], c[1]));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (Exception ignored) {
            }
        }
        toast("Откройте вручную: Настройки → Приложения → Ai-2sound → Автозапуск");
        openAppSettings();
    }

    private void openAppSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            toast("Откройте настройки приложения вручную");
        }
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

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private void renderTags() {
        if (tagsList == null) {
            return;
        }
        tagsList.removeAllViews();
        java.util.List<TagStore.Tag> all = TagStore.all(this);
        if (all.isEmpty()) {
            tagsList.addView(hint("Тегов пока нет"));
            return;
        }
        for (final TagStore.Tag t : all) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));

            TextView dot = new TextView(this);
            dot.setText("");
            dot.setBackgroundColor(t.color);
            LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(14), dp(14));
            dotParams.setMargins(0, 0, dp(10), 0);
            row.addView(dot, dotParams);

            TextView name = new TextView(this);
            name.setText(t.name);
            name.setTextSize(15);
            name.setTextColor(TEXT);
            row.addView(name, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView edit = new TextView(this);
            edit.setText("Изменить");
            edit.setTextSize(13);
            edit.setTextColor(ACCENT);
            row.addView(edit);

            row.setOnClickListener(v -> editTagDialog(t));
            tagsList.addView(row);
        }
    }

    /** Создание (tag == null) или изменение тега: имя, цвет, удаление. */
    private void editTagDialog(final TagStore.Tag tag) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));

        final EditText input = new EditText(this);
        input.setHint("Название тега");
        input.setSingleLine(true);
        if (tag != null) {
            input.setText(tag.name);
        }
        box.addView(input);

        final int[] chosen = {tag == null ? TagStore.PALETTE[0] : tag.color};
        LinearLayout colors = new LinearLayout(this);
        colors.setOrientation(LinearLayout.HORIZONTAL);
        final java.util.List<TextView> swatches = new java.util.ArrayList<>();
        for (int color : TagStore.PALETTE) {
            TextView sw = new TextView(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(30), dp(30));
            lp.setMargins(dp(2), dp(10), dp(2), 0);
            sw.setLayoutParams(lp);
            sw.setBackgroundColor(color);
            sw.setAlpha(color == chosen[0] ? 1f : 0.35f);
            swatches.add(sw);
            final int c = color;
            sw.setOnClickListener(v -> {
                chosen[0] = c;
                for (TextView s2 : swatches) {
                    s2.setAlpha(0.35f);
                }
                sw.setAlpha(1f);
            });
            colors.addView(sw);
        }
        box.addView(colors);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(tag == null ? "Новый тег" : "Тег")
                .setView(box)
                .setNegativeButton("Отмена", null)
                .setPositiveButton(tag == null ? "Создать" : "Сохранить", (d, w) -> {
                    if (tag == null) {
                        TagStore.create(this, input.getText().toString(), chosen[0]);
                    } else {
                        TagStore.update(this, tag.id, input.getText().toString(), chosen[0]);
                    }
                    renderTags();
                });
        if (tag != null) {
            b.setNeutralButton("Удалить", (d, w) -> {
                TagStore.delete(this, tag.id);
                renderTags();
                toast("Тег удалён из справочника; в записях он остаётся");
            });
        }
        b.show();
    }

    private void section(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(17);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(TEXT);
        t.setPadding(0, dp(22), 0, dp(4));
        root.addView(t);
    }

    private TextView hint(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(MUTED);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private Button bigButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(TEXT);
        b.setBackground(roundBg(0xFFFFFFFF, 0xFFE5E7EB, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        lp.setMargins(0, dp(6), 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private Button smallButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(TEXT);
        b.setBackground(roundBg(0xFFFFFFFF, 0xFFE5E7EB, 10));
        b.setPadding(dp(10), 0, dp(10), 0);
        return b;
    }

    private GradientDrawable roundBg(int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radius));
        d.setStroke(dp(1), stroke);
        return d;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        // Постоянное уведомление могли смахнуть — дежурный сервис поднимаем заново.
        if (getSharedPreferences(KeyService.PREFS, MODE_PRIVATE)
                .getBoolean(StandbyService.KEY_SCREEN_OFF, true)) {
            StandbyService.ensureRunning(this);
        }
    }
}
