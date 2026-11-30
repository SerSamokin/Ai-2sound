package ru.samokhin.voicekey;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Локальный разбор текста записи в таблицу «параметр — значение» и список.
 *
 * Правила (v1.4.0-local, по спецификации инспектора, без сети и моделей):
 * прямой порядок («розетка 220 В»), обратный («16 А автомат»), маркеры
 * артикул/номер/модель/серия/код, нормализация единиц и числительных,
 * сечения «3 на 2.5» → «3×2.5», даты и сроки, перечисления без чисел,
 * защита от телефонов и одиночных чисел, дедупликация по последнему значению.
 */
public final class Extractor {

    public static final int MAX_ROWS = 50;

    public static final class Item {
        public String name;
        public String value;

        public Item(String name, String value) {
            this.name = name;
            this.value = value;
        }
    }

    public static final class Result {
        public final List<Item> items = new ArrayList<>();
        public final List<String> listItems = new ArrayList<>();

        public boolean isEmpty() {
            return items.isEmpty() && listItems.isEmpty();
        }
    }

    private static final String[] STOP_WORDS = {
            "по", "на", "в", "из", "до", "к", "около", "примерно", "равен", "равна",
            "и", "а", "с", "у", "за", "от", "это", "там", "тут", "вот", "же", "ли",
            "не", "нет", "или", "как", "что", "мы", "я", "он", "она", "они", "было"
    };

    private static final Pattern SECTION = Pattern.compile(
            "(\\d+(?:[.,]\\d+)?)\\s*[×x]\\s*(\\d+(?:[.,]\\d+)?)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern QUANTITY = Pattern.compile(
            "(\\d+(?:[.,]\\d+)?)\\s*(мм|см|км|кг|мг|г|м|л|мл|кВт|Вт|мА|А|В|бар|атм|°C|%|₽|шт|мин|ч|с|МГц|ГГц)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern CODE_MARKER = Pattern.compile(
            "(?i)\\b(артикул|номер|модель|серия|код)\\b\\s*[:№#-]?\\s*([\\p{L}\\d][\\p{L}\\d./-]{1,24})");

    private static final Pattern PAIR = Pattern.compile(
            "^([\\p{L}][\\p{L}\\d .,()/№#-]{0,40}?)\\s*(?::|(?:)=(?!=)|—|–)\\s*(.+)$");

    private static final Pattern DATE_NUM = Pattern.compile(
            "\\b(\\d{1,2})[./](\\d{1,2})(?:[./](\\d{2,4}))?\\b");

    private static final Pattern DATE_WORDS = Pattern.compile(
            "(?i)\\b(\\d{1,2})\\s+(январ\\p{L}*|феврал\\p{L}*|март\\p{L}*|апрел\\p{L}*|ма[йя]\\p{L}*|июн\\p{L}*|июл\\p{L}*|август\\p{L}*|сентябр\\p{L}*|октябр\\p{L}*|ноябр\\p{L}*|декабр\\p{L}*)");

    private static final Pattern DEADLINE = Pattern.compile(
            "(?i)\\b(срок|дедлайн)\\b\\s*(?:до|к|—|-|:)?\\s*([^,;]+)");

    private static final Pattern PHONE = Pattern.compile(
            "(\\+?\\d[\\d\\s()-]{8,}\\d)");

    private static final String[][] UNIT_WORDS = {
            {"(?i)\\bвольт\\p{L}*\\b", "В"},
            {"(?i)\\bампер\\p{L}*\\b", "А"},
            {"(?i)\\bкиловатт\\p{L}*\\b", "кВт"},
            {"(?i)\\bватт\\p{L}*\\b", "Вт"},
            {"(?i)\\bмиллиампер\\p{L}*\\b", "мА"},
            {"(?i)\\bмиллиметр\\p{L}*\\b", "мм"},
            {"(?i)\\bсантиметр\\p{L}*\\b", "см"},
            {"(?i)\\bкилометр\\p{L}*\\b", "км"},
            {"(?i)\\bметр\\p{L}*\\b", "м"},
            {"(?i)\\bкилограмм\\p{L}*\\b", "кг"},
            {"(?i)\\bмиллиграмм\\p{L}*\\b", "мг"},
            {"(?i)\\bграмм\\p{L}*\\b", "г"},
            {"(?i)\\bлитр\\p{L}*\\b", "л"},
            {"(?i)\\bатмосфер\\p{L}*\\b", "атм"},
            {"(?i)\\bштук\\p{L}*\\b", "шт"},
            {"(?i)\\bпроцент\\p{L}*\\b", "%"},
            {"(?i)\\bрубл\\p{L}*\\b", "₽"},
            {"(?i)\\bминут\\p{L}*\\b", "мин"},
            {"(?i)\\bчас(а|ов|ы)?\\b", "ч"},
    };

