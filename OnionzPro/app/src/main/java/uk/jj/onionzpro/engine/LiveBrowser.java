// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro.engine;

import android.content.Context;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebRequestError;
import org.mozilla.geckoview.WebResponse;
import uk.jj.onionzpro.DestinationPolicy;

/** Private Gecko surfaces. No tab, handle, URI, permission or download is given to another app. */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class LiveBrowser {
    public interface Listener {
        void update();
        void problem();
        void download(WebResponse response, long policyGeneration);
        void visited(String url, String title);
        void inspectLink(String url);
        void scriptWindow(String url);
    }

    private static final int LIMIT = 8;
    private final BrowserEngine engine;
    private final GeckoView view;
    private final Listener listener;
    private final List<Tab> tabs = new ArrayList<>();
    private Tab tab;
    private BrowserEngine.Scope scope = BrowserEngine.Scope.OFF;
    private String contextId = UUID.randomUUID().toString();
    private String queued;
    private boolean createTab;
    private boolean cleaning;
    private Runnable afterCleaning;
    private boolean foreground;
    private boolean mediaBlocked;
    private boolean visible;

    private static final class Tab {
        final GeckoSession session;
        String address = "";
        String requested = "";
        String location = "";
        String title = "";
        String secureOrigin = "";
        String authorizedOrigin = "";
        String historyTarget = "";
        List<String> history = new ArrayList<>();
        int historyPosition = -1;
        long inputRevision;
        boolean back, forward, loading, stopped, failed;
        Tab(GeckoSession session) { this.session = session; }
    }

    public LiveBrowser(Context context, Listener listener) throws Exception {
        this.engine = BrowserEngine.get(context);
        mediaBlocked = engine.strict();
        this.listener = listener;
        view = new GeckoView(context) {
            @Override public InputConnection onCreateInputConnection(EditorInfo info) { return null; }
            @Override public boolean onCheckIsTextEditor() { return false; }
        };
        view.setActivityContextDelegate(() -> null);
        view.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        view.setImportantForContentCapture(android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        engine.listener(this::engineChanged);
    }

    public GeckoView view() { return view; }
    public BrowserEngine engine() { return engine; }
    public String address() { return tab == null ? "" : tab.address; }
    public String displayedAddress() { return tab == null || tab.stopped || tab.loading || tab.failed ? "" : tab.address; }
    public String requested() { return tab == null ? "" : tab.requested; }
    public String title() { return tab == null ? "" : tab.title; }
    public boolean secure() {
        URI committed = destination(scope, displayedAddress());
        return committed != null && DestinationPolicy.INSTANCE.origin(committed).equals(tab.secureOrigin);
    }
    public boolean canGoBack() { return historyDestination(-1) != null; }
    public boolean canReturnToLastPage() {
        return tab != null && tab.failed && !tab.address.isEmpty() && !tab.address.equals(tab.requested);
    }
    public void returnToLastPage() {
        if (canReturnToLastPage()) request(scope, tab.address, false);
    }
    public boolean canGoForward() { return historyDestination(1) != null; }
    public boolean isLoading() { return tab != null && tab.loading; }
    public boolean pageFailed() { return tab != null && tab.failed; }
    public int tabCount() { return tabs.size(); }
    public BrowserEngine.Scope scope() { return scope; }

    public Predicate<String> privateWebInput() {
        Tab selected = tab;
        if (scope != BrowserEngine.Scope.ONION || selected == null || selected.loading ||
            !allowed(selected, selected.address)) return null;
        String address = selected.address;
        long generation = engine.generation();
        long inputRevision = selected.inputRevision;
        InputConnection field = selected.session.getTextInput().onCreateInputConnection(new EditorInfo());
        if (field == null) return null;
        return value -> {
            if (value == null || value.isEmpty() || value.length() > 1500 || engine.generation() != generation ||
                selected.inputRevision != inputRevision || selected.loading ||
                !address.equals(selected.address) || !allowed(selected, address)) return false;
            InputConnection input = selected.session.getTextInput().onCreateInputConnection(new EditorInfo());
            return input == field && field.commitText(value, 1);
        };
    }

    public List<String> tabTitles() {
        List<String> titles = new ArrayList<>();
        for (Tab item : tabs) titles.add(item.title.isEmpty() ?
            (item.address.isEmpty() ? item.requested : item.address) : item.title);
        return titles;
    }

    public void attach(ViewGroup parent) {
        if (view.getParent() == parent) return;
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        parent.removeAllViews();
        parent.addView(view, new ViewGroup.LayoutParams(-1, -1));
    }

    public void request(BrowserEngine.Scope next, String value, boolean newTab) {
        URI uri = destination(next, value);
        if (!foreground || uri == null || (newTab && scope == next && tabs.size() >= LIMIT)) {
            listener.problem();
            return;
        }
        final String url = uri.toASCIIString();
        if (cleaning) {
            afterCleaning = () -> request(next, url, newTab);
            return;
        }
        if (scope != BrowserEngine.Scope.OFF && scope != next) {
            queued = null;
            end();
            afterCleaning = () -> request(next, url, true);
            return;
        }
        scope = next;
        queued = url;
        createTab = newTab;
        engine.open(scope);
        engineChanged();
    }

    public void onForeground(boolean value) {
        foreground = value;
        if (!value) engine.browserOrigin("");
        if (!value) {
            queued = null;
            afterCleaning = null;
            stopRequests();
            engine.pause();
        } else if (scope != BrowserEngine.Scope.OFF && !cleaning) {
            engine.open(scope);
            engineChanged();
        }
    }

    public void show(boolean value) {
        boolean hiding = visible && !value;
        visible = value;
        if (!value) engine.browserOrigin("");
        if (hiding) {
            for (Tab item : tabs) retire(item);
        }
        if (tab != null && tab.session.isOpen()) {
            tab.session.setActive(value && foreground);
            tab.session.setFocused(value && foreground);
        }
        if (value && tab != null && tab.stopped && !tab.loading && !tab.requested.isEmpty()) {
            request(scope, tab.requested, false);
        }
        if (value) engineChanged();
    }

    public void retry() {
        engine.retry();
        if (queued != null) engine.open(scope);
        else if (tab != null && !tab.requested.isEmpty()) request(scope, tab.requested, false);
    }

    private void engineChanged() {
        if (!engine.ready()) stopRequests();
        if (foreground && visible && !cleaning && queued != null && scope != BrowserEngine.Scope.OFF &&
                engine.stage() == BrowserEngine.Stage.IDLE) engine.open(scope);
        if (foreground && visible && engine.ready() && !cleaning && engine.scope() == scope && queued != null) {
            String address = queued;
            queued = null;
            navigate(address, createTab);
        }
        listener.update();
    }

    private void navigate(String address, boolean newTab) {
        if (newTab || tab == null || tab.stopped) {
            int replacing = !newTab && tab != null && tab.stopped ? tabs.indexOf(tab) : -1;
            if (replacing < 0 && tabs.size() >= LIMIT) {
                listener.problem();
                return;
            }
            if (replacing >= 0) remove(tab);
            URI destination = destination(scope, address);
            GeckoSession session = new GeckoSession(new GeckoSessionSettings.Builder().contextId(contextId)
                .usePrivateMode(true).allowJavascript(destination != null && !mediaBlocked &&
                    engine.scriptsPermitted(DestinationPolicy.INSTANCE.origin(destination)))
                .suspendMediaWhenInactive(true).build());
            Tab created = new Tab(session);
            wire(created);
            tabs.add(replacing >= 0 ? replacing : tabs.size(), created);
            session.open(engine.runtime());
            activate(tabs.indexOf(created));
        }
        URI destination = destination(scope, address);
        tab.requested = address;
        tab.location = "";
        tab.secureOrigin = "";
        tab.failed = false;
        tab.loading = true;
        tab.inputRevision++;
        tab.historyTarget = "";
        authorize(tab, destination);
        tab.session.loadUri(address);
        listener.update();
    }

    public void select(int index) {
        activate(index);
        if (tab != null && tab.stopped && !tab.requested.isEmpty()) request(scope, tab.requested, false);
    }

    private void activate(int index) {
        if (index < 0 || index >= tabs.size()) return;
        engine.browserOrigin("");
        Tab selected = tabs.get(index);
        if (view.getSession() != null) view.releaseSession();
        for (Tab item : tabs) {
            if (item != selected && item.session.isOpen()) retire(item);
        }
        tab = selected;
        if (tab.session.isOpen()) {
            if (foreground && visible) engine.browserOrigin(tab.authorizedOrigin);
            view.setSession(tab.session);
            tab.session.setActive(foreground && visible);
            tab.session.setFocused(foreground && visible);
        }
        listener.update();
    }

    public void back() { traverse(-1); }
    public void forward() { traverse(1); }

    private URI historyDestination(int step) {
        if (tab == null || tab.stopped || !engine.ready() || tab.historyPosition < 0) return null;
        int next = tab.historyPosition + step;
        return next >= 0 && next < tab.history.size() ? destination(scope, tab.history.get(next)) : null;
    }

    private void traverse(int step) {
        URI next = historyDestination(step);
        if (next == null) return;
        tab.historyTarget = next.toASCIIString();
        tab.inputRevision++;
        authorize(tab, next);
        if (step < 0) tab.session.goBack();
        else tab.session.goForward();
    }

    public void reload() {
        if (tab == null || tab.requested.isEmpty()) return;
        if (tab.loading && tab.session.isOpen()) {
            engine.browserOrigin("");
            tab.authorizedOrigin = "";
            tab.session.stop();
            tab.loading = false;
            listener.update();
        } else {
            request(scope, tab.failed || tab.address.isEmpty() ? tab.requested : tab.address, false);
        }
    }

    public void closeCurrent() {
        if (tab == null) return;
        remove(tab);
        if (tabs.isEmpty()) end();
        else select(tabs.size() - 1);
    }

    public void end() { end(null); }

    public void end(Runnable onCleared) {
        queued = null;
        afterCleaning = null;
        scope = BrowserEngine.Scope.OFF;
        disposeTabs();
        if (cleaning) return;
        cleaning = true;
        engine.clear(success -> {
            cleaning = false;
            listener.update();
            Runnable followup = afterCleaning;
            afterCleaning = null;
            if (!success) listener.problem();
            if (foreground && success && followup != null) followup.run();
            if (success && onCleared != null) onCleared.run();
        });
        listener.update();
    }

    public void clearCurrentSite() {
        URI address = destination(scope, address());
        if (address == null || scope != BrowserEngine.Scope.ONION) return;
        String host = address.getHost();
        String service = host.substring(host.lastIndexOf('.', host.lastIndexOf('.') - 1) + 1);
        List<Tab> closing = new ArrayList<>();
        for (Tab item : tabs) {
            URI uri = destination(scope, item.address.isEmpty() ? item.requested : item.address);
            if (uri != null && (uri.getHost().equals(service) || uri.getHost().endsWith("." + service))) {
                closing.add(item);
            }
        }
        for (Tab item : closing) remove(item);
        engine.clearSite(service, success -> {
            if (!success) listener.problem();
            if (tabs.isEmpty()) end();
            else if (tab == null && foreground && visible) select(tabs.size() - 1);
            listener.update();
        });
        listener.update();
    }

    private void disposeTabs() {
        if (view.getSession() != null) view.releaseSession();
        for (Tab item : tabs) {
            if (item.session.isOpen()) {
                item.session.stop();
                item.session.close();
            }
        }
        tabs.clear();
        tab = null;
        contextId = UUID.randomUUID().toString();
    }

    private void remove(Tab item) {
        if (tab == item) engine.browserOrigin("");
        if (view.getSession() == item.session) view.releaseSession();
        tabs.remove(item);
        if (item.session.isOpen()) {
            item.session.stop();
            item.session.close();
        }
        if (tab == item) tab = null;
    }

    private void stopRequests() {
        for (Tab item : tabs) {
            if (item.session.isOpen()) retire(item);
        }
    }

    public void setScripts(boolean enabled) {
        if (tab == null || scope != BrowserEngine.Scope.ONION || (enabled && mediaBlocked)) return;
        URI page = destination(scope, tab.address);
        if (page == null) return;
        String origin = DestinationPolicy.INSTANCE.origin(page);
        for (Tab item : tabs) {
            URI address = destination(scope, item.address);
            if (address != null && origin.equals(DestinationPolicy.INSTANCE.origin(address))) retire(item);
        }
        queued = page.toASCIIString();
        createTab = false;
        engine.setScript(origin, enabled);
    }

    public boolean scripts() {
        URI page = destination(scope, address());
        return page != null && scope == BrowserEngine.Scope.ONION &&
            !mediaBlocked && engine.scriptsPermitted(DestinationPolicy.INSTANCE.origin(page));
    }

    public boolean strict() { return mediaBlocked; }

    public void enableStrict(boolean enabled) {
        if (scope == BrowserEngine.Scope.ABOUT || enabled == mediaBlocked) return;
        mediaBlocked = enabled;
        if (tab != null) {
            for (Tab item : tabs) retire(item);
            queued = tab.requested.isEmpty() ? null : tab.requested;
            createTab = false;
        }
        engine.blockMedia(enabled);
    }

    private void retire(Tab item) {
        if (tab == item) engine.browserOrigin("");
        item.requested = item.address.isEmpty() ? item.requested : item.address;
        item.loading = false;
        item.stopped = true;
        item.secureOrigin = "";
        item.authorizedOrigin = "";
        item.historyTarget = "";
        item.history.clear();
        item.historyPosition = -1;
        item.inputRevision++;
        if (view.getSession() == item.session) view.releaseSession();
        if (item.session.isOpen()) {
            item.session.stop();
            item.session.close();
        }
    }

    public void detach() {
        foreground = false;
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        engine.listener(null);
        end();
    }

    private static URI destination(BrowserEngine.Scope scope, String url) {
        if (url == null) return null;
        if (scope == BrowserEngine.Scope.ABOUT) return DestinationPolicy.INSTANCE.about(url, null);
        if (scope == BrowserEngine.Scope.ONION) return DestinationPolicy.INSTANCE.onion(url, null);
        return null;
    }

    private boolean allowed(Tab item, String url) {
        return tab == item && visible && foreground && !item.stopped && !cleaning && engine.ready() &&
            engine.scope() == scope && destination(scope, url) != null;
    }

    private void authorize(Tab item, URI destination) {
        item.authorizedOrigin = destination == null ? "" : DestinationPolicy.INSTANCE.origin(destination);
        if (tab != item) return;
        engine.browserOrigin(item.authorizedOrigin);
        item.session.getSettings().setAllowJavascript(scope == BrowserEngine.Scope.ONION &&
            !mediaBlocked && engine.scriptsPermitted(item.authorizedOrigin));
    }

    private void wire(Tab item) {
        GeckoSession session = item.session;
        session.getTextInput().setDelegate(new GeckoSession.TextInputDelegate() {
            @Override public void showSoftInput(GeckoSession source) {}
            @Override public void hideSoftInput(GeckoSession source) {}
            @Override public void restartInput(GeckoSession source, int reason) { item.inputRevision++; }
        });
        session.setHistoryDelegate(new GeckoSession.HistoryDelegate() {
            @Override public void onHistoryStateChange(GeckoSession source, HistoryList history) {
                if (item.stopped) return;
                List<String> addresses = new ArrayList<>(history.size());
                for (Object entry : history) {
                    addresses.add(((HistoryItem) entry).getUri());
                }
                item.history = addresses;
                item.historyPosition = history.getCurrentIndex();
                if (tab == item) listener.update();
            }
        });
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            public GeckoResult onLoadRequest(GeckoSession source, LoadRequest request) {
                boolean pass = allowed(item, request.uri);
                if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                    if (pass && scope == BrowserEngine.Scope.ONION && request.hasUserGesture && !request.isRedirect) {
                        URI uri = destination(scope, request.uri);
                        long generation = engine.generation();
                        view.post(() -> {
                            if (tab != item || !allowed(item, uri.toASCIIString()) ||
                                engine.generation() != generation) return;
                            if (scripts()) listener.scriptWindow(uri.toASCIIString());
                            else request(scope, uri.toASCIIString(), true);
                        });
                    }
                    return GeckoResult.fromValue(AllowOrDeny.DENY);
                }
                if (pass) {
                    URI uri = destination(scope, request.uri);
                    String origin = DestinationPolicy.INSTANCE.origin(uri);
                    boolean historyMove = !request.isRedirect && uri.toASCIIString().equals(item.historyTarget);
                    boolean userLink = !item.loading && !item.address.isEmpty() &&
                        request.hasUserGesture && !request.isRedirect;
                    pass = origin.equals(item.authorizedOrigin) || historyMove || userLink;
                    if (pass && !origin.equals(item.authorizedOrigin)) authorize(item, uri);
                }
                return GeckoResult.fromValue(pass ? AllowOrDeny.ALLOW : AllowOrDeny.DENY);
            }
            public GeckoResult onSubframeLoadRequest(GeckoSession source, LoadRequest request) {
                URI frame = destination(scope, request.uri);
                return GeckoResult.fromValue(scope == BrowserEngine.Scope.ONION && allowed(item, request.uri) &&
                    frame != null && DestinationPolicy.INSTANCE.origin(frame).equals(item.authorizedOrigin)
                    ? AllowOrDeny.ALLOW : AllowOrDeny.DENY);
            }
            public GeckoResult onNewSession(GeckoSession source, String url) { return GeckoResult.fromValue(null); }
            public GeckoResult onLoadError(GeckoSession source, String url, WebRequestError error) {
                item.loading = false;
                item.historyTarget = "";
                item.location = "";
                item.failed = true;
                item.secureOrigin = "";
                URI failed = destination(scope, url);
                if (failed != null) item.requested = failed.toASCIIString();
                if (tab == item) listener.problem();
                return GeckoResult.fromValue(null);
            }
            public void onLocationChange(GeckoSession source, String url, List permissions, Boolean gesture) {
                if (item.stopped) return;
                URI location = destination(scope, url);
                if (location != null && DestinationPolicy.INSTANCE.origin(location).equals(item.authorizedOrigin)) {
                    item.location = location.toASCIIString();
                    if (!item.loading && !item.failed) item.address = item.location;
                } else if (!"about:blank".equals(url)) source.stop();
                if (item == tab) listener.update();
            }
            public void onCanGoBack(GeckoSession source, boolean value) { item.back = value; listener.update(); }
            public void onCanGoForward(GeckoSession source, boolean value) { item.forward = value; listener.update(); }
        });
        session.setPermissionDelegate(new GeckoSession.PermissionDelegate() {
            public void onAndroidPermissionsRequest(GeckoSession s, String[] p, Callback cb) { cb.reject(); }
            public GeckoResult onContentPermissionRequest(GeckoSession s, ContentPermission p) {
                return GeckoResult.fromValue(ContentPermission.VALUE_DENY);
            }
            public void onMediaPermissionRequest(GeckoSession s, String u, MediaSource[] v, MediaSource[] a, MediaCallback cb) {
                cb.reject();
            }
        });
        session.setPromptDelegate(new GeckoSession.PromptDelegate() {
            public GeckoResult onFilePrompt(GeckoSession s, FilePrompt prompt) { return GeckoResult.fromValue(prompt.dismiss()); }
            public GeckoResult onSharePrompt(GeckoSession s, SharePrompt prompt) { return GeckoResult.fromValue(prompt.dismiss()); }
            public GeckoResult onPopupPrompt(GeckoSession s, PopupPrompt prompt) { return GeckoResult.fromValue(prompt.dismiss()); }
        });
        session.setSelectionActionDelegate(new GeckoSession.SelectionActionDelegate() {});
        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            public void onTitleChange(GeckoSession source, String title) {
                item.title = title == null ? "" : title.substring(0, Math.min(title.length(), 180));
                if (tab == item) listener.update();
            }
            public void onExternalResponse(GeckoSession source, WebResponse response) {
                if (scope != BrowserEngine.Scope.ONION || !allowed(item, response.uri) ||
                    !DestinationPolicy.INSTANCE.origin(destination(scope, response.uri)).equals(item.authorizedOrigin) ||
                    response.requestExternalApp || response.body == null) {
                    if (response.body != null) try { response.body.close(); } catch (IOException ignored) {}
                    return;
                }
                listener.download(response, engine.generation());
            }
            public void onContextMenu(GeckoSession source, int x, int y, ContextElement element) {
                if (element == null || element.linkUri == null || scope != BrowserEngine.Scope.ONION) return;
                URI target = destination(scope, element.linkUri);
                if (target != null && allowed(item, target.toASCIIString())) listener.inspectLink(target.toASCIIString());
            }
            public void onCrash(GeckoSession source) { stop(); }
            public void onKill(GeckoSession source) { stop(); }
            private void stop() {
                retire(item);
                if (tab == item) listener.problem();
            }
            public void onCloseRequest(GeckoSession source) { if (tab == item) closeCurrent(); }
            public void onFullScreen(GeckoSession source, boolean value) { if (value) source.exitFullScreen(); }
            public GeckoResult onSlowScript(GeckoSession source, String filename) {
                return GeckoResult.fromValue(org.mozilla.geckoview.SlowScriptResponse.STOP);
            }
        });
        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            public void onPageStart(GeckoSession source, String url) {
                if (item.stopped) return;
                item.inputRevision++;
                URI attempted = destination(scope, url);
                if (attempted != null) item.requested = attempted.toASCIIString();
                item.location = "";
                item.title = "";
                item.secureOrigin = "";
                item.failed = false;
                item.loading = true;
                if (item == tab) listener.update();
            }
            public void onPageStop(GeckoSession source, boolean success) {
                if (item.stopped) return;
                item.loading = false;
                item.historyTarget = "";
                item.failed = !success || item.failed;
                if (!item.failed) {
                    item.address = destination(scope, item.location) == null ? "" : item.location;
                }
                if (item == tab) {
                    if (!item.failed && scope == BrowserEngine.Scope.ONION && allowed(item, item.address)) {
                        listener.visited(item.address, item.title);
                    }
                    listener.update();
                }
            }
            public void onSecurityChange(GeckoSession source, SecurityInformation state) {
                if (item.stopped) return;
                URI origin = state == null || !state.isSecure || state.isException ? null : destination(scope, state.origin);
                item.secureOrigin = origin == null ? "" : DestinationPolicy.INSTANCE.origin(origin);
                if (item == tab) listener.update();
            }
        });
    }
}
