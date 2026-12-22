package qltkcloud.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import qltkcloud.common.Json;

/**
 * Executes node-local API RPC requests received from the Hub (or local standalone mode).
 */
public final class LocalApiHandler {

    public static final class RpcResult {
        public final int status;
        public final Map<String, Object> body;

        public RpcResult(int status, Map<String, Object> body) {
            this.status = status;
            this.body = body;
        }
    }

    private final String nodeId;
    private final String nodeLabel;
    private final File baseDir;
    private final TabManager tabManager;
    private final SystemMetrics metrics = new SystemMetrics();

    public LocalApiHandler(String nodeId, String nodeLabel, File baseDir, TabManager tabManager) {
        this.nodeId = nodeId;
        this.nodeLabel = nodeLabel;
        this.baseDir = baseDir;
        this.tabManager = tabManager;
    }

    public Map<String, Object> buildHeartbeatInfo() {
        SystemMetrics.Snapshot snap = metrics.sample();
        return Json.obj(
                "nodeId", nodeId,
                "label", nodeLabel,
                "os", System.getProperty("os.name", "Unknown"),
                "runningTabs", tabManager.listTabs().size(),
                "cpuPercent", Math.round(snap.cpuPercent * 10.0) / 10.0,
                "usedGb", Math.round(snap.usedGb * 100.0) / 100.0,
                "totalGb", Math.round(snap.totalGb * 100.0) / 100.0,
                "ramPercent", Math.round(snap.ramPercent * 10.0) / 10.0
        );
    }

