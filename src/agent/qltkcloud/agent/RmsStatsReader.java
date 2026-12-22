package qltkcloud.agent;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Passive reader for MicroEmulator RMS records (qltk_live_stats_v1, qltk_daily_count_v1)
 * and qltk_last_stats.xml cache — 100% compatible with Windows QLTK_ThongSo.exe.
 */
public final class RmsStatsReader {

    public static final String STATS_KEY = "qltk_live_stats_v1";
    public static final String DAILY_KEY = "qltk_daily_count_v1";
    public static final String CACHE_FILE = "qltk_last_stats.xml";
    public static final ZoneOffset UTC_PLUS_7 = ZoneOffset.ofHours(7);

    public static final class RmsStats {
        public String state = "";
        public String account = "";
        public String character = "";
        public String charClass = "";
        public Long level, gold, gems, giftGems;
        public Integer pbToday, k2Today, countDay;
        public Integer bagOL, bagOF, bagPL, bagPF, chestOL, chestOF, chestPL, chestPF;
        public String itemList;
        public long observedMs;
    }

    public static final class DailyCountEntry {
        public String character;
        public String server;
        public int day;
        public int pb;
        public int k2;
        public boolean isToday;
    }

    public static final class CachedCharStats {
        public int tab;
        public String account = "";
        public String character = "";
        public String charClass = "";
        public String itemList;
        public Long level, gold, gems, giftGems;
        public Integer pb, k2, countDay;
        public Integer bagOL, bagOF, bagPL, bagPF, chestOL, chestOF, chestPL, chestPF;
        public long lastSeenMs;
    }

    public static final class ItemDetail {
        public String source, color, lockText, name, statsText, rarityText, classText, roleText;
        public int level, tier, clazz, slot, roleCode;
        public boolean isBag, isOrange, isLocked;

        public static String className(int clazz) {
            switch (clazz) {
                case 0: return "Chiến Binh";
                case 1: return "Sát Thủ";
                case 2: return "Pháp Sư";
                case 3: return "Xạ Thủ";
                default: return "All phái";
            }
        }

        public static List<ItemDetail> parse(String text) {
            List<ItemDetail> list = new ArrayList<ItemDetail>();
            if (text == null || text.isEmpty()) return list;
            for (String raw : text.split("[\\r\\n]+")) {
                if (raw.isEmpty()) continue;
                String[] p = raw.split("\\|", -1);
                if (p.length < 6) continue;
                int lv = tryInt(p[3], 0);
                int tier = tryInt(p[4], 0);
                int clazz = p.length >= 7 ? trySignedInt(p[6], 4) : 4;
                int slot = p.length >= 8 ? trySignedInt(p[7], -1) : -1;
                String rawStats = p.length >= 9 ? p[8] : "";
                boolean isBag = "B".equals(p[0]);
                boolean isOrange = "O".equals(p[1]);
                boolean isLocked = "L".equals(p[2]);
                String name = p[5];
                if (tier > 0 && !name.contains("+" + tier)) {
                    name = name + " (+" + tier + ")";
                }
                OrangeRarity.EvalResult eval = isOrange
                        ? OrangeRarity.evaluate(p[5], lv, tier, clazz, rawStats)
                        : OrangeRarity.evaluate(p[5], lv, tier, clazz, "");
                ItemDetail d = new ItemDetail();
                d.isBag = isBag;
                d.isOrange = isOrange;
                d.isLocked = isLocked;
                d.level = lv;
                d.tier = tier;
                d.clazz = clazz;
                d.slot = slot;
                d.name = name;
                d.statsText = isOrange ? eval.statsDisplay : "—";
                d.rarityText = isOrange ? eval.rarityDisplay : "—";
                d.classText = className(clazz);
                d.roleText = eval.roleDisplay;
                d.roleCode = eval.roleCode;
                d.source = isBag ? "Hành trang" : "Rương";
                d.color = isOrange ? "Cam" : "Tím";
                d.lockText = isLocked ? "Khóa" : "Không khóa";
                list.add(d);
            }
            return list;
        }

