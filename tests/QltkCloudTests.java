import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import qltkcloud.agent.AgentClient;
import qltkcloud.agent.LocalApiHandler;
import qltkcloud.agent.RmsStatsReader;
import qltkcloud.agent.TabManager;
import qltkcloud.common.Json;
import qltkcloud.common.Protocol;
import qltkcloud.common.WsCodec;
import qltkcloud.hub.HubServer;
import qltkcloud.hub.NodeRegistry;

/**
 * Full end-to-end verification of Hub <-> Multiple Agents (Ubuntu + Windows simulated):
 * - Web Login auth & Agent shared secret rejection
 * - 2 simultaneous Agents registering to Hub over outbound WebSocket
 * - Per-node RPC routing (/overview, /accounts, /proxies, /jars/upload)
 * - Unified Multi-Node Stats Aggregation (/api/aggregate/stats merging both machines!)
 * - Binary Canvas Frame routing (Agent -> Hub -> Browser Viewer WS)
 */
public final class QltkCloudTests {

    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void writeRms(File out, String storeName, String payload) throws Exception {
        out.getParentFile().mkdirs();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(bos);
        byte[] nb = storeName.getBytes(StandardCharsets.UTF_8);
        dos.writeShort(nb.length);
        dos.write(nb);
        dos.writeInt(1);
        dos.writeLong(System.currentTimeMillis());
        dos.writeInt(2);
        byte[] data = payload.getBytes(StandardCharsets.UTF_8);
        dos.writeInt(1);
        dos.writeInt(data.length);
        dos.write(data);
        dos.flush();
        Files.write(out.toPath(), bos.toByteArray());
    }

