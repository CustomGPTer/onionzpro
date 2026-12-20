// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro.engine;

import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoWebExecutor;
import org.mozilla.geckoview.WebRequest;
import org.mozilla.geckoview.WebResponse;
import uk.jj.onionzpro.DestinationPolicy;
import uk.jj.onionzpro.ResponseMetadata;

/** Enforces archive admission for Gecko's privileged executor channel. */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class ArchiveFetcher {
    public static final class ResponseTooLarge extends IOException {
        ResponseTooLarge() { super("Archive response exceeds its size limit"); }
    }
    public static final class Reply {
        public final int status;
        public final String text;
        public final String mediaType;
        public final String robots;
        final String redirect;

        Reply(int status, String text, String mediaType, String robots, String redirect) {
            this.status = status;
            this.text = text;
            this.mediaType = mediaType;
            this.robots = robots;
            this.redirect = redirect;
        }
    }

    private final BrowserEngine engine;
    private final String origin;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile GeckoResult current;
    private volatile InputStream reading;
    private volatile boolean closed;

    public ArchiveFetcher(BrowserEngine engine, String seed) {
        this.engine = engine;
        URI approved = DestinationPolicy.INSTANCE.onion(seed, null);
        if (approved == null) throw new IllegalArgumentException("Invalid archive origin");
        origin = DestinationPolicy.INSTANCE.origin(approved);
    }

    public Reply page(String raw, int max) throws Exception {
        URI checked = DestinationPolicy.INSTANCE.onion(raw, null);
        return get(checked, max, false);
    }

    public Reply robots(String raw, int max) throws Exception {
        URI origin = DestinationPolicy.INSTANCE.onion(raw, null);
        if (origin == null) throw new IOException("Invalid archive origin");
        URI next = origin;
        for (int redirects = 0; redirects <= 5; redirects++) {
            Reply reply = get(next, max, true);
            if (reply.redirect.isEmpty()) return reply;
            next = DestinationPolicy.INSTANCE.onion(reply.redirect, next);
            if (next == null || next.getRawFragment() != null ||
                !DestinationPolicy.INSTANCE.origin(origin).equals(DestinationPolicy.INSTANCE.origin(next))) {
                throw new IOException("Robots redirect left the approved origin");
            }
        }
        throw new IOException("Too many robots redirects");
    }

    private Reply get(URI checked, int max, boolean robots) throws Exception {
        if (checked == null || checked.getRawFragment() != null ||
            !origin.equals(DestinationPolicy.INSTANCE.origin(checked)) || max < 1 || max > 1000000 || !active()) {
            throw new IOException("Archive routing is unavailable");
        }
        long generation = engine.generation();
        long deadline = android.os.SystemClock.elapsedRealtime() + 90000;
        CompletableFuture<WebResponse> result = new CompletableFuture<>();
        Object token = new Object();
        main.post(() -> {
            if (result.isDone() || !active() || engine.generation() != generation) {
                result.completeExceptionally(new IOException("Protected route stopped"));
                return;
            }
            String target = checked.toASCIIString();
            if (!engine.admitArchive(token, target, generation, () -> {
                result.completeExceptionally(new IOException("Protected route stopped"));
                close();
            })) {
                result.completeExceptionally(new IOException("Protected archive request refused"));
                return;
            }
            WebRequest request = new WebRequest.Builder(target)
                .cacheMode(WebRequest.CACHE_MODE_NO_STORE).method("GET")
                .header("Accept", "text/html, text/plain, application/xhtml+xml").build();
            GeckoWebExecutor executor = new GeckoWebExecutor(engine.runtime());
            try {
                current = executor.fetch(request, GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS |
                    GeckoWebExecutor.FETCH_FLAGS_PRIVATE | GeckoWebExecutor.FETCH_FLAGS_NO_REDIRECTS);
                current.accept(value -> {
                    WebResponse response = (WebResponse) value;
                    if (!active() || !engine.archiveCurrent(token, generation)) {
                        if (response != null && response.body != null) closeBody(response.body);
                        result.completeExceptionally(new IOException("Protected route stopped"));
                    } else if (!result.complete(response) && response != null && response.body != null) {
                        closeBody(response.body);
                    }
                }, error -> result.completeExceptionally((Throwable) error));
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        WebResponse response;
        try {
            response = result.get(45, TimeUnit.SECONDS);
        } catch (Exception failure) {
            result.cancel(false);
            cancelRequest();
            main.post(() -> engine.releaseArchive(token));
            throw failure;
        }
        if (response == null) {
            main.post(() -> engine.releaseArchive(token));
            throw new IOException("Empty archive response");
        }
        reading = response.body;
        try (InputStream input = response.body) {
            if (!active() || !engine.archiveCurrent(token, generation) || response.redirected ||
                !checked.equals(DestinationPolicy.INSTANCE.onion(response.uri, null))) {
                throw new IOException("Unexpected archive destination");
            }
            String kind = header(response, "content-type");
            if (robots && java.util.Set.of(301, 302, 303, 307, 308).contains(response.statusCode)) {
                String location = header(response, "location");
                if (location.isEmpty()) throw new IOException("Missing robots redirect");
                return new Reply(response.statusCode, "", kind, "", location);
            }
            if (response.statusCode < 200 || response.statusCode >= 300 || input == null ||
                (!robots && !(ResponseMetadata.INSTANCE.mediaType(kind).startsWith("text/") ||
                  ResponseMetadata.INSTANCE.mediaType(kind).equals("application/xhtml+xml")))) {
                return new Reply(response.statusCode, "", kind, "", "");
            }
            if (robots && !ResponseMetadata.INSTANCE.mediaType(kind).equals("text/plain")) {
                throw new IOException("Robots policy is not plain text");
            }
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            while (true) {
                long remaining = deadline - android.os.SystemClock.elapsedRealtime();
                if (remaining <= 0) throw new java.net.SocketTimeoutException("Private archive transfer timed out");
                response.setReadTimeoutMillis((int) Math.min(25000, remaining));
                if (!active() || !engine.archiveCurrent(token, generation)) {
                    throw new IOException("Archive response abandoned");
                }
                int read = input.read(buffer);
                if (!active() || !engine.archiveCurrent(token, generation)) {
                    throw new IOException("Archive response abandoned");
                }
                if (read < 0) break;
                if (text.size() + read > max) throw new ResponseTooLarge();
                text.write(buffer, 0, read);
            }
            String decoded = robots ? java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(text.toByteArray())).toString().replaceFirst("^\uFEFF", "") :
                ResponseMetadata.INSTANCE.archiveText(text.toByteArray(), kind, checked.toASCIIString());
            return new Reply(response.statusCode, decoded, kind, header(response, "x-robots-tag"), "");
        } finally {
            reading = null;
            current = null;
            main.post(() -> engine.releaseArchive(token));
        }
    }

    public static String header(WebResponse response, String name) {
        for (Object key : response.headers.keySet()) {
            if (name.equalsIgnoreCase(String.valueOf(key))) return String.valueOf(response.headers.get(key));
        }
        return "";
    }

    public boolean active() { return !closed && engine.ready() && engine.scope() == BrowserEngine.Scope.ONION; }

    public void close() {
        closed = true;
        cancelRequest();
        InputStream input = reading;
        if (input != null) {
            Thread closer = new Thread(() -> closeBody(input), "private-archive-stop");
            closer.setDaemon(true);
            closer.start();
        }
    }

    private void cancelRequest() {
        GeckoResult previous = current;
        if (previous != null) main.post(previous::cancel);
    }

    private static void closeBody(InputStream stream) {
        try { stream.close(); } catch (IOException ignored) {}
    }
}
