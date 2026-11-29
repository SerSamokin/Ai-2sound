package ru.samokhin.voicekey;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.VolumeProvider;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

/**
 * Дежурный режим «всегда готов» (v1.0.1-local).
 *
 * Пока экран включён, кнопку перехватывает KeyService (AccessibilityService).
 * При выключенном экране realme UI не доставляет события клавиш в службу
 * доступности, поэтому активной становится MediaSession с VolumeProvider:
 * система направляет громкость в неё, и двойное нажатие снова работает.
 *
 * Для удержания сессии в режиме сна:
 * - PARTIAL_WAKE_LOCK (телефон рабочий, расход батареи не критичен);
 * - тихая дорожка AudioTrack (нулевой буфер) — без неё realme UI считает,
 *   что воспроизведения нет, и «засыпает» сессию.
 */
public class StandbyService extends Service {

    public static final String ACTION_APPLY = "ru.samokhin.voicekey.STANDBY_APPLY";
    public static final String KEY_SCREEN_OFF = "screen_off_capture";
    private static final String TAG = "Standby";

    public static volatile boolean running = false;

    private MediaSession session;
    private PowerManager.WakeLock wakeLock;
    private AudioTrack silence;
    private volatile boolean silenceOn = false;
    private Thread silenceThread;
    private BroadcastReceiver screenReceiver;
    private boolean captureEnabled = false;
    /** Последняя команда «стоп» из MediaSession — чтобы не дублировать вибрацию. */
    private long lastMediaStopAt = 0L;

    @Override
    public void onCreate() {
        super.onCreate();
        ensureSession();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(RecordService.NOTIF_STANDBY, RecordService.standbyNotification(this));
        running = true;
        applySettings();
        return START_STICKY;
    }

    /** Включён ли перехват при погашенном экране (по умолчанию — да). */
    private void applySettings() {
        SharedPreferences p = getSharedPreferences(KeyService.PREFS, MODE_PRIVATE);
        boolean want = p.getBoolean(KEY_SCREEN_OFF, true);
        if (want && !captureEnabled) {
            enableCapture();
        } else if (!want && captureEnabled) {
            disableCapture();
        }
    }

    private void enableCapture() {
        captureEnabled = true;
        ensureSession();
        registerScreenReceiver();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) {
            activateSession();
        }
        Log.i(TAG, "перехват при выключенном экране включён");
    }

    private void disableCapture() {
        captureEnabled = false;
        deactivateSession();
        unregisterScreenReceiver();
        Log.i(TAG, "перехват при выключенном экране выключен");
    }

    private void ensureSession() {
        if (session != null) {
            return;
        }
        try {
            session = new MediaSession(this, "Ai2Sound");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                    | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setPlaybackToRemote(new VolumeProvider(
                    VolumeProvider.VOLUME_CONTROL_ABSOLUTE, 15, 7) {
                @Override
                public void onAdjustVolume(int direction) {
                    if (direction < 0) {
                        VolumeKeyRouter.onVolumeDown(StandbyService.this, "media");
                    } else if (direction > 0) {
                        long now = System.currentTimeMillis();
                        if (now - lastMediaStopAt > 500) {
                            lastMediaStopAt = now;
                            VolumeKeyRouter.onVolumeUp(StandbyService.this);
                        }
                    }
                }

                @Override
                public void onSetVolume(int volume) {
                    // Громкость не трогаем: кнопка используется как пуск/стоп записи.
                }
            });
            session.setPlaybackState(new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .build());
        } catch (Exception e) {
            Log.w(TAG, "MediaSession: " + e);
            session = null;
        }
    }

    private void activateSession() {
        try {
            // WakeLock только на время погашенного экрана: пока он выключен, процессор
            // не должен засыпать, иначе realme UI перестаёт доставлять кнопки.
            acquireWakeLock();
            if (session != null) {
                session.setActive(true);
            }
            startSilence();
        } catch (Exception e) {
            Log.w(TAG, "activate: " + e);
        }
    }

    private void deactivateSession() {
        try {
            if (session != null) {
                session.setActive(false);
            }
        } catch (Exception ignored) {
        }
        stopSilence();
        releaseWakeLock();
        VolumeKeyRouter.reset();
    }

    private void registerScreenReceiver() {
        if (screenReceiver != null) {
            return;
        }
        screenReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent == null ? null : intent.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                    VolumeKeyRouter.reset();
                    activateSession();
                } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                    deactivateSession();
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, filter);
            }
        } catch (Exception e) {
            screenReceiver = null;
            Log.w(TAG, "receiver: " + e);
        }
    }

    private void unregisterScreenReceiver() {
        if (screenReceiver == null) {
            return;
        }
        try {
            unregisterReceiver(screenReceiver);
        } catch (Exception ignored) {
        }
        screenReceiver = null;
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) {
                return;
            }
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Ai2Sound:standby");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) {
                wakeLock.acquire();
            }
        } catch (Exception e) {
            Log.w(TAG, "wakelock: " + e);
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
        wakeLock = null;
    }

    /** Нулевой аудиобуфер: удерживает MediaSession «играющей» в режиме сна. */
    private void startSilence() {
        if (silence != null) {
            return;
        }
        try {
            int rate = 16000;
            int minBuf = AudioTrack.getMinBufferSize(rate,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) {
                minBuf = 4096;
            }
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                track.release();
                return;
            }
            track.setVolume(0.01f);
            track.play();
            silence = track;
            silenceOn = true;
            final int chunk = minBuf;
            silenceThread = new Thread(() -> {
                short[] zeros = new short[chunk];
                while (silenceOn) {
                    AudioTrack t = silence;
                    if (t == null) {
                        break;
                    }
                    try {
                        t.write(zeros, 0, zeros.length);
                    } catch (Exception e) {
                        break;
                    }
                }
            }, "standby-silence");
            silenceThread.start();
        } catch (Exception e) {
            Log.w(TAG, "silence: " + e);
            silence = null;
        }
    }

    private void stopSilence() {
        silenceOn = false;
        Thread t = silenceThread;
        silenceThread = null;
        if (t != null) {
            try {
                t.interrupt();
            } catch (Exception ignored) {
            }
        }
        AudioTrack track = silence;
        silence = null;
        if (track != null) {
            try {
                track.pause();
                track.stop();
            } catch (Exception ignored) {
            }
            try {
                track.release();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        disableCapture();
        try {
            if (session != null) {
                session.release();
            }
        } catch (Exception ignored) {
        }
        session = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
