package app.linkpoint.diag;

import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.swing.*;

/**
 * Linkpoint Diagnostics — a standalone, opt-in support tool.
 *
 * Nothing listens, connects, or is sent anywhere until the person at
 * this computer presses "Enable support access". Enabling mints a
 * fresh relay room + app token + client token (the Dec 18 MCP
 * copy-paste pattern), dials OUT to the Linkpoint MCP relay over
 * wss, and shows one copy-paste block to send to support. The token
 * in that block is valid only while access stays enabled here:
 * pressing Disable (or the 2-hour auto-expiry, or closing the
 * window) sends mcp_revoke, drops the socket, and wipes the tokens.
 * Every remote call is written into the activity log on screen.
 *
 * Tools exposed while enabled: diagnostics snapshot (OS/GPU/display/
 * Java/LWJGL), an OpenGL canvas probe that reproduces the app's
 * AWTGLCanvas creation path and reports the exact failure, reading
 * Linkpoint log / queued bug-report files (capped + redacted), a
 * screenshot, and basic mouse/keyboard UI access.
 */
public final class LinkpointDiagnostics {
    static final String VERSION = "1.0.0";
    static final String RELAY_BASE = "wss://linkpoint-mcp-relay.kalaeon.workers.dev/relay/";
    static final long AUTO_EXPIRE_MS = 2L * 60 * 60 * 1000;
    static final int MAX_FILE_BYTES = 200_000;

    private final SecureRandom random = new SecureRandom();
    private volatile boolean enabled = false;
    private volatile WebSocket socket;
    private volatile String room = "", appToken = "", clientToken = "";
    private volatile long expiresAtMs = 0;
    private volatile boolean peerOnline = false;

    private JFrame frame;
    private JLabel stateLabel;
    private JTextArea blockArea;
    private JTextArea logArea;
    private JButton enableButton, disableButton, copyButton;
    private javax.swing.Timer tickTimer;

    public static void main(String[] args) {
        if (args.length > 0 && "--selftest".equals(args[0])) {
            System.exit(selftest() ? 0 : 1);
        }
        SwingUtilities.invokeLater(() -> new LinkpointDiagnostics().show());
    }

    // ---------- UI ----------