    private static final String[] ONES = {
            "", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь",
            "девять", "десять", "одиннадцать", "двенадцать", "тринадцать",
            "четырнадцать", "пятнадцать", "шестнадцать", "семнадцать", "восемнадцать",
            "девятнадцать"
    };
    private static final String[] TENS = {
            "", "", "двадцать", "тридцать", "сорок", "пятьдесят", "шестьдесят",
            "семьдесят", "восемьдесят", "девяносто"
    };
    private static final String[] HUNDREDS = {
            "", "сто", "двести", "триста", "четыреста", "пятьсот", "шестьсот",
            "семьсот", "восемьсот", "девятьсот"
    };

    private Extractor() {
    }

    // ------------------------------------------------------------ основной вход

    public static Result extract(String raw) {
        Result result = new Result();
        if (raw == null || raw.trim().isEmpty()) {
            return result;
        }
        Map<String, Item> byName = new LinkedHashMap<>();
        Map<String, String> lastByUnit = new LinkedHashMap<>();
        String text = normalize(raw);

        Matcher phone = PHONE.matcher(text);
        if (phone.find() && text.toLowerCase(Locale.ROOT).contains("телефон")) {
            put(byName, new Item("Телефон", phone.group(1).trim()));
        }

        String[] phrases = text.split("[;\\n]");
        for (String phrase : phrases) {
            String p = phrase.trim();
            if (p.isEmpty()) {
                continue;
            }

            Matcher deadline = DEADLINE.matcher(p);
            if (deadline.find()) {
                String value = normalizeDate(deadline.group(2).trim());
                if (!value.isEmpty()) {
                    put(byName, new Item("Срок", value));
                }
                p = p.replace(deadline.group(0), " ").trim();
                if (p.isEmpty()) {
                    continue;
                }
            }

            Matcher code = CODE_MARKER.matcher(p);
            while (code.find()) {
                String name = capitalize(code.group(1));
                String value = code.group(2).replaceAll("[.,;]+$", "");
                put(byName, new Item(name, value));
            }

            String[] parts = p.split("[,]|\\s+и\\s+");
            int numericSegments = 0;
            List<Item> phraseItems = new ArrayList<>();
            List<String> phrasePlain = new ArrayList<>();
            for (String part : parts) {
                String seg = part.trim();
                if (seg.isEmpty()) {
                    continue;
                }
                List<Item> parsed = parseSegment(seg, lastByUnit);
                if (parsed.isEmpty()) {
                    phrasePlain.add(cleanPlain(seg));
                } else {
                    numericSegments++;
                    phraseItems.addAll(parsed);
                }
            }

            if (numericSegments == 0 && phrasePlain.size() >= 3) {
                result.listItems.addAll(phrasePlain);
            } else if (numericSegments == 0 && phrasePlain.size() == 1
                    && phrasePlain.get(0).length() > 3 && hasListMarker(p)) {
                result.listItems.add(phrasePlain.get(0));
            } else {
                for (Item item : phraseItems) {
                    put(byName, item);
                }
                for (String plain : phrasePlain) {
                    for (Item item : parseSegment(plain, lastByUnit)) {
                        put(byName, item);
                    }
                }
            }
        }

        for (Item item : byName.values()) {
            if (result.items.size() >= MAX_ROWS) {
                break;
            }
            result.items.add(item);
        }
        return result;
    }

    private static boolean hasListMarker(String phrase) {
        String lower = phrase.toLowerCase(Locale.ROOT);
        return lower.contains("нужно") || lower.contains("купить") || lower.contains("проверить")
                || lower.contains("взять") || lower.contains("позиции") || lower.contains("список");
    }

    // ------------------------------------------------------------- сегмент

