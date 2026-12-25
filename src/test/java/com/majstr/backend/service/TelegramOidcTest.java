package com.majstr.backend.service;

import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;

import java.math.BigInteger;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A Telegram ID token is believed only with Telegram's signature, Telegram as the issuer, OUR bot as the
 * audience, issued just now, the nonce we sent (when it comes back) and a numeric user id (iteration-telegram-login).
 */
class TelegramOidcTest {

    private static final String BOT = "7012345678";
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final KeyPair TELEGRAM = rsa();
    private static final KeyPair FORGER = rsa();

    private final AtomicReference<Map<String, String>> posted = new AtomicReference<>();
    private final AtomicReference<String> answer = new AtomicReference<>();
    private final TelegramOidc oidc = new TelegramOidc(BOT, "secret", "https://majstr.pro/auth/telegram/callback",
            () -> jwks("k1", (RSAPublicKey) TELEGRAM.getPublic()),
            body -> {
                posted.set(body);
                return answer.get();
            }, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void theCodeIsExchangedWithThePkceVerifier_andTheCheckedTokenGivesTheNumericTelegramId() {
        answer.set("{\"access_token\":\"x\",\"id_token\":\"" + token(TELEGRAM, BOT, TelegramOidc.ISSUER, 60,
                Map.of("id", 987654321L, "name", "Петро Майстер", "preferred_username", "petro", "nonce", "n1")) + "\"}");

        TelegramOidc.Identity id = oidc.exchange("the-code", "the-verifier", "n1");

        assertThat(id.id()).isEqualTo(987654321L);
        assertThat(id.name()).isEqualTo("Петро Майстер");
        assertThat(id.username()).isEqualTo("petro");
        assertThat(posted.get()).containsEntry("code", "the-code").containsEntry("code_verifier", "the-verifier")
                .containsEntry("client_id", BOT).containsEntry("grant_type", "authorization_code")
                .containsEntry("redirect_uri", "https://majstr.pro/auth/telegram/callback");
    }

    @Test
    void anotherBotsTokenAForgedOneAnotherIssuerAStaleOneAndAnotherRequestsNonceAreRefused() {
        Map<String, Object> ok = Map.of("id", 1L, "nonce", "n1");
        assertThatThrownBy(() -> oidc.verify(token(TELEGRAM, "999", TelegramOidc.ISSUER, 60, ok), "n1"))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> oidc.verify(token(FORGER, BOT, TelegramOidc.ISSUER, 60, ok), "n1"))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> oidc.verify(token(TELEGRAM, BOT, "https://evil.example", 60, ok), "n1"))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> oidc.verify(token(TELEGRAM, BOT, TelegramOidc.ISSUER, 3000, ok), "n1"))
                .as("issued 50 minutes ago — not for this request").isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> oidc.verify(token(TELEGRAM, BOT, TelegramOidc.ISSUER, 60, ok), "another"))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> oidc.verify(token(TELEGRAM, BOT, TelegramOidc.ISSUER, 60, Map.of("nonce", "n1")), "n1"))
                .as("no user id").isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> oidc.verify("not-a-token", "n1")).isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void aTokenWithoutANonceIsTakenOnTheStateAndPkce_andAGivenNameAndFamilyNameMakeTheName() {
        TelegramOidc.Identity id = oidc.verify(token(TELEGRAM, BOT, TelegramOidc.ISSUER, 60,
                Map.of("id", "42", "given_name", "Іван", "family_name", "Коваль")), "n1");

        assertThat(id.id()).isEqualTo(42L);
        assertThat(id.name()).isEqualTo("Іван Коваль");
        assertThat(id.username()).isNull();
    }

    @Test
    void aRefusedExchangeOrAnAnswerWithoutAnIdTokenIsBadCredentials() {
        TelegramOidc failing = new TelegramOidc(BOT, "secret", "https://x/cb", () -> "{}",
                body -> {
                    throw new IllegalStateException("Telegram token endpoint answered 400");
                }, Clock.fixed(NOW, ZoneOffset.UTC));
        assertThatThrownBy(() -> failing.exchange("c", "v", "n")).isInstanceOf(BadCredentialsException.class);
        answer.set("{\"error\":\"invalid_grant\"}");
        assertThatThrownBy(() -> oidc.exchange("c", "v", "n")).isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void telegramsGzippedAnswerIsReadAsText_andAPlainOneAsIs() throws Exception {
        // 2026-12-24: Telegram gzips its keys whether asked or not, and Java's HttpClient does not unpack them —
        // the keys never parsed and every sign-in came back 401.
        String keys = jwks("k1", (RSAPublicKey) TELEGRAM.getPublic());
        java.io.ByteArrayOutputStream packed = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(packed)) {
            gz.write(keys.getBytes(StandardCharsets.UTF_8));
        }

        assertThat(TelegramOidc.textOf(packed.toByteArray())).isEqualTo(keys);
        assertThat(TelegramOidc.textOf("{\"id_token\":\"Іван\"}".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo("{\"id_token\":\"Іван\"}");
    }

    /** Owner, 2026-12-25: a break on OUR side reaches Sentry; his own refusal does not. */
    @Test
    void ourBreaksAreReported_hisRefusalsAreNot() {
        java.util.List<String> sent = new java.util.ArrayList<>();
        SignInFailures failures = new SignInFailures(Clock.fixed(NOW, ZoneOffset.UTC), (cause, e) -> sent.add(cause));
        java.util.function.Function<String, TelegramOidc> answering = body -> new TelegramOidc(BOT, "secret",
                "https://x/cb", () -> jwks("k1", (RSAPublicKey) TELEGRAM.getPublic()), b -> body,
                Clock.fixed(NOW, ZoneOffset.UTC), failures);

        // His: an expired / used code, a stale or another request's token.
        assertThatThrownBy(() -> answering.apply("{\"error\":\"invalid_grant\"}").exchange("c", "v", "n"))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> oidcWith(failures).verify(token(TELEGRAM, BOT, TelegramOidc.ISSUER, 3000,
                Map.of("id", 1L)), "n")).isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> oidcWith(failures).verify(token(FORGER, BOT, TelegramOidc.ISSUER, 60,
                Map.of("id", 1L)), "n")).isInstanceOf(BadCredentialsException.class);
        assertThat(sent).isEmpty();

        // Ours: our secret refused, an answer without a token, a body we cannot read, the endpoint down.
        assertThatThrownBy(() -> answering.apply("{\"error\":\"invalid_client\"}").exchange("c", "v", "n"))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> answering.apply("{\"access_token\":\"x\"}").exchange("c", "v", "n"))
                .isInstanceOf(BadCredentialsException.class);
        TelegramOidc down = new TelegramOidc(BOT, "secret", "https://x/cb", () -> "{}", b -> {
            throw new IllegalStateException("Telegram token endpoint answered 502");
        }, Clock.fixed(NOW, ZoneOffset.UTC), failures);
        assertThatThrownBy(() -> down.exchange("c", "v", "n")).isInstanceOf(BadCredentialsException.class);
        assertThat(sent).containsExactly("telegram:token-refused", "telegram:token-answer", "telegram:token-endpoint");
    }

    @Test
    void unreadableKeysAndAKeyNoneFitsAreReported() {
        java.util.List<String> sent = new java.util.ArrayList<>();
        SignInFailures failures = new SignInFailures(Clock.fixed(NOW, ZoneOffset.UTC), (cause, e) -> sent.add(cause));
        TelegramOidc unreadable = new TelegramOidc(BOT, "secret", "https://x/cb", () -> "\u001f\u008b garbage",
                b -> "{}", Clock.fixed(NOW, ZoneOffset.UTC), failures);
        assertThatThrownBy(() -> unreadable.verify(token(TELEGRAM, BOT, TelegramOidc.ISSUER, 60, Map.of("id", 1L)), "n"))
                .isInstanceOf(BadCredentialsException.class);
        assertThat(sent).containsExactly("telegram:keys", "telegram:unknown-key");

        sent.clear();
        TelegramOidc rotated = new TelegramOidc(BOT, "secret", "https://x/cb",
                () -> jwks("k2", (RSAPublicKey) TELEGRAM.getPublic()), b -> "{}", Clock.fixed(NOW, ZoneOffset.UTC),
                new SignInFailures(Clock.fixed(NOW, ZoneOffset.UTC), (cause, e) -> sent.add(cause)));
        assertThatThrownBy(() -> rotated.verify(token(TELEGRAM, BOT, TelegramOidc.ISSUER, 60, Map.of("id", 1L)), "n"))
                .isInstanceOf(BadCredentialsException.class);
        assertThat(sent).containsExactly("telegram:unknown-key");
    }

    private static TelegramOidc oidcWith(SignInFailures failures) {
        return new TelegramOidc(BOT, "secret", "https://x/cb", () -> jwks("k1", (RSAPublicKey) TELEGRAM.getPublic()),
                b -> "{}", Clock.fixed(NOW, ZoneOffset.UTC), failures);
    }

    @Test
    void theSignInAddressAsksForThisBotTheBotAccessScopeAndS256() {
        String url = oidc.authorizeUrl("st", "ch", "nn");
        Map<String, String> q = query(url);

        assertThat(url).startsWith("https://oauth.telegram.org/auth?");
        assertThat(q).containsEntry("client_id", BOT).containsEntry("response_type", "code")
                .containsEntry("scope", "openid profile telegram:bot_access")
                .containsEntry("state", "st").containsEntry("code_challenge", "ch")
                .containsEntry("code_challenge_method", "S256").containsEntry("nonce", "nn")
                .containsEntry("redirect_uri", "https://majstr.pro/auth/telegram/callback");
    }

    @Test
    void theBotIdIsTheNumberBeforeTheColon_andItIsOffWithoutTheSecret() {
        assertThat(TelegramOidc.botIdOf("7012345678:AAH-xyz")).isEqualTo("7012345678");
        assertThat(TelegramOidc.botIdOf("garbage")).isEmpty();
        assertThat(TelegramOidc.botIdOf(null)).isEmpty();
        assertThat(oidc.enabled()).isTrue();
        assertThat(new TelegramOidc(BOT, " ", "https://x/cb", () -> "{}", null, Clock.systemUTC()).enabled()).isFalse();
        assertThat(new TelegramOidc("", "s", "https://x/cb", () -> "{}", null, Clock.systemUTC()).enabled()).isFalse();
    }

    private static Map<String, String> query(String url) {
        Map<String, String> out = new HashMap<>();
        for (String pair : url.substring(url.indexOf('?') + 1).split("&")) {
            String[] kv = pair.split("=", 2);
            out.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        return out;
    }

    private static String token(KeyPair signer, String audience, String issuer, long issuedSecondsAgo,
                                Map<String, Object> claims) {
        return Jwts.builder()
                .header().keyId("k1").and()
                .subject("1234123412341234123")
                .issuer(issuer)
                .audience().add(audience).and()
                .issuedAt(Date.from(NOW.minusSeconds(issuedSecondsAgo)))
                .expiration(Date.from(NOW.plusSeconds(3600)))
                .claims(claims)
                .signWith(signer.getPrivate(), Jwts.SIG.RS256)
                .compact();
    }

    private static String jwks(String kid, RSAPublicKey key) {
        return "{\"keys\":[{\"kty\":\"RSA\",\"alg\":\"RS256\",\"use\":\"sig\",\"kid\":\"" + kid
                + "\",\"n\":\"" + b64(key.getModulus()) + "\",\"e\":\"" + b64(key.getPublicExponent()) + "\"}]}";
    }

    private static String b64(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = java.util.Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static KeyPair rsa() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
