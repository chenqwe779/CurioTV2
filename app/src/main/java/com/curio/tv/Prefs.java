package com.curio.tv;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * 极简设置存储。
 *
 * 所有「列表型」数据（书签、历史、首页快捷格）都用同一种扁平编码：
 *   每条 = title \u0002 url
 *   条目之间 = \u0001
 * 这样一个 SharedPreferences 字符串就能放下整张表，不用建数据库。
 */
public final class Prefs {
    private static final String FILE = "curio";
    private static final char ROW = '\u0001';
    private static final char COL = '\u0002';

    public static final int UA_MOBILE = 0;
    public static final int UA_DESKTOP = 1;
    public static final int UA_TV = 2;

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    // ---------------- 基本开关 ----------------
    public int engine()           { return sp.getInt("engine", 0); }
    public void engine(int i)     { sp.edit().putInt("engine", i).apply(); }

    public boolean cursor()       { return sp.getBoolean("cursor", true); }
    public void cursor(boolean b) { sp.edit().putBoolean("cursor", b).apply(); }

    /** 0 = 手机版，1 = 桌面版，2 = 电视版 */
    public int uaMode()           { return sp.getInt("uaMode", UA_MOBILE); }
    public void uaMode(int m)     { sp.edit().putInt("uaMode", m).apply(); }
    /** 兼容旧字段：老版本存的是 boolean desktop。 */
    public boolean desktop()      { return uaMode() != UA_MOBILE; }
    public void desktop(boolean b){ uaMode(b ? UA_DESKTOP : UA_MOBILE); }

    public String node()          { return sp.getString("node", ""); }
    public void node(String id)   { sp.edit().putString("node", id).apply(); }

    public boolean adBlock()          { return sp.getBoolean("adBlock", true); }
    public void adBlock(boolean b)    { sp.edit().putBoolean("adBlock", b).apply(); }

    public boolean splitTunnel()      { return sp.getBoolean("split", true); }
    public void splitTunnel(boolean b){ sp.edit().putBoolean("split", b).apply(); }

    public int brightness()           { return sp.getInt("bright", 100); }
    public void brightness(int p)     { sp.edit().putInt("bright", p).apply(); }

    public boolean nightShift()       { return sp.getBoolean("night", false); }
    public void nightShift(boolean b) { sp.edit().putBoolean("night", b).apply(); }

    // ---------------- 在线更新 ----------------
    /** 自定义清单地址；留空就用 Updater.DEFAULT_URL。 */
    public String updateUrl()         { return sp.getString("updateUrl", ""); }
    public void updateUrl(String u)   { sp.edit().putString("updateUrl", u == null ? "" : u).apply(); }

    /** 上次检查更新的时间戳（毫秒），0 = 从没检查过。 */
    public long updateCheckedAt()     { return sp.getLong("updAt", 0L); }
    public void updateCheckedAt(long t){ sp.edit().putLong("updAt", t).apply(); }

    /** 用户点了「跳过这个版本」，就不再提示同一个 versionCode。 */
    public int updateSkip()           { return sp.getInt("updSkip", 0); }
    public void updateSkip(int v)     { sp.edit().putInt("updSkip", v).apply(); }

