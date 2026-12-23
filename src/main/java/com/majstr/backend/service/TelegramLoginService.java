package com.majstr.backend.service;

import com.majstr.backend.dto.AuthResponse;
import com.majstr.backend.dto.TelegramLoginCompleteRequest;
import com.majstr.backend.dto.TelegramLoginResult;
import com.majstr.backend.dto.TelegramLoginStatus;
import com.majstr.backend.dto.TelegramSignupRequest;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.TelegramLoginException;
import com.majstr.backend.repository.TelegramLinkRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.security.TokenHash;
import com.majstr.backend.telegram.TelegramNotifier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * «Увійти через Telegram» (iteration-telegram-login, V244) — Telegram's own OpenID Connect sign-in.
 *
 * <ol>
 *   <li>{@code start}: a one-time state (its hash stored), the PKCE verifier and a nonce kept here, and the
 *       hash of a secret only the starting browser tab holds. 10 minutes.</li>
 *   <li>Telegram's page opens the Telegram app; he confirms; Telegram sends the browser back to
 *       /auth/telegram/callback with a code.</li>
 *   <li>{@code complete}: the state is spent, the tab's secret must match (a sign-in someone else started and
 *       sent him as a link comes back to HIS browser, which has no secret — refused), the code is exchanged
 *       and the ID token checked ({@link TelegramOidc}). Then: his account (by {@code telegram_id}, or by the
 *       bot chat he linked — the same id), or — new — a 15-minute signup token for the one email field.</li>
 * </ol>
 *
 * <p>An email that already has an account is never linked: Telegram does not prove a mailbox. Telegram is
 * linked from the profile instead ({@code LINK} mode). The network calls run outside any transaction.</p>
 */
@Service
@RequiredArgsConstructor
public class TelegramLoginService {

    static final Duration REQUEST_TTL = Duration.ofMinutes(10);
    static final Duration SIGNUP_TTL = Duration.ofMinutes(15);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final TelegramOidc oidc;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactionManager;
    private final UserRepository userRepository;
    private final TelegramLinkRepository telegramLinkRepository;
    private final AuthService authService;
    private final EmailPolicyService emailPolicyService;
    private final PasswordEncoder passwordEncoder;
    private final TelegramNotifier telegramNotifier;
    private final AbuseLimits abuseLimits;

    private record Request(String browserHash, String codeVerifier, String nonce, String mode, UUID userId,
                           Instant expiresAt) {}

    private record Pending(long telegramId, String name, String username) {}

    // ---- sign in -------------------------------------------------------------------------------------------

    public String start(String browserHash, String ip) {
        abuseLimits.requireLoginFromIp(ip);
        return begin(browserHash, "LOGIN", null);
    }

    public TelegramLoginResult complete(TelegramLoginCompleteRequest req, String ip) {
        abuseLimits.requireLoginFromIp(ip);
        Request request = claim(req, "LOGIN", null);
        TelegramOidc.Identity id = oidc.exchange(req.code(), request.codeVerifier(), request.nonce());
        TelegramLoginResult result = Transactions.write(transactionManager, () -> signIn(id));
        if (result.auth() != null) {
            telegramNotifier.welcomeAfterLogin(result.auth().user().id(), id.id(), id.username());
        }
        return result;
    }

    private TelegramLoginResult signIn(TelegramOidc.Identity id) {
        Optional<User> found = userRepository.findByTelegramId(id.id())
                // He linked the bot before: its private chat id IS his Telegram id — but never over ANOTHER
                // Telegram he signs in with (deep review B2).
                .or(() -> telegramLinkRepository.findByChatId(id.id())
                        .flatMap(link -> userRepository.findById(link.getUserId()))
                        .filter(user -> user.getTelegramId() == null));
        if (found.isPresent()) {
            User user = found.get();
            user.setTelegramId(id.id());
            user.setTelegramUsername(id.username());
            AuthResponse auth = authService.issueTokens(user).withNewAccount(false);
            return new TelegramLoginResult(auth, null, null);
        }
        String token = randomToken();
        jdbc.update("DELETE FROM telegram_signup_pending WHERE expires_at < now()");
        jdbc.update("""
                INSERT INTO telegram_signup_pending (token_hash, telegram_id, full_name, username, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """, TokenHash.of(token), id.id(), id.name(), id.username(),
                Timestamp.from(Instant.now().plus(SIGNUP_TTL)));
        return new TelegramLoginResult(null, token, id.name());
    }

    /** The one email field after a Telegram that has no account yet. */
    public AuthResponse signup(TelegramSignupRequest req, String ip) {
        abuseLimits.requireLoginFromIp(ip);
        String email = req.email().toLowerCase(Locale.ROOT).trim();
        // DNS and bcrypt outside the transaction (review B-121).
        emailPolicyService.assertAcceptable(email);
        String unusablePassword = passwordEncoder.encode(UUID.randomUUID().toString());
        AuthResponse auth = Transactions.write(transactionManager, () -> {
            // Spent in the same transaction as the account: an email already taken rolls it back, so he can
            // type another one.
            List<Pending> pending = jdbc.query("""
                    DELETE FROM telegram_signup_pending WHERE token_hash = ? AND expires_at > now()
                    RETURNING telegram_id, full_name, username
                    """, (rs, i) -> new Pending(rs.getLong("telegram_id"), rs.getString("full_name"),
                    rs.getString("username")), TokenHash.of(req.signupToken()));
            if (pending.isEmpty()) {
                throw new TelegramLoginException("error.telegram-login.expired", "TELEGRAM_LOGIN_EXPIRED", false);
            }
            Pending p = pending.getFirst();
            return authService.createTelegramAccount(req, email, p.telegramId(), p.name(), p.username(),
                    unusablePassword);
        });
        User user = userRepository.findById(auth.user().id()).orElseThrow();
        telegramNotifier.welcomeAfterLogin(user.getId(), user.getTelegramId(), user.getTelegramUsername());
        return auth;
    }

