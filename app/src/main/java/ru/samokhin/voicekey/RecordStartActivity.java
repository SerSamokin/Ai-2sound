package ru.samokhin.voicekey;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

/**
 * Невидимый «мостик» для старта записи при погашенном экране.
 *
 * Android 14 не разрешает создавать foreground-сервис типа microphone из фона
 * (RECORD_AUDIO считается while-in-use), даже при исключении для служб доступности.
 * Поэтому сначала поднимается эта прозрачная активность: приложение становится
 * видимым, и RecordService стартует штатно. Экран не будится (turnScreenOn не
 * включаем) — активность сама закрывается через 0,8 секунды.
 */
public class RecordStartActivity extends Activity {

    private static final String TAG = "RecordStart";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean started = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(false);
        }
        View blank = new View(this);
        blank.setBackgroundColor(Color.TRANSPARENT);
        setContentView(blank);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (started) {
            return;
        }
        started = true;
        try {
            Intent i = new Intent(this, RecordService.class);
            i.setAction(RecordService.ACTION_TOGGLE);
            startForegroundService(i);
        } catch (Exception e) {
            Log.w(TAG, "старт записи: " + e);
            Diag.fail(this, "микрофон-сервис не стартовал: " + e.getClass().getSimpleName());
        }
        ui.postDelayed(this::finish, 800);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
