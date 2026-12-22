package com.y700.probe;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v0.6「应用与任务中心」平板覆盖层（1600×1002 虚拟画布）。
 *  - 应用库：真实已安装启动器应用按用途自动归类；每张卡片右上角可见图钉，即点固定/取消 + 底部撤销条。
 *  - 运行中：从守护进程 files/tasks.txt 读取虚拟屏真实任务（按应用合并窗口），可切回前台、二次确认后关闭单个应用、全部关闭。
 *  - 长按任务卡片是高级入口：二次确认后 force-stop（仅卡死兜底）。
 */
public class AppPanel extends View {
    public static class AppItem {
        public String label, pkg, cls;
        public int cat;
        public Drawable icon;
        public String key() { return pkg + "/" + cls; }
    }

    public static class TaskGroup {
        public String pkg, cls, label;
        public Drawable icon;
        public int count;
    }

    public interface Listener {
        void onLaunch(AppItem item);
        void onClose();
        int getVdId();
    }

    static final int W = 1600, H = 1002, SIDE_W = 256;
    static final int COL_BG1 = 0xFF0D1814, COL_BG2 = 0xFF080E0C;
    static final int COL_TEXT = 0xFFF1F5F2, COL_SOFT = 0xFFDDE9E3, COL_DIM = 0xFF93A89F, COL_FAINT = 0xFF63786F;
    static final int COL_JADE = 0xFF4ADEA8, COL_JADE_SOFT = 0xFF7BEBC2, COL_INK = 0xFF052017;
    static final int COL_CORAL = 0xFFFF7A76, COL_CORAL_TEXT = 0xFFFFADA7, COL_AMBER = 0xFFF2B866, COL_BLUE = 0xFF7DB7E8;
    static final int COL_PINK = 0xFFFF198F, COL_PINK_TEXT = 0xFFFF8BC8;
    static final String[] CAT_NAMES = {"影音", "游戏", "社交", "办公", "工具", "系统"};
    static final String[] CAT_GLYPHS = {"影", "游", "社", "办", "工", "系"};
    static final int[] CAT_GLYPH_FG = {0xFFFFB39A, 0xFFF2C578, 0xFF7BEBC2, 0xFF9ACBF2, 0xFFCAB6F0, 0xFFA9B9B2};
    static final int[] CAT_GLYPH_BG = {0x26FF7A76, 0x24F2B866, 0x214ADEA8, 0x247DB7E8, 0x24B194EB, 0x12FFFFFF};

    // 画布 1600×1002 按 s≈1.9 铺满平板物理屏（设计 px × 0.69 ≈ sp）。
    // v0.6 字体比例：不再所有字号统一 ×1.4（会把标题和应用名一起吹大），改为按角色分级：
    //  · 页面大标题 35→40（约28sp），保持主次分明；  · 统计大数字 26→32（约22sp）；
    //  · 分组标题 17.5→22（约15sp）；              · 应用名/侧栏正文 14.5~15→19.4~20（约13.5sp）；
    //  · 小字 11~13→15~17（约10.5~11.7sp），保证可读但不再抢视觉。
    static float scaleFont(float size) {
        if (size >= 35f) return 40f;
        if (size >= 26f) return size * 1.23f;
        if (size >= 24f) return size * 1.15f;
        if (size >= 20f) return size * 1.12f;
        if (size >= 18f) return size * 1.20f;
        if (size >= 17.5f) return size * 1.26f;
        if (size >= 17f) return size * 1.27f;
        if (size >= 16f) return size * 1.25f;
        if (size >= 15f) return size * 1.33f;
        if (size >= 14f) return size * 1.34f;
        if (size >= 13f) return size * 1.32f;
        if (size >= 12f) return size * 1.30f;
        return size * 1.36f;
    }

    static TextPaint fp(float size, int color, android.graphics.Typeface tf) {
        return U.text(scaleFont(size), color, tf);
    }

    Listener listener;
    Handler h = new Handler(Looper.getMainLooper());
    float s = 1f, offX = 0f, offY = 0f;
    int tab = 0;                 // 0 应用库, 1 运行中
    int category = -1;           // -1 全部, 0..5
    float scrollLib = 0f, scrollTasks = 0f, maxLib = 0f, maxTasks = 0f;

    final List<AppItem> all = new ArrayList<>();
    volatile boolean loaded = false, loading = false;
    final HashSet<String> pinnedKeys = new HashSet<>();
    final List<TaskGroup> tasks = new ArrayList<>();
    boolean tasksValid = false;
    int tasksVd = -1;
    long tasksStamp = 0;

    // 命中区域（每帧重建，均在设计坐标）
    static class CardHit {
        RectF card = new RectF(), pin = new RectF(); AppItem item;
        int group, row, col, rows, groupStart, groupSize;
    }
    static class TaskHit { RectF card = new RectF(), open = new RectF(), stop = new RectF(); TaskGroup group; }
    final List<CardHit> cardHits = new ArrayList<>();
    final List<TaskHit> taskHits = new ArrayList<>();
    final RectF rNavLib = new RectF(22, 106, 234, 162), rNavRun = new RectF(22, 170, 234, 226);
    final RectF rClose = new RectF(204, 34, 236, 68);
    final RectF[] rCats = new RectF[6];
    final RectF rAllClose = new RectF(1438, 35, 1560, 81);
    RectF rDialogCancel = new RectF(), rDialogConfirm = new RectF(), rSnackAction = new RectF();
    float snackW = 0f, dialogTop = 0f, dialogH = 0f;

    // 对话框：0 无，1 关闭单个任务，2 强制停止，3 全部关闭
    int dialogType = 0;
    TaskGroup dialogGroup;
    // 撤销条：固定/取消固定后 6 秒内可撤销
    String snackMsg = "";
    String snackAction = "";
    AppItem snackItem;
    boolean snackUndoPinned = false;
    long snackUntil = 0L;

    // 触摸
    static final float SLOP = 18f;
    float downX, downY, downScroll;
    long downT;
    boolean moved, longFired, downInSnack, downInContent;
    int downKind, downIdx;
    // 遥控抽屉焦点：右侧 App 网格、左侧统一栏目列、右侧任务块、右上全部关闭。
    static final int REMOTE_ZONE_APP = 0, REMOTE_ZONE_SIDEBAR = 1, REMOTE_ZONE_TASK = 2, REMOTE_ZONE_ALLCLOSE = 3;
    // 左侧列统一顺序：应用库、运行中、全部、六个分类；上下自由选择，与分类平等。
    static final int SIDE_LIB = 0, SIDE_RUN = 1, SIDE_ALL = 2, SIDE_CAT_BASE = 3, SIDE_COUNT = 9;
    static final long REMOTE_LONG_MS = 560L;
    boolean remoteVisible = false;
    int remoteZone = REMOTE_ZONE_APP;
    String remoteAppKey = null;
    int remoteSidebar = SIDE_ALL;
    String remoteTaskPkg = null;
    String remoteTaskReturnPkg = null;
    boolean remoteOkHeld = false, remoteLongFired = false;
    int remoteDialogFocus = 1; // 任务确认框：1=取消（安全默认），2=确认关闭/强制停止
    boolean remoteDialogVisible = false, remoteDialogPressed = false;
    boolean tasksEmptiedByPanel = false; // 本次任务栏里确认关闭后任务已清空：关闭浮层应回桌面而不是旧App
    static final int HIT_NONE = 0, HIT_APP = 1, HIT_PIN = 2, HIT_NAV_LIB = 3, HIT_NAV_RUN = 4, HIT_CAT = 5,
            HIT_TASK_OPEN = 6, HIT_TASK_STOP = 7, HIT_TASK_CARD = 8, HIT_ALLCLOSE = 9, HIT_SNACK = 10, HIT_CLOSE = 11;
    static final int DIALOG_NONE = 0, DIALOG_CANCEL = 1, DIALOG_CONFIRM = 2;
    int downDialog = DIALOG_NONE;

    // 应用库长按小卡片：操作方式（TV原生/指针）+ 钉到首页/取消。
    static final int ACTION_HIT_NONE = 0, ACTION_HIT_CLOSE = 1, ACTION_HIT_PIN = 2, ACTION_HIT_NATIVE = 3, ACTION_HIT_POINTER = 4;
    static final int ACTION_FOCUS_PIN = 0, ACTION_FOCUS_NATIVE = 1, ACTION_FOCUS_POINTER = 2;
    boolean actionCardOpen = false, actionOkPressed = false;
    AppItem actionItem;
    int actionFocus = ACTION_FOCUS_PIN, downActionHit = ACTION_HIT_NONE;
    RectF rActionCard = new RectF(), rActionClose = new RectF(), rActionPin = new RectF(), rActionNative = new RectF(), rActionPointer = new RectF();

    public AppPanel(Context c) {
        super(c);
        setBackground(null);
        // y=281 留给「全部」，六个具体分类从 y=329 开始，避免第一项与“全部”重叠出现重影
        for (int i = 0; i < rCats.length; i++) rCats[i] = new RectF(22, 329 + i * 48, 234, 373 + i * 48);
    }

    public void setListener(Listener l) { listener = l; }

    /** 电视端只读镜像：与 CastChrome 同一机制，宿主面板每次重绘同步通知电视覆盖层。 */
    Runnable tvInvalidator;

    public void setTvInvalidator(Runnable r) { tvInvalidator = r; }

    @Override public void invalidate() {
        super.invalidate();
        Runnable r = tvInvalidator;
        if (r != null) r.run();
    }

    public void prepare() {
        loadAppsAsync();
        requestTasks();
    }

    public void open(int which) {
        openInternal(which == 1 ? 1 : 0, false);
    }

    /** 遥控长按 MENU：无论当前在哪一屏/哪个栏目，都直接打开运行中并把焦点放到第一个任务块。 */
    public void openTasksDirect() {
        openInternal(1, true);
    }

    void openInternal(int which, boolean directTask) {
        this.tab = which == 1 ? 1 : 0;
        this.dialogType = 0; dialogGroup = null;
        this.snackUntil = 0;
        moved = false; longFired = false; downInSnack = false;
        h.removeCallbacks(remoteLongPressTask);
        remoteOkHeld = false; remoteLongFired = false;
        remoteDialogVisible = false; remoteDialogPressed = false; remoteDialogFocus = 1;
        actionCardOpen = false; actionItem = null; actionOkPressed = false; downActionHit = ACTION_HIT_NONE;
        tasksEmptiedByPanel = false;
        if (tab == 0) {
            // 每次进入应用抽屉都从“全部”顶部开始，默认遥控焦点是第一张 App 卡片。
            category = -1;
            scrollLib = 0f;
            remoteZone = REMOTE_ZONE_APP;
            remoteAppKey = null;
            remoteSidebar = SIDE_ALL;
            remoteVisible = true;
            Log.i("Y700Panel", "drawer open -> zone=app category=all default=first_app");
        } else {
            // 底栏“多任务”先停在左侧运行中栏目；长按 MENU 则直接进入右侧任务块。
            remoteSidebar = SIDE_RUN;
            remoteZone = directTask ? REMOTE_ZONE_TASK : REMOTE_ZONE_SIDEBAR;
            remoteTaskPkg = null;
            remoteTaskReturnPkg = null;
            remoteVisible = true;
            Log.i("Y700Panel", directTask
                    ? "tasks open direct by long MENU -> zone=task default=first_task"
                    : "tasks open -> zone=sidebar focus=运行中");
        }
        refreshPinned();
        setVisibility(VISIBLE);
        if (!loaded) loadAppsAsync();
        if (tab == 1) {
            tasksValid = false;
            requestTasks();
            h.removeCallbacks(taskPoll);
            h.postDelayed(taskPoll, 380);
        } else h.removeCallbacks(taskPoll);
        invalidate();
    }

    void hideOverlay() {
        h.removeCallbacks(taskPoll);
        setVisibility(GONE);
        if (listener != null) listener.onClose();
    }

    void refreshPinned() {
        pinnedKeys.clear();
        for (DeskPins.Item it : DeskPins.list(getContext())) pinnedKeys.add(it.pkg + "/" + it.cls);
    }

    boolean isPinned(AppItem it) { return pinnedKeys.contains(it.key()); }
    boolean isTaskPinned(TaskGroup g) {
        String p = g.pkg + "/";
        for (String k : pinnedKeys) if (k.startsWith(p)) return true;
        return false;
    }

    int vdId() { return listener == null ? -1 : listener.getVdId(); }

    void requestTasks() {
        int vd = vdId();
        if (vd > 0) Bridge.send("vd_tasks " + vd);
    }

    final Runnable taskPoll = new Runnable() {
        @Override public void run() {
            if (getVisibility() != VISIBLE || tab != 1) return;
            readTasksFile();
            requestTasks();
            invalidate();
            h.postDelayed(this, 900);
        }
    };