        public boolean matches(int sourceMode, int lockMode, int colorMode) {
            if (sourceMode == 1 && !isBag) return false;
            if (sourceMode == 2 && isBag) return false;
            if (lockMode == 1 && isLocked) return false;
            if (lockMode == 2 && !isLocked) return false;
            if (colorMode == 1 && !isOrange) return false;
            if (colorMode == 2 && isOrange) return false;
            return true;
        }

        public boolean matchesType(int typeMode) {
            if (typeMode <= 0) return true;
            String f = OrangeRarity.fold(name);
            switch (typeMode) {
                case 1: return f.startsWith("ao ") || f.contains(" ao ");
                case 2: return f.startsWith("quan ") || f.contains(" quan ");
                case 3: return f.startsWith("vay ") || f.contains(" vay ");
                case 4: return f.startsWith("mu ") || f.contains(" mu ") || f.startsWith("non ") || f.contains(" non ");
                case 5: return f.startsWith("gang ") || f.contains(" gang ");
                case 6: return f.startsWith("giay ") || f.contains(" giay ");
                case 7: return f.startsWith("nhan ") || f.contains(" nhan ");
                case 8: return f.startsWith("day ") || f.contains("day chuyen");
                case 9:
                    if (slot >= 8 && slot <= 11) return true;
                    return f.startsWith("kiem ") || f.startsWith("dao ") || f.startsWith("sung ")
                            || f.startsWith("gay ") || f.startsWith("cung ") || f.startsWith("chuy ")
                            || f.startsWith("song ") || f.startsWith("phi tieu");
                default: return true;
            }
        }

        public boolean matchesClass(int classMode) {
            if (classMode <= 0) return true;
            if (classMode >= 1 && classMode <= 4) return clazz == (classMode - 1);
            if (classMode == 5) return clazz < 0 || clazz > 3;
            return true;
        }

        public boolean matchesRole(int roleMode) {
            return roleMode <= 0 || roleCode == roleMode;
        }

        public boolean matchesLevel(String filter) {
            if (filter == null || filter.isEmpty() || "Tất cả".equals(filter)) return true;
            if (filter.startsWith(">=")) {
                int min = tryInt(filter.substring(2).trim(), -1);
                return min >= 0 && level >= min;
            }
            if (filter.startsWith("Đúng ")) {
                int eq = tryInt(filter.substring(5).trim(), -1);
                return eq >= 0 && level == eq;
            }
            if (filter.startsWith("5x")) return level >= 50 && level <= 59;
            if (filter.startsWith("6x")) return level >= 60 && level <= 69;
            if (filter.startsWith("7x")) return level >= 70 && level <= 79;
            if (filter.startsWith("8x")) return level >= 80 && level <= 89;
            if (filter.startsWith("9x")) return level >= 90 && level <= 99;
            if (filter.startsWith("10x+")) return level >= 100;
            int exact = tryInt(filter.trim(), -1);
            if (exact >= 0) return level == exact;
            return true;
        }

        public boolean matchesQuery(String query) {
            if (query == null || query.trim().isEmpty()) return true;
            String q = OrangeRarity.fold(query.trim());
            return OrangeRarity.fold(name).contains(q) || String.valueOf(level).equals(q);
        }
    }

    private RmsStatsReader() {
    }

    public static int todayUtc7(long nowMs) {
        ZonedDateTime dt = Instant.ofEpochMilli(nowMs).atOffset(UTC_PLUS_7).toZonedDateTime();
        return dt.getYear() * 10000 + dt.getMonthValue() * 100 + dt.getDayOfMonth();
    }

    public static String cacheKey(int tab, String character) {
        return tab + "|" + (character == null ? "" : character);
    }

