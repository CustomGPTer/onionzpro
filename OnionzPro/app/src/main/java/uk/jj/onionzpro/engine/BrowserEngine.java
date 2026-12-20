// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro.engine;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;
import android.system.ErrnoException;
import android.system.StructStat;
import java.io.File;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.json.JSONObject;
import org.mozilla.gecko.EventDispatcher;
import org.mozilla.gecko.util.GeckoBundle;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.ContentBlocking;
import org.mozilla.geckoview.GeckoPreferenceController;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.StorageController;
import org.mozilla.geckoview.TorAndroidIntegration;
import org.mozilla.geckoview.TorConnectStage;
import org.mozilla.geckoview.TorConnectStageName;
import org.mozilla.geckoview.TorSettings;
import org.mozilla.geckoview.WebExtension;
import uk.jj.onionzpro.DestinationPolicy;

/** Coordinates one isolated runtime. Web traffic is disabled until both policy layers acknowledge. */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class BrowserEngine {
    public enum Scope { OFF, ONION, ABOUT }
    public enum Stage { STARTING, CONNECTING, VERIFYING, READY, CLEANING, BLOCKED, IDLE }
    public interface Listener { void changed(); }

    private static final String EXTENSION_ID = "onion-guard@onionzpro.local";
    private static final String CHANNEL = "onionz_guard";
    private static final int PROTOCOL = 5;
    private static final long CONTACT_LIMIT = 2200;
    private static final long WATCHDOG_MS = 250;
    private static final long ROUTE_LIMIT = 4500;
    private static final long STARTUP_LIMIT = 50000;
    private static final long CONNECTION_LIMIT = 100000;
    private static final String SETTINGS_GET = "GeckoView:Tor:SettingsGet";
    private static final String SETTINGS_SET = "GeckoView:Tor:SettingsSet";
    private static final List<String> STATIC_PREFS = Arrays.asList(
        "network.proxy.failover_direct", "network.proxy.no_proxies_on", "network.proxy.socks_remote_dns",
        "network.trr.mode", "network.dns.disablePrefetch", "media.peerconnection.enabled",
        "network.http.http3.enable", "network.websocket.enabled", "network.webtransport.enabled",
        "dom.serviceWorkers.enabled", "geo.enabled", "privacy.resistFingerprinting",
        "privacy.firstparty.isolate", "browser.cache.disk.enable", "network.cookie.cookieBehavior.pbmode",
        "browser.ml.enable", "browser.ml.modelHubRootUrl", "browser.ml.chat.enabled", "browser.ml.linkPreview.enabled",
        "toolkit.telemetry.enabled", "toolkit.telemetry.unified", "toolkit.telemetry.server",
        "datareporting.healthreport.uploadEnabled", "datareporting.policy.dataSubmissionEnabled", "app.update.enabled",
        "extensions.update.enabled", "media.hls.enabled", "gfx.downloadable_fonts.enabled");
    private static final List<String> ROUTE_PREFS = Arrays.asList(
        "network.proxy.type", "network.proxy.socks", "network.proxy.socks_version",
        "network.proxy.socks_remote_dns", "network.proxy.failover_direct", "network.proxy.no_proxies_on",
        "network.trr.mode", "network.trr.uri", "network.trr.bootstrapAddress",
        "network.dns.disablePrefetch", "network.dns.disablePrefetchFromHTTPS", "network.prefetch-next",
        "network.predictor.enabled", "network.http.speculative-parallel-limit", "network.http.http3.enable",
        "network.http.altsvc.enabled", "network.webtransport.enabled", "media.peerconnection.enabled");

    private static BrowserEngine instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> scripts = new HashSet<>();
    private final Set<String> rememberedScripts = new HashSet<>();
    private final GeckoRuntime runtime;
    private final uk.jj.onionzpro.NetworkGuard network;
    private final TorAndroidIntegration tor;
    private final JSONObject prefs;
    private final File socks;
    private final ArrayList<Consumer<Boolean>> clearCallbacks = new ArrayList<>();
    private Listener listener;
    private GeckoSession startupWindow;
    private TorConnectStageName torStage;
    private volatile Scope scope = Scope.OFF;
    private volatile boolean prefsReady;
    private volatile boolean routeReady;
    private volatile boolean privateAllowed;
    private volatile boolean torReady;
    private volatile boolean broken;
    private volatile boolean clearing;
    private boolean cleanupRequired;
    private boolean bridgeWrite;
    private boolean quiescing;
    private boolean connectInFlight;
    private boolean providerActive;
    private boolean recoverable;
    private boolean bridgesLoaded;
    private String[] restoreBridges;
    private long attempt;
    private long routeEpoch;
    private long clearEpoch;
    private long suspendEpoch;
    private long bridgeEpoch;
    private long deadline;
    private long routeReadStarted;
    private boolean routeReading;
    private volatile long routeChecked;
    private volatile long routeInode = -1;
    private volatile long generation = 1;
    private volatile long acknowledged = -1;
    private volatile long lastContact;
    private int progress;
    private volatile boolean startupPaint;
    private boolean mediaBlocked;
    private boolean readyShown;
    private String browserOrigin = "";
    private static final class ArchiveAdmission {
        final String service;
        final Runnable cancel;
        ArchiveAdmission(String service, Runnable cancel) {
            this.service = service;
            this.cancel = cancel;
        }
    }
    private final java.util.concurrent.ConcurrentHashMap<Object, ArchiveAdmission> archiveAdmissions =
        new java.util.concurrent.ConcurrentHashMap<>();
    private String failure = "";

    public static BrowserEngine get(Context context) throws Exception {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Main thread required");
        if (instance == null) instance = new BrowserEngine(context.getApplicationContext());
        return instance;
    }

    public static BrowserEngine existing() { return instance; }
    public static void clearPreviousProfiles(Context context) throws IOException { BrowserFiles.cleanStale(context); }

    private BrowserEngine(Context context) throws Exception {
        network = ((uk.jj.onionzpro.OnionzApplication) context).getNetworkGuard();
        socks = new File(context.getFilesDir(), "tor-ipc/socks-ipc");
        File profile = new File(BrowserFiles.parent(context), UUID.randomUUID().toString());
        if (!profile.mkdirs()) throw new IOException("Private profile setup failed");
        try (var input = context.getAssets().open("browser-prefs.json")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            for (int read; (read = input.read(chunk)) != -1;) {
                if (out.size() + read > 32768) throw new IOException("Unrecognised engine preferences");
                out.write(chunk, 0, read);
            }
            prefs = new JSONObject(out.toString("UTF-8"));
        }
        File yamlFile = new File(profile, "engine-config.yaml");
        StringBuilder yaml = new StringBuilder("prefs:\n");
        for (Iterator<String> keys = prefs.keys(); keys.hasNext();) {
            String key = keys.next();
            Object value = prefs.get(key);
            yaml.append("  ").append(JSONObject.quote(key)).append(": ")
                .append(value instanceof String ? JSONObject.quote((String) value) : value).append('\n');
        }
        Files.write(yamlFile.toPath(), yaml.toString().getBytes(StandardCharsets.UTF_8));
        ContentBlocking.Settings cb = (ContentBlocking.Settings) new ContentBlocking.Settings.Builder()
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY)
            .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY)
            .safeBrowsing(0).contentBlockingDatabase(false).build();
        GeckoRuntimeSettings settings = (GeckoRuntimeSettings) new GeckoRuntimeSettings.Builder()
            .arguments(new String[]{"-profile", profile.getAbsolutePath()})
            .configFilePath(yamlFile.getAbsolutePath())
            .remoteDebuggingEnabled(false).debugLogging(false).consoleOutput(false)
            .javaScriptEnabled(true).loginAutofillEnabled(false).aboutConfigEnabled(false)
            .appZygoteProcessEnabled(false).isolatedProcessEnabled(true).contentBlocking(cb).build();
        runtime = GeckoRuntime.create(context, settings);
        runtime.notifyTelemetryPrefChanged(false);
        tor = runtime.getTorIntegrationController();
        tor.registerBootstrapStateChangeListener(new TorAndroidIntegration.BootstrapStateChangeListener() {
            public void onBootstrapProgress(double value, boolean warnings) {
                progress = (int) value;
                changed();
            }
            public void onBootstrapStageChange(TorConnectStage state) {
                torStage = state.name;
                boolean wasReady = torReady;
                torReady = scope != Scope.OFF && providerActive && Boolean.TRUE.equals(state.isBootstrapped());
                if (wasReady != torReady) {
                    ++routeEpoch;
                    routeReady = false;
                    routeReading = false;
                    invalidate();
                    if (torReady) verifyRoute();
                }
                if (scope != Scope.OFF && !quiescing && !broken) {
                    if (torStage == TorConnectStageName.ProviderStopped) {
                        providerActive = false;
                        connectionFailure("tor_provider_stopped");
                    } else if (torStage == TorConnectStageName.Start) {
                        providerActive = false;
                        connect();
                    } else if (torStage == TorConnectStageName.FinalError ||
                            torStage == TorConnectStageName.ChooseRegion ||
                            torStage == TorConnectStageName.RegionNotFound ||
                            torStage == TorConnectStageName.Offline) {
                        connectionFailure("tor_connect");
                    }
                }
                changed();
            }
        });
        startInertWindow();
        GeckoPreferenceController.getGeckoPrefs(STATIC_PREFS).accept(value -> {
            if (!(value instanceof List) || ((List) value).size() != STATIC_PREFS.size()) {
                fail("preference_count");
                return;
            }
            Set<String> seen = new HashSet<>();
            for (Object item : (List) value) {
                GeckoPreferenceController.GeckoPreference pref = (GeckoPreferenceController.GeckoPreference) item;
                if (!STATIC_PREFS.contains(pref.pref) || !seen.add(pref.pref) ||
                    !String.valueOf(prefs.opt(pref.pref)).equals(String.valueOf(pref.getValue()))) {
                    fail("preference_value");
                    return;
                }
            }
            prefsReady = true;
            invalidate();
        }, error -> fail("preferences_unavailable"));
        runtime.getWebExtensionController().ensureBuiltIn("resource://android/assets/onion-guard/", EXTENSION_ID)
            .accept(value -> {
                WebExtension extension = (WebExtension) value;
                bind(extension);
                runtime.getWebExtensionController().setAllowedInPrivateBrowsing(extension, true)
                    .accept(updated -> {
                        bind((WebExtension) updated);
                        privateAllowed = true;
                        invalidate();
                    }, error -> fail("private_guard_permission"));
            }, error -> fail("extension_install"));
        main.postDelayed(() -> {
            if (!prefsReady || !privateAllowed || !startupPaint) fail("protection_startup_timeout");
        }, STARTUP_LIMIT);
        main.postDelayed(watchdog, WATCHDOG_MS);
    }

    private void startInertWindow() {
        startupWindow = new GeckoSession(new GeckoSessionSettings.Builder()
            .usePrivateMode(true).allowJavascript(false).suspendMediaWhenInactive(true).build());
        startupWindow.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            public GeckoResult onLoadRequest(GeckoSession session, LoadRequest request) {
                return GeckoResult.fromValue("about:blank".equals(request.uri) ? AllowOrDeny.ALLOW : AllowOrDeny.DENY);
            }
            public GeckoResult onSubframeLoadRequest(GeckoSession session, LoadRequest request) {
                return GeckoResult.fromValue(AllowOrDeny.DENY);
            }
            public GeckoResult onNewSession(GeckoSession session, String uri) { return GeckoResult.fromValue(null); }
        });
        startupWindow.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            public void onPageStop(GeckoSession session, boolean success) {
                startupPaint = success;
                if (!success) fail("isolated_startup_paint");
                else invalidate();
            }
        });
        startupWindow.setContentDelegate(new GeckoSession.ContentDelegate() {
            public void onCrash(GeckoSession session) { fail("isolated_startup_crash"); }
            public void onKill(GeckoSession session) { fail("isolated_startup_process_stopped"); }
        });
        startupWindow.open(runtime);
        startupWindow.setActive(true);
        startupWindow.loadUri("about:blank");
    }

    private void verifyRoute() {
        if (routeReading || !torReady || broken) return;
        long request = routeEpoch;
        routeReading = true;
        routeReadStarted = SystemClock.elapsedRealtime();
        GeckoPreferenceController.getGeckoPrefs(ROUTE_PREFS).accept(value -> {
            if (request != routeEpoch) return;
            routeReading = false;
            if (!torReady) return;
            if (!(value instanceof List) || ((List) value).size() != ROUTE_PREFS.size()) {
                fail("route_preferences_unavailable");
                return;
            }
            Set<String> seen = new HashSet<>();
            for (Object item : (List) value) {
                GeckoPreferenceController.GeckoPreference pref = (GeckoPreferenceController.GeckoPreference) item;
                String text = String.valueOf(pref.getValue());
                boolean matches = "network.proxy.socks".equals(pref.pref)
                    ? ("file://" + socks.getAbsolutePath()).equals(text) || ("unix:" + socks.getAbsolutePath()).equals(text)
                    : String.valueOf(prefs.opt(pref.pref)).equals(text);
                if (!ROUTE_PREFS.contains(pref.pref) || !seen.add(pref.pref) || !matches) {
                    fail("private_tor_route_unverified");
                    return;
                }
            }
            long inode = socketInode();
            if (inode < 0 || (routeReady && inode != routeInode)) {
                fail("private_tor_route_unverified");
                return;
            }
            routeInode = inode;
            routeChecked = SystemClock.elapsedRealtime();
            boolean first = !routeReady;
            routeReady = true;
            if (first) invalidate();
        }, error -> {
            if (request == routeEpoch && torReady) fail("route_preferences_unavailable");
        });
    }

    private long socketInode() {
        try {
            StructStat stat = Os.lstat(socks.getAbsolutePath());
            return android.system.OsConstants.S_ISSOCK(stat.st_mode) ? stat.st_ino : -1;
        } catch (ErrnoException failure) {
            return -1;
        }
    }

    private boolean routeCurrent(long now) {
        return routeReady && now - routeChecked < ROUTE_LIMIT && socketInode() == routeInode;
    }

    private void bind(WebExtension extension) {
        extension.setMessageDelegate(new WebExtension.MessageDelegate() {
            public void onConnect(WebExtension.Port port) { port.disconnect(); }
            public GeckoResult onMessage(String nativeApp, Object value, WebExtension.MessageSender sender) {
                if (sender == null || sender.webExtension == null ||
                    !GuardIdentity.trusted(nativeApp, sender.webExtension.id, sender.webExtension.isBuiltIn,
                        sender.environmentType == WebExtension.MessageSender.ENV_TYPE_EXTENSION)) return denied();
                if (!(value instanceof JSONObject)) return denied();
                JSONObject message = (JSONObject) value;
                if (message.optInt("version") != PROTOCOL) return denied();
                String type = message.optString("type");
                if ("admit".equals(type)) {
                    String origin = message.optString("origin");
                    boolean allowed = message.optLong("generation", -1) == generation &&
                        scope.name().equals(message.optString("scope")) && ready() &&
                        !origin.isEmpty() && origin.equals(browserOrigin);
                    GeckoBundle result = new GeckoBundle(2);
                    result.putLong(generation, "generation");
                    result.putBoolean("allowed", allowed);
                    return GeckoResult.fromValue(result);
                }
                if ("failure".equals(type)) {
                    fail("guard_registration");
                } else if (!message.optBoolean("registered", false)) {
                    return denied();
                } else if ("ack".equals(type)) {
                    if (message.optLong("generation", -1) != generation ||
                        message.optBoolean("online") != policy().getBoolean("online", false)) return denied();
                    acknowledged = generation;
                    lastContact = SystemClock.elapsedRealtime();
                    if (ready() && !readyShown) {
                        deadline = 0;
                        readyShown = true;
                        changed();
                    }
                } else if (!"hello".equals(type)) {
                    return denied();
                }
                return GeckoResult.fromValue(policy());
            }
        }, CHANNEL);
    }

    private static GeckoResult denied() {
        return GeckoResult.fromException(new SecurityException("Content policy rejected this request"));
    }

    private GeckoBundle policy() {
        GeckoBundle result = new GeckoBundle(6);
        result.putInt(PROTOCOL, "version");
        result.putLong(generation, "generation");
        result.putString("scope", scope.name());
        result.putBoolean("online", network.allowNetwork() && scope != Scope.OFF && torReady && prefsReady &&
            routeCurrent(SystemClock.elapsedRealtime()) &&
            privateAllowed && startupPaint && !broken && !clearing);
        Set<String> allowedScripts = new HashSet<>();
        if (!mediaBlocked && scope == Scope.ONION) {
            allowedScripts.addAll(scripts);
            allowedScripts.addAll(rememberedScripts);
        }
        result.putStringArray(allowedScripts.toArray(new String[0]), "jsOrigins");
        result.putBoolean("blockMedia", mediaBlocked);
        return result;
    }

    private final Runnable watchdog = new Runnable() {
        public void run() {
            long now = SystemClock.elapsedRealtime();
            if (scope != Scope.OFF && !network.allowNetwork()) pause();
            if (scope != Scope.OFF && !broken) {
                if (torReady && routeReady && !routeCurrent(now)) fail("private_tor_route_changed");
                else if (torReady && routeReading && now - routeReadStarted > ROUTE_LIMIT)
                    fail("route_preferences_timeout");
                else if (torReady && now - routeReadStarted >= 1600) verifyRoute();
                if (deadline != 0 && now >= deadline && !ready()) {
                    if (torReady) fail("protection_verification_timeout");
                    else connectionFailure("tor_connection_timeout");
                }
            }
            if (readyShown && !ready()) {
                readyShown = false;
                cancelArchiveAdmission();
                if (scope != Scope.OFF && !broken) deadline = now + STARTUP_LIMIT;
                changed();
            }
            main.postDelayed(this, WATCHDOG_MS);
        }
    };

    private void invalidate() {
        cancelArchiveAdmission();
        generation++;
        acknowledged = -1;
        readyShown = false;
        if (scope != Scope.OFF && !broken && !clearing && deadline == 0) {
            deadline = SystemClock.elapsedRealtime() + STARTUP_LIMIT;
        }
        changed();
    }

    public boolean ready() {
        long now = SystemClock.elapsedRealtime();
        return network.allowNetwork() && scope != Scope.OFF && torReady && prefsReady && routeCurrent(now) && privateAllowed &&
            startupPaint && !broken && !clearing && generation == acknowledged &&
            now - lastContact < CONTACT_LIMIT;
    }

    void browserOrigin(String origin) { browserOrigin = origin; }

    boolean admitArchive(Object token, String address, long expectedGeneration, Runnable cancel) {
        URI approved = DestinationPolicy.INSTANCE.onion(address, null);
        if (approved == null || approved.getRawFragment() != null || !address.equals(approved.toASCIIString()) ||
            archiveAdmissions.size() >= 12 || generation != expectedGeneration || scope != Scope.ONION || !ready()) {
            return false;
        }
        String host = approved.getHost();
        int firstServiceCharacter = host.lastIndexOf('.', host.lastIndexOf('.') - 1) + 1;
        String service = host.substring(firstServiceCharacter);
        for (ArchiveAdmission active : archiveAdmissions.values()) {
            if (active.service.equals(service)) return false;
        }
        return archiveAdmissions.putIfAbsent(token, new ArchiveAdmission(service, cancel)) == null;
    }

    boolean archiveCurrent(Object token, long expectedGeneration) {
        return archiveAdmissions.containsKey(token) && generation == expectedGeneration && scope == Scope.ONION && ready();
    }

    void releaseArchive(Object token) {
        archiveAdmissions.remove(token);
    }

    private void cancelArchiveAdmission() {
        for (Object token : archiveAdmissions.keySet()) {
            ArchiveAdmission active = archiveAdmissions.remove(token);
            if (active != null) active.cancel.run();
        }
    }

    public Stage stage() {
        if (clearing) return Stage.CLEANING;
        if (broken || cleanupRequired) return Stage.BLOCKED;
        if (scope == Scope.OFF) return Stage.IDLE;
        if (!prefsReady || !privateAllowed || !startupPaint) return Stage.STARTING;
        if (!torReady) return Stage.CONNECTING;
        return ready() ? Stage.READY : Stage.VERIFYING;
    }

    public void networkChanged() {
        if (!network.allowNetwork()) pause();
    }

    public void open(Scope next) {
        if (scope != Scope.OFF && scope != next) throw new IllegalStateException("Clear the previous browsing context");
        if (!network.allowNetwork() || broken || cleanupRequired || bridgeWrite) return;
        if (scope != next) {
            scope = next;
            deadline = SystemClock.elapsedRealtime() + CONNECTION_LIMIT;
            invalidate();
        }
        if (next != Scope.OFF && !torReady) connect();
    }

    public void pause() {
        if (scope == Scope.OFF && !providerActive && !connectInFlight) return;
        scope = Scope.OFF;
        deadline = 0;
        ++attempt;
        ++routeEpoch;
        routeReady = false;
        routeReading = false;
        torReady = false;
        boolean stop = providerActive || connectInFlight;
        providerActive = false;
        connectInFlight = false;
        if (stop && !quiescing) quiescing = true;
        invalidate();
        if (!stop) return;
        long suspended = ++suspendEpoch;
        EventDispatcher.getInstance().queryVoid("GeckoView:Onionz:Suspend").accept(value -> {
            if (suspended != suspendEpoch) return;
            quiescing = false;
            if (scope != Scope.OFF) connect();
        }, error -> suspendFailed(suspended));
        main.postDelayed(() -> {
            if (quiescing) suspendFailed(suspended);
        }, 25000);
    }

    private void suspendFailed(long suspended) {
        if (suspended != suspendEpoch) return;
        ++suspendEpoch;
        quiescing = false;
        fail("tor_suspend");
        Thread worker = new Thread(tor::shutdown, "private-tor-shutdown");
        worker.setDaemon(true);
        worker.start();
    }

    private void connect() {
        if (!network.allowNetwork() || broken || cleanupRequired || clearing || quiescing || bridgeWrite || connectInFlight ||
                scope == Scope.OFF || torReady || torStage == null ||
                torStage == TorConnectStageName.Loading || torStage == TorConnectStageName.Bootstrapping) return;
        if (restoreBridges != null && torStage != TorConnectStageName.ProviderStopped) {
            writeBridges(restoreBridges, success -> {
                if (!success) connectionFailure("tor_bridge_restore");
                else {
                    restoreBridges = null;
                    connect();
                }
            });
            return;
        }
        final long request = ++attempt;
        connectInFlight = true;
        GeckoResult result;
        if (torStage == TorConnectStageName.ProviderStopped) result = tor.restartProvider();
        else if (torStage == TorConnectStageName.Start || torStage == TorConnectStageName.Offline ||
                torStage == TorConnectStageName.Bootstrapped) {
            result = EventDispatcher.getInstance().queryVoid("GeckoView:Onionz:Resume");
        } else result = tor.startAgain();
        result.accept(value -> {
            if (request != attempt) return;
            connectInFlight = false;
            providerActive = true;
            if (torStage == TorConnectStageName.Bootstrapped) {
                torReady = true;
                verifyRoute();
            } else if (torStage == TorConnectStageName.Start) {
                providerActive = false;
                main.post(this::connect);
            }
            changed();
        }, error -> {
            if (request == attempt) connectionFailure("tor_connect");
        });
    }

    public void readBridges(Consumer<String[]> complete) {
        if (restoreBridges != null) {
            complete.accept(restoreBridges.clone());
            return;
        }
        loadSettings(settings -> complete.accept(settings == null ? null :
            settings.bridgesEnabled && settings.bridgeBridgeStrings != null ?
                settings.bridgeBridgeStrings.clone() : new String[0]));
    }

    private void loadSettings(Consumer<TorSettings> complete) {
        EventDispatcher.getInstance().queryBundle(SETTINGS_GET).accept(value -> {
            if (!(value instanceof GeckoBundle)) {
                complete.accept(null);
                return;
            }
            TorSettings result = new TorSettings((GeckoBundle) value);
            complete.accept(result.isLoaded() ? result : null);
        }, error -> complete.accept(null));
    }

    public void bridges(String[] lines, String[] previous, Consumer<Consumer<Boolean>> persist,
                        Consumer<Boolean> complete) {
        if (scope != Scope.OFF || clearing || bridgeWrite || quiescing) {
            complete.accept(false);
            return;
        }
        long transaction = beginBridgeWrite(complete);
        applyBridges(lines, transaction, applied -> {
            if (!applied) {
                restoreBridgeTransaction(previous, transaction, complete);
                return;
            }
            persist.accept(saved -> {
                if (!bridgeActive(transaction)) return;
                if (saved) {
                    restoreBridges = null;
                    bridgeResult(transaction, true, complete);
                } else restoreBridgeTransaction(previous, transaction, complete);
            });
        });
    }

    private void restoreBridgeTransaction(String[] previous, long transaction, Consumer<Boolean> complete) {
        applyBridges(previous, transaction, restored -> {
            if (!restored) fail("tor_bridge_rollback");
            bridgeResult(transaction, false, complete);
        });
    }

    public void restoreBridges(String[] lines) {
        if (!bridgesLoaded) {
            bridgesLoaded = true;
            if (lines != null && lines.length > 0) restoreBridges = lines.clone();
        }
    }

    private void writeBridges(String[] lines, Consumer<Boolean> complete) {
        long transaction = beginBridgeWrite(complete);
        applyBridges(lines, transaction, success -> bridgeResult(transaction, success, complete));
    }

    private long beginBridgeWrite(Consumer<Boolean> complete) {
        bridgeWrite = true;
        long transaction = ++bridgeEpoch;
        main.postDelayed(() -> {
            if (bridgeActive(transaction)) {
                fail("tor_bridge_timeout");
                bridgeResult(transaction, false, complete);
            }
        }, STARTUP_LIMIT);
        return transaction;
    }

    private boolean bridgeActive(long transaction) {
        return bridgeWrite && transaction == bridgeEpoch;
    }

    private void applyBridges(String[] lines, long transaction, Consumer<Boolean> complete) {
        loadSettings(settings -> {
            if (!bridgeActive(transaction)) return;
            if (settings == null) {
                complete.accept(false);
                return;
            }
            settings.bridgesEnabled = lines.length > 0;
            settings.bridgesSource = lines.length > 0 ? TorSettings.BridgeSource.UserProvided : TorSettings.BridgeSource.Invalid;
            settings.bridgeBridgeStrings = lines.clone();
            settings.proxyEnabled = false;
            GeckoBundle bundle = new GeckoBundle(1);
            bundle.putBundle("settings", settings.asGeckoBundle());
            EventDispatcher.getInstance().queryVoid(SETTINGS_SET, bundle).accept(value -> {
                if (!bridgeActive(transaction)) return;
                loadSettings(applied -> {
                    if (bridgeActive(transaction)) complete.accept(applied != null && !applied.proxyEnabled &&
                        applied.bridgesEnabled == (lines.length > 0) &&
                        (lines.length == 0 || Arrays.equals(lines, applied.bridgeBridgeStrings)));
                });
            }, error -> {
                if (bridgeActive(transaction)) complete.accept(false);
            });
        });
    }

    private void bridgeResult(long transaction, boolean success, Consumer<Boolean> complete) {
        if (!bridgeActive(transaction)) return;
        bridgeWrite = false;
        complete.accept(success);
        changed();
    }

    public void clear(Consumer<Boolean> complete) {
        pause();
        clearCallbacks.add(complete);
        if (clearing) return;
        clearing = true;
        cleanupRequired = true;
        long cleanup = ++clearEpoch;
        scripts.clear();
        invalidate();
        runtime.getStorageController().clearData(StorageController.ClearFlags.ALL)
            .accept(value -> clearFinished(cleanup, true), error -> clearFinished(cleanup, false));
        main.postDelayed(() -> clearFinished(cleanup, false), STARTUP_LIMIT);
    }

    private void clearFinished(long cleanup, boolean success) {
        if (!clearing || cleanup != clearEpoch) return;
        clearing = false;
        cleanupRequired = !success;
        ArrayList<Consumer<Boolean>> callbacks = new ArrayList<>(clearCallbacks);
        clearCallbacks.clear();
        invalidate();
        for (Consumer<Boolean> callback : callbacks) callback.accept(success);
    }

    public void retry() {
        if (recoverable) {
            failure = "";
            recoverable = false;
            broken = false;
            invalidate();
        }
        if (cleanupRequired) clear(success -> changed());
    }

    public boolean requiresRestart() { return broken && !recoverable; }

    public boolean strict() { return mediaBlocked; }

    public void shutdownForRestart(Runnable stopped) {
        if (!requiresRestart()) return;
        pause();
        Thread worker = new Thread(() -> {
            try {
                runtime.shutdown();
            } finally {
                main.post(stopped);
            }
        }, "private-engine-restart");
        worker.setDaemon(true);
        worker.start();
    }

    public void setScript(String origin, boolean allow) {
        if (allow) scripts.add(origin);
        else scripts.remove(origin);
        invalidate();
    }

    public void blockMedia(boolean blocked) {
        mediaBlocked = blocked;
        if (blocked) scripts.clear();
        invalidate();
    }

    public void setRememberedScripts(String[] origins) {
        Set<String> next = new HashSet<>();
        for (String origin : origins) {
            URI checked = DestinationPolicy.INSTANCE.onion(origin, null);
            if (checked != null && DestinationPolicy.INSTANCE.origin(checked).equals(origin)) next.add(origin);
        }
        if (next.size() > 64 || rememberedScripts.equals(next)) return;
        Set<String> removed = new HashSet<>(rememberedScripts);
        removed.removeAll(next);
        scripts.removeAll(removed);
        rememberedScripts.clear();
        rememberedScripts.addAll(next);
        invalidate();
    }

    public boolean scriptsPermitted(String origin) {
        return !mediaBlocked && (scripts.contains(origin) || rememberedScripts.contains(origin));
    }

    void clearSite(String host, Consumer<Boolean> completed) {
        invalidate();
        runtime.getStorageController().clearDataFromBaseDomain(host, StorageController.ClearFlags.ALL)
            .accept(value -> completed.accept(true), error -> completed.accept(false));
    }

    public void shutDownForNewSession(Runnable stopped) {
        pause();
        Thread worker = new Thread(() -> {
            try {
                runtime.shutdown();
            } finally {
                main.post(stopped);
            }
        }, "private-session-restart");
        worker.start();
    }

    public GeckoRuntime runtime() { return runtime; }
    public long generation() { return generation; }
    public Scope scope() { return scope; }
    public int progress() { return progress; }
    public String failure() { return failure; }
    public void listener(Listener value) { listener = value; changed(); }

    private void changed() { if (listener != null) listener.changed(); }

    private void fail(String code) {
        if (broken && !recoverable) return;
        failure = code;
        broken = true;
        recoverable = false;
        pause();
        invalidate();
    }

    private void connectionFailure(String code) {
        if (broken) return;
        failure = code;
        broken = true;
        recoverable = true;
        pause();
        invalidate();
    }
}
