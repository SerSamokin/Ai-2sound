package ru.samokhin.voicekey;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Страница «Hermes»: задание по записи текстом или голосом и ответ ИИ.
 *
 * Обмен без сети — через файлы в папке записи (HermesStore): приложение кладёт
 * hermes_request_*.json/.txt, агент Hermes на телефоне забирает их по расписанию
 * и пишет hermes_reply_*.md рядом. Здесь же — история запросов и ответов.
 */
public class HermesActivity extends Activity {

    private static final int BG = 0xFFF4F5F7;
    private static final int TEXT = 0xFF1B1B1F;
    private static final int MUTED = 0xFF6B7280;
    private static final int ACCENT = 0xFF2F6FED;
    private static final int REQ_MIC = 71;

    private String rel;
    private LinearLayout history;
    private EditText task;
    private Switch withPhotos;
    private Switch withSketch;
    private Button voice;
    private TextView statusLine;

    private AudioRecord recorder;
    private Thread recordThread;
    private volatile boolean recording = false;
    private ByteArrayOutputStream pcmBuffer;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            reload();
            ui.postDelayed(this, 10000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        rel = getIntent() == null ? null : getIntent().getStringExtra(EventActivity.EXTRA_REL);
        if (rel == null) {
            toast("Запись не найдена");
            finish();
            return;
        }
        buildUi();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(28));
        scroll.addView(root);

        Button back = smallButton("‹ Назад");
        back.setOnClickListener(v -> finish());
        root.addView(back);

        TextView title = new TextView(this);
        title.setText("Hermes");
        title.setTextSize(24);
        title.setIncludeFontPadding(true);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        title.setPadding(0, dp(14), 0, dp(6));
        root.addView(title);

        SessionStore.Session s = SessionStore.load(this, rel);
        TextView sub = new TextView(this);
        sub.setTextSize(13);
        sub.setTextColor(MUTED);
        if (s != null) {
            sub.setText(new SimpleDateFormat("d MMMM yyyy, HH:mm", new Locale("ru"))
                    .format(new Date(s.startedAt))
                    + (s.title == null || s.title.isEmpty() ? "" : " · " + s.title));
        }
        root.addView(sub);

        root.addView(hint("Задание проверит Hermes: текст заметки, расшифровки, фото и рисунки "
                + "с холста. Обмен идёт через файлы записи, без сети; ответ обычно появляется "
                + "в течение нескольких минут."));
        root.addView(hint("Что можно спросить: «Сделай резюме и выпиши задачи со сроками», "
                + "«Проверь, нет ли противоречий между текстом и фото», "
                + "«Что на рисунках и как связано с текстом?»"));

        task = new EditText(this);
        task.setHint("Что проверить или сделать с этой записью?");
        task.setTextSize(15);
        task.setMinLines(3);
        task.setGravity(Gravity.TOP | Gravity.START);
        task.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        task.setBackground(roundBg(0xFFFFFFFF, 0xFFE5E7EB, 12));
        task.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.setMargins(0, dp(12), 0, 0);
        root.addView(task, tp);

        // Готовые примеры заданий — одно касание, чтобы не набирать текст.
        String[] samples = {
                "Сделай резюме записи и выпиши все задачи с датами и сроками.",
                "Проверь запись на противоречия: совпадает ли текст с фото и рисунками.",
                "Выдели только поручения и напоминания, отметь, чего не хватает."
        };
        for (final String sample : samples) {
            Button chip = smallButton("＋ " + (sample.length() > 34
                    ? sample.substring(0, 34) + "…" : sample));
            chip.setOnClickListener(v -> {
                task.setText(sample);
                task.setSelection(task.getText().length());
            });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            cp.setMargins(0, dp(6), 0, 0);
            root.addView(chip, cp);
        }

        voice = smallButton("🎤 Сказать голосом");
        voice.setOnClickListener(v -> toggleVoice());
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        vp.setMargins(0, dp(8), 0, 0);
        root.addView(voice, vp);

        withPhotos = new Switch(this);
        withPhotos.setText("Приложить фото");
        withPhotos.setTextSize(14);
        withPhotos.setChecked(true);
        withPhotos.setTextColor(TEXT);
        root.addView(withPhotos);

        withSketch = new Switch(this);
        withSketch.setText("Приложить рисунки с холста");
        withSketch.setTextSize(14);
        withSketch.setChecked(true);
        withSketch.setTextColor(TEXT);
        root.addView(withSketch);

