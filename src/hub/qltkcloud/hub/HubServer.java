package qltkcloud.hub;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import qltkcloud.common.Json;
import qltkcloud.common.WsCodec;

/**
 * Central QLTK Cloud Hub Server (HTTP/1.1 + RFC 6455 WebSocket).
 * Serves the multi-machine Web UI, authenticates browsers & agents,
 * proxies per-node API calls, aggregates multi-node stats/items, and streams live J2ME canvases.
 */
public final class HubServer {

    private final String host;
    private final int port;
    private final File externalWebDir;
    private final String webPassword;
    private final String agentKey;
    private final NodeRegistry registry;
    private final Set<String> validSessions = ConcurrentHashMap.newKeySet();
    private final SecureRandom rng = new SecureRandom();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private ServerSocket serverSocket;
    private volatile boolean running;

    public HubServer(String host, int port, File externalWebDir,
                     String webPassword, String agentKey, NodeRegistry registry) {
        this.host = host;
        this.port = port;
        this.externalWebDir = externalWebDir;
        this.webPassword = webPassword == null ? "" : webPassword.trim();
        this.agentKey = agentKey == null ? "" : agentKey.trim();
        this.registry = registry;
    }

    public int start() throws IOException {
        serverSocket = new ServerSocket(port, 128, InetAddress.getByName(host));
        running = true;
        Thread accept = new Thread(new Runnable() {
            @Override public void run() {
                while (running) {
                    try {
                        final Socket s = serverSocket.accept();
                        pool.submit(new Runnable() {
                            @Override public void run() { handleClient(s); }
                        });
                    } catch (IOException e) {
                        if (!running) return;
                    }
                }
            }
        }, "QLTK-HubAccept");
        accept.setDaemon(true);
        accept.start();
        return serverSocket.getLocalPort();
    }

