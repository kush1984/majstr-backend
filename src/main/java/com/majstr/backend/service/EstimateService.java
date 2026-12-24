package com.majstr.backend.service;

import com.majstr.backend.dto.AddCatalogItemsBatchRequest;
import com.majstr.backend.dto.CrewMarginResponse;
import com.majstr.backend.dto.EstimateCreateRequest;
import com.majstr.backend.dto.EstimateDuplicateRequest;
import com.majstr.backend.dto.EstimateItemFromCatalogRequest;
import com.majstr.backend.dto.EstimateItemRequest;
import com.majstr.backend.dto.EstimateItemResponse;
import com.majstr.backend.dto.EstimateItemsOrderRequest;
import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.dto.EstimateSummary;
import com.majstr.backend.dto.EstimateUpdateRequest;
import com.lowagie.text.DocumentException;
import com.majstr.backend.config.LocalizationConfig;
import com.majstr.backend.entity.PhotoMarkup;
import com.majstr.backend.entity.CatalogItem;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.MeasurementRefs;
import com.majstr.backend.entity.PdfRender;
import com.majstr.backend.entity.PercentBaseKind;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.service.measurement.MeasurementService;
import com.majstr.backend.exception.EstimateSignedException;
import com.majstr.backend.exception.InvalidEstimateStatusException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.entity.EstimateKind;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.exception.WorkActConflictException;
import com.majstr.backend.feature.Feature;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.feature.LimitService;
import com.majstr.backend.feature.ObjectWriteGuard;
import com.majstr.backend.repository.SignedDocumentRepository;
import com.majstr.backend.repository.CatalogItemRepository;
import com.majstr.backend.repository.EstimateItemManualCloseRepository;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.PhotoMarkupRepository;
import com.majstr.backend.repository.ProjectPhotoRepository;
import com.majstr.backend.repository.ShoppingListItemRepository;
import com.majstr.backend.repository.WorkActItemRepository;
import com.majstr.backend.repository.WorkActRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.storage.StorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class EstimateService {

    /** Money is rounded to two decimal places (kopiykas) using HALF_UP. */
    static final int MONEY_SCALE = 2;
    /** Quantity keeps three decimals (matches the estimate_items column scale). */
    static final int QUANTITY_SCALE = 3;
    static final RoundingMode MONEY_ROUNDING = RoundingMode.HALF_UP;

    /** Mirrors the PWA's {@code estimateName()} default EXACTLY (day + genitive month, e.g.
     *  «6 липня», no year) — a frozen provenance label must read identically to what the master
     *  already sees for that estimate in the list, or the source becomes unrecognizable. Ukrainian
     *  "MMMM" in java.time's CLDR data is the format-context (genitive) form, not stand-alone. */
    private static final DateTimeFormatter DEFAULT_ESTIMATE_NAME_DATE =
            DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("uk"));

    private final EstimateRepository estimateRepository;
    private final EstimateItemRepository itemRepository;
    private final WorkActItemRepository workActItemRepository;
    private final EstimateItemManualCloseRepository manualCloseRepository;
    private final WorkActRepository workActRepository;
    private final ReopenGuard reopenGuard;
    private final ProjectService projectService;
    private final ProjectRepository projectRepository;
    private final CatalogService catalogService;
    private final CatalogItemRepository catalogItemRepository;
    private final EstimatePdfService pdfService;
    private final SignedDocumentService signedDocuments;
    private final SignedDocumentRepository signedDocumentRepository;
    private final StorageCleanup storageCleanup;
    private final LimitService limitService;
    private final ObjectWriteGuard objectWriteGuard;
    /** The crew margin is PRO-tier like the economy panel it mirrors (review B-75). */
    private final FeatureGuard featureGuard;
    private final MeasurementService measurementService;
    private final ProjectPhotoRepository photoRepository;
    private final PhotoMarkupRepository photoMarkupRepository;
    private final StorageService storage;
    /** Only for the detach in {@link #delete} — bulk queries, never a call into
     *  {@code ShoppingListService}: {@code ProjectService} has to take that route anyway (calling
     *  the service there would close a dependency cycle), and both delete paths must behave the
     *  same way. */
    private final ShoppingListItemRepository shoppingListItemRepository;
    /** The calculator's own answers, carried into a duplicate (V142). Safe to depend on: it holds
     *  repositories only, which is also why the ownership check for its endpoint lives in
     *  {@code MaterialCalculatorService} and not there. */
    private final MaterialParamService materialParamService;
    private final TileLayoutService tileLayoutService;
    private final HeavyWork heavyWork;
    private final PlatformTransactionManager transactionManager;
    private final PdfRenderLog pdfRenderLog;

    // ---- estimates ---------------------------------------------------------

    @Transactional
    public EstimateResponse createForProject(UUID projectId, EstimateCreateRequest req, UUID ownerId) {
        return createForProject(projectId, req, ownerId, null);
    }

    /**
     * Create an estimate, optionally with a CLIENT-PROVIDED id (offline authoring). The id makes it
     * idempotent — a replayed offline create returns the existing estimate (no duplicate, no second
     * hit on the FREE cap or the churn counter); a foreign id (another project) is rejected. The
     * idempotency check runs BEFORE the limit check.
     */
    @Transactional
    public EstimateResponse createForProject(UUID projectId, EstimateCreateRequest req, UUID ownerId, UUID requestedId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        if (requestedId != null) {
            var existing = estimateRepository.findById(requestedId);
            if (existing.isPresent()) {
                Estimate e = existing.get();
                if (!e.getProject().getId().equals(projectId)) {
                    throw new AccessDeniedException("Estimate belongs to a different project");
                }
                return toResponse(e, itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(e.getId()));
            }
        }
        // FREE caps estimates per project (closes the unlimited-drafts hole).
        limitService.requireCanAddEstimate(ownerId, projectId);
        Estimate estimate = Estimate.builder()
                .id(requestedId)
                .project(project)
                .name(normalize(req.name()))
                .validUntil(req.validUntil())
                .notes(normalize(req.notes()))
                .build();
        Estimate saved = estimateRepository.save(estimate);
        projectRepository.incrementEstimatesCreated(projectId); // lifetime churn counter
        return toResponse(saved, List.of());
    }

    /**
     * Creates an estimate on an object from an LLM-extracted import (Excel/photo).
     * Respects the FREE per-project estimate cap and ownership like a normal create,
     * bumps the lifetime churn counter, and persists the extracted items in order.
     * A detected deposit is handled by the caller as a {@code payment_receipt} — see
     * {@code EstimateImportService.commit}. The caller has already gated the feature.
     */
    @Transactional
    public EstimateResponse createFromImport(UUID projectId, ImportEstimateData data, UUID ownerId) {
        return createFromImport(projectId, data, ownerId, false);
    }

    /**
     * {@link #createFromImport(UUID, ImportEstimateData, UUID)} onto an object this same commit has just
     * made for it («Перенести в Majstr», V201): such an object is read-only on FREE
     * ({@code ObjectWriteGuard}), but must still receive the estimate it was created to hold. The
     * per-object estimate cap applies as always.
     */
    @Transactional
    public EstimateResponse createFromImportIntoNewObject(UUID projectId, ImportEstimateData data, UUID ownerId) {
        return createFromImport(projectId, data, ownerId, true);
    }

    private EstimateResponse createFromImport(UUID projectId, ImportEstimateData data, UUID ownerId,
                                              boolean objectJustMade) {
        Project project = projectService.loadOwned(projectId, ownerId);
        if (objectJustMade) {
            limitService.requireEstimateRoom(ownerId, projectId);
        } else {
            limitService.requireCanAddEstimate(ownerId, projectId);
        }
        Estimate estimate = Estimate.builder()
                .project(project)
                .name(normalize(data.name()))
                .build();
        Estimate saved = estimateRepository.save(estimate);
        projectRepository.incrementEstimatesCreated(projectId); // lifetime churn counter

        List<EstimateItem> items = new ArrayList<>();
        int sortOrder = 0;
        for (ImportEstimateData.ImportItem in : data.items()) {
            items.add(EstimateItem.builder()
                    .estimate(saved)
                    .type(in.type())
                    .name(in.name().trim())
                    .category(CatalogService.normalizeCategory(in.category()))
                    .unit(in.unit())
                    .quantity(in.quantity().setScale(QUANTITY_SCALE, MONEY_ROUNDING))
                    .unitPrice(in.unitPrice().setScale(MONEY_SCALE, MONEY_ROUNDING))
                    .sortOrder(sortOrder++)
                    .build());
        }
        fileTypedLines(items, List.of(), project.getOwner());
        itemRepository.saveAll(items);
        return recalculatedResponse(saved);
    }

    /**
     * Folds several of the object's estimates into one new DRAFT estimate. Every line
     * item from the picked estimates is copied in order (works + materials) — a plain
     * concat, no dedup: the master tidies quantities in the editor, and we never guess
     * which price to keep when the same material cost differently across sources. The
     * copies are independent (measurement selection is NOT carried over). Ownership is
     * checked on the target project and on each source estimate; the FREE per-project
     * estimate cap applies like any create.
     */
    /**
     * Copy an estimate, marking the chosen lines up — the foreman's two-price workflow.
     *
     * <p>A бригадир quotes his crew one price and the client another, and keeps the difference.
     * Until now that meant typing the estimate twice and an object economy with no way to tell
     * which figure was his: counting both said he earned his crew's wages as well as his margin.</p>
     *
     * <p><b>What actually keeps the money honest is the flag flip below</b>: the SOURCE stops
     * counting in the economy here, so «За договором» carries the client's copy only. This is the
     * one automatic edit to another estimate in the whole service, so it is stated rather than
     * buried: the master can switch it back on the estimate list if his object really works the
     * other way. (The old sentence here said the foreman then logs crew pay in the object's expense
     * journal — that convention is RETIRED: no screen ever let him, and the journal itself is gone
     * from the object. See the crew-margin iteration.)</p>
     *
     * <p><b>{@code sourceUnitPrice} is what «Твоя націнка» is computed from</b> (crew-margin
     * iteration; recorded since V85 and read by nothing until then). Every copied line keeps what it
     * cost in the source, deliberately per-line rather than "the markup percent" — the percent stops
     * being true the moment the master marks up only some lines, edits a price afterwards, adds a
     * line the crew is not paid for, or deletes the source, and the per-line figure survives all
     * four. Nothing is subtracted twice, because nothing else subtracts crew cost anywhere: the
     * expense journal never received it.</p>
     *
     * <p>Not copied: the deposit (money already received against the source, not against this copy)
     * and portal visibility (nothing is ever shared by default). Measurement links ARE copied —
     * unlike a consolidation, this is the same object's same lines, so they still resolve.</p>
     */
    @Transactional
    public EstimateResponse duplicate(UUID estimateId, EstimateDuplicateRequest req, UUID ownerId) {
        Estimate source = loadOwned(estimateId, ownerId);
        UUID projectId = source.getProject().getId();
        limitService.requireCanAddEstimate(ownerId, projectId);
        // A SIGNED act has closed lines against this estimate (review fix, same family as the
        // reopen guard): duplicating excludes the SOURCE from the economy right below, which would
        // silently drop those accepted works from «Прийнято актами» — and the copy's lines are new
        // ids with done=0, so the progress picker forgets them and the same work could be acted
        // twice. 409; new positions belong in a NEW estimate, not a re-quote of an acted one.
        requireNotAddendum(source);
        requireNoActs(estimateId, "error.estimate.duplicate-has-acts");

        List<EstimateItem> sourceItems = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId);
        Set<UUID> toMarkUp = req.itemIds() == null
                ? sourceItems.stream().filter(i -> i.getType() == ItemType.WORK)
                        .map(EstimateItem::getId).collect(Collectors.toSet())
                : new HashSet<>(req.itemIds());

        // The request carries an UNSIGNED magnitude + a direction; from here everything runs off the
        // SIGNED percent, so a discount is markup with a minus and no branch of the copy logic below
        // has to know which it is. Stored signed too (the column is a label — nothing computes from
        // it), so the economy hint and the «… −15%» name read the direction straight off it.
        BigDecimal signedPercent = req.discount() ? req.markupPercent().negate() : req.markupPercent();

        Estimate copy = estimateRepository.save(Estimate.builder()
                .project(source.getProject())
                .name(duplicateName(req.name(), source.getName()))
                .validUntil(source.getValidUntil())
                .notes(source.getNotes())
                // Same work at a different price — the level promised to the client is unchanged.
                .qualityNote(source.getQualityNote())
                .duplicatedFromId(source.getId())
                .markupPercent(signedPercent)
                // A markup makes a crew sheet; so does copying one, whatever the sign (B-105).
                .crewPriced(signedPercent.signum() > 0 || source.isCrewPriced())
                .build());
        projectRepository.incrementEstimatesCreated(projectId); // lifetime churn counter

        // discount → factor < 1 (1 − p/100); markup → factor > 1 (1 + p/100). Same multiply either way.
        BigDecimal factor = BigDecimal.ONE.add(signedPercent.movePointLeft(2));
        Map<UUID, EstimateItem> sourceById = sourceItems.stream()
                .collect(Collectors.toMap(EstimateItem::getId, i -> i));
        List<EstimateItem> copies = new ArrayList<>(sourceItems.size());
        for (EstimateItem item : sourceItems) {
            boolean marked = toMarkUp.contains(item.getId());
            // A PERCENT line is marked up on the PERCENT, not on the price — and only when its base
            // is not marked up itself. See markedUpPercent for the whole argument; the short of it
            // is that the markup must land exactly once.
            boolean percent = item.getUnit() == Unit.PERCENT;
            copies.add(EstimateItem.builder()
                    .estimate(copy)
                    .type(item.getType())
                    .name(item.getName())
                    .category(item.getCategory())
                    .room(item.getRoom())
                    .trade(item.getTrade())
                    .description(item.getDescription())
                    .note(item.getNote())
                    .noteVisible(item.isNoteVisible())
                    .noteOwn(item.isNoteOwn())
                    .unit(item.getUnit())
                    .quantity(percent && marked
                            ? markedUpPercent(item, sourceById, toMarkUp, factor)
                            : item.getQuantity())
                    .unitPrice(marked && !percent ? markedUp(item.getUnitPrice(), factor) : item.getUnitPrice())
                    // Recorded on EVERY line, not just the marked-up ones: a line passed through at
                    // cost earns nothing today, and if the master later raises its price by hand
                    // that difference is real margin the economy should see.
                    // On a PERCENT line this records the ORIGINAL PERCENT rather than a price:
                    // that is what the crew's sheet charged, and it is the figure the economy has
                    // to measure the client's sheet against.
                    // A COPY OF A COPY inherits the figure instead of overwriting it (review B-73):
                    // the source's own `source_unit_price` IS the crew's price, and storing the
                    // source's CLIENT price here made B (+20 %) → C (−5 %) show no margin at all,
                    // and B → C (+5 %) report «Бригаді 12 000» for a crew paid 10 000.
                    // …but only from a CREW-PRICED source (review B-105): a discount copy of an
                    // ordinary sheet records the original's CLIENT price there, and a markup copy
                    // of THAT read it as the crew's — «Бригаді 10 000» against a sheet whose real
                    // base was 9 000.
                    .sourceUnitPrice(source.isCrewPriced() && item.getSourceUnitPrice() != null
                            ? item.getSourceUnitPrice()
                            : (percent ? item.getQuantity() : item.getUnitPrice()))
                    .percentBaseKind(item.getPercentBaseKind())
                    .percentBaseItemIds(new ArrayList<>(item.getPercentBaseItemIds()))
                    .baseDetached(item.isBaseDetached())
                    .sourceItemId(item.getId())
                    .sortOrder(item.getSortOrder())
                    .measurementRefs(item.getMeasurementRefs())
                    .quantityManual(item.isQuantityManual())
                    .build());
        }
        itemRepository.saveAll(copies);

        // ⚠️ A percentage line copied verbatim would still point at the PARENT's line. Left that
        // way it measures against an estimate it is not part of — EstimateMath would find no base
        // in its own list, treat the line as detached, and freeze it at nothing. Re-point every
        // base at the copy that came from the same source line.
        //
        // AFTER saveAll, and that ordering is load-bearing: a copy has no id until it is persisted,
        // so building this map first collected null values and Collectors.toMap rejects those. The
        // rows are managed here, so the re-pointing is flushed by dirty checking.
        Map<UUID, UUID> copyBySourceId = copies.stream()
                .filter(c -> c.getSourceItemId() != null && c.getId() != null)
                .collect(Collectors.toMap(EstimateItem::getSourceItemId, EstimateItem::getId));
        for (EstimateItem c : copies) {
            if (!c.getPercentBaseItemIds().isEmpty()) {
                List<UUID> inCopy = new ArrayList<>();
                for (UUID id : c.getPercentBaseItemIds()) {
                    UUID copied = copyBySourceId.get(id);
                    if (copied != null) {
                        inCopy.add(copied);
                    }
                }
                // A base that did not make it into the copy at all — say so rather than silently
                // measuring against less.
                c.setBaseDetached(c.isBaseDetached() || inCopy.size() < c.getPercentBaseItemIds().size());
                c.setPercentBaseItemIds(inCopy);
            }
        }
        // The same walls, so the calculator's own answers come along — re-asking a короб's розгортка
        // on a copy the master made with one tap would be V142's bug one level up. See
        // MaterialParamService#copyToDuplicate for why a consolidation deliberately does NOT.
        materialParamService.copyToDuplicate(estimateId, copy.getId(), copyBySourceId);
        tileLayoutService.copyToDuplicate(estimateId, copy.getId(), copyBySourceId);

        // A SIGNED source is a LIVE DEAL, and it stays one until the copy is signed too (B-63).
        // Uncounting it here read «За договором 0» on a 50 000 job with 20 000 already paid, and
        // the progress picker hides an uncounted estimate, so no act could be written against work
        // that was underway — all because the master priced a renegotiation that may never be
        // agreed. Signing the copy is what supersedes the parent (PublicEstimateService#doSign);
        // an unsigned source is only a draft variant, so there today's behaviour is right.
        if (source.getStatus() != EstimateStatus.SIGNED) {
            source.setCountInEconomy(false);
        }

        return recalculatedResponse(copy);
    }

    /**
     * Apply the markup to one price — at the scale money is STORED at, never at whole hryvnia
     * (review B-47).
     *
     * <p>Rounding to the hryvnia looked tidy on a 850 ₴ position and was a catastrophe on a cheap
     * one bought by the thousand: 0,40 ₴ +20 % came out at <b>0,00</b>, so 2 000 pcs were billed
     * nothing at all, and 1,20 ₴ +15 % came out BELOW its own cost. The error is per LINE and
     * multiplies by the quantity, which is exactly where it is least visible.</p>
     *
     * <p>The floor is the second half: a position that costs money may never come out free. Scale 2
     * alone cannot produce that from a stored price (0,01 ₴ is the smallest there is), but a deep
     * discount copy can, and a 0,00 ₴ line in a signed document is not a rounding error — it is a
     * promise to work for nothing.</p>
     */
    private static BigDecimal markedUp(BigDecimal price, BigDecimal factor) {
        BigDecimal marked = price.multiply(factor).setScale(MONEY_SCALE, MONEY_ROUNDING);
        return price.signum() > 0 && marked.signum() <= 0
                ? BigDecimal.ONE.movePointLeft(MONEY_SCALE)
                : marked;
    }

    /**
     * «Санвузол» → «Санвузол (копія)», so the two are tellable apart in a list of variants.
     *
     * <p><b>The rate used to be in the name, and the name is printed for the CLIENT</b> (review
     * B-74): «Санвузол +20%» on the portal page and in the PDF heading let him divide by 1,2 and
     * read the crew's prices off his own estimate. The direction is still visible to the master —
     * {@code markup_percent} is on the response and the economy hint words it — just not in a
     * string that travels. Existing copies keep their stored name and are stripped on the way out
     * by {@link ClientSafeName}.</p>
     *
     * <p>Only a fallback: the PWA composes the name itself and passes it, so {@code requested} is
     * normally set — see the duplicate-onConfirm note in the editor.</p>
     */
    private static String duplicateName(String requested, String sourceName) {
        String explicit = normalize(requested);
        if (explicit != null) {
            return explicit;
        }
        String base = normalize(sourceName);
        return base == null ? "Кошторис (копія)" : base + " (копія)";
    }

    @Transactional
    public EstimateResponse consolidate(UUID projectId, String name, List<UUID> estimateIds, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        limitService.requireCanAddEstimate(ownerId, projectId);

        Estimate consolidated = estimateRepository.save(Estimate.builder()
                .project(project)
                .name(normalize(name) == null ? "Зведений кошторис" : normalize(name))
                // Everything counts in the economy by default (true) — but the
                // consolidated estimate must NOT, or it would double-count its sources
                // (which stay counted). So this rollup is the one excluded.
                .countInEconomy(false)
                .build());
        projectRepository.incrementEstimatesCreated(projectId); // lifetime churn counter

        List<EstimateItem> copies = new ArrayList<>();
        int sortOrder = 0;
        // Distinct sources, original order. Listing one estimate twice (a double tap in the
        // picker, a retried request) would otherwise copy its items twice and silently
        // inflate the rollup's total. Note this is NOT item-level dedup — merging equal
        // POSITIONS from different estimates stays deliberate plain concat.
        Set<UUID> sourceIds = new LinkedHashSet<>(estimateIds);
        for (UUID sourceId : sourceIds) {
            Estimate source = loadOwned(sourceId, ownerId);
            if (!source.getProject().getId().equals(projectId)) {
                throw new AccessDeniedException("Estimate does not belong to project " + projectId);
            }
            // Each source becomes a ROOM of the rollup (V232): the master consolidates «Кухня»,
            // «Коридор», «Ванна» and the client must still see which line is whose and what each
            // room costs. Client-safe name — a markup copy is called «Кухня +20%».
            String room = normalize(ClientSafeName.of(source.getName()));
            // Sources keep counting (the rollup above is the excluded one instead).
            for (EstimateItem item : itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(sourceId)) {
                copies.add(copyForConsolidation(consolidated, item, room, sortOrder++));
            }
        }
        itemRepository.saveAll(copies);
        // Remember the lineage: the sources keep their receipts, and this is how the rollup offers
        // them for its PDF (all validated above, so store the whole set).
        consolidated.setConsolidationSourceIds(sourceIds);
        return recalculatedResponse(consolidated);
    }

    /**
     * One source line copied into a consolidated rollup.
     *
     * <p>An ordinary line is a plain by-value copy — {@code quantity × unitPrice} recomputes to the
     * same amount. A <b>percentage</b> line cannot stay live: «% від позиції» points at a base line
     * that is not in the rollup, and «% від кошторису» would re-measure the MERGED subtotal (a bigger
     * number than the source's). So it is <b>frozen</b> at the exact amount it contributed in its
     * source — {@code baseDetached} keeps that {@code lineTotal} through every recalculation — and
     * presented as a percent of that source sum (MANUAL, {@code unitPrice} reconstructed from the
     * amount) so it reads «−10 % від 5 000 ₴» rather than «база видалена». The frozen amount is exact;
     * only the reconstructed base is display-rounded.</p>
     */
    private EstimateItem copyForConsolidation(Estimate consolidated, EstimateItem item, String room,
                                              int sortOrder) {
        EstimateItem.EstimateItemBuilder copy = EstimateItem.builder()
                .estimate(consolidated)
                .type(item.getType())
                .name(item.getName())
                .category(item.getCategory())
                // A rollup of rollups keeps the rooms it already had; a line with none takes its
                // source's name.
                .room(item.getRoom() != null ? item.getRoom() : room)
                .trade(item.getTrade())
                .description(item.getDescription())
                .note(item.getNote())
                .noteVisible(item.isNoteVisible())
                .noteOwn(item.isNoteOwn())
                .unit(item.getUnit())
                .quantity(item.getQuantity())
                .unitPrice(item.getUnitPrice())
                .sortOrder(sortOrder);
        if (item.getUnit() == Unit.PERCENT) {
            BigDecimal amount = item.getLineTotal() == null
                    ? BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING)
                    : item.getLineTotal();
            // The label is built from item's ORIGINAL kind/base — read before the copy below
            // overwrites the copy's own kind to MANUAL. item itself (the source) is untouched.
            copy.lineTotal(amount)
                    .baseDetached(true)
                    .percentBaseKind(PercentBaseKind.MANUAL)
                    .unitPrice(reconstructPercentBase(amount, item.getQuantity()))
                    .baseOriginLabel(buildBaseOriginLabel(item));
        }
        return copy.build();
    }

    /** The sum a frozen percentage was OF, from its amount and rate: {@code amount × 100 / percent}
     *  (display only — the money is the stored {@code lineTotal}). Zero rate → zero, no divide. */
    private static BigDecimal reconstructPercentBase(BigDecimal amount, BigDecimal percent) {
        if (percent.signum() == 0) {
            return BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING);
        }
        return amount.multiply(new BigDecimal("100")).divide(percent, MONEY_SCALE, MONEY_ROUNDING);
    }

    /**
     * What a PERCENT line meant before consolidation froze it — «−15% від робіт · кошторис
     * "Квартира — чорнові"» — so the frozen row keeps its provenance instead of reading as a
     * percentage of a number nobody can place. Built from {@code item}'s ORIGINAL kind/base,
     * read before {@link #copyForConsolidation} overwrites the copy's own kind to MANUAL.
     */
    private String buildBaseOriginLabel(EstimateItem item) {
        PercentBaseKind kind = item.getPercentBaseKind();
        // null can only be combined with `default` in a case label (javac: "invalid case label
        // combination"), so a genuinely absent kind is handled before the switch rather than as
        // a case null alongside MANUAL.
        String baseDescription = kind == null ? "суми" : switch (kind) {
            case TOTAL -> item.getType() == ItemType.MATERIAL ? "матеріалів" : "робіт";
            case POSITION -> describePositionBase(item.getPercentBaseItemIds());
            case MANUAL -> "суми";
        };
        BigDecimal percent = item.getQuantity();
        String percentText = (percent.signum() > 0 ? "+" : "") + percent.stripTrailingZeros().toPlainString() + "%";
        return percentText + " від " + baseDescription + " · кошторис «" + sourceEstimateName(item.getEstimate()) + "»";
    }

    /**
     * The name the master already sees for this estimate in his list — the master's own label if
     * set, otherwise the SAME dated default the PWA computes client-side («Кошторис від 6 липня»).
     * Without this, every unnamed source estimate collapsed to the bare word «Кошторис», and two
     * frozen lines from two different unnamed estimates read identically with no way to tell which
     * was which.
     */
    private String sourceEstimateName(Estimate estimate) {
        if (estimate == null) {
            return "Кошторис";
        }
        String name = estimate.getName();
        if (name != null && !name.isBlank()) {
            return name.trim();
        }
        if (estimate.getCreatedAt() == null) {
            return "Кошторис";
        }
        String date = DEFAULT_ESTIMATE_NAME_DATE.format(estimate.getCreatedAt().atZone(LocalizationConfig.ZONE));
        return "Кошторис від " + date;
    }

    private String describePositionBase(List<UUID> baseItemIds) {
        if (baseItemIds.isEmpty()) {
            return "позиції";
        }
        Map<UUID, EstimateItem> found = itemRepository.findAllById(baseItemIds).stream()
                .collect(Collectors.toMap(EstimateItem::getId, i -> i));
        if (!found.keySet().containsAll(baseItemIds)) {
            return "видаленої позиції";
        }
        return baseItemIds.stream().map(id -> "«" + found.get(id).getName() + "»")
                .collect(Collectors.joining(", "));
    }

    @Transactional(readOnly = true)
    public List<EstimateSummary> listForProject(UUID projectId, UUID ownerId) {
        projectService.loadOwned(projectId, ownerId);
        return estimateRepository.findByProjectIdOrderByCreatedAtDesc(projectId).stream()
                // ADDENDUM rollups (auto-created «Додаткові роботи до акта № N», acts iteration) are
                // never shown as a standalone estimate — the master didn't create them, and they'd
                // otherwise appear in the Кошториси tab and the share pickers. They're attributed to
                // the act that spawned them instead.
                .filter(e -> e.getKind() != com.majstr.backend.entity.EstimateKind.ADDENDUM)
                .map(EstimateSummary::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public EstimateResponse get(UUID estimateId, UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        List<EstimateItem> items = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId);
        return toResponse(estimate, items);
    }

    @Transactional
    public EstimateResponse update(UUID estimateId, EstimateUpdateRequest req, UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        requireNotAddendum(estimate);
        requireNotSigned(estimate);
        if (req.status() == EstimateStatus.SIGNED) {
            // Message is a bundle key, resolved by GlobalExceptionHandler.
            throw new InvalidEstimateStatusException("error.estimate.manual-sign");
        }
        // SENT is a fact the server records (mark-sent or our letter), never a field the editor
        // writes: an editor opened before the share carries a stale DRAFT, and taking it unmarked
        // «Надіслано», «Очікує» and the funnel's shared step. The rest of the request still lands.
        if (!(req.status() == EstimateStatus.SENT
                || (estimate.getStatus() == EstimateStatus.SENT && req.status() == EstimateStatus.DRAFT))) {
            estimate.setStatus(req.status());
        }
        // Marking it REJECTED means the client turned the deal down, so it stops being
        // income — clear the flag with the status. The income queries already exclude
        // REJECTED, and leaving the flag set would show a ticked "count in economy" box
        // for an estimate that is not, in fact, counted.
        if (req.status() == EstimateStatus.REJECTED) {
            // Rejecting is an uncount, and an uncount is refused while acts stand on the estimate
            // (B-64) — «клієнт відмовився» cannot erase work he has already accepted.
            requireNoActs(estimateId, "error.estimate.uncount-has-acts");
            estimate.setCountInEconomy(false);
        }
        estimate.setName(normalize(req.name()));
        estimate.setValidUntil(req.validUntil());
        estimate.setNotes(normalize(req.notes()));
        List<EstimateItem> items = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId);
        return toResponse(estimate, items);
    }

    /**
     * Deleting a SIGNED estimate is forbidden — it's legally significant (the
     * client agreed to it and work is underway). To remove or change a signed
     * estimate, {@link #reopen} it first (owner-only), which returns it to DRAFT.
     * DRAFT/SENT delete freely.
     */
    @Transactional
    /**
     * Deletes an estimate. <b>Idempotent</b> — one that is already gone is a no-op, not a 404,
     * so a replayed offline delete isn't reported back to the master as a failure. A SIGNED
     * estimate is still refused (409), and ownership is still enforced, whenever the row exists.
     */
    public void delete(UUID estimateId, UUID ownerId) {
        Estimate estimate = estimateRepository.findById(estimateId).orElse(null);
        if (estimate == null) {
            return;
        }
        if (!estimate.getProject().getOwner().getId().equals(ownerId)) {
            throw new AccessDeniedException("Estimate does not belong to the current user");
        }
        objectWriteGuard.requireWritable(estimate.getProject());
        if (estimate.getStatus() == EstimateStatus.SIGNED) {
            throw new EstimateSignedException();
        }
        requireNotAddendum(estimate);
        // Deleting it takes the act's lines with it (ON DELETE SET NULL), and an id-less line reads
        // as an off-estimate work with no ADDENDUM behind it (B-59).
        requireNoActs(estimateId, "error.estimate.delete-has-acts");
        UUID projectId = estimate.getProject().getId();
        // Detach the shopping rows this estimate produced BEFORE it goes: the FK is ON DELETE SET
        // NULL, Postgres runs a SET NULL as an UPDATE, and a CALCULATOR row without an estimate
        // fails shopping_list_item_calculated_source_check — the master would be told his estimate
        // did not delete. What he bought or corrected by hand stays on his list, as his own row.
        shoppingListItemRepository.deleteUntouchedByEstimate(estimateId);
        shoppingListItemRepository.detachFromEstimate(estimateId);
        // A reopened estimate keeps the snapshots of its earlier signatures; the rows cascade with
        // it, so their stored PDF and logo copy are collected first and go after the commit (B-76).
        List<String> signedBlobs = signedDocumentRepository.findStorageKeysByEstimateId(estimateId);
        estimateRepository.delete(estimate);
        storageCleanup.afterCommit(signedBlobs);
        projectRepository.incrementEstimatesDeleted(projectId); // lifetime churn counter
    }

    /**
     * Reopens a SIGNED estimate for edits — <b>owner only</b> (the public portal
     * has no path to this). The signature is cleared and the status returns to
     * DRAFT, so the contractor can revise items and the client must sign again
     * (transparency: the client re-approves the actual current estimate). The
     * reopen is stamped (reopenedAt/reopenedBy) for audit. The project's own
     * status is left as-is — work already started, it just gets a corrected
     * estimate. Only valid on a SIGNED estimate (else 400).
     */
    @Transactional
    public EstimateResponse reopen(UUID estimateId, UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        objectWriteGuard.requireWritable(estimate.getProject());
        if (estimate.getStatus() != EstimateStatus.SIGNED) {
            throw new InvalidEstimateStatusException("error.estimate.not-signed-reopen");
        }
        // A SIGNED act has closed lines against this estimate (review fix): reopening would drop it
        // from «За договором» (SIGNED-only) while the act's frozen lines keep counting in «Прийнято
        // актами» — and a reopened DRAFT becomes editable and deletable, making the drift permanent.
        // 409, same family as the delete-a-SIGNED-estimate refusal.
        // The same answer the editor and the economy panel already showed (ReopenGuard): an
        // ADDENDUM, a signed act, a sent one, or only drafts the master can delete himself.
        reopenGuard.requireReopenable(estimate);
        applyReopen(estimate, ownerId);
        List<EstimateItem> items = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId);
        return toResponse(estimate, items);
    }

    /**
     * The reopen mechanics shared by the owner-facing {@link #reopen} and the system-triggered
     * supersede path ({@link com.majstr.backend.service.PublicEstimateService#doSign}) — the
     * latter has no owner acting through the UI, so {@code reopenedBy} is left {@code null} rather
     * than attributed to someone who didn't click anything.
     */
    void applyReopen(Estimate estimate, UUID reopenedBy) {
        estimate.setStatus(EstimateStatus.DRAFT);
        // «Закрити позиції» marks were made against the signed quantities (V236); the next signature
        // is a new contract, so they go with this one.
        manualCloseRepository.deleteByEstimate(estimate.getId());
        // The signature's snapshot stays as history (B-76); the estimate just stops being it.
        estimate.setSignedDocumentId(null);
        estimate.setSignedAt(null);
        estimate.setSignerName(null);
        estimate.setSignerPhone(null);
        estimate.setSignerIp(null);
        estimate.setAgreedOffline(false);
        // Not «sent», not «seen» while he edits it: «Клієнт мовчить» and «Надіслано текстом» start over at the next send.
        estimate.setSentAt(null);
        estimateRepository.clearClientMarks(estimate.getId());
        estimate.setReopenedAt(Instant.now());
        estimate.setReopenedBy(reopenedBy);
    }

    /**
     * Toggle whether this estimate counts toward the object's economy (income). Owner-only;
     * works in any status (you can flag a SIGNED deal or un-flag a superseded variant) — EXCEPT
     * on an ADDENDUM rollup (economy review): it is system-created by signing an act, and its
     * being counted is one half of the «Прийнято ⊆ За договором» invariant — the act's frozen
     * lines and re-billed receipts keep counting in «Прийнято» regardless of this flag, so
     * unticking the rollup would push the ratio past 100 %.
     */
    @Transactional
    public EstimateResponse setCountInEconomy(UUID estimateId, boolean value, UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        objectWriteGuard.requireWritable(estimate.getProject());
        if (estimate.getKind() == EstimateKind.ADDENDUM) {
            throw new WorkActConflictException("error.estimate.addendum-locked", "ESTIMATE_ADDENDUM_LOCKED");
        }
        if (!value) {
            // Unticking it takes the estimate out of «За договором» while the act's frozen lines go
            // on counting in «Прийнято актами» (B-64): accepted 20 000 against a contract of 0,
            // with the payments still sitting there. Ticking it back ON is always allowed.
            requireNoActs(estimateId, "error.estimate.uncount-has-acts");
        }
        estimate.setCountInEconomy(value);
        return recalculatedResponse(estimate);
    }

    /**
     * Clears a stale supersede banner without touching anything else — the master has seen the
     * notice and chooses to keep the reopened estimate around, no edit needed to acknowledge it.
     */
    @Transactional
    public EstimateResponse dismissSupersededNotice(UUID estimateId, UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        estimate.setSupersededByEstimateId(null);
        return recalculatedResponse(estimate);
    }

    public byte[] renderPdf(UUID estimateId, UUID ownerId) throws IOException, DocumentException {
        return renderPdf(estimateId, ownerId, List.of());
    }

    /**
     * Owner download, optionally with a chosen set of receipt photos appended as a «ЧЕКИ» section.
     * Only receipts genuinely linked to THIS estimate are embedded — any other id is silently
     * dropped, so a crafted request can never pull a foreign estimate's (or another owner's) photo
     * into the PDF.
     */
    public byte[] renderPdf(UUID estimateId, UUID ownerId, List<UUID> receiptPhotoIds)
            throws IOException, DocumentException {
        PdfRenderLog.Traced<PdfJob> traced = Transactions.read(transactionManager, () -> {
            Estimate estimate = loadOwned(estimateId, ownerId);
            // The master hands the PDF over himself: it needs the name its header and «Підрядник»
            // line print, not a verified email (SendReadiness, share-without-verification).
            SendReadiness.masterSendsItself(estimate.getProject().getOwner());
            return new PdfRenderLog.Traced<>(pdfJob(estimate, pdfImageKeys(estimate, receiptPhotoIds)),
                    PdfRenderLog.Origin.of(estimate.getProject()));
        });
        byte[] pdf = render(traced.job());
        pdfRenderLog.record(traced.origin(), PdfRender.Document.ESTIMATE, PdfRender.Reader.MASTER);
        return pdf;
    }

    /**
     * A PDF for the client, from a link the caller has already resolved inside {@code resolve} —
     * rendered once the transaction has closed, and counted as the client's download (V196).
     */
    public byte[] renderForClient(Supplier<Estimate> resolve) throws IOException, DocumentException {
        PdfRenderLog.Traced<PdfJob> traced = Transactions.read(transactionManager, () -> {
            Estimate estimate = resolve.get();
            return new PdfRenderLog.Traced<>(pdfJob(estimate), PdfRenderLog.Origin.of(estimate.getProject()));
        });
        byte[] pdf = render(traced.job());
        pdfRenderLog.record(traced.origin(), PdfRender.Document.ESTIMATE, PdfRender.Reader.CLIENT);
        return pdf;
    }

    /** What a PDF needs from the database, ready to print once the transaction has closed (B-121). */
    public record PdfJob(EstimatePdfService.PdfModel model, String storedPdfKey, List<String> imageKeys) {}

    /**
     * Used by both authenticated and public flows, inside the caller's transaction. Caller has already
     * validated access (ownership or share-link token). Never includes receipts — those are the
     * master's private records and only ride the owner download.
     */
    public PdfJob pdfJob(Estimate estimate) {
        return pdfJob(estimate, List.of());
    }

    private PdfJob pdfJob(Estimate estimate, List<String> imageKeys) {
        // A signed estimate is printed from what was signed (B-76), stamp included.
        Optional<SignedDocumentService.FrozenEstimate> frozen = signedDocuments.estimate(estimate);
        if (frozen.isPresent()) {
            return new PdfJob(frozen.get().pdfModel(List.of()), frozen.get().pdfKey(), imageKeys);
        }
        Project project = estimate.getProject();
        List<EstimateItem> items = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId());
        return new PdfJob(new EstimatePdfService.PdfModel(
                project.getOwner(),
                project,
                project.getClient(),
                estimate,
                items,
                List.of()
        ).loaded(), null, imageKeys);
    }

    /**
     * Print a job with no transaction open. A signed estimate with nothing added to it is the file the
     * client was sent, so it is served as stored; a render is the fallback for one that has none.
     */
    public byte[] render(PdfJob job) throws IOException, DocumentException {
        if (job.imageKeys().isEmpty()) {
            Optional<byte[]> stored = signedDocuments.readPdf(job.storedPdfKey());
            if (stored.isPresent()) {
                return stored.get();
            }
        }
        return heavyWork.pdf(() -> pdfService.render(job.model().withReceiptImages(readPdfImages(job.imageKeys()))));
    }

    /**
     * Storage keys of the requested photos, in the caller's order, dropping any id that is not a photo
     * of THIS estimate's project (the ownership guarantee — a crafted id can't pull another owner's
     * photo). Accepts both receipts and plain progress photos: a master sometimes saves a receipt as an
     * ordinary photo, and may attach it to the PDF from there.
     */
    private List<String> pdfImageKeys(Estimate estimate, List<UUID> photoIds) {
        if (photoIds == null || photoIds.isEmpty()) {
            return List.of();
        }
        UUID projectId = estimate.getProject().getId();
        List<String> keys = new ArrayList<>();
        for (UUID id : photoIds) {
            // A drawn-on photo goes into the PDF as its composite (V233), as the client sees it.
            photoRepository.findByIdAndProjectId(id, projectId).ifPresent(photo -> keys.add(photoMarkupRepository.findByPhotoId(photo.getId())
                    .map(PhotoMarkup::getCompositeKey).orElse(photo.getStorageKey())));
        }
        return keys;
    }

    /** Bytes of those photos, dropping one whose file is missing, and stopping at the appendix budget. */
    private List<byte[]> readPdfImages(List<String> keys) throws IOException {
        List<byte[]> images = new ArrayList<>();
        long total = 0;
        for (String key : keys) {
            try (InputStream in = storage.open(key).orElse(null)) {
                if (in == null) {
                    continue;
                }
                byte[] bytes = in.readAllBytes();
                total += bytes.length;
                if (total > WorkActPdfService.MAX_PHOTO_APPENDIX_BYTES) {
                    log.warn("Estimate PDF stopped at {} of {} chosen photos: appendix budget reached",
                            images.size(), keys.size());
                    break;
                }
                images.add(bytes);
            }
        }
        return images;
    }

    // ---- items -------------------------------------------------------------

    @Transactional
    public EstimateItemResponse addItem(UUID estimateId, EstimateItemRequest req, UUID ownerId) {
        return addItem(estimateId, req, ownerId, null);
    }

    /**
     * Add a line item, optionally with a CLIENT-PROVIDED id (offline authoring). The id makes the
     * add idempotent: a replayed offline add returns the existing item instead of duplicating. An
     * id that already belongs to a DIFFERENT estimate is rejected (never cross-links).
     */
    @Transactional
    public EstimateItemResponse addItem(UUID estimateId, EstimateItemRequest req, UUID ownerId, UUID requestedId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        if (requestedId != null) {
            var existing = itemRepository.findById(requestedId);
            if (existing.isPresent()) {
                if (!existing.get().getEstimate().getId().equals(estimateId)) {
                    throw new AccessDeniedException("Item belongs to a different estimate");
                }
                return EstimateItemResponse.from(existing.get()); // idempotent replay
            }
        }
        requireNotSigned(estimate);
        Resolved r = resolveQuantity(estimate, req);
        // A typed line that happens to name a real catalog row picks up its trade — same rule as
        // the import paths (CatalogFiling.typedLineTrade). A name that matches nothing stays NULL.
        Trade trade = typedLineTrade(req.name(), req.type(), req.unit(), estimate, null);
        EstimateItem item = EstimateItem.builder()
                .id(requestedId)
                .estimate(estimate)
                .type(req.type())
                .name(req.name().trim())
                .category(CatalogService.normalizeCategory(req.category()))
                .room(normalize(req.room()))
                .trade(trade)
                .unit(req.unit())
                .quantity(r.quantity())
                .unitPrice(req.unitPrice())
                .percentBaseKind(percentKindOf(req))
                .percentBaseItemIds(validBaseItemIds(estimateId, req))
                .measurementRefs(r.refs())
                .quantityManual(r.manual())
                .sortOrder(req.sortOrder() == null ? 0 : req.sortOrder())
                .note(EstimateLineNote.clean(req.note()))
                .noteVisible(req.noteVisible() == null || req.noteVisible())
                .build();
        return savedItemResponse(estimate, item);
    }

    /**
     * Resolves the line's quantity + measurement selection. When the line pulled from
     * measurements (refs present, not hand-edited), the quantity is <b>recomputed on the
     * server</b> from the selected elements — the client's number is never trusted, and
     * each element's unit is checked against the line's. Otherwise the sent quantity stands
     * and the selection is kept as memory (with the manual flag).
     */
    private record Resolved(BigDecimal quantity, String refs, boolean manual) {}

    private Resolved resolveQuantity(Estimate estimate, EstimateItemRequest req) {
        String refs = MeasurementRefs.format(req.measurementRefs());
        boolean hasRefs = req.measurementRefs() != null && !req.measurementRefs().isEmpty();
        if (hasRefs && !req.quantityManual()) {
            BigDecimal quantity = measurementService.sumForRefs(
                    estimate.getProject().getId(), req.measurementRefs(), req.unit());
            return new Resolved(quantity, refs, false);
        }
        return new Resolved(req.quantity(), refs, req.quantityManual());
    }

    @Transactional
    public EstimateItemResponse addItemFromCatalog(UUID estimateId,
                                                   UUID catalogItemId,
                                                   EstimateItemFromCatalogRequest req,
                                                   UUID ownerId) {
        return addItemFromCatalog(estimateId, catalogItemId, req, ownerId, null);
    }

    /**
     * Add a line copied from a catalog position, optionally with a CLIENT-PROVIDED id so the
     * add is idempotent on replay — the offline path.
     *
     * <p>Picking from the catalog is how estimates are actually built, so it has to work on
     * site. It cannot simply be routed through {@link #addItem} offline: that endpoint's
     * validated form requires {@code unitPrice >= 0.01}, while a catalog position may legally
     * cost 0 (V27/V29 relaxed both CHECKs precisely for this), so every 0-price position would
     * queue happily and then be rejected on replay.
     */
    @Transactional
    public EstimateItemResponse addItemFromCatalog(UUID estimateId,
                                                   UUID catalogItemId,
                                                   EstimateItemFromCatalogRequest req,
                                                   UUID ownerId,
                                                   UUID requestedId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        if (requestedId != null) {
            var existing = itemRepository.findById(requestedId);
            if (existing.isPresent()) {
                if (!existing.get().getEstimate().getId().equals(estimateId)) {
                    throw new AccessDeniedException("Item belongs to a different estimate");
                }
                return EstimateItemResponse.from(existing.get()); // idempotent replay
            }
        }
        requireNotSigned(estimate);
        CatalogItem source = catalogService.loadOwned(catalogItemId, ownerId);
        // A «%» position comes in EMPTY — no percentage, no base (owner ruling 2026-11-20): the
        // catalog cannot know what it is a share of, only the estimate can. The master types the
        // percentage and picks «від позиції» / «від суми кошторису»; until then the line is 0 ₴ and
        // the send asks about it. POSITION with no base is that «not chosen yet» state.
        boolean percent = source.getUnit() == Unit.PERCENT;
        // The row's own trade and folder: every trade holds its own rows (V220), so the row the
        // master tapped IS the trade he was working in.
        EstimateItem item = EstimateItem.builder()
                .id(requestedId)
                .estimate(estimate)
                .type(source.getType())
                .name(source.getName())
                .category(source.getCategory())
                .trade(source.getTrade())
                .description(source.getDescription())
                .note(source.getNote())
                .unit(source.getUnit())
                .quantity(percent ? BigDecimal.ZERO : req.quantity())
                .unitPrice(percent ? BigDecimal.ZERO : source.getDefaultPrice())
                .percentBaseKind(percent ? PercentBaseKind.POSITION : null)
                .sortOrder(req.sortOrder() == null ? 0 : req.sortOrder())
                .room(normalize(req.room()))
                .build();
        return savedItemResponse(estimate, item);
    }

    /**
     * Add several catalog items at once (multi-select picker) — one transaction,
     * same copy semantics as {@link #addItemFromCatalog} (price/unit/type/category
     * from each catalog item). A signed estimate is rejected (409) just like the
     * single add. Returns the full updated estimate so the client refreshes once.
     */
    @Transactional
    public EstimateResponse addItemsFromCatalogBatch(UUID estimateId,
                                                     List<AddCatalogItemsBatchRequest.Entry> entries,
                                                     UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        // Idempotency BEFORE the signed check, like every other replayable write: a replay of a
        // batch that already landed must return quietly, not 409 because the client signed the
        // estimate in the meantime.
        List<AddCatalogItemsBatchRequest.Entry> fresh = new ArrayList<>();
        for (AddCatalogItemsBatchRequest.Entry e : entries) {
            if (e.id() != null) {
                var existing = itemRepository.findById(e.id());
                if (existing.isPresent()) {
                    if (!existing.get().getEstimate().getId().equals(estimateId)) {
                        throw new AccessDeniedException("Item belongs to a different estimate");
                    }
                    continue; // already added by an earlier attempt of this same batch
                }
            }
            fresh.add(e);
        }
        if (fresh.isEmpty()) {
            return recalculatedResponse(estimate);
        }
        requireNotSigned(estimate);
        List<EstimateItem> toSave = new ArrayList<>();
        for (AddCatalogItemsBatchRequest.Entry e : fresh) {
            CatalogItem source = catalogService.loadOwned(e.catalogItemId(), ownerId);
            toSave.add(EstimateItem.builder()
                    .id(e.id())
                    .estimate(estimate)
                    .type(source.getType())
                    .name(source.getName())
                    .category(source.getCategory())
                    .trade(source.getTrade())
                    .description(source.getDescription())
                    .note(source.getNote())
                    .unit(source.getUnit())
                    .quantity(source.getUnit() == Unit.PERCENT ? BigDecimal.ZERO : e.quantity())
                    .unitPrice(source.getUnit() == Unit.PERCENT ? BigDecimal.ZERO : source.getDefaultPrice())
                    // Same «%» shape as the single add — the batch used to copy the catalog price in as
                    // a MANUAL base and showed «1 % · 1 000 ₴ — база».
                    .percentBaseKind(source.getUnit() == Unit.PERCENT ? PercentBaseKind.POSITION : null)
                    .sortOrder(e.sortOrder() == null ? 0 : e.sortOrder())
                    .room(normalize(e.room()))
                    .build());
        }
        itemRepository.saveAll(toSave);
        return recalculatedResponse(estimate);
    }

    /**
     * Appends several already-resolved items to an estimate in one transaction — used by
     * the receipt import (lines parsed from a receipt photo, reviewed by the master). New
     * items go after the current last one (sortOrder continues). A signed estimate is
     * rejected (409) like every other item write. No catalog side-effect. Returns the
     * full updated estimate so the client refreshes once with recomputed sums.
     */
    @Transactional
    public EstimateResponse appendItems(UUID estimateId, List<ImportEstimateData.ImportItem> items, UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        requireNotSigned(estimate);
        List<EstimateItem> existing = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId);
        int sortOrder = existing.stream().mapToInt(EstimateItem::getSortOrder).max().orElse(-1) + 1;
        // One catalog scan per append batch; a receipt-import row that names a catalog position
        // gets the trade, a truly ad-hoc receipt line stays NULL. Same rule as `createFromImport`.
        List<EstimateItem> toSave = new ArrayList<>();
        for (ImportEstimateData.ImportItem in : items) {
            toSave.add(EstimateItem.builder()
                    .estimate(estimate)
                    .type(in.type())
                    .name(in.name().trim())
                    .category(CatalogService.normalizeCategory(in.category()))
                    .unit(in.unit())
                    .quantity(in.quantity().setScale(QUANTITY_SCALE, MONEY_ROUNDING))
                    .unitPrice(in.unitPrice().setScale(MONEY_SCALE, MONEY_ROUNDING))
                    .sortOrder(sortOrder++)
                    .build());
        }
        fileTypedLines(toSave, existing, estimate.getProject().getOwner());
        itemRepository.saveAll(toSave);
        return recalculatedResponse(estimate);
    }

    /**
     * One line «Скласти кошторис» made from the measurements (iteration-assistant-3). {@code catalogItemId} = his row
     * it is (its description, note and trade are copied, as at a catalog add); null = a library name he has no row
     * for. {@code refs} = the measured elements whose sum IS the quantity (the server's {@code sumForRefs}, as
     * «Взяти із замірів»); empty = {@code quantity} as given (a count he confirmed).
     */
    /** {@code type} — null = WORK (every line the sketch plans); a line replaced by a MATERIAL row keeps MATERIAL. */
    public record MeasuredLine(UUID catalogItemId, String name, String category, Unit unit, BigDecimal quantity,
                               BigDecimal unitPrice, List<UUID> refs, String room, ItemType type) {
        public MeasuredLine(UUID catalogItemId, String name, String category, Unit unit, BigDecimal quantity,
                            BigDecimal unitPrice, List<UUID> refs, String room) {
            this(catalogItemId, name, category, unit, quantity, unitPrice, refs, room, null);
        }

        ItemType typeOrWork() {
            return type != null ? type : ItemType.WORK;
        }
    }

    /**
     * Appends the lines of «Скласти кошторис» in one transaction, in the given order after the current last line.
     * A signed estimate is refused (409) like every item write.
     */
    @Transactional
    public EstimateResponse appendMeasured(UUID estimateId, List<MeasuredLine> lines, UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        requireNotSigned(estimate);
        List<EstimateItem> existing = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId);
        int sortOrder = existing.stream().mapToInt(EstimateItem::getSortOrder).max().orElse(-1) + 1;
        List<EstimateItem> toSave = new ArrayList<>();
        for (MeasuredLine in : lines) {
            CatalogItem source = in.catalogItemId() == null ? null : catalogService.loadOwned(in.catalogItemId(), ownerId);
            boolean measured = in.refs() != null && !in.refs().isEmpty();
            BigDecimal quantity = measured
                    ? measurementService.sumForRefs(estimate.getProject().getId(), in.refs(), in.unit())
                    : in.quantity();
            toSave.add(EstimateItem.builder()
                    .estimate(estimate)
                    .type(in.typeOrWork())
                    .name(in.name().trim())
                    .category(CatalogService.normalizeCategory(in.category()))
                    .trade(source != null ? source.getTrade() : typedLineTrade(in.name(), in.typeOrWork(), in.unit(), estimate, null))
                    .description(source != null ? source.getDescription() : null)
                    .note(source != null ? source.getNote() : null)
                    .unit(in.unit())
                    .quantity(quantity.setScale(QUANTITY_SCALE, MONEY_ROUNDING))
                    .unitPrice(in.unitPrice().setScale(MONEY_SCALE, MONEY_ROUNDING))
                    .measurementRefs(measured ? MeasurementRefs.format(in.refs()) : null)
                    .quantityManual(false)
                    .room(normalize(in.room()))
                    .sortOrder(sortOrder++)
                    .build());
        }
        itemRepository.saveAll(toSave);
        return recalculatedResponse(estimate);
    }

    /**
     * «Демонтаж плитки 12 м²» from the bot lands in the template's own «к-сть?» row instead of a
     * second «Демонтаж плитки» beside it (owner's test 2026-11-27): the ONE line of that name and unit
     * whose quantity is still zero and not tied to measurements gets the quantity; its price, section and
     * note stay his. Two such rows, or none, is not a guess — empty, and the caller appends.
     */
    @Transactional
    public Optional<EstimateItemResponse> fillEmptyLine(UUID estimateId, String name, Unit unit,
                                                        BigDecimal quantity, UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        requireNotSigned(estimate);
        if (name == null || unit == null || unit == Unit.PERCENT || quantity == null || quantity.signum() <= 0) {
            return Optional.empty();
        }
        List<EstimateItem> items = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId);
        List<EstimateItem> empty = emptyLines(items, name, unit);
        if (empty.size() != 1) {
            return Optional.empty();
        }
        EstimateItem line = empty.get(0);
        line.setQuantity(quantity.setScale(QUANTITY_SCALE, MONEY_ROUNDING));
        line.setQuantityManual(true);
        EstimateMath.recalculate(items);
        return Optional.of(EstimateItemResponse.from(line));
    }

    /**
     * The ONE empty «к-сть?» row of that work, read only: the bot takes its unit and price when the catalog has
     * none, so «демонтаж 12 квадратів» does not wait on «немає ціни в каталозі» while the row beside it is priced.
     * {@code unit} null = any unit, still exactly one row.
     */
    @Transactional(readOnly = true)
    public Optional<EstimateItemResponse> findEmptyLine(UUID estimateId, String name, Unit unit, UUID ownerId) {
        loadOwned(estimateId, ownerId);
        if (name == null || unit == Unit.PERCENT) {
            return Optional.empty();
        }
        List<EstimateItem> empty = emptyLines(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId),
                name, unit);
        return empty.size() == 1 ? Optional.of(EstimateItemResponse.from(empty.get(0))) : Optional.empty();
    }

    /** Rows of that name (and unit, when given) whose quantity is still zero and not tied to measurements. */
    private static List<EstimateItem> emptyLines(List<EstimateItem> items, String name, Unit unit) {
        return items.stream()
                .filter(i -> i.getUnit() != Unit.PERCENT && (unit == null || i.getUnit() == unit))
                .filter(i -> i.getName().trim().equalsIgnoreCase(name.trim()))
                .filter(i -> i.getQuantity().signum() == 0)
                .filter(i -> i.getMeasurementRefs() == null || i.getMeasurementRefs().isBlank()
                        || "[]".equals(i.getMeasurementRefs().trim()))
                .toList();
    }

    /** Undo of {@link #fillEmptyLine}: the row is the template's again, «к-сть?». A line gone already is a no-op. */
    @Transactional
    public void emptyFilledLine(UUID estimateId, UUID itemId, UUID ownerId) {
        requireNotSigned(loadOwned(estimateId, ownerId));
        List<EstimateItem> items = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId);
        items.stream().filter(i -> i.getId().equals(itemId)).findFirst().ifPresent(line -> {
            line.setQuantity(BigDecimal.ZERO.setScale(QUANTITY_SCALE, MONEY_ROUNDING));
            line.setQuantityManual(false);
            EstimateMath.recalculate(items);
        });
    }

    @Transactional
    public EstimateItemResponse updateItem(UUID estimateId,
                                           UUID itemId,
                                           EstimateItemRequest req,
                                           UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        requireNotSigned(estimate);
        EstimateItem item = loadItemInEstimate(estimateId, itemId);
        // The trade is DERIVED from (name, type, unit) — the very key the norm lookup uses — so a
        // rename or a unit change makes the stored one a lie, and the calculator then buys material
        // for the work this line USED to be. Re-derived only when that key actually moves: the
        // lookup is a query, and a line the master merely repriced has nothing to re-derive.
        boolean keyMoved = item.getType() != req.type()
                || item.getUnit() != req.unit()
                || !item.getName().equals(req.name().trim());
        // «%» is not a unit of measure, it is a different ARITHMETIC: `source_unit_price` holds a
        // crew PRICE on an ordinary line and the crew's own PERCENT on a «%» one, and
        // CrewMarginCalculator reads it accordingly. Crossing that boundary leaves a 500 ₴ price
        // being read as 500 % (review B-71). The crew figure for the new shape is unknown, so the
        // line becomes unpriced — which contributes zero margin and is named by `unpricedCount`.
        boolean percentBoundaryCrossed = (item.getUnit() == Unit.PERCENT) != (req.unit() == Unit.PERCENT);
        if (item.getUnit() != req.unit() || !item.getName().equals(req.name().trim())) {
            materialParamService.clearForItem(item.getId()); // another line now (review B-112)
        }
        if (item.getUnit() != req.unit()) {
            // A rename only PAUSES a tile layout (another format in the name); a line that is no longer
            // m² has no tiles to lay at all (V203).
            tileLayoutService.clearForItem(item.getId());
        }
        item.setType(req.type());
        item.setName(req.name().trim());
        item.setCategory(CatalogService.normalizeCategory(req.category()));
        if (req.room() != null) {
            item.setRoom(normalize(req.room())); // absent = stays in its room; blank = out of it
        }
        item.setUnit(req.unit());
        if (percentBoundaryCrossed) {
            item.setSourceUnitPrice(null);
        }
        if (keyMoved) {
            // The trade the master is WORKING IN wins (fix O / review B-41): the line's OWN current
            // trade, whenever he files the new name under it too. Only the trade is re-derived: the
            // category is the master's explicit pick on this request, and overwriting it would move
            // the row out of the folder he just chose.
            item.setTrade(typedLineTrade(item.getName(), item.getType(), item.getUnit(), estimate, item));
        }
        Resolved r = resolveQuantity(estimate, req);
        item.setQuantity(r.quantity());
        item.setUnitPrice(req.unitPrice());
        item.setPercentBaseKind(percentKindOf(req));
        item.setPercentBaseItemIds(validBaseItemIds(estimateId, req));
        // Re-attaching a base is how the master undoes a detach; choosing one again means he wants
        // the live link back, and leaving the flag set would silently keep the amount frozen.
        item.setBaseDetached(item.getPercentBaseKind() == PercentBaseKind.POSITION
                && item.getPercentBaseItemIds().isEmpty());
        item.setMeasurementRefs(r.refs());
        item.setQuantityManual(r.manual());
        if (req.sortOrder() != null) {
            item.setSortOrder(req.sortOrder());
        }
        // Three-valued, like the estimate's own meta: an absent note leaves it alone — an inline price
        // edit, or an older build replaying from its queue, must never wipe the master's comment.
        if (req.note() != null) {
            String note = EstimateLineNote.clean(req.note());
            // Changed here, it is his for this estimate: a later catalog edit leaves it alone (V207).
            if (!Objects.equals(note, item.getNote())) {
                item.setNote(note);
                item.setNoteOwn(true);
            }
            // His comment replaces the library's hint the line came with: to him they are one comment,
            // and clearing it must not bring the hint back (owner's ruling 2026-11-14).
            item.setDescription(null);
        }
        if (req.noteVisible() != null) {
            item.setNoteVisible(req.noteVisible());
        }
        // The edited row is included explicitly for the same reason the added one is: the query
        // need not see pending changes, and an update that answered with a stale amount would be
        // contradicted by the very next read.
        List<EstimateItem> items =
                new ArrayList<>(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId));
        if (items.stream().noneMatch(i -> item.getId() != null && item.getId().equals(i.getId()))) {
            items.add(item);
        }
        EstimateMath.recalculate(items);
        return EstimateItemResponse.from(item);
    }

    /**
     * Apply the arrangement the master dragged into place: {@code sortOrder} becomes the index in the
     * list and the category comes along with each line, so moving a line into another section is one
     * atomic change rather than a reorder plus an edit that could half-apply.
     *
     * <p>Sections are not rows — a section IS the lines sharing a category, ordered by the first of
     * them — so dragging a whole section needs nothing here beyond what dragging a line needs.</p>
     *
     * <p>Two things this is deliberately lenient about, because the caller may be an offline queue
     * replaying an arrangement built minutes or days ago:</p>
     * <ul>
     *   <li>an id that no longer exists is skipped, not a 404 — the line was deleted in the meantime
     *       and failing forever over it would wedge the queue (same reasoning as
     *       {@link #deleteItem});</li>
     *   <li>a line the request does NOT mention is kept and appended after the listed ones, in its
     *       existing relative order. It was almost certainly added on another device after this
     *       arrangement was captured; dropping it, or leaving it with a colliding sortOrder, would
     *       lose or scramble work the master can see on the other screen.</li>
     * </ul>
     */
    @Transactional
    public EstimateResponse reorderItems(UUID estimateId,
                                         EstimateItemsOrderRequest req,
                                         UUID ownerId) {
        Estimate estimate = loadOwned(estimateId, ownerId);
        requireNotSigned(estimate);

        List<EstimateItem> existing = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId);
        Map<UUID, EstimateItem> byId = existing.stream()
                .collect(Collectors.toMap(EstimateItem::getId, i -> i));

        int position = 0;
        Set<UUID> placed = new LinkedHashSet<>();
        for (EstimateItemsOrderRequest.Line line : req.items()) {
            EstimateItem item = byId.get(line.id());
            if (item == null || !placed.add(line.id())) {
                continue;   // gone since the arrangement was captured, or listed twice
            }
            item.setSortOrder(position++);
            item.setCategory(CatalogService.normalizeCategory(line.category()));
            if (line.room() != null) {
                item.setRoom(normalize(line.room())); // absent = stays in its room; blank = out of it
            }
        }
        // Whatever the request never mentioned keeps its relative order, after the rest.
        for (EstimateItem item : existing) {
            if (!placed.contains(item.getId())) {
                item.setSortOrder(position++);
            }
        }
        return recalculatedResponse(estimate);
    }

    @Transactional
    public void deleteItem(UUID estimateId, UUID itemId, UUID ownerId) {
        deleteItems(estimateId, List.of(itemId), ownerId);
    }

    /**
     * Remove several lines at once — one request, one transaction.
     *
     * <p><b>Why not just call the single delete N times.</b> A master who applies «УСІ ПЛИТОЧНІ
     * РОБОТИ» gets 167 positions and keeps perhaps thirty. One-at-a-time that is 130 taps and, on a
     * phone, 130 queued operations each with its own chance of failing on a bad connection —
     * leaving an estimate half-trimmed with no way to tell which half. One operation either
     * happened or did not.</p>
     *
     * <p>Idempotent by construction: ids already gone are simply not found. A replayed offline
     * delete is a no-op, never a 404.</p>
     */
    @Transactional
    public void deleteItems(UUID estimateId, List<UUID> itemIds, UUID ownerId) {
        requireNotSigned(loadOwned(estimateId, ownerId));
        if (itemIds == null || itemIds.isEmpty()) {
            return;
        }
        List<EstimateItem> doomed = itemRepository.findAllById(itemIds).stream()
                .filter(i -> i.getEstimate().getId().equals(estimateId))
                .toList();
        if (doomed.isEmpty()) {
            return;
        }
        cascadeIntoDuplicates(estimateId, doomed.stream().map(EstimateItem::getId).toList());
        detachPercentagesPointingAt(estimateId, doomed.stream().map(EstimateItem::getId).toList());
        itemRepository.deleteAll(doomed);
        EstimateMath.recalculate(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId));
    }

    /**
     * Raise (or lower) the price of several lines in place — «Націнка на вибрані позиції».
     *
     * <p><b>Why this exists beside «Дубль ±%».</b> The duplicate answers a бригадир's two-price
     * workflow: one sheet at the crew's prices, another at the client's. This answers something
     * smaller and far more common — a few positions in THIS estimate are worth more than the
     * catalog says, because the volume is small or the work is at height. The alternative is
     * re-typing each price by hand, and a master with eight such lines quotes the job wrong
     * instead.</p>
     *
     * <p><b>Nothing is recorded.</b> The new price is simply the price — no history column, no
     * flag, nothing a later screen or the client could read as «this one was marked up». That is
     * deliberate: the master is editing his own estimate, and a mark carried by only some price
     * edits would be a half-truth for whoever eventually reads it. In particular this does NOT
     * write {@code sourceUnitPrice} — that column means «what the crew's sheet charged», and giving
     * it a second meaning would poison it for the diff view it exists for.</p>
     *
     * <p><b>PERCENT lines are skipped, and that is correctness rather than policy.</b> A «%» line
     * is a share of a base that is itself in this list; the recalculation at the end already lifts
     * it. Marking it up as well would land the markup twice — the same trap {@code markedUpPercent}
     * exists to avoid on the duplicate path.</p>
     *
     * <p>Nothing cascades into duplicates either, unlike a delete: a copy IS the client's sheet at
     * the client's prices, and the whole point of the parent is that its prices differ.</p>
     *
     * <p><b>Not idempotent, by design.</b> Applying +10 % twice is +21 %. That is the honest
     * reading of a master who picked the same line twice — he is raising it again — and it is why
     * the operation carries the whole list at once rather than one line at a time.</p>
     */
    @Transactional
    public void markItemsUp(UUID estimateId, List<UUID> itemIds,
                            BigDecimal percent, boolean discount, UUID ownerId) {
        requireNotSigned(loadOwned(estimateId, ownerId));
        if (itemIds == null || itemIds.isEmpty() || percent == null || percent.signum() == 0) {
            return;
        }
        // Same unsigned-magnitude-plus-direction shape as the duplicate, and the same multiply:
        // discount → factor < 1 (1 − p/100), markup → factor > 1 (1 + p/100).
        BigDecimal factor = BigDecimal.ONE.add((discount ? percent.negate() : percent).movePointLeft(2));
        // A «%» line is skipped, and that is NOT a silent loss the master can hit (review B-54,
        // which asked for the skip to be reported): `canPickForMarkup` in the editor offers only
        // lines with a real unit — works and materials alike since 2026-11-25 — so the picker
        // cannot put one in this list. A «%» line has no
        // price to raise — its amount follows the base, which the markup has just moved, so it
        // rises on its own; raising the PERCENT too is the duplicate's job (`markedUpPercent`),
        // where the whole sheet is being re-priced at once. Reporting a skip in the response would
        // document a case only a hand-written request can produce, and it would not reach the
        // master offline, where this op is queued.
        List<EstimateItem> picked = itemRepository.findAllById(itemIds).stream()
                .filter(i -> i.getEstimate().getId().equals(estimateId))
                .filter(i -> i.getUnit() != Unit.PERCENT)
                .filter(i -> i.getUnitPrice() != null)
                .toList();
        if (picked.isEmpty()) {
            return;
        }
        for (EstimateItem item : picked) {
            item.setUnitPrice(markedUp(item.getUnitPrice(), factor));
        }
        EstimateMath.recalculate(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId));
    }

    /**
     * A percentage line whose base is being deleted keeps its money and loses its link.
     *
     * <p>The FK is {@code ON DELETE SET NULL}, so the database would quietly leave a percentage
     * pointing at nothing — and the next recalculation would have no base to measure against.
     * Marking it detached here is what turns that into a statement: the last computed amount stays
     * (the master is charging for this work; zeroing it would be data loss dressed up as tidiness),
     * the recalculation leaves it alone, and the row can say «база видалена» so he picks a new one
     * or types a sum.</p>
     */
    private void detachPercentagesPointingAt(UUID estimateId, List<UUID> deletedItemIds) {
        Set<UUID> gone = new HashSet<>(deletedItemIds);
        for (EstimateItem item : itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId)) {
            if (item.getPercentBaseItemIds().stream().anyMatch(gone::contains)) {
                item.setBaseDetached(true);
            }
        }
    }

    /**
     * A line removed from the master-price estimate is removed from its client copies too.
     *
     * <p>One direction only. Trimming happens in the parent — that is where a big template was
     * applied — and a copy that kept the removed positions would silently undo the work and put
     * them back in front of the client. The reverse is deliberately NOT true: the duplicate is the
     * client's sheet, and what the master takes out of it there is a decision about that sheet
     * alone.</p>
     *
     * <p><b>A SIGNED copy is skipped.</b> Its signature certifies an exact set of lines and totals,
     * and that outranks convenience — this is why the cascade lives here and not in a database
     * {@code ON DELETE CASCADE}, which could not know about it. The parent's line still goes; the
     * signed copy keeps its own, its {@code sourceItemId} falls to NULL, and the money is
     * unaffected because the economy reads the price stored on the copy's own line.</p>
     *
     * <p><b>The copy gets the same treatment the parent does</b> (review B-75): its own «%» lines
     * pointing at the twins just removed are detached, and the copy is recalculated. Neither was
     * done, so a SENT copy went on showing «5 % від позиції» measured against a line the client no
     * longer had in front of him, and its totals were whatever the deletion left behind —
     * {@code line_total} is stored, so nothing recomputes it until the next edit of THAT sheet.</p>
     */
    private void cascadeIntoDuplicates(UUID parentEstimateId, List<UUID> deletedItemIds) {
        for (Estimate copy : estimateRepository.findByDuplicatedFromId(parentEstimateId)) {
            if (copy.getStatus() == EstimateStatus.SIGNED) {
                log.info("Estimate {} is signed — its lines are left alone by the parent's deletion",
                        copy.getId());
                continue;
            }
            List<EstimateItem> twins = itemRepository.findByEstimateIdAndSourceItemIdIn(
                    copy.getId(), deletedItemIds);
            if (twins.isEmpty()) {
                continue;
            }
            List<UUID> twinIds = twins.stream().map(EstimateItem::getId).toList();
            touch(copy); // a SENT copy's client must not sign the sheet he saw before this (B-86)
            itemRepository.deleteAll(twins);
            itemRepository.flush(); // the detach below re-reads the copy's lines
            detachPercentagesPointingAt(copy.getId(), twinIds);
            EstimateMath.recalculate(
                    itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(copy.getId()));
        }
    }

    // ---- helpers -----------------------------------------------------------

    /**
     * A signed estimate is immutable: the signature certifies an exact set of
     * items and totals, so any edit would silently invalidate what the client
     * agreed to. Deleting the whole estimate stays allowed — that removes the
     * record instead of corrupting it. To revise the deal, create a new estimate.
     */
    /**
     * An ADDENDUM is not a document the master wrote — it is the rollup «Додаткові роботи до акта
     * № N» that signing an act created, and it exists to keep the act's off-estimate works and
     * re-billed receipts inside «За договором» (B-58). The act's frozen lines go on counting in
     * «Прийнято актами» whatever happens to it, so reopening, duplicating, editing, deleting or
     * sharing it can only break the invariant in one direction: contracted 0, accepted 5 000.
     *
     * <p>Nothing guarded it until now, and the «has signed acts» guard could not: an act line
     * points at the estimate it CLOSES, never at the addendum it FEEDS, so that question always
     * answered «no acts» for a rollup. The addendum reference on the act itself is the other half,
     * asked in {@link #requireNoActs}.</p>
     */
    private static void requireNotAddendum(Estimate estimate) {
        if (estimate.getKind() == EstimateKind.ADDENDUM) {
            throw new WorkActConflictException("error.estimate.addendum-readonly", "ESTIMATE_ADDENDUM_LOCKED");
        }
    }

    /**
     * Refuses while any act that is not REJECTED still stands on this estimate — one holding its
     * lines, or the SIGNED one that created it as its ADDENDUM (B-58/B-59/B-64).
     *
     * <p>The SIGNED half is the old guard: the act's lines are frozen and keep counting, so taking
     * the estimate out of «За договором» leaves «Прийнято актами» standing above a contract of 0.
     * The DRAFT/SENT half is B-59: an open act cannot absorb the estimate LEAVING the economy —
     * a SENT act is already on the client's phone, and the drift lands the second he taps.</p>
     */
    private void requireNoActs(UUID estimateId, String messageKey) {
        if (workActItemRepository.existsLiveActLineForEstimate(estimateId)
                || workActRepository.existsByAddendumEstimateIdAndStatus(estimateId, WorkActStatus.SIGNED)) {
            throw new WorkActConflictException(messageKey, "ESTIMATE_HAS_SIGNED_ACTS");
        }
    }

    private Estimate requireNotSigned(Estimate estimate) {
        // A read-only object (FREE past its first objects) is not his to change — the same door,
        // because every write path already passes through it (iteration-read-only-objects).
        objectWriteGuard.requireWritable(estimate.getProject());
        if (estimate.getStatus() == EstimateStatus.SIGNED) {
            throw new EstimateSignedException();
        }
        // Every write path funnels through here, so this is the one place that catches "the master
        // is now editing this estimate" — which is exactly when a stale supersede banner should stop
        // showing (economy-rework iteration).
        if (estimate.getSupersededByEstimateId() != null) {
            estimate.setSupersededByEstimateId(null);
        }
        touch(estimate);
        return estimate;
    }

    /**
     * Mark the estimate itself modified when its LINES change (B-86). {@code @Version} only moves when
     * the estimate row is written, and a line edit writes the item rows alone — so a client holding
     * the portal page at version 0 signed a sheet the master had since added 5 000 ₴ to, and the
     * portal's version check saw nothing. Dirtying {@code updatedAt} goes through the ordinary
     * optimistic-lock UPDATE; the same reasoning as {@code WorkActService#touch}.
     */
    private static void touch(Estimate estimate) {
        estimate.setUpdatedAt(Instant.now());
    }

    /** Deep review C4: an estimate with no position is not shared, published or signed. */
    public void requireNotEmpty(Estimate estimate) {
        if (estimateRepository.hasNoLines(estimate.getId())) {
            throw emptyEstimate();
        }
    }

    public static WorkActConflictException emptyEstimate() {
        return new WorkActConflictException("error.estimate.empty", "ESTIMATE_EMPTY");
    }

    Estimate loadOwned(UUID estimateId, UUID ownerId) {
        Estimate estimate = estimateRepository.findById(estimateId)
                .orElseThrow(() -> new ResourceNotFoundException("Estimate not found: " + estimateId));
        if (!estimate.getProject().getOwner().getId().equals(ownerId)) {
            throw new AccessDeniedException("Estimate does not belong to the current user");
        }
        return estimate;
    }

    private EstimateItem loadItemInEstimate(UUID estimateId, UUID itemId) {
        EstimateItem item = itemRepository.findById(itemId)
                .orElseThrow(() -> new ResourceNotFoundException("Estimate item not found: " + itemId));
        if (!item.getEstimate().getId().equals(estimateId)) {
            throw new ResourceNotFoundException("Estimate item not found in estimate " + estimateId);
        }
        return item;
    }

    /**
     * Recompute every line, persist the amounts, and answer with the result — the WRITE path.
     *
     * <p>Every mutating method ends here, and nothing else recalculates. That split is the guarantee
     * the percentage feature needed: a read never rewrites anything, so a SIGNED estimate — which no
     * mutating method will touch, {@code requireNotSigned} sees to that — cannot drift behind the
     * client's back. The entities are managed, so the new {@code lineTotal}s are flushed by dirty
     * checking; the client never sends that field and it is never read from a request.</p>
     */
    /**
     * Save one line, recompute the estimate, and answer with that line.
     *
     * <p>The recalculation is not optional even for a single row: adding a line moves the subtotal,
     * and every «% від усього кошторису» line is measured against it. Returning the row without it
     * would hand the client a number the next read contradicts.</p>
     */
    /** Only a PERCENT line has a base; anything else records none, whatever the client sent. */
    private static PercentBaseKind percentKindOf(EstimateItemRequest req) {
        if (req.unit() != Unit.PERCENT) {
            return null;
        }
        return req.percentBaseKind() == null ? PercentBaseKind.MANUAL : req.percentBaseKind();
    }

    /**
     * The named bases, but only those that are ORDINARY lines of THIS estimate, in the order named.
     *
     * <p>This is the entire cycle protection the feature has, and it is enough: a percentage may
     * never point at a percentage, so no chain of them can close on itself. There is no graph to
     * walk and no cycle detection to get wrong. A base that fails the check is dropped rather than
     * rejected — the client filters the picker the same way, so a value arriving here means a stale
     * screen, not an argument worth a 400.</p>
     */
    private List<UUID> validBaseItemIds(UUID estimateId, EstimateItemRequest req) {
        List<UUID> named = req.baseItemIds();
        if (percentKindOf(req) != PercentBaseKind.POSITION || named.isEmpty()) {
            return new ArrayList<>();
        }
        Set<UUID> valid = itemRepository.findAllById(named).stream()
                .filter(base -> base.getEstimate().getId().equals(estimateId))
                .filter(base -> base.getUnit() != Unit.PERCENT)
                .map(EstimateItem::getId)
                .collect(Collectors.toSet());
        return new ArrayList<>(named.stream().filter(valid::contains).toList());
    }

    /**
     * The percent a duplicated «%» line should carry, so the markup lands EXACTLY ONCE.
     *
     * <p>Multiplying the amount is not an option — a percentage has no price to raise — and leaving
     * it alone is a hole in the whole two-price mechanic. Worked example: шафа 5 000 (material),
     * монтаж «20 % від шафи» = 1 000 (work), markup +30 %. Materials are not marked up, so the base
     * stays 5 000; if the percent also stays 20 %, the copy still charges 1 000 and the work the
     * foreman meant to sell dearer sells at cost. The more percentage work an estimate holds, the
     * less of the duplicate mechanic survives.</p>
     *
     * <p>So the rule is about where the markup already landed:</p>
     * <ul>
     *   <li><b>base is a MATERIAL</b> (not marked up) → raise the percent: 20 % × 1,3 = 26 %,
     *       giving 1 300 against the parent's 1 000;</li>
     *   <li><b>base is a WORK that is being marked up</b> → leave the percent; it already applies
     *       to a base that grew, and raising both would mark the line up twice;</li>
     *   <li><b>several bases, some marked up and some not</b> (V221) → the percent that makes the
     *       copy's amount exactly the parent's × factor: {@code p × f × (M + U) ÷ (f × M + U)},
     *       with M the bases being marked up and U the rest — the two rules above are its ends;</li>
     *   <li><b>MANUAL base</b> → a sum typed by hand is not marked up, so treat it like a material
     *       and raise the percent;</li>
     *   <li><b>TOTAL base</b> → a «% від кошторису» line is always left alone. A WORK one rides the
     *       works subtotal the markup already grew; a MATERIAL one measures the materials subtotal,
     *       which passes through at cost — so the percent passes through at cost too, like the
     *       materials it is a share of. Margin on such a line is a manual edit in the copy.</li>
     * </ul>
     */
    private static BigDecimal markedUpPercent(EstimateItem item,
                                              Map<UUID, EstimateItem> sourceById,
                                              Set<UUID> toMarkUp,
                                              BigDecimal factor) {
        PercentBaseKind kind = item.getPercentBaseKind() == null
                ? PercentBaseKind.MANUAL : item.getPercentBaseKind();
        BigDecimal percent = item.getQuantity();
        BigDecimal raised = percent.multiply(factor).setScale(QUANTITY_SCALE, MONEY_ROUNDING);
        return switch (kind) {
            // A «% від кошторису» is left alone: a WORK one rides the works subtotal the markup grew,
            // a MATERIAL one passes through at cost like the materials it measures (margin there is a
            // manual edit in the copy).
            case TOTAL -> percent;
            case MANUAL -> raised;
            case POSITION -> {
                BigDecimal marked = BigDecimal.ZERO;
                BigDecimal unmarked = BigDecimal.ZERO;
                boolean anyMarked = false;
                boolean anyUnmarked = false;
                for (UUID id : item.getPercentBaseItemIds()) {
                    EstimateItem base = sourceById.get(id);
                    if (base == null) {
                        continue;
                    }
                    BigDecimal amount = base.getLineTotal() == null ? BigDecimal.ZERO : base.getLineTotal();
                    if (toMarkUp.contains(id)) {
                        marked = marked.add(amount);
                        anyMarked = true;
                    } else {
                        unmarked = unmarked.add(amount);
                        anyUnmarked = true;
                    }
                }
                if (!anyMarked) {
                    yield raised;
                }
                BigDecimal grown = marked.multiply(factor).add(unmarked);
                if (!anyUnmarked || grown.signum() == 0) {
                    yield percent;
                }
                yield percent.multiply(factor).multiply(marked.add(unmarked))
                        .divide(grown, QUANTITY_SCALE, MONEY_ROUNDING);
            }
        };
    }

    /**
     * The trade of a line that NAMES a position — typed, renamed — rather than picking a catalog
     * row: {@link CatalogFiling#typedLineTrade} over the trades the master files that name under,
     * with the estimate's own trade (its other lines') as the tie-break. A name he files under no
     * trade stays NULL, and the read side treats NULL as «no group» (V125).
     *
     * <p>{@code self} is the line being renamed, left out of «the estimate's trade»; a rename keeps
     * the line in its current trade whenever the master files the new name there too.</p>
     */
    private Trade typedLineTrade(String name, ItemType type, Unit unit, Estimate estimate, EstimateItem self) {
        User owner = estimate.getProject().getOwner();
        Set<Trade> fileTrades = CatalogFiling.fileTradesByKey(
                        catalogItemRepository.findByOwnerIdOrderByNameAsc(owner.getId()), Set.copyOf(owner.getTrades()))
                .getOrDefault(CatalogFiling.key(name, type, unit), Set.of());
        if (self != null && self.getTrade() != null && fileTrades.contains(self.getTrade())) {
            return self.getTrade();
        }
        List<EstimateItem> others = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId())
                .stream().filter(i -> self == null || !i.getId().equals(self.getId())).toList();
        return CatalogFiling.typedLineTrade(fileTrades, CatalogFiling.estimateTrade(others));
    }

    /**
     * Files a batch of typed/imported lines in two passes: first every name the master files under
     * at most one trade, then the rest by the estimate's own trade — the trade its {@code existing}
     * lines and the first pass agree on. One catalog scan per batch.
     */
    private void fileTypedLines(List<EstimateItem> fresh, List<EstimateItem> existing, User owner) {
        Map<String, Set<Trade>> index = CatalogFiling.fileTradesByKey(
                catalogItemRepository.findByOwnerIdOrderByNameAsc(owner.getId()), Set.copyOf(owner.getTrades()));
        List<EstimateItem> undecided = new ArrayList<>();
        List<EstimateItem> decided = new ArrayList<>(existing);
        for (EstimateItem line : fresh) {
            Set<Trade> fileTrades = index.getOrDefault(
                    CatalogFiling.key(line.getName(), line.getType(), line.getUnit()), Set.of());
            if (fileTrades.size() > 1) {
                undecided.add(line);
            } else {
                line.setTrade(CatalogFiling.typedLineTrade(fileTrades, null));
                decided.add(line);
            }
        }
        Trade estimateTrade = CatalogFiling.estimateTrade(decided);
        for (EstimateItem line : undecided) {
            line.setTrade(CatalogFiling.typedLineTrade(index.get(
                    CatalogFiling.key(line.getName(), line.getType(), line.getUnit())), estimateTrade));
        }
    }

    private EstimateItemResponse savedItemResponse(Estimate estimate, EstimateItem item) {
        // Recalculate BEFORE saving. The other order looked equivalent and was not: the INSERT then
        // carried line_total = NULL, which the NOT NULL column rejects outright — a percentage line
        // could not be added at all. It also has to be this way round for the answer to be right,
        // since adding a line moves the subtotal every «% від усього кошторису» is measured against.
        //
        // The new row is added to the list explicitly rather than trusted to come back from the
        // query: save() need not flush, so the SELECT can legitimately not see it yet.
        List<EstimateItem> items =
                new ArrayList<>(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId()));
        if (items.stream().noneMatch(i -> item.getId() != null && item.getId().equals(i.getId()))) {
            items.add(item);
        }
        EstimateMath.recalculate(items);
        return EstimateItemResponse.from(itemRepository.save(item));
    }

    EstimateResponse recalculatedResponse(Estimate estimate) {
        List<EstimateItem> items =
                itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId());
        EstimateMath.recalculate(items);
        return toResponse(estimate, items);
    }

    /**
     * The READ path: sums what is stored, and computes nothing.
     *
     * <p>Line amounts are written by {@link #recalculatedResponse}. A percentage of the subtotal
     * cannot be derived per row anyway — the row depends on the total and the total on the row —
     * which is exactly why {@code line_total} is a column (V88).</p>
     */
    EstimateResponse toResponse(Estimate estimate, List<EstimateItem> items) {
        // Only a SIGNED estimate can have lines closed by an act (acts iteration). One aggregate over
        // the whole project's SIGNED acts, mapped per line — no N+1; skipped entirely otherwise.
        // A HashMap (not Map.of()) even when empty: an unpersisted consolidation line has a null id,
        // and Map.of().get(null) throws — HashMap.get(null) safely returns null.
        Map<UUID, BigDecimal> closedByActs = estimate.getStatus() == EstimateStatus.SIGNED
                ? signedActClosedByItem(estimate.getProject().getId())
                : new HashMap<>();
        Map<UUID, BigDecimal> closedManually = estimate.getStatus() == EstimateStatus.SIGNED
                && estimate.getId() != null
                ? manualClosedByItem(estimate.getId())
                : new HashMap<>();
        List<EstimateItemResponse> itemDtos = items.stream()
                .map(item -> EstimateItemResponse.from(item, closedByActs.get(item.getId()),
                        closedManually.get(item.getId())))
                .toList();
        // Amounts are already rounded per line, so subtotals add up to the total exactly — the
        // arithmetic a master can check by hand.
        BigDecimal worksSubtotal = BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING);
        BigDecimal materialsSubtotal = BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING);
        for (EstimateItem item : items) {
            BigDecimal lineTotal = item.getLineTotal() == null
                    ? BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING)
                    : item.getLineTotal();
            if (item.getType() == ItemType.WORK) {
                worksSubtotal = worksSubtotal.add(lineTotal);
            } else {
                materialsSubtotal = materialsSubtotal.add(lineTotal);
            }
        }
        BigDecimal total = worksSubtotal.add(materialsSubtotal);
        BigDecimal deposit = estimate.getDepositAmount();
        BigDecimal balance = deposit == null
                ? total
                : total.subtract(deposit).max(BigDecimal.ZERO).setScale(MONEY_SCALE, MONEY_ROUNDING);
        return new EstimateResponse(
                estimate.getId(),
                estimate.getProject().getId(),
                estimate.getName(),
                estimate.getStatus(),
                estimate.getValidUntil(),
                estimate.getNotes(),
                estimate.getQualityNote(),
                estimate.getCreatedAt(),
                estimate.getUpdatedAt(),
                estimate.getSignedAt(),
                itemDtos,
                worksSubtotal,
                materialsSubtotal,
                total,
                deposit,
                balance,
                List.copyOf(estimate.getConsolidationSourceIds()),
                // Null on everything but a markup duplicate, so an ordinary estimate pays only the
                // two null checks inside. The act half is asked for only when there IS a margin —
                // a draft copy has no signed acts against it, and an ordinary estimate no margin.
                crewMargin(estimate, items),
                estimate.getKind(),
                reopenGuard.blockOf(estimate),
                estimate.isAgreedOffline()
        );
    }

    /**
     * «Бригаді / Твоя націнка» for the editor, identical to what the economy panel reports once the
     * copy is signed — the same {@link CrewMarginCalculator}, so the two can never disagree.
     *
     * <p><b>Plan-gated like the panel</b> (review B-75): the figure belongs to the same tier as
     * payments and internals, and the editor was handing it to every plan while the economy tab
     * hid it. A soft {@code isEnabled} check, not a 403 — the estimate itself is FREE.</p>
     */
    private CrewMarginResponse crewMargin(Estimate estimate, List<EstimateItem> items) {
        CrewMarginResponse margin =
                CrewMarginCalculator.of(estimate, items, BigDecimal.ZERO, Map.of());
        // The plan check is asked only when there IS a figure, so an ordinary estimate — almost
        // every response this method serves — neither loads the owner nor pays for the lookup.
        if (margin == null
                || !featureGuard.isEnabled(estimate.getProject().getOwner(), Feature.OBJECT_ECONOMY)) {
            return null;
        }
        if (estimate.getStatus() != EstimateStatus.SIGNED) {
            return margin;
        }
        if (!estimate.isCountInEconomy()) {
            // Superseded (or excluded): it is no longer the deal, and the economy panel already
            // shows nothing for it — the editor showing a margin the object will never earn
            // disagreed with it (review B-106).
            return null;
        }
        return CrewMarginCalculator.of(estimate, items,
                workActItemRepository.sumSignedActMargin(estimate.getId()),
                signedBilledByItem(estimate.getProject().getId()));
    }

    /** Σ SIGNED-act money per estimate line for a project — what the crew margin prorates over. */
    private Map<UUID, BigDecimal> signedBilledByItem(UUID projectId) {
        Map<UUID, BigDecimal> byItem = new HashMap<>();
        for (Object[] row : workActItemRepository.sumSignedLineTotalsByEstimateItem(projectId)) {
            byItem.put((UUID) row[0], (BigDecimal) row[1]);
        }
        return byItem;
    }

    /** The master's own «Закрити позиції» marks on one estimate's lines (V236). */
    private Map<UUID, BigDecimal> manualClosedByItem(UUID estimateId) {
        Map<UUID, BigDecimal> byItem = new HashMap<>();
        for (Object[] row : manualCloseRepository.findQuantitiesByEstimate(estimateId)) {
            byItem.put((UUID) row[0], (BigDecimal) row[1]);
        }
        return byItem;
    }

    /** Σ SIGNED-act quantity per estimate line for a project, keyed by {@code estimate_item_id}. */
    private Map<UUID, BigDecimal> signedActClosedByItem(UUID projectId) {
        Map<UUID, BigDecimal> byItem = new HashMap<>();
        for (Object[] row : workActItemRepository.sumSignedQuantitiesByEstimateItem(projectId)) {
            byItem.put((UUID) row[0], (BigDecimal) row[1]);
        }
        return byItem;
    }

    private static String normalize(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /**
     * Server-side input for {@link #createFromImport}: the estimate name + the final
     * (master-confirmed) items. Units/types/amounts are already resolved by
     * {@code EstimateImportService} from the LLM extraction and the review-screen edits. A
     * detected deposit is handled by the caller as a {@code payment_receipt}, not here —
     * money is object-level, not carried on the estimate.
     */
    public record ImportEstimateData(String name, List<ImportItem> items) {
        public record ImportItem(
                ItemType type,
                String name,
                String category,
                Unit unit,
                BigDecimal quantity,
                BigDecimal unitPrice
        ) {}
    }
}
