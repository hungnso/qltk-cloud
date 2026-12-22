package qltkcloud.agent;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages MICRO_NST.jar tab child JVMs on one Node Agent machine (Ubuntu or Windows).
 */
public final class TabManager {

    public interface FrameListener {
        void onFrame(int tabId, int width, int height, int fpsTenths, boolean sleeping, byte[] jpeg);
    }

    public static final class ManagedTab {
        public final int tabId;
        public final String token;
        public final String jarPath;
        public final String jarName;
        public final String accountUser;
        public final int width;
        public final int height;
        public final boolean autoLogin;
        public final boolean multiData;
        public final Process process;

        private volatile Socket bridgeSocket;
        private DataOutputStream cmdOut;
        public volatile boolean connected;
        public volatile boolean sleeping;
        public volatile boolean ecoMode;
        public volatile boolean watched;
        public volatile int lastFrameW;
        public volatile int lastFrameH;
        public volatile byte[] latestJpeg;
        public volatile long lastFrameMs;
        public volatile int measuredFpsTenths;
        private int framesInWindow;
        private long windowStartMs = System.currentTimeMillis();

        ManagedTab(int tabId, String token, String jarPath, String accountUser, int width, int height,
                   boolean autoLogin, boolean multiData, boolean ecoMode, Process process) {
            this.tabId = tabId;
            this.token = token;
            this.jarPath = jarPath;
            this.jarName = new File(jarPath).getName();
            this.accountUser = accountUser == null ? "" : accountUser;
            this.width = width;
            this.height = height;
            this.autoLogin = autoLogin;
            this.multiData = multiData;
            this.ecoMode = ecoMode;
            this.process = process;
        }

        public boolean isAlive() {
            return process != null && process.isAlive();
        }

        public void setWatched(boolean w) {
            this.watched = w;
            syncStreamFps();
        }

        public void setEcoMode(boolean eco) {
            this.ecoMode = eco;
            syncStreamFps();
        }

        public void syncStreamFps() {
            if (!connected) return;
            if (!watched) {
                sendCommand("FPS 0");
            } else {
                sendCommand(ecoMode ? "FPS 2" : "FPS 16");
                sendCommand(ecoMode ? "QUALITY 0.62" : "QUALITY 0.80");
            }
        }

        synchronized void attachBridge(Socket s, DataOutputStream out) {
            this.bridgeSocket = s;
            this.cmdOut = out;
            this.connected = true;
            syncStreamFps();
        }

        synchronized void detachBridge() {
            this.connected = false;
            this.cmdOut = null;
            if (this.bridgeSocket != null) {
                try { this.bridgeSocket.close(); } catch (IOException ignored) {}
                this.bridgeSocket = null;
            }
        }

        public synchronized void sendCommand(String cmd) {
            if (cmdOut == null || !connected) return;
            try {
                byte[] b = cmd.getBytes(StandardCharsets.UTF_8);
                cmdOut.writeInt(b.length);
                cmdOut.write(b);
                cmdOut.flush();
            } catch (IOException ignored) {
            }
        }

        void recordFrame(int w, int h, byte[] jpeg) {
            long now = System.currentTimeMillis();
            this.lastFrameW = w;
            this.lastFrameH = h;
            this.latestJpeg = jpeg;
            this.lastFrameMs = now;
            framesInWindow++;
            long dt = now - windowStartMs;
            if (dt >= 1000L) {
                measuredFpsTenths = (int) Math.min(600, (framesInWindow * 10000L) / dt);
                framesInWindow = 0;
                windowStartMs = now;
            }
        }

