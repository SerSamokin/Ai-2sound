package ru.samokhin.voicekey;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Перехват двойного нажатия «громкость вниз» и плавающая панель записи.
 *
 * Панель рисуется поверх любых приложений и экрана блокировки через
 * TYPE_ACCESSIBILITY_OVERLAY: отдельное разрешение SYSTEM_ALERT_WINDOW не нужно.
 */
public class KeyService extends AccessibilityService {

    public static final String PREFS = "voicekey";
    public static final String KEY_LAST_PRESS = "last_press_ms";
    public static final String KEY_LAST_TRIGGER = "last_trigger_ms";

    private static volatile KeyService instance;
    /**
     * Сколько экранов холста открыто: плашка скрывается, пока счётчик больше нуля.
     * Счётчик, а не флаг: onStart новой активности приходит раньше onStop старой.
     */
    private static final java.util.concurrent.atomic.AtomicInteger suppressed = new java.util.concurrent.atomic.AtomicInteger();

    private WindowManager wm;
    private View panel;
    private TextView timerView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateTimer();
            ui.postDelayed(this, 1000L);
        }
    };

    private final RecordService.Listener recListener = new RecordService.Listener() {
        @Override
        public void onRecordingChanged(boolean recording) {
            if (recording) {
                showPanel();
            } else {
                hidePanel();
            }
        }
    };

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
        instance = this;
        RecordService.setListener(recListener);
        if (RecordService.recording) {
            showPanel(); // служба переподключилась во время записи
        }
        Toast.makeText(this, "Ai-2sound: перехват кнопки активен", Toast.LENGTH_SHORT).show();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        RecordService.clearListener(recListener);
        if (instance == this) {
            instance = null;
        }
        hidePanel();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        RecordService.clearListener(recListener);
        if (instance == this) {
            instance = null;
        }
        hidePanel();
        super.onDestroy();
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
            VolumeKeyRouter.onVolumeUp(this);
            return true; // поглощаем нажатие, громкость не меняется
        }

        if (event.getKeyCode() != KeyEvent.KEYCODE_VOLUME_DOWN
                || event.getAction() != KeyEvent.ACTION_DOWN
                || event.getRepeatCount() != 0) {
            return super.onKeyEvent(event);
        }

        long now = System.currentTimeMillis();
        prefs().edit().putLong(KEY_LAST_PRESS, now).apply();

        // Единый обработчик с MediaSession (StandbyService): двойное нажатие
        // срабатывает ровно один раз, даже если событие пришло из двух мест.
        if (VolumeKeyRouter.onVolumeDown(this, "accessibility")) {
            prefs().edit().putLong(KEY_LAST_TRIGGER, now).apply();
            return true; // поглощаем второе нажатие, чтобы не менялась громкость
        }
        return false; // первое нажатие отдаём системе — громкость работает как обычно
    }

    /**
     * Показать панель по просьбе дежурного сервиса: пользователь включил экран,
     * а запись идёт (или ещё открыто окно докидывания фото после «Стоп»).
     */
    public static void showPanelNow() {
        final KeyService s = instance;
        if (s == null) {
            return;
        }
        s.ui.post(() -> {
            if (instance != s) {
                return; // служба отключилась между постом и выполнением
            }
            if (RecordService.recording || SessionStore.activeRel(s) != null) {
                s.showPanel();
            }
        });
    }

    /**
     * Скрыть плашку на время открытого холста и вернуть её обратно.
     * Счётчик держится и при отсутствии службы — панель не всплывёт позже.
     */
    public static void setPanelSuppressed(boolean on) {
        int n = on ? suppressed.incrementAndGet() : suppressed.decrementAndGet();
        if (n < 0) {
            suppressed.set(0); // лишний onStop без парного onStart
            n = 0;
        }
        final boolean hide = n > 0;
        final KeyService s = instance;
        if (s == null) {
            return;
        }
        s.ui.post(() -> {
            if (instance != s) {
                return;
            }
            if (hide) {
                s.hidePanel();
            } else {
                s.showPanel();
            }
        });
    }

    /** Компактная плашка: таймер и кнопки «Холст», «Фото», «Стоп», «×». */
    private void showPanel() {
        if (suppressed.get() > 0) {
            return; // холст на экране: плашка ему мешает
        }
        if (!RecordService.recording) {
            // Плашка имеет смысл только при идущей записи: после «Стоп» и в окне
            // докидывания фото она висела с таймером 00:00 и не убиралась.
            hidePanel();
            return;
        }
        if (panel != null) {
            updateTimer();
            return;
        }
        try {
            wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm == null) {
                return;
            }
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setPadding(dp(10), dp(4), dp(10), dp(4));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xE6212121);
            bg.setCornerRadius(dp(20));
            bg.setStroke(dp(1), 0x66FFFFFF);
            box.setBackground(bg);

            timerView = new TextView(this);
            timerView.setTextColor(Color.WHITE);
            timerView.setTextSize(14);
            timerView.setTypeface(Typeface.MONOSPACE);
            timerView.setText("● 00:00");
            box.addView(timerView);

            box.addView(chip("Холст", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openDraw();
                }
            }));
            box.addView(chip("Фото", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openPhoto();
                }
            }));
            box.addView(chip("Стоп", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stopRecording();
                }
            }));
            box.addView(chip("×", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // «×» — принудительное закрытие: снимаем оверлей и останавливаем запись.
                    hidePanel();
                    stopRecording();
                }
            }));

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = dp(48);

            wm.addView(box, lp);
            panel = box;
            updateTimer();
            ui.postDelayed(ticker, 1000L);
        } catch (Exception e) {
            panel = null;
            timerView = null;
            try {
                Toast.makeText(this, "Панель недоступна: " + e.getClass().getSimpleName(),
                        Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {
            }
        }
    }

    private void hidePanel() {
        ui.removeCallbacks(ticker);
        if (panel != null && wm != null) {
            try {
                wm.removeView(panel);
            } catch (Exception ignored) {
            }
        }
        panel = null;
        timerView = null;
    }

    private void updateTimer() {
        TextView t = timerView;
        if (t == null) {
            return;
        }
        if (!RecordService.recording) {
            hidePanel(); // аварийное завершение/стоп без уведомления
            return;
        }
        long start = RecordService.startedAt;
        if (start <= 0L) {
            hidePanel();
            return;
        }
        long sec = (System.currentTimeMillis() - start) / 1000L;
        t.setText(String.format(java.util.Locale.US, "● %02d:%02d", sec / 60, sec % 60));
    }

    private Button chip(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setPadding(dp(8), dp(2), dp(8), dp(2));
        b.setOnClickListener(listener);
        return b;
    }

    private void openDraw() {
        try {
            Intent i = new Intent(this, DrawActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            toast("Не удалось открыть холст: " + e.getClass().getSimpleName());
        }
    }

    private void openPhoto() {
        try {
            Intent i = new Intent(this, PhotoActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } catch (Exception e) {
            toast("Не удалось открыть камеру: " + e.getClass().getSimpleName());
        }
    }

    private void stopRecording() {
        try {
            Intent stop = new Intent(this, RecordService.class);
            stop.setAction(RecordService.ACTION_STOP);
            startService(stop);
        } catch (Exception ignored) {
        }
    }

    private void toast(String text) {
        try {
            Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
    }

    private int dp(int value) {
        return (int) (getResources().getDisplayMetrics().density * value);
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }
}
