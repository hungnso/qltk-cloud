package qltkcloud.hub;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import qltkcloud.common.Json;
import qltkcloud.common.Protocol;
import qltkcloud.common.WsCodec;

/**
 * Tracks all connected QLTK Node Agents (Ubuntu office, Windows home, VPSs),
 * handles RPC request/response multiplexing, and routes binary canvas frames to browser viewers.
 */
public final class NodeRegistry {

    public interface BrowserFrameSink {
        void sendBrowserFrame(byte[] browserBinaryPayload);
    }

    public static final class RpcResponse {
        public final int status;
        public final Map<String, Object> body;

        public RpcResponse(int status, Map<String, Object> body) {
            this.status = status;
            this.body = body;
        }
    }

    public static final class AgentSession {
        public final String nodeId;
        public volatile String label;
        public volatile String os = "Unknown";
        public volatile int runningTabs;
        public volatile double cpuPercent;
        public volatile double usedGb;
        public volatile double totalGb;
        public volatile double ramPercent;
        public volatile boolean online = true;
        public volatile long connectedAtMs = System.currentTimeMillis();
        public volatile long lastSeenMs = System.currentTimeMillis();

        private volatile Socket socket;
        private OutputStream out;
        private final Object writeLock = new Object();
        private final ConcurrentHashMap<String, CompletableFuture<RpcResponse>> pendingRpc =
                new ConcurrentHashMap<String, CompletableFuture<RpcResponse>>();
        private final ConcurrentHashMap<Integer, CopyOnWriteArrayList<BrowserFrameSink>> tabViewers =
                new ConcurrentHashMap<Integer, CopyOnWriteArrayList<BrowserFrameSink>>();
        private final ConcurrentHashMap<Integer, byte[]> lastBrowserFrames =
                new ConcurrentHashMap<Integer, byte[]>();

        AgentSession(String nodeId, String label, Socket socket, OutputStream out) {
            this.nodeId = nodeId;
            this.label = (label == null || label.trim().isEmpty()) ? nodeId : label.trim();
            this.socket = socket;
            this.out = out;
        }

        public void updateMetrics(Map<String, Object> m) {
            this.lastSeenMs = System.currentTimeMillis();
            if (m.containsKey("label")) this.label = Json.str(m, "label", this.label);
            if (m.containsKey("os")) this.os = Json.str(m, "os", this.os);
            if (m.containsKey("runningTabs")) this.runningTabs = Json.num(m, "runningTabs", this.runningTabs);
            this.cpuPercent = toDouble(m.get("cpuPercent"), this.cpuPercent);
            this.usedGb = toDouble(m.get("usedGb"), this.usedGb);
            this.totalGb = toDouble(m.get("totalGb"), this.totalGb);
            this.ramPercent = toDouble(m.get("ramPercent"), this.ramPercent);
        }

        private static double toDouble(Object o, double def) {
            return (o instanceof Number) ? ((Number) o).doubleValue() : def;
        }

        public void sendText(String json) throws IOException {
            synchronized (writeLock) {
                if (!online || out == null) throw new IOException("Node offline: " + nodeId);
                WsCodec.writeServerText(out, json);
            }
        }

        public RpcResponse rpc(String id, String method, String path, Map<String, Object> body,
                               String bodyB64, String queryName, long timeoutSec) {
            if (!online) {
                return new RpcResponse(503, Json.obj("ok", false, "error", "Máy " + label + " đang offline."));
            }
            CompletableFuture<RpcResponse> fut = new CompletableFuture<RpcResponse>();
            pendingRpc.put(id, fut);
            try {
                Map<String, Object> req = new LinkedHashMap<String, Object>();
                req.put("type", "rpc_req");
                req.put("id", id);
                req.put("method", method);
                req.put("path", path);
                if (body != null) req.put("body", body);
                if (bodyB64 != null && !bodyB64.isEmpty()) req.put("bodyB64", bodyB64);
                if (queryName != null && !queryName.isEmpty()) req.put("queryName", queryName);
                sendText(Json.stringify(req));
                return fut.get(timeoutSec, TimeUnit.SECONDS);
            } catch (Exception e) {
                return new RpcResponse(504, Json.obj("ok", false, "error", "Hết thời gian chờ máy " + label + ": " + e.getMessage()));
            } finally {
                pendingRpc.remove(id);
            }
        }

        public void completeRpc(String id, int status, Map<String, Object> body) {
            CompletableFuture<RpcResponse> fut = pendingRpc.remove(id);
            if (fut != null) fut.complete(new RpcResponse(status, body));
        }

