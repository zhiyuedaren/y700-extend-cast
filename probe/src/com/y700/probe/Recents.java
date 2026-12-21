package com.y700.probe;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** 最近启动的应用（最多 8 个，持久化在 SharedPreferences）。 */
final class Recents {
    static class Item {
        String pkg, cls, label;
    }

    private static final String PREFS = "y700";
    private static final String KEY = "recents";
    private static final int MAX = 8;

    private Recents() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void add(Context ctx, String pkg, String cls, String label) {
        List<Item> list = list(ctx);
        for (int i = list.size() - 1; i >= 0; i--) {
            Item it = list.get(i);
            if (it.pkg.equals(pkg) && it.cls.equals(cls)) list.remove(i);
        }
        Item n = new Item();
        n.pkg = pkg;
        n.cls = cls;
        n.label = label == null ? pkg : label;
        list.add(0, n);
        while (list.size() > MAX) list.remove(list.size() - 1);
        save(ctx, list);
    }

    static void remove(Context ctx, String pkg, String cls) {
        List<Item> list = list(ctx);
        for (int i = list.size() - 1; i >= 0; i--) {
            Item it = list.get(i);
            if (it.pkg.equals(pkg) && it.cls.equals(cls)) list.remove(i);
        }
        save(ctx, list);
    }

    static List<Item> list(Context ctx) {
        List<Item> out = new ArrayList<>();
        String raw = prefs(ctx).getString(KEY, "");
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

    static void save(Context ctx, List<Item> list) {
        StringBuilder sb = new StringBuilder();
        for (Item it : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(it.pkg).append('\u0001').append(it.cls).append('\u0001').append(it.label);
        }
        prefs(ctx).edit().putString(KEY, sb.toString()).apply();
    }
}
