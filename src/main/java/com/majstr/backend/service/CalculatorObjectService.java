package com.majstr.backend.service;

import com.majstr.backend.dto.AddCatalogItemsBatchRequest;
import com.majstr.backend.dto.CalculatedMaterialLine;
import com.majstr.backend.dto.CalculatorObjectResponse;
import com.majstr.backend.dto.EstimateCreateRequest;
import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.dto.MaterialApplyRequest;
import com.majstr.backend.dto.MaterialCalculationResponse;
import com.majstr.backend.dto.MaterialLineRequest;
import com.majstr.backend.dto.MaterialParamsRequest;
import com.majstr.backend.dto.PerPositionAnswers;
import com.majstr.backend.dto.ProjectRequest;
import com.majstr.backend.dto.ProjectResponse;
import com.majstr.backend.dto.PublicMaterialCalcRequest;
import com.majstr.backend.dto.PublicMaterialCalcRequest.PublicCalculator;
import com.majstr.backend.dto.PublicMaterialCalcRequest.TileLayout;
import com.majstr.backend.entity.CatalogItem;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.NormBasis;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.CatalogItemRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.MaterialCalculatorService.CalcLine;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * «Зробити кошторис для клієнта» from a public calculator page (iteration-public-pages): after sign-up the
 * visitor's calculation becomes his first object — an estimate of HIS catalog's positions with the page's
 * quantities, and the materials in the object's shopping list.
 *
 * <p>No write path of its own: the object through {@link ProjectService#create} (the FREE slot via
 * {@code reserveProjectSlot}, idempotent on the client's id), the estimate through
 * {@link EstimateService#createForProject}, the lines through the catalog batch add, the layer's millimetres
 * and the perimeter through {@link MaterialCalculatorService#saveParams}, and the materials through the app's
 * own calculation → {@link MaterialCalculatorService#toShoppingList} — so the list holds what the APP
 * computes. The positions are the page's: {@link PublicMaterialCalculatorService#plan}. A position his
 * catalog does not have is never invented; its quantity goes into the object's description.</p>
 */
@Service
@RequiredArgsConstructor
public class CalculatorObjectService {

    private static final Map<PublicCalculator, String> NAMES = Map.of(
            PublicCalculator.TILE, "Розрахунок з калькулятора плитки",
            PublicCalculator.DRYWALL, "Розрахунок з калькулятора гіпсокартону",
            PublicCalculator.PLASTER, "Розрахунок з калькулятора штукатурки",
            PublicCalculator.SCREED, "Розрахунок з калькулятора стяжки",
            PublicCalculator.CONCRETE, "Розрахунок з калькулятора бетону",
            PublicCalculator.GAS_BLOCK, "Розрахунок з калькулятора газоблоку");

    private final PublicMaterialCalculatorService publicCalculator;
    private final ProjectService projectService;
    private final ProjectRepository projectRepository;
    private final EstimateService estimateService;
    private final MaterialCalculatorService materialCalculator;
    private final CatalogItemRepository catalogItemRepository;
    private final UserRepository userRepository;

    @Transactional
    public CalculatorObjectResponse create(PublicMaterialCalcRequest req, UUID ownerId, UUID requestedId) {
        if (requestedId != null && projectRepository.existsById(requestedId)) {
            // A replay of a create that already landed: the same object, nothing added twice.
            ProjectResponse existing = projectService.create(new ProjectRequest(NAMES.get(req.calculator()),
                    null, null, null), ownerId, requestedId);
            return new CalculatorObjectResponse(existing.id(), null, List.of());
        }
        PublicMaterialCalculatorService.CalcPlan plan = publicCalculator.plan(req);
        User owner = userRepository.findWithTradesById(ownerId).orElseThrow();
        Set<Trade> profile = new LinkedHashSet<>(owner.getTrades());
        Map<String, List<CatalogItem>> catalog = catalogItemRepository.findByOwnerIdOrderBySortOrderAscIdAsc(ownerId)
                .stream()
                .filter(i -> i.getType() == ItemType.WORK)
                .collect(Collectors.groupingBy(i -> CatalogFiling.key(i.getName(), i.getType(), i.getUnit())));

        List<AddCatalogItemsBatchRequest.Entry> entries = new ArrayList<>();
        Map<UUID, UUID> itemOfLine = new HashMap<>();
        List<String> missing = new ArrayList<>();
        for (CalcLine line : plan.lines()) {
            CatalogItem row = CatalogFiling.rowFor(
                    catalog.getOrDefault(CatalogFiling.key(line.name(), ItemType.WORK, line.unit()), List.of()),
                    line.trade(), profile);
            BigDecimal qty = line.quantity();
            if (row == null && plan.perimeter() != null) {
                // The page names a perimeter job (the screed's damper tape) by the m² line its norm reads the
                // perimeter for; his catalog sells it by the м.п. — so the perimeter IS its quantity.
                row = CatalogFiling.rowFor(catalog.getOrDefault(
                        CatalogFiling.key(line.name(), ItemType.WORK, Unit.LINEAR_METER), List.of()), line.trade(), profile);
                qty = plan.perimeter();
            }
            if (row == null) {
                missing.add(line.name() + " — " + quantity(line.quantity()) + " " + UnitLabel.ua(line.unit()));
                continue;
            }
            UUID itemId = UUID.randomUUID();
            itemOfLine.put(line.id(), itemId);
            entries.add(new AddCatalogItemsBatchRequest.Entry(row.getId(), qty, entries.size(), itemId));
        }

        String name = NAMES.get(req.calculator());
        ProjectResponse project = projectService.create(
                new ProjectRequest(name, null, description(req, missing), null), ownerId, requestedId);
        EstimateResponse estimate = estimateService.createForProject(project.id(),
                new EstimateCreateRequest(null, null, name), ownerId);
        if (entries.isEmpty()) {
            return new CalculatorObjectResponse(project.id(), estimate.id(), missing);
        }
        estimateService.addItemsFromCatalogBatch(estimate.id(), entries, ownerId);

        Map<UUID, BigDecimal> thicknesses = byItem(plan, NormBasis.THICKNESS, itemOfLine);
        // The block page's first course: its norm reads the wall's thickness as the SECTION, metres.
        Map<UUID, BigDecimal> sections = byItem(plan, NormBasis.SECTION, itemOfLine);
        if (plan.perimeter() != null || !thicknesses.isEmpty() || !sections.isEmpty()) {
            materialCalculator.saveParams(estimate.id(), ownerId, new MaterialParamsRequest(
                    plan.perimeter(), sections.isEmpty() ? null : sections,
                    thicknesses.isEmpty() ? null : thicknesses, null, null, null, null, null));
        }

        MaterialCalculationResponse materials = materialCalculator.calculate(estimate.id(), ownerId,
                req.inputs().wastePercent(), null, PerPositionAnswers.NONE);
        List<MaterialLineRequest> toBuy = materials.materials().stream()
                .filter(m -> m.materialId() != null && m.quantity() != null && m.quantity().signum() > 0)
                .map((CalculatedMaterialLine m) -> new MaterialLineRequest(m.materialId(), m.quantity()))
                .toList();
        if (!toBuy.isEmpty()) {
            materialCalculator.toShoppingList(estimate.id(), ownerId, new MaterialApplyRequest(toBuy));
        }
        return new CalculatorObjectResponse(project.id(), estimate.id(), missing);
    }

    /** A per-position answer of the page, re-keyed from the page's line to the estimate item it became. */
    private static Map<UUID, BigDecimal> byItem(PublicMaterialCalculatorService.CalcPlan plan, NormBasis basis,
                                                Map<UUID, UUID> itemOfLine) {
        Map<UUID, BigDecimal> out = new HashMap<>();
        plan.perPosition().getOrDefault(basis, Map.of()).forEach((lineId, value) -> {
            UUID itemId = itemOfLine.get(lineId);
            if (itemId != null) {
                out.put(itemId, value);
            }
        });
        return out;
    }

    /**
     * Where it came from, the positions his catalog lacks (with the page's quantities), and the page's
     * answers the app takes from his own habits instead — so nothing he saw there is silently lost.
     */
    private static String description(PublicMaterialCalcRequest req, List<String> missing) {
        StringBuilder text = new StringBuilder("З калькулятора на majstr.pro.");
        if (!missing.isEmpty()) {
            text.append("\nНемає у вашому каталозі — додайте вручну:");
            missing.forEach(m -> text.append("\n• ").append(m));
        }
        PublicMaterialCalcRequest.Inputs in = req.inputs();
        List<String> own = new ArrayList<>();
        if (in.layout() == TileLayout.DIAGONAL) {
            own.add("укладання по діагоналі");
        }
        if (in.jointMm() != null) {
            own.add("шов " + quantity(in.jointMm()) + " мм");
        }
        if (in.boxArea() != null) {
            own.add(quantity(in.boxArea()) + " м² у коробці");
        }
        if (in.ownNorm() != null) {
            own.add("своя норма з упаковки " + quantity(in.ownNorm()));
        }
        if (!own.isEmpty()) {
            text.append("\nНа сторінці було: ").append(String.join(", ", own))
                    .append(" — у застосунку задайте це в розрахунку матеріалів.");
        }
        return text.toString();
    }

    private static String quantity(BigDecimal value) {
        return value.setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().replace('.', ',');
    }
}
