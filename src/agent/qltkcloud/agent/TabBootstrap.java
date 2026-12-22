package qltkcloud.agent;

import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Frame;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.KeyListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionListener;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/**
 * Runs inside each MICRO_NST.jar child JVM.
 * Connects to QLTK_Web's local TCP bridge (127.0.0.1:<port>), captures the J2ME canvas
 * directly from SwingDisplayComponent.getDisplayImage() (J2SEMutableImage) and streams
 * compressed JPEG/PNG frames while dispatching mouse/touch, keyboard, sleep, and wake events.
 */
public final class TabBootstrap {

    // Child -> Server binary packet types
    public static final byte PKT_HELLO = 1;
    public static final byte PKT_FRAME_JPEG = 2;
    public static final byte PKT_FRAME_PNG = 3;
    public static final byte PKT_STATUS = 4;

    private static volatile int targetFps = 15;
    private static volatile float jpegQuality = 0.78f;
    private static volatile boolean streamingEnabled = true;
    private static volatile boolean hideWindow = true;
    private static volatile boolean sleeping = false;
    private static volatile boolean running = true;
    private static volatile boolean forceNextFrame = true;

    public static void main(String[] args) throws Exception {
        final int bridgePort = Integer.parseInt(System.getProperty("qltk.web.port", "0"));
        final int tabId = Integer.parseInt(System.getProperty("qltk.web.tab", "1"));
        final String token = System.getProperty("qltk.web.token", "");
        hideWindow = !"false".equalsIgnoreCase(System.getProperty("qltk.web.hideWindow", "true"));
        final boolean testOnly = "true".equalsIgnoreCase(System.getProperty("qltk.web.testOnly", "false"));

        if (bridgePort > 0) {
            Thread bridgeThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    runBridgeClient(bridgePort, tabId, token, testOnly);
                }
            }, "QLTK-WebBridge-" + tabId);
            bridgeThread.setDaemon(!testOnly);
            bridgeThread.start();
            if (testOnly) {
                bridgeThread.join();
                return;
            }
        }

        // Hide desktop window cleanly once created if hideWindow=true (works on Windows + Linux Xvfb)
        if (hideWindow) {
            Thread hider = new Thread(new Runnable() {
                @Override
                public void run() {
                    for (int i = 0; i < 200 && running; i++) {
                        final JFrame f = findMainFrame();
                        if (f != null && f.isDisplayable()) {
                            SwingUtilities.invokeLater(new Runnable() {
                                @Override
                                public void run() {
                                    // Keep window displayable (so Swing paints & timers run) but offscreen/minimized
                                    f.setLocation(-10000, -10000);
                                }
                            });
                            if (i > 15) return;
                        }
                        sleepQuiet(100);
                    }
                }
            }, "QLTK-OffscreenWindow");
            hider.setDaemon(true);
            hider.start();
        }

        Class<?> mainClass = Class.forName("org.microemu.app.Main");
        Method mainMethod = mainClass.getMethod("main", String[].class);
        mainMethod.invoke(null, new Object[]{args});
    }

    private static void runBridgeClient(int port, int tabId, String token, boolean testOnly) {
        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setTcpNoDelay(true);
            final DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream(), 65536));
            final DataInputStream dis = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 8192));

            // Send HELLO packet: tabId + token
            synchronized (dos) {
                byte[] tokBytes = token.getBytes(StandardCharsets.UTF_8);
                dos.writeByte(PKT_HELLO);
                dos.writeInt(tabId);
                dos.writeInt(tokBytes.length);
                dos.write(tokBytes);
                dos.flush();
            }

            // Reader thread for commands from WebServer -> Tab
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        while (running) {
                            int len = dis.readInt();
                            if (len <= 0 || len > 65536) break;
                            byte[] buf = new byte[len];
                            dis.readFully(buf);
                            String cmd = new String(buf, StandardCharsets.UTF_8).trim();
                            handleCommand(cmd, dos);
                        }
                    } catch (EOFException ignored) {
                    } catch (Throwable ignored) {
                    } finally {
                        running = false;
                    }
                }
            }, "QLTK-WebCmd-" + tabId);
            reader.setDaemon(true);
            reader.start();

            if (testOnly) {
                // Send one synthetic test frame so tests can verify end-to-end streaming
                BufferedImage bi = new BufferedImage(240, 320, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = bi.createGraphics();
                g.setColor(new java.awt.Color(20, 30, 50));
                g.fillRect(0, 0, 240, 320);
                g.setColor(java.awt.Color.ORANGE);
                g.drawString("QLTK WEB TEST TAB " + tabId, 30, 160);
                g.dispose();
                byte[] jpg = encodeJpeg(bi, 0.8f);
                sendFrame(dos, PKT_FRAME_JPEG, 240, 320, jpg);
                while (running) sleepQuiet(50);
                return;
            }

            // Frame capture loop
            long lastHash = 0;
            long lastSentMs = 0;
            while (running) {
                int fps = streamingEnabled ? Math.max(1, Math.min(30, targetFps)) : 0;
                if (fps <= 0) {
                    sleepQuiet(180);
                    continue;
                }
                long intervalMs = 1000L / fps;
                long t0 = System.currentTimeMillis();

                BufferedImage frame = captureCanvasImage();
                if (frame != null) {
                    long hash = fastImageHash(frame);
                    boolean changed = (hash != lastHash) || forceNextFrame || (t0 - lastSentMs >= 3000L);
                    if (changed) {
                        byte[] encoded = encodeJpeg(frame, jpegQuality);
                        if (encoded != null && encoded.length > 0) {
                            sendFrame(dos, PKT_FRAME_JPEG, frame.getWidth(), frame.getHeight(), encoded);
                            lastHash = hash;
                            lastSentMs = t0;
                            forceNextFrame = false;
                        }
                    }
                }

                long elapsed = System.currentTimeMillis() - t0;
                long wait = Math.max(15L, intervalMs - elapsed);
                sleepQuiet(wait);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void sendFrame(DataOutputStream dos, byte type, int w, int h, byte[] data) throws IOException {
        synchronized (dos) {
            dos.writeByte(type);
            dos.writeInt(w);
            dos.writeInt(h);
            dos.writeInt(data.length);
            dos.write(data);
            dos.flush();
        }
    }

    private static void sendStatus(DataOutputStream dos, String text) {
        try {
            byte[] b = text.getBytes(StandardCharsets.UTF_8);
            synchronized (dos) {
                dos.writeByte(PKT_STATUS);
                dos.writeInt(b.length);
                dos.write(b);
                dos.flush();
            }
        } catch (IOException ignored) {
        }
    }

    private static void handleCommand(String cmd, DataOutputStream dos) {
        try {
            if ("PING".equals(cmd)) {
                sendStatus(dos, "PONG");
                return;
            }
            if ("CLOSE".equals(cmd)) {
                running = false;
                System.exit(0);
                return;
            }
            if ("SLEEP".equals(cmd)) {
                sleeping = true;
                invokeMerKeyHookNoArg("sleepNow");
                forceNextFrame = true;
                sendStatus(dos, "SLEEPING");
                return;
            }
            if ("WAKE".equals(cmd)) {
                sleeping = false;
                invokeMerKeyHookNoArg("wakeNow");
                forceNextFrame = true;
                sendStatus(dos, "AWAKE");
                return;
            }
            if (cmd.startsWith("FPS ")) {
                int fps = Integer.parseInt(cmd.substring(4).trim());
                if (fps <= 0) {
                    streamingEnabled = false;
                } else {
                    streamingEnabled = true;
                    targetFps = Math.max(1, Math.min(30, fps));
                    forceNextFrame = true;
                }
                return;
            }
            if (cmd.startsWith("QUALITY ")) {
                float q = Float.parseFloat(cmd.substring(8).trim());
                jpegQuality = Math.max(0.3f, Math.min(0.95f, q));
                forceNextFrame = true;
                return;
            }
            if ("SNAPSHOT".equals(cmd)) {
                BufferedImage img = captureCanvasImage();
                if (img != null) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    ImageIO.write(img, "png", bos);
                    sendFrame(dos, PKT_FRAME_PNG, img.getWidth(), img.getHeight(), bos.toByteArray());
                }
                return;
            }
            if (cmd.startsWith("KEY ")) {
                String[] p = cmd.split("\\s+");
                if (p.length >= 3) {
                    int action = Integer.parseInt(p[1]);
                    int vk = Integer.parseInt(p[2]);
                    sendKey(action, vk);
                    forceNextFrame = true;
                }
                return;
            }
            if (cmd.startsWith("MOUSE ")) {
                // MOUSE <DOWN|UP|DRAG|MOVE> <x> <y>
                String[] p = cmd.split("\\s+");
                if (p.length >= 4) {
                    String type = p[1];
                    int x = Integer.parseInt(p[2]);
                    int y = Integer.parseInt(p[3]);
                    sendMouse(type, x, y);
                    forceNextFrame = true;
                }
                return;
            }
            if (cmd.startsWith("RESIZE ")) {
                String[] p = cmd.split("\\s+");
                if (p.length >= 3) {
                    int w = Math.max(120, Math.min(1280, Integer.parseInt(p[1])));
                    int h = Math.max(120, Math.min(1280, Integer.parseInt(p[2])));
                    resizeDevice(w, h);
                    forceNextFrame = true;
                }
                return;
            }
            if (cmd.startsWith("SHOW_DESKTOP ")) {
                final boolean show = "1".equals(cmd.substring(13).trim());
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        JFrame f = findMainFrame();
                        if (f != null) {
                            if (show) {
                                f.setLocation(80, 80);
                                f.setVisible(true);
                                f.toFront();
                            } else {
                                f.setLocation(-10000, -10000);
                            }
                        }
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Captures the exact J2ME canvas framebuffer directly from MICRO_NST's SwingDisplayComponent.
     */
    private static BufferedImage captureCanvasImage() {
        try {
            Component disp = findComponentByClassName(findMainFrame(), "org.microemu.app.ui.swing.SwingDisplayComponent");
            if (disp == null) return null;
            Method getDispImg = disp.getClass().getMethod("getDisplayImage");
            Object mutImg = getDispImg.invoke(disp);
            if (mutImg == null) return null;
            Method getImg = mutImg.getClass().getMethod("getImage");
            Object rawImg = getImg.invoke(mutImg);
            if (rawImg instanceof BufferedImage) {
                BufferedImage src = (BufferedImage) rawImg;
                int w = src.getWidth();
                int h = src.getHeight();
                if (w <= 0 || h <= 0) return null;
                // Copy into RGB BufferedImage to avoid concurrent draw tearing & alpha issues in JPEG
                BufferedImage copy = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                Graphics2D g2 = copy.createGraphics();
                g2.drawImage(src, 0, 0, null);
                g2.dispose();
                return copy;
            }
            if (rawImg instanceof Image) {
                Image im = (Image) rawImg;
                int w = im.getWidth(null);
                int h = im.getHeight(null);
                if (w <= 0 || h <= 0) return null;
                BufferedImage copy = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                Graphics2D g2 = copy.createGraphics();
                g2.drawImage(im, 0, 0, null);
                g2.dispose();
                return copy;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static long fastImageHash(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        long hash = 1469598103934665603L;
        int stepX = Math.max(1, w / 24);
        int stepY = Math.max(1, h / 32);
        for (int y = 0; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                hash ^= (img.getRGB(x, y) & 0xFFFFFFL);
                hash *= 1099511628211L;
            }
        }
        return hash;
    }

    private static byte[] encodeJpeg(BufferedImage img, float quality) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(16384);
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
            if (writers.hasNext()) {
                ImageWriter writer = writers.next();
                try (MemoryCacheImageOutputStream mcios = new MemoryCacheImageOutputStream(bos)) {
                    writer.setOutput(mcios);
                    ImageWriteParam param = writer.getDefaultWriteParam();
                    if (param.canWriteCompressed()) {
                        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                        param.setCompressionQuality(quality);
                    }
                    writer.write(null, new IIOImage(img, null, null), param);
                } finally {
                    writer.dispose();
                }
                return bos.toByteArray();
            }
            ImageIO.write(img, "jpg", bos);
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void sendMouse(final String type, final int x, final int y) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                try {
                    Component disp = findComponentByClassName(findMainFrame(), "org.microemu.app.ui.swing.SwingDisplayComponent");
                    if (disp == null) return;
                    long now = System.currentTimeMillis();
                    if ("DOWN".equals(type)) {
                        MouseEvent ev = new MouseEvent(disp, MouseEvent.MOUSE_PRESSED, now,
                                MouseEvent.BUTTON1_DOWN_MASK, x, y, 1, false, MouseEvent.BUTTON1);
                        Method m = disp.getClass().getMethod("getMouseListener");
                        MouseAdapter ma = (MouseAdapter) m.invoke(disp);
                        if (ma != null) ma.mousePressed(ev);
                        else disp.dispatchEvent(ev);
                    } else if ("UP".equals(type)) {
                        MouseEvent ev = new MouseEvent(disp, MouseEvent.MOUSE_RELEASED, now,
                                0, x, y, 1, false, MouseEvent.BUTTON1);
                        Method m = disp.getClass().getMethod("getMouseListener");
                        MouseAdapter ma = (MouseAdapter) m.invoke(disp);
                        if (ma != null) {
                            ma.mouseReleased(ev);
                            MouseEvent click = new MouseEvent(disp, MouseEvent.MOUSE_CLICKED, now,
                                    0, x, y, 1, false, MouseEvent.BUTTON1);
                            ma.mouseClicked(click);
                        } else {
                            disp.dispatchEvent(ev);
                        }
                    } else if ("DRAG".equals(type)) {
                        MouseEvent ev = new MouseEvent(disp, MouseEvent.MOUSE_DRAGGED, now,
                                MouseEvent.BUTTON1_DOWN_MASK, x, y, 0, false, MouseEvent.BUTTON1);
                        Method m = disp.getClass().getMethod("getMouseMotionListener");
                        MouseMotionListener ml = (MouseMotionListener) m.invoke(disp);
                        if (ml != null) ml.mouseDragged(ev);
                        else disp.dispatchEvent(ev);
                    } else if ("MOVE".equals(type)) {
                        MouseEvent ev = new MouseEvent(disp, MouseEvent.MOUSE_MOVED, now,
                                0, x, y, 0, false, MouseEvent.NOBUTTON);
                        Method m = disp.getClass().getMethod("getMouseMotionListener");
                        MouseMotionListener ml = (MouseMotionListener) m.invoke(disp);
                        if (ml != null) ml.mouseMoved(ev);
                        else disp.dispatchEvent(ev);
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void resizeDevice(final int w, final int h) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                try {
                    Class<?> dfClass = Class.forName("org.microemu.device.DeviceFactory");
                    Object device = dfClass.getMethod("getDevice").invoke(null);
                    if (device == null) return;
                    Object dd = device.getClass().getMethod("getDeviceDisplay").invoke(device);
                    Class<?> rectClass = Class.forName("org.microemu.device.impl.Rectangle");
                    Object rect = rectClass.getConstructor(int.class, int.class, int.class, int.class)
                            .newInstance(0, 0, w, h);
                    Method setRect = dd.getClass().getMethod("setDisplayRectangle", rectClass);
                    setRect.invoke(dd, rect);
                    JFrame main = findMainFrame();
                    if (main != null) {
                        Method upd = main.getClass().getDeclaredMethod("updateDevice");
                        upd.setAccessible(true);
                        upd.invoke(main);
                        main.validate();
                        if (hideWindow) main.setLocation(-10000, -10000);
                    }
                    forceNextFrame = true;
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void invokeMerKeyHookNoArg(String methodName) {
        try {
            Class<?> hook = Class.forName("org.microemu.app.MerKeyHook");
            Method m = hook.getDeclaredMethod(methodName);
            m.setAccessible(true);
            m.invoke(null);
        } catch (Throwable ignored) {
        }
    }

    private static void sendKey(final int action, final int vk) {
        try {
            Class<?> hook = Class.forName("org.microemu.app.MerKeyHook");
            Field targetField = hook.getDeclaredField("target");
            targetField.setAccessible(true);
            Object target = targetField.get(null);
            if (target == null) {
                Component dev = findComponentByClassName(findMainFrame(), "org.microemu.app.ui.swing.SwingDeviceComponent");
                if (dev != null) {
                    targetField.set(null, dev);
                    target = dev;
                }
            }
            if (target != null) {
                Method handleKey = hook.getDeclaredMethod("handleKey", int.class, int.class);
                handleKey.setAccessible(true);
                handleKey.invoke(null, action, vk);
                return;
            }
        } catch (Throwable ignored) {
        }

        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                Component dev = findComponentByClassName(findMainFrame(), "org.microemu.app.ui.swing.SwingDeviceComponent");
                if (dev == null) dev = findMainFrame();
                if (dev == null) return;
                int awtCode = (vk == 13) ? KeyEvent.VK_ENTER : vk;
                char ch = KeyEvent.CHAR_UNDEFINED;
                if (vk >= '0' && vk <= '9') ch = (char) vk;
                else if (vk >= 'A' && vk <= 'Z') ch = (char) (vk + 32);
                else if (vk == 32 || vk == 8) ch = (char) vk;
                long now = System.currentTimeMillis();
                if (action == 0 || action == 2) fireKey(dev, KeyEvent.KEY_PRESSED, now, awtCode, ch);
                if (action == 1 || action == 2) fireKey(dev, KeyEvent.KEY_RELEASED, now, awtCode, ch);
            }
        });
    }

    private static void fireKey(Component comp, int id, long when, int code, char ch) {
        KeyEvent ev = new KeyEvent(comp, id, when, 0, code, ch);
        if (comp instanceof KeyListener) {
            KeyListener kl = (KeyListener) comp;
            if (id == KeyEvent.KEY_PRESSED) kl.keyPressed(ev);
            else if (id == KeyEvent.KEY_RELEASED) kl.keyReleased(ev);
        } else {
            comp.dispatchEvent(ev);
        }
    }

    private static JFrame findMainFrame() {
        for (Window w : Window.getWindows()) {
            if (w instanceof JFrame && "org.microemu.app.Main".equals(w.getClass().getName())) {
                return (JFrame) w;
            }
        }
        for (Window w : Window.getWindows()) {
            if (w instanceof JFrame) return (JFrame) w;
        }
        return null;
    }

    private static Component findComponentByClassName(Container root, String className) {
        if (root == null) return null;
        for (Component c : root.getComponents()) {
            if (className.equals(c.getClass().getName())) return c;
            if (c instanceof Container) {
                Component nested = findComponentByClassName((Container) c, className);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
