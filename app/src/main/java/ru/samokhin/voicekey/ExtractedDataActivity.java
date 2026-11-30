package ru.samokhin.voicekey;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * «Данные из текста»: офлайн-разбор заметки на параметры и значения.
 *
 * Правила (без сети и моделей): пары «параметр: значение», числа с единицами,
 * даты и время. Результат — таблица или список, можно скопировать и отправить.
 */
public class ExtractedDataActivity extends Activity {

    public static final String EXTRA_REL = "rel";

    private static final int BG = 0xFFF4F5F7;
    private static final int TEXT = 0xFF1B1B1F;
    private static final int MUTED = 0xFF6B7280;
    private static final int ACCENT = 0xFF2F6FED;

    private String rel;
    private List<Extractor.Item> items = new ArrayList<>();
    private boolean tableMode = true;
    private TextView output;
    private TextView summary;
    private Button tableButton;
    private Button listButton;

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
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(28));
        scroll.addView(root);

        Button back = smallButton("‹ Назад");
        back.setOnClickListener(v -> finish());
        root.addView(back);

        TextView title = new TextView(this);
        title.setText("Данные из текста");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT);
        title.setPadding(0, dp(12), 0, dp(4));
        root.addView(title);

        summary = new TextView(this);
        summary.setTextSize(13);
        summary.setTextColor(MUTED);
        root.addView(summary);

        root.addView(hint("Из заметки вытаскиваются пары «параметр — значение», числа с единицами, "
                + "даты и время. Всё считается на телефоне, без сети."));

        LinearLayout modes = new LinearLayout(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        tableButton = smallButton("Таблица");
        tableButton.setOnClickListener(v -> {
            tableMode = true;
            render();
        });
        listButton = smallButton("Список");
        listButton.setOnClickListener(v -> {
            tableMode = false;
            render();
        });
        modes.addView(tableButton);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(8), 0, 0, 0);
        modes.addView(listButton, lp);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mp.setMargins(0, dp(12), 0, 0);
        root.addView(modes, mp);

        output = new TextView(this);
        output.setTextSize(12);
        output.setTypeface(Typeface.MONOSPACE);
        output.setTextColor(TEXT);
        output.setTextIsSelectable(true);
        output.setBackground(roundBg(0xFFFFFFFF, 0xFFE5E7EB, 12));
        output.setPadding(dp(12), dp(10), dp(12), dp(10));

        HorizontalScrollView hscroll = new HorizontalScrollView(this);
        hscroll.setHorizontalScrollBarEnabled(true);
        hscroll.addView(output);
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        op.setMargins(0, dp(10), 0, 0);
        root.addView(hscroll, op);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button copy = smallButton("Копировать");
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Ai-2sound", text()));
                toast("Скопировано");
            }
        });
        actions.addView(copy);
        Button share = smallButton("Поделиться");
        share.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, "Данные из записи");
            i.putExtra(Intent.EXTRA_TEXT, text());
            try {
                startActivity(Intent.createChooser(i, "Поделиться"));
            } catch (Exception e) {
                toast("Не удалось поделиться");
            }
        });
        LinearLayout.LayoutParams shp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        shp.setMargins(dp(8), 0, 0, 0);
        actions.addView(share, shp);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ap.setMargins(0, dp(12), 0, 0);
        root.addView(actions, ap);

        setContentView(scroll);
    }

    private void load() {
        new Thread(() -> {
            SessionStore.Session s = SessionStore.load(this, rel);
            String text = s == null ? "" : SessionStore.transcript(this, s);
            List<Extractor.Item> found = Extractor.extract(text);
            runOnUiThread(() -> {
                items.clear();
                items.addAll(found);
                summary.setText(items.isEmpty()
                        ? "Параметров и чисел не найдено"
                        : "Найдено параметров: " + items.size());
                render();
            });
        }, "extract").start();
    }

    private void render() {
        if (output == null) {
            return;
        }
        if (items.isEmpty()) {
            output.setText("В тексте записи нет данных, из которых можно собрать таблицу.\n"
                    + "Подойдут строки вида «розетка 220 В», «срок — 5 декабря», «автомат 16 А».");
            return;
        }
        output.setText(text());
        tableButton.setBackground(roundBg(tableMode ? ACCENT : 0xFFFFFFFF,
                tableMode ? ACCENT : 0xFFE5E7EB, 10));
        tableButton.setTextColor(tableMode ? Color.WHITE : TEXT);
        listButton.setBackground(roundBg(tableMode ? 0xFFFFFFFF : ACCENT,
                tableMode ? 0xFFE5E7EB : ACCENT, 10));
        listButton.setTextColor(tableMode ? TEXT : Color.WHITE);
    }

    private String text() {
        return tableMode ? Extractor.asTable(items) : Extractor.asList(items);
    }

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
}
