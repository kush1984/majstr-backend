package com.majstr.backend.service;

import com.majstr.backend.config.BotProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwsHeader;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.LocatorAdapter;
import io.jsonwebtoken.security.Jwk;
import io.jsonwebtoken.security.JwkSet;
import io.jsonwebtoken.security.Jwks;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

/**
 * Telegram's own «Log in with Telegram» (OpenID Connect, https://core.telegram.org/bots/telegram-login):
 * the address that starts it, the code → ID token exchange (server to server, with the client secret and the
 * PKCE verifier), and the checks on the token — Telegram's signature (keys from its JWKS, cached), Telegram
 * as the issuer, OUR bot as the audience, not expired, issued just now, and the nonce we sent when it comes
 * back. The client id IS the bot id: the number before «:» in the bot token.
 *
 * <p>What it proves: {@code id} — the numeric Telegram user id (the {@code profile} scope; NOT {@code sub},
 * which Telegram keeps separate). For a private chat it is the bot's {@code chat_id} too.</p>
 *
 * <p>No storage and no transaction here: the two network calls run before any database work (review B-121).</p>
 */
@Slf4j
@Component
public class TelegramOidc {

    static final String ISSUER = "https://oauth.telegram.org";
    static final String AUTHORIZE = ISSUER + "/auth";
    static final String TOKEN = ISSUER + "/token";
    static final String JWKS = ISSUER + "/.well-known/jwks.json";
    /** {@code telegram:bot_access}: the bot may write to him after he signs in (owner, 2026-12-22). */
    static final String SCOPE = "openid profile telegram:bot_access";
    private static final Duration KEYS_TTL = Duration.ofHours(1);
    private static final Duration REFETCH_FLOOR = Duration.ofMinutes(1);
    /** The exchange happens seconds after he confirms: an older token was not issued for this request. */
    private static final Duration MAX_AGE = Duration.ofMinutes(10);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** What a checked token proves: the Telegram user id, and the name and @username Telegram sent. */
    public record Identity(long id, String name, String username) {}

    private final String botId;
    private final String clientSecret;
    private final String redirectUri;
    private final Supplier<String> fetchKeys;
    private final Function<Map<String, String>, String> postToken;
    private final Clock clock;
    private final SignInFailures failures;
    private volatile Map<String, Key> keys = Map.of();
    private volatile Instant fetchedAt = Instant.EPOCH;

    @Autowired
    public TelegramOidc(BotProperties bot,
                        @Value("${app.auth.telegram.client-secret:}") String clientSecret,
                        @Value("${app.auth.telegram.redirect-uri:}") String redirectUri) {
        this(botIdOf(bot.telegramToken()), clientSecret, redirectUri, TelegramOidc::fetchKeysFromTelegram, null,
                Clock.systemUTC());
    }

    TelegramOidc(String botId, String clientSecret, String redirectUri, Supplier<String> fetchKeys,
                 Function<Map<String, String>, String> postToken, Clock clock) {
        this(botId, clientSecret, redirectUri, fetchKeys, postToken, clock, SignInFailures.toSentry(clock));
    }

    TelegramOidc(String botId, String clientSecret, String redirectUri, Supplier<String> fetchKeys,
                 Function<Map<String, String>, String> postToken, Clock clock, SignInFailures failures) {
        this.failures = failures;
        this.botId = botId == null ? "" : botId;
        this.clientSecret = clientSecret == null ? "" : clientSecret.trim();
        this.redirectUri = redirectUri == null ? "" : redirectUri.trim();
        this.fetchKeys = fetchKeys;
        this.postToken = postToken != null ? postToken : this::postToTelegram;
        this.clock = clock;
    }

    /** «123456:ABC…» → «123456»; blank when there is no bot. */
    static String botIdOf(String token) {
        if (token == null) {
            return "";
        }
        int colon = token.indexOf(':');
        String id = colon > 0 ? token.substring(0, colon).trim() : "";
        return id.chars().allMatch(Character::isDigit) ? id : "";
    }