        public Map<String, Object> toJsonMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("tab", tabId);
            m.put("running", isAlive());
            m.put("connected", connected);
            m.put("sleeping", sleeping);
            m.put("eco", ecoMode);
            m.put("watched", watched);
            m.put("jarName", jarName);
            m.put("jarPath", jarPath);
            m.put("account", accountUser);
            m.put("width", lastFrameW > 0 ? lastFrameW : width);
            m.put("height", lastFrameH > 0 ? lastFrameH : height);
            m.put("fps", (System.currentTimeMillis() - lastFrameMs > 2500L) ? 0.0 : (measuredFpsTenths / 10.0));
            return m;
        }
    }

    private final File baseDir;
    private final File agentJar;
    private final boolean hideDesktopWindows;
    private final ServerSocket bridgeServer;
    private final int bridgePort;
    private final SecureRandom rng = new SecureRandom();
    private final Map<Integer, ManagedTab> tabs = new TreeMap<Integer, ManagedTab>();
    private final List<FrameListener> frameListeners = new CopyOnWriteArrayList<FrameListener>();
    private volatile boolean closed;

    public TabManager(File baseDir, File agentJar, boolean hideDesktopWindows) throws IOException {
        this.baseDir = baseDir;
        this.agentJar = agentJar;
        this.hideDesktopWindows = hideDesktopWindows;
        this.bridgeServer = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        this.bridgePort = bridgeServer.getLocalPort();

        Thread t = new Thread(new Runnable() {
            @Override public void run() { acceptLoop(); }
        }, "QLTK-AgentBridgeAccept");
        t.setDaemon(true);
        t.start();
    }

    public File getBaseDir() {
        return baseDir;
    }

    public int getBridgePort() {
        return bridgePort;
    }

    public void addFrameListener(FrameListener l) {
        if (l != null) frameListeners.add(l);
    }

    public void removeFrameListener(FrameListener l) {
        frameListeners.remove(l);
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                final Socket s = bridgeServer.accept();
                Thread t = new Thread(new Runnable() {
                    @Override public void run() { handleBridgeConnection(s); }
                }, "QLTK-AgentBridgeConn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (closed) return;
            }
        }
    }

    private void handleBridgeConnection(Socket sock) {
        ManagedTab matched = null;
        try {
            sock.setTcpNoDelay(true);
            DataInputStream dis = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 65536));
            DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream(), 8192));

            byte hello = dis.readByte();
            if (hello != TabBootstrap.PKT_HELLO) { sock.close(); return; }
            int tabId = dis.readInt();
            int tokLen = dis.readInt();
            if (tokLen < 0 || tokLen > 256) { sock.close(); return; }
            byte[] tokBytes = new byte[tokLen];
            dis.readFully(tokBytes);
            String token = new String(tokBytes, StandardCharsets.UTF_8);

            synchronized (this) {
                ManagedTab candidate = tabs.get(tabId);
                if (candidate != null && candidate.token.equals(token)) matched = candidate;
            }
            if (matched == null) { sock.close(); return; }
            matched.attachBridge(sock, dos);

            while (!closed && matched.isAlive()) {
                byte pktType = dis.readByte();
                if (pktType == TabBootstrap.PKT_FRAME_JPEG || pktType == TabBootstrap.PKT_FRAME_PNG) {
                    int w = dis.readInt();
                    int h = dis.readInt();
                    int len = dis.readInt();
                    if (len <= 0 || len > 8 * 1024 * 1024) break;
                    byte[] data = new byte[len];
                    dis.readFully(data);
                    matched.recordFrame(w, h, data);
                    for (FrameListener fl : frameListeners) {
                        try { fl.onFrame(tabId, w, h, matched.measuredFpsTenths, matched.sleeping, data); }
                        catch (Throwable ignored) {}
                    }
                } else if (pktType == TabBootstrap.PKT_STATUS) {
                    int len = dis.readInt();
                    if (len < 0 || len > 65536) break;
                    byte[] b = new byte[len];
                    dis.readFully(b);
                    String st = new String(b, StandardCharsets.UTF_8);
                    if ("SLEEPING".equals(st)) matched.sleeping = true;
                    else if ("AWAKE".equals(st)) matched.sleeping = false;
                } else {
                    break;
                }
            }
        } catch (EOFException ignored) {
        } catch (IOException ignored) {
        } finally {
            if (matched != null) matched.detachBridge();
            try { sock.close(); } catch (IOException ignored) {}
        }
    }

    private String randomToken() {
        byte[] b = new byte[12];
        rng.nextBytes(b);
        StringBuilder sb = new StringBuilder(24);
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }

    public static String resolveJavaBinary(File baseDir) {
        String envJava = System.getenv("QLTK_JAVA");
        if (envJava != null && !envJava.trim().isEmpty() && new File(envJava.trim()).isFile()) {
            return envJava.trim();
        }
        boolean isWin = System.getProperty("os.name", "").toLowerCase().contains("win");
        String exeName = isWin ? "java.exe" : "java";
        File bundled = new File(baseDir, "jre" + File.separator + "bin" + File.separator + exeName);
        if (bundled.isFile()) return bundled.getAbsolutePath();
        if (!isWin) {
            for (String p : new String[]{
                "/usr/lib/jvm/java-8-openjdk-amd64/jre/bin/java",
                "/usr/lib/jvm/java-8-openjdk-amd64/bin/java",
                "/usr/lib/jvm/java-8-openjdk-arm64/jre/bin/java",
                "/usr/lib/jvm/java-8-openjdk-arm64/bin/java",
                "/usr/lib/jvm/temurin-8-jre-amd64/bin/java"
            }) {
                if (new File(p).isFile()) return p;
            }
        }
        String jh = System.getProperty("java.home");
        if (jh != null) {
            File cur = new File(jh, "bin" + File.separator + exeName);
            if (cur.isFile()) return cur.getAbsolutePath();
        }
        return exeName;
    }

    public static int detectJavaMajorVersion(String javaBinary) {
        try {
            ProcessBuilder pb = new ProcessBuilder(javaBinary, "-version");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    int q1 = line.indexOf('"');
                    int q2 = q1 >= 0 ? line.indexOf('"', q1 + 1) : -1;
                    if (q1 >= 0 && q2 > q1) {
                        String ver = line.substring(q1 + 1, q2);
                        if (ver.startsWith("1.")) {
                            String[] pts = ver.split("\\.");
                            if (pts.length >= 2) return Integer.parseInt(pts[1]);
                        } else {
                            String[] pts = ver.split("[.\\-_]");
                            if (pts.length >= 1) return Integer.parseInt(pts[0]);
                        }
                    }
                }
            }
            p.waitFor();
        } catch (Exception ignored) {
        }
        return 8;
    }

    public synchronized ManagedTab getTab(int tabId) {
        ManagedTab t = tabs.get(tabId);
        if (t != null && !t.isAlive()) {
            tabs.remove(tabId);
            return null;
        }
        return t;
    }

    public synchronized List<ManagedTab> listTabs() {
        List<Integer> dead = new ArrayList<Integer>();
        for (Map.Entry<Integer, ManagedTab> e : tabs.entrySet()) {
            if (!e.getValue().isAlive()) dead.add(e.getKey());
        }
        for (Integer k : dead) tabs.remove(k);
        return new ArrayList<ManagedTab>(tabs.values());
    }

    public List<Map<String, Object>> listAvailableJars() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        QltkConfig.Settings settings = QltkConfig.loadSettings(baseDir);
        List<File> dirs = new ArrayList<File>();
        dirs.add(baseDir);
        File jarsDir = new File(baseDir, "jars");
        if (jarsDir.isDirectory()) dirs.add(jarsDir);

        Map<String, File> unique = new LinkedHashMap<String, File>();
        if (settings.gamePath != null && !settings.gamePath.isEmpty()) {
            File cur = new File(settings.gamePath);
            if (cur.isFile()) unique.put(cur.getAbsolutePath(), cur);
        }
        for (File d : dirs) {
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                String n = f.getName().toLowerCase();
                if (!f.isFile() || !n.endsWith(".jar")) continue;
                if (n.equals("micro_nst.jar") || n.equals("qltk_ubuntu.jar") || n.equals("qltk_web.jar")
                        || n.equals("qltk-hub.jar") || n.equals("qltk-agent.jar")) continue;
                unique.put(f.getAbsolutePath(), f);
            }
        }
        for (File f : unique.values()) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("name", f.getName());
            m.put("path", f.getAbsolutePath());
            m.put("size", f.length());
            m.put("isDefault", f.getAbsolutePath().equalsIgnoreCase(settings.gamePath));
            out.add(m);
        }
        return out;
    }

    public synchronized String launchTab(
            int tabId, String jarOverride, Integer widthOverride, Integer heightOverride,
            Boolean forceAutoLogin, Boolean forceMultiData, boolean ecoMode) {

        if (tabId < 1 || tabId > 200) return "Số tab không hợp lệ (1..200).";
        if (getTab(tabId) != null) return "Tab " + tabId + " đang chạy.";

        QltkConfig.Settings settings = QltkConfig.loadSettings(baseDir);
        String emuPath = settings.emulatorPath;
        if (emuPath == null || !new File(emuPath).isFile()) {
            File localEmu = new File(baseDir, "MICRO_NST.jar");
            if (localEmu.isFile()) emuPath = localEmu.getAbsolutePath();
        }
        if (emuPath == null || !new File(emuPath).isFile()) {
            return "Không tìm thấy MICRO_NST.jar trong " + baseDir.getAbsolutePath();
        }

        String gamePath = (jarOverride != null && !jarOverride.trim().isEmpty()) ? jarOverride.trim() : settings.gamePath;
        if (gamePath != null && !new File(gamePath).isFile()) {
            File inJars = new File(new File(baseDir, "jars"), new File(gamePath).getName());
            File inBase = new File(baseDir, new File(gamePath).getName());
            if (inJars.isFile()) gamePath = inJars.getAbsolutePath();
            else if (inBase.isFile()) gamePath = inBase.getAbsolutePath();
        }
        if (gamePath == null || !new File(gamePath).isFile()) {
            return "Không tìm thấy file game .JAR trên máy này.";
        }

        int w = (widthOverride != null && widthOverride >= 120 && widthOverride <= 1280) ? widthOverride : settings.tabWidth;
        int h = (heightOverride != null && heightOverride >= 120 && heightOverride <= 1280) ? heightOverride : settings.tabHeight;
        boolean useMultiData = forceMultiData != null ? forceMultiData : settings.multiData;
        boolean useAutoLogin = forceAutoLogin != null ? forceAutoLogin : settings.autoLogin;

        if (useMultiData) {
            File tabDir = new File(new File(baseDir, "data"), "tab_" + tabId);
            if (!tabDir.exists()) tabDir.mkdirs();
        }

        List<QltkConfig.AccountEntry> accounts = QltkConfig.loadAccounts(baseDir);
        QltkConfig.AccountEntry acc = (tabId <= accounts.size()) ? accounts.get(tabId - 1) : null;

        Map<Integer, String> proxyMap = settings.parsedTabProxyMap();
        QltkConfig.ProxyEntry proxy = null;
        String proxyName = proxyMap.get(tabId);
        if (proxyName != null && !proxyName.isEmpty()) {
            proxy = QltkConfig.loadProxyByName(baseDir).get(proxyName);
        }

        String javaBin = resolveJavaBinary(baseDir);
        int javaMajor = detectJavaMajorVersion(javaBin);
        String token = randomToken();

        List<String> cmd = new ArrayList<String>();
        cmd.add(javaBin);
        cmd.add("-Xmx128m");
        cmd.add("-Xss512k");
        cmd.add("-XX:+UseSerialGC");
        cmd.add("-XX:TieredStopAtLevel=1");
        if (javaMajor <= 12) cmd.add("-Xverify:none");
        cmd.add("-Dfile.encoding=UTF-8");

        if (useMultiData) {
            File tabDir = new File(new File(baseDir, "data"), "tab_" + tabId);
            cmd.add("-Duser.home=" + tabDir.getAbsolutePath());
        }
        if (useAutoLogin && acc != null && acc.user != null && !acc.user.trim().isEmpty()) {
            cmd.add("-Dmer.user=" + acc.user.trim());
            cmd.add("-Dmer.pass=" + (acc.pass == null ? "" : acc.pass));
            cmd.add("-Dmer.autologin=1");
            if (acc.server != null && !acc.server.trim().isEmpty()) {
                cmd.add("-Dmer.server=" + acc.server.trim());
            }
        }
        if (settings.shouldAutoNstTab(tabId)) {
            cmd.add("-Dmer.autonst=1");
            cmd.add("-Dmer.nstdelay=" + settings.autoNstDelay);
        }
        if (proxy != null && proxy.host != null && !proxy.host.trim().isEmpty() && proxy.port > 0) {
            cmd.add("-Dmer.proxy.enabled=1");
            cmd.add("-Dmer.proxy.type=" + QltkConfig.ProxyEntry.normalizeType(proxy.type));
            cmd.add("-Dmer.proxy.host=" + proxy.host.trim());
            cmd.add("-Dmer.proxy.port=" + proxy.port);
            if (proxy.user != null && !proxy.user.trim().isEmpty()) {
                cmd.add("-Dmer.proxy.user=" + proxy.user.trim());
                cmd.add("-Dmer.proxy.pass=" + (proxy.pass == null ? "" : proxy.pass));
            }
        }

        cmd.add("-Dqltk.web.port=" + bridgePort);
        cmd.add("-Dqltk.web.tab=" + tabId);
        cmd.add("-Dqltk.web.token=" + token);
        cmd.add("-Dqltk.web.hideWindow=" + hideDesktopWindows);
        cmd.add("-cp");
        cmd.add(agentJar.getAbsolutePath() + File.pathSeparator + emuPath);
        cmd.add("qltkcloud.agent.TabBootstrap");
        cmd.add(gamePath);
        cmd.add("--resizableDevice");
        cmd.add(String.valueOf(w));
        cmd.add(String.valueOf(h));
        cmd.add("--logCallLocation");
        cmd.add("false");

        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(baseDir);
            pb.redirectErrorStream(true);
            final Process proc = pb.start();

            Thread drain = new Thread(new Runnable() {
                @Override public void run() {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                        while (br.readLine() != null) {}
                    } catch (IOException ignored) {}
                }
            }, "QLTK-AgentTabOut-" + tabId);
            drain.setDaemon(true);
            drain.start();

            final ManagedTab mt = new ManagedTab(
                    tabId, token, gamePath, acc != null ? acc.user : "",
                    w, h, useAutoLogin, useMultiData, ecoMode, proc);
            tabs.put(tabId, mt);

            Thread reaper = new Thread(new Runnable() {
                @Override public void run() {
                    try { proc.waitFor(); } catch (InterruptedException ignored) {}
                    synchronized (TabManager.this) {
                        if (tabs.get(tabId) == mt) tabs.remove(tabId);
                    }
                }
            }, "QLTK-AgentTabWait-" + tabId);
            reaper.setDaemon(true);
            reaper.start();
            return null;
        } catch (IOException e) {
            return "Không khởi chạy được Java (" + javaBin + "): " + e.getMessage();
        }
    }

    public synchronized void stopTab(int tabId) {
        final ManagedTab mt = tabs.remove(tabId);
        if (mt == null) return;
        mt.sendCommand("CLOSE");
        Thread killer = new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(700); } catch (InterruptedException ignored) {}
                if (mt.isAlive()) mt.process.destroy();
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
                if (mt.isAlive()) mt.process.destroyForcibly();
                mt.detachBridge();
            }
        }, "QLTK-AgentKill-" + tabId);
        killer.setDaemon(true);
        killer.start();
    }

    public synchronized String restartTab(int tabId) {
        ManagedTab cur = getTab(tabId);
        if (cur == null) return "Tab " + tabId + " chưa chạy.";
        String jar = cur.jarPath;
        int w = cur.width, h = cur.height;
        boolean al = cur.autoLogin, md = cur.multiData, eco = cur.ecoMode, watched = cur.watched;
        stopTab(tabId);
        try { Thread.sleep(400); } catch (InterruptedException ignored) {}
        String err = launchTab(tabId, jar, w, h, al, md, eco);
        if (err == null) {
            ManagedTab nw = getTab(tabId);
            if (nw != null) nw.setWatched(watched);
        }
        return err;
    }

    public synchronized void stopAll() {
        for (Integer id : new ArrayList<Integer>(tabs.keySet())) stopTab(id);
    }

    public synchronized void sendCommandToTabs(Collection<Integer> tabIds, String cmd) {
        List<ManagedTab> targets = new ArrayList<ManagedTab>();
        if (tabIds == null || tabIds.isEmpty()) targets.addAll(listTabs());
        else {
            for (Integer id : tabIds) {
                ManagedTab t = getTab(id);
                if (t != null) targets.add(t);
            }
        }
        for (ManagedTab t : targets) {
            if ("ECO_ON".equals(cmd)) t.setEcoMode(true);
            else if ("ECO_OFF".equals(cmd)) t.setEcoMode(false);
            else t.sendCommand(cmd);
        }
    }

    public void shutdown() {
        closed = true;
        stopAll();
        try { bridgeServer.close(); } catch (IOException ignored) {}
    }
}
