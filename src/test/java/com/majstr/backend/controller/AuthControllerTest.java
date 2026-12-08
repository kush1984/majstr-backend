package com.majstr.backend.controller;

import com.majstr.backend.dto.AuthResponse;
import com.majstr.backend.dto.LoginRequest;
import com.majstr.backend.dto.RegisterRequest;
import com.majstr.backend.dto.UserResponse;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.exception.GlobalExceptionHandler;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.repository.UserTradeRepository;
import com.majstr.backend.service.AuthService;
import com.majstr.backend.service.EmailVerificationService;
import com.majstr.backend.service.ForgotPasswordRateLimiter;
import com.majstr.backend.service.PasswordResetService;
import com.majstr.backend.service.VerificationEmailRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pure-Mockito controller test. Spring Boot 4 removed slice annotations like
 * @WebMvcTest / @AutoConfigureMockMvc / @MockitoBean usage with slices, so we
 * wire MockMvc manually with standaloneSetup. Faster and no Spring context needed.
 */
@ExtendWith(MockitoExtension.class)
class AuthControllerTest {

    @Mock
    private AuthService authService;

    @Mock
    private UserRepository userRepository;

    @Mock
    private UserTradeRepository userTradeRepository;

    @Mock
    private EmailVerificationService emailVerificationService;

    @Mock
    private VerificationEmailRateLimiter verificationEmailRateLimiter;

    @Mock
    private PasswordResetService passwordResetService;

    @Mock
    private ForgotPasswordRateLimiter forgotPasswordRateLimiter;

    @Mock
    private com.majstr.backend.service.AbuseLimits abuseLimits;

