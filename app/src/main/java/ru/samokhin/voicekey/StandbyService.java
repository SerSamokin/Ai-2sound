package ru.samokhin.voicekey;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/**
 * Дежурный foreground-сервис: держит процесс приложения живым,
 * чтобы HyperOS не выгружала его и служба доступности оставалась подключённой.
 */
public class StandbyService extends Service {

    public static volatile boolean running = false;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(RecordService.NOTIF_STANDBY, RecordService.standbyNotification(this));
        running = true;
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
