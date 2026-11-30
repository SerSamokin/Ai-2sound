package ru.samokhin.voicekey;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Карточка события: плеер, текст расшифровки, галерея, «Поделиться». */
public class EventActivity extends Activity {

    public static final String EXTRA_REL = "rel";

    private static final int BG = 0xFFF4F5F7;
    private static final int TEXT = 0xFF1B1B1F;
    private static final int MUTED = 0xFF6B7280;
    private static final int ACCENT = 0xFF2F6FED;

    private String rel;
    private SessionStore.Session session;

    private LinearLayout root;
    private TextView titleView;
    private TextView infoView;
    private TextView statusView;
    private EditText textView;
    private Button playButton;
    private Button restoreButton;
    private LinearLayout sourceRow;
    private Button applySource;
    private android.widget.ProgressBar progress;
    private String viewSource = "note";
    private boolean applyOffered = false;
    private boolean polling = false;
    private SeekBar seekBar;
    private MediaPlayer player;
    private boolean prepared = false;
    private boolean galleryBuilt = false;
    private LinearLayout tagsBox;
    private final java.util.List<TagStore.Tag> currentTags = new java.util.ArrayList<>();

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            ui.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        rel = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_REL);
        if (rel == null) {
            toast("Запись не найдена");
            finish();
            return;
        }
        buildUi();
        load();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(28));
        scroll.addView(root);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        Button back = smallButton("‹ Назад");
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        Button share = smallButton("Поделиться");
        share.setOnClickListener(v -> share());
        LinearLayout.LayoutParams shareParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        shareParams.setMargins(dp(8), 0, 0, 0);
        bar.addView(share, shareParams);
        Button delete = smallButton("Удалить");
        delete.setOnClickListener(v -> confirmDelete());
        LinearLayout.LayoutParams delParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        delParams.setMargins(dp(8), 0, 0, 0);
        bar.addView(delete, delParams);
        root.addView(bar);

        titleView = new TextView(this);
        titleView.setTextSize(22);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(TEXT);
        titleView.setPadding(0, dp(14), 0, dp(4));
        root.addView(titleView);

        infoView = new TextView(this);
        infoView.setTextSize(13);
        infoView.setTextColor(MUTED);
        root.addView(infoView);

        tagsBox = new LinearLayout(this);
        tagsBox.setOrientation(LinearLayout.VERTICAL);
        tagsBox.setPadding(0, dp(10), 0, 0);
        root.addView(tagsBox);

        // Плеер
        LinearLayout playerBox = new LinearLayout(this);
        playerBox.setOrientation(LinearLayout.HORIZONTAL);
        playerBox.setGravity(Gravity.CENTER_VERTICAL);
        playerBox.setPadding(0, dp(12), 0, 0);
        playButton = new Button(this);
        playButton.setText("▶");
        playButton.setTextSize(18);
        playButton.setAllCaps(false);
        playButton.setOnClickListener(v -> togglePlay());
        playerBox.addView(playButton);
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        playerBox.addView(seekBar, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(playerBox);

        statusView = new TextView(this);
        statusView.setTextSize(12);
        statusView.setTextColor(MUTED);
        statusView.setPadding(0, dp(6), 0, dp(6));
        root.addView(statusView);

        progress = new android.widget.ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6)));

        HorizontalScrollView sourceScroll = new HorizontalScrollView(this);
        sourceScroll.setHorizontalScrollBarEnabled(false);
        sourceRow = new LinearLayout(this);
        sourceRow.setOrientation(LinearLayout.HORIZONTAL);
        sourceScroll.addView(sourceRow);
        root.addView(sourceScroll);

        applySource = smallButton("Применить к заметке");
        applySource.setVisibility(View.GONE);
        applySource.setOnClickListener(v -> applyViewedSource());
        LinearLayout.LayoutParams asParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        asParams.setMargins(0, dp(4), 0, 0);
        root.addView(applySource, asParams);

        textView = new EditText(this);
        textView.setHint("Текст расшифровки");
        textView.setTextSize(15);
        textView.setTextColor(TEXT);
        textView.setGravity(Gravity.TOP | Gravity.START);
        textView.setMinLines(6);
        textView.setBackground(roundBg(0xFFFFFFFF, 0xFFE5E7EB, 12));
        textView.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.setMargins(0, dp(8), 0, 0);
        root.addView(textView, tp);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button save = smallButton("Сохранить");
        save.setOnClickListener(v -> saveEdit());
        buttons.addView(save);
        Button copy = smallButton("Копировать");
        copy.setOnClickListener(v -> copyText());
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.setMargins(dp(8), 0, 0, 0);
        buttons.addView(copy, cp);
        Button again = smallButton("Расшифровать заново");
        again.setOnClickListener(v -> retry());
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ap.setMargins(dp(8), 0, 0, 0);
        buttons.addView(again, ap);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bp.setMargins(0, dp(10), 0, 0);
        root.addView(buttons, bp);

        Button extract = smallButton("Данные из текста");
        extract.setOnClickListener(v -> {
            Intent i = new Intent(this, ExtractedDataActivity.class);
            i.putExtra(EXTRA_REL, rel);
            startActivity(i);
        });
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ep.setMargins(0, dp(8), 0, 0);
        root.addView(extract, ep);

        // Whisper: быстрая (base, в APK) и точная (small, скачивается) модели.
        LinearLayout whisperRow = new LinearLayout(this);
        whisperRow.setOrientation(LinearLayout.HORIZONTAL);
        Button fast = smallButton("Whisper быстро");
        fast.setOnClickListener(v -> startWhisper(WhisperModels.BASE));
        whisperRow.addView(fast);
        Button accurate = smallButton("Whisper точно");
        accurate.setOnClickListener(v -> startWhisper(WhisperModels.SMALL));
        LinearLayout.LayoutParams ap2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ap2.setMargins(dp(8), 0, 0, 0);
        whisperRow.addView(accurate, ap2);
        LinearLayout.LayoutParams wrp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wrp.setMargins(0, dp(8), 0, 0);
        root.addView(whisperRow, wrp);

        restoreButton = smallButton("Вернуть предыдущую версию");
        restoreButton.setVisibility(View.GONE);
        restoreButton.setOnClickListener(v -> restoreVersion());
        LinearLayout.LayoutParams rp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp2.setMargins(0, dp(8), 0, 0);
        root.addView(restoreButton, rp2);

        setContentView(scroll);
    }

    private void load() {
        new Thread(() -> {
            SessionStore.Session s = SessionStore.load(this, rel);
            String text = s == null ? "" : SessionStore.transcript(this, s);
            runOnUiThread(() -> {
                if (s == null) {
                    toast("Запись не найдена в архиве");
                    finish();
                    return;
                }
                session = s;
                bind(text);
            });
        }, "event-load").start();
    }

    private void bind(String text) {
        titleView.setText(session.title != null && !session.title.trim().isEmpty()
                ? session.title
                : new SimpleDateFormat("d MMMM yyyy, HH:mm", new Locale("ru"))
                .format(new Date(session.startedAt)));
        infoView.setText(new SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", new Locale("ru"))
                .format(new Date(session.startedAt))
                + (session.durationSec > 0 ? "  ·  " + formatDuration(session.durationSec) : ""));
        currentTags.clear();
        currentTags.addAll(session.tags);
        renderTags();
        viewSource = "note";
        renderSources();
        boolean busy = SessionStore.STATUS_PENDING.equals(session.transcriptStatus)
                || SessionStore.STATUS_PENDING.equals(session.whisperStatus)
                || "working".equals(session.whisperStatus);
        if (progress != null) {
            progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        }
        if (busy && !polling) {
            polling = true;
            ui.postDelayed(this::pollOnce, 2500);
        }
        if (restoreButton != null) {
            restoreButton.setVisibility(SessionStore.hasNoteBackup(this, rel)
                    ? View.VISIBLE : View.GONE);
        }
        offerApplyIfNeeded();
        textView.setText(text == null ? "" : text);
        statusView.setText(statusText());
        buildGallery();
        preparePlayer();
    }

    private String statusText() {
        String st = session.transcriptStatus == null ? SessionStore.STATUS_NONE : session.transcriptStatus;
        switch (st) {
            case SessionStore.STATUS_DONE:
                return "Расшифровка готова (офлайн)";
            case SessionStore.STATUS_PENDING:
                return "Расшифровка ожидает…";
            case SessionStore.STATUS_FAILED:
                return "Расшифровка не удалась — нажмите «Расшифровать заново»";
        }
        String whisper = whisperInfo();
        if (!whisper.isEmpty()) {
            return baseStatusText() + "\n" + whisper;
        }
        return baseStatusText();
    }

    private String baseStatusText() {
        String st = session.transcriptStatus == null ? SessionStore.STATUS_NONE : session.transcriptStatus;
        switch (st) {
            case SessionStore.STATUS_DONE:
                return "Расшифровка готова (офлайн)";
            case SessionStore.STATUS_PENDING:
                return "Расшифровка ожидает…";
            case SessionStore.STATUS_FAILED:
                return "Расшифровка не удалась — нажмите «Расшифровать заново»";
            default:
                return "Аудио нет";
        }
    }

    /** Строка про Whisper: модель, время работы и выигрыш VAD. */
    private String whisperInfo() {
        if (session == null || session.whisperStatus == null || session.whisperStatus.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("Whisper ").append(session.whisperModel).append(": ");
        switch (session.whisperStatus) {
            case "done":
                sb.append("готов");
                break;
            case "pending":
                sb.append("идёт");
                break;
            case "failed":
                sb.append("речь не распознана");
                break;
            default:
                sb.append(session.whisperStatus);
        }
        if (session.whisperSeconds > 0) {
            sb.append(" · ").append(session.whisperSeconds).append(" с");
        }
        if (session.whisperAudioSec > 0 && session.whisperVadSec > 0) {
            sb.append(" · аудио ").append(duration(session.whisperAudioSec))
                    .append(", после VAD ").append(duration(session.whisperVadSec));
        }
        if (session.editedByUser) {
            sb.append(" · заметка правилась вручную");
        }
        return sb.toString();
    }

    private void buildGallery() {
        List<SessionStore.Entry> images = session.images();
        if (images.isEmpty() || galleryBuilt) {
            return;
        }
        galleryBuilt = true;
        TextView header = new TextView(this);
        header.setText("Вложения (" + images.size() + ")");
        header.setTextSize(13);
        header.setTextColor(MUTED);
        header.setPadding(0, dp(14), 0, dp(6));
        root.addView(header);

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        for (SessionStore.Entry e : images) {
            ImageView view = new ImageView(this);
            view.setScaleType(ImageView.ScaleType.CENTER_CROP);
            view.setBackground(roundBg(0xFFE5E7EB, 0xFFE5E7EB, 10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(110), dp(110));
            lp.setMargins(0, 0, dp(8), 0);
            view.setLayoutParams(lp);
            strip.addView(view);
            loadThumb(e.uri, view);
            view.setOnClickListener(v -> showFull(e.uri));
        }
        scroll.addView(strip);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sp.setMargins(0, dp(2), 0, 0);
        root.addView(scroll, sp);
    }

    private void loadThumb(Uri uri, ImageView view) {
        new Thread(() -> {
            Bitmap bmp = null;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 3;
                bmp = BitmapFactory.decodeStream(in, null, o);
            } catch (Exception ignored) {
            }
            Bitmap result = bmp;
            runOnUiThread(() -> {
                if (result != null) {
                    view.setImageBitmap(result);
                }
            });
        }, "thumb").start();
    }

    private void showFull(Uri uri) {
        new Thread(() -> {
            Bitmap bmp = null;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                bmp = BitmapFactory.decodeStream(in);
            } catch (Exception ignored) {
            }
            Bitmap result = bmp;
            runOnUiThread(() -> {
                if (result == null) {
                    toast("Не удалось открыть снимок");
                    return;
                }
                Dialog d = new Dialog(this);
                d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
                FrameLayout frame = new FrameLayout(this);
                frame.setBackgroundColor(Color.BLACK);
                ImageView image = new ImageView(this);
                image.setImageBitmap(result);
                image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                frame.addView(image, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                frame.setOnClickListener(v -> d.dismiss());
                d.setContentView(frame);
                if (d.getWindow() != null) {
                    d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
                    d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT);
                }
                d.show();
            });
        }, "full-image").start();
    }

    // ----------------------------------------------------------- теги

    /** Чипсы источников текста: заметка, Vosk, Whisper base/small. */
    private void renderSources() {
        if (sourceRow == null) {
            return;
        }
        sourceRow.removeAllViews();
        String[][] all = {
                {"note", "Заметка"},
                {"vosk", "Vosk"},
                {"base", "Whisper base"},
                {"small", "Whisper small"}
        };
        for (String[] item : all) {
            final String key = item[0];
            if (!"note".equals(key) && !SessionStore.hasSource(this, rel, key)) {
                continue;
            }
            boolean active = viewSource.equals(key);
            TextView chip = tagChip(item[1], active ? ACCENT : 0xFFEDEFF3,
                    active ? Color.WHITE : TEXT);
            chip.setOnClickListener(v -> {
                viewSource = key;
                textView.setText(SessionStore.sourceText(this, rel, key));
                renderSources();
            });
            sourceRow.addView(chip);
        }
        if (applySource != null) {
            applySource.setVisibility("note".equals(viewSource) ? View.GONE : View.VISIBLE);
        }
    }

    private void applyViewedSource() {
        final String text = textView.getText().toString();
        final String source = viewSource;
        final String target = rel;
        new Thread(() -> {
            SessionStore.applyTextToNote(this, target, text, source);
            runOnUiThread(() -> {
                toast("Текст применён к заметке");
                viewSource = "note";
                load();
            });
        }, "apply-source").start();
    }

    private void renderTags() {
        if (tagsBox == null) {
            return;
        }
        tagsBox.removeAllViews();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        java.util.List<TagStore.Tag> all = TagStore.all(this);
        for (final TagStore.Tag tag : all) {
            boolean active = hasTag(tag);
            TextView chip = tagChip(tag.name, active ? tag.color : 0xFFEDEFF3,
                    active ? Color.WHITE : TEXT);
            chip.setOnClickListener(v -> toggleTag(tag));
            row.addView(chip);
        }
        TextView add = tagChip("+ Новый тег", 0xFFFFFFFF, ACCENT);
        add.setOnClickListener(v -> newTagDialog());
        row.addView(add);

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        tagsBox.addView(scroll);
    }

    private TextView tagChip(String text, int bg, int textColor) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(13);
        v.setPadding(dp(12), dp(7), dp(12), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(6), dp(4));
        v.setLayoutParams(lp);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(16));
        d.setStroke(dp(1), bg == 0xFFFFFFFF ? 0xFFD7DAE0 : bg);
        v.setBackground(d);
        v.setTextColor(textColor);
        return v;
    }

    private boolean hasTag(TagStore.Tag tag) {
        for (TagStore.Tag t : currentTags) {
            if (!t.id.isEmpty() && t.id.equals(tag.id)) {
                return true;
            }
            if (t.name.equalsIgnoreCase(tag.name)) {
                return true;
            }
        }
        return false;
    }

    private void toggleTag(TagStore.Tag tag) {
        boolean removed = false;
        for (int i = 0; i < currentTags.size(); i++) {
            TagStore.Tag t = currentTags.get(i);
            if ((!t.id.isEmpty() && t.id.equals(tag.id))
                    || t.name.equalsIgnoreCase(tag.name)) {
                currentTags.remove(i);
                removed = true;
                break;
            }
        }
        if (!removed) {
            currentTags.add(tag);
        }
        persistTags();
        renderTags();
    }

    private void persistTags() {
        final java.util.List<TagStore.Tag> snapshot = new java.util.ArrayList<>(currentTags);
        final String target = rel;
        new Thread(() -> SessionStore.setTags(this, target, snapshot), "save-tags").start();
    }

    private void newTagDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));

        final EditText input = new EditText(this);
        input.setHint("Название тега");
        input.setSingleLine(true);
        box.addView(input);

        final int[] chosen = {TagStore.PALETTE[0]};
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
        box.addView(hint("Цвет можно выбрать касанием."));

        new AlertDialog.Builder(this)
                .setTitle("Новый тег")
                .setView(box)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Создать", (d, w) -> {
                    TagStore.Tag tag = TagStore.create(this, input.getText().toString(), chosen[0]);
                    if (tag == null) {
                        toast("Введите название тега");
                        return;
                    }
                    if (!hasTag(tag)) {
                        currentTags.add(tag);
                    }
                    persistTags();
                    renderTags();
                })
                .show();
    }

    private TextView hint(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(MUTED);
        t.setPadding(0, dp(6), 0, 0);
        return t;
    }

    // ------------------------------------------------------------- плеер

    private void preparePlayer() {
        SessionStore.Entry audio = session.audio();
        if (audio == null) {
            playButton.setEnabled(false);
            playButton.setText("—");
            seekBar.setEnabled(false);
            return;
        }
        releasePlayer();
        try {
            player = new MediaPlayer();
            player.setDataSource(this, audio.uri);
            player.setOnPreparedListener(mp -> {
                prepared = true;
                playButton.setEnabled(true);
                seekBar.setEnabled(true);
            });
            player.setOnCompletionListener(mp -> {
                playButton.setText("▶");
                updateProgress();
            });
            player.prepareAsync();
        } catch (Exception e) {
            prepared = false;
            playButton.setEnabled(false);
            toast("Аудио недоступно");
            return;
        }
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && prepared && player != null) {
                    try {
                        player.seekTo((int) (player.getDuration() * progress / 1000.0));
                    } catch (Exception ignored) {
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
            }
        });
    }

    private void togglePlay() {
        if (player == null || !prepared) {
            return;
        }
        try {
            if (player.isPlaying()) {
                player.pause();
                playButton.setText("▶");
                ui.removeCallbacks(ticker);
            } else {
                player.start();
                playButton.setText("⏸");
                ui.post(ticker);
            }
        } catch (Exception ignored) {
        }
    }

    private void updateProgress() {
        if (player == null || !prepared) {
            return;
        }
        try {
            int dur = player.getDuration();
            int pos = player.getCurrentPosition();
            if (dur > 0) {
                seekBar.setProgress((int) (pos * 1000L / dur));
            }
        } catch (Exception ignored) {
        }
    }

    private void releasePlayer() {
        ui.removeCallbacks(ticker);
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            player.release();
        }
        player = null;
        prepared = false;
    }

    // ------------------------------------------------------------ действия

    private String duration(int sec) {
        return String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
    }

    /** Пока идёт расшифровка — подтягиваем состояние каждые 2,5 с. */
    private void pollOnce() {
        polling = false;
        if (isFinishing() || isDestroyed()) {
            return;
        }
        load();
    }

    private void startWhisper(String model) {
        if (session == null || !session.hasAudio()) {
            toast("В записи нет аудио");
            return;
        }
        if (WhisperModels.SMALL.equals(model) && !WhisperModels.ready(this, model)) {
            new AlertDialog.Builder(this)
                    .setTitle("Модель small не скачана")
                    .setMessage("Точная модель занимает ~181 МБ. Скачать один раз по Wi-Fi? "
                            + "Дальше распознавание работает полностью офлайн.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Скачать", (d, w) -> {
                        ModelDownloadService.start(this);
                        toast("Загрузка пошла — прогресс в шторке");
                    })
                    .show();
            return;
        }
        applyOffered = true; // не мешать диалогом во время запуска
        WhisperService.start(this, rel, model);
        statusView.setText("Распознавание (" + model + ") запущено…");
        ui.postDelayed(this::load, 5000);
    }

    private void restoreVersion() {
        final String target = rel;
        new Thread(() -> {
            SessionStore.restoreNoteBackup(this, target);
            runOnUiThread(() -> {
                toast("Вернул предыдущую версию");
                load();
            });
        }, "restore-note").start();
    }

    /** Если пользователь правил текст вручную, новый Whisper-результат не применяем молча. */
    private void offerApplyIfNeeded() {
        if (applyOffered || session == null) {
            return;
        }
        if (!"done".equals(session.whisperStatus)) {
            return;
        }
        if (!session.editedByUser || session.appliedToNote) {
            return;
        }
        String whisper = SessionStore.whisperText(this, rel, session.whisperModel);
        if (whisper.trim().isEmpty()) {
            return;
        }
        applyOffered = true;
        new AlertDialog.Builder(this)
                .setTitle("Готов результат Whisper")
                .setMessage("Вы правили текст вручную — новый результат не заменял заметку. "
                        + "Что сделать?")
                .setNegativeButton("Скрыть", null)
                .setNeutralButton("Добавить в конец", (d, w) -> {
                    SessionStore.applyWhisper(this, rel, "append");
                    load();
                })
                .setPositiveButton("Заменить текст", (d, w) -> {
                    SessionStore.applyWhisper(this, rel, "replace");
                    load();
                })
                .show();
    }

    private void saveEdit() {
        String text = textView.getText().toString().trim();
        new Thread(() -> {
            SessionStore.saveEditedTranscript(this, rel, text);
            runOnUiThread(() -> {
                toast("Текст сохранён");
                load();
            });
        }, "save-edit").start();
    }

    private void copyText() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Ai-2sound", formattedText()));
            toast("Дата, теги и текст скопированы");
        }
    }

    /** Оформление записи для «Поделиться» и буфера: дата/время, теги, расшифровка. */
    private String formattedText() {
        StringBuilder sb = new StringBuilder();
        if (session != null) {
            sb.append(new SimpleDateFormat("d MMMM yyyy, HH:mm", new Locale("ru"))
                    .format(new Date(session.startedAt)));
            if (session.durationSec > 0) {
                sb.append(" · ").append(formatDuration(session.durationSec));
            }
        }
        if (!currentTags.isEmpty()) {
            sb.append("\nТеги: ");
            for (int i = 0; i < currentTags.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(currentTags.get(i).name);
            }
        }
        sb.append("\n\n");
        String text = textView == null ? "" : textView.getText().toString().trim();
        sb.append(text.isEmpty() ? "(без расшифровки)" : text);
        return sb.toString();
    }

    private void retry() {
        if (session == null || !session.hasAudio()) {
            toast("В записи нет аудио");
            return;
        }
        TranscribeService.startOne(this, rel);
        statusView.setText("Расшифровка запущена…");
        if (progress != null) {
            progress.setVisibility(View.VISIBLE);
        }
        if (!polling) {
            polling = true;
            ui.postDelayed(this::pollOnce, 2500);
        }
    }

    private void share() {
        String body = formattedText();
        List<SessionStore.Entry> images = session == null
                ? new java.util.ArrayList<SessionStore.Entry>() : session.images();
        try {
            if (!images.isEmpty()) {
                java.util.ArrayList<Uri> uris = new java.util.ArrayList<>();
                for (SessionStore.Entry e : images) {
                    uris.add(e.uri);
                }
                Intent i = new Intent(Intent.ACTION_SEND_MULTIPLE);
                i.setType("image/*");
                i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                i.putExtra(Intent.EXTRA_TEXT, body);
                i.putExtra(Intent.EXTRA_SUBJECT, titleView.getText().toString());
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                // ClipData с правом чтения: требование Android 14 для шаринга медиа
                // (иначе Teams и др. получают пустые вложения).
                ClipData clip = ClipData.newUri(getContentResolver(), "images", uris.get(0));
                for (int k = 1; k < uris.size(); k++) {
                    clip.addItem(new ClipData.Item(uris.get(k)));
                }
                i.setClipData(clip);
                startActivity(Intent.createChooser(i, "Поделиться"));
            } else {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_SUBJECT, titleView.getText().toString());
                i.putExtra(Intent.EXTRA_TEXT, body);
                startActivity(Intent.createChooser(i, "Поделиться"));
            }
        } catch (Exception e) {
            toast("Не удалось поделиться");
        }
    }

    private void confirmDelete() {
        new AlertDialog.Builder(this)
                .setTitle("Удалить запись?")
                .setMessage("Аудио, фото и текст будут удалены с телефона без возможности восстановления.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить", (d, w) -> {
                    String target = rel;
                    new Thread(() -> {
                        SessionStore.deleteSession(this, target);
                        runOnUiThread(() -> {
                            toast("Запись удалена");
                            finish();
                        });
                    }, "delete").start();
                })
                .show();
    }

    private String formatDuration(int sec) {
        if (sec >= 3600) {
            return String.format(Locale.US, "%d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60);
        }
        return String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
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
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(ticker);
        if (player != null) {
            try {
                if (player.isPlaying()) {
                    player.pause();
                    playButton.setText("▶");
                }
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        releasePlayer();
        ui.removeCallbacksAndMessages(null);
    }
}
