package qltkcloud.agent;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import qltkcloud.common.Json;
import qltkcloud.common.Protocol;
import qltkcloud.common.WsCodec;

/**
 * Outbound ws:// / wss:// WebSocket client connecting a machine (Ubuntu or Windows)
 * back to the central QLTK Hub through any NAT or corporate firewall.
 */
public final class AgentClient {

    private final String hubWsUrl;
    private final String agentKey;
    private final String nodeId;
    private final String nodeLabel;
    private final TabManager tabManager;
    private final LocalApiHandler apiHandler;
    private final ExecutorService rpcPool = Executors.newCachedThreadPool();
    private volatile boolean running = true;
    private volatile Socket currentSocket;
    private OutputStream currentOut;
    private final Object writeLock = new Object();

    public AgentClient(String hubWsUrl, String agentKey, String nodeId, String nodeLabel,
                       TabManager tabManager, LocalApiHandler apiHandler) {
        this.hubWsUrl = hubWsUrl;
        this.agentKey = agentKey == null ? "" : agentKey;
        this.nodeId = nodeId;
        this.nodeLabel = nodeLabel;
        this.tabManager = tabManager;
        this.apiHandler = apiHandler;

        tabManager.addFrameListener(new TabManager.FrameListener() {
            @Override
            public void onFrame(int tabId, int width, int height, int fpsTenths, boolean sleeping, byte[] jpeg) {
                sendBinaryQuiet(Protocol.encodeAgentCanvasFrame(tabId, width, height, fpsTenths, sleeping, jpeg));
            }
        });
    }

    public void startAsync() {
        Thread t = new Thread(new Runnable() {
            @Override public void run() { runReconnectLoop(); }
        }, "QLTK-AgentClient-" + nodeId);
        t.setDaemon(true);
        t.start();
    }

    public void runBlocking() {
        runReconnectLoop();
    }

    public void stop() {
        running = false;
        closeSocketQuiet();
        rpcPool.shutdownNow();
    }

    private void runReconnectLoop() {
        int backoffMs = 1500;
        while (running) {
            try {
                connectAndServe();
                backoffMs = 1500;
            } catch (Throwable t) {
                System.err.println("[Agent:" + nodeId + "] Mat ket noi Hub (" + t.getMessage() + "), thu lai sau " + (backoffMs / 1000.0) + "s...");
            } finally {
                closeSocketQuiet();
                // Pause streaming on all tabs while disconnected from Hub
                for (TabManager.ManagedTab mt : tabManager.listTabs()) {
                    mt.setWatched(false);
                }
            }
            if (!running) break;
            try { Thread.sleep(backoffMs); } catch (InterruptedException e) { break; }
            backoffMs = Math.min(10000, backoffMs + 1500);
        }
    }