    // ---- link from the profile ------------------------------------------------------------------------------

    public String startLink(UUID userId, String browserHash) {
        return begin(browserHash, "LINK", userId);
    }

    public TelegramLoginStatus completeLink(UUID userId, TelegramLoginCompleteRequest req) {
        Request request = claim(req, "LINK", userId);
        TelegramOidc.Identity id = oidc.exchange(req.code(), request.codeVerifier(), request.nonce());
        Transactions.write(transactionManager, () -> {
            Optional<User> other = userRepository.findByTelegramId(id.id());
            if (other.isPresent() && !other.get().getId().equals(userId)) {
                throw new TelegramLoginException("error.telegram-login.taken", "TELEGRAM_TAKEN", true);
            }
            User user = userRepository.findById(userId).orElseThrow();
            user.setTelegramId(id.id());
            user.setTelegramUsername(id.username());
            return null;
        });
        telegramNotifier.welcomeAfterLogin(userId, id.id(), id.username());
        return status(userId);
    }

    /** Refused while Telegram is his only way in: no password of his own and no Google. */
    public TelegramLoginStatus unlink(UUID userId) {
        Transactions.write(transactionManager, () -> {
            User user = userRepository.findById(userId).orElseThrow();
            if (!otherWayIn(user)) {
                throw new TelegramLoginException("error.telegram-login.only-way-in", "TELEGRAM_ONLY_SIGN_IN", true);
            }
            user.setTelegramId(null);
            user.setTelegramUsername(null);
            // The bot's chat id IS that Telegram id and signs in too (deep review B2): unlinking Telegram unlinks
            // the bot as well, or the same Telegram walks straight back in.
            telegramLinkRepository.findById(userId).ifPresent(telegramLinkRepository::delete);
            return null;
        });
        return status(userId);
    }

    public TelegramLoginStatus status(UUID userId) {
        return Transactions.read(transactionManager, () -> {
            User user = userRepository.findById(userId).orElseThrow();
            boolean linked = user.getTelegramId() != null;
            return new TelegramLoginStatus(oidc.enabled(), linked, user.getTelegramUsername(),
                    linked && otherWayIn(user));
        });
    }

    private static boolean otherWayIn(User user) {
        return user.isPasswordSet() || user.getGoogleSub() != null;
    }

    // ---- the one-time request -------------------------------------------------------------------------------

    private String begin(String browserHash, String mode, UUID userId) {
        if (!oidc.enabled()) {
            throw new ResourceNotFoundException("Telegram sign-in is not configured");
        }
        String state = randomToken();
        String verifier = randomToken();
        String nonce = randomToken();
        Transactions.write(transactionManager, () -> {
            jdbc.update("DELETE FROM telegram_login_request WHERE expires_at < now()");
            jdbc.update("""
                    INSERT INTO telegram_login_request
                        (state_hash, browser_hash, code_verifier, nonce, mode, user_id, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, TokenHash.of(state), browserHash, verifier, nonce, mode, userId,
                    Timestamp.from(Instant.now().plus(REQUEST_TTL)));
            return null;
        });
        return oidc.authorizeUrl(state, B64.encodeToString(sha256(verifier)), nonce);
    }

    /**
     * Spends the state — whatever happens next, it never works twice — then checks it is live, of this mode
     * (and this master's, for a link), and finished by the tab that started it.
     */
    private Request claim(TelegramLoginCompleteRequest req, String mode, UUID userId) {
        if (!oidc.enabled()) {
            throw new ResourceNotFoundException("Telegram sign-in is not configured");
        }
        List<Request> found = Transactions.write(transactionManager, () -> jdbc.query("""
                DELETE FROM telegram_login_request WHERE state_hash = ?
                RETURNING browser_hash, code_verifier, nonce, mode, user_id, expires_at
                """, (rs, i) -> new Request(rs.getString("browser_hash"), rs.getString("code_verifier"),
                rs.getString("nonce"), rs.getString("mode"), rs.getObject("user_id", UUID.class),
                rs.getTimestamp("expires_at").toInstant()), TokenHash.of(req.state())));
        if (found.isEmpty()) {
            throw new TelegramLoginException("error.telegram-login.expired", "TELEGRAM_LOGIN_EXPIRED", false);
        }
        Request request = found.getFirst();
        if (request.expiresAt().isBefore(Instant.now()) || !mode.equals(request.mode())
                || (userId != null && !userId.equals(request.userId()))) {
            throw new TelegramLoginException("error.telegram-login.expired", "TELEGRAM_LOGIN_EXPIRED", false);
        }
        if (!MessageDigest.isEqual(hex(sha256(req.browserSecret())).getBytes(StandardCharsets.UTF_8),
                request.browserHash().getBytes(StandardCharsets.UTF_8))) {
            throw new TelegramLoginException("error.telegram-login.other-browser", "TELEGRAM_OTHER_BROWSER", false);
        }
        return request;
    }

    static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return B64.encodeToString(bytes);
    }

    static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    /** For a test that plays the browser: what /start must be sent for this secret. */
    static String browserHashOf(String secret) {
        return hex(sha256(secret));
    }
}