    private static List<Item> parseSegment(String segment, Map<String, String> lastByUnit) {
        List<Item> out = new ArrayList<>();
        String seg = segment.trim();
        if (seg.isEmpty()) {
            return out;
        }
        Matcher section = SECTION.matcher(seg);
        if (section.find()) {
            String name = nameBefore(seg, section.start());
            if (name.isEmpty()) {
                name = "Сечение";
            }
            out.add(new Item(name, section.group(1) + "×" + section.group(2)));
            return out;
        }
        Matcher pair = PAIR.matcher(seg);
        if (pair.find()) {
            String name = cleanName(pair.group(1));
            String value = pair.group(2).trim();
            if (!name.isEmpty() && !value.isEmpty()) {
                out.add(new Item(name, value.replace(",", ".")));
                return out;
            }
        }
        Matcher q = QUANTITY.matcher(seg);
        while (q.find()) {
            String unit = q.group(2);
            String value = q.group(1).replace(",", ".") + " " + unit;
            String name = nameBefore(seg, q.start());
            if (name.isEmpty()) {
                name = nameAfter(seg, q.end());
            }
            boolean isPieces = "шт".equalsIgnoreCase(unit);
            if (name.toLowerCase(Locale.ROOT).contains("раз")) {
                // «взяли два раза по три штуки» — это количество, а не «раза»
                name = isPieces ? "Количество" : "";
            }
            if (name.isEmpty() && isPieces) {
                name = "Количество";
            }
            if (name.isEmpty()) {
                String previous = lastByUnit.get(unit.toLowerCase(Locale.ROOT));
                name = previous == null ? "" : previous;
            }
            if (name.isEmpty()) {
                name = "Значение";
            }
            lastByUnit.put(unit.toLowerCase(Locale.ROOT), capitalize(name));
            out.add(new Item(capitalize(name), value));
        }
        return out;
    }

    /** До трёх значимых слов перед числом. */
    private static String nameBefore(String line, int end) {
        int start = Math.max(0, end - 60);
        String prefix = line.substring(start, end);
        String[] words = prefix.split("[\\s,]+");
        List<String> picked = new ArrayList<>();
        for (int i = words.length - 1; i >= 0 && picked.size() < 3; i--) {
            String w = words[i].replaceAll("[^\\p{L}\\d№#]", "");
            if (w.isEmpty() || isStop(w)) {
                continue;
            }
            picked.add(0, w);
        }
        return cleanName(String.join(" ", picked));
    }

    /** Слова после числа — для обратного порядка («16 А автомат»). */
    private static String nameAfter(String line, int start) {
        if (start >= line.length()) {
            return "";
        }
        String tail = line.substring(start);
        String[] words = tail.split("[\\s,]+");
        List<String> picked = new ArrayList<>();
        for (String w : words) {
            String clean = w.replaceAll("[^\\p{L}\\d№#-]", "");
            if (clean.isEmpty() || isStop(clean)) {
                if (!picked.isEmpty()) {
                    break;
                }
                continue;
            }
            picked.add(clean);
            if (picked.size() == 2) {
                break;
            }
        }
        return cleanName(String.join(" ", picked));
    }

    private static boolean isStop(String word) {
        String w = word.toLowerCase(Locale.ROOT);
        for (String stop : STOP_WORDS) {
            if (stop.equals(w)) {
                return true;
            }
        }
        return false;
    }

    private static void put(Map<String, Item> byName, Item item) {
        String key = item.name.toLowerCase(Locale.ROOT).trim();
        if (key.isEmpty()) {
            return;
        }
        byName.put(key, item); // дедупликация: остаётся последнее значение
    }

    // ------------------------------------------------------------ нормализация

    static String normalize(String raw) {
        String text = raw;
        for (String[] pair : UNIT_WORDS) {
            text = text.replaceAll(pair[0], " " + pair[1]);
        }
        text = wordsToDigits(text);
        text = text.replaceAll(
                "(?i)(\\d+)\\s+на\\s+(\\d+)\\s+с\\s+половиной", "$1×$2.5");
        text = text.replaceAll("(?i)(\\d+)\\s+на\\s+(\\d+(?:[.,]\\d+)?)", "$1×$2");
        text = text.replaceAll("(?i)(\\d+)\\s*[хx]\\s*(\\d+(?:[.,]\\d+)?)", "$1×$2");
        text = text.replaceAll("(\\d+),(\\d+)", "$1.$2");
        text = text.replaceAll("[ \\t]{2,}", " ");
        return text;
    }