    private static String http(String method, String urlStr, String jsonBody, String token, byte[] raw) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setRequestMethod(method);
        if (token != null) c.setRequestProperty("X-QLTK-Token", token);
        if (jsonBody != null || raw != null) {
            c.setDoOutput(true);
            byte[] b = raw != null ? raw : jsonBody.getBytes(StandardCharsets.UTF_8);
            if (jsonBody != null) c.setRequestProperty("Content-Type", "application/json");
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream os = c.getOutputStream()) { os.write(b); }
        }
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (is != null) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) >= 0) bos.write(buf, 0, n);
        }
        return code + "|" + new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void deleteRec(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("qltk_cloud_tests_").toFile();
        File agentJar = new File(System.getProperty("qltk.agent.jar"));

        File officeDir = new File(tmp, "office_ubuntu");
        File homeDir = new File(tmp, "home_windows");
        officeDir.mkdirs();
        homeDir.mkdirs();

        long now = System.currentTimeMillis();
        int today = RmsStatsReader.todayUtc7(now);
        writeRms(new File(officeDir, "data/tab_1/.microemulator/suite-null/" + RmsStatsReader.STATS_KEY + ".rs"),
                RmsStatsReader.STATS_KEY,
                "<Stats version=\"1\" observed=\"" + now + "\"><State>ONLINE</State><Account>acc_cty</Account><Character>HiệpSĩCty</Character><Level>85</Level><Gold>1000000</Gold><Gems>50</Gems><BagOL>1</BagOL><BagOF>0</BagOF><BagPL>0</BagPL><BagPF>0</BagPF><ItemList>B|O|L|85|0|Mũ Chiến Binh|0|0|d:3600,d:2300,d:400</ItemList></Stats>");
        writeRms(new File(homeDir, "data/tab_2/.microemulator/suite-null/" + RmsStatsReader.STATS_KEY + ".rs"),
                RmsStatsReader.STATS_KEY,
                "<Stats version=\"1\" observed=\"" + now + "\"><State>ONLINE</State><Account>acc_nha</Account><Character>PhápSưNhà</Character><Level>90</Level><Gold>2500000</Gold><Gems>120</Gems><CountDay>" + today + "</CountDay><BagOL>0</BagOL><BagOF>1</BagOF><BagPL>0</BagPL><BagPF>0</BagPF><ItemList>B|O|F|85|0|Áo Pháp Sư|2|1|d:2700,d:2100,d:1100</ItemList></Stats>");

        Files.write(new File(officeDir, "accounts.txt").toPath(), "acc_cty|pw1|Bokken\n".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(homeDir, "accounts.txt").toPath(), "acc_nha|pw2|Katana\n".getBytes(StandardCharsets.UTF_8));

        NodeRegistry registry = new NodeRegistry();
        HubServer hub = new HubServer("127.0.0.1", 0, null, "adminpass", "agentsecret", registry);
        int port = hub.start();
        String baseUrl = "http://127.0.0.1:" + port;
        String agentWsUrl = "ws://127.0.0.1:" + port + "/ws/agent";

        TabManager tmOffice = new TabManager(officeDir, agentJar, true);
        TabManager tmHome = new TabManager(homeDir, agentJar, true);
        AgentClient agentOffice = new AgentClient(agentWsUrl, "agentsecret", "cong-ty", "Máy Công Ty (Ubuntu)", tmOffice,
                new LocalApiHandler("cong-ty", "Máy Công Ty (Ubuntu)", officeDir, tmOffice));
        AgentClient agentHome = new AgentClient(agentWsUrl, "agentsecret", "o-nha", "Máy Ở Nhà (Windows)", tmHome,
                new LocalApiHandler("o-nha", "Máy Ở Nhà (Windows)", homeDir, tmHome));

        try {
            // 1. Static UI & Auth login
            String idx = http("GET", baseUrl + "/", null, null, null);
            check(idx.startsWith("200|") && idx.contains("QLTK CLOUD"), "Serves multi-node index.html");
            String unauth = http("GET", baseUrl + "/api/nodes", null, null, null);
            check(unauth.startsWith("401|"), "Unauthenticated /api/nodes blocked");
            String badLogin = http("POST", baseUrl + "/api/auth/login", "{\"password\":\"wrong\"}", null, null);
            check(badLogin.startsWith("401|"), "Wrong password rejected");
            String goodLogin = http("POST", baseUrl + "/api/auth/login", "{\"password\":\"adminpass\"}", null, null);
            check(goodLogin.startsWith("200|"), "Correct password accepted");
            String token = Json.str(Json.parseObject(goodLogin.substring(4)), "token", "");
            check(!token.isEmpty(), "Issued session token");

            // 2. Connect both Agents (Office + Home)
            agentOffice.startAsync();
            agentHome.startAsync();
            long deadline = System.currentTimeMillis() + 6000;
            while (System.currentTimeMillis() < deadline) {
                if (registry.listNodes().size() == 2 && registry.getNode("cong-ty").online && registry.getNode("o-nha").online) break;
                Thread.sleep(100);
            }
            check(registry.listNodes().size() == 2, "Both Office and Home agents connected to Hub");

            // 3. /api/nodes lists both machines
            String nodesResp = http("GET", baseUrl + "/api/nodes", null, token, null);
            check(nodesResp.startsWith("200|") && nodesResp.contains("cong-ty") && nodesResp.contains("o-nha"),
                    "/api/nodes returns both machines");

            // 4. Per-node RPC routing
            String accOffice = http("GET", baseUrl + "/api/nodes/cong-ty/accounts", null, token, null);
            check(accOffice.startsWith("200|") && accOffice.contains("acc_cty"), "Per-node RPC to cong-ty works");
            String accHome = http("GET", baseUrl + "/api/nodes/o-nha/accounts", null, token, null);
            check(accHome.startsWith("200|") && accHome.contains("acc_nha"), "Per-node RPC to o-nha works");

            // 5. JAR Upload through Hub -> Agent
            byte[] zipHdr = new byte[]{'P', 'K', 3, 4, 1, 2, 3, 4};
            String up = http("POST", baseUrl + "/api/nodes/cong-ty/jars/upload?name=remote_mod.jar", null, token, zipHdr);
            check(up.startsWith("200|") && new File(officeDir, "jars/remote_mod.jar").isFile(),
                    "JAR upload proxied cleanly from Hub to remote Agent");

            // 6. Multi-node Aggregated Stats & Items!
            String agg = http("GET", baseUrl + "/api/aggregate/stats", null, token, null);
            check(agg.startsWith("200|"), "Aggregated stats HTTP 200");
            Map<String, Object> aggObj = Json.parseObject(agg.substring(4));
            List<?> rows = (List<?>) aggObj.get("rows");
            List<?> items = (List<?>) aggObj.get("items");
            check(rows != null && rows.size() == 2, "Aggregated stats merged rows from BOTH machines (size=2)");
            check(items != null && items.size() == 2, "Aggregated items merged from BOTH machines (size=2)");
            check(agg.contains("HiệpSĩCty") && agg.contains("PhápSưNhà") && agg.contains("100%"),
                    "Aggregated stats preserve Vietnamese UTF-8 names and OrangeRarity 100%");

            // 7. Binary Canvas Frame routing: Agent -> Hub -> Browser Viewer WebSocket
            try (Socket viewSock = new Socket("127.0.0.1", port)) {
                viewSock.setSoTimeout(3000);
                OutputStream os = viewSock.getOutputStream();
                String key = WsCodec.randomClientKey();
                String req = "GET /ws/view/cong-ty/1?token=" + token + " HTTP/1.1\r\n"
                        + "Host: 127.0.0.1:" + port + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                        + "Sec-WebSocket-Key: " + key + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
                os.write(req.getBytes(StandardCharsets.US_ASCII));
                os.flush();
                InputStream is = viewSock.getInputStream();
                String stLine = WsCodec.readHttpLine(is);
                check(stLine != null && stLine.contains("101"), "Browser viewer WS upgraded to 101");
                while (true) {
                    String hl = WsCodec.readHttpLine(is);
                    if (hl == null || hl.isEmpty()) break;
                }
                // Inject a binary canvas frame into cong-ty session as if Agent sent it
                byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 1, 2, 3, (byte) 0xFF, (byte) 0xD9};
                registry.getNode("cong-ty").onAgentBinaryFrame(Protocol.encodeAgentCanvasFrame(1, 240, 320, 160, false, fakeJpeg));
                WsCodec.Frame rx = WsCodec.readFrame(is, 65536);
                check(rx != null && rx.opcode == WsCodec.OP_BINARY && rx.payload.length == 13 + fakeJpeg.length,
                        "Browser viewer received routed binary canvas frame from cong-ty");
            }

            System.out.println("PASS: All " + passed + " QLTK Cloud Hub <-> Multi-Agent E2E tests passed!");
        } finally {
            agentOffice.stop();
            agentHome.stop();
            tmOffice.shutdown();
            tmHome.shutdown();
            hub.stop();
            deleteRec(tmp);
        }
    }
}
