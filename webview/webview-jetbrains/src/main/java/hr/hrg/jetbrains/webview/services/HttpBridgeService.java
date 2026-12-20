package hr.hrg.jetbrains.webview.services;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ApplicationNamesInfo;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileAdapter;
import com.intellij.openapi.vfs.VirtualFileEvent;
import com.intellij.openapi.vfs.VirtualFileListener;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.VirtualFileMoveEvent;
import com.intellij.openapi.ui.Messages;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import hr.hrg.jetbrains.webview.bridge.NavigatorService;
import hr.hrg.jetbrains.webview.settings.WebViewSettingsConfigurable;
import hr.hrg.jcodebuddy.ipc.ToolProxy;
import hr.hrg.webview.core.AllowedOrigins;
import hr.hrg.webview.core.CheckpointStore;
import hr.hrg.webview.core.EditService;
import hr.hrg.webview.core.HostConfig;
import hr.hrg.webview.core.HostDescriptor;
import hr.hrg.webview.core.HostHealth;
import hr.hrg.webview.core.HostPortClaim;
import hr.hrg.webview.core.NavigationOutcome;
import hr.hrg.webview.core.PageServer;
import hr.hrg.webview.core.WriteSurface;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The browser fallback: an HTTP endpoint that opens a file in the IDE when the page is <b>not</b>
 * loaded by this plugin's webview, and therefore has no injected {@code window.openFile}.
 *
 * <p>Contract, which the HTML report renderer depends on (see {@code scripts/entity-html/README.md}):
 *
 * <pre>
 *   GET http://127.0.0.1:&lt;port&gt;/open?filePath=&lt;abs path&gt;&amp;line=&lt;n&gt;&amp;column=&lt;n&gt;
 *   GET http://127.0.0.1:&lt;port&gt;/health
 * </pre>
 *
 * <p>The server is off until {@code webview.explorer.port} is configured, because a plugin should not
 * open a listening socket that nobody asked for.
 *
 * <p><b>Which port, and whether to open one at all.</b> The configured port is a request, not an
 * instruction. Three things can be true of it, and {@link HostPortClaim} decides between them: it is free,
 * so it is used; it is held by something unrelated — another application, or a bridge for a <em>different</em>
 * project — so the next free port is taken; or it is held by a bridge that already serves <b>this</b>
 * project, in which case this IDE opens nothing. The last case is ordinary rather than exotic: two IDEs can
 * be open on one project, and a page that finds two bridges for one project has no rule for choosing, while
 * an edit that lands in the other IDE's buffer is worse than no bridge at all.
 *
 * <p>Whichever port is taken is published in {@code <project>/.jcodebuddy/webview/host.json}, beside the
 * port the other hosts publish, so a script — or a second editor — finds it without being told.
 *
 * <p><b>Security.</b> The endpoint can open an arbitrary file in the IDE, so it is denied unless the
 * caller proves it may. Three changes from the first implementation, each closing a real hole:
 * <ul>
 *   <li>it binds to the loopback address, not {@code 0.0.0.0}, so it is not reachable from the LAN;</li>
 *   <li>an empty allow-list denies every caller instead of allowing every caller;</li>
 *   <li>a caller may present either an allowed {@code Origin} or the configured token, so a
 *       {@code file:} page (which browsers send no usable {@code Origin} for) still has an opt-in
 *       route that does not require weakening the Origin check.</li>
 * </ul>
 */
@Service(Service.Level.PROJECT)
public final class HttpBridgeService {

    private static final Logger LOG = Logger.getInstance(HttpBridgeService.class);

    private static final String PATH_OPEN = "/open";
    private static final String PATH_HEALTH = "/health";
    /** The port an IDE host asks for when the project has never chosen one. */
    private static final int DEFAULT_PORT = 18882;
    private static final String[] BUSY_PORT_OPTIONS = {
            "Use next free port", "Open Settings", "Cancel"
    };
    /** Project file-change SSE for the app shell; every app-serving host must provide it. */
    private static final String PATH_EVENTS = "/api/v1/events";

    /**
     * DEC-053's live-tool namespace: the project's `.jcodebuddy/ipc/` descriptors, one call proxy and one SSE
     * stream per tool. Served by this host rather than proxied to a custom server: the descriptors are the
     * project's own files and the sockets are local, so there is nothing for the JS backend to add.
     */
    private static final String TOOL_ROUTE = "/api/tools";

    /** The write contract's routes; see {@code doc/edit-api.md}. */
    private static final String WRITE_PREFIX = "/api/v1/";

    private final Project project;
    private final AtomicInteger threadSequence = new AtomicInteger();

    private volatile HttpServer server;
    private volatile ExecutorService executor;
    private volatile int boundPort = -1;
    private volatile AllowedOrigins allowedOrigins = AllowedOrigins.of(null);
    private volatile String configuredOriginsText = "";
    private volatile String token = "";
    private volatile WriteSurface writeSurface;
    /** The project-jailed file decision used by {@code /page/}; built when a server starts. */
    private volatile PageServer pageServer;
    /** The one-time path segment that makes a served page and its assets a capability URL. */
    private volatile String pageToken = "";
    /**
     * The project's own stable token, read from or generated into {@code .jcodebuddy/webview/token}. Unlike
     * {@link #pageToken} it survives an IDE restart, so a page served outside this host — a devrig cockpit in
     * a standalone browser — can keep authenticating to {@code /open} with the same secret.
     */
    private volatile String projectToken = "";
    /** devrig server to proxy /app, /source, /lib, /reports and metadata reads to, or null. */
    private volatile String customServerBase;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Why the bridge is in the state it is in, for the settings UI: the claim's own sentence. */
    private volatile String stateNote = "Bridge: not started yet";

    public HttpBridgeService(@NotNull Project project) {
        this.project = project;
        applySettingsAndStart();
    }

    public static @NotNull HttpBridgeService getInstance(@NotNull Project project) {
        return project.getService(HttpBridgeService.class);
    }

    /** Re-reads the settings and restarts the server; called when the settings are applied. */
    public synchronized void restartServer() {
        stopServer();
        applySettingsAndStart();
    }

    /** True when the server is listening. */
    public boolean isRunning() {
        return server != null;
    }

    /** The port actually bound, or -1 when the bridge is not running. */
    public int getBoundPort() {
        return boundPort;
    }

    /**
     * The URL a generated page should be opened at, or null when it cannot be served.
     *
     * <p>A page is served by an **existing** host when the project setting {@code pageBaseUrl} names one —
     * the base is the path mapping, and the page's project-relative path is appended. Otherwise this IDE
     * starts its own server on demand (an ephemeral port when no bridge port is configured) and serves the
     * page under {@code /page/<one-time-token>/…}, so the page and its sibling assets load over HTTP and
     * the JSON it fetches is same-origin. The token makes that URL a capability rather than an open file
     * server; {@link PageServer} still confines every read to the project.</p>
     *
     * <p>Called from the Open action, which may be on a background thread: starting the server binds a
     * loopback socket, so it must not run on the EDT.</p>
     */
    public synchronized @Nullable String pageUrl(@NotNull Path page) {
        String basePath = project.getBasePath();
        if (basePath == null || basePath.isBlank()) {
            return null;
        }
        String relative = ServedPageUrls.projectRelative(Path.of(basePath), page);
        if (relative == null) {
            return null;
        }
        PluginStateService.State state = PluginStateService.getInstance(project).getState();
        String existing = state == null ? "" : state.pageBaseUrl;
        if (existing != null && !existing.isBlank()) {
            return ServedPageUrls.onExistingServer(existing, relative);
        }
        if (server == null) {
            // A page being opened is the request that turns the server on; without a configured port the
            // operating system picks one, and `start` publishes the port it actually bound.
            startServer(0);
        }
        if (server == null || boundPort <= 0 || pageToken.isEmpty()) {
            stateNote = "the page server could not start; open the file:// page or configure pageBaseUrl";
            return null;
        }
        return ServedPageUrls.onLocalServer(boundPort, pageToken, relative);
    }

