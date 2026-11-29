package ru.samokhin.voicekey;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Справочник пользовательских тегов: имя + цвет.
 *
 * Хранится в SharedPreferences, а на самих записях теги лежат в meta.json внутри
 * папки сессии — то есть в открытом архиве Download/Ai2sound-Archive. Скопировав
 * архив на ПК, теги останутся на месте.
 */
public final class TagStore {

    private static final String PREFS = "tags";
    private static final String KEY_LIST = "list";

    /** Готовая палитра для меток. */
    public static final int[] PALETTE = {
            0xFF2F6FED, // синий
            0xFF2E7D32, // зелёный
            0xFFC62828, // красный
            0xFFEF6C00, // оранжевый
            0xFF6A1B9A, // фиолетовый
            0xFF00838F, // бирюзовый
            0xFF5D4037, // коричневый
            0xFF455A64, // графит
    };

    public static final class Tag {
        public final String id;
        public final String name;
        public final int color;

        public Tag(String id, String name, int color) {
            this.id = id;
            this.name = name;
            this.color = color;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", name);
                o.put("color", color);
            } catch (Exception ignored) {
            }
            return o;
        }
    }

    private TagStore() {
    }

    public static List<Tag> all(Context ctx) {
        List<Tag> out = new ArrayList<>();
        String raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LIST, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String id = o.optString("id", "");
                String name = o.optString("name", "");
                if (name.isEmpty()) {
                    continue;
                }
                if (id.isEmpty()) {
                    id = UUID.randomUUID().toString();
                }
                out.add(new Tag(id, name, o.optInt("color", PALETTE[0])));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static Tag byId(Context ctx, String id) {
        for (Tag t : all(ctx)) {
            if (t.id.equals(id)) {
                return t;
            }
        }
        return null;
    }

    public static Tag findByName(Context ctx, String name) {
        for (Tag t : all(ctx)) {
            if (t.name.equalsIgnoreCase(name)) {
                return t;
            }
        }
        return null;
    }

    public static Tag create(Context ctx, String name, int color) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty()) {
            return null;
        }
        List<Tag> list = all(ctx);
        Tag existing = null;
        for (Tag t : list) {
            if (t.name.equalsIgnoreCase(clean)) {
                existing = t;
                break;
            }
        }
        if (existing != null) {
            return existing;
        }
        Tag tag = new Tag(UUID.randomUUID().toString(), clean, color);
        list.add(tag);
        save(ctx, list);
        return tag;
    }

    public static void update(Context ctx, String id, String name, int color) {
        List<Tag> list = all(ctx);
        for (int i = 0; i < list.size(); i++) {
            Tag t = list.get(i);
            if (t.id.equals(id)) {
                String clean = name == null ? t.name : name.trim();
                if (clean.isEmpty()) {
                    clean = t.name;
                }
                list.set(i, new Tag(t.id, clean, color));
                break;
            }
        }
        save(ctx, list);
    }

    public static void delete(Context ctx, String id) {
        List<Tag> list = all(ctx);
        List<Tag> keep = new ArrayList<>();
        for (Tag t : list) {
            if (!t.id.equals(id)) {
                keep.add(t);
            }
        }
        save(ctx, keep);
    }

    private static void save(Context ctx, List<Tag> list) {
        JSONArray arr = new JSONArray();
        for (Tag t : list) {
            arr.put(t.toJson());
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LIST, arr.toString()).commit();
    }
}
