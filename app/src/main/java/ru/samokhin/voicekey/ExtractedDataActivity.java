package ru.samokhin.voicekey;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * «Данные из текста»: офлайн-разбор заметки на параметры и список.
 *
 * Правила — в Extractor (по спецификации инспектора): прямой и обратный порядок,
 * маркеры кодов, нормализация единиц и числительных, даты, перечисления.
 * Здесь — два режима вывода (таблица / строка через запятую), правка и удаление
 * ошибочных строк, копирование и отправка.
 */
public class ExtractedDataActivity extends Activity {

    public static final String EXTRA_REL = "rel";

    private static final int BG = 0xFFF4F5F7;
    private static final int TEXT = 0xFF1B1B1F;
    private static final int MUTED = 0xFF6B7280;
    private static final int ACCENT = 0xFF2F6FED;

    private String rel;
    private Extractor.Result result = new Extractor.Result();
    private boolean tableMode = true;

    private TextView summary;
    private Button tableButton;
    private Button compactButton;
    private LinearLayout tableBox;
    private TextView compactView;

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

        root.addView(hint("Разбор идёт на телефоне, без сети: пары «параметр — значение», "
                + "числа с единицами, коды, даты и перечни. Строку таблицы можно поправить "
                + "или удалить касанием."));

        LinearLayout modes = new LinearLayout(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        tableButton = smallButton("Таблица");
        tableButton.setOnClickListener(v -> {
            tableMode = true;
            render();
        });
        compactButton = smallButton("Через запятую");
        compactButton.setOnClickListener(v -> {
            tableMode = false;
            render();
        });
        modes.addView(tableButton);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(8), 0, 0, 0);
        modes.addView(compactButton, lp);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mp.setMargins(0, dp(12), 0, 0);
        root.addView(modes, mp);

        tableBox = new LinearLayout(this);
        tableBox.setOrientation(LinearLayout.VERTICAL);
        tableBox.setBackground(roundBg(0xFFFFFFFF, 0xFFE5E7EB, 12));
        tableBox.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams tb = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tb.setMargins(0, dp(10), 0, 0);
        root.addView(tableBox, tb);

        compactView = new TextView(this);
        compactView.setTextSize(14);
        compactView.setTextColor(TEXT);
        compactView.setTextIsSelectable(true);
        compactView.setBackground(roundBg(0xFFFFFFFF, 0xFFE5E7EB, 12));
        compactView.setPadding(dp(12), dp(10), dp(12), dp(10));
        compactView.setVisibility(View.GONE);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cp.setMargins(0, dp(10), 0, 0);
        root.addView(compactView, cp);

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
            Extractor.Result found = Extractor.extract(text);
            runOnUiThread(() -> {
                result = found;
                render();
            });
        }, "extract").start();
    }

    private void render() {
        if (tableBox == null) {
            return;
        }
        boolean empty = result.isEmpty();
        summary.setText(empty
                ? "Параметры и перечисления в тексте не найдены"
                : "Найдено параметров: " + result.items.size()
                + (result.listItems.isEmpty()
                ? "" : " · перечислений: " + result.listItems.size()));

        tableBox.removeAllViews();
        compactView.setText(result.isEmpty() ? "" : Extractor.asCompact(result));

        if (empty) {
            TextView none = new TextView(this);
            none.setText("Параметры и перечисления в тексте не найдены.\n"
                    + "Подойдут фразы вида «розетка 220 В», «16 А автомат», "
                    + "«кабель 3 на 2.5», «срок до 5 декабря».");
            none.setTextSize(14);
            none.setTextColor(MUTED);
            none.setPadding(dp(4), dp(6), dp(4), dp(6));
            tableBox.addView(none);
        } else {
            TextView head = new TextView(this);
            head.setText("Параметр — значение  (касание: правка/удаление)");
            head.setTextSize(12);
            head.setTextColor(MUTED);
            head.setPadding(dp(2), 0, dp(2), dp(6));
            tableBox.addView(head);
            for (int i = 0; i < result.items.size(); i++) {
                final int index = i;
                Extractor.Item item = result.items.get(i);
                tableBox.addView(tableRow(item, index));
            }
            if (!result.listItems.isEmpty()) {
                TextView list = new TextView(this);
                list.setText("Список: " + String.join(", ", result.listItems));
                list.setTextSize(13);
                list.setTextColor(TEXT);
                list.setPadding(dp(2), dp(10), dp(2), dp(4));
                tableBox.addView(list);
            }
        }

        tableBox.setVisibility(tableMode ? View.VISIBLE : View.GONE);
        compactView.setVisibility(tableMode ? View.GONE : View.VISIBLE);
        tableButton.setBackground(roundBg(tableMode ? ACCENT : 0xFFFFFFFF,
                tableMode ? ACCENT : 0xFFE5E7EB, 10));
        tableButton.setTextColor(tableMode ? Color.WHITE : TEXT);
        compactButton.setBackground(roundBg(tableMode ? 0xFFFFFFFF : ACCENT,
                tableMode ? 0xFFE5E7EB : ACCENT, 10));
        compactButton.setTextColor(tableMode ? TEXT : Color.WHITE);
    }

    /** Строка таблицы: тап → изменить значение или удалить. */
    private View tableRow(Extractor.Item item, final int index) {
        TextView row = new TextView(this);
        row.setText(item.name + "  —  " + item.value);
        row.setTextSize(14);
        row.setTextColor(TEXT);
        row.setPadding(dp(4), dp(9), dp(4), dp(9));
        row.setOnClickListener(v -> editRow(index));
        return row;
    }

    private void editRow(final int index) {
        if (index < 0 || index >= result.items.size()) {
            return;
        }
        Extractor.Item item = result.items.get(index);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));

        final EditText nameField = new EditText(this);
        nameField.setText(item.name);
        nameField.setSingleLine(true);
        box.addView(nameField);

        final EditText valueField = new EditText(this);
        valueField.setText(item.value);
        valueField.setSingleLine(true);
        box.addView(valueField);

        new AlertDialog.Builder(this)
                .setTitle("Параметр")
                .setView(box)
                .setNegativeButton("Отмена", null)
                .setNeutralButton("Удалить", (d, w) -> {
                    result.items.remove(index);
                    render();
                })
                .setPositiveButton("Сохранить", (d, w) -> {
                    String name = nameField.getText().toString().trim();
                    String value = valueField.getText().toString().trim();
                    if (name.isEmpty()) {
                        result.items.remove(index);
                    } else {
                        item.name = name;
                        item.value = value;
                    }
                    render();
                })
                .show();
    }

    private String text() {
        return tableMode ? Extractor.asTable(result) : Extractor.asCompact(result);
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