    /**
     * The URL for a project file when the project has a built app, or null.
     *
     * <p>A file that is itself a page under {@code .jcodebuddy/app/} gets the direct app URL
     * ({@code /app/<page>}), which is what a person expects from "Open in WebView Explorer". Any other file
     * gets the stable {@code /app/?openFile=<relative>} contract, which the app shell hands to the IDE
     * ({@code window.openFile}). The local server accepts both only from an allowed origin (or with the token
     * query), and confines the app and {@code /source} to the project.</p>
     */
    public synchronized @Nullable String appUrl(@NotNull Path file) {
        String basePath = project.getBasePath();
        if (basePath == null || basePath.isBlank()) {
            return null;
        }
        Path root = Path.of(basePath);
        Path appRoot = root.resolve(".jcodebuddy").resolve("app").toAbsolutePath().normalize();
        Path target = file.toAbsolutePath().normalize();
        boolean custom = customServerBase != null;
        if (!custom && !Files.isRegularFile(appRoot.resolve("index.html"))) {
            return null;
        }
        String relative = ServedPageUrls.projectRelative(root, file);
        if (relative == null) {
            return null;
        }
        if (server == null) {
            startServer(0);
        }
        if (server == null || boundPort <= 0) {
            return null;
        }
        if (target.startsWith(appRoot)) {
            String appRelative = appRoot.relativize(target).toString().replace('\\', '/');
            // The per-server page token is generated, not configured: the action can open the page and its
            // /api/tools calls work without the user setting anything. A configured token is the fallback
            // for an external caller.
            String auth = !pageToken.isEmpty() ? pageToken : token;
            return ServedPageUrls.appPage("http://127.0.0.1:" + boundPort, appRelative, auth);
        }
        String auth = !pageToken.isEmpty() ? pageToken : token;
        return ServedPageUrls.appUrl("http://127.0.0.1:" + boundPort, relative, auth,
                hashNavigation(appRoot));
    }

    /**
     * The app may opt into hash routing with {@code .jcodebuddy/app/navigation.json}:
     * {@code {"mode":"hash"}}. It is a file rather than a setting because the app owns its routing, and
     * a host should not have to be configured twice for the same app.
     */
    private static boolean hashNavigation(@NotNull Path appRoot) {
        Path config = appRoot.resolve("navigation.json");
        if (!Files.isRegularFile(config)) {
            return false;
        }
        try {
            JsonObject json = JsonParser.parseString(Files.readString(config)).getAsJsonObject();
            JsonElement mode = json.get("mode");
            return mode != null && mode.isJsonPrimitive()
                    && "hash".equalsIgnoreCase(mode.getAsString());
        } catch (RuntimeException | IOException malformed) {
            LOG.info("WebView app: ignoring malformed navigation.json: " + malformed.getMessage());
            return false;
        }
    }

    /** True when a devrig server is configured to own the page/data namespaces. */
    public boolean isCustomServerConfigured() {
        return customServerBase != null;
    }

    /** A one-line description of the bridge for the settings UI. */
    public @NotNull String describeState() {
        HttpServer current = server;
        if (current == null) {
            return "Bridge: stopped — " + stateNote;
        }
        String auth = token.isEmpty()
                ? (allowedOrigins.isEmpty() ? "no caller allowed yet" : allowedOrigins.values().size() + " allowed origin(s)")
                : "token required";
        return "Bridge: running on 127.0.0.1:" + boundPort + " (" + auth + ") — " + stateNote;
    }

    public synchronized void stopServer() {
        HttpServer current = server;
        if (current == null) {
            return;
        }
        try {
            current.stop(0);
            LOG.info("WebView HTTP bridge stopped");
        } catch (RuntimeException e) {
            LOG.warn("WebView HTTP bridge did not stop cleanly", e);
        } finally {
            server = null;
            boundPort = -1;
            pageServer = null;
            pageToken = "";
        }
        ExecutorService currentExecutor = executor;
        if (currentExecutor != null) {
            currentExecutor.shutdownNow();
            executor = null;
        }
        // The published record is left in place on purpose: it is the project's port, not this process's —
        // what the next start asks for, and where a `sticky` pin lives (HostDescriptor). "Is a bridge there?"
        // is answered by probing the port, so a record left by a stopped host misleads nobody.
    }

    private void applySettingsAndStart() {
        PluginStateService.State state = PluginStateService.getInstance(project).getState();
        String portText = state != null && state.port != null
                ? String.valueOf(state.port)
                : System.getProperty("webview.explorer.port");
        String originsText = state != null && state.allowedOrigins != null && !state.allowedOrigins.isBlank()
                ? state.allowedOrigins
                : System.getProperty("webview.explorer.allowedOrigins");
        String tokenText = state != null && state.token != null && !state.token.isBlank()
                ? state.token
                : System.getProperty("webview.explorer.token");

        allowedOrigins = AllowedOrigins.of(originsText);
        configuredOriginsText = originsText == null ? "" : originsText.trim();
        token = tokenText == null ? "" : tokenText.trim();

        int port;
        String basePath = project.getBasePath();
        HostConfig.CustomServer custom = basePath == null
                ? HostConfig.customServer(Path.of("."))
                : HostConfig.customServer(Path.of(basePath));
        customServerBase = custom.present() ? custom.baseUrl() : null;
        if (!custom.problem().isEmpty()) {
            LOG.info("WebView HTTP bridge: " + custom.problem());
        }
        Integer explicitPort = null;
        if (portText != null && !portText.isBlank()) {
            try {
                explicitPort = Integer.parseInt(portText.trim());
            } catch (NumberFormatException e) {
                stateNote = "'" + portText + "' is not a port number; the bridge stays off";
                LOG.warn("WebView HTTP bridge: '" + portText + "' is not a port number; bridge stays off");
                return;
            }
        }
        // One resolution for every host: the setting the user made, else the port this checkout is currently
        // on (`.jcodebuddy/webview/host.json`, local and never in git), else the project's committed default
        // (`conf/webview.json` — optional, and there so a fresh clone needs no IDE configuration). The
        // fallback is DEFAULT_PORT: an unconfigured project still gets a working bridge; an existing
        // host.json or conf/webview.json still outranks it.
        HostConfig.RequestedPort resolved = basePath == null
                ? new HostConfig.RequestedPort(-1, "fallback", "")
                : HostConfig.requestedPort(Path.of(basePath), explicitPort, DEFAULT_PORT);
        if (!resolved.problem().isEmpty()) {
            LOG.info("WebView HTTP bridge: " + resolved.problem());
        }
        if (!resolved.configured() && customServerBase == null) {
            stateNote = "the bridge is off (neither the IDE setting, nor this checkout's "
                    + HostDescriptor.FILE_NAME + ", nor " + HostConfig.DIR + "/" + HostConfig.FILE_NAME
                    + " names a port)";
            LOG.info("WebView HTTP bridge is off (no port could be resolved)");
            return;
        }
        port = resolved.configured() ? resolved.port() : 0;
        stateNote = resolved.describe(Path.of(basePath));
        if (!stateNote.isEmpty()) {
            LOG.info("WebView HTTP bridge: " + stateNote);
        }
        startServer(port, false);
    }

