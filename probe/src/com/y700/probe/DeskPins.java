package com.y700.probe;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 首页（虚拟屏桌面）固定的应用列表。
 * - 抽屉里长按应用可固定到首页 / 取消固定
 * - 首页桌面长按图标可移除
 * 两边在同一个进程内，用静态监听器即时互相刷新。
 */
final class DeskPins {
    static class Item {
        String pkg, cls, label;
    }

    interface Listener {
        void onPinsChanged();
    }

    private static final String PREFS = "y700";
    private static final String KEY = "desk_pins";
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private DeskPins() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    static void removeListener(Listener l) {
        listeners.remove(l);
    }

    private static void notifyChanged() {
        for (Listener l : listeners) {
            try {
                l.onPinsChanged();
            } catch (Throwable ignored) {
            }
        }
    }

    static List<Item> list(Context c) {
        List<Item> out = new ArrayList<>();
        String raw = prefs(c).getString(KEY, "");
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            String[] p = line.split("\u0001");
            if (p.length >= 3) {
                Item it = new Item();
                it.pkg = p[0];
                it.cls = p[1];
                it.label = p[2];
                out.add(it);
            }
        }
        return out;
    }

    static boolean isPinned(Context c, String pkg, String cls) {
        if (pkg == null || cls == null) return false;
        for (Item it : list(c)) {
            if (pkg.equals(it.pkg) && cls.equals(it.cls)) return true;
        }
        return false;
    }

    /** 固定/取消固定，返回操作后的状态（true=已固定）。 */
    /** 幂等设置固定状态（撤销用），返回最终是否已固定。 */
    static boolean setPinned(Context c, String pkg, String cls, String label, boolean pinned) {
        if (pkg == null || cls == null) return false;
        List<Item> cur = list(c);
        int found = -1;
        for (int i = 0; i < cur.size(); i++) {
            if (pkg.equals(cur.get(i).pkg) && cls.equals(cur.get(i).cls)) { found = i; break; }
        }
        boolean changed = false;
        if (pinned && found < 0) {
            Item it = new Item();
            it.pkg = pkg; it.cls = cls; it.label = label == null ? pkg : label;
            cur.add(0, it);
            if (cur.size() > 12) cur.remove(cur.size() - 1);
            changed = true;
        } else if (!pinned && found >= 0) {
            cur.remove(found);
            changed = true;
        }
        if (changed) { save(c, cur); notifyChanged(); }
        return changed;
    }

    static boolean toggle(Context c, String pkg, String cls, String label) {
        if (pkg == null || cls == null) return false;
        List<Item> cur = list(c);
        boolean removed = false;
        for (int i = 0; i < cur.size(); i++) {
            if (pkg.equals(cur.get(i).pkg) && cls.equals(cur.get(i).cls)) {
                cur.remove(i);
                removed = true;
                break;
            }
        }
        if (!removed) {
            Item it = new Item();
            it.pkg = pkg;
            it.cls = cls;
            it.label = label == null ? pkg : label;
            cur.add(0, it);
            if (cur.size() > 12) cur.remove(cur.size() - 1);
        }
        save(c, cur);
        notifyChanged();
        return !removed;
    }

    static boolean remove(Context c, String pkg, String cls) {
        List<Item> cur = list(c);
        boolean removed = false;
        for (int i = 0; i < cur.size(); i++) {
            if (pkg.equals(cur.get(i).pkg) && cls.equals(cur.get(i).cls)) {
                cur.remove(i);
                removed = true;
                break;
            }
        }
        if (removed) {
            save(c, cur);
            notifyChanged();
        }
        return removed;
    }

    private static void save(Context c, List<Item> list) {
        StringBuilder sb = new StringBuilder();
        for (Item it : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(it.pkg).append('\u0001').append(it.cls).append('\u0001').append(it.label);
        }
        prefs(c).edit().putString(KEY, sb.toString()).apply();
    }
}
