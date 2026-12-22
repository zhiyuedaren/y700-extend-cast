package com.y700.probe;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.util.Log;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * 被投送第三方 App 的统一输入路由（第一阶段：只做模式判定与路由，不包含指针/语义引擎）。
 *
 * 判定优先级：
 *   1. 用户显式配置（SharedPreferences y700: input_mode_<pkg> = tv_native / pointer / semantic）；
 *   2. 未配置时只看第一层静态特征：包内是否有 CATEGORY_LEANBACK_LAUNCHER 入口；
 *      有 → TV_NATIVE；没有 → UNCONFIGURED（等待用户自行配置，不自动猜指针或语义）。
 *
 * 运行策略：
 *   TV_NATIVE       → 原生按键透传给 VD App；
 *   UNCONFIGURED    → 暂沿用旧的原生透传作为兼容兜底（日志会明确标为 fallback，不算已适配）；
 *   POINTER/SEMANTIC→ 路由已预留，引擎尚未接入；当前只消费按键并记日志，绝不伪装成原生支持。
 */
final class AppInputRouter {
    static final String TAG = "Y700Route";
    static final String PREFS = "y700";
    static final String KEY_PREFIX = "input_mode_";

    static final int MODE_UNCONFIGURED = 0;
    static final int MODE_TV_NATIVE = 1;
    static final int MODE_POINTER = 2;
    static final int MODE_SEMANTIC = 3;
    static final String[] MODE_NAMES = {"UNCONFIGURED", "TV_NATIVE", "POINTER", "SEMANTIC"};

    static final class Route {
        final String pkg, cls, label, source, reason, configuredValue;
        final int mode;

        Route(String pkg, String cls, String label, String source, int mode, String reason, String configuredValue) {
            this.pkg = pkg;
            this.cls = cls;
            this.label = label == null ? pkg : label;
            this.source = source;
            this.mode = mode;
            this.reason = reason;
            this.configuredValue = configuredValue;
        }

        String modeName() { return MODE_NAMES[Math.max(0, Math.min(MODE_NAMES.length - 1, mode))]; }

        String handlerName() {
            if (mode == MODE_TV_NATIVE) return "native_passthrough";
            if (mode == MODE_UNCONFIGURED) return "legacy_native_fallback";
            if (mode == MODE_POINTER) return "pointer_engine_pending";
            return "semantic_engine_pending";
        }

        boolean usesNativePassthrough() { return mode == MODE_TV_NATIVE || mode == MODE_UNCONFIGURED; }
    }

    private static volatile Route active;
    private static HashSet<String> leanbackPackages;

    private AppInputRouter() { }

    static Route active() { return active; }

    static void clear(Context c, String why) {
        Route old = active;
        if (old == null) return;
        active = null;
        if (old.mode == MODE_POINTER) Bridge.send("input_mode native");
        Log.i(TAG, "LEAVE app=" + old.label + " pkg=" + old.pkg + " mode=" + old.modeName() + " reason=" + why);
    }

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 用户显式配置的原始值；空白/auto 视为未配置。 */
    static String configuredRaw(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        try {
            String v = prefs(c).getString(KEY_PREFIX + pkg, null);
            if (v == null) return null;
            v = v.trim().toLowerCase(Locale.ROOT);
            if (v.isEmpty() || "auto".equals(v) || "default".equals(v)) return null;
            return v;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 设置/清除用户显式模式；传 MODE_UNCONFIGURED 清除覆盖，回到第一层默认判断。 */
    static boolean setConfiguredMode(Context c, String pkg, int mode) {
        if (pkg == null || pkg.isEmpty()) return false;
        SharedPreferences.Editor ed = prefs(c).edit();
        if (mode == MODE_UNCONFIGURED) ed.remove(KEY_PREFIX + pkg);
        else if (mode == MODE_TV_NATIVE) ed.putString(KEY_PREFIX + pkg, "tv_native");
        else if (mode == MODE_POINTER) ed.putString(KEY_PREFIX + pkg, "pointer");
        else if (mode == MODE_SEMANTIC) ed.putString(KEY_PREFIX + pkg, "semantic");
        else return false;
        return ed.commit();
    }

    static int parseConfiguredMode(String raw) {
        if (raw == null) return MODE_UNCONFIGURED;
        if ("tv_native".equals(raw) || "native".equals(raw) || "tv".equals(raw) || "passthrough".equals(raw)) return MODE_TV_NATIVE;
        if ("pointer".equals(raw) || "mouse".equals(raw) || "cursor".equals(raw)) return MODE_POINTER;
        if ("semantic".equals(raw) || "accessibility".equals(raw) || "a11y".equals(raw)) return MODE_SEMANTIC;
        return MODE_UNCONFIGURED;
    }

    /** 查询所有带 Leanback 启动入口的包（含 LAUNCHER+LEANBACK 或仅 LEANBACK）。 */
    private static synchronized HashSet<String> leanbackPackages(Context c) {
        if (leanbackPackages != null) return leanbackPackages;
        HashSet<String> set = new HashSet<>();
        try {
            PackageManager pm = c.getPackageManager();
            Intent it = new Intent(Intent.ACTION_MAIN);
            it.addCategory("android.intent.category.LEANBACK_LAUNCHER");
            List<ResolveInfo> ris = pm.queryIntentActivities(it, PackageManager.MATCH_ALL);
            if (ris != null) {
                for (ResolveInfo ri : ris) {
                    if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                        set.add(ri.activityInfo.packageName);
                    }
                }
            }
            Log.i(TAG, "Leanback entry packages=" + set.size() + " " + set);
        } catch (Throwable t) {
            Log.i(TAG, "Leanback query failed: " + t);
        }
        leanbackPackages = set;
        return set;
    }

    static synchronized boolean hasLeanbackEntry(Context c, String pkg) {
        return pkg != null && leanbackPackages(c).contains(pkg);
    }

    static synchronized void invalidateCache() { leanbackPackages = null; }

    static Route resolve(Context c, String pkg, String cls, String label, String source) {
        String raw = configuredRaw(c, pkg);
        if (raw != null) {
            int configured = parseConfiguredMode(raw);
            if (configured != MODE_UNCONFIGURED) {
                return new Route(pkg, cls, label, source, configured, "user_config", raw);
            }
            Log.i(TAG, "ignored invalid input_mode for pkg=" + pkg + " raw=" + raw);
        }
        if (hasLeanbackEntry(c, pkg)) {
            return new Route(pkg, cls, label, source, MODE_TV_NATIVE, "default_leanback_entry", null);
        }
        return new Route(pkg, cls, label, source, MODE_UNCONFIGURED, "no_leanback_entry_wait_user_config", null);
    }

    /** 桌面图标、抽屉应用库、运行中切回等所有第三方 App 入口统一调用。 */
    static Route enterApp(Context c, String pkg, String cls, String label, String source) {
        Route r = resolve(c, pkg, cls, label, source);
        active = r;
        // 指针模式：root 守护独占抓取实体遥控器并回传原始键；其他模式确保释放，恢复系统直接分发。
        Bridge.send(r.mode == MODE_POINTER ? "input_mode pointer" : "input_mode native");
        Log.i(TAG, "ENTER source=" + source + " app=" + r.label + " pkg=" + r.pkg + " activity=" + r.cls
                + " mode=" + r.modeName() + " reason=" + r.reason
                + (r.configuredValue == null ? "" : " configured=" + r.configuredValue)
                + " handler=" + r.handlerName());
        return r;
    }
}