    /**
     * Takes a port for this project, or declines to open an endpoint at all.
     *
     * <p>The binding happens inside the claim's attempt, and the server it created is handed back out of it:
     * a "check whether the port is free, then bind it" design leaves a window in which another process takes
     * the port between the two, and the port this method reports as free is then not the port it serves on.
     *
     * <p>Three outcomes that are not "serving on the port you configured" are all handled here: the next free
     * port when something unrelated holds it; nothing at all when another IDE already serves this project;
     * and an <b>error</b> when the project's port is pinned ({@code sticky} in its {@code host.json}) and could
     * not be taken — a pinned port is a choice, and quietly moving would be a lie about it.
     */
    private void startServer(int requestedPort) {
        startServer(requestedPort, false);
    }

    /**
     * Asks what to do when the configured port is busy. The answer is one of the option indexes:
     * {@code 0} use the next free port, {@code 1} open settings, {@code 2} cancel. Headless runs choose the
     * automatic path; there is nobody to ask.
     */
    private int askBusyPort(int port, @Nullable HostPortClaim.Occupant occupant) {
        if (ApplicationManager.getApplication().isHeadlessEnvironment() || project.isDisposed()) {
            return 0;
        }
        AtomicInteger choice = new AtomicInteger(2);
        Runnable show = () -> {
            String who = occupant == null ? "another process" : occupant.describe();
            int answer = Messages.showChooseDialog(project,
                    "Port " + port + " is already in use by " + who + ".\n\n"
                            + "Choose the next free port automatically, or open Settings and enter one.\n"
                            + "After saving the settings, the port check runs again.",
                    "WebView Explorer",
                    Messages.getQuestionIcon(),
                    BUSY_PORT_OPTIONS,
                    BUSY_PORT_OPTIONS[0]);
            choice.set(answer < 0 || answer >= BUSY_PORT_OPTIONS.length ? 2 : answer);
        };
        if (ApplicationManager.getApplication().isDispatchThread()) {
            show.run();
        } else {
            ApplicationManager.getApplication().invokeAndWait(show);
        }
        return choice.get();
    }

    /**
     * @param allowMove true when the user has already chosen "use the next free port"; the claim may then
     *                  move without another dialog
     */
    private void startServer(int requestedPort, boolean allowMove) {
        String basePath = project.getBasePath();
        if (basePath == null) {
            stateNote = "the project has no base path, so there is nowhere to publish a port";
            LOG.info("WebView HTTP bridge is off: the project has no base path");
            return;
        }
        Path projectRoot = Path.of(basePath);

        // The pin is a local property of the port this checkout uses, so it is read from the published state
        // and never from configuration. `null` means "this project has not pinned anything".
        HostDescriptor published = HostDescriptor.read(projectRoot);
        int previousPort = published != null ? published.port() : -1;
        boolean sticky = published != null && published.sticky();
        Integer stickyPort = sticky && published.port() > 0 ? published.port() : null;

        if (!allowMove && !sticky && requestedPort > 0 && !HostPortClaim.isBindable(requestedPort)) {
            HostPortClaim.Occupant occupant = HostPortClaim.occupantOf(requestedPort);
            if (occupant != null && occupant.servesSameProject(projectRoot)) {
                stateNote = "another webview host already serves this project: " + occupant.describe();
                LOG.info("WebView HTTP bridge: " + stateNote);
                return;
            }
            int choice = askBusyPort(requestedPort, occupant);
            if (choice == 0) {
                // The user chose the automatic path; let the claim take the next free port.
                startServer(requestedPort, true);
                return;
            }
            if (choice == 1) {
                stateNote = "port " + requestedPort + " is busy; the settings were opened";
                LOG.info("WebView HTTP bridge: " + stateNote);
                ApplicationManager.getApplication().invokeLater(() ->
                        ShowSettingsUtil.getInstance().showSettingsDialog(project,
                                WebViewSettingsConfigurable.class));
                return;
            }
            stateNote = "port " + requestedPort + " is busy; the bridge was not started";
            LOG.info("WebView HTTP bridge: " + stateNote);
            return;
        }

        // The server created by the attempt that succeeded. A bind failure on a taken port is classified by
        // asking the occupant what it is: "the port is busy" is not "a bridge is there".
        AtomicReference<HttpServer> claimed = new AtomicReference<>();
        HostPortClaim.Attempt attempt = port -> {
            try {
                claimed.set(HttpServer.create(
                        new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0));
                return new HostPortClaim.Try.Free();
            } catch (IOException e) {
                return new HostPortClaim.Try.Taken(HostPortClaim.occupantOf(port));
            }
        };

        HostPortClaim.Decision decision;
        try {
            decision = HostPortClaim.claim(projectRoot, requestedPort, stickyPort,
                    HostPortClaim.DEFAULT_ATTEMPTS, attempt, HostPortClaim::occupantOf);
        } catch (RuntimeException e) {
            stateNote = "could not decide which port to use: " + e.getMessage();
            LOG.warn("WebView HTTP bridge: could not decide which port to use", e);
            return;
        }

        if (decision.failed()) {
            stateNote = decision.reason();
            LOG.warn("WebView HTTP bridge is not started: " + decision.reason());
            notifyError(decision.reason());
            return;
        }
        if (decision.skipped()) {
            stateNote = decision.reason();
            LOG.info("WebView HTTP bridge is not started: " + decision.reason());
            return;
        }

        HttpServer created = claimed.get();
        if (created == null) {
            stateNote = "no server was created for the claimed port " + decision.port();
            LOG.warn("WebView HTTP bridge: " + stateNote);
            return;
        }
        stateNote = decision.reason();
        if (decision.moved() || decision.sticky()) {
            LOG.info("WebView HTTP bridge: " + decision.reason());
        }
        start(created, decision.port(), projectRoot, sticky, previousPort);
    }

    /**
     * Tells the reader that a pinned port could not be taken.
     *
     * <p>A dialog is the right weight for this and only this failure: the user pinned a port on purpose, the
     * bridge they expected is therefore <em>absent</em>, and a log line in an IDE's idea.log is not something
     * anyone reads while wondering why a page's links do nothing. It is guarded so a headless or already
     * disposed project simply records the sentence instead of throwing inside a service constructor.
     */
    private void notifyError(@NotNull String message) {
        try {
            if (ApplicationManager.getApplication().isHeadlessEnvironment() || project.isDisposed()) {
                return;
            }
            Messages.showErrorDialog(project, message, "WebView Explorer");
        } catch (RuntimeException | LinkageError e) {
            LOG.warn("WebView HTTP bridge: could not show the error dialog", e);
        }
    }

    /** Registers the routes, starts the claimed server and publishes the port. */
    private void start(@NotNull HttpServer created, int port, @NotNull Path projectRoot, boolean sticky,
                       int previousPort) {
        try {
            PageServer createdPageServer = new PageServer(projectRoot.toString());
            String createdPageToken = UUID.randomUUID().toString().replace("-", "");
            created.createContext("/", this::handle);
            // Long-lived SSE streams must not hold the server's only worker: `/api/v1/events` keeps a
            // response open for as long as the page is alive, so a single-thread executor would block
            // `/app`, `/source`, `/health` and even its own reconnect. A cached pool gives each stream its
            // own daemon thread and leaves the request routes responsive.
            ExecutorService createdExecutor = Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "webview-bridge-" + threadSequence.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            });
            created.setExecutor(createdExecutor);
            created.start();

