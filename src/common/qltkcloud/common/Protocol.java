package qltkcloud.common;

import java.nio.ByteBuffer;

/**
 * Wire protocol constants and binary packet helpers between Hub, Agent, and Browser.
 */
public final class Protocol {

    /** Agent -> Hub binary packet: [1B kind=1][4B tabId][4B width][4B height][4B fpsTenths][1B flags][JPEG bytes] */
    public static final byte BIN_CANVAS_FRAME = 1;

    private Protocol() {
    }

    public static byte[] encodeAgentCanvasFrame(int tabId, int width, int height, int fpsTenths, boolean sleeping, byte[] jpeg) {
        byte[] out = new byte[18 + jpeg.length];
        ByteBuffer bb = ByteBuffer.wrap(out);
        bb.put(BIN_CANVAS_FRAME);
        bb.putInt(tabId);
        bb.putInt(width);
        bb.putInt(height);
        bb.putInt(fpsTenths);
        bb.put((byte) (sleeping ? 1 : 0));
        bb.put(jpeg);
        return out;
    }

    /** Browser WS binary payload: [4B width][4B height][4B fpsTenths][1B flags][JPEG bytes] */
    public static byte[] encodeBrowserCanvasFrame(int width, int height, int fpsTenths, boolean sleeping, byte[] jpeg) {
        byte[] out = new byte[13 + jpeg.length];
        ByteBuffer bb = ByteBuffer.wrap(out);
        bb.putInt(width);
        bb.putInt(height);
        bb.putInt(fpsTenths);
        bb.put((byte) (sleeping ? 1 : 0));
        bb.put(jpeg);
        return out;
    }

    public static String sanitizeNodeId(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "node-1";
        String s = raw.trim().replaceAll("[^A-Za-z0-9._\\-]", "-");
        return s.isEmpty() ? "node-1" : s;
    }
}