        Button send = new Button(this);
        send.setText("Спросить Hermes");
        send.setAllCaps(false);
        send.setTextSize(15);
        send.setTextColor(Color.WHITE);
        send.setBackground(roundBg(ACCENT, ACCENT, 12));
        send.setOnClickListener(v -> sendRequest());
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(50));
        sp.setMargins(0, dp(12), 0, 0);
        root.addView(send, sp);

        statusLine = new TextView(this);
        statusLine.setTextSize(13);
        statusLine.setTextColor(MUTED);
        statusLine.setPadding(0, dp(10), 0, 0);
        root.addView(statusLine);

        TextView header = new TextView(this);
        header.setText("Запросы и ответы");
        header.setTextSize(17);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setTextColor(TEXT);
        header.setPadding(0, dp(20), 0, dp(6));
        root.addView(header);

        history = new LinearLayout(this);
        history.setOrientation(LinearLayout.VERTICAL);
        root.addView(history);

        setContentView(scroll);
        reload();
    }

    private void sendRequest() {
        String text = task.getText().toString().trim();
        if (text.isEmpty()) {
            toast("Напишите или скажите задание");
            return;
        }
        HermesStore.create(this, rel, text, withPhotos.isChecked(), withSketch.isChecked());
        task.setText("");
        toast("Задание отправлено Hermes");
        reload();
    }

    private void reload() {
        if (history == null) {
            return;
        }
        List<HermesStore.Request> items = HermesStore.list(this, rel);
        history.removeAllViews();
        if (items.isEmpty()) {
            history.addView(hint("Пока нет заданий. Напишите, что проверить, и нажмите «Спросить Hermes»."));
            statusLine.setText("");
            return;
        }
        int pending = 0;
        for (HermesStore.Request r : items) {
            if (HermesStore.STATUS_PENDING.equals(r.status)
                    || HermesStore.STATUS_WORKING.equals(r.status)) {
                pending++;
            }
            history.addView(card(r));
        }
        statusLine.setText(pending > 0
                ? "Ожидают ответа: " + pending + " · страница обновляется сама"
                : "Все задания обработаны");
    }

    private View card(HermesStore.Request r) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(0xFFFFFFFF, 0xFFE5E7EB, 14));
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(8), 0, 0);
        box.setLayoutParams(lp);

        TextView head = new TextView(this);
        head.setTextSize(12);
        head.setTextColor(MUTED);
        head.setText(timeOf(r.id) + " · " + statusText(r.status));
        box.addView(head);

        TextView taskView = new TextView(this);
        taskView.setText(r.task);
        taskView.setTextSize(15);
        taskView.setTextColor(TEXT);
        taskView.setPadding(0, dp(4), 0, 0);
        box.addView(taskView);

        if (!r.reply.isEmpty()) {
            TextView reply = new TextView(this);
            reply.setText(r.reply);
            reply.setTextSize(14);
            reply.setTextColor(0xFF374151);
            reply.setPadding(0, dp(10), 0, 0);
            box.addView(reply);
        } else if (!r.error.isEmpty()) {
            TextView err = new TextView(this);
            err.setText("Ошибка: " + r.error);
            err.setTextSize(13);
            err.setTextColor(0xFFC62828);
            err.setPadding(0, dp(8), 0, 0);
            box.addView(err);
        }
        return box;
    }

    private String statusText(String status) {
        switch (status) {
            case HermesStore.STATUS_PENDING:
                return "ожидает Hermes";
            case HermesStore.STATUS_WORKING:
                return "Hermes анализирует";
            case HermesStore.STATUS_DONE:
                return "готово";
            case HermesStore.STATUS_ERROR:
                return "ошибка";
            default:
                return status;
        }
    }

    private String timeOf(String id) {
        try {
            Date d = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(id);
            return new SimpleDateFormat("d MMM, HH:mm", new Locale("ru")).format(d);
        } catch (Exception e) {
            return id;
        }
    }

    // ------------------------------------------------------- голосовой ввод

    private void toggleVoice() {
        if (recording) {
            stopVoice();
        } else {
            startVoice();
        }
    }

    private void startVoice() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        try {
            int rate = 16000;
            int minBuf = AudioRecord.getMinBufferSize(rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) {
                minBuf = 4096;
            }
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2);
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                toast("Микрофон недоступен");
                recorder = null;
                return;
            }
            pcmBuffer = new ByteArrayOutputStream();
            recorder.startRecording();
            recording = true;
            voice.setText("■ Остановить");
            final AudioRecord rec = recorder;
            final int bufSize = minBuf;
            recordThread = new Thread(() -> {
                byte[] buf = new byte[bufSize];
                while (recording) {
                    int n = rec.read(buf, 0, buf.length);
                    if (n > 0) {
                        pcmBuffer.write(buf, 0, n);
                    }
                }
            }, "voice-task");
            recordThread.start();
            ui.postDelayed(this::limitVoice, 60000);
        } catch (Exception e) {
            recording = false;
            toast("Не смог включить микрофон: " + e.getClass().getSimpleName());
        }
    }

    private void limitVoice() {
        if (recording) {
            stopVoice();
            toast("Хватит, распознаю сказанное");
        }
    }

    private void stopVoice() {
        recording = false;
        voice.setText("🎤 Сказать голосом");
        try {
            if (recorder != null) {
                recorder.stop();
                recorder.release();
            }
        } catch (Exception ignored) {
        }
        recorder = null;
        byte[] bytes = pcmBuffer == null ? new byte[0] : pcmBuffer.toByteArray();
        pcmBuffer = null;
        if (bytes.length < 3200) {
            toast("Слишком коротко");
            return;
        }
        short[] pcm = new short[bytes.length / 2];
        for (int i = 0; i < pcm.length; i++) {
            pcm[i] = (short) ((bytes[i * 2] & 0xFF) | (bytes[i * 2 + 1] << 8));
        }
        toast("Распознаю…");
        new Thread(() -> {
            String text = "";
            try {
                text = Asr.recognizePcm(this, pcm);
            } catch (Exception e) {
                Diag.fail(this, "голосовое задание: " + e.getClass().getSimpleName());
            }
            final String result = text;
            runOnUiThread(() -> {
                if (result == null || result.trim().isEmpty()) {
                    toast("Не расслышал — наберите текстом");
                    return;
                }
                String current = task.getText().toString().trim();
                task.setText(current.isEmpty() ? result : current + " " + result);
                task.setSelection(task.getText().length());
            });
        }, "voice-recognize").start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoice();
        }
    }

    // --------------------------------------------------------------- вид

    private TextView hint(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(MUTED);
        t.setPadding(0, dp(8), 0, 0);
        return t;
    }

    private Button smallButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(TEXT);
        b.setBackground(roundBg(0xFFFFFFFF, 0xFFE5E7EB, 10));
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinHeight(dp(40));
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
        reload();
        ui.postDelayed(poll, 10000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(poll);
        if (recording) {
            stopVoice();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        if (recorder != null) {
            try {
                recorder.release();
            } catch (Exception ignored) {
            }
            recorder = null;
        }
    }
}
