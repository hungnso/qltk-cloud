package qltkcloud.agent;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

public final class QltkConfig {

    public static final class Settings {
        public String emulatorPath = "";
        public String gamePath = "";
        public int tabWidth = 240;
        public int tabHeight = 320;
        public int maxTab = 3;
        public boolean multiData = true;
        public boolean autoLogin = false;
        public boolean autoNst = false;
        public String autoNstTabs = "";
        public int autoNstDelay = 10;
        public String tabProxyMap = "";

        public Map<Integer, String> parsedTabProxyMap() {
            Map<Integer, String> map = new TreeMap<Integer, String>();
            if (tabProxyMap == null || tabProxyMap.trim().isEmpty()) {
                return map;
            }
            for (String token : tabProxyMap.split(";")) {
                String t = token.trim();
                int eq = t.indexOf('=');
                if (eq <= 0 || eq >= t.length() - 1) continue;
                try {
                    int tab = Integer.parseInt(t.substring(0, eq).trim());
                    String name = t.substring(eq + 1).trim();
                    if (tab >= 1 && !name.isEmpty()) {
                        map.put(tab, name);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            return map;
        }

        public void setTabProxyMap(Map<Integer, String> map) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<Integer, String> e : new TreeMap<Integer, String>(map).entrySet()) {
                if (e.getKey() == null || e.getKey() < 1 || e.getValue() == null || e.getValue().trim().isEmpty()) {
                    continue;
                }
                if (sb.length() > 0) sb.append(';');
                sb.append(e.getKey()).append('=').append(e.getValue().trim());
            }
            this.tabProxyMap = sb.toString();
        }

        public boolean shouldAutoNstTab(int tab) {
            if (!autoNst) return false;
            if (autoNstTabs == null || autoNstTabs.trim().isEmpty()) return true;
            return parseTabSelection(autoNstTabs).contains(tab);
        }
    }

    public static final class AccountEntry {
        public final int tab;
        public String user;
        public String pass;
        public String server;

        public AccountEntry(int tab, String user, String pass, String server) {
            this.tab = tab;
            this.user = user == null ? "" : user;
            this.pass = pass == null ? "" : pass;
            this.server = server == null ? "" : server;
        }

        public String displayLabel() {
            String srv = (server == null || server.trim().isEmpty()) ? "" : ("  |  " + server.trim());
            return user + srv + "  (tab " + tab + ")";
        }

        @Override
        public String toString() {
            return displayLabel();
        }
    }

    public static final class ProxyEntry {
        public String name;
        public String type; // socks5 or http
        public String host;
        public int port;
        public String user;
        public String pass;

        public ProxyEntry(String name, String type, String host, int port, String user, String pass) {
            this.name = safe(name);
            this.type = normalizeType(type);
            this.host = safe(host);
            this.port = port;
            this.user = safe(user);
            this.pass = pass == null ? "" : pass;
        }

        public static String normalizeType(String raw) {
            if (raw != null && raw.trim().equalsIgnoreCase("http")) {
                return "http";
            }
            return "socks5";
        }
    }

    public static final class TabLayout {
        public int width = 240;
        public int height = 320;
        public final Map<Integer, int[]> positions = new TreeMap<Integer, int[]>();
    }