    /** Off until the bot token AND TELEGRAM_LOGIN_CLIENT_SECRET are set — the endpoints then answer 404. */
    public boolean enabled() {
        return !botId.isEmpty() && !clientSecret.isEmpty() && !redirectUri.isEmpty();
    }

    /** Where the browser goes: Telegram's page, which opens the Telegram app to confirm. */
    public String authorizeUrl(String state, String codeChallenge, String nonce) {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("client_id", botId);
        q.put("redirect_uri", redirectUri);
        q.put("response_type", "code");
        q.put("scope", SCOPE);
        q.put("state", state);
        q.put("code_challenge", codeChallenge);
        q.put("code_challenge_method", "S256");
        q.put("nonce", nonce);
        return AUTHORIZE + "?" + form(q);
    }

    /** The code Telegram sent back → the checked identity. Anything off is a {@link BadCredentialsException}. */
    public Identity exchange(String code, String codeVerifier, String nonce) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("grant_type", "authorization_code");
        body.put("code", code);
        body.put("redirect_uri", redirectUri);
        body.put("client_id", botId);
        body.put("code_verifier", codeVerifier);
        String response;
        try {
            response = postToken.apply(body);
        } catch (RuntimeException e) {
            // Unreachable, a timeout, a 5xx: nothing he did.
            log.warn("Telegram token exchange failed: {}", e.getMessage());
            failures.report("telegram:token-endpoint", "Telegram's token endpoint failed", e);
            throw new BadCredentialsException("Telegram did not accept the code");
        }
        JsonNode node;
        try {
            node = JSON.readTree(response);
        } catch (RuntimeException e) {
            failures.report("telegram:token-answer", "Telegram's token answer could not be parsed", e);
            throw new BadCredentialsException("Telegram answered without an ID token");
        }
        String error = node.path("error").asString("");
        if (!error.isBlank()) {
            // invalid_grant = HIS code (expired, used, another tab's): a refusal, not a break. Anything else
            // (invalid_client: our secret) is ours — the error code is OAuth's fixed vocabulary, safe to send.
            if (!"invalid_grant".equals(error)) {
                failures.report("telegram:token-refused", "Telegram refused our token request: "
                        + error.replaceAll("[^a-z_]", ""), null);
            }
            throw new BadCredentialsException("Telegram did not accept the code");
        }
        String idToken = node.path("id_token").asString("");
        if (idToken.isBlank()) {
            failures.report("telegram:token-answer", "Telegram answered without an ID token", null);
            throw new BadCredentialsException("Telegram answered without an ID token");
        }
        return verify(idToken, nonce);
    }

    Identity verify(String idToken, String nonce) {
        Claims claims;
        try {
            claims = Jwts.parser()
                    .keyLocator(new LocatorAdapter<Key>() {
                        @Override
                        protected Key locate(JwsHeader header) {
                            return keyFor(header.getKeyId());
                        }
                    })
                    .clock(() -> java.util.Date.from(clock.instant()))
                    .requireIssuer(ISSUER)
                    .requireAudience(botId)
                    .build()
                    .parseSignedClaims(idToken)
                    .getPayload();
        } catch (JwtException | IllegalArgumentException e) {
            throw new BadCredentialsException("Invalid Telegram token");
        }
        if (claims.getIssuedAt() == null
                || claims.getIssuedAt().toInstant().isBefore(clock.instant().minus(MAX_AGE))) {
            throw new BadCredentialsException("Stale Telegram token");
        }
        // The docs show the nonce only for the JS library; when Telegram echoes it, it must be ours.
        Object sentBack = claims.get("nonce");
        if (sentBack != null && !sentBack.toString().equals(nonce)) {
            throw new BadCredentialsException("Telegram token for another request");
        }
        Object rawId = claims.get("id");
        long id;
        try {
            id = rawId instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(rawId));
        } catch (NumberFormatException e) {
            throw new BadCredentialsException("Telegram token without a user id");
        }
        if (id <= 0) {
            throw new BadCredentialsException("Telegram token without a user id");
        }
        return new Identity(id, name(claims), trimToNull(claims.get("preferred_username", String.class)));
    }

    private static String name(Claims claims) {
        String name = trimToNull(claims.get("name", String.class));
        if (name != null) {
            return name;
        }
        String joined = ((nz(claims.get("given_name", String.class)) + " "
                + nz(claims.get("family_name", String.class))).trim());
        return joined.isEmpty() ? null : joined;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private Key keyFor(String kid) {
        if (kid == null) {
            throw new BadCredentialsException("Telegram token without a key id");
        }
        Instant now = clock.instant();
        Key key = keys.get(kid);
        boolean stale = fetchedAt.plus(KEYS_TTL).isBefore(now);
        boolean mayRefetch = fetchedAt.plus(REFETCH_FLOOR).isBefore(now);
        if (stale || (key == null && mayRefetch)) {
            refresh(now);
            key = keys.get(kid);
        }
        if (key == null) {
            // The token came server to server from Telegram: a key we cannot match is ours.
            failures.report("telegram:unknown-key", "No Telegram signing key fits the token", null);
            throw new BadCredentialsException("Unknown Telegram key");
        }
        return key;
    }

    private synchronized void refresh(Instant now) {
        try {
            JwkSet set = Jwks.setParser().build().parse(fetchKeys.get());
            Map<String, Key> next = new HashMap<>();
            for (Jwk<?> jwk : set.getKeys()) {
                if (jwk.getId() != null) {
                    next.put(jwk.getId(), jwk.toKey());
                }
            }
            keys = Map.copyOf(next);
            fetchedAt = now;
        } catch (RuntimeException e) {
            // Keep the old keys: a Telegram hiccup must not refuse a key we already hold.
            log.warn("Could not refresh Telegram signing keys: {}", e.getMessage());
            failures.report("telegram:keys", "Could not read Telegram's signing keys", e);
            fetchedAt = now.minus(KEYS_TTL).plus(REFETCH_FLOOR);
        }
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    private String postToTelegram(Map<String, String> body) {
        String basic = Base64.getEncoder().encodeToString(
                (botId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(URI.create(TOKEN))
                            .timeout(Duration.ofSeconds(10))
                            .header("Authorization", "Basic " + basic)
                            .header("Content-Type", "application/x-www-form-urlencoded")
                            .POST(HttpRequest.BodyPublishers.ofString(form(body)))
                            .build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            // OAuth's refusals come as 400 with {"error": …} — read like a 200, so exchange() can tell his refusal
            // (invalid_grant) from ours.
            if (response.statusCode() != 200 && response.statusCode() != 400) {
                throw new IllegalStateException("Telegram token endpoint answered " + response.statusCode());
            }
            return textOf(response.body());
        } catch (IOException e) {
            throw new IllegalStateException("Telegram token endpoint unreachable", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted calling Telegram", e);
        }
    }

    /**
     * Telegram gzips its answers whether asked or not (2026-12-24), and Java's HttpClient never unpacks a body:
     * gzip's two magic bytes mean «unpack», anything else is the UTF-8 text itself.
     */
    static String textOf(byte[] body) {
        if (body.length > 1 && (body[0] & 0xFF) == 0x1F && (body[1] & 0xFF) == 0x8B) {
            try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("Telegram sent a broken gzip body", e);
            }
        }
        return new String(body, StandardCharsets.UTF_8);
    }

    private static String fetchKeysFromTelegram() {
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            HttpResponse<byte[]> response = http.send(
                    HttpRequest.newBuilder(URI.create(JWKS)).timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Telegram keys answered " + response.statusCode());
            }
            return textOf(response.body());
        } catch (IOException e) {
            throw new IllegalStateException("Telegram keys unreachable", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted fetching Telegram keys", e);
        }
    }
}