        public void addViewer(int tabId, BrowserFrameSink sink) {
            CopyOnWriteArrayList<BrowserFrameSink> list = tabViewers.computeIfAbsent(
                    tabId, k -> new CopyOnWriteArrayList<BrowserFrameSink>());
            boolean first = list.isEmpty();
            list.add(sink);
            if (first && online) {
                try { sendText(Json.stringify(Json.obj("type", "watch", "tab", tabId, "enabled", true))); }
                catch (IOException ignored) {}
            }
            byte[] cached = lastBrowserFrames.get(tabId);
            if (cached != null) {
                try { sink.sendBrowserFrame(cached); } catch (Throwable ignored) {}
            }
        }

        public void removeViewer(int tabId, BrowserFrameSink sink) {
            CopyOnWriteArrayList<BrowserFrameSink> list = tabViewers.get(tabId);
            if (list == null) return;
            list.remove(sink);
            if (list.isEmpty() && online) {
                try { sendText(Json.stringify(Json.obj("type", "watch", "tab", tabId, "enabled", false))); }
                catch (IOException ignored) {}
            }
        }

        public void sendInput(int tabId, Map<String, Object> payload) {
            if (!online) return;
            try {
                sendText(Json.stringify(Json.obj("type", "input", "tab", tabId, "payload", payload)));
            } catch (IOException ignored) {
            }
        }

        public void onAgentBinaryFrame(byte[] payload) {
            if (payload == null || payload.length <= 18) return;
            if (payload[0] != Protocol.BIN_CANVAS_FRAME) return;
            ByteBuffer bb = ByteBuffer.wrap(payload);
            bb.get(); // kind
            int tabId = bb.getInt();
            int w = bb.getInt();
            int h = bb.getInt();
            int fpsTenths = bb.getInt();
            boolean sleeping = (bb.get() & 1) != 0;
            byte[] jpeg = new byte[payload.length - 18];
            bb.get(jpeg);

            byte[] browserFrame = Protocol.encodeBrowserCanvasFrame(w, h, fpsTenths, sleeping, jpeg);
            lastBrowserFrames.put(tabId, browserFrame);

            CopyOnWriteArrayList<BrowserFrameSink> list = tabViewers.get(tabId);
            if (list != null) {
                for (BrowserFrameSink sink : list) {
                    try { sink.sendBrowserFrame(browserFrame); } catch (Throwable ignored) {}
                }
            }
        }

        public void markOffline() {
            this.online = false;
            synchronized (writeLock) {
                this.out = null;
            }
            for (Map.Entry<String, CompletableFuture<RpcResponse>> e : pendingRpc.entrySet()) {
                e.getValue().complete(new RpcResponse(503, Json.obj("ok", false, "error", "Máy " + label + " vừa mất kết nối.")));
            }
            pendingRpc.clear();
            Socket s = this.socket;
            this.socket = null;
            if (s != null) {
                try { s.close(); } catch (IOException ignored) {}
            }
        }

        public Map<String, Object> toSummaryMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("nodeId", nodeId);
            m.put("label", label);
            m.put("os", os);
            m.put("online", online);
            m.put("runningTabs", runningTabs);
            m.put("cpuPercent", cpuPercent);
            m.put("usedGb", usedGb);
            m.put("totalGb", totalGb);
            m.put("ramPercent", ramPercent);
            m.put("lastSeenMs", lastSeenMs);
            return m;
        }
    }

    private final ConcurrentHashMap<String, AgentSession> nodes = new ConcurrentHashMap<String, AgentSession>();
    private final AtomicLong rpcSeq = new AtomicLong(1);

    public AgentSession register(String rawNodeId, String label, Socket sock, OutputStream out, Map<String, Object> hello) {
        String id = Protocol.sanitizeNodeId(rawNodeId);
        AgentSession prev = nodes.get(id);
        if (prev != null) {
            prev.markOffline();
        }
        AgentSession session = new AgentSession(id, label, sock, out);
        session.updateMetrics(hello);
        nodes.put(id, session);
        return session;
    }

    public void disconnect(AgentSession session) {
        if (session == null) return;
        session.markOffline();
    }

    public AgentSession getNode(String nodeId) {
        return nodeId == null ? null : nodes.get(nodeId);
    }

    public List<AgentSession> listNodes() {
        List<AgentSession> list = new ArrayList<AgentSession>(nodes.values());
        Collections.sort(list, new Comparator<AgentSession>() {
            @Override public int compare(AgentSession a, AgentSession b) {
                if (a.online != b.online) return a.online ? -1 : 1;
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return list;
    }

    public String nextRpcId() {
        return "r" + rpcSeq.getAndIncrement();
    }
}