    private QltkConfig() {
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String stripBom(String s) {
        if (s != null && !s.isEmpty() && s.charAt(0) == '\uFEFF') {
            return s.substring(1);
        }
        return s;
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

    private static String childText(Element root, String tag, String defVal) {
        NodeList nodes = root.getElementsByTagName(tag);
        if (nodes.getLength() == 0) return defVal;
        String text = nodes.item(0).getTextContent();
        return text == null ? defVal : text.trim();
    }

    private static int parseInt(String s, int defVal, int minVal, int maxVal) {
        if (s == null) return defVal;
        try {
            int v = Integer.parseInt(s.trim());
            if (v < minVal) return minVal;
            if (v > maxVal) return maxVal;
            return v;
        } catch (NumberFormatException e) {
            return defVal;
        }
    }

    private static boolean parseBool(String s, boolean defVal) {
        if (s == null || s.trim().isEmpty()) return defVal;
        String t = s.trim().toLowerCase();
        if ("true".equals(t) || "1".equals(t)) return true;
        if ("false".equals(t) || "0".equals(t)) return false;
        return defVal;
    }

    /**
     * Rebases stale Windows paths (e.g. C:\Users\...\MICRO_NST.jar) to the local baseDir
     * when running on Linux or when the original path does not exist.
     */
    public static String resolveLocalPath(File baseDir, String rawPath, String fallbackFileName) {
        String p = rawPath == null ? "" : rawPath.trim();
        if (!p.isEmpty()) {
            File f = new File(p);
            if (f.isFile()) {
                return f.getAbsolutePath();
            }
            // Extract basename supporting both Windows '\' and Unix '/' separators
            int idx = Math.max(p.lastIndexOf('/'), p.lastIndexOf('\\'));
            String baseName = idx >= 0 ? p.substring(idx + 1) : p;
            if (!baseName.isEmpty()) {
                File local = new File(baseDir, baseName);
                if (local.isFile()) {
                    return local.getAbsolutePath();
                }
            }
        }
        if (fallbackFileName != null && !fallbackFileName.isEmpty()) {
            File fb = new File(baseDir, fallbackFileName);
            if (fb.isFile()) {
                return fb.getAbsolutePath();
            }
        }
        return p;
    }

    public static Settings loadSettings(File baseDir) {
        Settings s = new Settings();
        File file = new File(baseDir, "settings.xml");
        if (file.isFile()) {
            try {
                Document doc = secureBuilder().parse(file);
                Element root = doc.getDocumentElement();
                if (root != null) {
                    s.emulatorPath = childText(root, "EmulatorPath", "");
                    s.gamePath = childText(root, "GamePath", "");
                    s.tabWidth = parseInt(childText(root, "TabWidth", "240"), 240, 120, 1920);
                    s.tabHeight = parseInt(childText(root, "TabHeight", "320"), 320, 120, 1200);
                    s.maxTab = parseInt(childText(root, "MaxTab", "3"), 3, 1, 200);
                    s.multiData = parseBool(childText(root, "MultiData", "true"), true);
                    s.autoLogin = parseBool(childText(root, "AutoLogin", "false"), false);
                    s.autoNst = parseBool(childText(root, "AutoNst", "false"), false);
                    s.autoNstTabs = childText(root, "AutoNstTabs", "");
                    s.autoNstDelay = parseInt(childText(root, "AutoNstDelay", "10"), 10, 0, 600);
                    s.tabProxyMap = childText(root, "TabProxyMap", "");
                }
            } catch (Exception ignored) {
            }
        }
        s.emulatorPath = resolveLocalPath(baseDir, s.emulatorPath, "MICRO_NST.jar");
        s.gamePath = resolveLocalPath(baseDir, s.gamePath, null);
        if (s.gamePath.isEmpty() || !new File(s.gamePath).isFile()) {
            // Try finding first non-emulator game jar in baseDir
            File[] jars = baseDir.listFiles();
            if (jars != null) {
                for (File jf : jars) {
                    String n = jf.getName();
                    if (jf.isFile() && n.toLowerCase().endsWith(".jar")
                            && !n.equalsIgnoreCase("MICRO_NST.jar")
                            && !n.equalsIgnoreCase("QLTK_Ubuntu.jar")) {
                        s.gamePath = jf.getAbsolutePath();
                        break;
                    }
                }
            }
        }
        return s;
    }

    public static void saveSettings(File baseDir, Settings s) throws IOException {
        try {
            Document doc = secureBuilder().newDocument();
            Element root = doc.createElement("Settings");
            doc.appendChild(root);
            appendTag(doc, root, "EmulatorPath", s.emulatorPath == null ? "" : s.emulatorPath);
            appendTag(doc, root, "GamePath", s.gamePath == null ? "" : s.gamePath);
            appendTag(doc, root, "TabWidth", String.valueOf(s.tabWidth));
            appendTag(doc, root, "TabHeight", String.valueOf(s.tabHeight));
            appendTag(doc, root, "MaxTab", String.valueOf(s.maxTab));
            appendTag(doc, root, "MultiData", String.valueOf(s.multiData));
            appendTag(doc, root, "AutoLogin", String.valueOf(s.autoLogin));
            appendTag(doc, root, "AutoNst", String.valueOf(s.autoNst));
            appendTag(doc, root, "AutoNstTabs", s.autoNstTabs == null ? "" : s.autoNstTabs);
            appendTag(doc, root, "AutoNstDelay", String.valueOf(s.autoNstDelay));
            appendTag(doc, root, "TabProxyMap", s.tabProxyMap == null ? "" : s.tabProxyMap);
            writeXmlAtomic(doc, new File(baseDir, "settings.xml"));
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Cannot save settings.xml: " + e.getMessage(), e);
        }
    }

    private static void appendTag(Document doc, Element root, String name, String value) {
        Element el = doc.createElement(name);
        el.setTextContent(value == null ? "" : value);
        root.appendChild(el);
    }

    public static void writeXmlAtomic(Document doc, File target) throws Exception {
        TransformerFactory tf = TransformerFactory.newInstance();
        Transformer t = tf.newTransformer();
        t.setOutputProperty(OutputKeys.INDENT, "yes");
        t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
        t.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
        StringWriter sw = new StringWriter();
        t.transform(new DOMSource(doc), new StreamResult(sw));
        writeStringAtomic(target, sw.toString());
    }

    public static void writeStringAtomic(File target, String content) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8))) {
            bw.write(content);
        }
        if (target.exists() && !target.delete()) {
            // Fallback direct overwrite if atomic rename fails on locked filesystem
            try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(target), StandardCharsets.UTF_8))) {
                bw.write(content);
            }
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(target)) {
            try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(target), StandardCharsets.UTF_8))) {
                bw.write(content);
            }
            tmp.delete();
        }
    }

    private static List<String> readLines(File file) {
        List<String> lines = new ArrayList<String>();
        if (!file.isFile()) return lines;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            boolean first = true;
            while ((line = br.readLine()) != null) {
                if (first) {
                    line = stripBom(line);
                    first = false;
                }
                lines.add(line);
            }
        } catch (IOException ignored) {
        }
        return lines;
    }

    /**
     * Reads accounts.txt preserving 1-based line-to-tab identity (including blank lines).
     */
    public static List<AccountEntry> loadAccounts(File baseDir) {
        List<AccountEntry> list = new ArrayList<AccountEntry>();
        List<String> lines = readLines(new File(baseDir, "accounts.txt"));
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            String[] parts = raw.split("\\|", -1);
            String user = parts.length > 0 ? parts[0].trim() : "";
            String pass = parts.length > 1 ? parts[1] : "";
            String server = parts.length > 2 ? parts[2].trim() : "";
            list.add(new AccountEntry(i + 1, user, pass, server));
        }
        return list;
    }

    public static void saveAccounts(File baseDir, List<AccountEntry> accounts) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < accounts.size(); i++) {
            AccountEntry a = accounts.get(i);
            if (i > 0) sb.append('\n');
            sb.append(a.user == null ? "" : a.user.trim())
              .append('|')
              .append(a.pass == null ? "" : a.pass)
              .append('|')
              .append(a.server == null ? "" : a.server.trim());
        }
        writeStringAtomic(new File(baseDir, "accounts.txt"), sb.toString());
    }

    public static List<String> loadServers(File baseDir) {
        List<String> list = new ArrayList<String>();
        for (String line : readLines(new File(baseDir, "servers.txt"))) {
            String s = line.trim();
            if (!s.isEmpty()) list.add(s);
        }
        return list;
    }

    public static void saveServers(File baseDir, List<String> servers) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (String s : servers) {
            String t = s == null ? "" : s.trim();
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t);
        }
        writeStringAtomic(new File(baseDir, "servers.txt"), sb.toString());
    }

    public static List<ProxyEntry> loadProxies(File baseDir) {
        List<ProxyEntry> list = new ArrayList<ProxyEntry>();
        for (String raw : readLines(new File(baseDir, "proxies.txt"))) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            String[] p = line.split("\\|", -1);
            if (p.length < 4) continue;
            String name = p[0].trim();
            String type = ProxyEntry.normalizeType(p[1]);
            String host = p[2].trim();
            int port = parseInt(p[3], 0, 0, 65535);
            String user = p.length > 4 ? p[4].trim() : "";
            String pass = p.length > 5 ? p[5] : "";
            if (!name.isEmpty()) {
                list.add(new ProxyEntry(name, type, host, port, user, pass));
            }
        }
        return list;
    }

    public static Map<String, ProxyEntry> loadProxyByName(File baseDir) {
        Map<String, ProxyEntry> map = new LinkedHashMap<String, ProxyEntry>();
        for (ProxyEntry e : loadProxies(baseDir)) {
            map.put(e.name, e);
        }
        return map;
    }

    public static void saveProxies(File baseDir, List<ProxyEntry> proxies) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (ProxyEntry p : proxies) {
            if (p.name == null || p.name.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(p.name.trim()).append('|')
              .append(ProxyEntry.normalizeType(p.type)).append('|')
              .append(p.host == null ? "" : p.host.trim()).append('|')
              .append(p.port).append('|')
              .append(p.user == null ? "" : p.user.trim()).append('|')
              .append(p.pass == null ? "" : p.pass);
        }
        writeStringAtomic(new File(baseDir, "proxies.txt"), sb.toString());
    }

    public static TabLayout loadLayout(File baseDir) {
        TabLayout layout = new TabLayout();
        File file = new File(baseDir, "layout.xml");
        if (!file.isFile()) return layout;
        try {
            Document doc = secureBuilder().parse(file);
            Element root = doc.getDocumentElement();
            if (root != null && "Layout".equals(root.getTagName())) {
                layout.width = parseInt(root.getAttribute("W"), 240, 120, 1920);
                layout.height = parseInt(root.getAttribute("H"), 320, 120, 1200);
                NodeList children = root.getChildNodes();
                for (int i = 0; i < children.getLength(); i++) {
                    Node n = children.item(i);
                    if (!(n instanceof Element)) continue;
                    Element el = (Element) n;
                    if (!"Tab".equals(el.getTagName())) continue;
                    int no = parseInt(el.getAttribute("no"), 0, 0, 999);
                    int x = parseInt(el.getAttribute("x"), 0, -4000, 16000);
                    int y = parseInt(el.getAttribute("y"), 0, -4000, 16000);
                    if (no >= 1) {
                        layout.positions.put(no, new int[]{x, y});
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return layout;
    }

    public static void saveLayout(File baseDir, TabLayout layout) throws IOException {
        try {
            Document doc = secureBuilder().newDocument();
            Element root = doc.createElement("Layout");
            root.setAttribute("W", String.valueOf(layout.width));
            root.setAttribute("H", String.valueOf(layout.height));
            doc.appendChild(root);
            for (Map.Entry<Integer, int[]> e : layout.positions.entrySet()) {
                Element el = doc.createElement("Tab");
                el.setAttribute("no", String.valueOf(e.getKey()));
                el.setAttribute("x", String.valueOf(e.getValue()[0]));
                el.setAttribute("y", String.valueOf(e.getValue()[1]));
                root.appendChild(el);
            }
            writeXmlAtomic(doc, new File(baseDir, "layout.xml"));
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Cannot save layout.xml: " + e.getMessage(), e);
        }
    }

    /**
     * Parses tab specifications like "1 3 5", "1,2,4-6", "2;5".
     */
    public static Set<Integer> parseTabSelection(String spec) {
        if (spec == null || spec.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<Integer> result = new LinkedHashSet<Integer>();
        String[] parts = spec.trim().split("[,;\\s]+");
        for (String part : parts) {
            if (part.isEmpty()) continue;
            int dash = part.indexOf('-');
            if (dash > 0 && dash < part.length() - 1) {
                try {
                    int a = Integer.parseInt(part.substring(0, dash).trim());
                    int b = Integer.parseInt(part.substring(dash + 1).trim());
                    int lo = Math.max(1, Math.min(a, b));
                    int hi = Math.min(500, Math.max(a, b));
                    for (int k = lo; k <= hi; k++) result.add(k);
                } catch (NumberFormatException ignored) {
                }
            } else {
                try {
                    int v = Integer.parseInt(part.trim());
                    if (v >= 1 && v <= 500) result.add(v);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return result;
    }
}