    private void show() {
        frame = new JFrame("Linkpoint Diagnostics " + VERSION);
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                disable("window closed");
                frame.dispose();
                System.exit(0);
            }
        });
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));

        stateLabel = new JLabel();
        stateLabel.setFont(stateLabel.getFont().deriveFont(Font.BOLD, 16f));
        root.add(stateLabel, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(8, 8));
        JLabel explain = new JLabel("<html><body style='width:520px'>"
            + "This tool lets Linkpoint support look at graphics diagnostics, "
            + "Linkpoint log files, and this screen — <b>only while you keep "
            + "support access enabled below</b>. Nothing connects or is sent "
            + "while it is off. Enabling gives you one block of text to copy "
            + "and send to support; it stops working the moment you disable "
            + "access, close this window, or 2 hours pass. Every support "
            + "action is listed in the activity log.</body></html>");
        center.add(explain, BorderLayout.NORTH);

        blockArea = new JTextArea(6, 60);
        blockArea.setEditable(false);
        blockArea.setLineWrap(true);
        blockArea.setWrapStyleWord(true);
        center.add(new JScrollPane(blockArea), BorderLayout.CENTER);

        logArea = new JTextArea(10, 60);
        logArea.setEditable(false);
        center.add(new JScrollPane(logArea), BorderLayout.SOUTH);
        root.add(center, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        enableButton = new JButton("Enable support access");
        copyButton = new JButton("Copy block");
        disableButton = new JButton("Disable / revoke now");
        enableButton.addActionListener(e -> enable());
        copyButton.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(blockArea.getText()), null);
            log("You copied the connection block.");
        });
        disableButton.addActionListener(e -> disable("you pressed Disable"));
        buttons.add(enableButton);
        buttons.add(copyButton);
        buttons.add(disableButton);
        root.add(buttons, BorderLayout.SOUTH);

        frame.setContentPane(root);
        frame.pack();
        frame.setLocationRelativeTo(null);
        refreshUi();
        log("Diagnostics started. Support access is OFF — nothing is connected.");
        tickTimer = new javax.swing.Timer(1000, e -> {
            if (enabled && System.currentTimeMillis() >= expiresAtMs) {
                disable("2-hour limit reached");
            } else if (enabled) {
                refreshUi();
            }
        });
        tickTimer.start();
        frame.setVisible(true);
    }

    private void refreshUi() {
        if (!enabled) {
            stateLabel.setText("Support access: OFF — nobody can connect");
            stateLabel.setForeground(new Color(0x1a, 0x7a, 0x2e));
            blockArea.setText("Press \"Enable support access\" when support asks you to. "
                + "You will get a block of text here to copy and send them.");
            enableButton.setEnabled(true);
            disableButton.setEnabled(false);
            copyButton.setEnabled(false);
        } else {
            long mins = Math.max(0, (expiresAtMs - System.currentTimeMillis()) / 60000);
            stateLabel.setText("Support access: ON (" + (peerOnline ? "support connected" : "waiting for support")
                + ", auto-off in " + mins + " min)");
            stateLabel.setForeground(new Color(0xb0, 0x2a, 0x2a));
            enableButton.setEnabled(false);
            disableButton.setEnabled(true);
            copyButton.setEnabled(true);
        }
    }

    private void log(String line) {
        String stamp = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault()).format(Instant.now());
        SwingUtilities.invokeLater(() -> {
            logArea.append("[" + stamp + "] " + line + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    // ---------- enable / disable ----------

    private synchronized void enable() {
        if (enabled) return;
        room = newToken(18);
        appToken = newToken(32);
        clientToken = newToken(32);
        enabled = true;
        peerOnline = false;
        expiresAtMs = System.currentTimeMillis() + AUTO_EXPIRE_MS;
        blockArea.setText(connectionBlock());
        refreshUi();
        log("You enabled support access. Fresh room + token minted for this enable only.");
        connectRelay();
    }

    private synchronized void disable(String why) {
        if (!enabled) { refreshUi(); return; }
        enabled = false;
        WebSocket ws = socket;
        socket = null;
        if (ws != null) {
            try { ws.sendText("{\"type\":\"mcp_revoke\"}", true).join(); } catch (Exception ignored) {}
            try { ws.sendClose(WebSocket.NORMAL_CLOSURE, "support access off").join(); } catch (Exception ignored) {}
            ws.abort();
        }
        room = ""; appToken = ""; clientToken = "";
        peerOnline = false;
        refreshUi();
        log("Support access OFF (" + why + "). Token revoked — the copied block no longer works.");
    }

    String connectionBlock() {
        return "MCP connection — Linkpoint Diagnostics " + VERSION
            + "\nRelay: " + RELAY_BASE + room
            + "\nToken: " + clientToken
            + "\nProtocol: MCP JSON-RPC 2.0 over WebSocket. Connect with ?role=client "
            + "and Authorization: Bearer <Token>. Valid only while support access is "
            + "enabled in Linkpoint Diagnostics on this PC; disabling revokes it.";
    }

    private void connectRelay() {
        String url = RELAY_BASE + room + "?role=app";
        HttpClient client = HttpClient.newHttpClient();
        client.newWebSocketBuilder()
            .header("Authorization", "Bearer " + appToken)
            .header("X-MCP-Client-Token-Hash", sha256Hex(clientToken))
            .buildAsync(URI.create(url), new WebSocket.Listener() {
                private final StringBuilder partial = new StringBuilder();
                @Override public void onOpen(WebSocket ws) {
                    synchronized (LinkpointDiagnostics.this) {
                        if (!enabled) { ws.abort(); return; }
                        socket = ws;
                    }
                    ws.sendText("{\"type\":\"linkpoint_ready\",\"app\":\"linkpoint-diagnostics\",\"version\":\""
                        + VERSION + "\"}", true);
                    log("Connected to relay. Waiting for support to connect with your block.");
                    ws.request(1);
                }
                @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                    partial.append(data);
                    if (last) {
                        String frameText = partial.toString();
                        partial.setLength(0);
                        handleFrame(ws, frameText);
                    }
                    ws.request(1);
                    return null;
                }
                @Override public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
                    log("Relay connection closed (" + code + ").");
                    peerOnline = false;
                    SwingUtilities.invokeLater(LinkpointDiagnostics.this::refreshUi);
                    return null;
                }
                @Override public void onError(WebSocket ws, Throwable error) {
                    log("Relay connection error: " + error.getMessage());
                }
            })
            .exceptionally(err -> {
                log("Could not connect to relay: " + rootMessage(err));
                return null;
            });
    }

    // ---------- MCP JSON-RPC ----------

    private void handleFrame(WebSocket ws, String text) {
        Map<String, Object> frame;
        try { frame = Json.parseObject(text); }
        catch (Exception e) { return; }
        String type = str(frame.get("type"));
        if ("relay_peer".equals(type)) {
            peerOnline = Boolean.TRUE.equals(frame.get("online"));
            log(peerOnline ? "Support connected." : "Support disconnected.");
            SwingUtilities.invokeLater(this::refreshUi);
            return;
        }
        if ("ping".equals(type)) { ws.sendText("{\"type\":\"pong\"}", true); return; }
        if (!"2.0".equals(str(frame.get("jsonrpc")))) return;
        Object id = frame.get("id");
        if (id == null) return; // notification
        String method = str(frame.get("method"));
        @SuppressWarnings("unchecked")
        Map<String, Object> params = frame.get("params") instanceof Map
            ? (Map<String, Object>) frame.get("params") : Map.of();
        CompletableFuture.supplyAsync(() -> {
            try {
                if (!enabled) throw new IllegalStateException("support access is off");
                String result = switch (method) {
                    case "initialize" -> "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{\"tools\":{}},"
                        + "\"serverInfo\":{\"name\":\"linkpoint-diagnostics\",\"version\":\"" + VERSION + "\"}}";
                    case "ping" -> "{}";
                    case "tools/list" -> toolsListJson();
                    case "tools/call" -> callTool(params);
                    default -> throw new IllegalArgumentException("unknown method " + method);
                };
                return "{\"jsonrpc\":\"2.0\",\"id\":" + Json.value(id) + ",\"result\":" + result + "}";
            } catch (Exception e) {
                return "{\"jsonrpc\":\"2.0\",\"id\":" + Json.value(id)
                    + ",\"error\":{\"code\":-32603,\"message\":" + Json.quote(rootMessage(e)) + "}}";
            }
        }).thenAccept(reply -> { if (enabled) ws.sendText(reply, true); });
    }

    private String toolsListJson() {
        return "{\"tools\":["
            + tool("diagnostics_snapshot", "OS, CPU, RAM, GPU(s), display, Java and LWJGL versions", "{}")
            + "," + tool("opengl_probe", "Create an LWJGL AWTGLCanvas exactly like Linkpoint PC does and report GL vendor/renderer/version or the exact failure", "{}")
            + "," + tool("list_linkpoint_files", "List Linkpoint log and queued bug-report files found on this PC", "{}")
            + "," + tool("read_linkpoint_file", "Read one listed log/bug-report file (capped, secrets redacted)",
                "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}},\"required\":[\"path\"]}")
            + "," + tool("screenshot", "Screenshot of this PC's screen (PNG, base64)", "{}")
            + "," + tool("ui_click", "Move mouse and click at x,y",
                "{\"type\":\"object\",\"properties\":{\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"}},\"required\":[\"x\",\"y\"]}")
            + "," + tool("ui_type", "Type text with the keyboard",
                "{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"]}")
            + "," + tool("ui_key", "Press a key by name (ENTER, ESCAPE, TAB, F1..F12, letters)",
                "{\"type\":\"object\",\"properties\":{\"key\":{\"type\":\"string\"}},\"required\":[\"key\"]}")
            + "]}";
    }

    private static String tool(String name, String desc, String schema) {
        return "{\"name\":" + Json.quote(name) + ",\"description\":" + Json.quote(desc)
            + ",\"inputSchema\":" + schema + "}";
    }

    private String callTool(Map<String, Object> params) throws Exception {
        String name = str(params.get("name"));
        @SuppressWarnings("unchecked")
        Map<String, Object> args = params.get("arguments") instanceof Map
            ? (Map<String, Object>) params.get("arguments") : Map.of();
        log("Support called: " + name);
        String text = switch (name) {
            case "diagnostics_snapshot" -> snapshot();
            case "opengl_probe" -> openglProbe();
            case "list_linkpoint_files" -> listFiles();
            case "read_linkpoint_file" -> readFile(str(args.get("path")));
            case "screenshot" -> screenshot();
            case "ui_click" -> uiClick(num(args.get("x")), num(args.get("y")));
            case "ui_type" -> uiType(str(args.get("text")));
            case "ui_key" -> uiKey(str(args.get("key")));
            default -> throw new IllegalArgumentException("unknown tool " + name);
        };
        return "{\"content\":[{\"type\":\"text\",\"text\":" + Json.quote(text) + "}],\"isError\":false}";
    }

    // ---------- tools ----------

    private String snapshot() {
        StringBuilder sb = new StringBuilder();
        sb.append("Linkpoint Diagnostics ").append(VERSION).append('\n');
        sb.append("OS: ").append(System.getProperty("os.name")).append(' ')
          .append(System.getProperty("os.version")).append(" (")
          .append(System.getProperty("os.arch")).append(")\n");
        sb.append("Java: ").append(System.getProperty("java.version")).append(" (")
          .append(System.getProperty("java.vendor")).append(")\n");
        sb.append("CPU cores: ").append(Runtime.getRuntime().availableProcessors()).append('\n');
        sb.append("Max heap MB: ").append(Runtime.getRuntime().maxMemory() / 1048576).append('\n');
        try {
            GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
            for (GraphicsDevice d : ge.getScreenDevices()) {
                DisplayMode m = d.getDisplayMode();
                sb.append("Display ").append(d.getIDstring()).append(": ")
                  .append(m.getWidth()).append('x').append(m.getHeight())
                  .append(" @").append(m.getRefreshRate()).append("Hz, ")
                  .append(m.getBitDepth()).append("bpp\n");
            }
        } catch (Exception e) {
            sb.append("Display: <").append(rootMessage(e)).append(">\n");
        }
        sb.append(gpuInfo());
        sb.append("LWJGL: ").append(lwjglVersion()).append('\n');
        sb.append("Enabled until: ").append(Instant.ofEpochMilli(expiresAtMs)).append('\n');
        return sb.toString();
    }

    private String gpuInfo() {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            return "GPU: (non-Windows host, CIM query skipped)\n";
        }
        String ps = "Get-CimInstance Win32_VideoController | "
            + "Select-Object Name,DriverVersion,DriverDate,AdapterRAM,VideoModeDescription "
            + "| Format-List | Out-String";
        try {
            Process p = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                "-Command", ps).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroyForcibly(); return "GPU: <query timed out>\n"; }
            return "GPU (Win32_VideoController):\n" + out.trim() + "\n";
        } catch (Exception e) {
            return "GPU: <query failed: " + rootMessage(e) + ">\n";
        }
    }

    private String lwjglVersion() {
        try {
            Class<?> v = Class.forName("org.lwjgl.Version");
            Object ver = v.getMethod("getVersion").invoke(null);
            return String.valueOf(ver);
        } catch (Throwable t) {
            return "<not loaded: " + rootMessage(t) + ">";
        }
    }

    /**
     * Reproduce Linkpoint PC's canvas creation: an AWTGLCanvas in a
     * visible frame, render() from a worker thread. Reports whether
     * initGL/paintGL ran, the GL strings, or the exact exception
     * chain (this is where a RegisterClassEx / dummy-window /
     * pixel-format failure surfaces).
     */
    private String openglProbe() {
        StringBuilder sb = new StringBuilder();
        CountDownLatch done = new CountDownLatch(1);
        final String[] outcome = {""};
        SwingUtilities.invokeLater(() -> {
            JFrame probeFrame = new JFrame("Linkpoint OpenGL probe");
            try {
                org.lwjgl.opengl.awt.GLData data = new org.lwjgl.opengl.awt.GLData();
                data.swapInterval = 1;
                org.lwjgl.opengl.awt.AWTGLCanvas canvas = new org.lwjgl.opengl.awt.AWTGLCanvas(data) {
                    @Override public void initGL() {
                        org.lwjgl.opengl.GL.createCapabilities();
                        outcome[0] += "initGL ran\n";
                        outcome[0] += "GL_VENDOR: " + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VENDOR) + "\n";
                        outcome[0] += "GL_RENDERER: " + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER) + "\n";
                        outcome[0] += "GL_VERSION: " + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VERSION) + "\n";
                    }
                    @Override public void paintGL() {
                        org.lwjgl.opengl.GL11.glClearColor(0.1f, 0.3f, 0.6f, 1f);
                        org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT);
                        outcome[0] += "paintGL ran (" + getFramebufferWidth() + "x" + getFramebufferHeight() + ")\n";
                    }
                };
                probeFrame.setSize(640, 480);
                probeFrame.add(canvas);
                probeFrame.setLocationRelativeTo(null);
                probeFrame.setVisible(true);
                Thread t = new Thread(() -> {
                    try {
                        Thread.sleep(300);
                        for (int i = 0; i < 5; i++) { canvas.render(); Thread.sleep(100); }
                        outcome[0] += "canvas.render() x5 completed without exception\n";
                    } catch (Throwable err) {
                        outcome[0] += "canvas.render() FAILED:\n" + stackOf(err);
                    } finally {
                        SwingUtilities.invokeLater(() -> {
                            try { canvas.disposeCanvas(); } catch (Throwable ignored) {}
                            probeFrame.dispose();
                        });
                        done.countDown();
                    }
                }, "diag-gl-probe");
                t.setDaemon(true);
                t.start();
            } catch (Throwable err) {
                outcome[0] += "canvas creation FAILED:\n" + stackOf(err);
                probeFrame.dispose();
                done.countDown();
            }
        });
        try {
            if (!done.await(20, TimeUnit.SECONDS)) sb.append("OpenGL probe TIMED OUT after 20s\n");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        sb.append(outcome[0].isEmpty() ? "(no outcome recorded)\n" : outcome[0]);
        sb.append("LWJGL: ").append(lwjglVersion()).append('\n');
        return sb.toString();
    }

    private List<Path> candidateRoots() {
        List<Path> roots = new ArrayList<>();
        String home = System.getProperty("user.home");
        String localAppData = System.getenv("LOCALAPPDATA");
        String appData = System.getenv("APPDATA");
        for (String base : new String[]{localAppData, appData, home}) {
            if (base == null) continue;
            roots.add(Paths.get(base, "LinkpointPC"));
            roots.add(Paths.get(base, "Linkpoint"));
            roots.add(Paths.get(base, ".linkpoint-pc"));
        }
        roots.add(Paths.get(home, "LinkpointPC"));
        roots.add(Paths.get(System.getProperty("user.dir")));
        return roots;
    }

    private List<Path> findLinkpointFiles() {
        List<Path> found = new ArrayList<>();
        Set<Path> seen = new HashSet<>();
        for (Path root : candidateRoots()) {
            if (!Files.isDirectory(root)) continue;
            try (var stream = Files.walk(root, 4)) {
                stream.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase();
                        return n.endsWith(".log") || n.contains("bug-report")
                            || p.toString().toLowerCase().contains("bug-reports");
                    })
                    .forEach(p -> { if (seen.add(p.toAbsolutePath())) found.add(p); });
            } catch (IOException ignored) {}
            if (found.size() > 200) break;
        }
        return found;
    }

    private String listFiles() {
        List<Path> files = findLinkpointFiles();
        if (files.isEmpty()) return "No Linkpoint log or bug-report files found in the usual places.";
        StringBuilder sb = new StringBuilder();
        for (Path p : files) {
            long size = -1;
            try { size = Files.size(p); } catch (IOException ignored) {}
            sb.append(p.toAbsolutePath()).append("  (").append(size).append(" bytes)\n");
        }
        return sb.toString();
    }

    private String readFile(String pathText) throws IOException {
        Path wanted = Paths.get(pathText).toAbsolutePath().normalize();
        boolean allowed = findLinkpointFiles().stream()
            .anyMatch(p -> p.toAbsolutePath().normalize().equals(wanted));
        if (!allowed) throw new IllegalArgumentException(
            "path is not a listed Linkpoint log/bug-report file: " + pathText);
        byte[] bytes = Files.readAllBytes(wanted);
        int len = Math.min(bytes.length, MAX_FILE_BYTES);
        String text = new String(bytes, bytes.length - len, len, StandardCharsets.UTF_8);
        return redact(text) + (bytes.length > len ? "\n[truncated to last " + len + " bytes]" : "");
    }

    private static final Pattern[] REDACTIONS = {
        Pattern.compile("(?i)(password|passwd|token|secret|authorization)[\"' ]*[:=][\"' ]*[^\\s\"',}]+"),
        Pattern.compile("https?://[^\\s\"']*(cap|token|session)[^\\s\"']*", Pattern.CASE_INSENSITIVE),
        Pattern.compile("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b"),
    };

    static String redact(String text) {
        String out = text;
        for (Pattern p : REDACTIONS) out = p.matcher(out).replaceAll("[redacted]");
        return out;
    }

    private String screenshot() throws Exception {
        Rectangle bounds = new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
        BufferedImage img = new Robot().createScreenCapture(bounds);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return "PNG " + img.getWidth() + "x" + img.getHeight() + " base64:\n"
            + Base64.getEncoder().encodeToString(baos.toByteArray());
    }

    private String uiClick(double x, double y) throws Exception {
        Robot r = new Robot();
        r.mouseMove((int) x, (int) y);
        r.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        r.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        return "clicked " + (int) x + "," + (int) y;
    }

    private String uiType(String text) throws Exception {
        Robot r = new Robot();
        for (char c : text.toCharArray()) {
            int code = KeyEvent.getExtendedKeyCodeForChar(c);
            if (code == KeyEvent.VK_UNDEFINED) continue;
            boolean shift = Character.isUpperCase(c);
            if (shift) r.keyPress(KeyEvent.VK_SHIFT);
            r.keyPress(code);
            r.keyRelease(code);
            if (shift) r.keyRelease(KeyEvent.VK_SHIFT);
        }
        return "typed " + text.length() + " chars";
    }

    private String uiKey(String key) throws Exception {
        int code = switch (key.toUpperCase(Locale.ROOT)) {
            case "ENTER" -> KeyEvent.VK_ENTER;
            case "ESCAPE", "ESC" -> KeyEvent.VK_ESCAPE;
            case "TAB" -> KeyEvent.VK_TAB;
            case "SPACE" -> KeyEvent.VK_SPACE;
            case "BACKSPACE" -> KeyEvent.VK_BACK_SPACE;
            default -> {
                if (key.length() == 1) yield KeyEvent.getExtendedKeyCodeForChar(key.charAt(0));
                try {
                    yield (int) KeyEvent.class.getField("VK_" + key.toUpperCase(Locale.ROOT)).get(null);
                } catch (Exception e) {
                    throw new IllegalArgumentException("unknown key " + key);
                }
            }
        };
        Robot r = new Robot();
        r.keyPress(code);
        r.keyRelease(code);
        return "pressed " + key;
    }

    // ---------- helpers ----------

    private String newToken(int bytes) {
        byte[] raw = new byte[bytes];
        random.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b));
            return hex.toString();
        } catch (Exception e) {
            return "";
        }
    }

    static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    static double num(Object o) { return o instanceof Number n ? n.doubleValue() : 0; }

    static String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null) cur = cur.getCause();
        return cur.getClass().getSimpleName() + ": " + String.valueOf(cur.getMessage());
    }

    static String stackOf(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        String s = sw.toString();
        return s.length() > 6000 ? s.substring(0, 6000) + "\n[stack truncated]" : s;
    }

    static boolean selftest() {
        LinkpointDiagnostics d = new LinkpointDiagnostics();
        d.room = d.newToken(18);
        d.clientToken = d.newToken(32);
        boolean ok = d.room.length() >= 16
            && d.connectionBlock().contains("Relay: " + RELAY_BASE)
            && d.connectionBlock().contains("Token: ")
            && sha256Hex("abc").equals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
            && redact("password=hunter2 token: abc123").contains("[redacted]")
            && !redact("password=hunter2").contains("hunter2")
            && d.toolsListJson().contains("opengl_probe")
            && d.toolsListJson().contains("read_linkpoint_file");
        try {
            Map<String, Object> parsed = Json.parseObject(
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"ui_click\",\"arguments\":{\"x\":10,\"y\":20.5}}}");
            ok &= "tools/call".equals(str(parsed.get("method")));
            ok &= Json.value(parsed.get("id")).equals("7");
        } catch (Exception e) {
            ok = false;
        }
        System.out.println("linkpoint-diagnostics selftest: " + (ok ? "OK" : "FAILED"));
        return ok;
    }

    /** Minimal JSON parser/serializer — enough for MCP frames, no dependencies. */
    static final class Json {
        private final String s;
        private int i;
        private Json(String s) { this.s = s; }

        static Map<String, Object> parseObject(String text) {
            Json j = new Json(text);
            Object v = j.value();
            if (!(v instanceof Map)) throw new IllegalArgumentException("not a JSON object");
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) v;
            return m;
        }

        private Object value() {
            ws();
            if (i >= s.length()) throw new IllegalArgumentException("unexpected end");
            char c = s.charAt(i);
            return switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> { expect("true"); yield Boolean.TRUE; }
                case 'f' -> { expect("false"); yield Boolean.FALSE; }
                case 'n' -> { expect("null"); yield null; }
                default -> number();
            };
        }

        private Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++; ws();
            if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
            while (true) {
                ws();
                String key = string();
                ws(); expectChar(':');
                m.put(key, value());
                ws();
                if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
                expectChar('}');
                return m;
            }
        }

        private List<Object> array() {
            List<Object> list = new ArrayList<>();
            i++; ws();
            if (i < s.length() && s.charAt(i) == ']') { i++; return list; }
            while (true) {
                list.add(value());
                ws();
                if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
                expectChar(']');
                return list;
            }
        }

        private String string() {
            expectChar('"');
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\' && i < s.length()) {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'r' -> sb.append('\r');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> sb.append(e);
                    }
                } else sb.append(c);
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Number number() {
            int start = i;
            while (i < s.length() && "-+0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            String n = s.substring(start, i);
            try { return Long.parseLong(n); }
            catch (NumberFormatException e) { return Double.parseDouble(n); }
        }

        private void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
        private void expect(String lit) {
            if (!s.startsWith(lit, i)) throw new IllegalArgumentException("expected " + lit);
            i += lit.length();
        }
        private void expectChar(char c) {
            if (i >= s.length() || s.charAt(i) != c) throw new IllegalArgumentException("expected " + c);
            i++;
        }

        static String quote(String text) {
            StringBuilder sb = new StringBuilder("\"");
            for (char c : text.toCharArray()) {
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                        else sb.append(c);
                    }
                }
            }
            return sb.append('"').toString();
        }

        static String value(Object o) {
            if (o == null) return "null";
            if (o instanceof String str) return quote(str);
            if (o instanceof Number || o instanceof Boolean) return String.valueOf(o);
            return quote(String.valueOf(o));
        }
    }
}
