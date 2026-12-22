package qltkcloud.hub;

import java.io.File;

/**
 * Entry point for qltk-hub.jar.
 * Usage:
 *   java -jar qltk-hub.jar --port 8080 --web-pass <ADMIN_PASS> --agent-key <SHARED_AGENT_KEY>
 */
public final class HubMain {

    public static void main(String[] args) throws Exception {
        String host = envOr("QLTK_HUB_HOST", "0.0.0.0");
        int port = Integer.parseInt(envOr("QLTK_HUB_PORT", "8080"));
        String webPass = envOr("QLTK_HUB_PASS", "");
        String agentKey = envOr("QLTK_AGENT_KEY", "");
        File webOverride = null;

        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if ("--host".equals(a) && i + 1 < args.length) host = args[++i];
            else if ("--port".equals(a) && i + 1 < args.length) port = Integer.parseInt(args[++i]);
            else if ("--web-pass".equals(a) && i + 1 < args.length) webPass = args[++i];
            else if ("--agent-key".equals(a) && i + 1 < args.length) agentKey = args[++i];
            else if ("--web".equals(a) && i + 1 < args.length) webOverride = new File(args[++i]);
        }

        NodeRegistry registry = new NodeRegistry();
        final HubServer server = new HubServer(host, port, webOverride, webPass, agentKey, registry);
        int actualPort = server.start();

        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override public void run() { server.stop(); }
        }));

        System.out.println("===================================================");
        System.out.println("  QLTK CLOUD HUB — DANG CHAY!");
        System.out.println("  Web URL:    http://localhost:" + actualPort);
        System.out.println("  Agent WSS:  ws://" + host + ":" + actualPort + "/ws/agent");
        System.out.println("  Web Auth:   " + (webPass.isEmpty() ? "TAT (chi dung local)" : "DA BAT MAT KHAU"));
        System.out.println("  Agent Key:  " + (agentKey.isEmpty() ? "TAT (nen dat khi len domain)" : "DA BAT KHOA BI MAT"));
        System.out.println("===================================================");

        Object lock = new Object();
        synchronized (lock) { lock.wait(); }
    }

    private static String envOr(String name, String def) {
        String v = System.getenv(name);
        return (v != null && !v.trim().isEmpty()) ? v.trim() : def;
    }
}
