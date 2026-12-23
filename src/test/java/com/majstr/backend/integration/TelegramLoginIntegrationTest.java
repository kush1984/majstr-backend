package com.majstr.backend.integration;

import com.majstr.backend.dto.AuthResponse;
import com.majstr.backend.dto.TelegramLoginCompleteRequest;
import com.majstr.backend.dto.TelegramLoginResult;
import com.majstr.backend.dto.TelegramLoginStatus;
import com.majstr.backend.dto.TelegramSignupRequest;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Role;
import com.majstr.backend.entity.TelegramLink;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.TelegramLoginException;
import com.majstr.backend.repository.TelegramLinkRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.security.TokenHash;
import com.majstr.backend.service.TelegramLoginService;
import com.majstr.backend.service.TelegramOidc;
import com.majstr.backend.telegram.TelegramLinkService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import com.majstr.backend.service.AbuseLimits;
import com.majstr.backend.service.AuthService;
import com.majstr.backend.service.EmailPolicyService;
import com.majstr.backend.telegram.TelegramNotifier;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * «Увійти через Telegram» (iteration-telegram-login) against real Postgres: Telegram itself is replaced by a
 * mock that hands back an identity for a code; the state, the browser binding, the accounts and the links are
 * the real ones.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TelegramLoginIntegrationTest extends IntegrationTestBase {


    @Autowired TelegramLinkService linkService;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired AuthService authService;
    @Autowired EmailPolicyService emailPolicyService;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired TelegramNotifier telegramNotifier;
    @Autowired AbuseLimits abuseLimits;
    @Autowired UserRepository userRepository;
    @Autowired TelegramLinkRepository telegramLinkRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired Environment env;
    @Autowired com.majstr.backend.service.PasswordResetService passwordResetService;

    private final AtomicReference<String> lastState = new AtomicReference<>();
    private long telegramId;

    // Telegram itself is a plain Mockito double, and the service is built here around it: a @MockitoBean would
    // start one more Spring context for this class alone — its own pool and its own heap for the whole run.
    private final TelegramOidc oidc = mock(TelegramOidc.class);
    private TelegramLoginService service;

    @BeforeEach
    void telegram() {
        service = new TelegramLoginService(oidc, jdbc, transactionManager, userRepository, telegramLinkRepository,
                authService, emailPolicyService, passwordEncoder, telegramNotifier, abuseLimits);
        telegramId = ThreadLocalRandom.current().nextLong(1_000_000L, 9_000_000_000L);
        when(oidc.enabled()).thenReturn(true);
        when(oidc.authorizeUrl(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            lastState.set(inv.getArgument(0));
            return "https://oauth.telegram.org/auth?state=" + inv.getArgument(0);
        });
        when(oidc.exchange(eq("good-code"), anyString(), anyString()))
                .thenAnswer(inv -> new TelegramOidc.Identity(telegramId, "Петро Телеграм", "petro_tg"));
        when(oidc.exchange(eq("forged-code"), anyString(), anyString()))
                .thenThrow(new BadCredentialsException("Invalid Telegram token"));
    }

    @Test
    void aNewMasterGivesOneEmail_andTheSecondTimeTelegramOpensTheSameAccount() {
        TelegramLoginResult first = login("secret-1", "good-code");
        assertThat(first.auth()).isNull();
        assertThat(first.signupToken()).isNotBlank();
        assertThat(first.name()).isEqualTo("Петро Телеграм");

        String email = UUID.randomUUID() + "@example.com";
        AuthResponse created = service.signup(signup(first.signupToken(), email), ip());

        User user = userRepository.findById(created.user().id()).orElseThrow();
        assertThat(created.newAccount()).isTrue();
        assertThat(user.getTelegramId()).isEqualTo(telegramId);
        assertThat(user.getTelegramUsername()).isEqualTo("petro_tg");
        assertThat(user.getEmail()).isEqualTo(email);
        assertThat(user.isEmailVerified()).as("Telegram does not prove a mailbox").isFalse();
        assertThat(user.isPasswordSet()).isFalse();
        assertThat(user.getFullName()).isEqualTo("Петро Телеграм");
        assertThat(user.getConsentedToPrivacyAt()).isNotNull();
        assertThat(user.getUtmSource()).isEqualTo("tiktok");
        assertThat(user.getReferralSource()).isEqualTo("DIRECT");

        TelegramLoginResult second = login("secret-2", "good-code");
        assertThat(second.auth().user().id()).isEqualTo(user.getId());
        assertThat(second.auth().newAccount()).isFalse();
        assertThat(second.auth().refreshToken()).isNotBlank();
        // The signup token was spent.
        assertThatThrownBy(() -> service.signup(signup(first.signupToken(), "other-" + email), ip()))
                .isInstanceOfSatisfying(TelegramLoginException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TELEGRAM_LOGIN_EXPIRED"));
    }

    @Test
    void aMasterWhoLinkedTheBotSignsIntoHisAccount_hisChatIdIsHisTelegramId() {
        User master = master(true);
        telegramLinkRepository.save(TelegramLink.builder().userId(master.getId()).chatId(telegramId)
                .username("petro_tg").linkedAt(Instant.now()).build());

        TelegramLoginResult result = login("secret", "good-code");

        assertThat(result.auth().user().id()).isEqualTo(master.getId());
        assertThat(userRepository.findById(master.getId()).orElseThrow().getTelegramId()).isEqualTo(telegramId);
    }

    @Test
    void anEmailWithAnAccountIsNeverLinked_andTheSameTokenTakesAnotherEmail() {
        User existing = master(true);
        TelegramLoginResult first = login("secret", "good-code");

        assertThatThrownBy(() -> service.signup(signup(first.signupToken(), existing.getEmail()), ip()))
                .isInstanceOfSatisfying(TelegramLoginException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("TELEGRAM_EMAIL_TAKEN");
                    assertThat(e.isConflict()).isTrue();
                });
        assertThat(userRepository.findById(existing.getId()).orElseThrow().getTelegramId()).isNull();

        AuthResponse created = service.signup(signup(first.signupToken(), UUID.randomUUID() + "@example.com"), ip());
        assertThat(created.user().id()).isNotEqualTo(existing.getId());
    }

    @Test
    void anExpiredOrSpentStateIsRefused() {
        service.start(hash("s1"), ip());
        String state = lastState.get();
        jdbc.update("UPDATE telegram_login_request SET expires_at = now() - interval '1 minute' WHERE state_hash = ?",
                TokenHash.of(state));
        assertThatThrownBy(() -> service.complete(new TelegramLoginCompleteRequest("good-code", state, "s1"), ip()))
                .isInstanceOfSatisfying(TelegramLoginException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TELEGRAM_LOGIN_EXPIRED"));

        TelegramLoginResult ok = login("s2", "good-code");
        assertThat(ok.signupToken()).isNotBlank();
        String spent = lastState.get();
        assertThatThrownBy(() -> service.complete(new TelegramLoginCompleteRequest("good-code", spent, "s2"), ip()))
                .as("a replayed state").isInstanceOfSatisfying(TelegramLoginException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TELEGRAM_LOGIN_EXPIRED"));
    }

    @Test
    void aSignInStartedElsewhereCannotBeFinishedWithoutThatBrowsersSecret_andIsSpentByTheTry() {
        service.start(hash("attackers-tab"), ip());
        String state = lastState.get();

        assertThatThrownBy(() -> service.complete(new TelegramLoginCompleteRequest("good-code", state, "victims-tab"), ip()))
                .isInstanceOfSatisfying(TelegramLoginException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TELEGRAM_OTHER_BROWSER"));
        assertThatThrownBy(() -> service.complete(new TelegramLoginCompleteRequest("good-code", state, "attackers-tab"), ip()))
                .as("one try per state").isInstanceOfSatisfying(TelegramLoginException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TELEGRAM_LOGIN_EXPIRED"));
    }

    @Test
    void aTokenTelegramDidNotSignOpensNothing() {
        assertThatThrownBy(() -> login("secret", "forged-code")).isInstanceOf(BadCredentialsException.class);
        assertThat(userRepository.findByTelegramId(telegramId)).isEmpty();
    }

    @Test
    void theProfileLinksTelegram_neverOneThatOpensAnotherAccount_andAStateIsForItsOwnMasterOnly() {
        User master = master(true);
        service.startLink(master.getId(), hash("tab"));
        TelegramLoginStatus linked = service.completeLink(master.getId(),
                new TelegramLoginCompleteRequest("good-code", lastState.get(), "tab"));
        assertThat(linked.linked()).isTrue();
        assertThat(linked.username()).isEqualTo("petro_tg");
        assertThat(linked.canUnlink()).isTrue();

        User other = master(true);
        service.startLink(other.getId(), hash("tab"));
        String otherState = lastState.get();
        assertThatThrownBy(() -> service.completeLink(other.getId(), new TelegramLoginCompleteRequest("good-code", otherState, "tab")))
                .isInstanceOfSatisfying(TelegramLoginException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TELEGRAM_TAKEN"));

        // A link started by one master is no sign-in, and no link for another master.
        service.startLink(other.getId(), hash("tab"));
        String linkState = lastState.get();
        assertThatThrownBy(() -> service.complete(new TelegramLoginCompleteRequest("good-code", linkState, "tab"), ip()))
                .isInstanceOf(TelegramLoginException.class);
        service.startLink(other.getId(), hash("tab"));
        String othersLink = lastState.get();
        assertThatThrownBy(() -> service.completeLink(master.getId(), new TelegramLoginCompleteRequest("good-code", othersLink, "tab")))
                .isInstanceOf(TelegramLoginException.class);
    }

    @Test
    void telegramIsNotUnlinkedWhileItIsTheOnlyWayIn() {
        TelegramLoginResult first = login("secret", "good-code");
        AuthResponse created = service.signup(signup(first.signupToken(), UUID.randomUUID() + "@example.com"), ip());
        UUID id = created.user().id();

        assertThat(service.status(id).canUnlink()).isFalse();
        assertThatThrownBy(() -> service.unlink(id))
                .isInstanceOfSatisfying(TelegramLoginException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TELEGRAM_ONLY_SIGN_IN"));

        // He set a password («Забули пароль?») — now he may.
        jdbc.update("UPDATE users SET password_set = TRUE WHERE id = ?", id);
        TelegramLoginStatus after = service.unlink(id);
        assertThat(after.linked()).isFalse();
        assertThat(userRepository.findById(id).orElseThrow().getTelegramId()).isNull();
    }

    @Test
    void afterSignInTheBotTakesHisChat_unlessAnotherAccountHoldsIt() {
        User master = master(true);
        jdbc.update("UPDATE users SET telegram_notify = FALSE WHERE id = ?", master.getId());

        assertThat(linkService.bindAfterLogin(master.getId(), telegramId, "petro_tg")).isTrue();
        assertThat(linkService.chatFor(master.getId())).contains(telegramId);
        assertThat(userRepository.findById(master.getId()).orElseThrow().isTelegramNotify()).isTrue();

        User other = master(true);
        assertThat(linkService.bindAfterLogin(other.getId(), telegramId, "petro_tg")).isFalse();
        assertThat(linkService.chatFor(master.getId())).contains(telegramId);
    }

    @Test
    void theThreeDoorsAreOpenWithoutAnAccount_andAnswer404WhileNotSetUp() throws Exception {
        // This context has no client secret: the doors are public (never 401), and say «not configured».
        assertThat(post("/api/auth/telegram/start", "{\"browserHash\":\"" + hash("x") + "\"}").statusCode()).isEqualTo(404);
        assertThat(post("/api/auth/telegram/complete",
                "{\"code\":\"c\",\"state\":\"s\",\"browserSecret\":\"x\"}").statusCode()).isEqualTo(404);
        assertThat(post("/api/auth/telegram/signup",
                "{\"signupToken\":\"t\",\"email\":\"a@example.com\"}").statusCode()).isEqualTo(400);
        assertThat(post("/api/auth/telegram/start", "{\"browserHash\":\"not-hex\"}").statusCode()).isEqualTo(400);
    }

    @Test
    void aStateNobodyIssuedIsRefusedInUkrainian() {
        assertThatThrownBy(() -> service.complete(new TelegramLoginCompleteRequest("good-code", "never-issued", "x"), ip()))
                .isInstanceOfSatisfying(TelegramLoginException.class,
                        e -> assertThat(e.getCode()).isEqualTo("TELEGRAM_LOGIN_EXPIRED"));
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    // ---- B1 / B2 (deep review 2026-12-23): a Telegram nobody proved to be the owner's never stays a way in ----

    @Test
    void aPasswordResetOfAnUnverifiedAccount_dropsTheTelegramSomeoneElseAttached_andProvesTheMailbox() {
        User squatted = unverifiedWithTelegram();
        String raw = "reset-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO password_reset_tokens (id, user_id, token_hash, expires_at, created_at)
                VALUES (gen_random_uuid(), ?, ?, now() + interval '1 hour', now())
                """, squatted.getId(), TokenHash.of(raw));

        passwordResetService.reset(raw, "NewPassw0rd!x");

        User after = userRepository.findById(squatted.getId()).orElseThrow();
        assertThat(after.isEmailVerified()).as("the reset letter reached the mailbox").isTrue();
        assertThat(after.getTelegramId()).isNull();
        assertThat(after.getTelegramUsername()).isNull();
        assertThat(telegramLinkRepository.findById(squatted.getId())).isEmpty();
        TelegramLoginResult squatter = login("secret-squatter", "good-code");
        assertThat(squatter.auth()).as("the squatter's Telegram opens nothing").isNull();
    }

    @Test
    void aPasswordResetOfAVerifiedAccount_keepsHisOwnTelegram() {
        User master = master(true);
        jdbc.update("UPDATE users SET telegram_id = ? WHERE id = ?", telegramId, master.getId());
        String raw = "reset-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO password_reset_tokens (id, user_id, token_hash, expires_at, created_at)
                VALUES (gen_random_uuid(), ?, ?, now() + interval '1 hour', now())
                """, master.getId(), TokenHash.of(raw));

        passwordResetService.reset(raw, "NewPassw0rd!x");

        assertThat(login("secret", "good-code").auth().user().id()).isEqualTo(master.getId());
    }

    @Test
    void unlinkedTelegram_doesNotSignInThroughTheBotChatEither() {
        User master = master(true);
        jdbc.update("UPDATE users SET telegram_id = ?, telegram_username = 'petro_tg' WHERE id = ?", telegramId,
                master.getId());
        telegramLinkRepository.save(TelegramLink.builder().userId(master.getId()).chatId(telegramId)
                .username("petro_tg").linkedAt(Instant.now()).build());

        service.unlink(master.getId());

        assertThat(login("secret", "good-code").auth()).isNull();
    }

    @Test
    void theBotChat_neverOverwritesAnotherTelegramHeSignsInWith() {
        User master = master(true);
        long his = telegramId + 1;
        jdbc.update("UPDATE users SET telegram_id = ? WHERE id = ?", his, master.getId());
        telegramLinkRepository.save(TelegramLink.builder().userId(master.getId()).chatId(telegramId)
                .username("other").linkedAt(Instant.now()).build());

        TelegramLoginResult result = login("secret", "good-code");

        assertThat(result.auth()).isNull();
        assertThat(userRepository.findById(master.getId()).orElseThrow().getTelegramId()).isEqualTo(his);
    }

    private User unverifiedWithTelegram() {
        String u = UUID.randomUUID().toString();
        User user = userRepository.save(User.builder()
                .email(u + "@example.com").emailCanonical(u + "@example.com").passwordHash("x")
                .passwordSet(true).emailVerified(false).plan(Plan.FREE).role(Role.USER)
                .telegramId(telegramId).telegramUsername("squatter")
                .referralCode(u.substring(0, 10)).build());
        telegramLinkRepository.save(TelegramLink.builder().userId(user.getId()).chatId(telegramId)
                .username("squatter").linkedAt(Instant.now()).build());
        return user;
    }

    private TelegramLoginResult login(String browserSecret, String code) {
        service.start(hash(browserSecret), ip());
        String state = URLDecoder.decode(lastState.get(), StandardCharsets.UTF_8);
        return service.complete(new TelegramLoginCompleteRequest(code, state, browserSecret), ip());
    }

    /** Every call its own address: the sign-in limit per IP is not what this test is about. */
    private static String ip() {
        return "203.0.113." + ThreadLocalRandom.current().nextInt(1, 250);
    }

    private static TelegramSignupRequest signup(String token, String email) {
        return new TelegramSignupRequest(token, email, null, null, "tiktok", null, null, null, null);
    }

    private User master(boolean passwordSet) {
        String u = UUID.randomUUID().toString();
        return userRepository.save(User.builder()
                .email(u + "@example.com").emailCanonical(u + "@example.com").passwordHash("x")
                .passwordSet(passwordSet).emailVerified(true).plan(Plan.FREE).role(Role.USER)
                .referralCode(u.substring(0, 10)).build());
    }

    private static String hash(String secret) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:"
                        + env.getProperty("local.server.port") + path))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", "198.51.100." + ThreadLocalRandom.current().nextInt(1, 250))
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