    public RpcResult handle(String method, String path, Map<String, Object> payload, String bodyB64, String queryName) {
        try {
            if ("GET".equals(method) && "/overview".equals(path)) {
                return new RpcResult(200, buildOverview());
            }
            if ("POST".equals(method) && "/settings".equals(path)) {
                QltkConfig.Settings s = QltkConfig.loadSettings(baseDir);
                if (payload.containsKey("emulatorPath")) s.emulatorPath = Json.str(payload, "emulatorPath", s.emulatorPath);
                if (payload.containsKey("gamePath")) s.gamePath = Json.str(payload, "gamePath", s.gamePath);
                if (payload.containsKey("tabWidth")) s.tabWidth = clamp(Json.num(payload, "tabWidth", s.tabWidth), 120, 1280);
                if (payload.containsKey("tabHeight")) s.tabHeight = clamp(Json.num(payload, "tabHeight", s.tabHeight), 120, 1280);
                if (payload.containsKey("maxTab")) s.maxTab = clamp(Json.num(payload, "maxTab", s.maxTab), 1, 200);
                if (payload.containsKey("multiData")) s.multiData = Json.bool(payload, "multiData", s.multiData);
                if (payload.containsKey("autoLogin")) s.autoLogin = Json.bool(payload, "autoLogin", s.autoLogin);
                if (payload.containsKey("autoNst")) s.autoNst = Json.bool(payload, "autoNst", s.autoNst);
                if (payload.containsKey("autoNstTabs")) s.autoNstTabs = Json.str(payload, "autoNstTabs", s.autoNstTabs);
                if (payload.containsKey("autoNstDelay")) s.autoNstDelay = clamp(Json.num(payload, "autoNstDelay", s.autoNstDelay), 0, 600);
                QltkConfig.saveSettings(baseDir, s);
                return new RpcResult(200, Json.obj("ok", true, "settings", settingsToMap(s)));
            }
            if ("GET".equals(method) && "/tabs".equals(path)) {
                List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
                for (TabManager.ManagedTab mt : tabManager.listTabs()) list.add(mt.toJsonMap());
                return new RpcResult(200, Json.obj("ok", true, "tabs", list));
            }
            if ("POST".equals(method) && "/tabs/launch".equals(path)) {
                int tab = Json.num(payload, "tab", 1);
                String jar = Json.str(payload, "jar", "");
                Integer w = payload.containsKey("width") ? Integer.valueOf(Json.num(payload, "width", 240)) : null;
                Integer h = payload.containsKey("height") ? Integer.valueOf(Json.num(payload, "height", 320)) : null;
                Boolean autoLogin = payload.containsKey("autoLogin") ? Boolean.valueOf(Json.bool(payload, "autoLogin", false)) : null;
                Boolean multiData = payload.containsKey("multiData") ? Boolean.valueOf(Json.bool(payload, "multiData", true)) : null;
                boolean eco = Json.bool(payload, "eco", false);
                String err = tabManager.launchTab(tab, jar, w, h, autoLogin, multiData, eco);
                if (err != null) return new RpcResult(400, Json.obj("ok", false, "error", err));
                TabManager.ManagedTab mt = tabManager.getTab(tab);
                return new RpcResult(200, Json.obj("ok", true, "tab", mt != null ? mt.toJsonMap() : null));
            }
            if ("POST".equals(method) && "/tabs/stop".equals(path)) {
                int tab = Json.num(payload, "tab", 0);
                if (tab <= 0) tabManager.stopAll();
                else tabManager.stopTab(tab);
                return new RpcResult(200, Json.obj("ok", true));
            }
            if ("POST".equals(method) && "/tabs/restart".equals(path)) {
                int tab = Json.num(payload, "tab", 0);
                String err = tabManager.restartTab(tab);
                if (err != null) return new RpcResult(400, Json.obj("ok", false, "error", err));
                return new RpcResult(200, Json.obj("ok", true));
            }
            if ("POST".equals(method) && "/tabs/action".equals(path)) {
                String cmd = Json.str(payload, "cmd", "").trim();
                List<Integer> targetTabs = new ArrayList<Integer>();
                if (payload.get("tabs") instanceof List) {
                    for (Object o : (List<?>) payload.get("tabs")) {
                        try {
                            int v = Integer.parseInt(String.valueOf(o).trim());
                            if (v > 0) targetTabs.add(v);
                        } catch (Exception ignored) {}
                    }
                }
                if (payload.containsKey("tab")) {
                    int single = Json.num(payload, "tab", 0);
                    if (single > 0) targetTabs.add(single);
                }
                if (!cmd.isEmpty()) tabManager.sendCommandToTabs(targetTabs, cmd);
                return new RpcResult(200, Json.obj("ok", true));
            }
            if ("POST".equals(method) && "/jars/upload".equals(path)) {
                String rawName = queryName != null && !queryName.isEmpty() ? queryName : Json.str(payload, "name", "");
                if (rawName.isEmpty()) return new RpcResult(400, Json.obj("ok", false, "error", "Thiếu tên file .jar"));
                String safeName = new File(rawName).getName().replaceAll("[^A-Za-z0-9._\\- ]", "_");
                if (!safeName.toLowerCase(Locale.ROOT).endsWith(".jar")) safeName += ".jar";
                byte[] bytes = (bodyB64 != null && !bodyB64.isEmpty()) ? Base64.getDecoder().decode(bodyB64) : new byte[0];
                if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K') {
                    return new RpcResult(400, Json.obj("ok", false, "error", "File không đúng định dạng .JAR (ZIP)."));
                }
                File jarsDir = new File(baseDir, "jars");
                if (!jarsDir.exists()) jarsDir.mkdirs();
                File dst = new File(jarsDir, safeName);
                try (FileOutputStream fos = new FileOutputStream(dst)) {
                    fos.write(bytes);
                }
                return new RpcResult(200, Json.obj("ok", true, "name", safeName, "path", dst.getAbsolutePath(), "size", dst.length()));
            }
            if ("GET".equals(method) && "/accounts".equals(path)) {
                List<Map<String, Object>> accs = new ArrayList<Map<String, Object>>();
                for (QltkConfig.AccountEntry a : QltkConfig.loadAccounts(baseDir)) {
                    accs.add(Json.obj("tab", a.tab, "user", a.user, "pass", a.pass, "server", a.server));
                }
                return new RpcResult(200, Json.obj("ok", true, "accounts", accs, "servers", QltkConfig.loadServers(baseDir)));
            }
            if ("POST".equals(method) && "/accounts".equals(path)) {
                if (payload.get("accounts") instanceof List) {
                    List<QltkConfig.AccountEntry> outList = new ArrayList<QltkConfig.AccountEntry>();
                    List<?> raw = (List<?>) payload.get("accounts");
                    for (int i = 0; i < raw.size(); i++) {
                        if (!(raw.get(i) instanceof Map)) continue;
                        @SuppressWarnings("unchecked")
                        Map<String, Object> row = (Map<String, Object>) raw.get(i);
                        outList.add(new QltkConfig.AccountEntry(
                                i + 1, Json.str(row, "user", ""), Json.str(row, "pass", ""), Json.str(row, "server", "")));
                    }
                    QltkConfig.saveAccounts(baseDir, outList);
                }
                if (payload.get("servers") instanceof List) {
                    List<String> srvs = new ArrayList<String>();
                    for (Object o : (List<?>) payload.get("servers")) {
                        if (o != null && !o.toString().trim().isEmpty()) srvs.add(o.toString().trim());
                    }
                    QltkConfig.saveServers(baseDir, srvs);
                }
                return new RpcResult(200, Json.obj("ok", true));
            }
            if ("GET".equals(method) && "/proxies".equals(path)) {
                List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
                for (QltkConfig.ProxyEntry p : QltkConfig.loadProxies(baseDir)) {
                    list.add(Json.obj("name", p.name, "type", p.type, "host", p.host, "port", p.port, "user", p.user, "pass", p.pass));
                }
                QltkConfig.Settings s = QltkConfig.loadSettings(baseDir);
                Map<String, String> tabMap = new LinkedHashMap<String, String>();
                for (Map.Entry<Integer, String> e : s.parsedTabProxyMap().entrySet()) {
                    tabMap.put(String.valueOf(e.getKey()), e.getValue());
                }
                return new RpcResult(200, Json.obj("ok", true, "proxies", list, "tabProxyMap", tabMap));
            }
            if ("POST".equals(method) && "/proxies".equals(path)) {
                if (payload.get("proxies") instanceof List) {
                    List<QltkConfig.ProxyEntry> list = new ArrayList<QltkConfig.ProxyEntry>();
                    for (Object o : (List<?>) payload.get("proxies")) {
                        if (!(o instanceof Map)) continue;
                        @SuppressWarnings("unchecked")
                        Map<String, Object> m = (Map<String, Object>) o;
                        list.add(new QltkConfig.ProxyEntry(
                                Json.str(m, "name", ""), Json.str(m, "type", "socks5"),
                                Json.str(m, "host", ""), Json.num(m, "port", 0),
                                Json.str(m, "user", ""), Json.str(m, "pass", "")));
                    }
                    QltkConfig.saveProxies(baseDir, list);
                }
                if (payload.get("tabProxyMap") instanceof Map) {
                    Map<Integer, String> tabMap = new LinkedHashMap<Integer, String>();
                    for (Map.Entry<?, ?> e : ((Map<?, ?>) payload.get("tabProxyMap")).entrySet()) {
                        try {
                            int t = Integer.parseInt(String.valueOf(e.getKey()).trim());
                            String v = e.getValue() == null ? "" : String.valueOf(e.getValue()).trim();
                            if (t >= 1 && !v.isEmpty()) tabMap.put(t, v);
                        } catch (Exception ignored) {}
                    }
                    QltkConfig.Settings s = QltkConfig.loadSettings(baseDir);
                    s.setTabProxyMap(tabMap);
                    QltkConfig.saveSettings(baseDir, s);
                }
                return new RpcResult(200, Json.obj("ok", true));
            }
            if ("POST".equals(method) && "/proxies/test".equals(path)) {
                String h = Json.str(payload, "host", "").trim();
                int p = Json.num(payload, "port", 0);
                if (h.isEmpty() || p < 1 || p > 65535) {
                    return new RpcResult(400, Json.obj("ok", false, "error", "Host/Port không hợp lệ."));
                }
                long t0 = System.currentTimeMillis();
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(h, p), 3500);
                    return new RpcResult(200, Json.obj("ok", true, "latencyMs", System.currentTimeMillis() - t0));
                } catch (Exception ex) {
                    return new RpcResult(200, Json.obj("ok", false, "error", ex.getMessage()));
                }
            }
            if ("GET".equals(method) && "/stats".equals(path)) {
                return new RpcResult(200, buildStatsPayload());
            }
            return new RpcResult(404, Json.obj("ok", false, "error", "Unknown node endpoint: " + path));
        } catch (Throwable t) {
            return new RpcResult(500, Json.obj("ok", false, "error", t.getMessage() == null ? t.toString() : t.getMessage()));
        }
    }

    private Map<String, Object> buildOverview() {
        QltkConfig.Settings s = QltkConfig.loadSettings(baseDir);
        List<Map<String, Object>> runningTabs = new ArrayList<Map<String, Object>>();
        for (TabManager.ManagedTab mt : tabManager.listTabs()) runningTabs.add(mt.toJsonMap());
        int accCount = 0;
        for (QltkConfig.AccountEntry a : QltkConfig.loadAccounts(baseDir)) {
            if (a.user != null && !a.user.trim().isEmpty()) accCount++;
        }
        return Json.obj(
                "ok", true,
                "nodeId", nodeId,
                "label", nodeLabel,
                "system", buildHeartbeatInfo(),
                "settings", settingsToMap(s),
                "jars", tabManager.listAvailableJars(),
                "tabs", runningTabs,
                "accountCount", accCount,
                "proxyCount", QltkConfig.loadProxies(baseDir).size()
        );
    }

    private static Map<String, Object> settingsToMap(QltkConfig.Settings s) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("emulatorPath", s.emulatorPath);
        m.put("gamePath", s.gamePath);
        m.put("tabWidth", s.tabWidth);
        m.put("tabHeight", s.tabHeight);
        m.put("maxTab", s.maxTab);
        m.put("multiData", s.multiData);
        m.put("autoLogin", s.autoLogin);
        m.put("autoNst", s.autoNst);
        m.put("autoNstTabs", s.autoNstTabs);
        m.put("autoNstDelay", s.autoNstDelay);
        m.put("tabProxyMap", s.tabProxyMap);
        return m;
    }

    private Map<String, Object> buildStatsPayload() {
        long nowMs = System.currentTimeMillis();
        int today = RmsStatsReader.todayUtc7(nowMs);
        File cacheFile = new File(baseDir, RmsStatsReader.CACHE_FILE);
        Map<String, RmsStatsReader.CachedCharStats> cache = RmsStatsReader.loadLastStatsCache(cacheFile);
        Map<Integer, RmsStatsReader.RmsStats> live = RmsStatsReader.readProfiles(baseDir, nowMs, false);
        Map<Integer, RmsStatsReader.RmsStats> lastOnline = RmsStatsReader.readProfiles(baseDir, nowMs, true);
        Map<Integer, List<RmsStatsReader.DailyCountEntry>> daily = RmsStatsReader.readDailyCounts(baseDir, nowMs);

        Set<Integer> allTabs = new TreeSet<Integer>(live.keySet());
        for (RmsStatsReader.CachedCharStats c : cache.values()) allTabs.add(c.tab);

        boolean dirty = false;
        List<Map<String, Object>> charRows = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> allItems = new ArrayList<Map<String, Object>>();
        int onlineCount = 0;

        for (Integer tab : allTabs) {
            RmsStatsReader.RmsStats st = live.get(tab);
            RmsStatsReader.RmsStats snap = lastOnline.get(tab);
            List<RmsStatsReader.DailyCountEntry> dList = daily.get(tab);
            if (dList == null) dList = Collections.emptyList();

            String activeChar = (st != null && "ONLINE".equals(st.state) && st.character != null && !st.character.isEmpty())
                    ? st.character : null;
            String account = (st != null && st.account != null && !st.account.isEmpty())
                    ? st.account : (snap != null && snap.account != null ? snap.account : "");

            if (activeChar != null) {
                onlineCount++;
                RmsStatsReader.DailyCountEntry m = null;
                for (RmsStatsReader.DailyCountEntry dc : dList) {
                    if (activeChar.equals(dc.character)) { m = dc; break; }
                }
                Integer pb = st.pbToday != null ? st.pbToday : (m != null ? m.pb : null);
                Integer k2 = st.k2Today != null ? st.k2Today : (m != null ? m.k2 : null);
                Integer cday = st.countDay != null ? st.countDay : (m != null ? (m.isToday ? today : m.day) : null);
                if (upsert(cache, tab, account, activeChar, st.charClass, st.level, st.gold, st.gems, st.giftGems,
                        pb, k2, cday, st.observedMs, st.bagOL, st.bagOF, st.bagPL, st.bagPF,
                        st.chestOL, st.chestOF, st.chestPL, st.chestPF, st.itemList)) dirty = true;
            } else if (snap != null && snap.character != null && !snap.character.isEmpty()) {
                if (upsert(cache, tab, account, snap.character, snap.charClass, snap.level, snap.gold, snap.gems, snap.giftGems,
                        snap.pbToday, snap.k2Today, snap.countDay, snap.observedMs, snap.bagOL, snap.bagOF, snap.bagPL, snap.bagPF,
                        snap.chestOL, snap.chestOF, snap.chestPL, snap.chestPF, snap.itemList)) dirty = true;
            }

            List<RmsStatsReader.CachedCharStats> tabChars = new ArrayList<RmsStatsReader.CachedCharStats>();
            for (RmsStatsReader.CachedCharStats c : cache.values()) if (c.tab == tab) tabChars.add(c);
            Collections.sort(tabChars, new Comparator<RmsStatsReader.CachedCharStats>() {
                @Override public int compare(RmsStatsReader.CachedCharStats a, RmsStatsReader.CachedCharStats b) {
                    return a.character.compareToIgnoreCase(b.character);
                }
            });

            for (RmsStatsReader.CachedCharStats c : tabChars) {
                boolean isOnline = activeChar != null && activeChar.equals(c.character);
                Integer pb = c.countDay != null ? (c.countDay == today ? (c.pb != null ? c.pb : 0) : 0) : null;
                Integer k2 = c.countDay != null ? (c.countDay == today ? (c.k2 != null ? c.k2 : 0) : 0) : null;
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("nodeId", nodeId);
                row.put("nodeLabel", nodeLabel);
                row.put("tab", tab);
                row.put("account", c.account == null || c.account.isEmpty() ? "—" : c.account);
                row.put("character", c.character);
                row.put("charClass", c.charClass == null ? "" : c.charClass);
                row.put("level", c.level);
                row.put("gold", c.gold);
                row.put("gems", c.gems);
                row.put("giftGems", c.giftGems);
                row.put("pb", pb);
                row.put("k2", k2);
                row.put("bagOL", c.bagOL); row.put("bagOF", c.bagOF);
                row.put("bagPL", c.bagPL); row.put("bagPF", c.bagPF);
                row.put("chestOL", c.chestOL); row.put("chestOF", c.chestOF);
                row.put("chestPL", c.chestPL); row.put("chestPF", c.chestPF);
                row.put("online", isOnline);
                row.put("lastSeenMs", c.lastSeenMs);
                charRows.add(row);

                for (RmsStatsReader.ItemDetail d : RmsStatsReader.ItemDetail.parse(c.itemList)) {
                    Map<String, Object> im = new LinkedHashMap<String, Object>();
                    im.put("nodeId", nodeId);
                    im.put("nodeLabel", nodeLabel);
                    im.put("tab", tab);
                    im.put("account", c.account == null || c.account.isEmpty() ? "—" : c.account);
                    im.put("character", c.character);
                    im.put("source", d.source); im.put("isBag", d.isBag);
                    im.put("color", d.color); im.put("isOrange", d.isOrange);
                    im.put("lockText", d.lockText); im.put("isLocked", d.isLocked);
                    im.put("level", d.level); im.put("tier", d.tier);
                    im.put("clazz", d.clazz); im.put("classText", d.classText);
                    im.put("slot", d.slot); im.put("roleCode", d.roleCode); im.put("roleText", d.roleText);
                    im.put("name", d.name); im.put("statsText", d.statsText); im.put("rarityText", d.rarityText);
                    allItems.add(im);
                }
            }
        }
        if (dirty) RmsStatsReader.saveLastStatsCache(cacheFile, cache);
        return Json.obj("ok", true, "nodeId", nodeId, "nodeLabel", nodeLabel, "today", today,
                "onlineTabs", onlineCount, "rows", charRows, "items", allItems);
    }

    private static boolean upsert(
            Map<String, RmsStatsReader.CachedCharStats> cache,
            int tab, String account, String character, String charClass,
            Long level, Long gold, Long gems, Long giftGems,
            Integer pb, Integer k2, Integer day, long seenMs,
            Integer bol, Integer bof, Integer bpl, Integer bpf,
            Integer col, Integer cof, Integer cpl, Integer cpf, String itemList) {
        String k = RmsStatsReader.cacheKey(tab, character);
        RmsStatsReader.CachedCharStats item = cache.get(k);
        boolean dirty = false;
        if (item == null) {
            item = new RmsStatsReader.CachedCharStats();
            item.tab = tab;
            item.character = character;
            cache.put(k, item);
            dirty = true;
        }
        if (account != null && !account.isEmpty() && !account.equals(item.account)) { item.account = account; dirty = true; }
        if (charClass != null && !charClass.isEmpty() && !charClass.equals(item.charClass)) { item.charClass = charClass; dirty = true; }
        if (level != null && !level.equals(item.level)) { item.level = level; dirty = true; }
        if (gold != null && !gold.equals(item.gold)) { item.gold = gold; dirty = true; }
        if (gems != null && !gems.equals(item.gems)) { item.gems = gems; dirty = true; }
        if (giftGems != null && !giftGems.equals(item.giftGems)) { item.giftGems = giftGems; dirty = true; }
        if (day != null && (item.countDay == null || day >= item.countDay)) {
            if (!day.equals(item.countDay)) { item.countDay = day; dirty = true; }
            if (pb != null && !pb.equals(item.pb)) { item.pb = pb; dirty = true; }
            if (k2 != null && !k2.equals(item.k2)) { item.k2 = k2; dirty = true; }
        }
        if (bol != null && !bol.equals(item.bagOL)) { item.bagOL = bol; dirty = true; }
        if (bof != null && !bof.equals(item.bagOF)) { item.bagOF = bof; dirty = true; }
        if (bpl != null && !bpl.equals(item.bagPL)) { item.bagPL = bpl; dirty = true; }
        if (bpf != null && !bpf.equals(item.bagPF)) { item.bagPF = bpf; dirty = true; }
        if (col != null && !col.equals(item.chestOL)) { item.chestOL = col; dirty = true; }
        if (cof != null && !cof.equals(item.chestOF)) { item.chestOF = cof; dirty = true; }
        if (cpl != null && !cpl.equals(item.chestPL)) { item.chestPL = cpl; dirty = true; }
        if (cpf != null && !cpf.equals(item.chestPF)) { item.chestPF = cpf; dirty = true; }
        if (itemList != null && !itemList.isEmpty() && !itemList.equals(item.itemList)) { item.itemList = itemList; dirty = true; }
        if (seenMs > item.lastSeenMs) {
            if (seenMs - item.lastSeenMs >= 10000L || item.lastSeenMs <= 0) dirty = true;
            item.lastSeenMs = seenMs;
        }
        return dirty;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
