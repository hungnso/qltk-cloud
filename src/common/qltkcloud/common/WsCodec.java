package qltkcloud.common;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Minimal RFC 6455 WebSocket framing codec supporting both Server (unmasked writes)
 * and Client (masked writes) connections.
 */
public final class WsCodec {

    public static final int OP_TEXT = 0x1;
    public static final int OP_BINARY = 0x2;
    public static final int OP_CLOSE = 0x8;
    public static final int OP_PING = 0x9;
    public static final int OP_PONG = 0xA;

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final SecureRandom RNG = new SecureRandom();

    public static final class Frame {
        public final int opcode;
        public final byte[] payload;

        public Frame(int opcode, byte[] payload) {
            this.opcode = opcode;
            this.payload = payload;
        }

        public String text() {
            return new String(payload, StandardCharsets.UTF_8);
        }
    }

    private WsCodec() {
    }

    public static String computeAcceptKey(String clientKey) throws Exception {
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        return Base64.getEncoder().encodeToString(
                sha1.digest((clientKey + WS_GUID).getBytes(StandardCharsets.US_ASCII)));
    }

    public static String randomClientKey() {
        byte[] b = new byte[16];
        RNG.nextBytes(b);
        return Base64.getEncoder().encodeToString(b);
    }

    public static Frame readFrame(InputStream in, int maxPayloadBytes) throws IOException {
        ByteArrayOutputStream fragBuf = null;
        int fragOpcode = -1;

        while (true) {
            int b1 = in.read();
            if (b1 < 0) return null;
            int b2 = in.read();
            if (b2 < 0) return null;

            boolean fin = (b1 & 0x80) != 0;
            int opcode = b1 & 0x0F;
            boolean masked = (b2 & 0x80) != 0;
            long len = b2 & 0x7F;

            if (len == 126) {
                int hi = in.read(), lo = in.read();
                if (lo < 0) throw new EOFException();
                len = ((hi & 0xFF) << 8) | (lo & 0xFF);
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) {
                    int x = in.read();
                    if (x < 0) throw new EOFException();
                    len = (len << 8) | (x & 0xFF);
                }
            }
            if (len < 0 || len > maxPayloadBytes) {
                throw new IOException("WebSocket frame too large: " + len);
            }

            byte[] mask = new byte[4];
            if (masked) readFully(in, mask);
            byte[] payload = new byte[(int) len];
            readFully(in, payload);
            if (masked) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= mask[i & 3];
                }
            }

            // Control frames cannot be fragmented
            if (opcode >= 0x8) {
                return new Frame(opcode, payload);
            }

            if (fin && fragBuf == null) {
                return new Frame(opcode, payload);
            }
            if (fragBuf == null) {
                fragOpcode = opcode;
                fragBuf = new ByteArrayOutputStream(payload.length * 2);
            }
            if (fragBuf.size() + payload.length > maxPayloadBytes) {
                throw new IOException("Fragmented WebSocket message exceeds limit");
            }
            fragBuf.write(payload);
            if (fin) {
                return new Frame(fragOpcode, fragBuf.toByteArray());
            }
        }
    }

    public static void writeServerText(OutputStream out, String text) throws IOException {
        writeFrame(out, OP_TEXT, text.getBytes(StandardCharsets.UTF_8), false);
    }

    public static void writeServerBinary(OutputStream out, byte[] data) throws IOException {
        writeFrame(out, OP_BINARY, data, false);
    }

    public static void writeClientText(OutputStream out, String text) throws IOException {
        writeFrame(out, OP_TEXT, text.getBytes(StandardCharsets.UTF_8), true);
    }

    public static void writeClientBinary(OutputStream out, byte[] data) throws IOException {
        writeFrame(out, OP_BINARY, data, true);
    }

    public static void writeFrame(OutputStream out, int opcode, byte[] payload, boolean maskPayload) throws IOException {
        int len = payload == null ? 0 : payload.length;
        out.write(0x80 | (opcode & 0x0F));
        int maskBit = maskPayload ? 0x80 : 0x00;
        if (len < 126) {
            out.write(maskBit | len);
        } else if (len < 65536) {
            out.write(maskBit | 126);
            out.write((len >> 8) & 0xFF);
            out.write(len & 0xFF);
        } else {
            out.write(maskBit | 127);
            for (int i = 7; i >= 0; i--) {
                out.write((int) ((len >>> (8 * i)) & 0xFF));
            }
        }
        if (maskPayload) {
            byte[] mask = new byte[4];
            RNG.nextBytes(mask);
            out.write(mask);
            if (len > 0) {
                byte[] masked = new byte[len];
                for (int i = 0; i < len; i++) {
                    masked[i] = (byte) (payload[i] ^ mask[i & 3]);
                }
                out.write(masked);
            }
        } else if (len > 0) {
            out.write(payload);
        }
        out.flush();
    }

    public static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new EOFException();
            off += n;
        }
    }

    public static String readHttpLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
        }
        if (b == -1 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
