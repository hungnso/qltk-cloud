package qltkcloud.agent;

import java.io.File;
import qltkcloud.common.Protocol;

/**
 * Entry point for qltk-agent.jar running on Ubuntu (office) or Windows (home).
 * Usage:
 *   java -jar qltk-agent.jar --hub wss://qltk.yourdomain.com/ws/agent --node cong-ty --label "May Cong Ty (Ubuntu)" --key <SECRET> --dir /path/to/TOOL_QLTK
 */
public final class AgentMain {

    public static void main(String[] args) throws Exception {
        String hubUrl = envOr("QLTK_HUB_URL", "ws://127.0.0.1:8080/ws/agent");
        String agentKey = envOr("QLTK_AGENT_KEY", "");
        String nodeId = envOr("QLTK_NODE_ID", "");
        String label = envOr("QLTK_NODE_LABEL", "");
        File dirOverride = null;
        boolean hideWindows = true;

        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if ("--hub".equals(a) && i + 1 < args.length) hubUrl = args[++i];
            else if ("--key".equals(a) && i + 1 < args.length) agentKey = args[++i];
            else if ("--node".equals(a) && i + 1 < args.length) nodeId = args[++i];
            else if ("--label".equals(a) && i + 1 < args.length) label = args[++i];
            else if ("--dir".equals(a) && i + 1 < args.length) dirOverride = new File(args[++i]);
            else if ("--show-windows".equals(a)) hideWindows = false;
        }

        File selfJar = resolveSelfJar();
        File baseDir = resolveBaseDir(dirOverride, selfJar);
        String os = System.getProperty("os.name", "OS");
        boolean isLinux = os.toLowerCase().contains("linux");
        if (nodeId.isEmpty()) nodeId = isLinux ? "ubuntu-node" : "windows-node";
        nodeId = Protocol.sanitizeNodeId(nodeId);
        if (label.isEmpty()) label = nodeId + " (" + (isLinux ? "Ubuntu" : "Windows") + ")";

        final TabManager tm = new TabManager(baseDir, selfJar, hideWindows);
        LocalApiHandler handler = new LocalApiHandler(nodeId, label, baseDir, tm);
        final AgentClient client = new AgentClient(hubUrl, agentKey, nodeId, label, tm, handler);

        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override public void run() {
                client.stop();
                tm.shutdown();
            }
        }));

        System.out.println("===================================================");
        System.out.println("  QLTK CLOUD AGENT — DANG CHAY");
        System.out.println("  Node:     " + nodeId + " (" + label + ")");
        System.out.println("  Hub:      " + hubUrl);
        System.out.println("  Data Dir: " + baseDir.getAbsolutePath());
        System.out.println("  Windows:  " + (hideWindows ? "An ngoai man hinh" : "Hien thi truc tiep"));
        System.out.println("===================================================");

        client.runBlocking();
    }

    private static String envOr(String name, String def) {
        String v = System.getenv(name);
        return (v != null && !v.trim().isEmpty()) ? v.trim() : def;
    }

    private static File resolveSelfJar() {
        try {
            return new File(AgentMain.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getAbsoluteFile();
        } catch (Throwable e) {
            return new File("qltk-agent.jar").getAbsoluteFile();
        }
    }

    private static File resolveBaseDir(File override, File selfJar) {
        if (override != null && override.isDirectory()) return override.getAbsoluteFile();
        String envDir = System.getenv("QLTK_DIR");
        if (envDir != null && !envDir.trim().isEmpty()) {
            File f = new File(envDir.trim());
            if (f.isDirectory()) return f.getAbsoluteFile();
        }
        if (selfJar != null && selfJar.isFile() && selfJar.getParentFile() != null) {
            return selfJar.getParentFile().getAbsoluteFile();
        }
        return new File(".").getAbsoluteFile();
    }
}