    /** 服务进程里也要写节点，给个静态入口。 */
    public static void setNode(Context c, String id) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit().putString("node", id).apply();
    }

    // ---------------- 用户自己的节点（订阅） ----------------
    /** 用户导入/粘贴进来的分享链接，一行一条，原样存。 */
    public String subLinks() { return sp.getString("subLinks", ""); }
    public void subLinks(String s) {
        sp.edit().putString("subLinks", s == null ? "" : s).apply();
    }

    /** 最后一次填的订阅地址，方便下次「更新订阅」不用重打。 */
    public String subUrl() { return sp.getString("subUrl", ""); }
    public void subUrl(String s) {
        sp.edit().putString("subUrl", s == null ? "" : s).apply();
    }

    /** 订阅原文拆成行，给 Node.loadCustom 用。 */
    public java.util.List<String> subLinkList() {
        java.util.List<String> out = new ArrayList<>();
        String blob = subLinks();
        if (blob == null || blob.isEmpty()) return out;
        for (String line : blob.split("\n")) {
            String s = line.trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    public static java.util.List<String> subLinkList(Context c) {
        return new Prefs(c).subLinkList();
    }

    /**
     * 取当前节点 id。没存过（或存的那个节点已经被删了）
     * 就落到列表第一个可用项。
     */
    public String nodeOrFirst() {
        String id = sp.getString("node", "");
        if (id != null && !id.isEmpty()
                && com.curio.tv.vpn.Node.byId(id) != null) return id;
        List<com.curio.tv.vpn.Node> all = com.curio.tv.vpn.Node.catalog();
        if (all.isEmpty()) return "direct";
        return all.get(0).id;
    }

    // =====================================================================
    //  列表型数据
    // =====================================================================
    private List<String[]> read(String key) {
        String blob = sp.getString(key, "");
        List<String[]> out = new ArrayList<>();
        if (blob == null || blob.isEmpty()) return out;
        for (String row : blob.split(String.valueOf(ROW))) {
            int i = row.indexOf(COL);
            if (i < 0) continue;
            String t = row.substring(0, i).trim();
            String u = row.substring(i + 1).trim();
            if (u.isEmpty()) continue;
            if (t.isEmpty()) t = u;
            out.add(new String[]{t, u});
        }
        return out;
    }

    private void write(String key, List<String[]> rows) {
        StringBuilder sb = new StringBuilder();
        for (String[] r : rows) {
            if (r == null || r.length < 2 || r[1] == null) continue;
            String t = r[0] == null ? "" : r[0].replace(ROW, ' ').replace(COL, ' ');
            String u = r[1].replace(ROW, ' ').replace(COL, ' ');
            if (u.isEmpty()) continue;
            if (sb.length() > 0) sb.append(ROW);
            sb.append(t).append(COL).append(u);
        }
        sp.edit().putString(key, sb.toString()).apply();
    }

    // ---------------- 书签 ----------------
    public List<String[]> bookmarks() { return read("bookmarks"); }

    public void addBookmark(String title, String url) {
        if (url == null || url.isEmpty()) return;
        List<String[]> rows = bookmarks();
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i)[1].equals(url)) {           // 已存在 → 提到最前
                rows.remove(i);
                break;
            }
        }
        rows.add(0, new String[]{title == null ? url : title, url});
        while (rows.size() > 120) rows.remove(rows.size() - 1);
        write("bookmarks", rows);
    }

    public void removeBookmark(String url) {
        List<String[]> rows = bookmarks();
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i)[1].equals(url)) { rows.remove(i); break; }
        }
        write("bookmarks", rows);
    }

    public boolean isBookmarked(String url) {
        if (url == null) return false;
        for (String[] r : bookmarks()) if (r[1].equals(url)) return true;
        return false;
    }

    // ---------------- 历史 ----------------
    public List<String[]> history() { return read("history"); }

    public void addHistory(String title, String url) {
        if (url == null || url.isEmpty()) return;
        if (url.startsWith("about:") || url.startsWith("data:")) return;
        List<String[]> rows = history();
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i)[1].equals(url)) { rows.remove(i); break; }
        }
        rows.add(0, new String[]{title == null || title.isEmpty() ? url : title, url});
        while (rows.size() > 400) rows.remove(rows.size() - 1);
        write("history", rows);
    }

    public void clearHistory() {
        sp.edit().remove("history").apply();
    }

    // ---------------- 首页快捷格 ----------------
    public List<String[]> quickSites() {
        List<String[]> rows = read("quick");
        if (!rows.isEmpty()) return rows;
        return defaultQuickSites();
    }

    public void quickSites(List<String[]> rows) {
        write("quick", rows);
    }

    public void resetQuickSites() {
        sp.edit().remove("quick").apply();
    }

    public static List<String[]> defaultQuickSites() {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"哔哩哔哩", "https://m.bilibili.com/"});
        rows.add(new String[]{"YouTube", "https://m.youtube.com/"});
        rows.add(new String[]{"微博", "https://m.weibo.cn/"});
        rows.add(new String[]{"知乎", "https://www.zhihu.com/"});
        rows.add(new String[]{"豆瓣", "https://m.douban.com/"});
        rows.add(new String[]{"GitHub", "https://github.com/"});
        rows.add(new String[]{"百度", "https://m.baidu.com/"});
        rows.add(new String[]{"天气", "https://www.bing.com/search?q=%E5%A4%A9%E6%B0%94"});
        return rows;
    }
}
