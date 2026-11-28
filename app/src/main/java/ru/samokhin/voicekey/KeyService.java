package ru.samokhin.voicekey;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

/** Ловит двойное нажатие кнопки «громкость вниз» и переключает запись. */
public class KeyService extends AccessibilityService {

    private static final long DOUBLE_MS = 650;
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
        Toast.makeText(this, "Голос по кнопке включён", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyEvent(event);
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            long now = System.currentTimeMillis();
            if (now - lastDown < DOUBLE_MS) {
                lastDown = 0L;
                Intent i = new Intent(this, RecordService.class);
                i.setAction(RecordService.ACTION_TOGGLE);
                startForegroundService(i);
                return true;
            }
            lastDown = now;
        }
        return super.onKeyEvent(event);
    }
}
