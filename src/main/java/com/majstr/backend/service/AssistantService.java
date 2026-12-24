package com.majstr.backend.service;

import com.majstr.backend.dto.AssistantAnswerRequest;
import com.majstr.backend.dto.AssistantSentRequest;
import com.majstr.backend.dto.AssistantSketchRequest;
import com.majstr.backend.dto.AssistantStartRequest;
import com.majstr.backend.dto.AssistantView;
import com.majstr.backend.dto.DictationParseResponse.DictationItem;
import com.majstr.backend.dto.EstimateCreateRequest;
import com.majstr.backend.dto.EstimateItemRequest;
import com.majstr.backend.dto.EstimateItemResponse;
import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.dto.ProjectRequest;
import com.majstr.backend.dto.ProjectResponse;
import com.majstr.backend.entity.CatalogItem;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.exception.EmailNotVerifiedException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.TooManyRequestsException;
import com.majstr.backend.repository.CatalogItemRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.EstimateService.ImportEstimateData.ImportItem;
import com.majstr.backend.service.ai.AiAccess;
import com.majstr.backend.service.importer.AssistantExtractor;
import com.majstr.backend.service.importer.CatalogMatcher;
import com.majstr.backend.service.importer.DictationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * «Помічник» (iteration-assistant-2a): «Розкажи → Ціна → Клієнту». The model only READS what the master said
 * ({@link AssistantExtractor}); everything after is code that already exists — the catalog match
 * ({@link DictationService#match}), his own price or else the market figure marked «орієнтовно»
 * ({@link PriceHintService}), the object and the estimate made through their own doors (so every FREE limit
 * applies as anywhere), the lines appended through {@code appendItems}. A position with no price and no
 * quantity is never added at 0 — it waits as a one-number question the master may also leave out.
 *
 * <p>The run is a row ({@code assistant_session}): written BEFORE anything else, so a master who leaves, hits a
 * limit or waits for his email loses nothing. His words are kept only until they became an estimate. No step of
 * this class runs inside a transaction while the model is called.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantService {

    /** An open run older than this no longer asks to be continued on the home screen. */
    private static final int RESUME_DAYS = 30;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM");

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final AssistantExtractor extractor;
    private final DictationService dictation;
    private final PriceHintService priceHints;
    private final ProjectService projects;
    private final EstimateService estimates;
    private final UserRepository users;
    private final AiAccess aiAccess;
    private final DictationRateLimiter rateLimiter;
    private final CatalogItemRepository catalogItems;
    private final SecondEyeService secondEye;
    private final SketchEstimateService sketch;
    private final org.springframework.transaction.PlatformTransactionManager transactions;
    private final AssistantMemoryService memory;
    private final CatalogService catalog;
    private final com.majstr.backend.repository.CatalogItemSynonymRepository synonyms;
    private final SampleProjectService sampleProjects;

    private org.springframework.transaction.support.TransactionTemplate tx() {
        return new org.springframework.transaction.support.TransactionTemplate(transactions);
    }

    // ---- the run -------------------------------------------------------------------------------------------

    public AssistantView start(UUID ownerId, AssistantStartRequest req) {
        if (req.projectId() != null) {
            projects.get(req.projectId(), ownerId); // his object, or 404 before anything is kept
        }
        UUID id = req.id() != null ? req.id() : UUID.randomUUID();
        // The same attempt sent twice (a timeout, a double tap) is the same run — never a second object or estimate.
        List<UUID> owner = jdbc.queryForList("SELECT owner_id FROM assistant_session WHERE id = ?", UUID.class, id);
        if (!owner.isEmpty()) {
            if (!owner.get(0).equals(ownerId)) throw new ResourceNotFoundException("Assistant run not found");
            return run(ownerId, id);
        }
        int inserted = jdbc.update("""
                INSERT INTO assistant_session (id, owner_id, project_id, step, heard_text) VALUES (?, ?, ?, 'TELL', ?)
                ON CONFLICT (id) DO NOTHING
                """, id, ownerId, req.projectId(), req.text().trim());
        if (inserted == 0) {
            return start(ownerId, req); // the twin request inserted it a moment ago: read it as his or refuse
        }
        if (req.projectId() != null) {
            // He told this object's job again: the run he left half-way is over — the home card must not offer to
            // «перевірити й надіслати» a price he has since remade (its draft estimate stays on the object).
            jdbc.update("""
                    UPDATE assistant_session SET dismissed_at = now(), updated_at = now()
                    WHERE owner_id = ? AND project_id = ? AND id <> ? AND step <> 'DONE' AND dismissed_at IS NULL
                    """, ownerId, req.projectId(), id);
        }
        return run(ownerId, id);
    }

    /** How long one request may hold a run while it reads the words; a request that died frees it by itself. */
    static final int CLAIM_SECONDS = 180;

    /**
     * The one request that reads the words takes the run first, atomically; a second one (a double tap, a retry while
     * the first is still reading) finds it taken and only shows it ({@code busy}). False = taken.
     */
    private boolean claim(UUID ownerId, UUID id) {
        return jdbc.update("""
                UPDATE assistant_session SET claimed_until = now() + make_interval(secs => ?), updated_at = now()
                WHERE id = ? AND owner_id = ? AND step = 'TELL' AND (claimed_until IS NULL OR claimed_until < now())
                """, CLAIM_SECONDS, id, ownerId) == 1;
    }

    private void release(UUID id) {
        jdbc.update("UPDATE assistant_session SET claimed_until = NULL WHERE id = ?", id);
    }

    /** Lets the run go, then shows it — so the answer never reads «busy» for the request that just finished. */
    private AssistantView released(UUID ownerId, UUID id) {
        release(id);
        return view(row(ownerId, id));
    }

    /** Runs the kept words again — after the email was confirmed, after a limit was lifted, after «ще раз». */
    public AssistantView run(UUID ownerId, UUID id) {
        Row row = row(ownerId, id);
        if (!"TELL".equals(row.step()) || row.heardText() == null || row.extras().build() != null) {
            return view(row);
        }
        if (!claim(ownerId, id)) {
            return view(row(ownerId, id));
        }
        try {
            try {
                aiAccess.requireAllowed(ownerId);
            } catch (EmailNotVerifiedException e) {
                jdbc.update("UPDATE assistant_session SET waiting_email = true, updated_at = now() WHERE id = ?", id);
                return released(ownerId, id);
            }
            var probe = rateLimiter.tryConsume(ownerId);
            if (!probe.allowed()) {
                throw new TooManyRequestsException("error.rate.dictation", probe.retryAfterSeconds());
            }
            List<CatalogItem> catalog = catalogItems.findByOwnerIdOrderByNameAsc(ownerId);
            AssistantExtractor.Heard heard = extractor.extract(row.heardText(), catalogNames(catalog, row.heardText()));
            place(ownerId, row, heard, catalog);
            return released(ownerId, id);
        } finally {
            release(id);
        }
    }

    /** What was heard → priced → placed (or asked which object). The run is claimed by the caller. */
    private void place(UUID ownerId, Row row, AssistantExtractor.Heard heard, List<CatalogItem> catalog) {
        UUID id = row.id();
        {
            List<String> assumed = new ArrayList<>();
            List<DictationItem> items = dictation.match(ownerId,
                    pointed(heard, catalog, assumed, usage(ownerId), row.sample() ? Map.of() : dictation.synonymsOf(ownerId)),
                    tradeOf(heard, catalog));
            if (items.isEmpty()) {
                jdbc.update("UPDATE assistant_session SET waiting_email = false, questions = CAST(? AS jsonb), updated_at = now() WHERE id = ?",
                        json(new Extras(List.of(), List.of(), List.of(), true, List.of(), null)), id);
                return;
            }
            Priced priced = price(ownerId, items, heard);
            Build build = new Build(priced.lines(), objectName(heard), heard.address(), priced.lineWords());
            Extras extras = new Extras(priced.questions(), priced.pending(), priced.approximate(), false, assumed,
                    heard.room() == null ? null : heard.room().area("FLOOR"), List.of(), build);
            memory.putWords(id, priced.pendingWords());
            log.info("Assistant {} for {}: {} heard, {} added, {} asked, {} approximate", id, ownerId, items.size(),
                    priced.lines().size(), priced.questions().size(), priced.approximate().size());
            if (row.projectId() == null) {
                // A heard address or name that is one of his live objects is ASKED — no object, no FREE slot, until he
                // says which (the match is code's, never the model's).
                List<AssistantView.Choice> choices = choices(ownerId, heard);
                if (!choices.isEmpty()) {
                    jdbc.update("""
                            UPDATE assistant_session SET waiting_email = false, questions = CAST(? AS jsonb), updated_at = now()
                            WHERE id = ?
                            """, json(extras.withChoices(choices)), id);
                    return;
                }
            }
            finish(ownerId, row(ownerId, id), row.projectId(), extras);
        }
    }

    /**
     * «Додати в «Садова 14»» (his object) or «Новий об'єкт» (null) — the words were read once; this only places what
     * was priced. A view-only object refuses the estimate through its own door (OBJECT_READ_ONLY).
     */
    public AssistantView chooseProject(UUID ownerId, UUID id, UUID projectId) {
        Row row = row(ownerId, id);
        if (!"TELL".equals(row.step()) || row.extras().build() == null) {
            return view(row);
        }
        if (projectId != null) {
            projects.get(projectId, ownerId); // his, or 404 before anything is made
        }
        if (!claim(ownerId, id)) {
            return view(row(ownerId, id)); // another request holds it: only show it
        }
        try {
            finish(ownerId, row, projectId, row.extras().withChoices(List.of()));
            return released(ownerId, id);
        } finally {
            release(id);
        }
    }

    /**
     * Places what was priced: his object (or a new one from what was heard), the run's estimate — the one an earlier
     * attempt already made, else a new one — and the lines, once: an estimate that already has lines (an attempt that
     * died after adding them) is not filled twice.
     */
    private void finish(UUID ownerId, Row row, UUID projectId, Extras extras) {
        UUID id = row.id();
        Build build = extras.build();
        if (projectId == null) projectId = row.projectId();
        if (projectId == null) {
            ProjectResponse project = projects.create(new ProjectRequest(build.objectName(), build.address(), null, null),
                    ownerId);
            projectId = project.id();
        }
        jdbc.update("UPDATE assistant_session SET project_id = ?, updated_at = now() WHERE id = ?", projectId, id);
        UUID estimateId = row.estimateId();
        if (estimateId == null) {
            estimateId = estimates.createForProject(projectId, new EstimateCreateRequest(null, null, null), ownerId).id();
            jdbc.update("UPDATE assistant_session SET estimate_id = ?, updated_at = now() WHERE id = ?", estimateId, id);
        }
        if (!build.lines().isEmpty() && estimates.get(estimateId, ownerId).items().isEmpty()) {
            EstimateResponse after = estimates.appendItems(estimateId, build.lines(), ownerId);
            List<UUID> ids = appendedIds(List.of(), after.items(), build.lines());
            Map<String, String> words = new LinkedHashMap<>();
            for (int i = 0; i < ids.size(); i++) {
                String w = build.words() == null || i >= build.words().size() ? null : build.words().get(i);
                if (ids.get(i) != null && w != null && !w.isBlank()) words.put(ids.get(i).toString(), w);
            }
            memory.putWords(id, words);
            memory.compose(id, after.items());
        }
        jdbc.update("""
                UPDATE assistant_session SET step = 'PRICE', heard_text = NULL, waiting_email = false,
                    questions = CAST(? AS jsonb), priced_at = now(), updated_at = now()
                WHERE id = ?
                """, json(extras.placed()), id);
    }

    /** His live objects (not the sample, not cancelled, not completed) that what was heard names — code's match. */
    private List<AssistantView.Choice> choices(UUID ownerId, AssistantExtractor.Heard heard) {
        String said = String.join(" ", java.util.stream.Stream.of(heard.address(), heard.objectName())
                .filter(x -> x != null && !x.isBlank()).toList());
        if (said.isBlank()) return List.of();
        List<AssistantView.Choice> out = new ArrayList<>();
        for (var p : jdbc.queryForList("""
                SELECT id, name, address FROM projects
                WHERE owner_id = ? AND sample = false AND completed_at IS NULL
                  AND status NOT IN ('CANCELLED', 'COMPLETED', 'AWAITING_PAYMENT')
                ORDER BY updated_at DESC
                """, ownerId)) {
            String name = (String) p.get("name");
            String address = (String) p.get("address");
            if (!ProjectMatch.sameObject(heard.address(), heard.objectName(), name, address)) continue;
            UUID projectId = (UUID) p.get("id");
            out.add(new AssistantView.Choice(projectId, name, address, projects.get(projectId, ownerId).readOnly()));
            if (out.size() == 3) break;
        }
        return out;
    }

    /**
     * «Скласти кошторис ›» from the measurements (iteration-assistant-3): no words, no model — the lines are planned by
     * code from the rooms and his answers ({@link SketchEstimateService}), the estimate is made through its own door,
     * and the run continues at «Ціна» like a told one. What lacks a number waits as a question; a chase / cable
     * question is pre-filled with the metres of his «Розмітка на фото» («з розмітки»), never with a figure of ours.
     */
    public AssistantView startFromSketch(UUID ownerId, AssistantSketchRequest req) {
        // The phone's attempt id (deep review A4): a retry gets the run it already made; someone else's id is not his.
        UUID id = req.id() != null ? req.id() : UUID.randomUUID();
        Optional<AssistantView> made = alreadyStarted(ownerId, id);
        if (made.isPresent()) {
            return made.get();
        }
        try {
            // The heights written into «Заміри», the run, its estimate and its lines: one transaction — a failure half
            // way leaves none of them. No model call in here: the sketch is code.
            tx().executeWithoutResult(status -> buildFromSketch(ownerId, req, id, status));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // two copies of one attempt at once: the other made it
            return alreadyStarted(ownerId, id).orElseThrow(() -> e);
        }
        return view(row(ownerId, id));
    }

    /** The run under this id, if it exists and is his; another master's id is a 404, never his run. */
    private Optional<AssistantView> alreadyStarted(UUID ownerId, UUID id) {
        List<UUID> owner = jdbc.queryForList("SELECT owner_id FROM assistant_session WHERE id = ?", UUID.class, id);
        if (owner.isEmpty()) {
            return Optional.empty();
        }
        if (!owner.get(0).equals(ownerId)) {
            throw new ResourceNotFoundException("Assistant run not found");
        }
        return Optional.of(view(row(ownerId, id)));
    }

    private void buildFromSketch(UUID ownerId, AssistantSketchRequest req, UUID id,
                                 org.springframework.transaction.TransactionStatus status) {
        SketchEstimateService.Built built = sketch.build(ownerId, req, usage(ownerId));
        jdbc.update("INSERT INTO assistant_session (id, owner_id, project_id, step, source) VALUES (?, ?, ?, 'TELL', 'SKETCH')",
                id, ownerId, req.projectId());
        jdbc.update("""
                UPDATE assistant_session SET dismissed_at = now(), updated_at = now()
                WHERE owner_id = ? AND project_id = ? AND id <> ? AND step <> 'DONE' AND dismissed_at IS NULL
                """, ownerId, req.projectId(), id);
        EstimateResponse estimate = estimates.createForProject(req.projectId(), new EstimateCreateRequest(null, null, null),
                ownerId);
        status.flush(); // the estimate row JPA holds must be in the database before the JDBC write points at it
        jdbc.update("UPDATE assistant_session SET estimate_id = ?, updated_at = now() WHERE id = ?", estimate.id(), id);

        BigDecimal markup = positive(req.markupMetres()) == null ? null
                : req.markupMetres().setScale(1, RoundingMode.HALF_UP);
        List<EstimateService.MeasuredLine> lines = new ArrayList<>();
        List<Pending> pending = new ArrayList<>();
        List<AssistantView.Question> questions = new ArrayList<>();
        int n = 0;
        for (SketchEstimateService.Resolved r : built.lines()) {
            if (r.complete()) {
                lines.add(new EstimateService.MeasuredLine(r.catalogItemId(), r.name(), r.category(), r.unit(), r.quantity(),
                        r.price(), r.refs(), r.room()));
                continue;
            }
            boolean fromMarkup = r.markup() && markup != null && r.quantity() == null;
            Pending p = new Pending("q" + (++n), r.name(), ItemType.WORK, r.category(), r.unit(), positive(r.quantity()),
                    positive(r.price()), fromMarkup ? markup : null, null, r.room(), r.catalogItemId(), r.refs(),
                    fromMarkup ? "MARKUP" : null);
            pending.add(p);
            questions.add(p.question());
        }
        if (!lines.isEmpty()) {
            estimates.appendMeasured(estimate.id(), lines, ownerId);
        }
        jdbc.update("""
                UPDATE assistant_session SET step = 'PRICE', questions = CAST(? AS jsonb), priced_at = now(), updated_at = now()
                WHERE id = ?
                """, json(new Extras(questions, pending, built.approximate(), false, List.of(), built.floorArea())), id);
        log.info("Assistant {} from the sketch of {} for {}: {} added, {} asked, {} approximate", id, req.projectId(),
                ownerId, lines.size(), questions.size(), built.approximate().size());
    }

    /**
     * One number for a question, or the position left out. A position joins the estimate once it lacks nothing. The
     * session row is locked and the line added in the SAME transaction as the questions are rewritten: a second tap on
     * the same answer finds the question gone and adds nothing.
     */
    public AssistantView answer(UUID ownerId, UUID id, AssistantAnswerRequest req) {
        tx().executeWithoutResult(status -> {
            if (jdbc.queryForList("SELECT id FROM assistant_session WHERE id = ? AND owner_id = ? FOR UPDATE",
                    UUID.class, id, ownerId).isEmpty()) {
                throw new ResourceNotFoundException("Assistant run not found");
            }
            Row row = row(ownerId, id);
            Extras extras = row.extras();
            Optional<Pending> pending = extras.pending().stream().filter(p -> p.key().equals(req.key())).findFirst();
            if (pending.isEmpty() || row.estimateId() == null) {
                return;
            }
            Pending p = pending.get();
            List<Pending> rest = new ArrayList<>(extras.pending());
            rest.remove(p);
            if (req.skip()) {
                jdbc.update("UPDATE assistant_session SET skipped_questions = skipped_questions + 1 WHERE id = ?", id);
                memory.putWords(id, java.util.Collections.singletonMap(p.key(), null));
                memory.skipped(id, p.key());
            } else {
                if (req.value() == null) {
                    throw new ResourceNotFoundException("An answer needs a number");
                }
                boolean priceAsked = extras.questions().stream().anyMatch(q -> q.key().equals(req.key()) && "PRICE".equals(q.kind()));
                Pending answered = priceAsked ? p.withPrice(req.value()) : p.withQuantity(req.value());
                // «Запам'ятати ціну в каталозі» (iteration-assistant-6): his own number — into the row of his catalog he
                // picked with no price (review 1), or for a work his catalog lacks through the catalog's own upsert
                // (name + type + unit), filed under this estimate's trade (review 10). Never a figure of ours, never on
                // the sample.
                if (priceAsked && Boolean.TRUE.equals(req.remember()) && p.offersRemember() && !row.sample()) {
                    BigDecimal price = req.value().setScale(2, RoundingMode.HALF_UP);
                    catalog.sync(p.unpricedRow() != null
                            ? new com.majstr.backend.dto.CatalogSyncRequest(List.of(
                                    new com.majstr.backend.dto.CatalogSyncRequest.PriceUpdate(p.unpricedRow(), price)), List.of())
                            : new com.majstr.backend.dto.CatalogSyncRequest(List.of(), List.of(
                                    new com.majstr.backend.dto.CatalogSyncRequest.NewPosition(UUID.randomUUID(), p.name(),
                                            p.category(), estimateTrade(ownerId, row.estimateId()), p.type(), p.unit(), price))),
                            ownerId);
                }
                if (answered.complete()) {
                    List<EstimateItemResponse> before = estimates.get(row.estimateId(), ownerId).items();
                    EstimateResponse after = answered.measured()
                            ? estimates.appendMeasured(row.estimateId(), List.of(answered.toMeasured()), ownerId)
                            : estimates.appendItems(row.estimateId(), List.of(answered.toItem()), ownerId);
                    added(id, p.key(), before, after.items());
                    // A correction answered (review 2): «Скасувати» must take this line back too, not leave it beside
                    // the line it puts back.
                    if (row.undo() != null) {
                        Undo u = objectMapper.readValue(row.undo(), Undo.class);
                        UUID line = appendedIds(before, after.items(), List.of(answered.toItem())).get(0);
                        if (p.key().equals(u.key()) && line != null) writeUndo(id, u.withAddedItem(line));
                    }
                } else {
                    rest.add(answered);
                }
            }
            List<AssistantView.Question> questions = new ArrayList<>();
            for (Pending left : rest) questions.add(left.question());
            jdbc.update("UPDATE assistant_session SET questions = CAST(? AS jsonb), updated_at = now() WHERE id = ?",
                    json(new Extras(questions, rest, extras.approximate(), false, extras.assumed(), extras.floorArea(),
                            extras.choices(), extras.build())), id);
        });
        return view(row(ownerId, id));
    }

    /** The line(s) a question (or a hint) just became: «Помічник» made them, and the words follow the first one. */
    private void added(UUID sessionId, String key, List<EstimateItemResponse> before, List<EstimateItemResponse> after) {
        java.util.Set<UUID> was = new java.util.HashSet<>();
        for (EstimateItemResponse i : before) was.add(i.id());
        List<EstimateItemResponse> fresh = after.stream().filter(i -> !was.contains(i.id())).toList();
        memory.compose(sessionId, fresh, key);
        if (key != null && !fresh.isEmpty()) memory.moveWords(sessionId, key, fresh.get(0).id().toString());
    }

    /**
     * The ids the appended lines got, in the order of {@code lines} (null = not found): the new rows matched by name
     * and quantity, each taken once.
     */
    static List<UUID> appendedIds(List<EstimateItemResponse> before, List<EstimateItemResponse> after, List<ImportItem> lines) {
        java.util.Set<UUID> taken = new java.util.HashSet<>();
        for (EstimateItemResponse i : before) taken.add(i.id());
        List<UUID> out = new ArrayList<>();
        for (ImportItem line : lines) {
            UUID found = null;
            for (EstimateItemResponse i : after) {
                if (taken.contains(i.id()) || !java.util.Objects.equals(i.name(), line.name())) continue;
                if (line.quantity() != null && i.quantity() != null && line.quantity().compareTo(i.quantity()) != 0) continue;
                found = i.id();
                break;
            }
            if (found != null) taken.add(found);
            out.add(found);
        }
        return out;
    }

    /** «Далі — перевірити»: «Друге око» looks at the estimate once (iteration-assistant-2b). */
    public AssistantView toCheck(UUID ownerId, UUID id) {
        Row row = row(ownerId, id);
        if ("PRICE".equals(row.step()) && row.estimateId() != null) {
            jdbc.update("UPDATE assistant_session SET step = 'CHECK', updated_at = now() WHERE id = ?", id);
        }
        return view(row(ownerId, id)); // «Перевірка» reads the hints as the estimate is now
    }

    /** The hints found again against the estimate as it is now (owner's fixes, 2026-12-23). */
    private void refreshHints(Row row) {
        if (row.estimateId() == null) return;
        String project;
        try {
            project = row.projectId() == null ? null : projects.get(row.projectId(), row.ownerId()).name();
        } catch (ResourceNotFoundException e) {
            project = null;
        }
        secondEye.refresh(row.ownerId(), row.id(), row.estimateId(), project, row.extras().floorArea());
    }

    /**
     * «Назад» (owner's fixes, 2026-12-23): Клієнту → Перевірка → Ціна; the answers and the hints' decisions stay. Only
     * back, never past «Готово».
     */
    public AssistantView back(UUID ownerId, UUID id, String step) {
        Row row = row(ownerId, id);
        boolean allowed = ("CHECK".equals(step) && "SEND".equals(row.step()))
                || ("PRICE".equals(step) && ("SEND".equals(row.step()) || "CHECK".equals(row.step())));
        if (allowed && row.estimateId() != null) {
            jdbc.update("UPDATE assistant_session SET step = ?, updated_at = now() WHERE id = ?", step, id);
        }
        return view(row(ownerId, id));
    }

    /** «Так» / «Лишити» on one hint. */
    public AssistantView decide(UUID ownerId, UUID id, UUID hintId, boolean accept, BigDecimal quantity) {
        Row row = row(ownerId, id);
        if (row.estimateId() == null) throw new ResourceNotFoundException("Nothing to check");
        List<EstimateItemResponse> before = estimates.get(row.estimateId(), ownerId).items();
        secondEye.decide(ownerId, id, row.estimateId(), hintId, accept, quantity);
        if (accept) suggested(id, before, estimates.get(row.estimateId(), ownerId).items());
        return view(row(ownerId, id));
    }

    /** PRO's «Додати все». */
    public AssistantView acceptAll(UUID ownerId, UUID id) {
        Row row = row(ownerId, id);
        if (row.estimateId() == null) throw new ResourceNotFoundException("Nothing to check");
        refreshHints(row);
        List<EstimateItemResponse> before = estimates.get(row.estimateId(), ownerId).items();
        secondEye.acceptAll(ownerId, id, row.estimateId());
        suggested(id, before, estimates.get(row.estimateId(), ownerId).items());
        return view(row(ownerId, id));
    }

    /** What accepted hints changed is «Помічник»'s own work, not his correction: a line added, a quantity set. */
    private void suggested(UUID sessionId, List<EstimateItemResponse> before, List<EstimateItemResponse> after) {
        added(sessionId, null, before, after);
        Map<UUID, BigDecimal> was = new java.util.HashMap<>();
        for (EstimateItemResponse i : before) if (i.quantity() != null) was.put(i.id(), i.quantity());
        for (EstimateItemResponse i : after) {
            BigDecimal q = was.get(i.id());
            if (q != null && i.quantity() != null && q.compareTo(i.quantity()) != 0) memory.recompose(sessionId, i.id(), i.quantity());
        }
    }

    /** «Далі — клієнту»: the price is made (and checked), the run stands at sending. */
    public AssistantView toSend(UUID ownerId, UUID id) {
        Row row = row(ownerId, id);
        if ("PRICE".equals(row.step()) || "CHECK".equals(row.step())) {
            jdbc.update("UPDATE assistant_session SET step = 'SEND', updated_at = now() WHERE id = ?", id);
        }
        return view(row(ownerId, id));
    }

    /**
     * Sent. As text or a PDF the estimate keeps DRAFT and gets {@code text_sent_at} (owner, 2026-12-22): DRAFT →
     * SENT stays «the signing link left the app», which the share flow's own mark-sent does.
     */
    public AssistantView sent(UUID ownerId, UUID id, AssistantSentRequest req) {
        Row row = row(ownerId, id);
        if (row.estimateId() == null) {
            return view(row);
        }
        if (row.sample()) {
            // The example is never a price for a client (2026-12-24): it is over, nothing is marked sent.
            jdbc.update("UPDATE assistant_session SET step = 'DONE', updated_at = now() WHERE id = ?", id);
            memory.forget(id);
            return view(row(ownerId, id));
        }
        if (!"LINK".equals(req.as())) {
            jdbc.update("UPDATE estimates SET text_sent_at = coalesce(text_sent_at, now()) WHERE id = ?", row.estimateId());
        }
        int updated = jdbc.update("""
                UPDATE assistant_session SET step = 'DONE', sent_as = ?, sent_at = coalesce(sent_at, now()), updated_at = now()
                WHERE id = ? AND step <> 'DONE'
                """, req.as(), id);
        if (updated == 1) {
            try {
                memory.sent(ownerId, id, false, estimates.get(row.estimateId(), ownerId).items(),
                        row.skipped() + row.extras().questions().size());
            } catch (ResourceNotFoundException e) {
                memory.forget(id); // the estimate is gone: nothing to compare
            }
        }
        return view(row(ownerId, id));
    }

    /** The home screen's «Продовжити»: the latest run that was neither sent nor put away. */
    public Optional<AssistantView> open(UUID ownerId) {
        // Only a run with something left to do (owner, 2026-12-24): its estimate still an unsent DRAFT, its object
        // neither completed nor cancelled — an estimate sent from the editor needs no «Продовжити».
        List<UUID> ids = jdbc.queryForList("""
                SELECT s.id FROM assistant_session s
                LEFT JOIN estimates e ON e.id = s.estimate_id
                LEFT JOIN projects p ON p.id = s.project_id
                WHERE s.owner_id = ? AND s.step <> 'DONE' AND s.dismissed_at IS NULL AND s.sample = false
                  AND s.updated_at > now() - make_interval(days => ?)
                  AND (s.estimate_id IS NOT NULL OR s.heard_text IS NOT NULL)
                  AND (s.estimate_id IS NULL OR (e.status = 'DRAFT' AND e.text_sent_at IS NULL))
                  AND (p.id IS NULL OR p.status NOT IN ('COMPLETED', 'CANCELLED'))
                ORDER BY s.updated_at DESC LIMIT 1
                """, UUID.class, ownerId, RESUME_DAYS);
        return ids.isEmpty() ? Optional.empty() : Optional.of(view(row(ownerId, ids.get(0))));
    }

    public AssistantView get(UUID ownerId, UUID id) {
        return view(row(ownerId, id));
    }

    public void dismiss(UUID ownerId, UUID id) {
        row(ownerId, id);
        // Put away: his words are not kept for a run he will not finish.
        jdbc.update("UPDATE assistant_session SET dismissed_at = now(), heard_text = NULL, updated_at = now() WHERE id = ?", id);
        memory.forget(id);
        // A run still waiting for «which object» keeps his words in what it priced: they go too (review 8).
        Extras extras = row(ownerId, id).extras();
        Build build = extras.build();
        if (build != null && build.words() != null) {
            jdbc.update("UPDATE assistant_session SET questions = CAST(? AS jsonb) WHERE id = ?",
                    json(new Extras(extras.questions(), extras.pending(), extras.approximate(), extras.heardNothing(),
                            extras.assumed(), extras.floorArea(), extras.choices(),
                            new Build(build.lines(), build.objectName(), build.address(), null))), id);
        }
    }

    /**
     * The trade a remembered new position is filed under (review 10): the one most of this estimate's lines carry, else
     * his only trade; null (the catalog's own default) when neither says.
     */
    private com.majstr.backend.entity.Trade estimateTrade(UUID ownerId, UUID estimateId) {
        Map<com.majstr.backend.entity.Trade, Integer> votes = new java.util.EnumMap<>(com.majstr.backend.entity.Trade.class);
        for (EstimateItemResponse i : estimates.get(estimateId, ownerId).items()) {
            if (i.trade() != null) votes.merge(i.trade(), 1, Integer::sum);
        }
        Optional<com.majstr.backend.entity.Trade> most = votes.entrySet().stream().max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey);
        if (most.isPresent()) return most.get();
        var trades = users.findWithTradesById(ownerId).map(u -> u.getTrades()).orElse(java.util.Set.of());
        return trades.size() == 1 ? trades.iterator().next() : null;
    }

    // ---- «Це не та робота» (iteration-assistant-6) -------------------------------------------------------------

    /**
     * «Ціна» → the row's name → his catalog: the line becomes that row (name, unit, price). The quantity stays when the
     * unit is the same, otherwise the line waits as a quantity question. The pair «his words → this row» is saved (a
     * line without heard words — measured, from a hint — is only replaced), and «Скасувати» returns both.
     */
    public AssistantView replaceLine(UUID ownerId, UUID id, UUID itemId, UUID catalogItemId) {
        CatalogItem target = hisRow(ownerId, catalogItemId);
        tx().executeWithoutResult(status -> {
            Row row = locked(ownerId, id);
            requireCorrectable(row);
            EstimateItemResponse item = estimates.get(row.estimateId(), ownerId).items().stream()
                    .filter(i -> i.id().equals(itemId)).findFirst()
                    .orElseThrow(() -> new ResourceNotFoundException("Line not found"));
            String words = row.sample() ? null : memory.words(id).get(itemId.toString());
            UUID previous = words == null ? null : dictation.synonymsOf(ownerId).get(CatalogMatcher.normalize(words));
            Restore before = Restore.of(item);
            BigDecimal price = positive(target.getDefaultPrice());
            boolean sameUnit = target.getUnit() == item.unit();
            String key = null;
            if (sameUnit && price != null) {
                estimates.updateItem(row.estimateId(), itemId, new EstimateItemRequest(target.getType(), target.getName(),
                        item.category(), target.getUnit(), item.quantity(), price,
                        item.sortOrder(), item.measurementRefs(), item.quantityManual(), item.percentBaseKind(),
                        item.percentBaseItemId(), item.note(), item.noteVisible(), item.percentBaseItemIds(), item.room()),
                        ownerId);
                memory.markReplaced(id, itemId);
            } else {
                // Another unit, or a row with no price (review 1): never the old work's price — the line waits as a
                // question (the quantity kept when the unit is the same), and his answer may fill that row.
                estimates.deleteItem(row.estimateId(), itemId, ownerId);
                key = "c" + UUID.randomUUID().toString().substring(0, 8);
                // A line from the measurements stays in its room and, in the same unit and not typed by hand, keeps
                // following its measured elements (review round 2): its answer goes in through appendMeasured.
                boolean fromSketch = item.room() != null || (item.measurementRefs() != null && !item.measurementRefs().isEmpty());
                List<UUID> refs = sameUnit && !item.quantityManual() && item.measurementRefs() != null
                        && !item.measurementRefs().isEmpty() ? item.measurementRefs() : null;
                Pending asked = new Pending(key, target.getName(), target.getType(), item.category(), target.getUnit(),
                        sameUnit ? positive(item.quantity()) : null, price, null, null, item.room(),
                        fromSketch ? target.getId() : null, refs, null, target.getId(), price == null ? target.getId() : null);
                List<Pending> pending = new ArrayList<>(row.extras().pending());
                pending.add(asked);
                writePending(id, row.extras(), pending);
                memory.moveWords(id, itemId.toString(), key);
                memory.waitAsQuestion(id, itemId, key);
            }
            teach(ownerId, words, target.getId());
            writeUndo(id, new Undo("LINE", itemId, key, words, previous, before, null, null, target.getName()));
        });
        return view(row(ownerId, id));
    }

    /**
     * «Вибрати з каталогу» in a question: the asked position becomes his row; complete → it joins the estimate, else the
     * question stays (quantity kept when the unit is the same). The pair is saved like a line's.
     */
    public AssistantView replaceQuestion(UUID ownerId, UUID id, String key, UUID catalogItemId) {
        CatalogItem target = hisRow(ownerId, catalogItemId);
        tx().executeWithoutResult(status -> {
            Row row = locked(ownerId, id);
            requireCorrectable(row);
            List<Pending> pending = new ArrayList<>(row.extras().pending());
            int at = -1;
            for (int i = 0; i < pending.size(); i++) if (pending.get(i).key().equals(key)) at = i;
            if (at < 0) throw new ResourceNotFoundException("Question not found");
            Pending p = pending.get(at);
            String words = row.sample() ? null : memory.words(id).get(key);
            UUID previous = words == null ? null : dictation.synonymsOf(ownerId).get(CatalogMatcher.normalize(words));
            boolean sameUnit = target.getUnit() == p.unit();
            // His row's price only (review 1): a row with no price asks it — the question's old figure is not his row's.
            BigDecimal price = positive(target.getDefaultPrice());
            Pending chosen = new Pending(key, target.getName(), target.getType(), p.category(), target.getUnit(),
                    sameUnit ? p.quantity() : null, price, sameUnit ? p.suggested() : null,
                    sameUnit ? p.suggestedFrom() : null, p.room(), p.measured() ? target.getId() : null,
                    sameUnit ? p.refs() : null, sameUnit ? p.via() : null, target.getId(),
                    price == null ? target.getId() : null);
            memory.questionReplaced(id, key);
            UUID addedItem = null;
            if (chosen.complete()) {
                pending.remove(at);
                List<EstimateItemResponse> before = estimates.get(row.estimateId(), ownerId).items();
                EstimateResponse after = chosen.measured()
                        ? estimates.appendMeasured(row.estimateId(), List.of(chosen.toMeasured()), ownerId)
                        : estimates.appendItems(row.estimateId(), List.of(chosen.toItem()), ownerId);
                List<UUID> ids = appendedIds(before, after.items(), List.of(chosen.toItem()));
                addedItem = ids.get(0);
                added(id, key, before, after.items());
            } else {
                pending.set(at, chosen);
            }
            writePending(id, row.extras(), pending);
            teach(ownerId, words, target.getId());
            writeUndo(id, new Undo("QUESTION", null, key, words, previous, null, p, addedItem, target.getName()));
        });
        return view(row(ownerId, id));
    }

    /** «Скасувати»: the line (or the question) as it was, and the pair as it was before — or none. */
    public AssistantView undo(UUID ownerId, UUID id) {
        tx().executeWithoutResult(status -> {
            Row row = locked(ownerId, id);
            if (row.undo() == null || row.estimateId() == null) return;
            Undo u = objectMapper.readValue(row.undo(), Undo.class);
            List<Pending> pending = new ArrayList<>(row.extras().pending());
            if ("LINE".equals(u.target())) {
                Restore r = u.line();
                if (u.key() == null) {
                    estimates.get(row.estimateId(), ownerId).items().stream().filter(i -> i.id().equals(u.itemId()))
                            .findFirst().ifPresent(item -> estimates.updateItem(row.estimateId(), item.id(),
                                    r.request(item), ownerId));
                    memory.lineRestored(id, u.itemId(), null, u.itemId());
                } else {
                    // The question it became — or the line its answer made (review 2) — goes; only the old line comes back.
                    pending.removeIf(p -> p.key().equals(u.key()));
                    writePending(id, row.extras(), pending);
                    String wordsAt = u.key();
                    if (u.addedItemId() != null) {
                        deleteQuietly(row.estimateId(), u.addedItemId(), ownerId);
                        wordsAt = u.addedItemId().toString();
                    }
                    ImportItem back = new ImportItem(r.type(), r.name(), r.category(), r.unit(), r.quantity(), r.price());
                    List<EstimateItemResponse> before = estimates.get(row.estimateId(), ownerId).items();
                    EstimateResponse after = estimates.appendItems(row.estimateId(), List.of(back), ownerId);
                    UUID again = appendedIds(before, after.items(), List.of(back)).get(0);
                    if (again != null) {
                        // as it was: its room, its measured elements, a quantity typed by hand, its note, its place
                        // (review round 2)
                        EstimateItemResponse put = after.items().stream().filter(i -> i.id().equals(again)).findFirst()
                                .orElseThrow();
                        estimates.updateItem(row.estimateId(), again, r.request(put), ownerId);
                        memory.lineRestored(id, u.itemId(), u.key(), again);
                        memory.moveWords(id, wordsAt, again.toString());
                    }
                }
            } else {
                if (u.addedItemId() != null) {
                    deleteQuietly(row.estimateId(), u.addedItemId(), ownerId);
                    memory.moveWords(id, u.addedItemId().toString(), u.key());
                }
                memory.questionRestored(id, u.key());
                boolean replaced = false;
                for (int i = 0; i < pending.size(); i++) {
                    if (pending.get(i).key().equals(u.key())) {
                        pending.set(i, u.pending());
                        replaced = true;
                    }
                }
                if (!replaced) pending.add(u.pending());
                writePending(id, row.extras(), pending);
            }
            if (u.words() != null) {
                String normalized = CatalogMatcher.normalize(u.words());
                synonyms.deleteByOwnerIdAndSpokenNormalized(ownerId, normalized);
                if (u.previousSynonym() != null) {
                    synonyms.flush();
                    try {
                        teach(ownerId, u.words(), u.previousSynonym());
                    } catch (ResourceNotFoundException gone) {
                        // the row it meant before was deleted since: nothing to return to
                    }
                }
            }
            jdbc.update("UPDATE assistant_session SET undo = NULL, updated_at = now() WHERE id = ?", id);
        });
        return view(row(ownerId, id));
    }

    /** A line «Скасувати» takes back — he may have deleted it himself meanwhile. */
    private void deleteQuietly(UUID estimateId, UUID itemId, UUID ownerId) {
        try {
            estimates.deleteItem(estimateId, itemId, ownerId);
        } catch (ResourceNotFoundException gone) {
            // already gone
        }
    }

    private CatalogItem hisRow(UUID ownerId, UUID catalogItemId) {
        return catalogItems.findById(catalogItemId)
                .filter(c -> c.getOwner() != null && ownerId.equals(c.getOwner().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Catalog item not found"));
    }

    /** The run, locked for this correction; someone else's run is not found. */
    private Row locked(UUID ownerId, UUID id) {
        if (jdbc.queryForList("SELECT id FROM assistant_session WHERE id = ? AND owner_id = ? FOR UPDATE",
                UUID.class, id, ownerId).isEmpty()) {
            throw new ResourceNotFoundException("Assistant run not found");
        }
        return row(ownerId, id);
    }

    private static void requireCorrectable(Row row) {
        if (row.estimateId() == null || !("PRICE".equals(row.step()) || "CHECK".equals(row.step()))) {
            throw new ResourceNotFoundException("Nothing to correct here");
        }
    }

    /** «Слова → позиція» saved only when there are words — never silently, never on the sample. */
    private void teach(UUID ownerId, String words, UUID rowId) {
        if (words == null || CatalogMatcher.normalize(words).isEmpty()) return;
        String said = words.trim();
        dictation.teachSynonym(ownerId, new com.majstr.backend.dto.DictationSynonymRequest(rowId,
                said.length() <= 200 ? said : said.substring(0, 200)));
    }

    private void writePending(UUID id, Extras extras, List<Pending> pending) {
        List<AssistantView.Question> questions = new ArrayList<>();
        for (Pending p : pending) questions.add(p.question());
        jdbc.update("UPDATE assistant_session SET questions = CAST(? AS jsonb), updated_at = now() WHERE id = ?",
                json(new Extras(questions, pending, extras.approximate(), false, extras.assumed(), extras.floorArea(),
                        extras.choices(), extras.build())), id);
    }

    private void writeUndo(UUID id, Undo undo) {
        jdbc.update("UPDATE assistant_session SET undo = CAST(? AS jsonb), updated_at = now() WHERE id = ?",
                objectMapper.writeValueAsString(undo), id);
    }

    /**
     * The last correction. {@code target} LINE ({@code itemId}; {@code key} = the question it became when the unit
     * changed) or QUESTION ({@code key}, the question as it was, {@code addedItemId} = the line it became).
     * {@code words} — the pair saved for them, {@code previousSynonym} — what those words meant before (null = nothing).
     */
    record Undo(String target, UUID itemId, String key, String words, UUID previousSynonym, Restore line,
                Pending pending, UUID addedItemId, String name) {
        boolean taught() {
            return words != null;
        }

        /** The waiting question was answered: this is the line it became. */
        Undo withAddedItem(UUID line) {
            return new Undo(target, itemId, key, words, previousSynonym, this.line, pending, line, name);
        }
    }

    /**
     * A line as it was — also its room, its measured elements, a quantity typed by hand, its note and its place (review
     * round 2; an older undo slot reads null for these and keeps what the line has).
     */
    record Restore(ItemType type, String name, String category, Unit unit, BigDecimal quantity, BigDecimal price,
                   String room, List<UUID> refs, Boolean quantityManual, String note, Boolean noteVisible,
                   Integer sortOrder) {
        static Restore of(EstimateItemResponse i) {
            return new Restore(i.type(), i.name(), i.category(), i.unit(), i.quantity(), i.unitPrice(), i.room(),
                    i.measurementRefs(), i.quantityManual(), i.note(), i.noteVisible(), i.sortOrder());
        }

        /** The update that makes {@code now} (the same line, or the one put back) this line again. */
        EstimateItemRequest request(EstimateItemResponse now) {
            return new EstimateItemRequest(type, name, category, unit, quantity, price,
                    sortOrder != null ? sortOrder : now.sortOrder(), refs != null ? refs : now.measurementRefs(),
                    quantityManual != null ? quantityManual : now.quantityManual(), now.percentBaseKind(),
                    now.percentBaseItemId(), note != null ? note : now.note(),
                    noteVisible != null ? noteVisible : now.noteVisible(), now.percentBaseItemIds(),
                    room != null ? room : now.room());
        }
    }

    // ---- «Спробувати на прикладі» (2026-12-24) ------------------------------------------------------------------

    /**
     * «Спробувати на прикладі» by his trade (review 5): tiles, painting / plaster, electrics, plumbing — else tiles. What
     * the example «says» (shown in «Розкажіть», the PWA's `examplePhrase.<kind>` says the same) and its positions as
     * code reads them: names of OUR library only ({@code AssistantExampleLibraryTest}), so his catalog or the market
     * prices them. Never the model.
     */
    enum Example {
        TILING("Ванна. Демонтаж плитки 25 квадратів, укладання плитки 300 на 600 — 25 квадратів, затирка швів.",
                List.of(said("Демонтаж плитки", "м2", "25"), said("Укладання плитки 300х600", "м2", "25"),
                        said("Затирання швів від 3 мм цементною сумішшю", "м2", null))),
        PAINTER("Кімната. Шпаклювання стін 40 квадратів, фінішна шпаклівка 40 квадратів, фарбування стін.",
                List.of(said("Шпаклювання стін (старт, за потреби)", "м2", "40"), said("Шпаклювання фінішне (2–4 рази)", "м2", "40"),
                        said("Фарбування стін водоемульсійною фарбою", "м2", null))),
        ELECTRICAL("Квартира. Штроби під кабель 30 метрів, підрозетники 12 штук, розетки й вимикачі.",
                List.of(said("Штроблення під електрокабель 20х20 мм (в бетоні)", "мп", "30"), said("Монтаж підрозетника", "шт", "12"),
                        said("Установка та підключення розеток та вимикачів", "шт", null))),
        PLUMBING("Санвузол. Демонтаж унітазу, новий унітаз-компакт, два змішувачі, умивальник.",
                List.of(said("Демонтаж унітазу", "шт", "1"), said("Установка унітазу підлогового (компакт)", "шт", "1"),
                        said("Установка змішувача простого", "шт", "2"), said("Установка умивальника", "шт", null)));

        final String text;
        final List<com.majstr.backend.service.importer.DictationExtractor.Spoken> items;

        Example(String text, List<com.majstr.backend.service.importer.DictationExtractor.Spoken> items) {
            this.text = text;
            this.items = items;
        }

        /** The library trade the names are taken from. */
        com.majstr.backend.entity.Trade trade() {
            return com.majstr.backend.entity.Trade.valueOf(name());
        }

        /** His trades → the example, in this order; none of them → tiles. The PWA's `exampleKind` is the same rule. */
        static Example forTrades(java.util.Collection<com.majstr.backend.entity.Trade> trades) {
            for (Example e : values()) if (trades.contains(e.trade())) return e;
            return TILING;
        }

        private static com.majstr.backend.service.importer.DictationExtractor.Spoken said(String name, String unit, String qty) {
            return new com.majstr.backend.service.importer.DictationExtractor.Spoken(name, unit,
                    qty == null ? null : new BigDecimal(qty), null, "WORK");
        }
    }

    static AssistantExtractor.Heard exampleHeard(Example example) {
        return new AssistantExtractor.Heard(null, null, null, example.items,
                example.items.stream().map(com.majstr.backend.service.importer.DictationExtractor.Spoken::name).toList());
    }

    /**
     * «Спробувати на прикладі»: the example priced in his training sample (V197) — outside the FREE object cap, read by
     * no figure or nudge, never sent to a client. No model call. A second tap opens the example he already has.
     */
    public AssistantView startExample(UUID ownerId, UUID attemptId) {
        List<UUID> made = jdbc.queryForList("""
                SELECT id FROM assistant_session WHERE owner_id = ? AND sample = true ORDER BY started_at DESC LIMIT 1
                """, UUID.class, ownerId);
        if (!made.isEmpty()) {
            jdbc.update("UPDATE assistant_session SET dismissed_at = NULL, updated_at = now() WHERE id = ?", made.get(0));
            return view(row(ownerId, made.get(0)));
        }
        UUID projectId = sampleProject(ownerId);
        UUID id = attemptId != null ? attemptId : UUID.randomUUID();
        Example example = Example.forTrades(users.findWithTradesById(ownerId).map(u -> u.getTrades())
                .orElse(java.util.Set.of()));
        int inserted = jdbc.update("""
                INSERT INTO assistant_session (id, owner_id, project_id, step, heard_text, sample) VALUES (?, ?, ?, 'TELL', ?, true)
                ON CONFLICT (id) DO NOTHING
                """, id, ownerId, projectId, example.text);
        if (inserted == 0) {
            return alreadyStarted(ownerId, id).orElseThrow(() -> new ResourceNotFoundException("Assistant run not found"));
        }
        if (!claim(ownerId, id)) return view(row(ownerId, id));
        try {
            place(ownerId, row(ownerId, id), exampleHeard(example), catalogItems.findByOwnerIdOrderByNameAsc(ownerId));
        } finally {
            release(id);
        }
        return view(row(ownerId, id));
    }

    private UUID sampleProject(UUID ownerId) {
        List<UUID> ids = jdbc.queryForList("SELECT id FROM projects WHERE owner_id = ? AND sample = true LIMIT 1",
                UUID.class, ownerId);
        if (!ids.isEmpty()) return ids.get(0);
        try {
            return sampleProjects.create(ownerId, null).id();
        } catch (com.majstr.backend.exception.SampleProjectExistsException twin) {
            return jdbc.queryForObject("SELECT id FROM projects WHERE owner_id = ? AND sample = true LIMIT 1", UUID.class,
                    ownerId);
        }
    }

    /**
     * The home card's month line and «Спробувати на прикладі»: prices sent to clients this month (the sample never),
     * what accepted hints added to them, and whether «Помічник» ever made a price for him.
     */
    public com.majstr.backend.dto.AssistantSummary summary(UUID ownerId) {
        java.time.ZoneId zone = com.majstr.backend.config.LocalizationConfig.ZONE;
        Timestamp from = Timestamp.from(LocalDate.now(zone).withDayOfMonth(1).atStartOfDay(zone).toInstant());
        long sent = 0;
        BigDecimal added = BigDecimal.ZERO;
        for (var s : jdbc.queryForList("""
                SELECT id, estimate_id FROM assistant_session
                WHERE owner_id = ? AND sample = false AND sent_at >= ?
                """, ownerId, from)) {
            sent++;
            if (s.get("estimate_id") != null) added = added.add(addedByCheck((UUID) s.get("id"), (UUID) s.get("estimate_id")));
        }
        Boolean tried = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM assistant_session WHERE owner_id = ? AND priced_at IS NOT NULL)", Boolean.class,
                ownerId);
        return new com.majstr.backend.dto.AssistantSummary(sent, added, Boolean.TRUE.equals(tried));
    }

    // ---- the text for the client --------------------------------------------------------------------------

    /**
     * The message for Viber or Telegram, built by code from the estimate (owner's spec): the works by section with
     * their sums, «Разом роботи», «Матеріали окремо» when there are materials, his name. Every figure is the
     * estimate's own CLIENT figure — a crew price ({@code source_unit_price}) is never read here — and every name
     * passes {@link ClientSafeName}, so no markup percentage reaches the client.
     */
    public String clientText(UUID ownerId, UUID id) {
        Row row = row(ownerId, id);
        if (row.estimateId() == null || row.sample()) {
            throw new ResourceNotFoundException("Nothing to send yet"); // the example never goes to a client
        }
        EstimateResponse estimate = estimates.get(row.estimateId(), ownerId);
        String project = row.projectId() == null ? null : projects.get(row.projectId(), ownerId).name();
        return clientText(project, forClient(estimate), estimate.worksSubtotal(),
                estimate.materialsSubtotal() != null && estimate.materialsSubtotal().signum() > 0,
                users.findById(ownerId).map(u -> u.getFullName()).orElse(null));
    }

    static String clientText(String project, List<AssistantView.Section> sections, BigDecimal works,
                             boolean hasMaterials, String masterName) {
        StringBuilder sb = new StringBuilder("Добрий день!");
        if (project != null && !project.isBlank()) sb.append(' ').append(ClientSafeName.of(project.trim())).append(':');
        sb.append('\n');
        for (AssistantView.Section s : sections) {
            sb.append("• ").append(s.name()).append(" — ").append(money(s.total())).append('\n');
        }
        sb.append("Разом роботи: ").append(money(works == null ? BigDecimal.ZERO : works)).append(".\n");
        if (hasMaterials) sb.append("Матеріали окремо.\n");
        if (masterName != null && !masterName.isBlank()) sb.append(masterName.trim()).append(", майстер");
        return sb.toString().trim();
    }

    private static final char NBSP = '\u00A0';

    /** «52 871 ₴», «1 250,50 ₴» — no-break spaces between the thousands and before ₴. */
    static String money(BigDecimal value) {
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.ROOT);
        // No-break spaces between the thousands and before ₴ (2026-12-24): «52 871 ₴» never wraps apart in a chat.
        symbols.setGroupingSeparator(NBSP);
        symbols.setDecimalSeparator(',');
        BigDecimal v = value.setScale(2, RoundingMode.HALF_UP);
        DecimalFormat f = new DecimalFormat(v.stripTrailingZeros().scale() <= 0 ? "#,##0" : "#,##0.00", symbols);
        return f.format(v) + NBSP + "₴";
    }

    // ---- his catalog, pointed at by the model -----------------------------------------------------------------

    /** Up to this many works the client's message lists them one by one; past it, by section. */
    static final int CLIENT_LINES = 8;

    /** Past this many names the list is narrowed to the rows sharing a word stem with what he said. */
    static final int CATALOG_CAP = 700;
    private static final int STEM = 4;

    /**
     * The names the model may point at: his own rows, one per name. A big multi-trade catalog is narrowed to the rows
     * that share a word stem with his words, so a run costs a few thousand tokens, not tens of thousands.
     */
    static List<String> catalogNames(List<CatalogItem> catalog, String text) {
        List<String> names = catalog.stream().map(CatalogItem::getName).filter(n -> n != null && !n.isBlank())
                .distinct().toList();
        if (names.size() <= CATALOG_CAP) return names;
        java.util.Set<String> stems = stems(text);
        List<String> narrowed = names.stream().filter(n -> stems(n).stream().anyMatch(stems::contains)).toList();
        return narrowed.size() > CATALOG_CAP ? narrowed.subList(0, CATALOG_CAP) : narrowed;
    }

    private static java.util.Set<String> stems(String text) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}]+")) {
            if (w.length() >= STEM) out.add(w.substring(0, STEM));
        }
        return out;
    }

    /**
     * His words with each position's name replaced by the catalog row the model pointed at — only a name that IS one
     * of his rows; anything else keeps his own words and goes through the usual matcher (and, unmatched, a question).
     */
    /** His own words become a line name — «фарбування стін» reads «Фарбування стін» in the estimate and to the client. */
    static String capitalized(String name) {
        if (name == null || name.isEmpty()) return name;
        return name.substring(0, 1).toUpperCase(new Locale("uk")) + name.substring(1);
    }

    /** A size in a row's name: «300х600», «60×60», «1000x1000». */
    private static final java.util.regex.Pattern SIZE = java.util.regex.Pattern.compile("\\d+\\s*[хxХX×]\\s*\\d+");

    /**
     * His words with each position's name replaced by the catalog row the model pointed at — only a name that IS one
     * of his rows; anything else keeps his own words and goes through the usual matcher (and, unmatched, a question).
     * When he named no size and his catalog sells the work in several sizes («Укладання плитки 300х600 / 300х300»),
     * the model's pick would vary run to run, so code decides — the size HE uses most in his estimates, else the
     * cheapest (an ordinary format, not a mosaic or an oversize slab) — and says so ({@code assumed}):
     * «не розчув — підставив типове і показав».
     */
    static List<com.majstr.backend.service.importer.DictationExtractor.Spoken> pointed(AssistantExtractor.Heard heard,
                                                                                    List<CatalogItem> catalog,
                                                                                    List<String> assumed,
                                                                                    Map<String, Long> usage) {
        return pointed(heard, catalog, assumed, usage, Map.of());
    }

    /**
     * The order (iteration-assistant-6): what HE taught ({@code catalog_item_synonym}, by his own words) → the model's
     * pick → the matcher. Words he taught keep his own wording here, so the matcher finds the synonym first — the model's
     * pick must not replace them before it is looked up.
     */
    static List<com.majstr.backend.service.importer.DictationExtractor.Spoken> pointed(AssistantExtractor.Heard heard,
                                                                                    List<CatalogItem> catalog,
                                                                                    List<String> assumed,
                                                                                    Map<String, Long> usage,
                                                                                    Map<String, UUID> taught) {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (CatalogItem c : catalog) names.add(c.getName());
        List<com.majstr.backend.service.importer.DictationExtractor.Spoken> out = new ArrayList<>();
        for (int i = 0; i < heard.items().size(); i++) {
            var s = heard.items().get(i);
            String chosen = s.name() != null && taught.containsKey(com.majstr.backend.service.importer.CatalogMatcher.normalize(s.name()))
                    ? null : heard.catalogName(i);
            if (chosen != null && names.contains(chosen) && SIZE.matcher(chosen).find() && !s.name().matches(".*\\d.*")) {
                String stem = SIZE.split(chosen, 2)[0].trim();
                List<CatalogItem> sizes = catalog.stream()
                        .filter(c -> c.getName() != null && SIZE.matcher(c.getName()).find()
                                && SIZE.split(c.getName(), 2)[0].trim().equals(stem))
                        .toList();
                String first = typicalSize(sizes, usage, heard.surface(i)).orElse(chosen);
                chosen = first;
                if (!assumed.contains(first)) assumed.add(first);
            }
            // The quantity as said, or the area code computed from the room's sizes (AssistantExtractor.Room).
            java.math.BigDecimal quantity = heard.quantity(i);
            // A surface is measured in m² — also when it is not in his catalog («фарбування стін — скільки, шт?» was wrong).
            String unit = s.unit() == null && (heard.surface(i) != null || (s.quantity() == null && quantity != null))
                    ? "м2" : s.unit();
            out.add(new com.majstr.backend.service.importer.DictationExtractor.Spoken(
                    chosen != null && names.contains(chosen) ? chosen : capitalized(s.name()), unit, quantity, s.unitPrice(),
                    s.type()));
        }
        return out;
    }

    /** The tile walls are usually laid in, and floors (owner, 2026-12-24); an unknown surface is taken as walls. */
    private static final int[] WALL_SIZE = {300, 600};
    private static final int[] FLOOR_SIZE = {600, 600};
    private static final java.util.regex.Pattern SIZE_NUMBERS = java.util.regex.Pattern.compile("(\\d+)\\s*[хxХX×]\\s*(\\d+)");

    /**
     * The size taken when he named none: the one HE uses most in his estimates; with no history, the usual one for the
     * surface — walls 300×600, floor 600×600, unknown 300×600 — and when his catalog has no such row, the middle one by
     * price (never the cheapest: that is a 200×200, not what a bathroom is laid in).
     */
    static Optional<String> typicalSize(List<CatalogItem> sizes, Map<String, Long> usage, String surface) {
        Map<String, CatalogItem> byName = new LinkedHashMap<>();
        for (CatalogItem c : sizes) byName.putIfAbsent(c.getName(), c);
        if (byName.isEmpty()) return Optional.empty();
        int[] wanted = "FLOOR".equals(surface) ? FLOOR_SIZE : WALL_SIZE;
        long most = byName.keySet().stream().mapToLong(n -> usage.getOrDefault(n, 0L)).max().orElse(0);
        if (most > 0) {
            // A tie at the top of his history (2026-12-24): the surface's usual size if it is one of them, else as before.
            List<String> top = byName.keySet().stream().filter(n -> usage.getOrDefault(n, 0L) == most).sorted().toList();
            return Optional.of(top.stream().filter(n -> isSize(n, wanted)).findFirst().orElse(top.get(0)));
        }
        for (String n : byName.keySet()) {
            if (isSize(n, wanted)) return Optional.of(n);
        }
        List<CatalogItem> byPrice = byName.values().stream()
                .sorted(Comparator.comparing((CatalogItem c) -> c.getDefaultPrice() == null ? BigDecimal.ZERO : c.getDefaultPrice())
                        .thenComparing(CatalogItem::getName))
                .toList();
        return Optional.of(byPrice.get((byPrice.size() - 1) / 2).getName());
    }

    /** «Укладання плитки 600х300» is 300×600 too — the two numbers in either order. */
    private static boolean isSize(String name, int[] size) {
        java.util.regex.Matcher m = SIZE_NUMBERS.matcher(name);
        if (!m.find()) return false;
        int a = Integer.parseInt(m.group(1));
        int b = Integer.parseInt(m.group(2));
        return (a == size[0] && b == size[1]) || (a == size[1] && b == size[0]);
    }

    /** How often each name stands in his own estimates — the size he usually works in. */
    private Map<String, Long> usage(UUID ownerId) {
        Map<String, Long> out = new java.util.HashMap<>();
        jdbc.query("""
                SELECT i.name, count(*) AS n
                FROM estimate_items i JOIN estimates e ON e.id = i.estimate_id JOIN projects p ON p.id = e.project_id
                WHERE p.owner_id = ? AND p.sample = false
                GROUP BY i.name
                """, rs -> {
            out.put(rs.getString("name"), rs.getLong("n"));
        }, ownerId);
        return out;
    }

    /** The trade most of the pointed-at rows belong to — the tie-breaker for a name two of his trades both hold. */
    static com.majstr.backend.entity.Trade tradeOf(AssistantExtractor.Heard heard, List<CatalogItem> catalog) {
        Map<com.majstr.backend.entity.Trade, Integer> votes = new java.util.EnumMap<>(com.majstr.backend.entity.Trade.class);
        for (int i = 0; i < heard.items().size(); i++) {
            String chosen = heard.catalogName(i);
            if (chosen == null) continue;
            catalog.stream().filter(c -> chosen.equals(c.getName())).map(CatalogItem::getTrade).distinct()
                    .forEach(t -> votes.merge(t, 1, Integer::sum));
        }
        return votes.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    }

    // ---- pricing ------------------------------------------------------------------------------------------

    /** {@code lineWords} — his heard words per line (same order); {@code pendingWords} — per question key. */
    private record Priced(List<ImportItem> lines, List<AssistantView.Question> questions, List<Pending> pending,
                          List<String> approximate, List<String> lineWords, Map<String, String> pendingWords) {}

    /** His price → the market figure «орієнтовно» → a question; a quantity not said → a question. Never 0 ₴. */
    private Priced price(UUID ownerId, List<DictationItem> items, AssistantExtractor.Heard heard) {
        // The matcher keeps the order of what was heard, one item per position: index i is heard position i.
        List<String> surfaces = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) surfaces.add(items.size() == heard.items().size() ? heard.surface(i) : null);
        List<ImportItem> lines = new ArrayList<>();
        List<AssistantView.Question> questions = new ArrayList<>();
        List<Pending> pending = new ArrayList<>();
        List<String> approximate = new ArrayList<>();
        List<String> lineWords = new ArrayList<>();
        Map<String, String> pendingWords = new LinkedHashMap<>();
        boolean aligned = items.size() == heard.items().size();
        int n = 0;
        for (DictationItem item : items) {
            String words = aligned ? heard.items().get(n).name() : null;
            Unit unit = item.unit() != null ? item.unit() : Unit.PIECE;
            BigDecimal price = positive(item.unitPrice());
            if (price == null && item.type() != ItemType.MATERIAL) {
                price = priceHints.hint(ownerId, item.name(), unit).map(h -> positive(h.price())).orElse(null);
                if (price != null) approximate.add(item.name());
            }
            Pending p = new Pending("q" + (++n), item.name(), item.type() == null ? ItemType.WORK : item.type(),
                    item.category(), unit, positive(item.quantity()), price, null, null, null, null, null, null,
                    item.catalogItemId());
            if (p.quantity() == null) {
                var bySurface = sameSurfaceQuantity(items, surfaces, n - 1);
                p = p.withSuggestion(bySurface != null ? bySurface : sameUnitQuantity(items, item, unit));
            }
            if (p.complete()) {
                lines.add(p.toItem());
                lineWords.add(words);
            } else {
                pending.add(p);
                questions.add(p.question());
                if (words != null) pendingWords.put(p.key(), words);
            }
        }
        return new Priced(lines, questions, pending, approximate, lineWords, pendingWords);
    }

    /**
     * The one quantity he said in {@code unit} for another position — «демонтаж плитки 14 м², монтаж нової» says 14
     * once for both; the model does not always carry it over. Only a single distinct number counts (two areas = no
     * guess); it pre-fills the question, never a line.
     */
    /**
     * The one quantity said for another position on the SAME surface — «штукатурка стін 25 квадратів, фарбування стін»
     * → 25 for the painting, even when the estimate holds other m² figures (the apron's 1,8).
     */
    static Map.Entry<BigDecimal, String> sameSurfaceQuantity(List<DictationItem> items, List<String> surfaces, int asked) {
        String surface = asked < surfaces.size() ? surfaces.get(asked) : null;
        if (surface == null) return null;
        Map<BigDecimal, String> said = new java.util.LinkedHashMap<>();
        for (int j = 0; j < items.size(); j++) {
            if (j == asked || !surface.equals(surfaces.get(j)) || positive(items.get(j).quantity()) == null) continue;
            said.putIfAbsent(items.get(j).quantity().stripTrailingZeros(), items.get(j).name());
        }
        return said.size() == 1 ? said.entrySet().iterator().next() : null;
    }

    static Map.Entry<BigDecimal, String> sameUnitQuantity(List<DictationItem> items, DictationItem asked, Unit unit) {
        Map<BigDecimal, String> said = new java.util.LinkedHashMap<>();
        for (DictationItem other : items) {
            if (other == asked || positive(other.quantity()) == null) continue;
            if ((other.unit() != null ? other.unit() : Unit.PIECE) != unit) continue;
            said.putIfAbsent(other.quantity().stripTrailingZeros(), other.name());
        }
        return said.size() == 1 && unit != Unit.PIECE ? said.entrySet().iterator().next() : null;
    }

    /**
     * A position still missing its quantity or its price. A line from the measurements (iteration-assistant-3) also
     * keeps its {@code room}, his catalog row and the measured elements; {@code via} = where {@code suggested} came
     * from when it is not another position (MARKUP = his «Розмітка на фото»).
     */
    /**
     * {@code rowId} — his catalog row a told position was matched to (null = not in his catalog); {@code unpricedRow} —
     * the row of his catalog he picked for it that has no price (review 1, 2026-12-24): his answer may fill that row.
     */
    record Pending(String key, String name, ItemType type, String category, Unit unit, BigDecimal quantity,
                   BigDecimal price, BigDecimal suggested, String suggestedFrom, String room, UUID catalogItemId,
                   List<UUID> refs, String via, UUID rowId, UUID unpricedRow) {
        Pending(String key, String name, ItemType type, String category, Unit unit, BigDecimal quantity,
                BigDecimal price, BigDecimal suggested, String suggestedFrom, String room, UUID catalogItemId,
                List<UUID> refs, String via) {
            this(key, name, type, category, unit, quantity, price, suggested, suggestedFrom, room, catalogItemId, refs, via,
                    null, null);
        }

        Pending(String key, String name, ItemType type, String category, Unit unit, BigDecimal quantity,
                BigDecimal price, BigDecimal suggested, String suggestedFrom, String room, UUID catalogItemId,
                List<UUID> refs, String via, UUID rowId) {
            this(key, name, type, category, unit, quantity, price, suggested, suggestedFrom, room, catalogItemId, refs, via,
                    rowId, null);
        }

        /** Not a row of his catalog: its price may be remembered there («Запам'ятати ціну в каталозі»). */
        boolean outsideCatalog() {
            return rowId == null && catalogItemId == null;
        }

        /** «Запам'ятати ціну в каталозі» is offered: a work his catalog lacks, or a row of it he picked with no price. */
        boolean offersRemember() {
            return outsideCatalog() || unpricedRow != null;
        }

        boolean complete() {
            return quantity != null && price != null;
        }

        /** Made from the measurements: it goes in through {@code appendMeasured}, keeping its room and row. */
        boolean measured() {
            return room != null || catalogItemId != null || (refs != null && !refs.isEmpty());
        }

        AssistantView.Question question() {
            return quantity == null
                    ? new AssistantView.Question(key, "QUANTITY", name, unit.name(), suggested, suggestedFrom, via, false)
                    : new AssistantView.Question(key, "PRICE", name, unit.name(), null, null, null, offersRemember());
        }

        Pending withQuantity(BigDecimal q) {
            // A number he typed is his: it no longer follows the measured elements.
            return new Pending(key, name, type, category, unit, q, price, suggested, suggestedFrom, room, catalogItemId,
                    quantity == null ? null : refs, via, rowId, unpricedRow);
        }

        Pending withPrice(BigDecimal p) {
            return new Pending(key, name, type, category, unit, quantity, p, suggested, suggestedFrom, room, catalogItemId,
                    refs, via, rowId, unpricedRow);
        }

        Pending withSuggestion(Map.Entry<BigDecimal, String> s) {
            return s == null ? this : new Pending(key, name, type, category, unit, quantity, price, s.getKey(), s.getValue(),
                    room, catalogItemId, refs, via, rowId, unpricedRow);
        }

        ImportItem toItem() {
            return new ImportItem(type, name, category, unit, quantity, price);
        }

        EstimateService.MeasuredLine toMeasured() {
            return new EstimateService.MeasuredLine(catalogItemId, name, category, unit, quantity, price,
                    refs == null ? List.of() : refs, room, type);
        }
    }

    /** What was priced and where it would go — kept while he chooses the object (no model call again). */
    /** {@code words} — his heard words per line, same order (null on a run priced before V252). */
    record Build(List<ImportItem> lines, String objectName, String address, List<String> words) {}

    /**
     * What rides in {@code assistant_session.questions}. {@code choices} + {@code build} — what was heard names one
     * of his objects and he has not said which yet.
     */
    record Extras(List<AssistantView.Question> questions, List<Pending> pending, List<String> approximate,
                  boolean heardNothing, List<String> assumed, BigDecimal floorArea, List<AssistantView.Choice> choices,
                  Build build) {
        Extras {
            assumed = assumed == null ? List.of() : assumed;
            choices = choices == null ? List.of() : choices;
        }

        Extras(List<AssistantView.Question> questions, List<Pending> pending, List<String> approximate,
               boolean heardNothing, List<String> assumed, BigDecimal floorArea) {
            this(questions, pending, approximate, heardNothing, assumed, floorArea, List.of(), null);
        }

        Extras withChoices(List<AssistantView.Choice> c) {
            return new Extras(questions, pending, approximate, heardNothing, assumed, floorArea, c, build);
        }

        /** Placed in an estimate: nothing left to choose or to place. */
        Extras placed() {
            return new Extras(questions, pending, approximate, heardNothing, assumed, floorArea, List.of(), null);
        }
    }

    // ---- reading ------------------------------------------------------------------------------------------

    private record Row(UUID id, UUID ownerId, UUID projectId, UUID estimateId, String step, String heardText, boolean waitingEmail,
                       Extras extras, Instant startedAt, Instant sentAt, String sentAs, String source, boolean busy,
                       boolean sample, int skipped, String undo) {}

    private Row row(UUID ownerId, UUID id) {
        List<Row> rows = jdbc.query("""
                SELECT id, owner_id, project_id, estimate_id, step, heard_text, waiting_email, questions::text AS q,
                       started_at, sent_at, sent_as, source, coalesce(claimed_until > now(), false) AS busy,
                       sample, skipped_questions, undo::text AS undo
                FROM assistant_session WHERE id = ? AND owner_id = ?
                """, (rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getObject("owner_id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getObject("estimate_id", UUID.class), rs.getString("step"), rs.getString("heard_text"),
                rs.getBoolean("waiting_email"), extras(rs.getString("q")), rs.getTimestamp("started_at").toInstant(),
                instant(rs.getTimestamp("sent_at")), rs.getString("sent_as"), rs.getString("source"),
                rs.getBoolean("busy"), rs.getBoolean("sample"), rs.getInt("skipped_questions"), rs.getString("undo")),
                id, ownerId);
        if (rows.isEmpty()) throw new ResourceNotFoundException("Assistant run not found");
        return rows.get(0);
    }

    /** «Перевірка» reads the hints as the estimate is now; a hint that cannot be refreshed is shown as stored. */
    private AssistantView.SecondEye checkedHints(Row row) {
        try {
            refreshHints(row);
        } catch (ResourceNotFoundException e) {
            // the estimate is gone: show what was stored
        }
        return secondEye.hints(row.ownerId(), row.id());
    }

    private AssistantView view(Row row) {
        String projectName = null;
        if (row.projectId() != null) {
            try {
                projectName = projects.get(row.projectId(), row.ownerId()).name();
            } catch (ResourceNotFoundException e) {
                projectName = null;
            }
        }
        BigDecimal works = null;
        BigDecimal materials = null;
        int positions = 0;
        List<AssistantView.Section> sections = List.of();
        List<AssistantView.Line> lines = List.of();
        List<String> approximate = row.extras().approximate();
        List<String> assumed = row.extras().assumed();
        if (row.estimateId() != null) {
            try {
                EstimateResponse estimate = estimates.get(row.estimateId(), row.ownerId());
                works = estimate.worksSubtotal();
                materials = estimate.materialsSubtotal();
                positions = estimate.items().size();
                sections = sections(estimate);
                lines = lines(estimate);
                approximate = stillApproximate(row.ownerId(), approximate, estimate.items(), row.extras().pending());
                assumed = stillThere(assumed, estimate.items(), row.extras().pending());
            } catch (ResourceNotFoundException e) {
                // The estimate was deleted meanwhile: the run shows what is left.
            }
        }
        Long seconds = row.sentAt() == null ? null : Math.max(0, row.sentAt().getEpochSecond() - row.startedAt().getEpochSecond());
        return new AssistantView(row.id(), row.step(), row.waitingEmail(), row.extras().heardNothing(), row.projectId(),
                projectName, row.estimateId(), works, materials, positions, sections, approximate,
                row.extras().questions(), row.startedAt(), row.sentAt(), row.sentAs(), seconds,
                "CHECK".equals(row.step()) ? checkedHints(row) : null, assumed,
                lines, row.source(), row.extras().choices(), row.busy(), row.sample(),
                row.estimateId() == null ? BigDecimal.ZERO : addedByCheck(row.id(), row.estimateId()), taught(row),
                teachable(row.id(), lines));
    }

    /**
     * «≈» and «орієнтовна ринкова ціна» only for what is still there and still at the market figure (review 3): a line
     * replaced by his own row is no longer approximate, «Скасувати» brings it back.
     */
    private List<String> stillApproximate(UUID ownerId, List<String> names, List<EstimateItemResponse> items,
                                          List<Pending> pending) {
        List<String> out = new ArrayList<>();
        for (String name : names) {
            boolean still = false;
            for (EstimateItemResponse i : items) {
                if (name.equals(i.name()) && i.unit() != null && i.unitPrice() != null && sameAsMarket(ownerId, name, i.unit(), i.unitPrice())) {
                    still = true;
                }
            }
            for (Pending p : pending) {
                if (name.equals(p.name()) && p.price() != null && sameAsMarket(ownerId, name, p.unit(), p.price())) still = true;
            }
            if (still) out.add(name);
        }
        return out;
    }

    private boolean sameAsMarket(UUID ownerId, String name, Unit unit, BigDecimal price) {
        return priceHints.hint(ownerId, name, unit).map(h -> positive(h.price()))
                .map(market -> market.compareTo(price) == 0).orElse(false);
    }

    /** «Не сказали, яка — взяв …» only for a row still in the estimate or still asked. */
    static List<String> stillThere(List<String> names, List<EstimateItemResponse> items, List<Pending> pending) {
        return names.stream().filter(n -> items.stream().anyMatch(i -> n.equals(i.name()))
                || pending.stream().anyMatch(p -> n.equals(p.name()))).toList();
    }

    /**
     * «Ви додали забуте: +N ₴» (2026-12-24): the accepted FORGOT hints by their line as it is now, the accepted CHEAP
     * ones by what «Так» raised — only while the line is still in the estimate.
     */
    BigDecimal addedByCheck(UUID sessionId, UUID estimateId) {
        BigDecimal sum = jdbc.queryForObject("""
                SELECT coalesce(sum(CASE WHEN h.kind = 'FORGOT' THEN i.line_total ELSE h.amount END), 0)
                FROM assistant_hint h
                JOIN estimate_items i ON i.estimate_id = ?
                     AND i.id = CASE WHEN h.kind = 'FORGOT' THEN h.item_id ELSE CAST(h.payload ->> 'itemId' AS uuid) END
                WHERE h.session_id = ? AND h.state = 'ACCEPTED' AND h.kind IN ('FORGOT', 'CHEAP')
                """, BigDecimal.class, estimateId, sessionId);
        return sum == null || sum.signum() <= 0 ? BigDecimal.ZERO : sum.setScale(2, RoundingMode.HALF_UP);
    }

    /** A line of the run that has his heard words — the only kind a correction can teach from. */
    private boolean teachable(UUID sessionId, List<AssistantView.Line> lines) {
        if (lines.isEmpty()) return false;
        Map<String, String> words = memory.words(sessionId);
        return lines.stream().anyMatch(l -> words.containsKey(l.itemId().toString()));
    }

    private AssistantView.Taught taught(Row row) {
        if (row.undo() == null) return null;
        Undo u = objectMapper.readValue(row.undo(), Undo.class);
        return new AssistantView.Taught(u.taught() ? u.words() : null, u.name());
    }

    /**
     * «Ціна» corrects a heard quantity right on its row («14» was «41») — through the estimate's own door, so the
     * estimate stays the one place a figure lives. Before «Клієнту» only; a line of another estimate is not found.
     */
    public AssistantView setQuantity(UUID ownerId, UUID id, UUID itemId, BigDecimal quantity) {
        Row row = row(ownerId, id);
        if (row.estimateId() == null || !("PRICE".equals(row.step()) || "CHECK".equals(row.step()))) {
            throw new ResourceNotFoundException("Nothing to correct here");
        }
        EstimateItemResponse item = estimates.get(row.estimateId(), ownerId).items().stream()
                .filter(i -> i.id().equals(itemId)).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Line not found"));
        estimates.updateItem(row.estimateId(), item.id(), new EstimateItemRequest(item.type(), item.name(), item.category(),
                item.unit(), quantity, item.unitPrice(), item.sortOrder(), item.measurementRefs(), true,
                item.percentBaseKind(), item.percentBaseItemId(), item.note(), item.noteVisible(),
                item.percentBaseItemIds(), item.room()), ownerId);
        jdbc.update("UPDATE assistant_session SET updated_at = now() WHERE id = ?", id);
        return view(row(ownerId, id));
    }

    /** The work lines, each under the section {@link #sections} puts it in. */
    static List<AssistantView.Line> lines(EstimateResponse estimate) {
        List<AssistantView.Line> out = new ArrayList<>();
        for (EstimateItemResponse item : estimate.items()) {
            if (item.type() != ItemType.WORK || item.lineTotal() == null) continue;
            out.add(new AssistantView.Line(item.id(), sectionOf(item), item.name(), item.quantity(),
                    item.unit() == null ? null : item.unit().name(), item.unitPrice(), item.lineTotal()));
        }
        return out;
    }

    private static String sectionOf(EstimateItemResponse item) {
        return item.category() == null || item.category().isBlank() ? "Роботи" : ClientSafeName.of(item.category().trim());
    }

    /**
     * What the client's message lists: the works themselves while there are few of them («• Демонтаж плитки — 3 500 ₴»
     * — a section name like «Підготовчі роботи» told the client nothing about what he pays for); a long estimate by
     * section, so the message stays a message.
     */
    static List<AssistantView.Section> forClient(EstimateResponse estimate) {
        List<AssistantView.Section> sections = sections(estimate);
        long workCount = estimate.items().stream().filter(i -> i.type() == ItemType.WORK && i.lineTotal() != null).count();
        if (workCount > CLIENT_LINES) return sections;
        List<AssistantView.Section> works = new ArrayList<>();
        for (EstimateItemResponse item : estimate.items()) {
            if (item.type() != ItemType.WORK || item.lineTotal() == null) continue;
            works.add(new AssistantView.Section(ClientSafeName.of(item.name().trim()), item.lineTotal()));
        }
        return works.isEmpty() ? sections : works;
    }

    /** Works by section, in the estimate's own order; a line with no section goes under «Роботи». */
    static List<AssistantView.Section> sections(EstimateResponse estimate) {
        Map<String, BigDecimal> bySection = new LinkedHashMap<>();
        for (EstimateItemResponse item : estimate.items()) {
            if (item.type() != ItemType.WORK || item.lineTotal() == null) continue;
            bySection.merge(sectionOf(item), item.lineTotal(), BigDecimal::add);
        }
        List<AssistantView.Section> out = new ArrayList<>();
        bySection.forEach((k, v) -> out.add(new AssistantView.Section(k, v)));
        return out;
    }

    private static String objectName(AssistantExtractor.Heard heard) {
        if (heard.objectName() != null) return clip(heard.objectName());
        if (heard.address() != null) return clip(heard.address());
        return "Обʼєкт від " + LocalDate.now(com.majstr.backend.config.LocalizationConfig.ZONE).format(DAY);
    }

    private static String clip(String s) {
        return s.length() <= 255 ? s : s.substring(0, 255);
    }

    private static BigDecimal positive(BigDecimal v) {
        return v != null && v.signum() > 0 ? v : null;
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private String json(Extras extras) {
        return objectMapper.writeValueAsString(extras);
    }

    private Extras extras(String json) {
        if (json == null) return new Extras(List.of(), List.of(), List.of(), false, List.of(), null);
        return objectMapper.readValue(json, Extras.class);
    }
}
