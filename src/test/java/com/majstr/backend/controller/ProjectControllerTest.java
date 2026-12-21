package com.majstr.backend.controller;

import com.majstr.backend.dto.ProjectRequest;
import com.majstr.backend.dto.ProjectResponse;
import com.majstr.backend.entity.ObjectStage;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.exception.GlobalExceptionHandler;
import com.majstr.backend.exception.SampleProjectExistsException;
import com.majstr.backend.security.UserPrincipal;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.SampleProjectService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class ProjectControllerTest {

    @Mock private ProjectService projectService;
    @Mock private SampleProjectService sampleProjectService;
    @Mock private com.majstr.backend.service.CalculatorObjectService calculatorObjectService;
    @InjectMocks private ProjectController controller;

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    private final UUID userId = UUID.randomUUID();
    private final UserPrincipal principal = new UserPrincipal(
            userId, "john@example.com", "hash", com.majstr.backend.entity.Role.USER);

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().build();
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(testMessageSource()))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static MessageSource testMessageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return source;
    }

    @Test
    void createFromCalculator_returns201_andPassesTheClientId() throws Exception {
        UUID entity = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        given(calculatorObjectService.create(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(userId),
                org.mockito.ArgumentMatchers.eq(entity)))
                .willReturn(new com.majstr.backend.dto.CalculatorObjectResponse(projectId, UUID.randomUUID(), List.of()));

        mockMvc.perform(post("/api/projects/from-calculator")
                        .header("X-Entity-Uuid", entity.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"calculator\":\"DRYWALL\",\"inputs\":{\"area\":12,\"work\":\"CEILING\",\"perimeter\":14}}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.projectId").value(projectId.toString()));
    }

    @Test
    void createFromCalculator_withoutInputs_is400() throws Exception {
        // The area is no longer required at the door — the concrete and block pages ask sizes instead; the
        // service refuses a missing area per calculator (ConcreteAndBlockCalculatorIntegrationTest).
        mockMvc.perform(post("/api/projects/from-calculator")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"calculator\":\"TILE\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createSample_returns201_andPassesThePickedTrade() throws Exception {
        UUID projectId = UUID.randomUUID();
        ProjectResponse stubbed = new ProjectResponse(
                projectId, "Приклад: ванна 4 м²", null, ProjectStatus.DRAFT, ObjectStage.ASSESSMENT,
                null, null, null, null, null, 0L, null, Instant.now(), Instant.now(), true, false, false, false, 0, null, null);
        given(sampleProjectService.create(userId, Trade.TILING)).willReturn(stubbed);

        mockMvc.perform(post("/api/projects/sample")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"trade\":\"TILING\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sample").value(true));
    }

    @Test
    void createSample_withNoBody_letsTheServerPick() throws Exception {
        given(sampleProjectService.create(userId, null)).willReturn(new ProjectResponse(
                UUID.randomUUID(), "Приклад", null, ProjectStatus.DRAFT, ObjectStage.ASSESSMENT,
                null, null, null, null, null, 0L, null, Instant.now(), Instant.now(), true, false, false, false, 0, null, null));

        mockMvc.perform(post("/api/projects/sample")).andExpect(status().isCreated());
    }

    @Test
    void createSample_aSecondOne_is409SampleProjectExists() throws Exception {
        given(sampleProjectService.create(userId, null)).willThrow(new SampleProjectExistsException());

        mockMvc.perform(post("/api/projects/sample"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SAMPLE_PROJECT_EXISTS"));
    }

    @Test
    void create_returns201WithProjectResponse() throws Exception {
        UUID projectId = UUID.randomUUID();
        ProjectResponse stubbed = new ProjectResponse(
                projectId, "Apartment 5", "Khreshchatyk 1", ProjectStatus.DRAFT, ObjectStage.ASSESSMENT,
                "Bathroom + kitchen", null, null, null, null, 0L, null, Instant.now(), Instant.now(), false, false, false, false, 0, null, null);
        // The controller calls the 3-arg overload (offline replay sends X-Entity-Uuid);
        // `any()` — not `any(UUID.class)` — because the header is absent here, so it is null.
        given(projectService.create(any(ProjectRequest.class), eq(userId), any())).willReturn(stubbed);

        ProjectRequest req = new ProjectRequest("Apartment 5", "Khreshchatyk 1", "Bathroom + kitchen", null);

        mockMvc.perform(post("/api/projects")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id", is(projectId.toString())))
                .andExpect(jsonPath("$.name", is("Apartment 5")))
                .andExpect(jsonPath("$.status", is("DRAFT")));
    }

    @Test
    void list_returnsArrayOfProjects() throws Exception {
        UUID id = UUID.randomUUID();
        ProjectResponse stubbed = new ProjectResponse(
                id, "P1", "Addr", ProjectStatus.IN_PROGRESS, ObjectStage.IN_PROGRESS,
                null, null, null, null, null, 0L, null, Instant.now(), Instant.now(), false, false, false, false, 0, null, null);
        given(projectService.listForOwner(userId, null)).willReturn(List.of(stubbed));

        mockMvc.perform(get("/api/projects"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id", is(id.toString())))
                .andExpect(jsonPath("$[0].status", is("IN_PROGRESS")));
    }

    @Test
    void get_returns403WhenServiceThrowsAccessDenied() throws Exception {
        UUID id = UUID.randomUUID();
        willThrow(new AccessDeniedException("Project does not belong to the current user"))
                .given(projectService).get(id, userId);

        // Pin the locale — the message is now resolved from the bundle (uk base).
        mockMvc.perform(get("/api/projects/{id}", id).header("Accept-Language", "uk"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status", is(403)))
                .andExpect(jsonPath("$.message", is("Доступ заборонено")));
    }

    @Test
    void accessDeniedMessageFollowsAcceptLanguage() throws Exception {
        UUID id = UUID.randomUUID();
        willThrow(new AccessDeniedException("nope")).given(projectService).get(id, userId);

        mockMvc.perform(get("/api/projects/{id}", id).header("Accept-Language", "en"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message", is("Access denied")));
    }
}