            // `port` is 0 when the caller asked the operating system to choose. The actual port is what
            // must be published and used in URLs; using the request (0) made an on-demand server
            // unreachable and published "port 0".
            int actualPort = created.getAddress() != null ? created.getAddress().getPort() : port;
            server = created;
            executor = createdExecutor;
            pageServer = createdPageServer;
            pageToken = createdPageToken;
            boundPort = actualPort;
            // The pages this host serves are the pages it must drive: trust its own origin, as webviewd
            // does, in addition to whatever the settings name.
            String self = "http://127.0.0.1:" + actualPort + ",http://localhost:" + actualPort;
            allowedOrigins = AllowedOrigins.of(configuredOriginsText.isEmpty()
                    ? self : self + "," + configuredOriginsText);
            // Prepare the project's stable token before publishing: the descriptor names its path, and a
            // standalone page reads the secret from the same file. A read-only checkout simply leaves it unset.
            try {
                projectToken = resolveProjectToken(projectRoot);
            } catch (IOException tokenFailed) {
                LOG.warn("WebView HTTP bridge: could not prepare the project token: " + tokenFailed.getMessage());
            }
            publish(projectRoot, actualPort, sticky);
            rememberCurrentPortAndUrl(previousPort, actualPort, createdPageToken);
            LOG.info("WebView HTTP bridge listening on 127.0.0.1:" + actualPort
                    + (sticky ? " (pinned for this project)" : "")
                    + (allowedOrigins.isEmpty() && token.isEmpty()
                            ? " (denying every caller until an allowed origin or token is configured)"
                            : ""));
        } catch (RuntimeException e) {
            stateNote = "could not start on port " + port + ": " + e.getMessage();
            LOG.warn("WebView HTTP bridge could not start on port " + port, e);
        }
    }

    /**
     * Writes the bound port back into this project's IDE state and moves its remembered page URL to it.
     *
     * <p>{@code host.json} is the project's published port; the IDE's per-project setting is what the next
     * start asks for first. Updating both is what makes a port <b>stick</b>: a start that had to take the next
     * free port does not ask for the old one again and drift on every restart. The remembered app URL is
     * rewritten in the same step (port and current page token) so a restart restores the page on the port the
     * host is actually serving.</p>
     */
    private void rememberCurrentPortAndUrl(int previousPort, int actualPort, @NotNull String pageToken) {
        PluginStateService states = PluginStateService.getInstance(project);
        PluginStateService.State state = states.getState();
        if (state != null) {
            state.port = actualPort;
        }
        String lastUrl = states.getLastUrl();
        String updated = RememberedHostUrl.rewrite(lastUrl, previousPort, actualPort, pageToken);
        if (updated != null && !updated.equals(lastUrl)) {
            states.setLastUrl(updated);
            LOG.info("WebView app URL moved with the bridge port: " + updated);
        }
        // The State is what a restart restores, but an already-open tool window still holds the old URL.
        // Move it too: the port and page token in the old URL are dead after this process started.
        if (updated != null && !updated.isBlank()
                && (updated.startsWith("http://127.0.0.1:") || updated.startsWith("http://localhost:"))) {
            ApplicationManager.getApplication().invokeLater(() -> {
                var panel = hr.hrg.jetbrains.webview.toolWindow.WebViewService.getInstance(project).getPanel();
                if (panel == null) {
                    return;
                }
                String current = panel.currentUrl();
                if (current != null && !current.startsWith("http://127.0.0.1:")
                        && !current.startsWith("http://localhost:")) {
                    return;
                }
                if (!updated.equals(current)) {
                    LOG.info("WebView tool window moved to the current bridge URL: " + updated);
                    panel.load(updated);
                }
            });
        }
    }

    /**
     * Publishes the port in the project's {@code .jcodebuddy/webview/host.json}, beside the port the other
     * hosts publish, so a page, a script or a second editor finds it without being told.
     *
     * <p>{@code sticky} is carried through unchanged: this IDE did not decide whether the port is pinned, and
     * it must not silently unpin one that was.
     */
    private void publish(@NotNull Path projectRoot, int port, boolean sticky) {
        NavigatorService host = NavigatorService.getInstance(project);
        HostDescriptor.HostDetail detail = new HostDescriptor.HostDetail(host.name(), host.isAvailable(),
                host.lineNavigation(), host.lineNavigationNote());
        try {
            String tokenPath = HostDescriptor.directoryOf(projectRoot).resolve("token").toString();
            HostDescriptor.of(projectRoot, HostHealth.PLUGIN_JETBRAINS, ideName(), port, sticky, tokenPath,
                    new ArrayList<>(host.capabilities()), detail).write(projectRoot);
        } catch (IOException | RuntimeException e) {
            // A read-only checkout still serves pages: the descriptor is how other tools find this one, not a
            // precondition for it working.
            LOG.info("WebView HTTP bridge: could not publish the port in " + projectRoot + ": " + e.getMessage());
        }
    }

    /**
     * The project's own directory, as every document in this product spells it, or blank when the project has
     * none (the default project of a window with no folder open).
     */
    private @NotNull String projectPath() {
        String basePath = project.getBasePath();
        return basePath == null ? "" : basePath;
    }

    /**
     * The human name of the IDE this plugin is running in — "IntelliJ IDEA", "PyCharm", "RustRover".
     *
     * <p>Read from the platform rather than hard-coded, because the same plugin runs in all of them and a page
     * that says "which editor is serving this bridge" has to name the one the reader is actually in. The
     * fallback covers an environment that cannot answer the question, where an honest generic name beats a
     * crash in a service constructor.
     */
    private static @NotNull String ideName() {
        try {
            String name = ApplicationNamesInfo.getInstance().getFullProductName();
            return name == null || name.isBlank() ? HostHealth.IDE_JETBRAINS : name;
        } catch (RuntimeException | LinkageError e) {
            return HostHealth.IDE_JETBRAINS;
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path != null) {
            path = path.replaceAll("/+", "/");
        }

        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && allowedOrigins.allows(origin)) {
            // Browsers refuse a cross-origin response without these, so they are sent for an allowed
            // origin only; an unauthenticated caller gets no CORS grant.
            exchange.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
            exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, OPTIONS");
            exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "*");
        }

        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }

        if (PATH_HEALTH.equals(path)) {
            // Built by the shared HostHealth rather than assembled here: the three hosts used to answer with
            // three different documents, and a page could not tell which keys it would get. `ide` and
            // `project` are what let a second host for this project recognise this one and decline to open a
            // bridge of its own.
            String body = HostHealth.of(HostHealth.PLUGIN_JETBRAINS, ideName(), projectPath(), boundPort,
                    allowedOrigins.values().size(), !token.isEmpty(),
                    withWatch(NavigatorService.getInstance(project).capabilities())).toJson();
            send(exchange, 200, body, "application/json");
            return;
        }

        if (PATH_EVENTS.equals(path)) {
            handleEvents(exchange, origin);
            return;
        }

        if (path != null && path.startsWith(ServedPageUrls.LOCAL_PREFIX)) {
            handlePage(exchange, path);
            return;
        }

        if (path != null && (path.equals(TOOL_ROUTE) || path.startsWith(TOOL_ROUTE + "/"))) {
            handleToolApi(exchange, path, origin);
            return;
        }

        if (customServerBase != null && isProxied(path)) {
            proxyToCustomServer(exchange, path);
            return;
        }

        if (path != null && (path.equals("/app") || path.startsWith("/app/"))) {
            handleApp(exchange, path, origin);
            return;
        }

        if (path != null && path.startsWith("/source/")) {
            handleSource(exchange, path, origin);
            return;
        }

        if (path != null && path.startsWith("/lib/")) {
            handleLib(exchange, path, origin);
            return;
        }

        if (path != null && path.startsWith("/reports/")) {
            handleReports(exchange, path, origin);
            return;
        }

        if (path != null && path.startsWith(WRITE_PREFIX)) {
            handleWrite(exchange, path);
            return;
        }

        if (!PATH_OPEN.equals(path)) {
            send(exchange, 404, "Not Found", "text/plain");
            return;
        }

        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "Method Not Allowed", "text/plain");
            return;
        }

        if (!isAuthorized(exchange, origin)) {
            LOG.warn("WebView HTTP bridge: refused a request"
                    + (origin == null ? " with no Origin header" : " from origin " + origin)
                    + (token.isEmpty() ? " (no token configured)" : " (token missing or wrong)"));
            send(exchange, 403, "Forbidden: configure webview.explorer.allowedOrigins or webview.explorer.token",
                    "text/plain");
            return;
        }

        Map<String, String> params = parseQuery(exchange.getRequestURI().getQuery());
        String filePath = params.get("filePath");
        if (filePath == null || filePath.isBlank()) {
            send(exchange, 400, "Missing filePath parameter", "text/plain");
            return;
        }
        int line = parseInt(params.get("line"), 1);
        int column = parseInt(params.get("column"), 1);

        // Both transports go through the NavigatorService's shared funnel, so the rate limit is acquired
        // exactly once per request whichever way it arrived, and the reason a request failed is available
        // instead of being flattened into one 404.
        NavigationOutcome outcome = NavigatorService.getInstance(project).navigator()
                .open(filePath, line, column);
        if (outcome.succeeded()) {
            send(exchange, 200, "Opening " + filePath + ":" + line + ":" + column, "text/plain");
            return;
        }
        LOG.warn("WebView HTTP bridge: " + outcome.reason() + " for '" + filePath + "'"
                + (outcome.detail().isEmpty() ? "" : " (" + outcome.detail() + ")"));
        switch (outcome.reason()) {
            case RATE_LIMITED -> send(exchange, 429,
                    "Too Many Requests: " + outcome.detail(), "text/plain");
            case OUTSIDE_PROJECT -> send(exchange, 403,
                    "Forbidden: '" + filePath + "' is outside the project", "text/plain");
            case INVALID_PATH -> send(exchange, 400, "Missing filePath parameter", "text/plain");
            default -> send(exchange, 404, "Could not open " + filePath, "text/plain");
        }
    }

    private static Set<String> withWatch(Set<String> capabilities) {
        Set<String> all = new LinkedHashSet<>(capabilities);
        all.add("watch");
        return all;
    }

    /**
     * {@code GET /api/v1/events}: project file changes as server-sent events for the app shell.
     *
     * <p>Every app-serving host must provide this. The event source is the IDE's own VFS, so it covers
     * every project file the app can read — Markdown, source, configuration and assets — not only Java
     * sources. Generated/noise trees are filtered ({@code .jcodebuddy}, {@code target}, {@code build},
     * {@code node_modules}, ...). Each frame is one coalesced batch:
     * {@code event: change} with {@code {"paths":["README.md", ...]}}; {@code "*"} asks the app to refresh
     * everything. A comment every 20s keeps the connection alive.</p>
     */
    private void handleEvents(HttpExchange exchange, String origin) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "Method Not Allowed", "text/plain");
            return;
        }
        if (!isAuthorized(exchange, origin)) {
            send(exchange, 403, "Forbidden: the token or an allowed Origin is required", "text/plain");
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache, no-transform");
        exchange.getResponseHeaders().set("Connection", "keep-alive");
        exchange.sendResponseHeaders(200, 0);

        BlockingQueue<String> changed = new LinkedBlockingQueue<>();
        VirtualFileListener listener = new VirtualFileAdapter() {
            @Override
            public void contentsChanged(@NotNull VirtualFileEvent event) {
                offerChanged(event.getFile(), changed);
            }

            @Override
            public void fileCreated(@NotNull VirtualFileEvent event) {
                offerChanged(event.getFile(), changed);
            }

            @Override
            public void fileDeleted(@NotNull VirtualFileEvent event) {
                offerChanged(event.getFile(), changed);
            }

            @Override
            public void fileMoved(@NotNull VirtualFileMoveEvent event) {
                offerChanged(event.getFile(), changed);
            }
        };
        VirtualFileManager.getInstance().addVirtualFileListener(listener);
        try (OutputStream body = exchange.getResponseBody()) {
            body.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
            body.flush();
            while (true) {
                String first;
                try {
                    first = changed.poll(20, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (first == null) {
                    body.write(": keep-alive\n\n".getBytes(StandardCharsets.UTF_8));
                    body.flush();
                    continue;
                }
                Set<String> paths = new LinkedHashSet<>();
                paths.add(first);
                List<String> rest = new ArrayList<>();
                changed.drainTo(rest);
                paths.addAll(rest);
                body.write(("event: change\ndata: " + eventData(paths) + "\n\n")
                        .getBytes(StandardCharsets.UTF_8));
                body.flush();
            }
        } catch (IOException disconnected) {
            LOG.debug("WebView file-change stream closed: " + disconnected.getMessage());
        } finally {
            VirtualFileManager.getInstance().removeVirtualFileListener(listener);
            exchange.close();
        }
    }

    private void offerChanged(@Nullable VirtualFile file, @NotNull BlockingQueue<String> changed) {
        String base = project.getBasePath();
        if (base == null || file == null || file.isDirectory()) {
            return;
        }
        Path root = Path.of(base).toAbsolutePath().normalize();
        Path target = Path.of(file.getPath()).toAbsolutePath().normalize();
        if (!target.startsWith(root)) {
            return;
        }
        String relative = root.relativize(target).toString().replace('\\', '/');
        if (relative.isEmpty() || ignoredEventPath(relative)) {
            return;
        }
        changed.offer(relative);
    }

    private static boolean ignoredEventPath(@NotNull String relative) {
        return relative.startsWith(".git/") || relative.startsWith(".jcodebuddy/")
                || relative.startsWith(".gradle/") || relative.startsWith(".idea/")
                || relative.startsWith("node_modules/") || relative.startsWith("target/")
                || relative.startsWith("build/") || relative.startsWith("out/");
    }

    private static String eventData(@NotNull Set<String> paths) {
        StringBuilder json = new StringBuilder("{\"paths\":[");
        boolean first = true;
        for (String path : paths) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append('"').append(path.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return json.append("]}").toString();
    }

    /** {@code GET /lib/...} — the project's shared metadata lib, read-only. */
    private void handleLib(@NotNull HttpExchange exchange, @NotNull String path, String origin)
            throws IOException {
        if (!isAuthorized(exchange, origin) || !"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, isAuthorized(exchange, origin) ? 405 : 403, "Forbidden", "text/plain");
            return;
        }
        serveMetadataFile(exchange, metadataDirectory().resolve("lib"), path.substring("/lib/".length()));
    }

    /** {@code GET /reports/<id>/...} — generated report pages and their metadata, read-only. */
    private void handleReports(@NotNull HttpExchange exchange, @NotNull String path, String origin)
            throws IOException {
        if (!isAuthorized(exchange, origin)) {
            send(exchange, 403, "Forbidden", "text/plain");
            return;
        }
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "Method Not Allowed", "text/plain");
            return;
        }
        String rest = path.substring("/reports/".length());
        int slash = rest.indexOf('/');
        String id = slash < 0 ? rest : rest.substring(0, slash);
        Path dir = reportDirectory(id);
        if (dir == null) {
            send(exchange, 404, "Unknown report", "text/plain");
            return;
        }
        String relative = slash < 0 ? "index.html" : rest.substring(slash + 1);
        serveMetadataFile(exchange, dir, relative);
    }

    private Path metadataDirectory() {
        String base = project.getBasePath();
        return base == null ? Path.of(".jcodebuddy/metadata") : Path.of(base, ".jcodebuddy", "metadata");
    }

    @Nullable
    private Path reportDirectory(@Nullable String id) {
        if (id == null || id.isBlank() || !id.matches("[A-Za-z0-9._-]+")) {
            return null;
        }
        try {
            Path catalog = metadataDirectory().resolve("catalog.json");
            if (Files.isRegularFile(catalog)) {
                JsonObject root = JsonParser.parseString(Files.readString(catalog, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                for (JsonElement element : root.getAsJsonArray("reports")) {
                    JsonObject entry = element.getAsJsonObject();
                    if (id.equals(entry.has("report") ? entry.get("report").getAsString() : "")) {
                        String manifest = entry.has("manifest") ? entry.get("manifest").getAsString() : "";
                        int slash = manifest.lastIndexOf('/');
                        if (slash > 0) {
                            return metadataDirectory().resolve(manifest.substring(0, slash));
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall through to the direct report directory.
        }
        Path direct = metadataDirectory().resolve(id);
        return Files.isDirectory(direct) ? direct : null;
    }

    private void serveMetadataFile(@NotNull HttpExchange exchange, @NotNull Path root, @NotNull String relative)
            throws IOException {
        PageServer current = pageServer;
        if (current == null) {
            send(exchange, 404, "No page server is running", "text/plain");
            return;
        }
        String path = relative.isEmpty() ? "index.html" : relative;
        if (path.endsWith("/")) {
            path += "index.html";
        }
        String projectRelative = projectRelativeOf(root.resolve(path).normalize());
        if (projectRelative == null) {
            send(exchange, 404, "Not Found", "text/plain");
            return;
        }
        if (projectRelative.endsWith(".json") || projectRelative.endsWith(".html")) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
        }
        PageServer.Response response = current.serve(PageServer.ROUTE_PREFIX + projectRelative, null);
        sendBytes(exchange, response.httpStatus(), response.contentType(), response.body());
    }

    @Nullable
    private String projectRelativeOf(Path file) {
        String base = project.getBasePath();
        if (base == null) {
            return null;
        }
        Path root = Path.of(base).toAbsolutePath().normalize();
        Path target = file.toAbsolutePath().normalize();
        return target.startsWith(root) ? root.relativize(target).toString().replace('\\', '/') : null;
    }

    /**
     * {@code GET /app/?openFile=<project-relative>} and its assets. The app is derived output in
     * {@code .jcodebuddy/app}; the query is read by the app, not the host.
     */
    private void handleApp(@NotNull HttpExchange exchange, @NotNull String path, String origin)
            throws IOException {
        // The app is derived output. Its pages are readable without a token (a link or an address-bar
        // navigation carries no Origin); the token is injected into each HTML page and protects the tool
        // calls and the source namespaces. That is what lets links that forget the token keep working.
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "Method Not Allowed", "text/plain");
            return;
        }
        String relative = path.startsWith("/app/") ? path.substring("/app/".length()) : "index.html";
        serveProjectRelative(exchange, ".jcodebuddy/app/" + relative);
    }

    /** {@code GET /source/<project-relative>} — the app's read-only source view. */
    private void handleSource(@NotNull HttpExchange exchange, @NotNull String path, String origin)
            throws IOException {
        if (!isAuthorized(exchange, origin)) {
            send(exchange, 403, "Forbidden", "text/plain");
            return;
        }
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "Method Not Allowed", "text/plain");
            return;
        }
        serveProjectRelative(exchange, path.substring("/source/".length()));
    }

    private void serveProjectRelative(@NotNull HttpExchange exchange, @NotNull String relative)
            throws IOException {
        PageServer current = pageServer;
        if (current == null) {
            send(exchange, 404, "No page server is running", "text/plain");
            return;
        }
        if (relative.isEmpty() || relative.endsWith("/")) {
            relative += "index.html";
        }
        if (relative.endsWith(".json") || relative.endsWith(".html")) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
        }
        PageServer.Response response = current.serve(PageServer.ROUTE_PREFIX + relative, null);
        byte[] body = relative.startsWith(".jcodebuddy/app/") && relative.endsWith(".html")
                ? withTokenScript(response.body(), response.contentType(), tokenForPages())
                : response.body();
        sendBytes(exchange, response.httpStatus(), response.contentType(), body);
    }

    /** The token a page served by this host carries: the generated page token, or the configured one. */
    private @NotNull String tokenForPages() {
        return !pageToken.isEmpty() ? pageToken : token;
    }

    /**
     * Injects the host token into an HTML page before its own scripts run, under the key the pages read
     * ({@code jcodebuddy.token}). The page's tool calls need a token; the page does not need it in its URL
     * and a link that forgets it still works.
     */
    private static byte[] withTokenScript(byte[] body, @Nullable String contentType, @Nullable String token) {
        if (token == null || token.isBlank() || contentType == null
                || !contentType.toLowerCase(Locale.ROOT).startsWith("text/html")) {
            return body;
        }
        String html = new String(body, StandardCharsets.UTF_8);
        String script = "<script>try{localStorage.setItem('jcodebuddy.token',"
                + new JsonPrimitive(token) + ")}catch(e){}</script>";
        int insert = 0;
        int head = indexOfIgnoreCase(html, "<head");
        if (head >= 0) {
            int close = html.indexOf('>', head);
            if (close >= 0) {
                insert = close + 1;
            }
        } else {
            int firstScript = indexOfIgnoreCase(html, "<script");
            insert = firstScript >= 0 ? firstScript : 0;
        }
        return (html.substring(0, insert) + script + html.substring(insert)).getBytes(StandardCharsets.UTF_8);
    }

    private static int indexOfIgnoreCase(@NotNull String text, @NotNull String needle) {
        return text.toLowerCase(Locale.ROOT).indexOf(needle.toLowerCase(Locale.ROOT));
    }

    private static final HttpClient PROXY_CLIENT = HttpClient.newHttpClient();

    private static boolean isProxied(@Nullable String path) {
        if (path == null) {
            return false;
        }
        // The app and the metadata transport belong to the JS backend. /source, /lib and /reports are the
        // webview host's static contract and stay local even when a custom server is configured.
        return path.equals("/app") || path.startsWith("/app/")
                || path.startsWith("/api/v1/metadata/");
    }

    /**
     * Proxies one page/data request to the devrig server. Editor routes are checked before this
     * method, so {@code /open}, {@code /health} and the write API always stay on this IDE's port.
     */
    private void proxyToCustomServer(@NotNull HttpExchange exchange, @NotNull String path)
            throws IOException {
        String query = exchange.getRequestURI().getRawQuery();
        String rawPath = exchange.getRequestURI().getRawPath();
        String target = customServerBase + (rawPath.startsWith("/") ? rawPath.substring(1) : rawPath)
                + (query == null ? "" : "?" + query);
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(target));
            HttpRequest request;
            if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                request = builder.method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
            } else if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "Method Not Allowed", "text/plain");
                return;
            } else {
                request = builder.GET().build();
            }
            HttpResponse<java.io.InputStream> response = PROXY_CLIENT.send(request,
                    HttpResponse.BodyHandlers.ofInputStream());
            String type = response.headers().firstValue("content-type")
                    .orElse("application/octet-stream");
            exchange.getResponseHeaders().set("Content-Type", type);
            response.headers().firstValue("cache-control")
                    .ifPresent(value -> exchange.getResponseHeaders().set("Cache-Control", value));
            response.headers().firstValue("etag")
                    .ifPresent(value -> exchange.getResponseHeaders().set("ETag", value));
            exchange.sendResponseHeaders(response.statusCode(), 0);
            try (var body = response.body(); var out = exchange.getResponseBody()) {
                body.transferTo(out);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            send(exchange, 502, "Bad Gateway", "text/plain");
        } catch (IOException | RuntimeException e) {
            send(exchange, 502, "Bad Gateway: " + e.getMessage(), "text/plain");
        }
    }

    /**
     * {@code GET /page/<token>/<project-relative path>}: a page and the sibling assets it loads.
     *
     * <p>The token is a capability, not a secret the page has to send on every request: every relative
     * asset URL resolves under the same segment, so the browser carries it automatically. The file
     * decision is core's {@link PageServer}, which confines every read to the project and supplies the MIME
     * table — this handler only checks the method and the token, and writes the bytes.</p>
     */
    private void handlePage(@NotNull HttpExchange exchange, @NotNull String path) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "Method Not Allowed", "text/plain");
            return;
        }
        String prefix = ServedPageUrls.LOCAL_PREFIX + pageToken + "/";
        if (!path.startsWith(prefix)) {
            send(exchange, 403, "Forbidden: this page URL is not valid in this session", "text/plain");
            return;
        }
        PageServer current = pageServer;
        if (current == null) {
            send(exchange, 404, "No page server is running", "text/plain");
            return;
        }
        String relative = path.substring(prefix.length());
        PageServer.Response response = current.serve(PageServer.ROUTE_PREFIX + relative, null);
        byte[] body = relative.endsWith(".html")
                ? withTokenScript(response.body(), response.contentType(), pageToken)
                : response.body();
        sendBytes(exchange, response.httpStatus(), response.contentType(), body);
    }

    /**
     * The write routes ({@code /api/v1/applyEdit|diff|undo|redo}).
     *
     * <p>Two rules differ from {@code /open} on purpose. The method is {@code POST}, because these routes change
     * something. And the caller must present the **token** — an allowed {@code Origin} is not enough — for the
     * reason plan D8 gives: any page in the reader's browser shares the origin rule, while a page served by this
     * bridge can hold the secret.
     *
     * <p>The routing itself (buffer or disk, the digest guard, the statuses) is core's {@link WriteSurface},
     * shared with the standalone host, so the two hosts cannot drift into answering differently.
     */
    private void handleWrite(@NotNull HttpExchange exchange, @NotNull String path) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            send(exchange, 405, "Method Not Allowed", "text/plain");
            return;
        }
        // The agent refreshes files it just wrote through a loopback-only request. The route is
        // path-jailed and changes no bytes; external callers still need the token.
        if (path.equals("/api/v1/refresh") && isLoopback(exchange)) {
            refreshFiles(exchange, new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            return;
        }
        if (!isAuthorizedWrite(exchange)) {
            LOG.warn("WebView HTTP bridge: refused a write to " + path
                    + (token.isEmpty() ? " (no token configured)" : " (token missing or wrong)"));
            send(exchange, 403, "Forbidden: the token is required for state-changing routes", "text/plain");
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (path.equals("/api/v1/refresh")) {
            refreshFiles(exchange, body);
            return;
        }
        WriteSurface surface = writeSurface();
        WriteSurface.Answer answer = switch (path) {
            case "/api/v1/applyEdit" -> surface.applyEdit(body);
            case "/api/v1/diff" -> surface.diff(body);
            case "/api/v1/undo" -> surface.undo(body);
            case "/api/v1/redo" -> surface.redo(body);
            default -> null;
        };
        if (answer == null) {
            send(exchange, 404, "Not Found", "text/plain");
            return;
        }
        if (!answer.ok()) {
            LOG.warn("WebView HTTP bridge: " + path + " refused with " + answer.status());
        }
        send(exchange, answer.status(), answer.body(), "application/json");
    }

    /**
     * Refresh open documents after a tool wrote the file on disk. The agent writes through its own
     * coordinator, not this bridge's buffer edit route, so the IDE's VFS poll can race the user's next
     * keystroke. The route is token-protected like the other write routes; a modified buffer is left alone
     * rather than silently overwritten.
     */
    private void refreshFiles(@NotNull HttpExchange exchange, @NotNull String body) throws IOException {
        Set<String> paths = new LinkedHashSet<>();
        try {
            JsonObject request = JsonParser.parseString(body).getAsJsonObject();
            JsonElement list = request.get("paths");
            if (list != null && list.isJsonArray()) {
                for (JsonElement element : list.getAsJsonArray()) paths.add(element.getAsString());
            } else if (request.has("path")) {
                paths.add(request.get("path").getAsString());
            }
        } catch (RuntimeException malformed) {
            send(exchange, 400, "{\"error\":\"invalid refresh body\"}", "application/json");
            return;
        }
        String root = project.getBasePath();
        int refreshed = 0;
        if (root != null) {
            Path projectRoot = Path.of(root).toAbsolutePath().normalize();
            for (String raw : paths) {
                Path absolute;
                try {
                    absolute = Path.of(raw).toAbsolutePath().normalize();
                } catch (RuntimeException invalid) {
                    continue;
                }
                if (!absolute.startsWith(projectRoot)) continue;
                VirtualFile file = LocalFileSystem.getInstance().findFileByPath(absolute.toString());
                if (file == null || !file.isValid()) continue;
                ApplicationManager.getApplication().invokeAndWait(() -> {
                    file.refresh(false, false);
                    Document document = FileDocumentManager.getInstance().getDocument(file);
                    if (document != null && !FileDocumentManager.getInstance().isFileModified(file)) {
                        FileDocumentManager.getInstance().reloadFromDisk(document);
                    }
                });
                refreshed++;
            }
        }
        send(exchange, 200, "{\"refreshed\":" + refreshed + "}", "application/json");
    }

    /**
     * The write surface for this project, built once: core's {@link EditService} over the project root, sharing
     * the bridge's own rate limiter with navigation, and driving {@link NavigatorService} as the editor host so a
     * page's edit lands in the IDE's buffer when it can.
     */
    private @NotNull WriteSurface writeSurface() {
        WriteSurface current = writeSurface;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (writeSurface == null) {
                NavigatorService hosts = NavigatorService.getInstance(project);
                EditService edits = new EditService(project.getBasePath(),
                        new CheckpointStore(), hosts.rateLimiter());
                writeSurface = new WriteSurface(edits, hosts);
            }
            return writeSurface;
        }
    }

    /**
     * DEC-053's tool API: the descriptors under {@code <project>/.jcodebuddy/ipc/}, one call route and one SSE
     * route per tool.
     *
     * <p>The list is a read — an allowed Origin or the token, like {@code /open}. A call and a stream can
     * change what the tool does (rebuild, stop watching), so they use the token-only rule this host already
     * has for state-changing routes. The wire format, the discovery and the SSE frame belong to
     * {@link ToolProxy}, so this host only translates HTTP.</p>
     */
    private void handleToolApi(@NotNull HttpExchange exchange, @NotNull String path, @Nullable String origin)
            throws IOException {
        String base = project.getBasePath();
        if (base == null || base.isBlank()) {
            send(exchange, 400, "The project has no base directory", "text/plain");
            return;
        }
        Path projectRoot = Path.of(base);
        if (path.equals(TOOL_ROUTE) || path.equals(TOOL_ROUTE + "/")) {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "Method Not Allowed", "text/plain");
                return;
            }
            if (!isAuthorized(exchange, origin)) {
                send(exchange, 403, "Forbidden: the token or an allowed Origin is required", "text/plain");
                return;
            }
            ToolProxy.Answer answer = ToolProxy.list(projectRoot);
            send(exchange, answer.status(), answer.body(), "application/json");
            return;
        }
        String tail = path.startsWith(TOOL_ROUTE + "/") ? path.substring(TOOL_ROUTE.length() + 1) : "";
        int slash = tail.indexOf('/');
        String tool = slash <= 0 ? "" : tail.substring(0, slash);
        String action = slash <= 0 ? "" : tail.substring(slash + 1);
        if ("call".equals(action)) {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "Method Not Allowed", "text/plain");
                return;
            }
            if (!isAuthorizedWrite(exchange)) {
                send(exchange, 403, "Forbidden: the token is required for a tool call", "text/plain");
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            ToolProxy.Answer answer = ToolProxy.call(projectRoot, tool, body);
            send(exchange, answer.status(), answer.body(), "application/json");
            return;
        }
        if ("events".equals(action)) {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "Method Not Allowed", "text/plain");
                return;
            }
            if (!isAuthorizedWrite(exchange)) {
                send(exchange, 403, "Forbidden: the token is required for a tool stream", "text/plain");
                return;
            }
            streamToolEvents(exchange, projectRoot, tool);
            return;
        }
        send(exchange, 404, "Not Found", "text/plain");
    }

    /**
     * The SSE half: {@code GET /api/tools/<tool>/events}. The token is accepted in the query because
     * EventSource cannot set a header, and {@code Last-Event-ID} wins over {@code ?since=} so a reconnect
     * resumes at the last line the page rendered.
     */
    private void streamToolEvents(@NotNull HttpExchange exchange, @NotNull Path projectRoot, String tool)
            throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getQuery());
        Long since = parseLong(query.get("since"));
        Long lastEventId = parseLong(exchange.getRequestHeaders().getFirst("Last-Event-ID"));
        if (lastEventId != null) {
            since = lastEventId;
        }
        OutputStream[] body = new OutputStream[1];
        AtomicBoolean closed = new AtomicBoolean();
        AtomicReference<ToolProxy.Stream> stream = new AtomicReference<>();
        ToolProxy.Start start = ToolProxy.start(projectRoot, tool, query.get("topic"), since, frame -> {
            if (!closed.get() && body[0] != null) {
                writeToolFrame(body[0], frame);
            }
        });
        if (start.refused()) {
            send(exchange, start.refusal().status(), start.refusal().body(), "application/json");
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, 0);
        OutputStream out = exchange.getResponseBody();
        body[0] = out;
        stream.set(start.stream());
        keepToolAlive(out, closed, stream);
        try {
            while (!closed.get()) {
                start.stream().pump();
            }
        } catch (IOException ended) {
            // The tool or the browser went away; ending the stream is how EventSource learns to retry.
        } finally {
            closed.set(true);
            start.stream().close();
            synchronized (out) {
                try {
                    out.close();
                } catch (IOException ignored) {
                    // The browser may already have closed it.
                }
            }
        }
    }

    /** Writes an SSE comment every keep-alive interval; a failed write ends the stream. */
    private static void keepToolAlive(OutputStream out, AtomicBoolean closed,
                                      AtomicReference<ToolProxy.Stream> stream) {
        Thread thread = new Thread(() -> {
            while (!closed.get()) {
                try {
                    Thread.sleep(15_000L);
                } catch (InterruptedException interrupted) {
                    return;
                }
                if (closed.get()) {
                    return;
                }
                try {
                    writeToolFrame(out, ": keep-alive\n\n");
                } catch (IOException gone) {
                    closed.set(true);
                    ToolProxy.Stream current = stream.get();
                    if (current != null) {
                        current.close();
                    }
                    return;
                }
            }
        }, "webview-jetbrains-tool-events-keepalive");
        thread.setDaemon(true);
        thread.start();
    }

    private static void writeToolFrame(OutputStream out, String frame) throws IOException {
        byte[] bytes = frame.getBytes(StandardCharsets.UTF_8);
        synchronized (out) {
            out.write(bytes);
            out.flush();
        }
    }

    private static Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException malformed) {
            return null;
        }
    }

    /**
     * The project's stable token: the value already in {@code .jcodebuddy/webview/token} when there is one,
     * else a fresh one generated and written there. It belongs to the project rather than to this process, so
     * an IDE restart keeps the same secret and a page served outside the host keeps working with it.
     */
    private static @NotNull String resolveProjectToken(@NotNull Path projectRoot) throws IOException {
        Path tokenFile = HostDescriptor.directoryOf(projectRoot).resolve("token");
        if (Files.isRegularFile(tokenFile)) {
            String existing = Files.readString(tokenFile, StandardCharsets.UTF_8).trim();
            if (!existing.isEmpty()) {
                return existing;
            }
        }
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Files.createDirectories(tokenFile.getParent());
        Files.writeString(tokenFile, token + System.lineSeparator(), StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(tokenFile, Set.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Not a POSIX filesystem (Windows has no such permission model): the file sits in the project the
            // user already owns, exactly as webviewd and the Eclipse host document.
        }
        return token;
    }

    /** The token-only rule for a state-changing route. */
    private boolean isLoopback(@NotNull HttpExchange exchange) {
        if (!(exchange.getRemoteAddress() instanceof InetSocketAddress remote)) return false;
        return remote.getAddress() != null && remote.getAddress().isLoopbackAddress();
    }

    private boolean isAuthorizedWrite(@NotNull HttpExchange exchange) {
        String supplied = exchange.getRequestHeaders().getFirst("X-WebView-Token");
        if (supplied == null) {
            supplied = parseQuery(exchange.getRequestURI().getQuery()).get("token");
        }
        if (supplied == null || supplied.isBlank()) {
            return false;
        }
        // The configured token authorizes an external caller; the project's own token file authorizes a page
        // served outside this host; the per-server page token authorizes a page this host opened (its own URL
        // carries it), so a page needs no manual setup to use its buttons.
        return (!token.isEmpty() && token.equals(supplied))
                || (!projectToken.isEmpty() && projectToken.equals(supplied))
                || (!pageToken.isEmpty() && pageToken.equals(supplied));
    }

    /**
     * A caller is authorized when it presents the configured token, the project's own token, a page token
     * this host issued, or an Origin the allow-list names. With none of those, nothing is authorized.
     */
    private boolean isAuthorized(@NotNull HttpExchange exchange, @Nullable String origin) {
        String supplied = exchange.getRequestHeaders().getFirst("X-WebView-Token");
        if (supplied == null) {
            supplied = parseQuery(exchange.getRequestURI().getQuery()).get("token");
        }
        if (supplied != null && !supplied.isBlank()) {
            // The configured token is for an external caller, the project token for a page served outside
            // this host, and the page token for a page this host opened (its own URL carries it).
            if ((!token.isEmpty() && token.equals(supplied))
                    || (!projectToken.isEmpty() && projectToken.equals(supplied))
                    || (!pageToken.isEmpty() && pageToken.equals(supplied))) {
                return true;
            }
        }
        return allowedOrigins.allows(origin);
    }

    private static void send(@NotNull HttpExchange exchange, int status, @NotNull String body,
                             @NotNull String contentType) throws IOException {
        sendBytes(exchange, status, contentType, body.getBytes(StandardCharsets.UTF_8));
    }

    /** A response with bytes behind it: a page, its JavaScript, its JSON model, a stylesheet. */
    private static void sendBytes(@NotNull HttpExchange exchange, int status, @NotNull String contentType,
                                  byte[] body) throws IOException {
        String type = contentType.startsWith("text/") || contentType.contains("json")
                ? contentType + "; charset=utf-8" : contentType;
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static int parseInt(@Nullable String text, int fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static @NotNull Map<String, String> parseQuery(@Nullable String query) {
        Map<String, String> params = new HashMap<>();
        if (query == null || query.isEmpty()) {
            return params;
        }
        for (String pair : query.split("&")) {
            int equals = pair.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            String name = URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8);
            String value = URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8);
            params.put(name, value);
        }
        return params;
    }
}