    private static DocumentBuilder secureBuilder() throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        try {
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
            dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        } catch (Exception ignored) {
        }
        dbf.setExpandEntityReferences(false);
        return dbf.newDocumentBuilder();
    }

    public static String readRmsPayload(File file, String expectedKey) throws IOException {
        if (!file.isFile() || file.length() > 131072L) {
            throw new IOException("Invalid RMS file size");
        }
        try (DataInputStream dis = new DataInputStream(new FileInputStream(file))) {
            int nameLen = dis.readUnsignedShort();
            if (nameLen < 0 || nameLen > 65536) throw new IOException("Invalid store name length");
            byte[] nameBytes = new byte[nameLen];
            dis.readFully(nameBytes);
            String storeName = new String(nameBytes, StandardCharsets.UTF_8);
            if (!storeName.endsWith(expectedKey)) {
                throw new IOException("Unexpected RMS store: " + storeName);
            }
            // MicroEmulator header: version:int, lastModified:long, nextRecordId:int (16 bytes)
            byte[] hdr = new byte[16];
            dis.readFully(hdr);
            while (dis.available() > 0) {
                int id;
                int count;
                try {
                    id = dis.readInt();
                    count = dis.readInt();
                } catch (EOFException eof) {
                    break;
                }
                if (count < 0 || count > 65536) throw new IOException("Invalid record length");
                byte[] payload = new byte[count];
                dis.readFully(payload);
                if (id == 1) {
                    return new String(payload, StandardCharsets.UTF_8);
                }
            }
            throw new IOException("Record #1 not found");
        }
    }

    private static String childText(Element root, String tag) {
        NodeList list = root.getElementsByTagName(tag);
        if (list.getLength() == 0) return "";
        String t = list.item(0).getTextContent();
        return t == null ? "" : t;
    }

    private static Long parseLongOrNull(String s) {
        if (s == null || s.trim().isEmpty()) return null;
        try {
            long v = Long.parseLong(s.trim());
            return v >= 0 ? Long.valueOf(v) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer parseIntOrNull(String s) {
        if (s == null || s.trim().isEmpty()) return null;
        try {
            int v = Integer.parseInt(s.trim());
            return v >= 0 ? Integer.valueOf(v) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int tryInt(String s, int def) {
        if (s == null) return def;
        try {
            int v = Integer.parseInt(s.trim());
            return v >= 0 ? v : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static int trySignedInt(String s, int def) {
        if (s == null) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public static RmsStats parseStatsXml(String xml, long nowMs, boolean forceLastOnline) {
        if (xml == null || xml.length() > 65536) return null;
        try {
            Document doc = secureBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            Element root = doc.getDocumentElement();
            if (root == null || !"Stats".equals(root.getTagName()) || !"1".equals(root.getAttribute("version"))) {
                return null;
            }
            long observed = Long.parseLong(root.getAttribute("observed"));
            if (observed > nowMs + 5000L) return null;
            String rawState = childText(root, "State");
            if (forceLastOnline && !"ONLINE".equals(rawState)) return null;

            RmsStats st = new RmsStats();
            st.observedMs = observed;
            st.account = childText(root, "Account");
            st.character = childText(root, "Character");
            st.state = forceLastOnline ? "STALE" : ((nowMs - observed > 130000L) ? "STALE" : rawState);

            if (forceLastOnline || "ONLINE".equals(st.state)) {
                st.level = parseLongOrNull(childText(root, "Level"));
                st.gold = parseLongOrNull(childText(root, "Gold"));
                st.gems = parseLongOrNull(childText(root, "Gems"));
                st.giftGems = parseLongOrNull(childText(root, "GiftGems"));
                st.pbToday = parseIntOrNull(childText(root, "PbToday"));
                st.k2Today = parseIntOrNull(childText(root, "K2Today"));
                st.countDay = parseIntOrNull(childText(root, "CountDay"));
                st.bagOL = parseIntOrNull(childText(root, "BagOL"));
                st.bagOF = parseIntOrNull(childText(root, "BagOF"));
                st.bagPL = parseIntOrNull(childText(root, "BagPL"));
                st.bagPF = parseIntOrNull(childText(root, "BagPF"));
                st.chestOL = parseIntOrNull(childText(root, "ChestOL"));
                st.chestOF = parseIntOrNull(childText(root, "ChestOF"));
                st.chestPL = parseIntOrNull(childText(root, "ChestPL"));
                st.chestPF = parseIntOrNull(childText(root, "ChestPF"));
                st.itemList = childText(root, "ItemList");
                st.charClass = childText(root, "CharClass");
            }
            return st;
        } catch (Exception e) {
            return null;
        }
    }

    public static List<DailyCountEntry> parseDailyCounts(String text, long nowMs) {
        List<DailyCountEntry> list = new ArrayList<DailyCountEntry>();
        if (text == null || text.isEmpty()) return list;
        int today = todayUtc7(nowMs);
        for (String raw : text.split("[\\r\\n]+")) {
            if (raw.isEmpty()) continue;
            String[] p = raw.split("\\|", -1);
            if (p.length != 5) continue;
            Integer day = parseIntOrNull(p[2]);
            Integer pb = parseIntOrNull(p[3]);
            Integer k2 = parseIntOrNull(p[4]);
            if (day == null || pb == null || k2 == null) continue;
            boolean isToday = day.intValue() == today;
            DailyCountEntry e = new DailyCountEntry();
            e.character = p[0];
            e.server = p[1];
            e.day = day.intValue();
            e.pb = isToday ? pb.intValue() : 0;
            e.k2 = isToday ? k2.intValue() : 0;
            e.isToday = isToday;
            list.add(e);
        }
        return list;
    }

    private static void collectMatchingFiles(File dir, String suffix, List<File> out) {
        if (!dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                collectMatchingFiles(f, suffix, out);
            } else if (f.getName().endsWith(suffix)) {
                out.add(f);
            }
        }
    }

    private static Map<Integer, File> findTabDirs(File baseDir) {
        Map<Integer, File> map = new TreeMap<Integer, File>();
        File dataDir = new File(baseDir, "data");
        if (!dataDir.isDirectory()) return map;
        File[] dirs = dataDir.listFiles();
        if (dirs == null) return map;
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            String name = d.getName();
            if (!name.startsWith("tab_")) continue;
            try {
                int tab = Integer.parseInt(name.substring(4));
                if (tab >= 1) map.put(tab, d);
            } catch (NumberFormatException ignored) {
            }
        }
        return map;
    }

    public static Map<Integer, RmsStats> readProfiles(File baseDir, long nowMs, boolean lastOnline) {
        Map<Integer, RmsStats> rows = new TreeMap<Integer, RmsStats>();
        for (Map.Entry<Integer, File> e : findTabDirs(baseDir).entrySet()) {
            File rmsDir = new File(e.getValue(), ".microemulator");
            List<File> files = new ArrayList<File>();
            collectMatchingFiles(rmsDir, STATS_KEY + ".rs", files);
            RmsStats best = null;
            for (File f : files) {
                try {
                    RmsStats cur = parseStatsXml(readRmsPayload(f, STATS_KEY), nowMs, lastOnline);
                    if (cur != null && (best == null || cur.observedMs > best.observedMs)) {
                        best = cur;
                    }
                } catch (IOException ignored) {
                }
            }
            if (!lastOnline || best != null) {
                rows.put(e.getKey(), best);
            }
        }
        return rows;
    }

    public static Map<Integer, List<DailyCountEntry>> readDailyCounts(File baseDir, long nowMs) {
        Map<Integer, List<DailyCountEntry>> rows = new TreeMap<Integer, List<DailyCountEntry>>();
        for (Map.Entry<Integer, File> e : findTabDirs(baseDir).entrySet()) {
            File rmsDir = new File(e.getValue(), ".microemulator");
            List<File> files = new ArrayList<File>();
            collectMatchingFiles(rmsDir, DAILY_KEY + ".rs", files);
            Map<String, DailyCountEntry> merged = new HashMap<String, DailyCountEntry>();
            for (File f : files) {
                try {
                    for (DailyCountEntry entry : parseDailyCounts(readRmsPayload(f, DAILY_KEY), nowMs)) {
                        String k = entry.character + "|" + entry.server;
                        DailyCountEntry prev = merged.get(k);
                        if (prev == null || entry.day > prev.day) {
                            merged.put(k, entry);
                        }
                    }
                } catch (IOException ignored) {
                }
            }
            List<DailyCountEntry> list = new ArrayList<DailyCountEntry>(merged.values());
            Collections.sort(list, new Comparator<DailyCountEntry>() {
                @Override
                public int compare(DailyCountEntry a, DailyCountEntry b) {
                    return a.character.compareToIgnoreCase(b.character);
                }
            });
            rows.put(e.getKey(), list);
        }
        return rows;
    }

    public static boolean hasItemData(
            Integer bagOL, Integer bagOF, Integer bagPL, Integer bagPF,
            Integer chestOL, Integer chestOF, Integer chestPL, Integer chestPF) {
        return bagOL != null || bagOF != null || bagPL != null || bagPF != null
                || chestOL != null || chestOF != null || chestPL != null || chestPF != null;
    }

    /**
     * Returns int[2] {orange, purple} or null if no item counts are present.
     */
    public static int[] computeItemCounts(
            Integer bagOL, Integer bagOF, Integer bagPL, Integer bagPF,
            Integer chestOL, Integer chestOF, Integer chestPL, Integer chestPF,
            int sourceMode, int lockMode) {
        if (!hasItemData(bagOL, bagOF, bagPL, bagPF, chestOL, chestOF, chestPL, chestPF)) {
            return null;
        }
        int o = 0, p = 0;
        if (sourceMode == 0 || sourceMode == 1) {
            if (lockMode == 0 || lockMode == 2) {
                o += bagOL != null ? bagOL : 0;
                p += bagPL != null ? bagPL : 0;
            }
            if (lockMode == 0 || lockMode == 1) {
                o += bagOF != null ? bagOF : 0;
                p += bagPF != null ? bagPF : 0;
            }
        }
        if (sourceMode == 0 || sourceMode == 2) {
            if (lockMode == 0 || lockMode == 2) {
                o += chestOL != null ? chestOL : 0;
                p += chestPL != null ? chestPL : 0;
            }
            if (lockMode == 0 || lockMode == 1) {
                o += chestOF != null ? chestOF : 0;
                p += chestPF != null ? chestPF : 0;
            }
        }
        return new int[]{o, p};
    }

    public static Map<String, CachedCharStats> loadLastStatsCache(File file) {
        Map<String, CachedCharStats> map = new LinkedHashMap<String, CachedCharStats>();
        if (!file.isFile()) return map;
        try {
            Document doc = secureBuilder().parse(file);
            Element root = doc.getDocumentElement();
            if (root == null || !"LastStats".equals(root.getTagName())) return map;
            NodeList children = root.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node n = children.item(i);
                if (!(n instanceof Element)) continue;
                Element el = (Element) n;
                if (!"Char".equals(el.getTagName())) continue;
                Integer tab = parseIntOrNull(el.getAttribute("tab"));
                String ch = el.getAttribute("character");
                if (tab == null || tab < 1 || ch == null || ch.isEmpty()) continue;
                CachedCharStats item = new CachedCharStats();
                item.tab = tab;
                item.account = el.getAttribute("account");
                item.character = ch;
                item.charClass = el.getAttribute("cls");
                item.level = parseLongOrNull(el.getAttribute("level"));
                item.gold = parseLongOrNull(el.getAttribute("gold"));
                item.gems = parseLongOrNull(el.getAttribute("gems"));
                item.giftGems = parseLongOrNull(el.getAttribute("gg"));
                item.pb = parseIntOrNull(el.getAttribute("pb"));
                item.k2 = parseIntOrNull(el.getAttribute("k2"));
                item.countDay = parseIntOrNull(el.getAttribute("day"));
                item.bagOL = parseIntOrNull(el.getAttribute("bol"));
                item.bagOF = parseIntOrNull(el.getAttribute("bof"));
                item.bagPL = parseIntOrNull(el.getAttribute("bpl"));
                item.bagPF = parseIntOrNull(el.getAttribute("bpf"));
                item.chestOL = parseIntOrNull(el.getAttribute("col"));
                item.chestOF = parseIntOrNull(el.getAttribute("cof"));
                item.chestPL = parseIntOrNull(el.getAttribute("cpl"));
                item.chestPF = parseIntOrNull(el.getAttribute("cpf"));
                Long seen = parseLongOrNull(el.getAttribute("seen"));
                if (seen != null) item.lastSeenMs = seen;
                NodeList itemsNodes = el.getElementsByTagName("Items");
                if (itemsNodes.getLength() > 0) {
                    item.itemList = itemsNodes.item(0).getTextContent();
                }
                map.put(cacheKey(tab, ch), item);
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    public static void saveLastStatsCache(File file, Map<String, CachedCharStats> map) {
        try {
            Document doc = secureBuilder().newDocument();
            Element root = doc.createElement("LastStats");
            doc.appendChild(root);
            List<CachedCharStats> values = new ArrayList<CachedCharStats>(map.values());
            Collections.sort(values, new Comparator<CachedCharStats>() {
                @Override
                public int compare(CachedCharStats a, CachedCharStats b) {
                    int c = Integer.compare(a.tab, b.tab);
                    return c != 0 ? c : a.character.compareToIgnoreCase(b.character);
                }
            });
            for (CachedCharStats item : values) {
                Element el = doc.createElement("Char");
                el.setAttribute("tab", String.valueOf(item.tab));
                el.setAttribute("account", item.account == null ? "" : item.account);
                el.setAttribute("character", item.character == null ? "" : item.character);
                if (item.charClass != null && !item.charClass.isEmpty()) el.setAttribute("cls", item.charClass);
                if (item.level != null) el.setAttribute("level", String.valueOf(item.level));
                if (item.gold != null) el.setAttribute("gold", String.valueOf(item.gold));
                if (item.gems != null) el.setAttribute("gems", String.valueOf(item.gems));
                if (item.giftGems != null) el.setAttribute("gg", String.valueOf(item.giftGems));
                if (item.pb != null) el.setAttribute("pb", String.valueOf(item.pb));
                if (item.k2 != null) el.setAttribute("k2", String.valueOf(item.k2));
                if (item.countDay != null) el.setAttribute("day", String.valueOf(item.countDay));
                if (item.bagOL != null) el.setAttribute("bol", String.valueOf(item.bagOL));
                if (item.bagOF != null) el.setAttribute("bof", String.valueOf(item.bagOF));
                if (item.bagPL != null) el.setAttribute("bpl", String.valueOf(item.bagPL));
                if (item.bagPF != null) el.setAttribute("bpf", String.valueOf(item.bagPF));
                if (item.chestOL != null) el.setAttribute("col", String.valueOf(item.chestOL));
                if (item.chestOF != null) el.setAttribute("cof", String.valueOf(item.chestOF));
                if (item.chestPL != null) el.setAttribute("cpl", String.valueOf(item.chestPL));
                if (item.chestPF != null) el.setAttribute("cpf", String.valueOf(item.chestPF));
                if (item.lastSeenMs > 0) el.setAttribute("seen", String.valueOf(item.lastSeenMs));
                if (item.itemList != null && !item.itemList.isEmpty()) {
                    Element itemsEl = doc.createElement("Items");
                    itemsEl.setTextContent(item.itemList);
                    el.appendChild(itemsEl);
                }
                root.appendChild(el);
            }
            QltkConfig.writeXmlAtomic(doc, file);
        } catch (Exception ignored) {
        }
    }

    public static String formatViNumber(Long value) {
        if (value == null) return "—";
        String s = String.format(Locale.US, "%,d", value.longValue());
        return s.replace(',', '.');
    }
}
