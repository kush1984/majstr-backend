package com.majstr.backend.service;

import com.majstr.backend.dto.TelegramSignupRequest;
import com.majstr.backend.exception.TelegramLoginException;
import com.majstr.backend.dto.AuthResponse;
import com.majstr.backend.dto.GoogleSignInRequest;
import com.majstr.backend.dto.LoginRequest;
import com.majstr.backend.dto.RegisterRequest;
import com.majstr.backend.dto.UserResponse;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.UserTrade;
import com.majstr.backend.exception.EmailAlreadyExistsException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.repository.RefreshTokenRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.repository.UserTradeRepository;
import com.majstr.backend.security.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final UserTradeRepository userTradeRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final RefreshTokenService refreshTokenService;
    private final CatalogTemplateService catalogTemplateService;
    private final EmailVerificationService emailVerificationService;
    private final ReferralService referralService;
    private final EmailPolicyService emailPolicyService;
    private final ProfileService profileService;
    private final PlatformTransactionManager transactionManager;
    private final AbuseLimits abuseLimits;
    private final GoogleIdTokens googleIdTokens;
    private final RefreshTokenRepository refreshTokenRepository;
    private final com.majstr.backend.repository.TelegramLinkRepository telegramLinkRepository;
    private volatile String dummyHash;

    /**
     * The DNS lookup and the password hash come before the transaction: both are slow, this door is
     * anonymous, and neither needs a connection (review B-121).
     */
    public AuthResponse register(RegisterRequest req) {
        String email = req.email().toLowerCase(Locale.ROOT).trim();
        // Anti-abuse: reject disposable/no-mail domains (fail-open on DNS), and dedupe
        // on the canonical form so gmail aliases can't spawn parallel accounts.
        emailPolicyService.assertAcceptable(email);
        String passwordHash = passwordEncoder.encode(req.password());
        return Transactions.write(transactionManager, () -> createAccount(req, email, passwordHash));
    }

    private AuthResponse createAccount(RegisterRequest req, String email, String passwordHash) {
        String canonical = emailPolicyService.canonicalize(email);
        // Serialise same-canonical registrations before the check: otherwise a burst of
        // gmail aliases all read "not taken" together and every one of them gets an account,
        // which is precisely the abuse the canonical column exists to stop.
        userRepository.lockCanonicalEmail(canonical);
        if (userRepository.existsByEmailIgnoreCase(email) || userRepository.existsByEmailCanonical(canonical)) {
            throw new EmailAlreadyExistsException(email);
        }
        // First-touch attribution (ref link wins, then promo code, else DIRECT).
        // A master's m-<code> also yields the inviting user's id. Stamped once here;
        // only an admin can change it later.
        ReferralService.Attribution attribution = referralService.resolve(req.ref(), req.promoCode());
        User user = User.builder()
                .email(email)
                .emailCanonical(canonical)
                .passwordHash(passwordHash)
                // All three optional since V190 — blank is NULL, so a document's fallback rule
                // (ContractorName) and SendReadiness see «not given», never a whitespace name.
                .fullName(trimToNull(req.fullName()))
                .trades(new LinkedHashSet<>(req.tradesOrEmpty()))
                // An older build asked the trades at the door — that IS the answer (V193).
                .tradesOnboardedAt(req.tradesOrEmpty().isEmpty()
                        && (req.customTrades() == null || req.customTrades().isEmpty()) ? null : Instant.now())
                .phone(trimToNull(req.phone()))
                .companyName(trimToNull(req.companyName()))
                // Consent is required (@AssertTrue on the request) — stamp it.
                .consentedToPrivacyAt(Instant.now())
                .referralSource(attribution.source())
                .referredByUserId(attribution.referredByUserId())
                // First-touch UTM (V114) — the channel, stamped once here like the source above.
                // Blank arrives as NULL: an empty tag is "no tag", and the reports bucket NULL
                // explicitly as «без UTM».
                .utmSource(trimToNull(req.utmSource()))
                .utmMedium(trimToNull(req.utmMedium()))
                .utmCampaign(trimToNull(req.utmCampaign()))
                // First-touch referrer host + entry page (V178) — what search traffic has instead
                // of UTM. Normalised here: whatever is not a plain host / path is dropped.
                .firstReferrerHost(FirstTouch.host(req.referrerHost()))
                .firstEntryPath(FirstTouch.path(req.entryPath()))
                // This master's own shareable code (majstr.pro/?ref=m-<code>).
                .referralCode(referralService.generateUniqueCode())
                .build();
        user = userRepository.save(user);
        createCustomTrades(user, req.customTrades());
        // Copy starter catalog templates for every chosen trade (merged, de-duplicated). A new
        // build sends none — the trades screen after login fills the catalog when he picks.
        catalogTemplateService.seedForUser(user);
        // Issue a verification token and email it (async, fail-soft — a mail
        // problem must not break registration; the user can resend later).
        emailVerificationService.issueAndSend(user);
        return issueTokens(user);
    }

    /**
     * «Увійти через Google» — one door for signing in AND registering. The Google account is found by its
     * id, else by its (Google-verified) email — then it is linked — else a new account is created with a
     * verified email and a random password he never needs (he can still set one through «Забули пароль»).
     */
    public AuthResponse signInWithGoogle(GoogleSignInRequest req) {
        if (!googleIdTokens.enabled()) {
            throw new ResourceNotFoundException("Google sign-in is not configured");
        }
        GoogleIdTokens.Identity id = googleIdTokens.verify(req.credential());
        // DNS and bcrypt stay outside the transaction (review B-121); the mail check only for a new address.
        boolean known = Transactions.read(transactionManager, () ->
                userRepository.findByGoogleSub(id.sub()).isPresent()
                        || userRepository.findByEmailIgnoreCase(id.email()).isPresent());
        if (!known) {
            emailPolicyService.assertAcceptable(id.email());
        }
        // An account linked while unverified gets an unusable password too, so this one hash serves both.
        String unusablePassword = passwordEncoder.encode(UUID.randomUUID().toString());
        return Transactions.write(transactionManager, () -> {
            User user = userRepository.findByGoogleSub(id.sub()).orElse(null);
            if (user == null) {
                user = userRepository.findByEmailIgnoreCase(id.email()).orElse(null);
                if (user != null) {
                    link(user, id.sub(), unusablePassword);
                }
            }
            if (user == null) {
                return createGoogleAccount(req, id, unusablePassword).withNewAccount(true);
            }
            return issueTokens(user).withNewAccount(false);
        });
    }

    /**
     * Binds a Google account to the account with its email. An address nobody had confirmed may have been
     * registered by someone else before its owner arrived: then the password and every session are his,
     * not the owner's, so both are dropped and the owner — proven by Google — is the only one left signed in.
     */
    private void link(User user, String sub, String unusablePassword) {
        if (user.getGoogleSub() != null) {
            // His email, but bound to ANOTHER Google account: never swap it silently.
            throw new BadCredentialsException("Email is linked to another Google account");
        }
        if (!user.isEmailVerified()) {
            user.setPasswordHash(unusablePassword);
            user.setPasswordSet(false);
            // Whole seconds, as a JWT's iat is: the token issued right after this must pass.
            user.setTokensValidAfter(Instant.now().truncatedTo(ChronoUnit.SECONDS));
            refreshTokenRepository.revokeAllForUser(user.getId());
            dropUnprovenTelegram(user, telegramLinkRepository);
        }
        user.setGoogleSub(sub);
        // Google has just proved he owns this mailbox.
        user.setEmailVerified(true);
    }

    private AuthResponse createGoogleAccount(GoogleSignInRequest req, GoogleIdTokens.Identity id,
                                             String passwordHash) {
        String canonical = emailPolicyService.canonicalize(id.email());
        userRepository.lockCanonicalEmail(canonical);
        if (userRepository.existsByEmailCanonical(canonical)) {
            // A gmail alias of an account that registered with a password: same rule as registration.
            throw new EmailAlreadyExistsException(id.email());
        }
        ReferralService.Attribution attribution = referralService.resolve(req.ref(), req.promoCode());
        User user = userRepository.save(User.builder()
                .email(id.email())
                .emailCanonical(canonical)
                .passwordHash(passwordHash)
                .passwordSet(false)
                .googleSub(id.sub())
                .emailVerified(true)
                .fullName(trimToNull(id.name()))
                .trades(new LinkedHashSet<>())
                .consentedToPrivacyAt(Instant.now())
                .referralSource(attribution.source())
                .referredByUserId(attribution.referredByUserId())
                .utmSource(trimToNull(req.utmSource()))
                .utmMedium(trimToNull(req.utmMedium()))
                .utmCampaign(trimToNull(req.utmCampaign()))
                .firstReferrerHost(FirstTouch.host(req.referrerHost()))
                .firstEntryPath(FirstTouch.path(req.entryPath()))
                .referralCode(referralService.generateUniqueCode())
                .build());
        catalogTemplateService.seedForUser(user);
        return issueTokens(user);
    }

    /**
     * A new master after «Увійти через Telegram» (V244): the email he typed (unverified — the same letter as a
     * registration asks him to confirm it), no password of his own, the name Telegram sent. An email that
     * already has an account is refused, never linked: Telegram does not prove a mailbox.
     */
    AuthResponse createTelegramAccount(TelegramSignupRequest req, String email, long telegramId, String name,
                                       String username, String unusablePassword) {
        String canonical = emailPolicyService.canonicalize(email);
        userRepository.lockCanonicalEmail(canonical);
        if (userRepository.existsByEmailIgnoreCase(email) || userRepository.existsByEmailCanonical(canonical)) {
            throw new TelegramLoginException("error.telegram-login.email-taken", "TELEGRAM_EMAIL_TAKEN", true);
        }
        if (userRepository.findByTelegramId(telegramId).isPresent()) {
            // Signed up a second time from another tab while the first was waiting for its email.
            throw new TelegramLoginException("error.telegram-login.expired", "TELEGRAM_LOGIN_EXPIRED", false);
        }
        ReferralService.Attribution attribution = referralService.resolve(req.ref(), req.promoCode());
        User user = userRepository.save(User.builder()
                .email(email)
                .emailCanonical(canonical)
                .passwordHash(unusablePassword)
                .passwordSet(false)
                .telegramId(telegramId)
                .telegramUsername(username)
                .fullName(trimToNull(name))
                .trades(new LinkedHashSet<>())
                .consentedToPrivacyAt(Instant.now())
                .referralSource(attribution.source())
                .referredByUserId(attribution.referredByUserId())
                .utmSource(trimToNull(req.utmSource()))
                .utmMedium(trimToNull(req.utmMedium()))
                .utmCampaign(trimToNull(req.utmCampaign()))
                .firstReferrerHost(FirstTouch.host(req.referrerHost()))
                .firstEntryPath(FirstTouch.path(req.entryPath()))
                .referralCode(referralService.generateUniqueCode())
                .build());
        catalogTemplateService.seedForUser(user);
        emailVerificationService.issueAndSend(user);
        return issueTokens(user).withNewAccount(true);
    }

    private String dummyHash() {
        if (dummyHash == null) {
            dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
        }
        return dummyHash;
    }

    /** A blank UTM tag is no tag: NULL is the value that means "arrived without marks". */
    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * A master may type the same custom trade name twice on the register form (or paste it in
     * twice) — that must merge silently into one, not surface {@code ProfileService}'s 409 for a
     * brand-new account that owns none yet. Dedup case-insensitively within THIS request before
     * delegating to the shared create logic.
     */
    private void createCustomTrades(User user, List<String> names) {
        if (names == null) {
            return;
        }
        var seen = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (String name : names) {
            if (name == null || name.isBlank()) {
                continue;
            }
            String trimmed = name.trim();
            if (seen.add(trimmed)) {
                profileService.createCustomTrade(user, trimmed);
            }
        }
    }

    /**
     * The password check runs with no connection held (review B-121): about 250 ms, on an anonymous door.
     * An unknown address spends the same time and the same limit as a real one, so neither the clock nor
     * a 429 says which addresses have accounts (B-128).
     */
    public AuthResponse login(LoginRequest req) {
        String email = req.email().trim();
        User user = userRepository.findByEmailIgnoreCase(email).orElse(null);
        String accountKey = user != null ? user.getId().toString() : AbuseLimits.foldEmail(email);
        abuseLimits.requireLoginNotBlocked(accountKey);
        if (user == null) {
            passwordEncoder.matches(req.password(), dummyHash());
        }
        if (user == null || !passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            abuseLimits.recordLoginFailure(accountKey);
            throw new BadCredentialsException("Invalid email or password");
        }
        return Transactions.write(transactionManager, () -> issueTokens(
                userRepository.findById(user.getId()).orElseThrow(
                        () -> new BadCredentialsException("Invalid email or password"))));
    }

    @Transactional
    public AuthResponse refresh(String refreshToken) {
        RefreshTokenService.RotationResult rotated = refreshTokenService.rotate(refreshToken);
        String access = jwtService.generateAccessToken(rotated.user().getId(), rotated.user().getEmail());
        List<UserTrade> customTrades =
                userTradeRepository.findByUserIdOrderBySortOrderAscIdAsc(rotated.user().getId());
        return AuthResponse.of(access, rotated.newRefreshToken(), jwtService.accessTtlSeconds(),
                UserResponse.from(rotated.user(), customTrades));
    }

    @Transactional
    public void logout(String refreshToken) {
        // Invalidate the refresh token server-side so it can't outlive the session.
        refreshTokenService.revoke(refreshToken);
    }

    /**
     * An address nobody had confirmed may have been registered by someone else, and so may the Telegram on it
     * (deep review B1, 2026-12-23): the sign-in Telegram and the bot's chat go with the password once the real
     * owner proves the mailbox — else the squatter's Telegram still opens the account.
     */
    static void dropUnprovenTelegram(User user, com.majstr.backend.repository.TelegramLinkRepository links) {
        user.setTelegramId(null);
        user.setTelegramUsername(null);
        links.findById(user.getId()).ifPresent(links::delete);
    }

    /** Package-private: {@link TelegramLoginService} opens an account the same way. */
    AuthResponse issueTokens(User user) {
        String access = jwtService.generateAccessToken(user.getId(), user.getEmail());
        String refresh = refreshTokenService.issue(user);
        // A brand-new registration has no custom trades yet; login/refresh reuse this helper too,
        // so look them up rather than assuming empty.
        List<UserTrade> customTrades =
                userTradeRepository.findByUserIdOrderBySortOrderAscIdAsc(user.getId());
        return AuthResponse.of(access, refresh, jwtService.accessTtlSeconds(), UserResponse.from(user, customTrades));
    }
}