    @InjectMocks
    private AuthController controller;

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().build();
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(testMessageSource()))
                .build();
    }

    private static MessageSource testMessageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return source;
    }

    @Test
    void register_returns201AndTokens() throws Exception {
        RegisterRequest req = new RegisterRequest(
                "john@example.com",
                "Sup3r-Secret!",
                "John Smith",
                Set.of(Trade.ELECTRICAL),
                null,
                "+15551234567",
                "Smith Electrical LLC",
                true,
                null,
                null, null, null, null, null, null);

        given(authService.register(any(RegisterRequest.class)))
                .willReturn(sampleAuthResponse("john@example.com"));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken", is("access-jwt")))
                .andExpect(jsonPath("$.refreshToken", is("refresh-token")))
                .andExpect(jsonPath("$.tokenType", is("Bearer")))
                .andExpect(jsonPath("$.user.email", is("john@example.com")))
                .andExpect(jsonPath("$.user.trades", hasItem("ELECTRICAL")));
    }

    @Test
    void register_duplicateEmail_returns409WithCode() throws Exception {
        RegisterRequest req = validRegisterRequest("taken@example.com");
        given(authService.register(any(RegisterRequest.class)))
                .willThrow(new com.majstr.backend.exception.EmailAlreadyExistsException("taken@example.com"));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("EMAIL_ALREADY_REGISTERED")));
    }

    /** A typo and a throwaway are fixed differently, so they come back as two codes and two texts. */
    @Test
    void register_aRefusedEmailSaysWhichKind() throws Exception {
        given(authService.register(any(RegisterRequest.class)))
                .willThrow(new com.majstr.backend.exception.EmailDomainNotAllowedException(
                        com.majstr.backend.exception.EmailDomainNotAllowedException.Reason.NO_MAIL));
        mockMvc.perform(post("/api/auth/register")
                        .header("Accept-Language", "uk")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRegisterRequest("ivan@gmal.com"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("EMAIL_NO_MAIL")))
                .andExpect(jsonPath("$.message", is(
                        "Схоже, в адресі помилка: на цей домен пошта не приходить. Перевірте, що написано після @.")));

        given(authService.register(any(RegisterRequest.class)))
                .willThrow(new com.majstr.backend.exception.EmailDomainNotAllowedException(
                        com.majstr.backend.exception.EmailDomainNotAllowedException.Reason.DISPOSABLE));
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRegisterRequest("x@yopmail.com"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("EMAIL_DISPOSABLE")));
    }

    @Test
    void register_emailConstraintRace_isMappedTo409NotServerError() throws Exception {
        RegisterRequest req = validRegisterRequest("race@example.com");
        // The pre-check passed, but a concurrent insert hit the DB unique constraint.
        given(authService.register(any(RegisterRequest.class)))
                .willThrow(new org.springframework.dao.DataIntegrityViolationException("insert failed",
                        new org.hibernate.exception.ConstraintViolationException(
                                "duplicate", new java.sql.SQLException("dup"), "users_email_unique")));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("EMAIL_ALREADY_REGISTERED")));
    }

    @Test
    void register_otherIntegrityViolation_stillReturns500() throws Exception {
        RegisterRequest req = validRegisterRequest("other@example.com");
        // A different constraint must NOT be swallowed as a dup-email 409.
        given(authService.register(any(RegisterRequest.class)))
                .willThrow(new org.springframework.dao.DataIntegrityViolationException("insert failed",
                        new org.hibernate.exception.ConstraintViolationException(
                                "fk", new java.sql.SQLException("fk"), "some_other_fk")));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void register_rejectsInvalidEmail() throws Exception {
        RegisterRequest invalid = new RegisterRequest(
                "not-an-email",
                "Sup3r-Secret!",
                "John Smith",
                Set.of(Trade.GENERAL),
                null,
                "+15551234567",
                "Company",
                true,
                null,
                null, null, null, null, null, null);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status", is(400)));
    }

    /** Review P1-22: a field error reaches the master in his language, never «password: size must be…». */
    @Test
    void register_aShortPasswordIsSaidInWords_notAsAJavaFieldName() throws Exception {
        RegisterRequest shortPassword = new RegisterRequest(
                "john@example.com", "short", null, null, null,
                null, null, true, null, null, null, null, null, null, null);

        mockMvc.perform(post("/api/auth/register")
                        .header("Accept-Language", "uk")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(shortPassword)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Перевірте поле «Пароль».")));
    }

    /** V190: the door asks for email + password + consent and nothing else. */
    @Test
    void register_acceptsEmailPasswordAndConsentAlone() throws Exception {
        RegisterRequest bare = new RegisterRequest(
                "john@example.com", "Sup3r-Secret!", null, null, null,
                null, null, true, null, null, null, null, null, null, null);
        given(authService.register(any(RegisterRequest.class)))
                .willReturn(sampleAuthResponse("john@example.com"));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bare)))
                .andExpect(status().isCreated());
    }

    /** An empty trade set used to be refused (isTradeChosen); it is now a registration with none. */
    @Test
    void register_acceptsZeroTrades() throws Exception {
        RegisterRequest noTrades = new RegisterRequest(
                "john@example.com",
                "Sup3r-Secret!",
                "John Smith",
                Set.of(),
                null,
                "+15551234567",
                "Company",
                true,
                null,
                null, null, null, null, null, null);
        given(authService.register(any(RegisterRequest.class)))
                .willReturn(sampleAuthResponse("john@example.com"));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(noTrades)))
                .andExpect(status().isCreated());
    }

    /** Consent stays the one box the door insists on. */
    @Test
    void register_rejectsMissingConsent() throws Exception {
        RegisterRequest noConsent = new RegisterRequest(
                "john@example.com", "Sup3r-Secret!", null, null, null,
                null, null, false, null, null, null, null, null, null, null);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(noConsent)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void register_acceptsACustomTradeAloneWithNoSystemTrade() throws Exception {
        RegisterRequest req = new RegisterRequest(
                "john@example.com",
                "Sup3r-Secret!",
                "John Smith",
                Set.of(),
                java.util.List.of("Натяжні стелі"),
                "+15551234567",
                "Smith Electrical LLC",
                true,
                null,
                null, null, null, null, null, null);

        given(authService.register(any(RegisterRequest.class)))
                .willReturn(sampleAuthResponse("john@example.com"));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated());
    }

    @Test
    void register_rejectsWithoutConsent() throws Exception {
        // Privacy consent is mandatory (@AssertTrue) — a false flag is a 400.
        RegisterRequest noConsent = new RegisterRequest(
                "john@example.com",
                "Sup3r-Secret!",
                "John Smith",
                Set.of(Trade.GENERAL),
                null,
                "+15551234567",
                "Company",
                false,
                null,
                null, null, null, null, null, null);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(noConsent)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status", is(400)));
    }

    @Test
    void login_returns200AndTokens() throws Exception {
        LoginRequest req = new LoginRequest("john@example.com", "Sup3r-Secret!");
        given(authService.login(any(LoginRequest.class)))
                .willReturn(sampleAuthResponse("john@example.com"));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken", is("access-jwt")))
                .andExpect(jsonPath("$.user.email", is("john@example.com")));
    }

    @Test
    void login_rejectsBlankPassword() throws Exception {
        LoginRequest invalid = new LoginRequest("john@example.com", "");
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void login_rejectsOversizedPassword() throws Exception {
        // BCrypt cost scales with input length — the cap stops cheap CPU abuse.
        LoginRequest invalid = new LoginRequest("john@example.com", "x".repeat(101));
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status", is(400)));
    }

    private static RegisterRequest validRegisterRequest(String email) {
        return new RegisterRequest(email, "Sup3r-Secret!", "John Smith",
                Set.of(Trade.ELECTRICAL), null, "+15551234567", "Smith Electrical LLC", true, null, null, null, null, null, null, null);
    }

    private AuthResponse sampleAuthResponse(String email) {
        UserResponse user = new UserResponse(
                UUID.randomUUID(),
                email,
                "John Smith",
                Set.of(Trade.ELECTRICAL),
                java.util.List.of(),
                "+15551234567",
                "Smith Electrical LLC",
                null,
                com.majstr.backend.entity.Plan.FREE,
                com.majstr.backend.entity.Role.USER,
                true,
                Instant.now(),
                Instant.now(),
                null,
                null,
                false,
                null,
                null,
                "refcode1",
                // Document requisites (acts iteration) and payout (V217) — none set; no help asked.
                null, null, null, null, null, false, null, null, null, null, null, null, null, null, null,
                null, null,
                false); // the photo-markup beta (V233)
        return AuthResponse.of("access-jwt", "refresh-token", 900L, user);
    }
}