    public void stop() {
        running = false;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) {}
        }
        for (NodeRegistry.AgentSession s : registry.listNodes()) {
            s.markOffline();
        }
        pool.shutdownNow();
    }

    private String issueSessionToken() {
        byte[] b = new byte[24];
        rng.nextBytes(b);
        String tok = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        validSessions.add(tok);
        return tok;
    }

    private boolean isBrowserAuthed(Map<String, String> headers, Map<String, String> query) {
        if (webPassword.isEmpty()) return true;
        String tok = headers.get("x-qltk-token");
        if (tok != null && validSessions.contains(tok)) return true;
        String qp = query.get("token");
        if (qp != null && validSessions.contains(qp)) return true;
        // Also allow direct password header for API automation
        String direct = headers.get("x-qltk-pass");
        return webPassword.equals(direct);
    }

    private void handleClient(Socket sock) {
        try {
            sock.setTcpNoDelay(true);
            BufferedInputStream in = new BufferedInputStream(sock.getInputStream(), 65536);
            BufferedOutputStream out = new BufferedOutputStream(sock.getOutputStream(), 65536);

            String reqLine = WsCodec.readHttpLine(in);
            if (reqLine == null || reqLine.isEmpty()) { sock.close(); return; }
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) { sock.close(); return; }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String target = parts[1];
            String path = target;
            String queryStr = "";
            int qIdx = target.indexOf('?');
            if (qIdx >= 0) {
                path = target.substring(0, qIdx);
                queryStr = target.substring(qIdx + 1);
            }
            Map<String, String> query = parseQuery(queryStr);

            Map<String, String> headers = new HashMap<String, String>();
            String hLine;
            while ((hLine = WsCodec.readHttpLine(in)) != null && !hLine.isEmpty()) {
                int colon = hLine.indexOf(':');
                if (colon > 0) {
                    headers.put(hLine.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            hLine.substring(colon + 1).trim());
                }
            }

            // WebSocket routes
            if ("websocket".equalsIgnoreCase(headers.get("upgrade"))) {
                if ("/ws/agent".equals(path)) {
                    handleAgentWs(sock, in, out, headers);
                    return;
                }
                if (path.startsWith("/ws/view/")) {
                    if (!isBrowserAuthed(headers, query)) {
                        sendText(out, 401, "text/plain", "Unauthorized");
                        sock.close();
                        return;
                    }
                    // /ws/view/{nodeId}/{tabId}
                    String rest = path.substring("/ws/view/".length());
                    int slash = rest.indexOf('/');
                    if (slash <= 0) {
                        sendText(out, 400, "text/plain", "Invalid viewer path");
                        sock.close();
                        return;
                    }
                    String nodeId = URLDecoder.decode(rest.substring(0, slash), "UTF-8");
                    int tabId = parseIntSafe(rest.substring(slash + 1), 0);
                    handleBrowserViewWs(sock, in, out, headers, nodeId, tabId);
                    return;
                }
            }

            // Read HTTP body
            int contentLen = parseIntSafe(headers.get("content-length"), 0);
            byte[] body = new byte[0];
            if (contentLen > 0) {
                if (contentLen > 64 * 1024 * 1024) {
                    sendJson(out, 413, Json.obj("ok", false, "error", "Payload quá lớn (>64MB)."));
                    sock.close();
                    return;
                }
                body = new byte[contentLen];
                WsCodec.readFully(in, body);
            }

            if (path.startsWith("/api/")) {
                handleApi(method, path, query, headers, body, out);
            } else {
                handleStatic(path, out);
            }
            out.flush();
            sock.close();
        } catch (Throwable ignored) {
            try { sock.close(); } catch (IOException e2) {}
        }
    }

    private void handleStatic(String path, OutputStream out) throws IOException {
        if ("/".equals(path) || path.isEmpty()) path = "/index.html";
        if (path.contains("..")) { sendText(out, 403, "text/plain", "Forbidden"); return; }
        String rel = path.startsWith("/") ? path.substring(1) : path;
        byte[] data = loadWebAsset(rel);
        if (data == null) { sendText(out, 404, "text/plain", "Not Found"); return; }
        String mime = "application/octet-stream";
        if (rel.endsWith(".html")) mime = "text/html; charset=utf-8";
        else if (rel.endsWith(".css")) mime = "text/css; charset=utf-8";
        else if (rel.endsWith(".js")) mime = "application/javascript; charset=utf-8";
        sendBytes(out, 200, mime, data);
    }

    private byte[] loadWebAsset(String rel) throws IOException {
        if (externalWebDir != null && externalWebDir.isDirectory()) {
            File f = new File(externalWebDir, rel);
            if (f.isFile() && f.getCanonicalPath().startsWith(externalWebDir.getCanonicalPath())) {
                try (FileInputStream fis = new FileInputStream(f)) {
                    return readAll(fis);
                }
            }
        }
        try (InputStream is = HubServer.class.getResourceAsStream("/web/" + rel)) {
            return is == null ? null : readAll(is);
        }
    }

    private void handleApi(String method, String path, Map<String, String> query,
                           Map<String, String> headers, byte[] body, OutputStream out) throws IOException {
        if ("GET".equals(method) && "/api/auth/status".equals(path)) {
            sendJson(out, 200, Json.obj(
                    "ok", true,
                    "requiresAuth", !webPassword.isEmpty(),
                    "authenticated", isBrowserAuthed(headers, query)
            ));
            return;
        }
        if ("POST".equals(method) && "/api/auth/login".equals(path)) {
            Map<String, Object> req = Json.parseObject(new String(body, StandardCharsets.UTF_8));
            String pw = Json.str(req, "password", "");
            if (webPassword.isEmpty() || webPassword.equals(pw)) {
                sendJson(out, 200, Json.obj("ok", true, "token", issueSessionToken()));
            } else {
                sendJson(out, 401, Json.obj("ok", false, "error", "Sai mật khẩu quản trị."));
            }
            return;
        }

        if (!isBrowserAuthed(headers, query)) {
            sendJson(out, 401, Json.obj("ok", false, "error", "Vui lòng đăng nhập."));
            return;
        }

        if ("GET".equals(method) && "/api/nodes".equals(path)) {
            List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
            for (NodeRegistry.AgentSession s : registry.listNodes()) list.add(s.toSummaryMap());
            sendJson(out, 200, Json.obj("ok", true, "nodes", list));
            return;
        }

        if ("GET".equals(method) && "/api/aggregate/stats".equals(path)) {
            sendJson(out, 200, aggregateAllNodeStats());
            return;
        }

        // Per-node proxy: /api/nodes/{nodeId}/{subpath...}
        if (path.startsWith("/api/nodes/")) {
            String rest = path.substring("/api/nodes/".length());
            int slash = rest.indexOf('/');
            if (slash <= 0) {
                sendJson(out, 400, Json.obj("ok", false, "error", "Thiếu endpoint node."));
                return;
            }
            String nodeId = URLDecoder.decode(rest.substring(0, slash), "UTF-8");
            String subPath = rest.substring(slash);
            NodeRegistry.AgentSession node = registry.getNode(nodeId);
            if (node == null) {
                sendJson(out, 404, Json.obj("ok", false, "error", "Không tìm thấy máy: " + nodeId));
                return;
            }
            Map<String, Object> jsonBody = null;
            String bodyB64 = null;
            long timeoutSec = 15;
            if ("/jars/upload".equals(subPath)) {
                bodyB64 = Base64.getEncoder().encodeToString(body);
                timeoutSec = 60;
            } else if (body.length > 0) {
                jsonBody = Json.parseObject(new String(body, StandardCharsets.UTF_8));
            }
            NodeRegistry.RpcResponse res = node.rpc(
                    registry.nextRpcId(), method, subPath, jsonBody, bodyB64, query.get("name"), timeoutSec);
            sendJson(out, res.status, res.body);
            return;
        }

        sendJson(out, 404, Json.obj("ok", false, "error", "Unknown Hub API: " + path));
    }

    private Map<String, Object> aggregateAllNodeStats() {
        List<NodeRegistry.AgentSession> onlineNodes = new ArrayList<NodeRegistry.AgentSession>();
        for (NodeRegistry.AgentSession n : registry.listNodes()) {
            if (n.online) onlineNodes.add(n);
        }
        List<Future<NodeRegistry.RpcResponse>> futures = new ArrayList<Future<NodeRegistry.RpcResponse>>();
        for (final NodeRegistry.AgentSession n : onlineNodes) {
            futures.add(pool.submit(new Callable<NodeRegistry.RpcResponse>() {
                @Override public NodeRegistry.RpcResponse call() {
                    return n.rpc(registry.nextRpcId(), "GET", "/stats", null, null, null, 12);
                }
            }));
        }

        List<Object> mergedRows = new ArrayList<Object>();
        List<Object> mergedItems = new ArrayList<Object>();
        int onlineTabsTotal = 0;

        for (Future<NodeRegistry.RpcResponse> f : futures) {
            try {
                NodeRegistry.RpcResponse r = f.get();
                if (r.status == 200 && r.body != null) {
                    onlineTabsTotal += Json.num(r.body, "onlineTabs", 0);
                    if (r.body.get("rows") instanceof List) mergedRows.addAll((List<?>) r.body.get("rows"));
                    if (r.body.get("items") instanceof List) mergedItems.addAll((List<?>) r.body.get("items"));
                }
            } catch (Exception ignored) {
            }
        }
        return Json.obj("ok", true, "onlineTabs", onlineTabsTotal, "rows", mergedRows, "items", mergedItems);
    }

    // ==================== WebSocket: Agent Connection ====================

    private void handleAgentWs(Socket sock, InputStream in, OutputStream out, Map<String, String> headers) throws Exception {
        if (!agentKey.isEmpty()) {
            String provided = headers.get("x-qltk-agent-key");
            if (!agentKey.equals(provided)) {
                sendText(out, 401, "text/plain", "Invalid Agent Key");
                sock.close();
                return;
            }
        }
        completeServerWsHandshake(out, headers.get("sec-websocket-key"));
        sock.setSoTimeout(45000);

        NodeRegistry.AgentSession session = null;
        try {
            while (running && !sock.isClosed()) {
                WsCodec.Frame frame = WsCodec.readFrame(in, 64 * 1024 * 1024);
                if (frame == null) break;
                if (frame.opcode == WsCodec.OP_CLOSE) break;
                if (frame.opcode == WsCodec.OP_PING) {
                    WsCodec.writeFrame(out, WsCodec.OP_PONG, frame.payload, false);
                    continue;
                }
                if (frame.opcode == WsCodec.OP_BINARY) {
                    if (session != null) session.onAgentBinaryFrame(frame.payload);
                    continue;
                }
                if (frame.opcode == WsCodec.OP_TEXT) {
                    Map<String, Object> msg = Json.parseObject(frame.text());
                    String type = Json.str(msg, "type", "");
                    if ("hello".equals(type)) {
                        if (!agentKey.isEmpty() && !agentKey.equals(Json.str(msg, "key", ""))) {
                            break;
                        }
                        String nodeId = Json.str(msg, "nodeId", "node-1");
                        String label = Json.str(msg, "label", nodeId);
                        session = registry.register(nodeId, label, sock, out, msg);
                        System.out.println("[Hub] Agent online: " + session.nodeId + " (" + session.label + " - " + session.os + ")");
                    } else if ("heartbeat".equals(type) && session != null) {
                        session.updateMetrics(msg);
                    } else if ("rpc_res".equals(type) && session != null) {
                        String id = Json.str(msg, "id", "");
                        int st = Json.num(msg, "status", 200);
                        @SuppressWarnings("unchecked")
                        Map<String, Object> b = msg.get("body") instanceof Map
                                ? (Map<String, Object>) msg.get("body")
                                : Json.obj("ok", st == 200);
                        session.completeRpc(id, st, b);
                    }
                }
            }
        } finally {
            if (session != null) {
                System.out.println("[Hub] Agent offline: " + session.nodeId);
                registry.disconnect(session);
            }
            try { sock.close(); } catch (IOException ignored) {}
        }
    }

    // ==================== WebSocket: Browser Viewer ====================

    private void handleBrowserViewWs(Socket sock, InputStream in, final OutputStream out,
                                     Map<String, String> headers, String nodeId, final int tabId) throws Exception {
        completeServerWsHandshake(out, headers.get("sec-websocket-key"));

        final Object writeLock = new Object();
        final NodeRegistry.BrowserFrameSink sink = new NodeRegistry.BrowserFrameSink() {
            @Override
            public void sendBrowserFrame(byte[] payload) {
                synchronized (writeLock) {
                    try { WsCodec.writeServerBinary(out, payload); }
                    catch (IOException ignored) {}
                }
            }
        };

        NodeRegistry.AgentSession node = registry.getNode(nodeId);
        if (node != null) node.addViewer(tabId, sink);

        try {
            while (running && !sock.isClosed()) {
                WsCodec.Frame frame = WsCodec.readFrame(in, 2 * 1024 * 1024);
                if (frame == null) break;
                if (frame.opcode == WsCodec.OP_CLOSE) break;
                if (frame.opcode == WsCodec.OP_PING) {
                    synchronized (writeLock) { WsCodec.writeFrame(out, WsCodec.OP_PONG, frame.payload, false); }
                    continue;
                }
                if (frame.opcode == WsCodec.OP_TEXT) {
                    NodeRegistry.AgentSession cur = registry.getNode(nodeId);
                    if (cur != null) {
                        if (cur != node) {
                            if (node != null) node.removeViewer(tabId, sink);
                            node = cur;
                            node.addViewer(tabId, sink);
                        }
                        cur.sendInput(tabId, Json.parseObject(frame.text()));
                    }
                }
            }
        } finally {
            if (node != null) node.removeViewer(tabId, sink);
            try { sock.close(); } catch (IOException ignored) {}
        }
    }

    private static void completeServerWsHandshake(OutputStream out, String clientKey) throws Exception {
        if (clientKey == null || clientKey.isEmpty()) throw new IOException("Missing Sec-WebSocket-Key");
        String accept = WsCodec.computeAcceptKey(clientKey);
        String hdr = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    // ==================== HTTP Helpers ====================

    private static void sendJson(OutputStream out, int status, Object obj) throws IOException {
        sendBytes(out, status, "application/json; charset=utf-8", Json.stringify(obj).getBytes(StandardCharsets.UTF_8));
    }

    private static void sendText(OutputStream out, int status, String mime, String text) throws IOException {
        sendBytes(out, status, mime + "; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(OutputStream out, int status, String mime, byte[] data) throws IOException {
        String reason = status == 200 ? "OK" : (status == 400 ? "Bad Request" : (status == 401 ? "Unauthorized" : (status == 404 ? "Not Found" : "Error")));
        String hdr = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + mime + "\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Cache-Control: no-cache\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) >= 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> map = new HashMap<String, String>();
        if (q == null || q.isEmpty()) return map;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            try {
                if (eq > 0) map.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"),
                        URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                else if (!pair.isEmpty()) map.put(URLDecoder.decode(pair, "UTF-8"), "");
            } catch (Exception ignored) {}
        }
        return map;
    }

    private static int parseIntSafe(String s, int def) {
        if (s == null) return def;
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }
}