    /** «автомат на шестнадцать ампер» → «автомат на 16 А». */
    static String wordsToDigits(String text) {
        String[] tokens = text.split("\\s+");
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < tokens.length) {
            int consumed = 0;
            int value = 0;
            boolean any = false;
            while (i + consumed < tokens.length) {
                String token = tokens[i + consumed].toLowerCase(Locale.ROOT)
                        .replaceAll("[^\\p{L}]", "");
                Integer v = numberWord(token);
                if (v == null) {
                    break;
                }
                value += v;
                any = true;
                consumed++;
            }
            if (any && consumed > 0) {
                if (out.length() > 0) {
                    out.append(' ');
                }
                out.append(value);
                i += consumed;
            } else {
                if (out.length() > 0) {
                    out.append(' ');
                }
                out.append(tokens[i]);
                i++;
            }
        }
        return out.toString();
    }

    private static Integer numberWord(String word) {
        for (int i = 1; i < ONES.length; i++) {
            if (ONES[i].equals(word)) {
                return i;
            }
        }
        for (int i = 2; i < TENS.length; i++) {
            if (TENS[i].equals(word)) {
                return i * 10;
            }
        }
        for (int i = 1; i < HUNDREDS.length; i++) {
            if (HUNDREDS[i].equals(word)) {
                return i * 100;
            }
        }
        return null;
    }

    private static String normalizeDate(String value) {
        if (value == null) {
            return "";
        }
        String v = value.trim();
        Matcher words = DATE_WORDS.matcher(v);
        if (words.find()) {
            int day = Integer.parseInt(words.group(1));
            int month = monthOf(words.group(2));
            if (month > 0) {
                return String.format(Locale.US, "%02d.%02d", day, month);
            }
        }
        Matcher num = DATE_NUM.matcher(v);
        if (num.find()) {
            int day = Integer.parseInt(num.group(1));
            int month = Integer.parseInt(num.group(2));
            return String.format(Locale.US, "%02d.%02d", day, month);
        }
        return v;
    }

    private static int monthOf(String word) {
        String w = word.toLowerCase(Locale.ROOT);
        String[] roots = {"январ", "феврал", "март", "апрел", "ма", "июн", "июл",
                "август", "сентябр", "октябр", "ноябр", "декабр"};
        for (int i = 0; i < roots.length; i++) {
            if (w.startsWith(roots[i])) {
                return i + 1;
            }
        }
        return 0;
    }

    static String capitalize(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.substring(0, 1).toUpperCase(Locale.ROOT) + value.substring(1);
    }

    private static String cleanName(String value) {
        String name = value == null ? "" : value.trim();
        name = name.replaceAll("^[-,;:—–\\s]+", "").replaceAll("[-,;:—–\\s]+$", "");
        if (name.length() > 40) {
            name = name.substring(0, 40).trim();
        }
        return capitalize(name);
    }

    private static String cleanPlain(String value) {
        String v = value.trim().replaceAll("^[,;\\s]+|[,;\\s]+$", "");
        return capitalize(v);
    }

    // --------------------------------------------------------------- форматы

    public static String asTable(Result result) {
        if (result.isEmpty()) {
            return "Параметры и перечисления в тексте не найдены";
        }
        int width = 8;
        for (Item item : result.items) {
            width = Math.max(width, item.name.length());
        }
        width = Math.min(width, 28);
        StringBuilder sb = new StringBuilder();
        sb.append(pad("Параметр", width)).append(" | Значение\n");
        sb.append(repeat('-', width)).append("-+-").append(repeat('-', 20)).append('\n');
        for (Item item : result.items) {
            sb.append(pad(item.name, width)).append(" | ").append(item.value).append('\n');
        }
        if (!result.listItems.isEmpty()) {
            sb.append("\nСписок: ").append(String.join(", ", result.listItems)).append('\n');
        }
        return sb.toString().trim();
    }

    public static String asCompact(Result result) {
        if (result.isEmpty()) {
            return "Параметры и перечисления в тексте не найдены";
        }
        StringBuilder sb = new StringBuilder();
        for (Item item : result.items) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(item.name).append(": ").append(item.value);
        }
        if (!result.listItems.isEmpty()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append("Список: ").append(String.join(", ", result.listItems));
        }
        return sb.toString();
    }

    public static String asList(Result result) {
        if (result.isEmpty()) {
            return "Параметры и перечисления в тексте не найдены";
        }
        StringBuilder sb = new StringBuilder();
        for (Item item : result.items) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("• ").append(item.name).append(" — ").append(item.value);
        }
        if (!result.listItems.isEmpty()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("• Список: ").append(String.join(", ", result.listItems));
        }
        return sb.toString();
    }

    public static boolean hasData(String text) {
        return !extract(text).isEmpty();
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
