package ru.samokhin.voicekey;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Поднимает дежурный сервис после перезагрузки телефона. */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) {
            return;
        }
        if (action.equals(Intent.ACTION_BOOT_COMPLETED)
                || action.equals(Intent.ACTION_LOCKED_BOOT_COMPLETED)
                || action.equals("android.intent.action.QUICKBOOT_POWERON")
                || action.equals("com.htc.intent.action.QUICKBOOT_POWERON")) {
            try {
                context.startForegroundService(new Intent(context, StandbyService.class));
            } catch (Exception ignored) {
            }
        }
    }
}
