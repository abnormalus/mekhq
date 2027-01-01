/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MekHQ.
 *
 * MekHQ is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MekHQ is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MekHQ was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */
package mekhq.campaign.multiplayer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.swing.SwingUtilities;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

/**
 * Small, HTTPS-only campaign gateway. It deliberately does not reuse MegaMek's battle packet protocol:
 * campaign permissions and proposals have different semantics. The browser is an independent guest client
 * and never receives access to a mutable campaign object or any local file.
 */
public final class CampaignSessionServer implements AutoCloseable {
    private static final int MAX_FORM_BYTES = 4096;
    private static final String COOKIE = "MekHQCoop";
    private static final int PASSWORD_ITERATIONS = 210_000;

    private final CampaignSession session;
    private final HttpsServer server;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
          new LinkedBlockingQueue<>(32), Thread.ofPlatform().daemon().name("mekhq-coop-", 0).factory(),
          new ThreadPoolExecutor.AbortPolicy());
    private final byte[] salt = new byte[16];
    private final byte[] passwordHash;
    private volatile boolean closed;
    private Instant attemptWindow = Instant.EPOCH;
    private int attempts;

    /**
     * A supplied PKCS#12 certificate is required even on loopback. No insecure HTTP fallback or automatic
     * certificate trust is provided. The host explicitly chooses which interface to expose.
     */
    public CampaignSessionServer(CampaignSession session, InetSocketAddress address, Path keyStore,
          char[] keyStorePassword, char[] joinPassword) throws Exception {
        this.session = session;
        if (joinPassword.length < 12 || joinPassword.length > 128) {
            throw new IllegalArgumentException("Use a campaign password of 12–128 characters.");
        }
        new SecureRandom().nextBytes(salt);
        passwordHash = derive(joinPassword, salt);

        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keyStore)) {
            keys.load(in, keyStorePassword);
        }
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, keyStorePassword);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);

        server = HttpsServer.create(address, 16);
        server.setHttpsConfigurator(new HttpsConfigurator(tls) {
            @Override
            public void configure(com.sun.net.httpserver.HttpsParameters parameters) {
                var settings = getSSLContext().getDefaultSSLParameters();
                settings.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
                parameters.setSSLParameters(settings);
            }
        });
        server.setExecutor(workers);
        server.createContext("/", this::route);
        server.start();
    }

    public InetSocketAddress address() {
        return server.getAddress();
    }

    private static byte[] derive(char[] password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password, salt, PASSWORD_ITERATIONS, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    // Global fixed-window limit also covers attempts from changing network addresses.
    private synchronized boolean permitLoginAttempt() {
        Instant now = Clock.systemUTC().instant();
        if (!now.isBefore(attemptWindow.plusSeconds(60))) {
            attemptWindow = now;
            attempts = 0;
        }
        return ++attempts <= 12;
    }

    private boolean passwordMatches(String supplied) throws Exception {
        char[] password = supplied.toCharArray();
        try {
            if (password.length > 128) {
                return false;
            }
            byte[] candidate = derive(password, salt);
            try {
                return MessageDigest.isEqual(passwordHash, candidate);
            } finally {
                Arrays.fill(candidate, (byte) 0);
            }
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    /**
     * The HTTP worker never touches Campaign or session state directly. A single EDT operation includes
     * permission checks and any campaign reads, so a stale network request cannot race the host's decision.
     */
    private <T> T onHost(Callable<T> operation) throws Exception {
        FutureTask<T> task = new FutureTask<>(() -> {
            if (closed) {
                throw new IllegalStateException("Session closed.");
            }
            return operation.call();
        });
        SwingUtilities.invokeLater(task);
        try {
            return task.get(15, TimeUnit.SECONDS);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw ex;
        } finally {
            task.cancel(false);
        }
    }

    private void route(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                String path = exchange.getRequestURI().getPath();
                String method = exchange.getRequestMethod();
                if (method.equals("GET") && path.equals("/")) {
                    showGuest(exchange);
                } else if (method.equals("POST") && path.equals("/join")) {
                    join(exchange);
                } else if (method.equals("POST") && path.equals("/propose")) {
                    propose(exchange);
                } else {
                    page(exchange, 404, "Not found", "<p>This route does not exist.</p>");
                }
            } catch (SecurityException ex) {
                page(exchange, 403, "Access denied", "<p>Session revoked, expired, or not authorized.</p><a href='/'>Return</a>");
            } catch (IllegalArgumentException | IllegalStateException ex) {
                page(exchange, 400, "Request rejected", "<p>Check your input, access or offer availability, then refresh.</p><a href='/'>Return</a>");
            } catch (Exception ex) {
                // Do not return internal exception details, credentials, or local paths to guests.
                page(exchange, 503, "Campaign unavailable", "<p>Try again when the host is ready.</p>");
            }
        }
    }

    private void join(HttpExchange exchange) throws Exception {
        if (!permitLoginAttempt()) {
            page(exchange, 429, "Please wait", "<p>Too many join attempts. Try again in a minute.</p>");
            return;
        }
        Map<String, String> form = readForm(exchange);
        if (!passwordMatches(form.getOrDefault("password", ""))) {
            page(exchange, 403, "Access denied", "<p>Incorrect campaign password.</p><a href='/'>Return</a>");
            return;
        }
        CampaignSession.Enrollment enrollment = onHost(() -> session.enroll(form.getOrDefault("name", "")));
        exchange.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + enrollment.token()
              + "; Path=/; Secure; HttpOnly; SameSite=Strict");
        redirect(exchange);
    }

    private void propose(HttpExchange exchange) throws Exception {
        Map<String, String> form = readForm(exchange);
        String sessionToken = token(exchange);
        onHost(() -> session.suggest(sessionToken, form.getOrDefault("csrf", ""),
              UUID.fromString(form.getOrDefault("offer", "")), form.getOrDefault("date", ""),
              form.getOrDefault("price", "")));
        redirect(exchange);
    }

    private static Map<String, String> readForm(HttpExchange exchange) throws IOException {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.equalsIgnoreCase("application/x-www-form-urlencoded")) {
            throw new IllegalArgumentException("Only browser form submissions are accepted.");
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_FORM_BYTES + 1);
        if (bytes.length > MAX_FORM_BYTES) {
            throw new IllegalArgumentException("Request too large.");
        }
        Map<String, String> form = new HashMap<>();
        for (String entry : new String(bytes, StandardCharsets.UTF_8).split("&")) {
            String[] pair = entry.split("=", 2);
            if (pair.length != 2 || form.putIfAbsent(URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                  URLDecoder.decode(pair[1], StandardCharsets.UTF_8)) != null) {
                throw new IllegalArgumentException("Invalid form.");
            }
        }
        return form;
    }

    private static String token(HttpExchange exchange) {
        String cookies = exchange.getRequestHeaders().getFirst("Cookie");
        if (cookies != null) {
            for (String cookie : cookies.split(";")) {
                String prefix = COOKIE + "=";
                if (cookie.strip().startsWith(prefix)) {
                    return cookie.strip().substring(prefix.length());
                }
            }
        }
        return "";
    }

    private void showGuest(HttpExchange exchange) throws Exception {
        CampaignSession.GuestView view;
        try {
            String sessionToken = token(exchange);
            view = onHost(() -> session.view(sessionToken));
        } catch (SecurityException ex) {
            page(exchange, 200, "Join campaign", """
                  <form method='post' action='/join'>
                  <label>Display name <input name='name' required maxlength='40' autocomplete='nickname'></label>
                  <label>Campaign password <input name='password' type='password' required maxlength='128'
                  autocomplete='current-password'></label><button>Request access</button></form>""");
            return;
        }
        if (!view.guest().approved()) {
            page(exchange, 200, "Awaiting host approval", "<p>The host must approve your access.</p><a href='/'>Refresh</a>");
            return;
        }
        var snapshot = view.snapshot();
        StringBuilder body = new StringBuilder("<p>").append(escape(snapshot.date())).append(" · Funds: ")
              .append(escape(snapshot.funds())).append("</p><a href='/'>Refresh</a><h2>Unit roster</h2><ul>");
        for (var unit : snapshot.roster()) {
            body.append("<li>").append(escape(unit.name())).append(unit.available() ? " — Available" : " — Unavailable")
                  .append("</li>");
        }
        body.append("</ul><h2>Unit market</h2><table><thead><tr><th>Unit</th><th>Market</th><th>Price</th>")
              .append("<th>Transit</th><th>Action</th></tr></thead><tbody>");
        for (var offer : snapshot.offers()) {
            body.append("<tr><td>").append(escape(offer.name())).append("</td><td>").append(escape(offer.category()))
                  .append("</td><td>").append(escape(offer.price())).append("</td><td>").append(offer.transitDays())
                  .append(" days</td><td>");
            if (view.guest().canSuggest()) {
                body.append("<form method='post' action='/propose'>")
                      .append(hidden("csrf", view.csrf())).append(hidden("offer", offer.id().toString()))
                      .append(hidden("date", snapshot.date())).append(hidden("price", offer.price()))
                      .append("<button>Suggest purchase</button></form>");
            } else {
                body.append("Read only");
            }
            body.append("</td></tr>");
        }
        body.append("</tbody></table><h2>Your proposals</h2><ul>");
        for (var proposal : view.proposals()) {
            body.append("<li>").append(escape(proposal.offer().name())).append(" — ").append(proposal.status())
                  .append("</li>");
        }
        body.append("</ul><p>Approved means the market processed the offer; check the campaign for delivery.</p>");
        page(exchange, 200, snapshot.title(), body.toString());
    }

    private static String hidden(String name, String value) {
        return "<input type='hidden' name='" + escape(name) + "' value='" + escape(value) + "'>";
    }

    static String escape(String value) {
        return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
              .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static void headers(HttpExchange exchange) {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.getResponseHeaders().set("Content-Security-Policy",
              "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'");
    }

    private static void redirect(HttpExchange exchange) throws IOException {
        headers(exchange);
        exchange.getResponseHeaders().set("Location", "/");
        exchange.sendResponseHeaders(303, -1);
    }

    private static void page(HttpExchange exchange, int status, String title, String body) throws IOException {
        headers(exchange);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        String html = """
              <!doctype html><html lang='en'><meta charset='utf-8'><meta name='viewport' content='width=device-width'>
              <style>body{font:16px system-ui;max-width:1100px;margin:2rem auto;padding:0 1rem;background:#161c25;color:#eee}
              a{color:#8adce7}h1,h2{color:#8adce7}label{display:block;margin:1rem 0}button,input{font:inherit;padding:.4rem}
              table{border-collapse:collapse;width:100%}td,th{text-align:left;padding:.5rem;border-bottom:1px solid #56606d}
              </style><title>Shared campaign</title><main><h1>""" + escape(title) + "</h1>" + body + "</main></html>";
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        closed = true;
        server.stop(0);
        workers.shutdownNow();
        Arrays.fill(passwordHash, (byte) 0);
    }
}
