package ru.samokhin.voicekey;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Главный экран v1.0-local: архив записей, а не технические настройки.
 *
 * Два представления: «Календарь» (сетка месяца с отметками дней, под ней — события
 * выбранного дня) и «Лента» (хронологический список с поиском по тексту).
 * Настройки — отдельной иконкой.
 */
public class MainActivity extends Activity {

    private static final int BG = 0xFFF4F5F7;
    private static final int CARD = 0xFFFFFFFF;
    private static final int TEXT = 0xFF1B1B1F;
    private static final int MUTED = 0xFF6B7280;
    private static final int ACCENT = 0xFF2F6FED;
    private static final int RED = 0xFFD32F2F;

    private LinearLayout root;
    private LinearLayout body;
    private EditText search;
    private Button tabCalendar;
    private Button tabList;
    private TextView monthLabel;

    private final List<SessionStore.Session> sessions = new ArrayList<>();
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Calendar shownMonth = Calendar.getInstance();
    private String selectedDay;
    private boolean listMode = false;
    private boolean loading = false;
    private final java.util.LinkedHashSet<String> selectedTags = new java.util.LinkedHashSet<>();
    private boolean filterPhotos = false;
    private boolean filterSketches = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StandbyService.ensureRunning(this);
        buildChrome();
        new Thread(() -> {
            SessionStore.migrateLegacyIfNeeded(this);
            reload();
        }, "archive-load").start();
        new Thread(() -> {
            try {
                Asr.model(this); // прогреваем модель, чтобы «Стоп» расшифровывал сразу
            } catch (Exception ignored) {
            }
        }, "asr-warmup").start();
        new Thread(() -> {
            boolean hasPending = false;
            for (SessionStore.Session s : SessionStore.list(this)) {
                if (s.hasAudio() && SessionStore.STATUS_PENDING.equals(s.transcriptStatus)) {
                    hasPending = true;
                    break;
                }
            }
            if (hasPending) {
                TranscribeService.startPending(this);
            }
        }, "asr-resume").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
        // Дежурный сервис мог быть остановлен (смахивание уведомления, экономия батареи).
        if (getSharedPreferences(KeyService.PREFS, MODE_PRIVATE)
                .getBoolean(StandbyService.KEY_SCREEN_OFF, true)) {
            StandbyService.ensureRunning(this);
        }
    }

    // ------------------------------------------------------------- каркас

    private void buildChrome() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(24));
        scroll.addView(root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("Ai-2sound");
        title.setTextSize(20);
        title.setSingleLine(true);
        title.setIncludeFontPadding(false);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        titles.addView(title);
        TextView sub = new TextView(this);
        sub.setText("архив записей");
        sub.setTextSize(12);
        sub.setTextColor(MUTED);
        titles.addView(sub);
        header.addView(titles, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button settings = chipButton("Настройки");
        settings.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        header.addView(settings);
        final Button rec = chipButton("● Запись");
        rec.setTextColor(Color.WHITE);
        rec.setBackground(cardBg(RED, RED, 10));
        rec.setOnClickListener(v -> {
            Intent i = new Intent(this, RecordService.class);
            i.setAction(RecordService.ACTION_TOGGLE);
            startForegroundService(i);
            ui.postDelayed(() -> {
                boolean on = RecordService.recording;
                rec.setText(on ? "■ Стоп" : "● Запись");
                rec.setBackground(cardBg(on ? 0xFF37474F : RED, on ? 0xFF37474F : RED, 10));
            }, 400);
        });
        LinearLayout.LayoutParams recParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        recParams.setMargins(dp(8), 0, 0, 0);
        header.addView(rec, recParams);
        root.addView(header);

        // Переключатель представлений
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabCalendar = tabButton("Календарь");
        tabList = tabButton("Лента");
        tabCalendar.setOnClickListener(v -> {
            listMode = false;
            render();
        });
        tabList.setOnClickListener(v -> {
            listMode = true;
            render();
        });
        LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(0, dp(44), 1f);
        tabParams.setMargins(0, dp(14), dp(6), 0);
        tabs.addView(tabCalendar, tabParams);
        LinearLayout.LayoutParams tabParams2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        tabParams2.setMargins(dp(6), dp(14), 0, 0);
        tabs.addView(tabList, tabParams2);
        root.addView(tabs);

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        search = new EditText(this);
        search.setHint("Поиск по тексту записи");
        search.setSingleLine(true);
        search.setTextSize(15);
        search.setTextColor(TEXT);
        search.setBackground(cardBg(0xFFFFFFFF, 0xFFE5E7EB, 12));
        search.setPadding(dp(14), dp(10), dp(14), dp(10));
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (listMode) {
                    render();
                }
            }
        });
        searchRow.addView(search, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Кнопка сброса: чистит и поиск, и фильтры (теги, «С фото», «С холстом»).
        TextView clear = new TextView(this);
        clear.setText("×");
        clear.setTextSize(22);
        clear.setGravity(Gravity.CENTER);
        clear.setTextColor(MUTED);
        clear.setContentDescription("Сбросить поиск и фильтры");
        clear.setBackground(cardBg(0xFFFFFFFF, 0xFFE5E7EB, 12));
        LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(dp(44), dp(44));
        clearParams.setMargins(dp(8), 0, 0, 0);
        clear.setLayoutParams(clearParams);
        clear.setOnClickListener(v -> {
            search.setText("");
            selectedTags.clear();
            filterPhotos = false;
            filterSketches = false;
            render();
        });
        searchRow.addView(clear);

        LinearLayout.LayoutParams searchRowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        searchRowParams.setMargins(0, dp(12), 0, 0);
        root.addView(searchRow, searchRowParams);


        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        root.addView(body);

        setContentView(scroll);
    }

    // ------------------------------------------------------------- данные

    private void reload() {
        if (loading) {
            return;
        }
        loading = true;
        new Thread(() -> {
            List<SessionStore.Session> all = SessionStore.list(this);
            runOnUiThread(() -> {
                sessions.clear();
                sessions.addAll(all);
                loading = false;
                render();
            });
        }, "archive-reload").start();
    }

    private void render() {
        if (body == null) {
            return;
        }
        boolean showSearch = listMode;
        search.setVisibility(showSearch ? View.VISIBLE : View.GONE);
        tabCalendar.setBackground(cardBg(listMode ? 0xFFEDEFF3 : ACCENT, listMode ? 0xFFD7DAE0 : ACCENT, 12));
        tabCalendar.setTextColor(listMode ? TEXT : Color.WHITE);
        tabList.setBackground(cardBg(listMode ? ACCENT : 0xFFEDEFF3, listMode ? ACCENT : 0xFFD7DAE0, 12));
        tabList.setTextColor(listMode ? Color.WHITE : TEXT);

        body.removeAllViews();
        if (listMode) {
            renderList();
        } else {
            renderCalendar();
        }
    }

    private String query() {
        return search == null ? "" : search.getText().toString().trim().toLowerCase(Locale.getDefault());
    }

    private void renderList() {
        body.addView(filterBar());
        String q = query();
        List<SessionStore.Session> items = new ArrayList<>();
        for (SessionStore.Session s : sessions) {
            if (matches(s, q)) {
                items.add(s);
            }
        }
        if (items.isEmpty()) {
            body.addView(emptyText(q.isEmpty()
                    ? "Пока нет записей. Двойное нажатие «громкость вниз» — начать."
                    : "По запросу «" + q + "» ничего не найдено."));
            return;
        }
        String day = null;
        for (SessionStore.Session s : items) {
            String key = s.dateKey();
            if (!key.equals(day)) {
                day = key;
                body.addView(dayHeader(s.startedAt));
            }
            body.addView(card(s));
        }
    }

    private boolean matches(SessionStore.Session s, String q) {
        for (String need : selectedTags) {
            boolean found = false;
            for (TagStore.Tag tag : s.tags) {
                if (tag.name.equalsIgnoreCase(need)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false; // выбраны несколько тегов — запись должна иметь все
            }
        }
        if (filterPhotos && s.photos().isEmpty()) {
            return false;
        }
        if (filterSketches && !s.hasSketch()) {
            return false;
        }
        if (q.isEmpty()) {
            return true;
        }
        if (title(s).toLowerCase(Locale.getDefault()).contains(q)) {
            return true;
        }
        String text = SessionStore.transcript(this, s);
        return text.toLowerCase(Locale.getDefault()).contains(q);
    }

    private void renderCalendar() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        Button prev = chipButton("‹");
        prev.setOnClickListener(v -> {
            shownMonth.add(Calendar.MONTH, -1);
            render();
        });
        Button next = chipButton("›");
        next.setOnClickListener(v -> {
            shownMonth.add(Calendar.MONTH, 1);
            render();
        });
        monthLabel = new TextView(this);
        monthLabel.setTextSize(18);
        monthLabel.setTypeface(Typeface.DEFAULT_BOLD);
        monthLabel.setTextColor(TEXT);
        monthLabel.setGravity(Gravity.CENTER);
        header.addView(prev);
        header.addView(monthLabel, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(next);
        body.addView(header);

        String[] dow = {"Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"};
        LinearLayout dowRow = new LinearLayout(this);
        dowRow.setOrientation(LinearLayout.HORIZONTAL);
        for (String d : dow) {
            TextView t = new TextView(this);
            t.setText(d);
            t.setTextSize(12);
            t.setTextColor(MUTED);
            t.setGravity(Gravity.CENTER);
            dowRow.addView(t, new LinearLayout.LayoutParams(0, dp(24), 1f));
        }
        LinearLayout.LayoutParams dowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dowParams.setMargins(0, dp(12), 0, 0);
        body.addView(dowRow, dowParams);

        Calendar month = (Calendar) shownMonth.clone();
        month.set(Calendar.DAY_OF_MONTH, 1);
        int firstDow = (month.get(Calendar.DAY_OF_WEEK) + 5) % 7; // Пн = 0
        int days = month.getActualMaximum(Calendar.DAY_OF_MONTH);
        String monthKey = new SimpleDateFormat("yyyy-MM", Locale.US).format(month.getTime());
        monthLabel.setText(new SimpleDateFormat("LLLL yyyy", new Locale("ru"))
                .format(month.getTime()));

        java.util.Set<String> withRecords = new java.util.HashSet<>();
        for (SessionStore.Session s : sessions) {
            if (s.month.equals(monthKey)) {
                withRecords.add(s.dateKey());
            }
        }

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = null;
        for (int i = 0; i < firstDow; i++) {
            if (row == null) {
                row = newRow();
            }
            row.addView(new TextView(this), cellParams());
        }
        for (int d = 1; d <= days; d++) {
            if (row == null) {
                row = newRow();
            }
            final String dayKey = String.format(Locale.US, "%s-%02d", monthKey, d);
            row.addView(dayCell(d, dayKey, withRecords.contains(dayKey)), cellParams());
            if ((firstDow + d) % 7 == 0) {
                grid.addView(row);
                row = null;
            }
        }
        if (row != null) {
            while (row.getChildCount() < 7) {
                row.addView(new TextView(this), cellParams());
            }
            grid.addView(row);
        }
        body.addView(grid);

        // События выбранного дня
        if (selectedDay == null) {
            Calendar today = Calendar.getInstance();
            String key = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(today.getTime());
            selectedDay = withRecords.contains(key) ? key : null;
        }
        LinearLayout events = new LinearLayout(this);
        events.setOrientation(LinearLayout.VERTICAL);
        if (selectedDay == null) {
            events.addView(emptyText("Выберите день с отметкой — покажу записи."));
        } else {
            events.addView(dayHeaderLabel(selectedDay));
            int n = 0;
            for (SessionStore.Session s : sessions) {
                if (selectedDay.equals(s.dateKey())) {
                    events.addView(card(s));
                    n++;
                }
            }
            if (n == 0) {
                events.addView(emptyText("В этот день записей нет."));
            }
        }
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ep.setMargins(0, dp(14), 0, 0);
        body.addView(events, ep);
    }

    private LinearLayout newRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private LinearLayout.LayoutParams cellParams() {
        return new LinearLayout.LayoutParams(0, dp(44), 1f);
    }

    private View dayCell(final int day, final String dayKey, boolean marked) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        boolean selected = dayKey.equals(selectedDay);
        if (selected) {
            box.setBackground(cardBg(ACCENT, ACCENT, 10));
        }
        TextView num = new TextView(this);
        num.setText(String.valueOf(day));
        num.setTextSize(15);
        num.setTextColor(selected ? Color.WHITE : TEXT);
        num.setGravity(Gravity.CENTER);
        box.addView(num);
        TextView dot = new TextView(this);
        dot.setText(marked ? "•" : " ");
        dot.setTextSize(12);
        dot.setTextColor(selected ? Color.WHITE : ACCENT);
        dot.setGravity(Gravity.CENTER);
        box.addView(dot);
        box.setOnClickListener(v -> {
            selectedDay = dayKey;
            render();
        });
        return box;
    }

    private View dayHeader(long ms) {
        TextView t = new TextView(this);
        t.setText(new SimpleDateFormat("d MMMM yyyy, EEEE", new Locale("ru")).format(new Date(ms)));
        t.setTextSize(14);
        t.setTextColor(MUTED);
        t.setPadding(0, dp(16), 0, dp(6));
        return t;
    }

    private View dayHeaderLabel(String dayKey) {
        TextView t = new TextView(this);
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(dayKey);
            t.setText(new SimpleDateFormat("d MMMM yyyy, EEEE", new Locale("ru")).format(d));
        } catch (Exception e) {
            t.setText(dayKey);
        }
        t.setTextSize(14);
        t.setTextColor(MUTED);
        t.setPadding(0, dp(16), 0, dp(6));
        return t;
    }

    private String title(SessionStore.Session s) {
        if (s.title != null && !s.title.trim().isEmpty()) {
            return s.title;
        }
        return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(s.startedAt));
    }

    private String subtitle(SessionStore.Session s) {
        StringBuilder sb = new StringBuilder();
        sb.append(new SimpleDateFormat("HH:mm", Locale.US).format(new Date(s.startedAt)));
        if (s.durationSec > 0) {
            sb.append(" · ").append(String.format(Locale.US, "%d:%02d",
                    s.durationSec / 60, s.durationSec % 60));
        }
        int photos = s.images().size();
        if (photos > 0) {
            sb.append(" · фото: ").append(photos);
        }
        return sb.toString();
    }

    private String preview(SessionStore.Session s) {
        String text = SessionStore.transcript(this, s);
        if (text == null || text.trim().isEmpty()) {
            if (SessionStore.STATUS_PENDING.equals(s.transcriptStatus)) {
                return "Расшифровка ожидает…";
            }
            return "Без текста (нажмите, чтобы расшифровать)";
        }
        text = text.replace('\n', ' ').replace('\r', ' ').trim();
        return text.length() > 120 ? text.substring(0, 120) + "…" : text;
    }

    /** Панель фильтров Ленты: теги (мультивыбор), «С фото», «С холстом», сброс. */
    private View filterBar() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(10), 0, dp(2));

        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        for (TagStore.Tag t : TagStore.all(this)) {
            names.add(t.name);
        }
        for (SessionStore.Session s : sessions) {
            for (TagStore.Tag t : s.tags) {
                names.add(t.name);
            }
        }

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        boolean noFilters = selectedTags.isEmpty() && !filterPhotos && !filterSketches;
        row.addView(filterChip("Все", noFilters, () -> {
            selectedTags.clear();
            filterPhotos = false;
            filterSketches = false;
            render();
        }));
        for (final String name : names) {
            final boolean active = selectedTags.contains(name);
            row.addView(filterChip(name, active, () -> {
                if (!selectedTags.remove(name)) {
                    selectedTags.add(name);
                }
                render();
            }));
        }
        scroll.addView(row);
        box.addView(scroll);

        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        quick.setPadding(0, dp(6), 0, 0);
        quick.addView(filterChip("С фото", filterPhotos, () -> {
            filterPhotos = !filterPhotos;
            render();
        }));
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        qp.setMargins(dp(6), 0, 0, 0);
        quick.addView(filterChip("С холстом", filterSketches, () -> {
            filterSketches = !filterSketches;
            render();
        }), qp);
        box.addView(quick);
        return box;
    }

    private TextView filterChip(String text, boolean active, Runnable onClick) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(13);
        v.setPadding(dp(12), dp(7), dp(12), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(6), 0);
        v.setLayoutParams(lp);
        v.setBackground(cardBg(active ? ACCENT : 0xFFFFFFFF, active ? ACCENT : 0xFFE5E7EB, 16));
        v.setTextColor(active ? Color.WHITE : TEXT);
        v.setOnClickListener(x -> onClick.run());
        return v;
    }

    private View card(final SessionStore.Session s) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(cardBg(CARD, 0xFFE5E7EB, 14));
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, 0);
        box.setLayoutParams(lp);

        TextView t = new TextView(this);
        t.setText(title(s));
        t.setTextSize(16);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(TEXT);
        box.addView(t);

        TextView st = new TextView(this);
        st.setText(subtitle(s));
        st.setTextSize(12);
        st.setTextColor(MUTED);
        st.setPadding(0, dp(2), 0, dp(6));
        box.addView(st);

        TextView pv = new TextView(this);
        pv.setText(preview(s));
        pv.setTextSize(14);
        pv.setTextColor(0xFF374151);
        pv.setMaxLines(3);
        box.addView(pv);

        box.setOnClickListener(v -> {
            Intent i = new Intent(this, EventActivity.class);
            i.putExtra(EventActivity.EXTRA_REL, s.rel);
            startActivity(i);
        });
        return box;
    }

    private View emptyText(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(14);
        t.setTextColor(MUTED);
        t.setPadding(0, dp(24), 0, dp(8));
        return t;
    }

    // ------------------------------------------------------------- виджеты

    private Button tabButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setBackground(cardBg(0xFFEDEFF3, 0xFFD7DAE0, 12));
        b.setTextColor(TEXT);
        return b;
    }

    private Button chipButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setTextColor(TEXT);
        b.setBackground(cardBg(0xFFEDEFF3, 0xFFD7DAE0, 10));
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(36));
        b.setMinimumHeight(dp(36));
        return b;
    }

    private GradientDrawable cardBg(int fill, int stroke, int radius) {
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
}