    private void connectAndServe() throws Exception {
        URI uri = new URI(hubWsUrl);
        boolean tls = "wss".equalsIgnoreCase(uri.getScheme());
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : (tls ? 443 : 80);
        String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty()) ? "/ws/agent" : uri.getRawPath();
        if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) path += "?" + uri.getRawQuery();

        Socket sock;
        if (tls) {
            SSLSocket ssl = (SSLSocket) SSLSocketFactory.getDefault().createSocket(host, port);
            ssl.startHandshake();
            sock = ssl;
        } else {
            sock = new Socket(host, port);
        }
        sock.setTcpNoDelay(true);
        sock.setSoTimeout(45000);
        this.currentSocket = sock;

        BufferedInputStream in = new BufferedInputStream(sock.getInputStream(), 65536);
        BufferedOutputStream out = new BufferedOutputStream(sock.getOutputStream(), 65536);

        // RFC 6455 Client Handshake
        String wsKey = WsCodec.randomClientKey();
        String expectedAccept = WsCodec.computeAcceptKey(wsKey);
        String hostHeader = (port == 80 && !tls) || (port == 443 && tls) ? host : (host + ":" + port);
        StringBuilder req = new StringBuilder();
        req.append("GET ").append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(hostHeader).append("\r\n");
        req.append("Upgrade: websocket\r\n");
        req.append("Connection: Upgrade\r\n");
        req.append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n");
        req.append("Sec-WebSocket-Version: 13\r\n");
        if (!agentKey.isEmpty()) req.append("X-QLTK-Agent-Key: ").append(agentKey).append("\r\n");
        req.append("\r\n");
        out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();

        String statusLine = WsCodec.readHttpLine(in);
        if (statusLine == null || !statusLine.contains("101")) {
            throw new IOException("Handshake rejected: " + statusLine);
        }
        String acceptHeader = null;
        String hLine;
        while ((hLine = WsCodec.readHttpLine(in)) != null && !hLine.isEmpty()) {
            int colon = hLine.indexOf(':');
            if (colon > 0 && "sec-websocket-accept".equalsIgnoreCase(hLine.substring(0, colon).trim())) {
                acceptHeader = hLine.substring(colon + 1).trim();
            }
        }
        if (!expectedAccept.equals(acceptHeader)) {
            throw new IOException("Invalid Sec-WebSocket-Accept");
        }

        synchronized (writeLock) {
            this.currentOut = out;
        }

        // Send HELLO with node metadata
        Map<String, Object> hello = apiHandler.buildHeartbeatInfo();
        hello.put("type", "hello");
        hello.put("key", agentKey);
        sendText(Json.stringify(hello));
        System.out.println("[Agent:" + nodeId + "] Da ket noi Hub: " + hubWsUrl);

        // Periodic heartbeat thread
        final Socket sessionSock = sock;
        Thread hb = new Thread(new Runnable() {
            @Override public void run() {
                while (running && currentSocket == sessionSock && !sessionSock.isClosed()) {
                    try {
                        Thread.sleep(5000);
                        Map<String, Object> beat = apiHandler.buildHeartbeatInfo();
                        beat.put("type", "heartbeat");
                        sendText(Json.stringify(beat));
                    } catch (Throwable ignored) {
                        return;
                    }
                }
            }
        }, "QLTK-AgentHB-" + nodeId);
        hb.setDaemon(true);
        hb.start();

        // Read frames from Hub
        while (running && !sock.isClosed()) {
            WsCodec.Frame frame = WsCodec.readFrame(in, 64 * 1024 * 1024);
            if (frame == null) break;
            if (frame.opcode == WsCodec.OP_CLOSE) break;
            if (frame.opcode == WsCodec.OP_PING) {
                synchronized (writeLock) {
                    if (currentOut != null) WsCodec.writeFrame(currentOut, WsCodec.OP_PONG, frame.payload, true);
                }
                continue;
            }
            if (frame.opcode == WsCodec.OP_TEXT) {
                handleHubMessage(frame.text());
            }
        }
    }

    private void handleHubMessage(String text) {
        final Map<String, Object> msg = Json.parseObject(text);
        String type = Json.str(msg, "type", "");
        if ("rpc_req".equals(type)) {
            rpcPool.submit(new Runnable() {
                @Override public void run() {
                    String reqId = Json.str(msg, "id", "");
                    String method = Json.str(msg, "method", "GET");
                    String path = Json.str(msg, "path", "/");
                    String queryName = Json.str(msg, "queryName", "");
                    String bodyB64 = Json.str(msg, "bodyB64", "");
                    @SuppressWarnings("unchecked")
                    Map<String, Object> payload = msg.get("body") instanceof Map
                            ? (Map<String, Object>) msg.get("body")
                            : Json.obj();
                    LocalApiHandler.RpcResult res = apiHandler.handle(method, path, payload, bodyB64, queryName);
                    try {
                        sendText(Json.stringify(Json.obj(
                                "type", "rpc_res",
                                "id", reqId,
                                "status", res.status,
                                "body", res.body
                        )));
                    } catch (IOException ignored) {
                    }
                }
            });
        } else if ("watch".equals(type)) {
            int tabId = Json.num(msg, "tab", 0);
            boolean enabled = Json.bool(msg, "enabled", false);
            TabManager.ManagedTab mt = tabManager.getTab(tabId);
            if (mt != null) {
                mt.setWatched(enabled);
                if (enabled && mt.latestJpeg != null && mt.latestJpeg.length > 0) {
                    sendBinaryQuiet(Protocol.encodeAgentCanvasFrame(
                            tabId, mt.lastFrameW > 0 ? mt.lastFrameW : mt.width,
                            mt.lastFrameH > 0 ? mt.lastFrameH : mt.height,
                            mt.measuredFpsTenths, mt.sleeping, mt.latestJpeg));
                }
            }
        } else if ("input".equals(type)) {
            int tabId = Json.num(msg, "tab", 0);
            TabManager.ManagedTab mt = tabManager.getTab(tabId);
            if (mt == null) return;
            @SuppressWarnings("unchecked")
            Map<String, Object> p = msg.get("payload") instanceof Map ? (Map<String, Object>) msg.get("payload") : Json.obj();
            String kind = Json.str(p, "type", "");
            if ("mouse".equals(kind)) {
                String action = Json.str(p, "action", "DOWN").toUpperCase(Locale.ROOT);
                mt.sendCommand("MOUSE " + action + " " + Json.num(p, "x", 0) + " " + Json.num(p, "y", 0));
            } else if ("key".equals(kind)) {
                int vk = Json.num(p, "vk", 0);
                if (vk > 0) mt.sendCommand("KEY " + Json.num(p, "action", 2) + " " + vk);
            } else if ("cmd".equals(kind)) {
                String cmd = Json.str(p, "cmd", "").trim();
                if ("ECO_ON".equals(cmd)) mt.setEcoMode(true);
                else if ("ECO_OFF".equals(cmd)) mt.setEcoMode(false);
                else if (!cmd.isEmpty()) mt.sendCommand(cmd);
            }
        }
    }

    private void sendText(String text) throws IOException {
        synchronized (writeLock) {
            if (currentOut != null) WsCodec.writeClientText(currentOut, text);
        }
    }

    private void sendBinaryQuiet(byte[] data) {
        synchronized (writeLock) {
            if (currentOut == null) return;
            try {
                WsCodec.writeClientBinary(currentOut, data);
            } catch (IOException ignored) {
            }
        }
    }

    private void closeSocketQuiet() {
        synchronized (writeLock) {
            currentOut = null;
        }
        Socket s = currentSocket;
        currentSocket = null;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
    }
}
