package com.microui.zigeditor.terminal;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 终端页偏好：字号 + 底部功能键。
 * 功能键存成一张表（按钮文字 + 类型 + 内容），设置里可以随时增删改。
 */
final class TerminalKeys {

    static final String PREF = "terminal_prefs";
    private static final String KEY_FONT = "font_size";
    private static final String KEY_KEYS = "bottom_keys";
    private static final String KEY_VERSION = "keys_version";
    /** 键位表版本：升级默认键位时 +1，旧配置自动换成新默认。 */
    private static final int VERSION = 2;

    /** 发送一段命令文本，可勾选执行后自动回车。 */
    static final int TYPE_CMD = 0;
    /** 内置特殊键：Tab / 方向键 / Ctrl / 包管理。 */
    static final int TYPE_SPECIAL = 1;

    static final String SPECIAL_ESC = "esc";
    static final String SPECIAL_TAB = "tab";
    static final String SPECIAL_CTRL = "ctrl";
    static final String SPECIAL_ALT = "alt";
    static final String SPECIAL_HOME = "home";
    static final String SPECIAL_END = "end";
    static final String SPECIAL_PGUP = "pgup";
    static final String SPECIAL_PGDN = "pgdn";
    static final String SPECIAL_UP = "up";
    static final String SPECIAL_DOWN = "down";
    static final String SPECIAL_LEFT = "left";
    static final String SPECIAL_RIGHT = "right";
    static final String SPECIAL_PACKAGES = "packages";

    /** 一个底部功能键。 */
    static final class Key {
        final String label;
        final int type;
        final String value;
        final boolean enter;

        Key(String label, int type, String value, boolean enter) {
            this.label = label;
            this.type = type;
            this.value = value;
            this.enter = enter;
        }

        static Key cmd(String label, String value, boolean enter) {
            return new Key(label, TYPE_CMD, value, enter);
        }

        static Key special(String label, String value) {
            return new Key(label, TYPE_SPECIAL, value, false);
        }
    }

    private TerminalKeys() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static float fontSp(Context c) {
        return prefs(c).getFloat(KEY_FONT, 12f);
    }

    static void setFontSp(Context c, float sp) {
        prefs(c).edit().putFloat(KEY_FONT, sp).apply();
    }

    /**
     * 默认键位：两行、每行 7 键。
     * ESC Run / HOME ↑ END PGUP
     * TAB CTRL ALT ← ↓ → PGDN
     */
    static List<Key> defaults() {
        List<Key> out = new ArrayList<>();
        out.add(Key.special("ESC", SPECIAL_ESC));
        out.add(Key.cmd("Run", "zig build run", true));
        out.add(Key.cmd("/", "/", false));
        out.add(Key.special("HOME", SPECIAL_HOME));
        out.add(Key.special("↑", SPECIAL_UP));
        out.add(Key.special("END", SPECIAL_END));
        out.add(Key.special("PGUP", SPECIAL_PGUP));
        out.add(Key.special("TAB", SPECIAL_TAB));
        out.add(Key.special("CTRL", SPECIAL_CTRL));
        out.add(Key.special("ALT", SPECIAL_ALT));
        out.add(Key.special("←", SPECIAL_LEFT));
        out.add(Key.special("↓", SPECIAL_DOWN));
        out.add(Key.special("→", SPECIAL_RIGHT));
        out.add(Key.special("PGDN", SPECIAL_PGDN));
        return out;
    }

    /** 读取功能键；旧版本保存的键位会换成新的默认表。 */
    static List<Key> load(Context c) {
        if (prefs(c).getInt(KEY_VERSION, 0) < VERSION) {
            List<Key> fresh = defaults();
            save(c, fresh);
            return fresh;
        }
        String raw = prefs(c).getString(KEY_KEYS, null);
        if (raw == null) return defaults();
        try {
            JSONArray arr = new JSONArray(raw);
            List<Key> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String label = o.optString("label", "");
                if (label.isEmpty()) continue;
                out.add(new Key(label, o.optInt("type", TYPE_CMD),
                        o.optString("value", ""), o.optBoolean("enter", false)));
            }
            return out;
        } catch (Exception e) {
            return defaults();
        }
    }

    static void save(Context c, List<Key> keys) {
        JSONArray arr = new JSONArray();
        for (Key k : keys) {
            try {
                JSONObject o = new JSONObject();
                o.put("label", k.label);
                o.put("type", k.type);
                o.put("value", k.value);
                o.put("enter", k.enter);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        prefs(c).edit().putString(KEY_KEYS, arr.toString())
                .putInt(KEY_VERSION, VERSION).apply();
    }

    /** 设置页里每行下方的说明文字。 */
    static String describe(Key k) {
        if (k.type == TYPE_CMD) {
            String cmd = k.value.isEmpty() ? "（空）" : k.value;
            return "命令：" + cmd + (k.enter ? "  ＋ 回车" : "");
        }
        switch (k.value) {
            case SPECIAL_ESC: return "特殊键：Esc";
            case SPECIAL_TAB: return "特殊键：Tab";
            case SPECIAL_CTRL: return "特殊键：Ctrl";
            case SPECIAL_ALT: return "特殊键：Alt";
            case SPECIAL_HOME: return "特殊键：Home";
            case SPECIAL_END: return "特殊键：End";
            case SPECIAL_PGUP: return "特殊键：PageUp";
            case SPECIAL_PGDN: return "特殊键：PageDown";
            case SPECIAL_UP: return "特殊键：↑";
            case SPECIAL_DOWN: return "特殊键：↓";
            case SPECIAL_LEFT: return "特殊键：←";
            case SPECIAL_RIGHT: return "特殊键：→";
            case SPECIAL_PACKAGES: return "打开包管理页";
            default: return "特殊键：" + k.value;
        }
    }
}