    void readTasksFile() {
        int vd = vdId();
        if (vd <= 0) return;
        File f = new File(getContext().getFilesDir(), "tasks.txt");
        if (!f.exists()) return;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            String head = br.readLine();
            if (head == null) return;
            String[] hp = head.split("\\s+");
            if (hp.length < 3 || !"ok".equals(hp[0])) return;
            long stamp = Long.parseLong(hp[1]);
            int fileVd = Integer.parseInt(hp[2]);
            if (fileVd != vd || stamp < tasksStamp) return;
            Map<String, TaskGroup> map = new LinkedHashMap<>();
            String line;
            boolean end = false;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("end ")) { end = true; break; }
                String[] p = line.split("\\s+");
                if (p.length < 4 || !"task".equals(p[0])) continue;
                String pkg = p[2], cls = p[3];
                if ("com.y700.probe".equals(pkg)) continue;
                TaskGroup g = map.get(pkg);
                if (g == null) {
                    g = new TaskGroup();
                    g.pkg = pkg; g.cls = cls; g.count = 0;
                    resolveTaskApp(g);
                    map.put(pkg, g);
                }
                g.count++;
            }
            if (!end) return;
            tasksStamp = stamp;
            tasksVd = fileVd;
            tasks.clear();
            tasks.addAll(map.values());
            tasksValid = true;
            if (tab == 1 && remoteZone == REMOTE_ZONE_TASK && tasks.isEmpty()) {
                remoteZone = REMOTE_ZONE_SIDEBAR;
                remoteSidebar = SIDE_RUN;
                remoteTaskPkg = null;
                Log.i("Y700Panel", "tasks refresh empty -> focus back to sidebar 运行中");
            }
        } catch (Throwable ignored) {
        }
    }

    void resolveTaskApp(TaskGroup g) {
        try {
            PackageManager pm = getContext().getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(g.pkg, 0);
            g.label = String.valueOf(pm.getApplicationLabel(ai));
            try { g.icon = pm.getActivityIcon(new android.content.ComponentName(g.pkg, g.cls)); }
            catch (Throwable t) { g.icon = pm.getApplicationIcon(ai); }
        } catch (Throwable t) {
            g.label = g.pkg; g.icon = null;
        }
    }

    // ---------------- 真实应用列表与自动归类 ----------------
    void loadAppsAsync() {
        if (loaded || loading) return;
        loading = true;
        final Context ctx = getContext().getApplicationContext();
        new Thread(() -> {
            final List<AppItem> list = new ArrayList<>();
            try {
                PackageManager pm = ctx.getPackageManager();
                Intent it = new Intent(Intent.ACTION_MAIN);
                it.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> ris = pm.queryIntentActivities(it, 0);
                HashSet<String> seen = new HashSet<>();
                for (ResolveInfo ri : ris) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    String cls = ri.activityInfo.name;
                    if ("com.y700.probe".equals(pkg) || (pkg + "/" + cls).equals("com.android.settings/.FallbackHome")) continue;
                    if (!seen.add(pkg + "/" + cls)) continue;
                    AppItem a = new AppItem();
                    a.pkg = pkg; a.cls = cls;
                    try { a.label = String.valueOf(ri.loadLabel(pm)); } catch (Throwable t) { a.label = pkg; }
                    if (a.label.trim().isEmpty()) a.label = pkg;
                    try { a.icon = ri.loadIcon(pm); } catch (Throwable t) { a.icon = null; }
                    ApplicationInfo ai = ri.activityInfo.applicationInfo;
                    a.cat = classify(a, ai);
                    list.add(a);
                }
                final Collator col = Collator.getInstance(Locale.CHINA);
                Collections.sort(list, new Comparator<AppItem>() {
                    @Override public int compare(AppItem a, AppItem b) {
                        if (a.cat != b.cat) return a.cat - b.cat;
                        return col.compare(a.label, b.label);
                    }
                });
            } catch (Throwable t) {
                android.util.Log.e("Y700Panel", "load apps err " + t);
            }
            h.post(() -> {
                all.clear(); all.addAll(list); loaded = true; loading = false;
                if (getVisibility() == VISIBLE) invalidate();
                android.util.Log.i("Y700Panel", "apps=" + all.size() + " tasks=" + tasks.size());
            });
        }, "apps-load").start();
    }

    int classify(AppItem a, ApplicationInfo ai) {
        String p = (a.pkg + " " + a.label).toLowerCase(Locale.ROOT);
        if (ai != null && ai.category == ApplicationInfo.CATEGORY_GAME) return 1;
        if (containsAny(p, "王者", "和平精英", "原神", "崩坏", "星穹", "金铲铲", "蛋仔", "王者荣耀", "游戏", "game", "tmgp", "sgame", "mihoyo", "hoyoverse", "activision", "supercell", "riot", "starrail", "yuanshen", "genshin", "honor of kings", "和平营地")) return 1;
        if (containsAny(p, "视频", "影视", "播放器", "音乐", "影音", "video", "bilibili", "bili", "qqlive", "iqiyi", "youku", "mgtv", "douyin", "kuaishou", " aweme", "youtube", "netflix", "spotify", "music", "kugou", "kuwo", "neteasemusic", "cloudmusic", "mike", "mango", "tv.danmaku", "cctv", "央视频", "西瓜", "好看")) return 0;
        if (containsAny(p, "微信", "wechat", "weixin", "qq", "tim", "微博", "weibo", "小红书", "xingin", "rednote", "知乎", "zhihu", "贴吧", "tieba", "豆瓣", "douban", "telegram", "whatsapp", "facebook", "instagram", "twitter", "threads", "钉钉", "dingtalk", "飞书", "feishu", "lark")) {
            if (containsAny(p, "钉钉", "dingtalk", "飞书", "feishu", "lark")) return 3;
            return 2;
        }
        if (containsAny(p, "wps", "office", "word", "excel", "powerpoint", "文档", "docs", "tencent.doc", "金山", "onenote", "notion", "印象笔记", "evernote", "邮件", "email", "mail", "日历", "calendar", "笔记", "notes", "pdf", "扫描", "全能扫描", "caiji", "便签", "记事")) return 3;
        if (containsAny(p, "设置", "settings", "系统更新", "文件管理", "文件", "file", "桌面", "launcher", "systemui", "电话", "拨号", "dialer", "联系人", "contacts", "短信", "messaging", "相机", "camera", "相册", "gallery", "时钟", "clock", "计算器", "calculator", "录屏", "屏幕录制", "下载", "download")) {
            boolean sys = ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            if (!containsAny(p, "wps", "office", "pad", "便签", "笔记")) return sys ? 5 : 4;
        }
        if (ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) return 5;
        return 4;
    }

    static boolean containsAny(String s, String... keys) {
        for (String k : keys) if (s.contains(k)) return true;
        return false;
    }

    static int countCat(List<AppItem> list, int cat) {
        int n = 0; for (AppItem a : list) if (a.cat == cat) n++; return n;
    }

    // ---------------- 绘制入口 ----------------
    void fit() {
        int w = getWidth(), hh = getHeight();
        if (w <= 0 || hh <= 0) return;
        s = Math.min(w / (float) W, hh / (float) H);
        offX = (w - W * s) / 2f; offY = (hh - H * s) / 2f;
    }

    @Override protected void onSizeChanged(int w, int hh, int oldw, int oldh) { super.onSizeChanged(w, hh, oldw, oldh); fit(); }

    /** 纯绘制：所有坐标均为1600×1002设计坐标，调用前画布已变换；宿主与电视只读镜像共用同一份状态。 */
    void drawScene(Canvas c) {
        drawBackground(c);
        drawSidebar(c);
        if (tab == 0) drawLibrary(c); else drawTasks(c);
        if (dialogType == 0) drawSnack(c); else drawDialog(c);
        if (remoteVisible && dialogType == 0 && !actionCardOpen) drawRemoteFocus(c);
        if (actionCardOpen && tab == 0) drawActionCard(c);
    }

    @Override protected void onDraw(Canvas c) {
        fit();
        c.save(); c.translate(offX, offY); c.scale(s, s);
        drawScene(c);
        c.restore();
    }

    /**
     * 电视端只读覆盖层：16:10设计画布等比适配到16:9电视（高度贴合、左右窄暗边），铺满整帧遮住底层App。
     * 不改动宿主View的s/off/命中坐标，不处理触摸，只读同一实例的tab/滚动/遥控焦点/弹窗/实时任务列表。
     */
    public void drawTvOverlay(Canvas c, int w, int h) {
        if (w <= 0 || h <= 0) return;
        float ts = Math.min(w / (float) W, h / (float) H);
        float ox = (w - W * ts) / 2f, oy = (h - H * ts) / 2f;
        c.save();
        c.drawColor(COL_BG2);
        c.translate(ox, oy);
        c.scale(ts, ts);
        drawScene(c);
        c.restore();
    }

    void drawBackground(Canvas c) {
        Paint bg = U.fill(0xFFFFFFFF);
        bg.setShader(new LinearGradient(0, 0, W, H, new int[]{COL_BG1, COL_BG2}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, bg);
        Paint g1 = U.fill(0xFFFFFFFF);
        g1.setShader(new RadialGradient(70, 0, 690, new int[]{0x224ADEA8, 0x004ADEA8}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, g1);
        Paint g2 = U.fill(0xFFFFFFFF);
        g2.setShader(new RadialGradient(1560, 1002, 650, new int[]{0x167DB7E8, 0x007DB7E8}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, g2);
    }

    void drawSidebar(Canvas c) {
        boolean run = tab == 1;
        c.drawRect(0, 0, SIDE_W, H, U.fill(0xB3070D0B));
        c.drawRect(SIDE_W - 1, 0, SIDE_W, H, U.fill(0x12FFFFFF));
        // 品牌
        U.rr(c, 22, 30, 42, 42, 13, U.fill(0xFF42D8A1));
        drawCast(c, 43, 51, 24, COL_INK);
        // 左上角只保留品牌名，不再显示“Y700 扩展投送”副文案；标题与左侧图标垂直居中
        c.drawText("应用与任务", 76, 56, fp(18, 0xFFF4F8F5, U.BOLD));
        U.rr(c, rClose.left, rClose.top, rClose.width(), rClose.height(), 12, U.fill(0x0FFFFFFF));
        U.rr(c, rClose.left, rClose.top, rClose.width(), rClose.height(), 12, U.stroke(0x1AFFFFFF, 1));
        U.iconClose(c, rClose.centerX(), rClose.centerY(), 17, 0xFFB9CBC2);
        // 主入口
        drawNav(c, rNavLib, "应用库", !run, U.HIT_GRID);
        drawNav(c, rNavRun, "运行中", run, U.HIT_LAYERS);
        if (!run) {
            String cnt = String.valueOf(tasksValid ? tasks.size() : 0);
            // 运行中数量徽标
            U.rr(c, 180, 186, 42, 24, 9, U.fill(0x13FFFFFF));
            TextPaint cp = fp(12.5f, 0xFFB9CBC2, U.BOLD); cp.setTextAlign(Paint.Align.CENTER);
            c.drawText(cnt, 201, 203, cp); cp.setTextAlign(Paint.Align.LEFT);
        }
        c.drawText("应用分类", 34, 271, fp(11.5f, COL_FAINT, U.BOLD));
        // 分类行
        for (int i = -1; i < CAT_NAMES.length; i++) {
            RectF r = i < 0 ? rCats[0] : rCats[i];
            float top = i < 0 ? 281 : rCats[i].top;
            boolean active = !run && category == i;
            if (active) { U.rr(c, 22, top, 212, 44, 13, U.fill(0x14FFFFFF)); U.rr(c, 22, top, 212, 44, 13, U.stroke(0x14FFFFFF, 1)); }
            String name = i < 0 ? "全部" : CAT_NAMES[i];
            String glyph = i < 0 ? "全" : CAT_GLYPHS[i];
            int fg = i < 0 ? 0xFFB6C8BF : CAT_GLYPH_FG[i];
            int bg = i < 0 ? 0x1EFFFFFF : CAT_GLYPH_BG[i];
            if (active && i >= 0) { /* keep category colour */ }
            U.rr(c, 34, top + 9, 26, 26, 8, U.fill(bg));
            TextPaint gp = fp(12, fg, U.BOLD); gp.setTextAlign(Paint.Align.CENTER);
            c.drawText(glyph, 47, top + 27, gp); gp.setTextAlign(Paint.Align.LEFT);
            c.drawText(name, 71, top + 28, fp(14.5f, active ? 0xFFF0F6F3 : 0xFFAABBB2, active ? U.MED : U.SANS));
            int n = i < 0 ? all.size() : countCat(all, i);
            TextPaint np = fp(12.5f, active ? 0xFFB5C8BF : COL_FAINT, U.SANS); np.setTextAlign(Paint.Align.RIGHT);
            c.drawText(String.valueOf(n), 222, top + 27, np); np.setTextAlign(Paint.Align.LEFT);
        }
        // 左下角只保留两个数量：运行任务 / 首页快捷方式（不再显示“虚拟屏”标题与分辨率文案）
        int y = 892;
        U.rr(c, 22, y, 102, 82, 17, U.fill(0x12FFFFFF));
        U.rr(c, 22, y, 102, 82, 17, U.stroke(0x18FFFFFF, 1));
        U.rr(c, 132, y, 102, 82, 17, U.fill(0x12FFFFFF));
        U.rr(c, 132, y, 102, 82, 17, U.stroke(0x18FFFFFF, 1));
        // 两个数量卡内的数字和标签都以各自卡片中心线居中对齐
        TextPaint num1 = U.text(31, 0xFFF2F7F4, U.BOLD), num2 = U.text(31, 0xFFF2F7F4, U.BOLD);
        TextPaint lab1 = U.text(14.5f, COL_DIM, U.SANS), lab2 = U.text(14.5f, COL_DIM, U.SANS);
        num1.setTextAlign(Paint.Align.CENTER); num2.setTextAlign(Paint.Align.CENTER);
        lab1.setTextAlign(Paint.Align.CENTER); lab2.setTextAlign(Paint.Align.CENTER);
        c.drawText(String.valueOf(tasksValid ? tasks.size() : 0), 73, y + 37, num1);
        c.drawText("运行任务", 73, y + 61, lab1);
        c.drawText(String.valueOf(pinnedKeys.size()), 183, y + 37, num2);
        c.drawText("首页快捷方式", 183, y + 61, lab2);
    }

    int[] vdResolution() {
        int w = 3840, hh = 2160;
        Context app = getContext().getApplicationContext();
        int idx = app.getSharedPreferences("y700", Context.MODE_PRIVATE).getInt("res", 2);
        if (idx == 0) { w = 2560; hh = 1440; } else if (idx == 1) { w = 1920; hh = 1080; }
        return new int[]{w, hh};
    }

    void drawCast(Canvas c, float cx, float cy, float size, int color) {
        float k = size / 24f;
        Paint p = U.stroke(color, 1.9f * k);
        U.rr(c, cx - 9.2f * k, cy - 7.4f * k, 18.4f * k, 14.2f * k, 3.2f * k, p);
        android.graphics.Path tri = new android.graphics.Path();
        tri.moveTo(cx - 2.2f * k, cy - 2.4f * k); tri.lineTo(cx + 2.4f * k, cy + 0.3f * k); tri.lineTo(cx - 2.2f * k, cy + 3.2f * k); tri.close();
        c.drawPath(tri, U.fill(color));
    }

    void drawNav(Canvas c, RectF r, String label, boolean active, int icon) {
        if (active) {
            Paint p = U.fill(0xFFFFFFFF);
            p.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom, new int[]{0x2B4ADEA8, 0x134ADEA8}, null, Shader.TileMode.CLAMP));
            U.rr(c, r.left, r.top, r.width(), r.height(), 17, p);
            U.rr(c, r.left, r.top, r.width(), r.height(), 17, U.stroke(0x4D4ADEA8, 1));
        }
        float cy = r.centerY();
        if (icon == U.HIT_GRID) U.iconGrid(c, r.left + 25, cy, 23, active ? COL_JADE : 0xFF8EA39A);
        else U.iconLayers(c, r.left + 25, cy, 23, active ? COL_JADE : 0xFF8EA39A);
        c.drawText(label, r.left + 48, cy + 5, fp(15.5f, active ? COL_JADE_SOFT : 0xFFA5B8AF, active ? U.MED : U.SANS));
    }

    // ---------------- 应用库 ----------------
    int effectiveInputMode(AppItem a) {
        if (a == null) return AppInputRouter.MODE_UNCONFIGURED;
        int cfg = AppInputRouter.parseConfiguredMode(AppInputRouter.configuredRaw(getContext(), a.pkg));
        if (cfg != AppInputRouter.MODE_UNCONFIGURED) return cfg;
        if (AppInputRouter.hasLeanbackEntry(getContext(), a.pkg)) return AppInputRouter.MODE_TV_NATIVE;
        return AppInputRouter.MODE_UNCONFIGURED;
    }

    boolean hasUserMode(AppItem a) {
        return a != null && AppInputRouter.parseConfiguredMode(AppInputRouter.configuredRaw(getContext(), a.pkg)) != AppInputRouter.MODE_UNCONFIGURED;
    }

    void drawModeBadge(Canvas c, float cx, float cy, int mode) {
        String label; int bg, stroke, fg;
        if (mode == AppInputRouter.MODE_POINTER) {
            label = "指针"; bg = 0x30FF198F; stroke = 0x99FF198F; fg = COL_PINK_TEXT;
        } else if (mode == AppInputRouter.MODE_TV_NATIVE) {
            label = "TV原生"; bg = 0x244ADEA8; stroke = 0x804ADEA8; fg = COL_JADE_SOFT;
        } else {
            label = "默认"; bg = 0x12FFFFFF; stroke = 0x2EFFFFFF; fg = 0xFFA8BDB2;
        }
        TextPaint p = fp(10.5f, fg, U.BOLD);
        p.setTextAlign(Paint.Align.CENTER);
        float w = p.measureText(label) + 20f, hh = 21f;
        U.rr(c, cx - w / 2f, cy - hh / 2f, w, hh, 10f, U.fill(bg));
        U.rr(c, cx - w / 2f, cy - hh / 2f, w, hh, 10f, U.stroke(stroke, 1f));
        c.drawText(label, cx, cy + 5f, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    void drawActionModeButton(Canvas c, RectF r, String title, String desc, boolean nativeMode, boolean current, boolean focused) {
        int accent = nativeMode ? COL_JADE : COL_PINK;
        int accentText = nativeMode ? COL_JADE_SOFT : COL_PINK_TEXT;
        int bg = current ? (nativeMode ? 0x264ADEA8 : 0x30FF198F) : 0x0DFFFFFF;
        int border = current ? (accent & 0x00FFFFFF) | 0xAA000000 : 0x24FFFFFF;
        U.rr(c, r.left, r.top, r.width(), r.height(), 17f, U.fill(bg));
        U.rr(c, r.left, r.top, r.width(), r.height(), 17f, U.stroke(border, current ? 2f : 1f));
        if (focused) {
            Paint glow = U.stroke((accent & 0x00FFFFFF) | 0x55000000, 8f);
            U.rr(c, r.left - 2f, r.top - 2f, r.width() + 4f, r.height() + 4f, 19f, glow);
            U.rr(c, r.left - 2f, r.top - 2f, r.width() + 4f, r.height() + 4f, 19f, U.stroke(0xFFF2FFF8, 3f));
        }
        c.drawText(title, r.left + 20f, r.top + 34f, fp(17f, current ? accentText : COL_TEXT, U.BOLD));
        c.drawText(desc, r.left + 20f, r.top + 58f, fp(12.5f, COL_DIM, U.SANS));
    }

    void drawActionCard(Canvas c) {
        if (actionItem == null) return;
        AppItem a = actionItem;
        int mode = effectiveInputMode(a);
        boolean pinned = isPinned(a);
        c.drawRect(0, 0, W, H, U.fill(0xB8000000));
        float cw = 720f, ch = 404f, left = (W - cw) / 2f, top = 286f;
        rActionCard.set(left, top, left + cw, top + ch);
        U.rr(c, left + 4f, top + 10f, cw, ch, 28f, U.fill(0x66000000));
        U.rr(c, left, top, cw, ch, 28f, U.fill(0xF514211C));
        U.rr(c, left, top, cw, ch, 28f, U.stroke(0x704ADEA8, 1.5f));
        TextPaint tp = fp(22f, COL_TEXT, U.BOLD);
        c.drawText(ellipsize(a.label, tp, cw - 150f), left + 34f, top + 52f, tp);
        String state = mode == AppInputRouter.MODE_POINTER ? "指针模式（已设置）"
                : (mode == AppInputRouter.MODE_TV_NATIVE ? (hasUserMode(a) ? "TV 原生（已设置）" : "TV 原生（自动默认）") : "默认方式");
        String sub = "当前：" + state + " · " + (pinned ? "已钉到首页" : "未钉到首页");
        c.drawText(sub, left + 34f, top + 82f, fp(14f, COL_DIM, U.SANS));
        rActionClose.set(left + cw - 58f, top + 18f, left + cw - 18f, top + 58f);
        Paint xp = U.stroke(0xFFB8CEC3, 2.4f);
        xp.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(rActionClose.left + 10f, rActionClose.top + 13f, rActionClose.right - 10f, rActionClose.bottom - 13f, xp);
        c.drawLine(rActionClose.right - 10f, rActionClose.top + 13f, rActionClose.left + 10f, rActionClose.bottom - 13f, xp);
        c.drawText("操作方式", left + 34f, top + 128f, fp(15f, COL_SOFT, U.MED));
        rActionNative.set(left + 34f, top + 144f, left + 342f, top + 218f);
        rActionPointer.set(left + cw - 342f, top + 144f, left + cw - 34f, top + 218f);
        drawActionModeButton(c, rActionNative, "TV 原生", "方向键原样交给应用", true,
                mode == AppInputRouter.MODE_TV_NATIVE, actionFocus == ACTION_FOCUS_NATIVE);
        drawActionModeButton(c, rActionPointer, "指针模式", "粉红鼠标移动/点击/语音滚动", false,
                mode == AppInputRouter.MODE_POINTER, actionFocus == ACTION_FOCUS_POINTER);
        c.drawText("首页快捷方式", left + 34f, top + 262f, fp(15f, COL_SOFT, U.MED));
        rActionPin.set(left + 34f, top + 276f, left + cw - 34f, top + 338f);
        boolean pinFocus = actionFocus == ACTION_FOCUS_PIN;
        int pinAccent = pinned ? COL_AMBER : COL_JADE_SOFT;
        U.rr(c, rActionPin.left, rActionPin.top, rActionPin.width(), rActionPin.height(), 17f,
                U.fill(pinFocus ? (pinned ? 0x2AF2B866 : 0x244ADEA8) : 0x0DFFFFFF));
        U.rr(c, rActionPin.left, rActionPin.top, rActionPin.width(), rActionPin.height(), 17f,
                U.stroke(pinFocus ? 0x88FFFFFF : 0x24FFFFFF, pinFocus ? 2f : 1f));
        if (pinFocus) U.rr(c, rActionPin.left - 2f, rActionPin.top - 2f, rActionPin.width() + 4f, rActionPin.height() + 4f, 19f, U.stroke(0xFFF2FFF8, 3f));
        U.iconPin(c, rActionPin.left + 32f, rActionPin.top + rActionPin.height() / 2f, 21f, pinAccent);
        c.drawText(pinned ? "从首页移除" : "钉到首页", rActionPin.left + 58f, rActionPin.top + 38f, fp(16f, pinFocus ? COL_TEXT : COL_SOFT, U.BOLD));
        TextPaint hp = fp(12.5f, COL_FAINT, U.SANS);
        hp.setTextAlign(Paint.Align.CENTER);
        c.drawText("↑↓ 选择操作 · ←→ 切换模式 · OK 确认 · Back 关闭", left + cw / 2f, top + 378f, hp);
        hp.setTextAlign(Paint.Align.LEFT);
    }

    void drawLibrary(Canvas c) {
        c.drawText("应用库", 296, 66, fp(35, 0xFFF4F8F5, U.BOLD));
        if (remoteVisible && remoteZone == REMOTE_ZONE_SIDEBAR) {
            String sideHint = remoteSidebar == SIDE_RUN
                    ? "遥控：↑↓ 选择栏目 · 运行中按 OK/→ 进入任务块 · Back 回桌面"
                    : "遥控：↑↓ 切换栏目 · OK 选定并停留 · → 进入右侧应用 · Back 回桌面";
            c.drawText(sideHint, 296, 99, fp(14.5f, COL_JADE_SOFT, U.MED));
        } else if (remoteVisible && loaded) {
            AppItem ra = remoteFocusedDataItem();
            if (ra != null) {
                c.drawText("短按 OK 启动 · 长按 OK 设置操作方式或首页固定", 296, 99, fp(14.5f, COL_JADE_SOFT, U.MED));
            } else {
                c.drawText("按用途归类 · 短按打开 · 长按设置操作方式或首页固定", 296, 99, fp(14, COL_DIM, U.SANS));
            }
        } else {
            c.drawText("按用途归类 · 短按打开 · 长按设置操作方式或首页固定", 296, 99, fp(14, COL_DIM, U.SANS));
        }
        // 已固定概览条
        U.rr(c, 296, 122, 1264, 68, 20, U.fill(0x1A4ADEA8));
        U.rr(c, 296, 122, 1264, 68, 20, U.stroke(0x304ADEA8, 1));
        U.iconPin(c, 321, 156, 18, COL_JADE_SOFT);
        TextPaint titlePin = fp(14, COL_JADE_SOFT, U.MED);
        TextPaint np = fp(12, 0xFF8FAEA1, U.SANS);
        String pinnedTitle = "已固定到首页";
        String pinnedCount = pinnedKeys.size() + " 个";
        float countX = 338 + titlePin.measureText(pinnedTitle) + 9f;
        // 固定不限量：只显示当前数量，不显示上限；图标起始位置仍动态排在计数文字之后，避免遮挡。
        float sx = countX + np.measureText(pinnedCount) + 26f;
        c.drawText(pinnedTitle, 338, 161, titlePin);
        c.drawText(pinnedCount, countX, 160, np);
        for (DeskPins.Item pi : DeskPins.list(getContext())) {
            if (sx > 1180) break;
            String lbl = pi.label == null ? pi.pkg : pi.label;
            TextPaint lp = fp(13, COL_SOFT, U.SANS);
            float w = 7 + 28 + 8 + lp.measureText(lbl) + 12;
            if (sx + w > 1260) break;
            U.rr(c, sx, 136, w, 40, 13, U.fill(0x7A07110D));
            U.rr(c, sx, 136, w, 40, 13, U.stroke(0x12FFFFFF, 1));
            AppItem find = null;
            for (AppItem a : all) if (pi.pkg.equals(a.pkg) && pi.cls.equals(a.cls)) { find = a; break; }
            drawIcon(c, find == null ? null : find.icon, sx + 21, 156, 28, lbl);
            c.drawText(lbl, sx + 42, 161, lp);
            sx += w + 9;
        }
        TextPaint tip = fp(12.5f, 0xFF829A90, U.SANS); tip.setTextAlign(Paint.Align.RIGHT);
        c.drawText("亮起的图钉 = 已固定 · 长按卡片管理操作方式与首页固定", 1540, 160, tip); tip.setTextAlign(Paint.Align.LEFT);

        cardHits.clear();
        if (!loaded) {
            TextPaint p = fp(17, COL_DIM, U.SANS); p.setTextAlign(Paint.Align.CENTER);
            c.drawText("正在加载应用…", 928, 480, p); p.setTextAlign(Paint.Align.LEFT);
            return;
        }
        // 计算内容总高与最大滚动
        float bottom = 210;
        for (int cat = 0; cat < 6; cat++) {
            if (category >= 0 && category != cat) continue;
            int n = countCat(all, cat);
            if (n == 0) continue;
            int rows = (n + 5) / 6;
            bottom += 33 + rows * 128 + (rows - 1) * 16 + 20;
        }
        maxLib = Math.max(0, bottom - 980);
        if (scrollLib > maxLib) scrollLib = maxLib;
        if (scrollLib < 0) scrollLib = 0;
        int save = c.save();
        c.clipRect(296, 210, 1560, 980);
        float y = 210 - scrollLib;
        float cw = (1264 - 5 * 16) / 6f;
        for (int cat = 0; cat < 6; cat++) {
            if (category >= 0 && category != cat) continue;
            List<AppItem> list = new ArrayList<>();
            for (AppItem a : all) if (a.cat == cat) list.add(a);
            if (list.isEmpty()) continue;
            // 分类标题
            U.rr(c, 296, y, 24, 24, 8, U.fill(CAT_GLYPH_BG[cat]));
            TextPaint gp = fp(11.5f, CAT_GLYPH_FG[cat], U.BOLD); gp.setTextAlign(Paint.Align.CENTER);
            c.drawText(CAT_GLYPHS[cat], 308, y + 17, gp); gp.setTextAlign(Paint.Align.LEFT);
            c.drawText(CAT_NAMES[cat], 330, y + 19, fp(17.5f, 0xFFEDF4F0, U.BOLD));
            float tw = fp(17.5f, 0xFFEDF4F0, U.BOLD).measureText(CAT_NAMES[cat]);
            c.drawText(list.size() + " 个应用", 340 + tw, y + 18, fp(12.5f, COL_FAINT, U.SANS));
            int lx = (int) (352 + tw + fp(12.5f, COL_FAINT, U.SANS).measureText(list.size() + " 个应用"));
            Paint line = U.fill(0xFFFFFFFF);
            line.setShader(new LinearGradient(lx, 0, 1560, 0, new int[]{0x13FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.drawRect(lx, y + 11, 1560, y + 12, line);
            float gy = y + 33;
            int groupStart = cardHits.size();
            int groupRows = (list.size() + 5) / 6;
            for (int i = 0; i < list.size(); i++) {
                int row = i / 6, col = i % 6;
                float x = 296 + col * (cw + 16);
                float yy = gy + row * (128 + 16);
                AppItem a = list.get(i);
                boolean pinned = isPinned(a);
                if (pinned) {
                    U.rr(c, x, yy, cw, 128, 21, U.fill(0x224ADEA8));
                    U.rr(c, x, yy, cw, 128, 21, U.stroke(0x5C4ADEA8, 1));
                } else {
                    U.rr(c, x, yy, cw, 128, 21, U.fill(0x0DFFFFFF));
                    U.rr(c, x, yy, cw, 128, 21, U.stroke(0x13FFFFFF, 1));
                }
                drawIcon(c, a.icon, x + cw / 2, yy + 44, 52, a.label);
                TextPaint lp = fp(15, pinned ? 0xFFF3F8F5 : 0xFFE6EFEA, U.SANS); lp.setTextAlign(Paint.Align.CENTER);
                String lbl = ellipsize(a.label, lp, cw - 24);
                c.drawText(lbl, x + cw / 2, yy + 94, lp); lp.setTextAlign(Paint.Align.LEFT);
                drawModeBadge(c, x + cw / 2, yy + 112, effectiveInputMode(a));
                // 可见图钉：只显示固定状态，点击也进入小卡片修改而不直接切换
                float px = x + cw - 42, py = yy + 10;
                if (pinned) {
                    U.rr(c, px, py, 32, 32, 11, U.fill(0xFF42D8A1));
                    U.iconPin(c, px + 16, py + 16, 17, COL_INK);
                } else {
                    U.rr(c, px, py, 32, 32, 11, U.fill(0x0FFFFFFF));
                    U.rr(c, px, py, 32, 32, 11, U.stroke(0x16FFFFFF, 1));
                    U.iconPin(c, px + 16, py + 16, 17, 0xFF8EA39A);
                }
                CardHit hit = new CardHit(); hit.item = a;
                hit.card.set(x, yy, x + cw, yy + 128);
                hit.pin.set(px, py, px + 32, py + 32);
                hit.group = cat; hit.row = row; hit.col = col; hit.rows = groupRows;
                hit.groupStart = groupStart; hit.groupSize = list.size();
                cardHits.add(hit);
            }
            int rows = (list.size() + 5) / 6;
            y = gy + rows * 128 + (rows - 1) * 16 + 20;
        }
        c.restoreToCount(save);
        if (maxLib > 1) {
            float trackX = 1571, top = 216, trackH = 752;
            U.rr(c, trackX, top, 4, trackH, 2, U.fill(0x12FFFFFF));
            float kh = Math.max(40, trackH * 752 / (752 + maxLib));
            float ky = top + (trackH - kh) * (scrollLib / maxLib);
            U.rr(c, trackX - 1, ky, 6, kh, 3, U.fill(0x884ADEA8));
        }
    }

    String ellipsize(String s, TextPaint p, float max) {
        if (p.measureText(s) <= max) return s;
        String t = s;
        while (t.length() > 1 && p.measureText(t + "…") > max) t = t.substring(0, t.length() - 1);
        return t + "…";
    }

    void drawIcon(Canvas c, Drawable d, float cx, float cy, float size, String label) {
        if (d != null) {
            try {
                d.setBounds((int) (cx - size / 2), (int) (cy - size / 2), (int) (cx + size / 2), (int) (cy + size / 2));
                d.draw(c);
                return;
            } catch (Throwable ignored) {
            }
        }
        U.rr(c, cx - size / 2, cy - size / 2, size, size, size * 0.26f, U.fill(0xFF1A2622));
        TextPaint p = fp(size * 0.38f, COL_JADE_SOFT, U.BOLD); p.setTextAlign(Paint.Align.CENTER);
        String ch = (label == null || label.isEmpty()) ? "?" : label.substring(0, 1);
        c.drawText(ch, cx, cy + size * 0.14f, p); p.setTextAlign(Paint.Align.LEFT);
    }

    // ---------------- 运行中 ----------------
    void drawTasks(Canvas c) {
        c.drawText("运行中", 296, 66, fp(35, 0xFFF4F8F5, U.BOLD));
        float tw = fp(35, 0xFFF4F8F5, U.BOLD).measureText("运行中");
        int n = tasksValid ? tasks.size() : 0;
        String cnt = n + " 个任务";
        float pw = fp(13, COL_JADE_SOFT, U.MED).measureText(cnt) + 38;
        U.rr(c, 296 + tw + 14, 44, pw, 30, 11, U.fill(0x1F4ADEA8));
        U.rr(c, 296 + tw + 14, 44, pw, 30, 11, U.stroke(0x3B4ADEA8, 1));
        c.drawCircle(296 + tw + 30, 59, 3, U.fill(COL_JADE));
        c.drawText(cnt, 296 + tw + 40, 64, fp(13, COL_JADE_SOFT, U.MED));
        String taskHint;
        int hintColor = COL_DIM;
        if (remoteVisible && remoteZone == REMOTE_ZONE_SIDEBAR) {
            taskHint = "遥控：↑↓ 选择左侧栏目 · 运行中按 OK/→ 进入任务 · Back 回桌面";
            hintColor = COL_JADE_SOFT;
        } else if (remoteVisible && remoteZone == REMOTE_ZONE_TASK) {
            taskHint = "遥控：OK 切回前台 · 长按 OK 强制停止（二次确认） · ↑到顶到全部关闭 · Back 回运行中";
            hintColor = COL_JADE_SOFT;
        } else if (remoteVisible && remoteZone == REMOTE_ZONE_ALLCLOSE) {
            taskHint = "遥控：OK 全部关闭（二次确认） · ↓ 回到任务块 · Back 回运行中";
            hintColor = COL_CORAL_TEXT;
        } else {
            taskHint = "这些应用正在扩展虚拟屏里运行，平板的系统最近任务看不到它们，请在这里查看和关闭。";
        }
        c.drawText(taskHint, 296, 99, fp(hintColor == COL_DIM ? 14 : 14.5f, hintColor, hintColor == COL_DIM ? U.SANS : U.MED));
        // 全部关闭
        boolean has = tasksValid && !tasks.isEmpty();
        U.rr(c, rAllClose.left, rAllClose.top, rAllClose.width(), rAllClose.height(), 15, U.fill(has ? 0x1AFF7A76 : 0x0AFFFFFF));
        U.rr(c, rAllClose.left, rAllClose.top, rAllClose.width(), rAllClose.height(), 15, U.stroke(has ? 0x45FF7A76 : 0x12FFFFFF, 1));
        U.iconClose(c, rAllClose.left + 24, rAllClose.centerY(), 17, has ? COL_CORAL_TEXT : 0x6673827A);
        c.drawText("全部关闭", rAllClose.left + 42, rAllClose.centerY() + 5, fp(14, has ? COL_CORAL_TEXT : 0x6673827A, U.MED));

        taskHits.clear();
        if (!tasksValid) {
            TextPaint p = fp(18, COL_DIM, U.SANS); p.setTextAlign(Paint.Align.CENTER);
            c.drawText("正在读取虚拟屏任务…", 928, 320, p); p.setTextAlign(Paint.Align.LEFT);
        } else if (tasks.isEmpty()) {
            U.rr(c, 760, 196, 336, 64, 22, U.fill(0x0FFFFFFF));
            U.rr(c, 760, 196, 336, 64, 22, U.stroke(0x14FFFFFF, 1));
            TextPaint p = fp(18, 0xFFAFC2B8, U.MED); p.setTextAlign(Paint.Align.CENTER);
            c.drawText("虚拟屏里没有正在运行的任务", 928, 235, p); p.setTextAlign(Paint.Align.LEFT);
            TextPaint p2 = fp(13.5f, COL_DIM, U.SANS); p2.setTextAlign(Paint.Align.CENTER);
            c.drawText("从左侧「应用库」点按应用即可打开", 928, 300, p2); p2.setTextAlign(Paint.Align.LEFT);
        } else {
            int rows = (tasks.size() + 1) / 2;
            float contentH = rows * 214 + (rows - 1) * 18;
            maxTasks = Math.max(0, contentH - 640);
            if (scrollTasks > maxTasks) scrollTasks = maxTasks;
            if (scrollTasks < 0) scrollTasks = 0;
            int save = c.save();
            c.clipRect(296, 122, 1560, 800);
            for (int i = 0; i < tasks.size(); i++) {
                TaskGroup g = tasks.get(i);
                int row = i / 2, col = i % 2;
                float x = 296 + col * (623 + 18);
                float y = 126 - scrollTasks + row * (214 + 18);
                U.rr(c, x, y, 623, 214, 25, U.fill(0x10FFFFFF));
                U.rr(c, x, y, 623, 214, 25, U.stroke(0x17FFFFFF, 1));
                // 左侧淡色点缀条
                U.rr(c, x, y + 28, 3, 158, 2, U.fill(0x884ADEA8));
                drawIcon(c, g.icon, x + 24 + 32, y + 23 + 32, 64, g.label);
                TextPaint np = fp(20, 0xFFF3F8F5, U.BOLD);
                c.drawText(ellipsize(g.label, np, 360), x + 104, y + 52, np);
                float nameW = Math.min(360, np.measureText(g.label));
                // 运行状态胶囊
                float stX = x + 104 + nameW + 11;
                float stW = 127;
                if (stX + stW > x + 598) stX = x + 104;
                U.rr(c, stX, y + 33, stW, 25, 8, U.fill(0x1F4ADEA8));
                U.rr(c, stX, y + 33, stW, 25, 8, U.stroke(0x3B4ADEA8, 1));
                c.drawCircle(stX + 15, y + 45.5f, 3, U.fill(COL_JADE));
                c.drawText("虚拟屏运行中", stX + 24, y + 50, fp(11.5f, COL_JADE_SOFT, U.MED));
                c.drawText("虚拟屏真实任务 · " + g.count + " 个窗口", x + 104, y + 81, fp(12.5f, COL_DIM, U.SANS));
                // 底部标签
                boolean pin = isTaskPinned(g);
                float tx = x + 24;
                if (pin) {
                    float tagW = 140;
                    U.rr(c, tx, y + 150, tagW, 29, 10, U.fill(0x1A4ADEA8));
                    U.rr(c, tx, y + 150, tagW, 29, 10, U.stroke(0x314ADEA8, 1));
                    U.iconPin(c, tx + 16, y + 164.5f, 14, 0xFFA9F2D7);
                    c.drawText("已固定到首页", tx + 27, y + 169.5f, fp(12, 0xFFA9F2D7, U.SANS));
                    tx += tagW + 8;
                } else {
                    float tagW = 102;
                    U.rr(c, tx, y + 150, tagW, 29, 10, U.fill(0x0BFFFFFF));
                    U.rr(c, tx, y + 150, tagW, 29, 10, U.stroke(0x11FFFFFF, 1));
                    c.drawText("未固定首页", tx + 12, y + 169.5f, fp(12, 0xFF9FB5AB, U.SANS));
                    tx += tagW + 8;
                }
                U.rr(c, tx, y + 150, 134, 29, 10, U.fill(0x0BFFFFFF));
                U.rr(c, tx, y + 150, 134, 29, 10, U.stroke(0x11FFFFFF, 1));
                c.drawText("任务 " + g.count + " 个", tx + 10, y + 169.5f, fp(12, 0xFF9FB5AB, U.SANS));
                // 右侧动作
                float stopW = 90, openW = 118;
                float stopR = x + 623 - 24, stopL = stopR - stopW;
                float openR = stopL - 9, openL = openR - openW;
                float by = y + 143;
                U.rr(c, openL, by, openW, 43, 14, U.fill(0x0FFFFFFF));
                U.rr(c, openL, by, openW, 43, 14, U.stroke(0x17FFFFFF, 1));
                U.iconArrowUpRight(c, openL + 25, by + 21.5f, 17, COL_SOFT);
                c.drawText("切回前台", openL + 38, by + 27, fp(13.5f, COL_SOFT, U.MED));
                U.rr(c, stopL, by, stopW, 43, 14, U.fill(0x1DFF7A76));
                U.rr(c, stopL, by, stopW, 43, 14, U.stroke(0x4CFF7A76, 1));
                U.iconPower(c, stopL + 27, by + 21.5f, 17, 0xFFFFB0AA);
                c.drawText("关闭", stopL + 43, by + 27, fp(13.5f, 0xFFFFB0AA, U.MED));
                TaskHit hit = new TaskHit(); hit.group = g;
                hit.card.set(x, y, x + 623, y + 214);
                hit.open.set(openL, by, openL + openW, by + 43);
                hit.stop.set(stopL, by, stopL + stopW, by + 43);
                taskHits.add(hit);
            }
            c.restoreToCount(save);
            if (maxTasks > 1) {
                float trackX = 1571, top = 130, trackH = 660;
                U.rr(c, trackX, top, 4, trackH, 2, U.fill(0x12FFFFFF));
                float kh = Math.max(40, trackH * 660 / (660 + maxTasks));
                float ky = top + (trackH - kh) * (scrollTasks / maxTasks);
                U.rr(c, trackX - 1, ky, 6, kh, 3, U.fill(0x884ADEA8));
            }
        }
        // 底部说明卡（固定，不随任务滚动）
        U.rr(c, 296, 830, 1264, 118, 23, U.fill(0x1480B8E8));
        U.rr(c, 296, 830, 1264, 118, 23, U.stroke(0x2B7DB7E8, 1));
        U.rr(c, 320, 860, 48, 48, 16, U.fill(0x217DB7E8));
        U.iconInfo(c, 344, 884, 24, 0xFFA6D5F7);
        c.drawText("这里的「关闭」只结束虚拟屏内的这一个应用任务", 386, 871, fp(16, 0xFFEAF3F8, U.BOLD));
        c.drawText("等同从最近任务划走它：不会卸载应用、不会强制停止平板上的同一应用，也不会移除首页快捷方式。", 386, 899, fp(13.5f, 0xFF90A9B5, U.SANS));
        c.drawText("只有应用卡死时，才需要长按任务卡片选择「强制停止」。", 386, 923, fp(13.5f, 0xFF90A9B5, U.SANS));
        TextPaint foot = fp(12.5f, 0xFF667D73, U.SANS); foot.setTextAlign(Paint.Align.CENTER);
        c.drawText("虚拟屏真实任务 · 按最近使用排序 · 关闭后仍可从应用库重新打开", 928, 978, foot); foot.setTextAlign(Paint.Align.LEFT);
    }

    // ---------------- 撤销条 / 确认弹层 ----------------
    void showSnack(String msg, String action, AppItem item, boolean nowPinned) {
        snackMsg = msg; snackAction = action == null ? "" : action; snackItem = item; snackUndoPinned = nowPinned;
        snackUntil = SystemClock.uptimeMillis() + (snackAction.isEmpty() ? 3800 : 6500);
        h.postDelayed(invalidateTask, 4200);
        invalidate();
    }

    final Runnable invalidateTask = new Runnable() { @Override public void run() { invalidate(); } };

    void drawSnack(Canvas c) {
        if (SystemClock.uptimeMillis() >= snackUntil || snackMsg == null || snackMsg.isEmpty()) return;
        TextPaint mp = fp(14.5f, 0xFFEDF5F0, U.MED);
        TextPaint ap = fp(14.5f, COL_JADE_SOFT, U.BOLD);
        float mw = mp.measureText(snackMsg);
        float aw = snackAction.isEmpty() ? 0 : ap.measureText(snackAction);
        snackW = 30 + mw + (snackAction.isEmpty() ? 0 : 26 + aw + 18);
        float x = (W - snackW) / 2f, y = 920;
        U.rr(c, x, y, snackW, 52, 18, U.fill(0xF2101B17));
        U.rr(c, x, y, snackW, 52, 18, U.stroke(0x2E4ADEA8, 1));
        c.drawText(snackMsg, x + 24, y + 33, mp);
        rSnackAction.set(0, 0, 0, 0);
        if (!snackAction.isEmpty()) {
            float ax = x + 24 + mw + 26;
            U.rr(c, ax - 12, y + 9, aw + 24, 34, 11, U.fill(0x244ADEA8));
            c.drawText(snackAction, ax, y + 33, ap);
            rSnackAction.set(x + 24 + mw + 10, y, x + snackW, y + 52);
        }
    }

    void drawDialog(Canvas c) {
        c.drawRect(0, 0, W, H, U.fill(0xBD020706));
        String kicker, title, body, note, cancel, confirm;
        boolean coral = true;
        TaskGroup g = dialogGroup;
        if (dialogType == 1) {
            kicker = "关闭虚拟屏任务"; title = "关闭「" + (g == null ? "" : g.label) + "」？";
            body = "将结束它在扩展虚拟屏中的任务，未保存的播放或编辑进度可能丢失。";
            note = "首页快捷方式会保留。不会卸载应用，也不会强制停止平板上的同一应用。";
            cancel = "取消"; confirm = "关闭任务";
        } else if (dialogType == 2) {
            kicker = "高级操作 · 强制停止"; title = "强制停止「" + (g == null ? "" : g.label) + "」？";
            body = "会停止整个应用，包括后台服务和闹钟，而不只是虚拟屏里的这个任务。";
            note = "平板上的同一应用也会被停止，未保存的数据可能丢失。仅在应用无响应时使用。";
            cancel = "取消"; confirm = "强制停止";
        } else {
            kicker = "关闭虚拟屏任务"; title = "关闭全部 " + (tasksValid ? tasks.size() : 0) + " 个任务？";
            body = "将结束虚拟扩展屏上所有正在运行的应用任务，未保存的进度可能丢失。";
            note = "首页快捷方式和应用库都会保留；不会卸载应用，也不会影响平板上的同一应用。";
            cancel = "取消"; confirm = "全部关闭";
        }
        float dw = 584, dx = (W - dw) / 2f;
        TextPaint bp = fp(14.5f, 0xFF9EB3A9, U.SANS);
        float noteW = 506;
        // 手动折行计算高度
        List<String> bodyLines = wrap(body, bp, 470), noteLines = wrap(note, fp(13, 0xFFA8D7C6, U.SANS), noteW - 62);
        float noteH = 24 + noteLines.size() * 21;
        float dh = 34 + 78 + 19 + 16 + 8 + 34 + 12 + bodyLines.size() * 25 + 19 + noteH + 25 + 54 + 32;
        float top = (H - dh) / 2f, x = dx;
        dialogTop = top; dialogH = dh;
        Paint bg = U.fill(0xFFFFFFFF);
        bg.setShader(new LinearGradient(x, top, x + dw, top + dh, new int[]{0xFF172520, 0xFF101A16, 0xFF0C1411}, null, Shader.TileMode.CLAMP));
        U.rr(c, x, top, dw, dh, 31, bg);
        U.rr(c, x, top, dw, dh, 31, U.stroke(0x1DFFFFFF, 1));
        float cy = top + 34 + 39;
        // 图标底座
        Drawable ic = g == null ? null : g.icon;
        U.rr(c, x + dw / 2 - 39, cy - 39, 78, 78, 24, U.fill(0xFF20352D));
        if (dialogType == 3) U.iconLayers(c, x + dw / 2, cy, 38, COL_JADE_SOFT);
        else drawIcon(c, ic, x + dw / 2, cy, 58, g == null ? "应" : g.label);
        // 右下角徽标
        float bx = x + dw / 2 + 39 - 7, by = cy + 39 - 7;
        c.drawCircle(bx, by, 15.5f, U.fill(0xFF111B17));
        c.drawCircle(bx, by, 13.5f, U.fill(coral ? 0xFF3B1C19 : 0xFF3B2B17));
        if (dialogType == 2) U.iconPower(c, bx, by, 15, 0xFFFFB0AA); else U.iconPin(c, bx, by, 15, coral ? 0xFFFFB0AA : 0xFFFFD08C);
        float ty = cy + 39 + 19 + 16;
        TextPaint kp = fp(11.5f, dialogType == 2 ? 0xFFE0A982 : 0xFF7F9B90, U.BOLD); kp.setTextAlign(Paint.Align.CENTER);
        c.drawText(kicker, x + dw / 2, ty + 12, kp);
        ty += 16 + 8 + 26;
        TextPaint tp = fp(24, 0xFFF4F8F5, U.BOLD); tp.setTextAlign(Paint.Align.CENTER);
        c.drawText(title, x + dw / 2, ty, tp);
        ty += 12;
        TextPaint bd = fp(14.5f, 0xFF9EB3A9, U.SANS); bd.setTextAlign(Paint.Align.CENTER);
        for (String ln : bodyLines) { ty += 25; c.drawText(ln, x + dw / 2, ty, bd); }
        bd.setTextAlign(Paint.Align.LEFT);
        ty += 19;
        // 说明框
        int noteBg = dialogType == 2 ? 0x1AFF7A76 : 0x134ADEA8;
        int noteBorder = dialogType == 2 ? 0x33FF7A76 : 0x294ADEA8;
        int noteFg = dialogType == 2 ? 0xFFFFB8B2 : 0xFFA8D7C6;
        U.rr(c, x + 39, ty, noteW, noteH, 15, U.fill(noteBg));
        U.rr(c, x + 39, ty, noteW, noteH, 15, U.stroke(noteBorder, 1));
        if (dialogType == 2) U.iconInfo(c, x + 39 + 26, ty + 23, 17, dialogType == 2 ? 0xFFFFB0AA : COL_JADE);
        else U.iconPin(c, x + 39 + 26, ty + 23, 17, COL_JADE);
        TextPaint npn = fp(13, noteFg, U.SANS);
        float ny = ty + 12;
        for (String ln : noteLines) { ny += 21; c.drawText(ln, x + 39 + 46, ny - 5, npn); }
        ty += noteH + 25;
        // 按钮
        float totalW = 506, gapB = 12, cancelW = 220, confirmW = totalW - gapB - cancelW;
        rDialogCancel.set(x + 39, ty, x + 39 + cancelW, ty + 54);
        rDialogConfirm.set(rDialogCancel.right + gapB, ty, rDialogCancel.right + gapB + confirmW, ty + 54);
        U.rr(c, rDialogCancel.left, rDialogCancel.top, rDialogCancel.width(), rDialogCancel.height(), 17, U.fill(0x11FFFFFF));
        U.rr(c, rDialogCancel.left, rDialogCancel.top, rDialogCancel.width(), rDialogCancel.height(), 17, U.stroke(0x1DFFFFFF, 1));
        TextPaint cbp = fp(15.5f, 0xFFE1ECE6, U.MED); cbp.setTextAlign(Paint.Align.CENTER);
        c.drawText(cancel, rDialogCancel.centerX(), rDialogCancel.centerY() + 5.5f, cbp);
        Paint danger = U.fill(0xFFFFFFFF);
        if (dialogType == 2) danger.setShader(new LinearGradient(0, rDialogConfirm.top, 0, rDialogConfirm.bottom, new int[]{0xFFFFD38B, 0xFFF5B45C, 0xFFE99D42}, null, Shader.TileMode.CLAMP));
        else danger.setShader(new LinearGradient(0, rDialogConfirm.top, 0, rDialogConfirm.bottom, new int[]{0xFFFF9A94, 0xFFFF7A76, 0xFFF2615D}, null, Shader.TileMode.CLAMP));
        U.rr(c, rDialogConfirm.left, rDialogConfirm.top, rDialogConfirm.width(), rDialogConfirm.height(), 17, danger);
        TextPaint cfp = fp(15.5f, dialogType == 2 ? 0xFF2E1B04 : 0xFF300B09, U.BOLD); cfp.setTextAlign(Paint.Align.CENTER);
        float ctw = cfp.measureText(confirm);
        float iconW = 19 + 7;
        c.drawText(confirm, rDialogConfirm.centerX() + iconW / 2 - 1, rDialogConfirm.centerY() + 5.5f, cfp);
        float ix = rDialogConfirm.centerX() - (ctw + iconW) / 2 + 9;
        if (dialogType == 2) U.iconPower(c, ix, rDialogConfirm.centerY(), 18, 0xFF2E1B04); else U.iconClose(c, ix, rDialogConfirm.centerY(), 18, 0xFF300B09);
        cbp.setTextAlign(Paint.Align.LEFT);
        if (remoteDialogVisible) {
            boolean confirmFocus = remoteDialogFocus == 2;
            RectF r = confirmFocus ? rDialogConfirm : rDialogCancel;
            int accent = confirmFocus ? (dialogType == 2 ? 0xFFF2B866 : 0xFFFF7A76) : 0xFF4ADEA8;
            float e = remoteDialogPressed ? 3f : 5f;
            Paint glow = U.stroke((remoteDialogPressed ? 0x99 : 0x55) << 24 | (accent & 0x00FFFFFF), remoteDialogPressed ? 10f : 8f);
            U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 17f + e, glow);
            if (remoteDialogPressed) U.rr(c, r.left, r.top, r.width(), r.height(), 17f, U.fill(confirmFocus ? 0x33FFFFFF : 0x40FFFFFF));
            Paint ring = U.stroke(remoteDialogPressed ? 0xFFFFFFFF : 0xFFEAFFF6, remoteDialogPressed ? 3.5f : 3f);
            U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 17f + e, ring);
        }
    }

    List<String> wrap(String text, TextPaint p, float maxW) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (p.measureText(line.toString() + ch) > maxW && line.length() > 0) { out.add(line.toString()); line.setLength(0); }
            line.append(ch);
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    // ---------------- 触摸与动作 ----------------
    int hitTest(float x, float y) {
        downIdx = -1;
        if (rClose.contains(x, y)) return HIT_CLOSE;
        if (rNavLib.contains(x, y)) return HIT_NAV_LIB;
        if (rNavRun.contains(x, y)) return HIT_NAV_RUN;
        // 「全部」单独占第一行 y=281..325，对应 category=-1；六个具体分类 rCats[i] 直接对应 category=i
        if (x >= 22 && x <= 234 && y >= 281 && y <= 325) { downIdx = -1; return HIT_CAT; }
        for (int i = 0; i < rCats.length; i++) if (rCats[i].contains(x, y)) { downIdx = i; return HIT_CAT; }
        if (tab == 0) {
            for (int i = 0; i < cardHits.size(); i++) {
                CardHit ch = cardHits.get(i);
                if (ch.pin.contains(x, y)) { downIdx = i; return HIT_PIN; }
                if (ch.card.contains(x, y)) { downIdx = i; return HIT_APP; }
            }
        } else {
            if (rAllClose.contains(x, y)) return HIT_ALLCLOSE;
            for (int i = 0; i < taskHits.size(); i++) {
                TaskHit th = taskHits.get(i);
                if (th.stop.contains(x, y)) { downIdx = i; return HIT_TASK_STOP; }
                if (th.open.contains(x, y)) { downIdx = i; return HIT_TASK_OPEN; }
                if (th.card.contains(x, y)) { downIdx = i; return HIT_TASK_CARD; }
            }
        }
        return HIT_NONE;
    }

    // ---------------- 应用抽屉遥控：右侧 App 网格 ↔ 左侧栏目 ----------------
    AppItem remoteFocusedDataItem() {
        if (remoteAppKey != null) {
            for (AppItem a : all) if (remoteAppKey.equals(a.key())) return a;
        }
        for (AppItem a : all) if (category < 0 || a.cat == category) return a;
        return null;
    }

    int remoteFocusIndex() {
        if (tab != 0 || cardHits.isEmpty()) return -1;
        if (remoteAppKey != null) {
            for (int i = 0; i < cardHits.size(); i++) if (remoteAppKey.equals(cardHits.get(i).item.key())) return i;
        }
        AppItem first = remoteFocusedDataItem();
        if (first != null) {
            for (int i = 0; i < cardHits.size(); i++) if (first.key().equals(cardHits.get(i).item.key())) return i;
        }
        return -1;
    }

    String firstKeyInCategory(int cat) {
        for (AppItem a : all) if (cat < 0 || a.cat == cat) return a.key();
        return null;
    }

    void remoteEnsureAppVisible(int idx) {
        if (idx < 0 || idx >= cardHits.size()) return;
        RectF r = cardHits.get(idx).card;
        float old = scrollLib;
        if (r.top < 222f) scrollLib += r.top - 222f;
        else if (r.bottom > 900f) scrollLib += r.bottom - 900f;
        scrollLib = Math.max(0f, Math.min(maxLib, scrollLib));
        if (scrollLib != old) invalidate();
    }

    void remoteMoveApp(int dir) {
        int idx = remoteFocusIndex();
        if (idx < 0) return;
        CardHit cur = cardHits.get(idx);
        int end = cur.groupStart + cur.groupSize;
        int target = idx;
        if (dir == HomeView.DIR_LEFT) {
            // 全部视图里分类是连续排列的：左右按显示顺序逐张移动，行末/分类末自然接下一项，避免只有1项的影音行右键“卡死”。
            if (idx > 0) target = idx - 1;
        } else if (dir == HomeView.DIR_RIGHT) {
            if (idx + 1 < cardHits.size()) target = idx + 1;
        } else if (dir == HomeView.DIR_UP) {
            if (cur.row > 0) {
                target = idx - 6;
            } else if (cur.groupStart > 0) {
                CardHit prevLast = cardHits.get(cur.groupStart - 1);
                int t = prevLast.groupStart + (prevLast.rows - 1) * 6 + cur.col;
                int prevEnd = prevLast.groupStart + prevLast.groupSize;
                if (t >= prevEnd) t = prevEnd - 1;
                target = t;
            }
        } else if (dir == HomeView.DIR_DOWN) {
            if (cur.row + 1 < cur.rows && idx + 6 < end) {
                target = idx + 6;
            } else if (cur.row + 1 >= cur.rows) {
                int nextStart = end;
                if (nextStart < cardHits.size()) {
                    CardHit nextFirst = cardHits.get(nextStart);
                    int t = nextStart + cur.col;
                    int nextEnd = nextStart + nextFirst.groupSize;
                    if (t >= nextEnd) t = nextEnd - 1;
                    target = t;
                }
            }
        }
        if (target >= 0 && target < cardHits.size()) {
            remoteAppKey = cardHits.get(target).item.key();
            remoteEnsureAppVisible(target);
        }
        invalidate();
        AppItem now = remoteFocusedDataItem();
        Log.i("Y700Panel", "remote app move dir=" + dir + " index=" + target + "/" + cardHits.size()
                + " app=" + (now == null ? "?" : now.label) + " scroll=" + scrollLib);
    }

    String sidebarName(int pos) {
        if (pos == SIDE_LIB) return "应用库";
        if (pos == SIDE_RUN) return "运行中";
        if (pos == SIDE_ALL) return "全部";
        int c = pos - SIDE_CAT_BASE;
        return c >= 0 && c < CAT_NAMES.length ? CAT_NAMES[c] : "?";
    }

    RectF sidebarRect(int pos) {
        if (pos == SIDE_LIB) return rNavLib;
        if (pos == SIDE_RUN) return rNavRun;
        if (pos == SIDE_ALL) return new RectF(22, 281, 234, 325);
        int c = Math.max(0, Math.min(CAT_NAMES.length - 1, pos - SIDE_CAT_BASE));
        return rCats[c];
    }

    int sidebarOrdForCategory(int cat) {
        return cat < 0 ? SIDE_ALL : SIDE_CAT_BASE + Math.max(0, Math.min(CAT_NAMES.length - 1, cat));
    }

    int categoryForSidebar(int pos) {
        if (pos == SIDE_ALL || pos == SIDE_LIB) return -1;
        return Math.max(0, Math.min(CAT_NAMES.length - 1, pos - SIDE_CAT_BASE));
    }

    void remoteMoveSidebar(int delta) {
        int next = Math.max(0, Math.min(SIDE_COUNT - 1, remoteSidebar + delta));
        if (next != remoteSidebar) {
            remoteSidebar = next;
            invalidate();
            Log.i("Y700Panel", "remote sidebar focus=" + sidebarName(remoteSidebar));
        }
    }

    void remoteEnterTasks(String how) {
        tab = 1;
        h.removeCallbacks(remoteLongPressTask);
        remoteOkHeld = false; remoteLongFired = false;
        tasksValid = false;
        requestTasks();
        h.removeCallbacks(taskPoll);
        h.postDelayed(taskPoll, 200);
        remoteSidebar = SIDE_RUN;
        remoteZone = REMOTE_ZONE_TASK;
        remoteTaskPkg = null;
        remoteTaskReturnPkg = null;
        remoteVisible = true;
        invalidate();
        Log.i("Y700Panel", "remote sidebar " + how + " enter 运行中 -> zone=task default=first_task");
    }

    /** 左栏 OK：应用库/分类只选定并停留左栏；运行中例外，点击直接进入右侧任务块。 */
    void remoteActivateSidebar() {
        int pos = remoteSidebar;
        if (pos == SIDE_RUN) {
            remoteEnterTasks("OK");
            return;
        }
        int cat = pos == SIDE_LIB ? -1 : categoryForSidebar(pos);
        String first = firstKeyInCategory(cat);
        if (first == null) {
            showSnack("该栏目暂无应用", "", null, false);
            Log.i("Y700Panel", "remote sidebar OK empty cat=" + sidebarName(pos) + " stay=sidebar");
            return;
        }
        if (tab != 0) {
            tab = 0;
            h.removeCallbacks(taskPoll);
        }
        if (pos == SIDE_LIB) {
            category = -1;
            scrollLib = 0f;
        } else {
            category = cat;
            scrollLib = 0f;
        }
        remoteAppKey = first;
        remoteZone = REMOTE_ZONE_SIDEBAR;
        remoteVisible = true;
        invalidate();
        AppItem a = remoteFocusedDataItem();
        Log.i("Y700Panel", "remote sidebar OK select=" + sidebarName(pos)
                + " stay=sidebar rightFirst=" + (a == null ? "?" : a.label));
    }

    /** 左栏 →：运行中进入任务块，其余栏目进入右侧第一张 App。 */
    void remoteEnterSidebarApps() {
        int pos = remoteSidebar;
        if (pos == SIDE_RUN) {
            remoteEnterTasks("RIGHT");
            return;
        }
        int cat = pos == SIDE_LIB ? -1 : categoryForSidebar(pos);
        String first = firstKeyInCategory(cat);
        if (first == null) {
            showSnack("该栏目暂无应用", "", null, false);
            Log.i("Y700Panel", "remote sidebar RIGHT empty cat=" + sidebarName(pos) + " stay=sidebar");
            return;
        }
        if (tab != 0) {
            tab = 0;
            h.removeCallbacks(taskPoll);
        }
        category = cat;
        scrollLib = 0f;
        remoteAppKey = first;
        remoteZone = REMOTE_ZONE_APP;
        remoteVisible = true;
        invalidate();
        AppItem a = remoteFocusedDataItem();
        Log.i("Y700Panel", "remote sidebar RIGHT enter cat=" + sidebarName(pos)
                + " -> first app=" + (a == null ? "?" : a.label));
    }

    int remoteTaskIndex() {
        if (tab != 1 || !tasksValid || tasks.isEmpty()) return -1;
        if (remoteTaskPkg != null) {
            for (int i = 0; i < tasks.size(); i++) if (remoteTaskPkg.equals(tasks.get(i).pkg)) return i;
        }
        return 0;
    }

    void remoteEnsureTaskVisible(int idx) {
        if (idx < 0 || idx >= taskHits.size()) return;
        RectF r = taskHits.get(idx).card;
        float old = scrollTasks;
        if (r.top < 126f) scrollTasks += r.top - 126f;
        else if (r.bottom > 790f) scrollTasks += r.bottom - 790f;
        scrollTasks = Math.max(0f, Math.min(maxTasks, scrollTasks));
        if (scrollTasks != old) invalidate();
    }

    void remoteMoveTask(int dir) {
        int idx = remoteTaskIndex();
        if (idx < 0) return;
        int n = tasks.size();
        int row = idx / 2, col = idx % 2;
        int target = idx;
        if (dir == HomeView.DIR_LEFT) {
            if (col == 1) target = idx - 1;
        } else if (dir == HomeView.DIR_RIGHT) {
            if (col == 0 && idx + 1 < n) target = idx + 1;
        } else if (dir == HomeView.DIR_UP) {
            if (row > 0) target = idx - 2;
            else {
                // 任务块第一行再向上：焦点到右上角“全部关闭”。
                remoteTaskReturnPkg = tasks.get(idx).pkg;
                remoteZone = REMOTE_ZONE_ALLCLOSE;
                invalidate();
                Log.i("Y700Panel", "remote task UP at top -> focus 全部关闭");
                return;
            }
        } else if (dir == HomeView.DIR_DOWN) {
            if (idx + 2 < n) target = idx + 2;
            else if (col == 1 && idx + 1 < n) target = idx + 1;
        }
        if (target >= 0 && target < n) {
            remoteTaskPkg = tasks.get(target).pkg;
            remoteEnsureTaskVisible(target);
        }
        invalidate();
        TaskGroup g = tasks.get(Math.max(0, Math.min(n - 1, target)));
        Log.i("Y700Panel", "remote task move dir=" + dir + " index=" + target + "/" + n + " task=" + g.label + " scroll=" + scrollTasks);
    }

    void remoteActivateTask() {
        int idx = remoteTaskIndex();
        if (idx < 0 || idx >= taskHits.size()) return;
        TaskGroup g = taskHits.get(idx).group;
        Log.i("Y700Panel", "remote task OK switch foreground=" + g.label + " " + g.pkg);
        h.removeCallbacks(taskPoll);
        perform(HIT_TASK_OPEN, idx);
    }

    void remoteActivateAllClose() {
        if (!tasksValid || tasks.isEmpty()) return;
        dialogGroup = null;
        dialogType = 3;
        snackUntil = 0;
        remoteDialogFocus = 1;
        remoteDialogVisible = true;
        remoteDialogPressed = false;
        remoteOkHeld = false;
        invalidate();
        Log.i("Y700Panel", "remote 全部关闭 OPEN default=cancel tasks=" + tasks.size());
    }

    void remoteActivateApp() {
        int idx = remoteFocusIndex();
        if (idx < 0 || idx >= cardHits.size()) return;
        AppItem a = cardHits.get(idx).item;
        Log.i("Y700Panel", "remote app OK launch=" + a.label + " " + a.pkg);
        h.removeCallbacks(taskPoll);
        perform(HIT_APP, idx);
    }

    void togglePinItem(AppItem a, String source) {
        if (a == null) return;
        boolean now = !isPinned(a);
        DeskPins.setPinned(getContext(), a.pkg, a.cls, a.label, now);
        refreshPinned();
        showSnack((now ? "已固定「" : "已取消固定「") + a.label + "」" + (now ? "到首页" : ""), "撤销", a, now);
        Log.i("Y700Panel", "pin toggle source=" + source + " app=" + a.label + " nowPinned=" + now);
    }

    void openActionCard(AppItem a, String source) {
        if (a == null || tab != 0) return;
        actionCardOpen = true; actionItem = a; actionFocus = ACTION_FOCUS_PIN; actionOkPressed = false; downActionHit = ACTION_HIT_NONE;
        snackUntil = 0L;
        h.removeCallbacks(remoteLongPressTask); h.removeCallbacks(longPressTask);
        remoteOkHeld = false; remoteLongFired = false;
        remoteZone = REMOTE_ZONE_APP;
        remoteAppKey = a.key();
        invalidate();
        Log.i("Y700Panel", "action card OPEN source=" + source + " app=" + a.label + " pkg=" + a.pkg + " focus=pin mode=" + effectiveInputMode(a));
    }

    void closeActionCard(String why) {
        if (!actionCardOpen) return;
        AppItem a = actionItem;
        actionCardOpen = false; actionOkPressed = false; actionItem = null; downActionHit = ACTION_HIT_NONE;
        invalidate();
        Log.i("Y700Panel", "action card CLOSE reason=" + why + " app=" + (a == null ? "?" : a.label));
    }

    void configureInputMode(AppItem a, int mode) {
        if (a == null) return;
        boolean ok = AppInputRouter.setConfiguredMode(getContext(), a.pkg, mode);
        String label = mode == AppInputRouter.MODE_POINTER ? "指针模式" : "TV 原生";
        snackMsg = (ok ? "已把「" + a.label + "」操作方式设为 " + label : "保存失败：「" + a.label + "」操作方式未改变");
        snackAction = ""; snackItem = a; snackUntil = SystemClock.uptimeMillis() + 3800L;
        h.postDelayed(invalidateTask, 4200);
        invalidate();
        Log.i("Y700Panel", "mode set app=" + a.label + " pkg=" + a.pkg + " mode=" + AppInputRouter.MODE_NAMES[mode] + " saved=" + ok);
    }

    void performActionCardFocus() {
        AppItem a = actionItem;
        if (a == null) return;
        int f = actionFocus;
        if (f == ACTION_FOCUS_PIN) {
            togglePinItem(a, "action_card");
            closeActionCard("pin_applied");
        } else {
            int mode = f == ACTION_FOCUS_POINTER ? AppInputRouter.MODE_POINTER : AppInputRouter.MODE_TV_NATIVE;
            configureInputMode(a, mode);
            closeActionCard("mode_applied_" + AppInputRouter.MODE_NAMES[mode]);
        }
    }

    int hitActionCard(float x, float y) {
        if (rActionClose.contains(x, y)) return ACTION_HIT_CLOSE;
        if (rActionPin.contains(x, y)) return ACTION_HIT_PIN;
        if (rActionNative.contains(x, y)) return ACTION_HIT_NATIVE;
        if (rActionPointer.contains(x, y)) return ACTION_HIT_POINTER;
        return ACTION_HIT_NONE;
    }

    boolean handleActionCardKey(KeyEvent ev) {
        int code = ev.getKeyCode(), action = ev.getAction();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER) return false;
        boolean ok = HomeView.isOkKey(code);
        int dir = HomeView.directionOf(code);
        if (code == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) closeActionCard("back");
            return true;
        }
        if (dir >= 0) {
            if (action == KeyEvent.ACTION_DOWN) {
                actionOkPressed = false;
                if (dir == HomeView.DIR_DOWN) {
                    actionFocus = ACTION_FOCUS_PIN;
                } else if (dir == HomeView.DIR_UP) {
                    if (actionFocus == ACTION_FOCUS_PIN) {
                        actionFocus = effectiveInputMode(actionItem) == AppInputRouter.MODE_POINTER ? ACTION_FOCUS_POINTER : ACTION_FOCUS_NATIVE;
                    }
                } else if (actionFocus != ACTION_FOCUS_PIN) {
                    if (dir == HomeView.DIR_LEFT) actionFocus = ACTION_FOCUS_NATIVE;
                    else if (dir == HomeView.DIR_RIGHT) actionFocus = ACTION_FOCUS_POINTER;
                }
                invalidate();
                String fn = actionFocus == ACTION_FOCUS_PIN ? "pin" : (actionFocus == ACTION_FOCUS_NATIVE ? "native" : "pointer");
                Log.i("Y700Panel", "action card focus=" + fn);
            }
            return true;
        }
        if (ok) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (ev.getRepeatCount() == 0) actionOkPressed = true;
                invalidate();
            } else if (action == KeyEvent.ACTION_UP) {
                if (actionOkPressed) {
                    actionOkPressed = false;
                    performActionCardFocus();
                }
            }
            return true;
        }
        return false;
    }

    final Runnable remoteLongPressTask = new Runnable() {
        @Override public void run() {
            if (!remoteOkHeld || !remoteVisible || dialogType != 0) return;
            if (remoteZone == REMOTE_ZONE_TASK && tab == 1 && tasksValid) {
                int idx = remoteTaskIndex();
                if (idx < 0 || idx >= taskHits.size()) return;
                TaskGroup g = taskHits.get(idx).group;
                remoteTaskPkg = g.pkg;
                dialogGroup = g;
                dialogType = 2; // 与触屏长按任务卡片一致：高级入口“强制停止”二次确认，默认取消。
                snackUntil = 0;
                remoteDialogFocus = 1;
                remoteDialogVisible = true;
                remoteDialogPressed = false;
                remoteOkHeld = false;
                remoteLongFired = false;
                invalidate();
                Log.i("Y700Panel", "remote task long press -> force-stop confirm OPEN task=" + g.label + " default=cancel");
                return;
            }
            if (tab != 0 || remoteZone != REMOTE_ZONE_APP) return;
            int idx = remoteFocusIndex();
            if (idx < 0 || idx >= cardHits.size()) return;
            AppItem a = cardHits.get(idx).item;
            remoteLongFired = true;
            openActionCard(a, "remote_long");
        }
    };

    String remoteZoneName() {
        if (remoteZone == REMOTE_ZONE_APP) return "app";
        if (remoteZone == REMOTE_ZONE_TASK) return "task";
        if (remoteZone == REMOTE_ZONE_ALLCLOSE) return "allclose";
        return "sidebar";
    }

    void closeTaskDialog(String why) {
        dialogType = 0;
        dialogGroup = null;
        remoteDialogVisible = false;
        remoteDialogPressed = false;
        remoteDialogFocus = 1;
        invalidate();
        Log.i("Y700Panel", "task dialog " + why + " -> cancel/close without action");
    }

    /** 任务二次确认框遥控：←/→选取消/确认，OK按下加亮抬手执行，Back取消，默认安全焦点取消。 */
    boolean handleTaskDialogKey(KeyEvent ev) {
        int code = ev.getKeyCode(), action = ev.getAction();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER) return false;
        boolean ok = HomeView.isOkKey(code);
        int dir = HomeView.directionOf(code);
        if (code == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) closeTaskDialog("CANCEL by back");
            return true;
        }
        if (dir >= 0) {
            if (action == KeyEvent.ACTION_DOWN && !remoteDialogPressed) {
                remoteDialogVisible = true;
                if (dir == HomeView.DIR_LEFT || dir == HomeView.DIR_RIGHT) {
                    int next = dir == HomeView.DIR_RIGHT ? 2 : 1;
                    if (next != remoteDialogFocus) {
                        remoteDialogFocus = next;
                        Log.i("Y700Panel", "task dialog focus=" + (next == 1 ? "cancel" : "confirm") + " type=" + dialogType);
                    }
                }
                invalidate();
            }
            return true;
        }
        if (ok) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (ev.getRepeatCount() == 0 && !remoteDialogPressed) {
                    remoteDialogVisible = true;
                    remoteDialogPressed = true;
                    invalidate();
                    Log.i("Y700Panel", "task dialog OK down focus=" + (remoteDialogFocus == 1 ? "cancel" : "confirm") + " type=" + dialogType);
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                if (remoteDialogPressed) {
                    remoteDialogPressed = false;
                    int choice = remoteDialogFocus;
                    int type = dialogType;
                    invalidate();
                    Log.i("Y700Panel", "task dialog OK activate=" + (choice == 1 ? "cancel" : "confirm") + " type=" + type);
                    if (choice == 1) closeTaskDialog("CANCEL by OK");
                    else {
                        remoteDialogVisible = false;
                        confirmDialog();
                    }
                }
                return true;
            }
            return true;
        }
        return false;
    }

    /** 遥控抽屉统一键处理：左栏含应用库/运行中/全部分类；运行中右栏任务块；任务确认框模态优先。 */
    public boolean handleRemoteKey(KeyEvent ev) {
        if (getVisibility() != VISIBLE) return false;
        int code = ev.getKeyCode(), action = ev.getAction();
        if (actionCardOpen) return handleActionCardKey(ev);
        if (dialogType != 0) return handleTaskDialogKey(ev);
        boolean ok = HomeView.isOkKey(code);
        int dir = HomeView.directionOf(code);
        boolean nav = ok || dir >= 0 || code == KeyEvent.KEYCODE_BACK;
        if (!nav) return false;
        if (code == KeyEvent.KEYCODE_BACK) {
            if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                h.removeCallbacks(remoteLongPressTask);
                remoteOkHeld = false; remoteLongFired = false;
                if (remoteZone == REMOTE_ZONE_APP) {
                    remoteZone = REMOTE_ZONE_SIDEBAR;
                    remoteSidebar = sidebarOrdForCategory(category);
                    remoteVisible = true;
                    invalidate();
                    Log.i("Y700Panel", "Back from apps -> sidebar focus=" + sidebarName(remoteSidebar));
                } else if (remoteZone == REMOTE_ZONE_TASK || remoteZone == REMOTE_ZONE_ALLCLOSE) {
                    remoteZone = REMOTE_ZONE_SIDEBAR;
                    remoteSidebar = SIDE_RUN;
                    remoteVisible = true;
                    invalidate();
                    Log.i("Y700Panel", "Back from tasks -> sidebar focus=运行中");
                } else {
                    Log.i("Y700Panel", "Back on sidebar focus=" + sidebarName(remoteSidebar) + " -> close drawer, return desktop");
                    hideOverlay();
                }
            }
            return true;
        }
        if (action == KeyEvent.ACTION_DOWN && !remoteVisible) {
            remoteVisible = true;
            invalidate();
            Log.i("Y700Panel", "remote focus ON zone=" + remoteZoneName());
        }
        if (dir >= 0) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (remoteOkHeld) return true;
                h.removeCallbacks(remoteLongPressTask);
                if (remoteZone == REMOTE_ZONE_APP) remoteMoveApp(dir);
                else if (remoteZone == REMOTE_ZONE_TASK) remoteMoveTask(dir);
                else if (remoteZone == REMOTE_ZONE_ALLCLOSE) {
                    if (dir == HomeView.DIR_DOWN && tasksValid && !tasks.isEmpty()) {
                        int idx = -1;
                        if (remoteTaskReturnPkg != null) {
                            for (int i = 0; i < tasks.size(); i++) if (remoteTaskReturnPkg.equals(tasks.get(i).pkg)) { idx = i; break; }
                        }
                        if (idx < 0) idx = 0;
                        remoteTaskPkg = tasks.get(idx).pkg;
                        remoteZone = REMOTE_ZONE_TASK;
                        remoteEnsureTaskVisible(idx);
                        invalidate();
                        Log.i("Y700Panel", "remote 全部关闭 DOWN -> task=" + tasks.get(idx).label);
                    }
                } else {
                    if (dir == HomeView.DIR_UP) remoteMoveSidebar(-1);
                    else if (dir == HomeView.DIR_DOWN) remoteMoveSidebar(1);
                    else if (dir == HomeView.DIR_RIGHT) remoteEnterSidebarApps();
                }
            }
            return true;
        }
        if (ok) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (ev.getRepeatCount() == 0 && !remoteOkHeld) {
                    remoteOkHeld = true; remoteLongFired = false; remoteVisible = true;
                    if (remoteZone == REMOTE_ZONE_APP || remoteZone == REMOTE_ZONE_TASK) {
                        h.removeCallbacks(remoteLongPressTask);
                        h.postDelayed(remoteLongPressTask, REMOTE_LONG_MS);
                    }
                    invalidate();
                    Log.i("Y700Panel", "remote OK down zone=" + remoteZoneName());
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                h.removeCallbacks(remoteLongPressTask);
                if (remoteOkHeld) {
                    remoteOkHeld = false;
                    boolean wasLong = remoteLongFired;
                    remoteLongFired = false;
                    invalidate();
                    if (!wasLong) {
                        if (remoteZone == REMOTE_ZONE_APP) remoteActivateApp();
                        else if (remoteZone == REMOTE_ZONE_TASK) remoteActivateTask();
                        else if (remoteZone == REMOTE_ZONE_ALLCLOSE) remoteActivateAllClose();
                        else remoteActivateSidebar();
                    }
                }
                return true;
            }
            return true;
        }
        return false;
    }

    void drawRemoteFocus(Canvas c) {
        if (!remoteVisible || dialogType != 0) return;
        boolean danger = remoteZone == REMOTE_ZONE_ALLCLOSE;
        int accent = danger ? 0xFFFF7A76 : 0xFF4ADEA8;
        float e = remoteOkHeld ? 3f : 5f;
        Paint glow = U.stroke((remoteOkHeld ? 0x99 : 0x55) << 24 | (accent & 0x00FFFFFF), remoteOkHeld ? 10f : 8f);
        Paint ring = U.stroke(remoteOkHeld ? 0xFFFFFFFF : 0xFFEAFFF6, remoteOkHeld ? 3.5f : 3f);
        if (remoteZone == REMOTE_ZONE_SIDEBAR) {
            RectF r = sidebarRect(remoteSidebar);
            U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 13f + e, glow);
            if (remoteOkHeld) U.rr(c, r.left, r.top, r.width(), r.height(), 13f, U.fill(0x33FFFFFF));
            U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, 13f + e, ring);
            return;
        }
        RectF r = null;
        float radius = 21f;
        if (remoteZone == REMOTE_ZONE_APP && tab == 0) {
            int idx = remoteFocusIndex();
            if (idx >= 0 && idx < cardHits.size()) r = cardHits.get(idx).card;
        } else if (remoteZone == REMOTE_ZONE_TASK && tab == 1) {
            int idx = remoteTaskIndex();
            if (idx >= 0 && idx < taskHits.size()) { r = taskHits.get(idx).card; radius = 25f; }
        } else if (remoteZone == REMOTE_ZONE_ALLCLOSE && tab == 1) {
            r = rAllClose; radius = 15f;
        }
        if (r == null) return;
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, radius + e, glow);
        if (remoteOkHeld && !remoteLongFired) U.rr(c, r.left, r.top, r.width(), r.height(), radius, U.fill(danger ? 0x40FFE1DD : 0x33FFFFFF));
        U.rr(c, r.left - e, r.top - e, r.width() + 2f * e, r.height() + 2f * e, radius + e, ring);
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        fit();
        float x = (ev.getX() - offX) / s, y = (ev.getY() - offY) / s;
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            moved = false; longFired = false; downInSnack = false;
            downX = x; downY = y; downT = SystemClock.uptimeMillis();
            if (actionCardOpen) {
                downActionHit = hitActionCard(x, y);
                if (remoteVisible || remoteOkHeld) {
                    remoteVisible = false; remoteOkHeld = false; remoteLongFired = false;
                    h.removeCallbacks(remoteLongPressTask); invalidate();
                }
                return true;
            }
            if (remoteVisible || remoteOkHeld || remoteDialogVisible || remoteDialogPressed) {
                remoteVisible = false; remoteOkHeld = false; remoteLongFired = false;
                remoteDialogVisible = false; remoteDialogPressed = false;
                h.removeCallbacks(remoteLongPressTask);
                invalidate();
                Log.i("Y700Panel", "input mode=touch remote ring OFF");
            }
            if (dialogType != 0) {
                downDialog = rDialogCancel.contains(x, y) ? DIALOG_CANCEL : (rDialogConfirm.contains(x, y) ? DIALOG_CONFIRM : DIALOG_NONE);
                return true;
            }
            if (SystemClock.uptimeMillis() < snackUntil && !snackAction.isEmpty() && rSnackAction.contains(x, y)) {
                downInSnack = true; return true;
            }
            downKind = hitTest(x, y);
            downScroll = tab == 0 ? scrollLib : scrollTasks;
            // 从应用卡片/任务卡片上起手也允许拖动列表；侧栏、右上按钮等不算滚动区域
            downInContent = tab == 0 ? (x >= 296 && x <= 1560 && y >= 210 && y <= 980)
                    : (x >= 296 && x <= 1560 && y >= 122 && y <= 800);
            // 任务卡片长按仍为强制停止高级入口；应用库卡片长按统一为钉到首页/解除钉到首页。
            // 小图钉命中 HIT_PIN 不调度长按，保留“点一下图钉切换固定”的既有触屏逻辑。
            if (downKind == HIT_TASK_CARD || (tab == 0 && downKind == HIT_APP && loaded)) {
                h.postDelayed(longPressTask, 560);
            }
            return true;
        }
        if (act == MotionEvent.ACTION_MOVE) {
            if (actionCardOpen) return true;
            if (dialogType != 0) return true;
            float dx = Math.abs(x - downX), dy = Math.abs(y - downY);
            if (!moved && (dx > SLOP || dy > SLOP)) {
                moved = true; h.removeCallbacks(longPressTask);
            }
            if (moved && downInContent) {
                float ns = downScroll + (downY - y);
                if (tab == 0) { scrollLib = Math.max(0, Math.min(maxLib, ns)); }
                else { scrollTasks = Math.max(0, Math.min(maxTasks, ns)); }
                invalidate();
            }
            return true;
        }
        if (act == MotionEvent.ACTION_UP) {
            h.removeCallbacks(longPressTask);
            if (actionCardOpen) {
                if (longFired) { longFired = false; downActionHit = ACTION_HIT_NONE; return true; }
                int hit = hitActionCard(x, y);
                int down = downActionHit;
                downActionHit = ACTION_HIT_NONE;
                if (hit == down && hit != ACTION_HIT_NONE) {
                    if (hit == ACTION_HIT_CLOSE) closeActionCard("touch_x");
                    else if (hit == ACTION_HIT_PIN) { actionFocus = ACTION_FOCUS_PIN; performActionCardFocus(); }
                    else if (hit == ACTION_HIT_NATIVE) { actionFocus = ACTION_FOCUS_NATIVE; performActionCardFocus(); }
                    else if (hit == ACTION_HIT_POINTER) { actionFocus = ACTION_FOCUS_POINTER; performActionCardFocus(); }
                } else if (hit == ACTION_HIT_NONE && down == ACTION_HIT_NONE) {
                    closeActionCard("touch_outside");
                }
                return true;
            }
            if (dialogType != 0) {
                int db = rDialogCancel.contains(x, y) ? DIALOG_CANCEL : (rDialogConfirm.contains(x, y) ? DIALOG_CONFIRM : DIALOG_NONE);
                if (db != DIALOG_NONE && db == downDialog) {
                    if (db == DIALOG_CANCEL) dialogType = 0; else confirmDialog();
                }
                downDialog = DIALOG_NONE;
                invalidate();
                return true;
            }
            if (downInSnack) {
                downInSnack = false;
                if (SystemClock.uptimeMillis() < snackUntil && !snackAction.isEmpty() && rSnackAction.contains(x, y)) undoSnack();
                invalidate();
                return true;
            }
            if (longFired) return true;
            if (moved) {
                // 向右往左滑（水平位移为主且超过阈值）＝返回上一级：关闭应用库覆盖层，回到投送画面。
                float dxLeft = downX - x, dyBack = Math.abs(y - downY);
                if (dxLeft >= 120f && dxLeft > dyBack * 1.5f) {
                    hideOverlay();
                }
                return true;
            }
            perform(downKind, downIdx);
            return true;
        }
        if (act == MotionEvent.ACTION_CANCEL) {
            h.removeCallbacks(longPressTask); downInSnack = false; downActionHit = ACTION_HIT_NONE;
            if (actionCardOpen) { actionOkPressed = false; invalidate(); return true; }
            remoteOkHeld = false; remoteLongFired = false; h.removeCallbacks(remoteLongPressTask);
            return true;
        }
        return true;
    }

    final Runnable longPressTask = new Runnable() {
        @Override public void run() {
            if (moved) return;
            if (tab == 0 && downKind == HIT_APP && loaded) {
                if (downIdx < 0 || downIdx >= cardHits.size()) return;
                longFired = true;
                AppItem a = cardHits.get(downIdx).item;
                remoteZone = REMOTE_ZONE_APP;
                remoteSidebar = sidebarOrdForCategory(category);
                remoteAppKey = a.key();
                remoteVisible = false;
                openActionCard(a, "touch_long");
                return;
            }
            if (downKind != HIT_TASK_CARD || downIdx < 0 || downIdx >= taskHits.size()) return;
            longFired = true;
            dialogGroup = taskHits.get(downIdx).group;
            dialogType = 2;
            remoteZone = REMOTE_ZONE_TASK;
            remoteSidebar = SIDE_RUN;
            remoteTaskPkg = dialogGroup.pkg;
            remoteVisible = false;
            remoteDialogVisible = false; remoteDialogPressed = false; remoteDialogFocus = 1;
            snackUntil = 0;
            invalidate();
        }
    };

    void undoSnack() {
        if (snackItem == null) return;
        boolean restore = !snackUndoPinned;
        DeskPins.setPinned(getContext(), snackItem.pkg, snackItem.cls, snackItem.label, restore);
        refreshPinned();
        String msg = restore ? "已恢复「" + snackItem.label + "」的首页快捷方式" : "已取消固定「" + snackItem.label + "」";
        snackMsg = msg; snackAction = ""; snackUntil = SystemClock.uptimeMillis() + 2600;
        h.postDelayed(invalidateTask, 2800);
        invalidate();
    }

    void perform(int kind, int idx) {
        if (kind == HIT_NONE) return;
        if (kind == HIT_CLOSE) { hideOverlay(); return; }
        if (kind == HIT_NAV_LIB) {
            if (tab != 0) open(0);
            remoteVisible = false; remoteOkHeld = false; remoteDialogVisible = false;
            return;
        }
        if (kind == HIT_NAV_RUN) {
            if (tab != 1) open(1);
            remoteVisible = false; remoteOkHeld = false; remoteDialogVisible = false;
            remoteZone = REMOTE_ZONE_SIDEBAR; remoteSidebar = SIDE_RUN; remoteTaskPkg = null;
            return;
        }
        if (kind == HIT_CAT) {
            if (tab == 1) { tab = 0; h.removeCallbacks(taskPoll); }
            category = idx < 0 ? -1 : idx;
            scrollLib = 0;
            // 触屏点栏目也只选中栏目并停留：下一次遥控先显示左栏焦点，按 → 才进入右侧 App。
            remoteZone = REMOTE_ZONE_SIDEBAR;
            remoteSidebar = sidebarOrdForCategory(category);
            remoteAppKey = firstKeyInCategory(category);
            remoteVisible = false;
            remoteOkHeld = false; remoteLongFired = false; h.removeCallbacks(remoteLongPressTask);
            remoteDialogVisible = false; remoteDialogPressed = false;
            invalidate();
            return;
        }
        if (kind == HIT_PIN && idx >= 0 && idx < cardHits.size()) {
            AppItem a = cardHits.get(idx).item;
            remoteZone = REMOTE_ZONE_APP;
            remoteSidebar = sidebarOrdForCategory(category);
            remoteAppKey = a.key();
            remoteVisible = false;
            openActionCard(a, "touch_pin_icon");
            return;
        }
        if (kind == HIT_APP && idx >= 0 && idx < cardHits.size()) {
            AppItem a = cardHits.get(idx).item;
            remoteZone = REMOTE_ZONE_APP;
            remoteSidebar = sidebarOrdForCategory(category);
            remoteAppKey = a.key();
            remoteVisible = false;
            h.removeCallbacks(taskPoll);
            if (listener != null) listener.onLaunch(a);
            return;
        }
        if (kind == HIT_ALLCLOSE) {
            if (tasksValid && !tasks.isEmpty()) {
                dialogGroup = null; dialogType = 3; snackUntil = 0;
                remoteZone = REMOTE_ZONE_ALLCLOSE; remoteSidebar = SIDE_RUN;
                remoteVisible = false; remoteDialogVisible = false; remoteDialogPressed = false; remoteDialogFocus = 1;
                invalidate();
            }
            return;
        }
        if (idx < 0 || idx >= taskHits.size()) return;
        TaskGroup g = taskHits.get(idx).group;
        remoteZone = REMOTE_ZONE_TASK;
        remoteSidebar = SIDE_RUN;
        remoteTaskPkg = g.pkg;
        remoteVisible = false;
        remoteDialogVisible = false; remoteDialogPressed = false;
        if (kind == HIT_TASK_OPEN || kind == HIT_TASK_CARD) {
            AppItem a = new AppItem(); a.label = g.label; a.pkg = g.pkg; a.cls = g.cls; a.icon = g.icon;
            h.removeCallbacks(taskPoll);
            if (listener != null) listener.onLaunch(a);
        } else if (kind == HIT_TASK_STOP) {
            dialogGroup = g; dialogType = 1; snackUntil = 0; invalidate();
        }
    }

    void confirmDialog() {
        int type = dialogType;
        TaskGroup g = dialogGroup;
        dialogType = 0; dialogGroup = null;
        remoteDialogVisible = false; remoteDialogPressed = false; remoteDialogFocus = 1;
        int vd = vdId();
        if (type == 1 && g != null) {
            if (vd > 0) Bridge.send("vd_close " + vd + " " + g.pkg);
            tasks.remove(g);
            tasksStamp = 0;
            tasksValid = true;
            snackMsg = "正在关闭「" + g.label + "」的虚拟屏任务 · 首页快捷方式保留";
            snackAction = ""; snackUntil = SystemClock.uptimeMillis() + 3800;
            h.postDelayed(invalidateTask, 4000);
            if (vd > 0) h.postDelayed(new Runnable() { @Override public void run() { requestTasks(); } }, 650);
        } else if (type == 2 && g != null) {
            if (vd > 0) Bridge.send("vd_fs " + vd + " " + g.pkg);
            tasks.remove(g);
            tasksStamp = 0;
            tasksValid = true;
            snackMsg = "正在强制停止「" + g.label + "」· 该应用在所有屏幕都会被停止";
            snackAction = ""; snackUntil = SystemClock.uptimeMillis() + 4500;
            h.postDelayed(invalidateTask, 4700);
            if (vd > 0) h.postDelayed(new Runnable() { @Override public void run() { requestTasks(); } }, 800);
        } else if (type == 3) {
            List<String> pkgs = new ArrayList<>();
            for (TaskGroup t : tasks) if (!pkgs.contains(t.pkg)) pkgs.add(t.pkg);
            for (String pk : pkgs) if (vd > 0) Bridge.send("vd_close " + vd + " " + pk);
            int n = tasks.size();
            tasks.clear();
            tasksStamp = 0;
            tasksValid = true;
            snackMsg = "正在关闭全部 " + n + " 个虚拟屏任务 · 快捷方式已保留";
            snackAction = ""; snackUntil = SystemClock.uptimeMillis() + 4200;
            h.postDelayed(invalidateTask, 4400);
            if (vd > 0) h.postDelayed(new Runnable() { @Override public void run() { requestTasks(); } }, 900);
        }
        if (tab == 1) {
            if (tasks.isEmpty()) {
                remoteZone = REMOTE_ZONE_SIDEBAR;
                remoteSidebar = SIDE_RUN;
                remoteTaskPkg = null;
                remoteVisible = true;
                tasksEmptiedByPanel = true;
                Log.i("Y700Panel", "tasks now empty after confirm -> focus sidebar 运行中");
            } else if (remoteZone == REMOTE_ZONE_TASK) {
                remoteTaskPkg = tasks.get(0).pkg;
                remoteEnsureTaskVisible(0);
            }
        }
        invalidate();
    }
}
