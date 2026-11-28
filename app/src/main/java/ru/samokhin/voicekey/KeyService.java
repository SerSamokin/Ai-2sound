package ru.samokhin.voicekey;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

/**
 * Перехват двойного нажатия «громкость вниз».
 *
 * Флаг фильтрации клавиш ставится и в XML-конфиге, и здесь в onServiceConnected:
 * на части прошивок XML-флаг теряется при переподключении службы.
 */
public class KeyService extends AccessibilityService {

    public static final String PREFS = "voicekey";
    public static final String KEY_LAST_PRESS = "last_press_ms";
    public static final String KEY_LAST_TRIGGER = "last_trigger_ms";

    private static final long DOUBLE_MS = 700;
    private long lastDown = 0L;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // не используется
    }

    @Override
    public void onInterrupt() {
        // не используется
    }

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                setServiceInfo(info);
            }
        } catch (Exception ignored) {
        }
        Toast.makeText(this, "Ai-2sound: перехват кнопки активен", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        // Одно нажатие «громкость вверх» во время записи — стоп.
        if (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP
                && event.getAction() == KeyEvent.ACTION_DOWN
                && event.getRepeatCount() == 0) {
            if (!RecordService.recording) {
                return false; // запись не идёт — кнопка работает штатно
            }
            prefs().edit().putLong(KEY_LAST_TRIGGER, System.currentTimeMillis()).apply();
            Intent stop = new Intent(this, RecordService.class);
            stop.setAction(RecordService.ACTION_STOP);
            try {
                startService(stop);
            } catch (Exception ignored) {
            }
            return true; // поглощаем нажатие, громкость не меняется
        }

        if (event.getKeyCode() != KeyEvent.KEYCODE_VOLUME_DOWN
                || event.getAction() != KeyEvent.ACTION_DOWN
                || event.getRepeatCount() != 0) {
            return super.onKeyEvent(event);
        }

        long now = System.currentTimeMillis();
        prefs().edit().putLong(KEY_LAST_PRESS, now).apply();

        if (lastDown != 0L && now - lastDown < DOUBLE_MS) {
            lastDown = 0L;
            prefs().edit().putLong(KEY_LAST_TRIGGER, now).apply();
            Intent i = new Intent(this, RecordService.class);
            i.setAction(RecordService.ACTION_TOGGLE);
            startForegroundService(i);
            return true; // поглощаем второе нажатие, чтобы не менялась громкость
        }

        lastDown = now;
        return false; // первое нажатие отдаём системе — громкость работает как обычно
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }
}
