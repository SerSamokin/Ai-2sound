package ru.samokhin.voicekey;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Офлайн-извлечение данных из текста записи: параметры, числа с единицами,
 * даты и перечисления. Без сети и без моделей — только разбор строк.
 *
 * Пример: «розетка 220 В, кабель 3x2.5, автомат 16 А, срок — 5 декабря»
 * превращается в таблицу «параметр → значение».
 */
public final class Extractor {

    public static final class Item {
        public final String name;
        public final String value;

        Item(String name, String value) {
            this.name = name;
            this.value = value;
        }
    }

    /** «параметр: значение», «параметр = значение», «параметр — значение». */
    private static final Pattern PAIR = Pattern.compile(
            "^\\s*([\\p{L}][\\p{L}\\d .,()/№#-]{0,40}?)\\s*(?::|=(?!=)|—|–|\\s-\\s)\\s*(.+?)\\s*$");

    /** Число с необязательной единицей измерения. */
    private static final Pattern NUMBER = Pattern.compile(
            "(-?\\d+(?:[.,]\\d+)?)\\s*(мм|см|км|кг|мг|г|м|л|мл|кВт|Вт|мА|А|В|°C|%|₽|руб\\.?|шт\\.?|мин|ч|с|МГц|ГГц)?",
            Pattern.CASE_INSENSITIVE);

    /** Дата вида 5 декабря / 05.12.2026 / 5 дек. */
    private static final Pattern DATE = Pattern.compile(
            "\\b(\\d{1,2}[./]\\d{1,2}(?:[./]\\d{2,4})?|\\d{1,2}\\s+(?:январ|феврал|март|апрел|ма[йя]|июн|июл|август|сентябр|октябр|ноябр|декабр)\\p{L}*)\\b",
            Pattern.CASE_INSENSITIVE);

    /** Время 09:46. */
    private static final Pattern TIME = Pattern.compile("\\b(\\d{1,2}:\\d{2})\\b");

    private Extractor() {
    }

    public static List<Item> extract(String text) {
        List<Item> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            return out;
        }
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        String[] lines = text.split("\\r?\\n");

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            Matcher pair = PAIR.matcher(line);
            if (pair.find()) {
                String name = cleanName(pair.group(1));
                String value = pair.group(2).trim();
                if (!name.isEmpty() && !value.isEmpty() && !name.equalsIgnoreCase(value)) {
                    add(out, seen, name, value);
                    continue;
                }
            }

            // числа с единицами: имя — слова перед числом
            Matcher number = NUMBER.matcher(line);
            boolean found = false;
            while (number.find()) {
                String value = number.group(1) + (number.group(2) == null ? "" : " " + number.group(2));
                String name = nameBefore(line, number.start());
                if (name.isEmpty()) {
                    name = "значение";
                }
                if (seen.add(("n:" + name + "=" + value).toLowerCase(Locale.ROOT))) {
                    out.add(new Item(name, value));
                    found = true;
                }
            }
            if (found) {
                continue;
            }

            Matcher date = DATE.matcher(line);
            if (date.find()) {
                add(out, seen, "дата", date.group(1));
            }
            Matcher time = TIME.matcher(line);
            if (time.find()) {
                add(out, seen, "время", time.group(1));
            }
        }
        return out;
    }

    /** Список вида «параметр — значение» для копирования и таблицы. */
    public static String asTable(List<Item> items) {
        if (items.isEmpty()) {
            return "";
        }
        int width = 0;
        for (Item item : items) {
            width = Math.max(width, item.name.length());
        }
        width = Math.min(Math.max(width, 8), 28);
        StringBuilder sb = new StringBuilder();
        sb.append(pad("Параметр", width)).append(" | Значение\n");
        sb.append(repeat('-', width)).append("-+-").append(repeat('-', 20)).append('\n');
        for (Item item : items) {
            sb.append(pad(item.name, width)).append(" | ").append(item.value).append('\n');
        }
        return sb.toString();
    }

    public static String asList(List<Item> items) {
        StringBuilder sb = new StringBuilder();
        for (Item item : items) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("• ").append(item.name).append(" — ").append(item.value);
        }
        return sb.toString();
    }

    /** Параметры найдены? */
    public static boolean hasData(String text) {
        return !extract(text).isEmpty();
    }

    private static void add(List<Item> out, LinkedHashSet<String> seen, String name, String value) {
        String key = (name + "=" + value).toLowerCase(Locale.ROOT);
        if (seen.add(key)) {
            out.add(new Item(name, value));
        }
    }

    /** До трёх слов перед числом — это имя параметра. */
    private static String nameBefore(String line, int end) {
        int start = Math.max(0, end - 40);
        String prefix = line.substring(start, end).trim();
        prefix = prefix.replaceAll("[,\\-—–;:]+$", "").trim();
        String[] words = prefix.split("\\s+");
        StringBuilder sb = new StringBuilder();
        int taken = 0;
        for (int i = words.length - 1; i >= 0 && taken < 3; i--) {
            String w = words[i].replaceAll("[^\\p{L}\\d№#]", "");
            if (w.isEmpty()) {
                break;
            }
            sb.insert(0, (sb.length() == 0 ? w : w + " "));
            taken++;
        }
        return cleanName(sb.toString());
    }

    private static String cleanName(String value) {
        String name = value == null ? "" : value.trim();
        name = name.replaceAll("^[-,;:—–\\s]+", "").replaceAll("[-,;:—–\\s]+$", "");
        if (name.length() > 40) {
            name = name.substring(0, 40).trim();
        }
        return name;
    }

    private static String pad(String value, int width) {
        if (value.length() >= width) {
            return value.substring(0, width);
        }
        StringBuilder sb = new StringBuilder(value);
        while (sb.length() < width) {
            sb.append(' ');
        }
        return sb.toString();
    }

    private static String repeat(char c, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }
}
