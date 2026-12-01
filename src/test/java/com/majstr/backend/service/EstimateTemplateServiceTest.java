package com.majstr.backend.service;

import com.majstr.backend.dto.ApplyTemplatesRequest;
import com.majstr.backend.dto.EstimateCreateRequest;
import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.dto.EstimateTemplateDetail;
import com.majstr.backend.dto.EstimateTemplateSummary;
import com.majstr.backend.dto.TemplateItemRequest;
import com.majstr.backend.dto.TemplateItemsOrderRequest;
import com.majstr.backend.exception.DefaultTemplateTradeLockedException;
import com.majstr.backend.entity.CatalogItem;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateTemplate;
import com.majstr.backend.entity.EstimateTemplateItem;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.TemplateDefaultOverride;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.UserTrade;
import com.majstr.backend.repository.CatalogItemRepository;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.EstimateTemplateItemRepository;
import com.majstr.backend.repository.EstimateTemplateItemRepository.TemplateItemCount;
import com.majstr.backend.repository.EstimateTemplateRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.TemplateDefaultOverrideRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.repository.UserTradeRepository;
import com.majstr.backend.feature.LimitService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import org.springframework.security.access.AccessDeniedException;

@ExtendWith(MockitoExtension.class)
class EstimateTemplateServiceTest {

    @Mock EstimateTemplateRepository templateRepository;
    @Mock EstimateTemplateItemRepository templateItemRepository;
    @Mock EstimateRepository estimateRepository;
    @Mock EstimateItemRepository estimateItemRepository;
    @Mock CatalogItemRepository catalogRepository;
    @Mock ProjectService projectService;
    @Mock ProjectRepository projectRepository;
    @Mock LimitService limitService;
    @Mock EstimateService estimateService;
    @Mock TemplateDefaultOverrideRepository defaultOverrideRepository;
    @Mock UserTradeRepository userTradeRepository;
    @Mock UserRepository userRepository;
    @Mock CatalogFiling catalogFiling;
    @Mock com.majstr.backend.service.catalog.CatalogRenames catalogRenames;
    @InjectMocks EstimateTemplateService service;

    private final UUID ownerId = UUID.randomUUID();

    @org.junit.jupiter.api.BeforeEach
    void noRenamesUnlessATestSaysSo() {
        org.mockito.Mockito.lenient().when(catalogRenames.load())
                .thenReturn(com.majstr.backend.service.catalog.CatalogRenames.Lookup.EMPTY);
    }

    // ---- apply -------------------------------------------------------------

    @Test
    void applyToProject_substitutesPricesFromOwnCatalogAndLeavesQuantitiesEmpty() {
        UUID templateId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID estimateId = UUID.randomUUID();

        EstimateTemplate template = EstimateTemplate.builder().id(templateId).isDefault(true).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        Project project = Project.builder().id(projectId).build();
        given(projectService.loadOwned(projectId, ownerId)).willReturn(project);

        // The master owns ONE of the two positions in their catalog (with their price).
        CatalogItem owned = CatalogItem.builder()
                .name("Укладання плитки керамічної")
                .category("Плитка")
                .type(ItemType.WORK)
                .unit(Unit.M2)
                .defaultPrice(new BigDecimal("350.00"))
                .build();
        given(catalogRepository.findByOwnerIdOrderByNameAsc(ownerId)).willReturn(List.of(owned));

        Estimate saved = Estimate.builder().id(estimateId).project(project).build();
        given(estimateRepository.save(any())).willReturn(saved);
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId)).willReturn(List.of(
                templateItem(template, "Укладання плитки керамічної", Unit.M2, 0),
                templateItem(template, "Затирка швів проста", Unit.M2, 1) // NOT in catalog
        ));
        EstimateResponse stub = stubResponse(estimateId, projectId);
        given(estimateService.get(estimateId, ownerId)).willReturn(stub);

        EstimateResponse result = service.applyToProject(
                projectId, templateId, new EstimateCreateRequest(null, null, "Кухня"), ownerId);

        assertThat(result).isSameAs(stub);
        ArgumentCaptor<List<EstimateItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(estimateItemRepository).saveAll(captor.capture());
        List<EstimateItem> items = captor.getValue();
        assertThat(items).hasSize(2);
        // every applied item starts with an empty (zero) quantity
        assertThat(items).allSatisfy(i -> assertThat(i.getQuantity()).isEqualByComparingTo("0"));

        EstimateItem matched = items.get(0);
        assertThat(matched.getName()).isEqualTo("Укладання плитки керамічної");
        assertThat(matched.getUnitPrice()).isEqualByComparingTo("350.00"); // from catalog
        assertThat(matched.getCategory()).isEqualTo("Плитка");

        EstimateItem unmatched = items.get(1);
        assertThat(unmatched.getName()).isEqualTo("Затирка швів проста");
        assertThat(unmatched.getUnitPrice()).isEqualByComparingTo("0"); // no catalog match → empty price
        assertThat(unmatched.getCategory()).isNull();
        assertThat(unmatched.getUnit()).isEqualTo(Unit.M2); // falls back to template unit

        verify(limitService).requireCanAddEstimate(ownerId, projectId);
    }

    @Test
    void applyToProject_aBundleLineUnderARenamedWording_takesThePriceOfHisRenamedRow() {
        // Owner, 2026-12-01: V160 renamed «Вирівнювання стін» in the library and in his catalog row, but a
        // bundle he built still says «Вирівнювання стін» — the line came at 0 ₴ while the price hint (which
        // follows the rename) showed ~170. Now the line follows the SAME recorded rename to his row.
        UUID templateId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID estimateId = UUID.randomUUID();
        EstimateTemplate template = EstimateTemplate.builder().id(templateId).isDefault(true).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        Project project = Project.builder().id(projectId).build();
        given(projectService.loadOwned(projectId, ownerId)).willReturn(project);
        CatalogItem renamedRow = CatalogItem.builder()
                .name("Вирівнювання стін стартовою шпаклівкою по площині")
                .type(ItemType.WORK).unit(Unit.M2).defaultPrice(new BigDecimal("180.00")).build();
        given(catalogRepository.findByOwnerIdOrderByNameAsc(ownerId)).willReturn(List.of(renamedRow));
        var lookup = org.mockito.Mockito.mock(com.majstr.backend.service.catalog.CatalogRenames.Lookup.class);
        given(lookup.current(any(String.class), any(Unit.class))).willAnswer(inv ->
                "Вирівнювання стін".equals(inv.getArgument(0))
                        ? "вирівнювання стін стартовою шпаклівкою по площині" : inv.getArgument(0));
        given(catalogRenames.load()).willReturn(lookup);
        Estimate saved = Estimate.builder().id(estimateId).project(project).build();
        given(estimateRepository.save(any())).willReturn(saved);
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId)).willReturn(List.of(
                templateItem(template, "Вирівнювання стін", Unit.M2, 0),
                templateItem(template, "Затирка швів проста", Unit.M2, 1))); // never renamed, not his
        given(estimateService.get(estimateId, ownerId)).willReturn(stubResponse(estimateId, projectId));

        service.applyToProject(projectId, templateId, new EstimateCreateRequest(null, null, "Кухня"), ownerId);

        ArgumentCaptor<List<EstimateItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(estimateItemRepository).saveAll(captor.capture());
        EstimateItem line = captor.getValue().get(0);
        assertThat(line.getName()).isEqualTo("Вирівнювання стін"); // his bundle's wording stays
        assertThat(line.getUnitPrice()).isEqualByComparingTo("180.00");
        assertThat(captor.getValue().get(1).getUnitPrice()).isEqualByComparingTo("0"); // a real miss stays 0
    }

    /**
     * A PAINTER bundle files its lines under PAINTER, even when the row that priced them is stored
     * under another trade — `catalog_items` keeps ONE row per name (V118), under whichever trade
     * claimed it first, and copying that verbatim is what grew DRYWALL and TILING category headers
     * on a painting estimate: «якісь не зрозумілі категорії з плитки, гіпсокартону».
     */
    @Test
    void applyToProject_filesLinesUnderTheBundlesOwnTrade_notTheRowThatPricedThem() {
        UUID templateId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID estimateId = UUID.randomUUID();

        EstimateTemplate painting = EstimateTemplate.builder()
                .id(templateId).isDefault(true).trade(Trade.PAINTER).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(painting));
        Project project = Project.builder().id(projectId).build();
        given(projectService.loadOwned(projectId, ownerId)).willReturn(project);

        // Stored under DRYWALL with the drywall folder — the master's drywall catalog claimed the
        // name first, and he has been buying that row's price ever since.
        CatalogItem shared = CatalogItem.builder()
                .name("Шпаклювання фінішне (2–4 рази)").category("Оздоблення під фарбування")
                .type(ItemType.WORK).unit(Unit.M2).trade(Trade.DRYWALL)
                .defaultPrice(new BigDecimal("180.00")).build();
        CatalogItem painterOnly = CatalogItem.builder()
                .name("Фарбування стін/стель (білий)").category("Фарбування")
                .type(ItemType.WORK).unit(Unit.M2).trade(Trade.PAINTER)
                .defaultPrice(new BigDecimal("120.00")).build();
        given(catalogRepository.findByOwnerIdOrderByNameAsc(ownerId))
                .willReturn(List.of(shared, painterOnly));
        given(catalogFiling.categoriesUnder(Trade.PAINTER)).willReturn(Map.of(
                CatalogFiling.key("Шпаклювання фінішне (2–4 рази)", ItemType.WORK, Unit.M2),
                "Шпаклювання та шліфування",
                CatalogFiling.key("Фарбування стін/стель (білий)", ItemType.WORK, Unit.M2),
                "Фарбування"));

        Estimate saved = Estimate.builder().id(estimateId).project(project).build();
        given(estimateRepository.save(any())).willReturn(saved);
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId)).willReturn(List.of(
                templateItem(painting, "Шпаклювання фінішне (2–4 рази)", Unit.M2, 0),
                templateItem(painting, "Фарбування стін/стель (білий)", Unit.M2, 1),
                templateItem(painting, "Заробка стиків серпянкою", Unit.M2, 2))); // in no catalog
        given(estimateService.get(estimateId, ownerId)).willReturn(stubResponse(estimateId, projectId));

        service.applyToProject(projectId, templateId, new EstimateCreateRequest(null, null, "Кімната"), ownerId);

        ArgumentCaptor<List<EstimateItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(estimateItemRepository).saveAll(captor.capture());
        List<EstimateItem> items = captor.getValue();

        EstimateItem refiled = items.get(0);
        assertThat(refiled.getTrade()).isEqualTo(Trade.PAINTER);
        assertThat(refiled.getCategory()).isEqualTo("Шпаклювання та шліфування");
        // Only the FILING moved — the price is still the master's own, off the drywall row.
        assertThat(refiled.getUnitPrice()).isEqualByComparingTo("180.00");

        assertThat(items.get(1).getTrade()).isEqualTo(Trade.PAINTER);
        assertThat(items.get(1).getCategory()).isEqualTo("Фарбування");

        // A name the library does not ship under this trade either: no catalog row, so no price —
        // and nothing to file it by, so it stays where V125 leaves a line with no source.
        assertThat(items.get(2).getTrade()).isNull();
        assertThat(items.get(2).getCategory()).isNull();
    }

    /** A bundle of the master's own custom trade reads OTHER for storage reasons only (V91), and
     *  the library ships nothing under OTHER — so re-filing could only clear a folder he chose. */
    @Test
    void applyToProject_neverRefilesFromACustomTradeBundle() {
        UUID templateId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID estimateId = UUID.randomUUID();

        EstimateTemplate own = EstimateTemplate.builder().id(templateId).isDefault(false)
                .owner(User.builder().id(ownerId).build())
                .trade(Trade.OTHER)
                .customTrade(UserTrade.builder().id(UUID.randomUUID()).name("Каміни").build())
                .build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(own));
        given(projectService.loadOwned(projectId, ownerId))
                .willReturn(Project.builder().id(projectId).build());
        CatalogItem stored = CatalogItem.builder()
                .name("Кладка каміна").category("Каміни").type(ItemType.WORK).unit(Unit.PIECE)
                .trade(Trade.OTHER).defaultPrice(new BigDecimal("9000")).build();
        given(catalogRepository.findByOwnerIdOrderByNameAsc(ownerId)).willReturn(List.of(stored));
        Estimate saved = Estimate.builder().id(estimateId)
                .project(Project.builder().id(projectId).build()).build();
        given(estimateRepository.save(any())).willReturn(saved);
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(List.of(templateItem(own, "Кладка каміна", Unit.PIECE, 0)));
        given(estimateService.get(estimateId, ownerId)).willReturn(stubResponse(estimateId, projectId));

        service.applyToProject(projectId, templateId, new EstimateCreateRequest(null, null, "Дім"), ownerId);

        verifyNoInteractions(catalogFiling);
        ArgumentCaptor<List<EstimateItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(estimateItemRepository).saveAll(captor.capture());
        assertThat(captor.getValue().get(0).getCategory()).isEqualTo("Каміни");
    }

    @Test
    void applyToProject_fromSeveralTemplates_billsAnOverlappingPositionOnce() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID estimateId = UUID.randomUUID();

        EstimateTemplate bathroom = EstimateTemplate.builder().id(first).isDefault(true).build();
        EstimateTemplate floor = EstimateTemplate.builder().id(second).isDefault(true).build();
        given(templateRepository.findById(first)).willReturn(Optional.of(bathroom));
        given(templateRepository.findById(second)).willReturn(Optional.of(floor));
        Project project = Project.builder().id(projectId).build();
        given(projectService.loadOwned(projectId, ownerId)).willReturn(project);
        given(catalogRepository.findByOwnerIdOrderByNameAsc(ownerId)).willReturn(List.of());
        Estimate saved = Estimate.builder().id(estimateId).project(project).build();
        given(estimateRepository.save(any())).willReturn(saved);

        // Both bundles carry the primer — every tiling bundle does. Case differs on purpose.
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(first)).willReturn(List.of(
                templateItem(bathroom, "Ґрунтівка поверхні", Unit.M2, 0),
                templateItem(bathroom, "Укладання плитки 300х600", Unit.M2, 1)));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(second)).willReturn(List.of(
                templateItem(floor, "ҐРУНТІВКА ПОВЕРХНІ", Unit.M2, 0),
                templateItem(floor, "Стяжка маякова цементна", Unit.M2, 1)));
        given(estimateService.get(estimateId, ownerId)).willReturn(stubResponse(estimateId, projectId));

        service.applyToProject(projectId, ApplyTemplatesRequest.wholeBundles(List.of(first, second),
                new EstimateCreateRequest(null, null, "Санвузол")), ownerId);

        ArgumentCaptor<List<EstimateItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(estimateItemRepository).saveAll(captor.capture());
        List<EstimateItem> items = captor.getValue();

        assertThat(items).extracting(EstimateItem::getName)
                .as("спільна позиція не має потрапити в кошторис двічі — клієнт це побачить")
                .containsExactly("Ґрунтівка поверхні", "Укладання плитки 300х600",
                        "Стяжка маякова цементна");
        assertThat(items).extracting(EstimateItem::getSortOrder)
                .as("порядок наскрізний — інакше шаблони перемішались би між собою")
                .containsExactly(0, 1, 2);
        // One estimate, so one limit check, however many bundles were picked.
        verify(limitService).requireCanAddEstimate(ownerId, projectId);
    }

    @Test
    void applyToProject_takesOnlyTheTickedPositions_andAnEmptyPickStillMeansTheWholeBundle() {
        // «деколи із великого шаблону треба 5-6 позицій і це довго потім викидати» — the subset is
        // applied at the source, so the master never deletes a line he did not want.
        UUID big = UUID.randomUUID();
        UUID whole = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID estimateId = UUID.randomUUID();

        EstimateTemplate bigBundle = EstimateTemplate.builder().id(big).isDefault(true).build();
        EstimateTemplate wholeBundle = EstimateTemplate.builder().id(whole).isDefault(true).build();
        given(templateRepository.findById(big)).willReturn(Optional.of(bigBundle));
        given(templateRepository.findById(whole)).willReturn(Optional.of(wholeBundle));
        Project project = Project.builder().id(projectId).build();
        given(projectService.loadOwned(projectId, ownerId)).willReturn(project);
        given(catalogRepository.findByOwnerIdOrderByNameAsc(ownerId)).willReturn(List.of());
        given(estimateRepository.save(any()))
                .willReturn(Estimate.builder().id(estimateId).project(project).build());

        EstimateTemplateItem wanted = templateItem(bigBundle, "Монтаж перегородки", Unit.M2, 0);
        EstimateTemplateItem skipped = templateItem(bigBundle, "Шпаклювання стін", Unit.M2, 1);
        EstimateTemplateItem alsoSkipped = templateItem(bigBundle, "Ґрунтування стін", Unit.M2, 2);
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(big))
                .willReturn(List.of(wanted, skipped, alsoSkipped));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(whole))
                .willReturn(List.of(templateItem(wholeBundle, "Вивіз сміття", Unit.PIECE, 0)));
        given(estimateService.get(estimateId, ownerId)).willReturn(stubResponse(estimateId, projectId));

        service.applyToProject(projectId, new ApplyTemplatesRequest(List.of(
                new ApplyTemplatesRequest.TemplatePick(big, List.of(wanted.getId())),
                new ApplyTemplatesRequest.TemplatePick(whole, null)),
                new EstimateCreateRequest(null, null, "Квартира")), ownerId);

        ArgumentCaptor<List<EstimateItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(estimateItemRepository).saveAll(captor.capture());
        assertThat(captor.getValue()).extracting(EstimateItem::getName)
                .as("шаблон без переліку позицій іде цілим — інакше старий клієнт створив би порожній кошторис")
                .containsExactly("Монтаж перегородки", "Вивіз сміття");
        assertThat(captor.getValue()).extracting(EstimateItem::getSortOrder)
                .as("нумерація наскрізна вже після відкидання невибраних")
                .containsExactly(0, 1);
    }

    @Test
    void applyToProject_whenTheFirstBundlesCopyIsUnticked_theSecondOnesGetsThrough() {
        // The subset runs BEFORE the de-dup, so unticking a shared position in one bundle is an
        // untick of THAT copy — not of the work. Filtering after the de-dup would drop the line
        // altogether, and the master would have to notice a position vanished from a bundle he
        // never touched.
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID estimateId = UUID.randomUUID();

        EstimateTemplate bathroom = EstimateTemplate.builder().id(first).isDefault(true).build();
        EstimateTemplate floor = EstimateTemplate.builder().id(second).isDefault(true).build();
        given(templateRepository.findById(first)).willReturn(Optional.of(bathroom));
        given(templateRepository.findById(second)).willReturn(Optional.of(floor));
        Project project = Project.builder().id(projectId).build();
        given(projectService.loadOwned(projectId, ownerId)).willReturn(project);
        given(catalogRepository.findByOwnerIdOrderByNameAsc(ownerId)).willReturn(List.of());
        given(estimateRepository.save(any()))
                .willReturn(Estimate.builder().id(estimateId).project(project).build());

        EstimateTemplateItem tiles = templateItem(bathroom, "Укладання плитки", Unit.M2, 0);
        EstimateTemplateItem primerUnticked = templateItem(bathroom, "Ґрунтівка поверхні", Unit.M2, 1);
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(first))
                .willReturn(List.of(tiles, primerUnticked));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(second))
                .willReturn(List.of(templateItem(floor, "ҐРУНТІВКА ПОВЕРХНІ", Unit.M2, 0)));
        given(estimateService.get(estimateId, ownerId)).willReturn(stubResponse(estimateId, projectId));

        service.applyToProject(projectId, new ApplyTemplatesRequest(List.of(
                new ApplyTemplatesRequest.TemplatePick(first, List.of(tiles.getId())),
                new ApplyTemplatesRequest.TemplatePick(second, null)),
                new EstimateCreateRequest(null, null, "Санвузол")), ownerId);

        ArgumentCaptor<List<EstimateItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(estimateItemRepository).saveAll(captor.capture());
        assertThat(captor.getValue()).extracting(EstimateItem::getName)
                .containsExactly("Укладання плитки", "ҐРУНТІВКА ПОВЕРХНІ");
    }

    @Test
    void applyToProject_fromSeveralTemplates_rejectsIfAnyOfThemIsNotMine() {
        UUID mine = UUID.randomUUID();
        UUID foreignId = UUID.randomUUID();
        given(templateRepository.findById(mine))
                .willReturn(Optional.of(EstimateTemplate.builder().id(mine).isDefault(true).build()));
        given(templateRepository.findById(foreignId)).willReturn(Optional.of(EstimateTemplate.builder()
                .id(foreignId).isDefault(false)
                .owner(User.builder().id(UUID.randomUUID()).build()).build()));

        assertThatThrownBy(() -> service.applyToProject(UUID.randomUUID(),
                ApplyTemplatesRequest.wholeBundles(List.of(mine, foreignId),
                        new EstimateCreateRequest(null, null, null)), ownerId))
                .as("одного чужого шаблону досить, щоб відхилити весь запит")
                .isInstanceOf(AccessDeniedException.class);
        verify(estimateRepository, never()).save(any());
    }

    @Test
    void applyToProject_rejectsAnotherMastersOwnTemplate() {
        UUID templateId = UUID.randomUUID();
        User otherOwner = User.builder().id(UUID.randomUUID()).build();
        EstimateTemplate foreign = EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(otherOwner).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.applyToProject(
                UUID.randomUUID(), templateId, new EstimateCreateRequest(null, null, null), ownerId))
                .isInstanceOf(AccessDeniedException.class);
        verify(estimateRepository, never()).save(any());
    }

    // ---- create from scratch -----------------------------------------------

    @Test
    void create_makesAnEmptyOwnTemplateAndNeverTouchesTheItemTable() {
        User owner = User.builder().id(ownerId).build();
        given(userRepository.findById(ownerId)).willReturn(Optional.of(owner));
        given(templateRepository.save(any())).willAnswer(inv -> {
            EstimateTemplate t = inv.getArgument(0);
            t.setId(UUID.randomUUID());
            return t;
        });

        EstimateTemplateSummary summary =
                service.create("  Санвузол під ключ  ", null, null, null, ownerId);

        ArgumentCaptor<EstimateTemplate> captor = ArgumentCaptor.forClass(EstimateTemplate.class);
        verify(templateRepository).save(captor.capture());
        assertThat(captor.getValue().getName()).isEqualTo("Санвузол під ключ"); // trimmed
        assertThat(captor.getValue().isDefault()).isFalse();
        assertThat(captor.getValue().getOwner()).isSameAs(owner);
        assertThat(summary.itemCount()).isZero();
        assertThat(summary.isDefault()).isFalse();
        // An empty bundle is the whole point — positions arrive through the item endpoints.
        verify(templateItemRepository, never()).saveAll(anyList());
    }

    @Test
    void create_withCustomTrade_forcesTradeToOtherAndStoresTheLink() {
        given(userRepository.findById(ownerId)).willReturn(Optional.of(User.builder().id(ownerId).build()));
        com.majstr.backend.entity.UserTrade custom =
                com.majstr.backend.entity.UserTrade.builder().id(UUID.randomUUID()).name("Натяжні стелі").build();
        given(userTradeRepository.findByIdAndUserId(custom.getId(), ownerId)).willReturn(Optional.of(custom));
        given(templateRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        EstimateTemplateSummary summary =
                service.create("Стелі", null, Trade.TILING, custom.getId(), ownerId);

        assertThat(summary.trade()).isEqualTo(Trade.OTHER);
        assertThat(summary.customTradeId()).isEqualTo(custom.getId());
        assertThat(summary.customTradeName()).isEqualTo("Натяжні стелі");
    }

    @Test
    void create_refusesACustomTradeThatIsNotMine() {
        UUID foreign = UUID.randomUUID();
        given(userRepository.findById(ownerId)).willReturn(Optional.of(User.builder().id(ownerId).build()));
        given(userTradeRepository.findByIdAndUserId(foreign, ownerId)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.create("Стелі", null, null, foreign, ownerId))
                .isInstanceOf(com.majstr.backend.exception.ResourceNotFoundException.class);
        verify(templateRepository, never()).save(any());
    }

    // ---- save as template --------------------------------------------------

    @Test
    void saveFromEstimate_keepsNamesAndUnitsButDropsQuantitiesAndPrices() {
        UUID estimateId = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        Project project = Project.builder().id(UUID.randomUUID()).owner(owner).build();
        Estimate estimate = Estimate.builder().id(estimateId).project(project).build();
        given(estimateService.loadOwned(estimateId, ownerId)).willReturn(estimate);
        given(estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId)).willReturn(List.of(
                estimateItem("Укладання плитки", ItemType.WORK, Unit.M2, new BigDecimal("4.5"), new BigDecimal("350"), 0),
                estimateItem("Клей", ItemType.MATERIAL, Unit.PIECE, new BigDecimal("3"), new BigDecimal("280"), 1)
        ));
        given(templateRepository.save(any())).willAnswer(inv -> {
            EstimateTemplate t = inv.getArgument(0);
            t.setId(UUID.randomUUID());
            return t;
        });

        EstimateTemplateSummary summary =
                service.saveFromEstimate(estimateId, "  Санвузол Іванова  ", null, null, null, ownerId);

        ArgumentCaptor<EstimateTemplate> tplCaptor = ArgumentCaptor.forClass(EstimateTemplate.class);
        verify(templateRepository).save(tplCaptor.capture());
        EstimateTemplate tpl = tplCaptor.getValue();
        assertThat(tpl.getName()).isEqualTo("Санвузол Іванова"); // trimmed
        assertThat(tpl.isDefault()).isFalse();
        assertThat(tpl.getOwner()).isSameAs(owner);
        assertThat(tpl.getTrade()).isNull(); // own templates are trade-less

        ArgumentCaptor<List<EstimateTemplateItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(templateItemRepository).saveAll(itemsCaptor.capture());
        List<EstimateTemplateItem> items = itemsCaptor.getValue();
        assertThat(items).extracting(EstimateTemplateItem::getName)
                .containsExactly("Укладання плитки", "Клей");
        assertThat(items).extracting(EstimateTemplateItem::getUnit)
                .containsExactly(Unit.M2, Unit.PIECE);
        assertThat(items).extracting(EstimateTemplateItem::getType)
                .containsExactly(ItemType.WORK, ItemType.MATERIAL);
        assertThat(summary.itemCount()).isEqualTo(2);
        assertThat(summary.isDefault()).isFalse();
    }

    @Test
    void saveFromEstimate_withCustomTrade_forcesTradeToOtherAndStoresTheLink() {
        UUID estimateId = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        Project project = Project.builder().id(UUID.randomUUID()).owner(owner).build();
        Estimate estimate = Estimate.builder().id(estimateId).project(project).build();
        given(estimateService.loadOwned(estimateId, ownerId)).willReturn(estimate);
        given(estimateItemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId)).willReturn(List.of());
        com.majstr.backend.entity.UserTrade custom =
                com.majstr.backend.entity.UserTrade.builder().id(UUID.randomUUID()).name("Натяжні стелі").build();
        given(userTradeRepository.findByIdAndUserId(custom.getId(), ownerId)).willReturn(Optional.of(custom));
        given(templateRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        EstimateTemplateSummary summary = service.saveFromEstimate(
                estimateId, "Стелі у вітальні", null, Trade.TILING, custom.getId(), ownerId);

        // A custom trade always wins over any system trade sent alongside it.
        assertThat(summary.trade()).isEqualTo(Trade.OTHER);
        assertThat(summary.customTradeId()).isEqualTo(custom.getId());
        assertThat(summary.customTradeName()).isEqualTo("Натяжні стелі");
    }

    // ---- listing -----------------------------------------------------------

    @Test
    void listForUser_returnsDefaultsAndOwnWithItemCountsFolded() {
        User user = User.builder()
                .id(ownerId)
                .trades(new LinkedHashSet<>(Set.of(Trade.TILING)))
                .build();
        EstimateTemplate def = EstimateTemplate.builder()
                .id(UUID.randomUUID()).name("Санвузол повний").trade(Trade.TILING).isDefault(true).build();
        EstimateTemplate mine = EstimateTemplate.builder()
                .id(UUID.randomUUID()).name("Моя ванна").isDefault(false).owner(user).build();
        given(templateRepository.findDefaultsForTrades(any())).willReturn(List.of(def));
        given(templateRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId)).willReturn(List.of(mine));
        given(templateItemRepository.countByTemplateIds(anyList())).willReturn(List.of(
                count(def.getId(), 8), count(mine.getId(), 3)));

        List<EstimateTemplateSummary> list = service.listForUser(user);

        assertThat(list).extracting(EstimateTemplateSummary::name)
                .containsExactly("Санвузол повний", "Моя ванна");
        assertThat(list).extracting(EstimateTemplateSummary::itemCount)
                .containsExactly(8, 3);
        assertThat(list).extracting(EstimateTemplateSummary::isDefault)
                .containsExactly(true, false);
    }

    // ---- re-file into a trade ---------------------------------------------

    @Test
    void setTrade_onOwnTemplate_writesTheTradeOnItsOwnRow_noOverride() {
        UUID id = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        EstimateTemplate mine = EstimateTemplate.builder()
                .id(id).name("Моя ванна").isDefault(false).owner(owner).trade(null).build();
        given(templateRepository.findById(id)).willReturn(Optional.of(mine));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(id)).willReturn(List.of());

        EstimateTemplateSummary out = service.setTrade(id, Trade.TILING, null, ownerId);

        assertThat(mine.getTrade()).isEqualTo(Trade.TILING);      // stored on the template itself
        assertThat(out.trade()).isEqualTo(Trade.TILING);
    }

    @Test
    void setTrade_onOwnTemplate_withCustomTrade_forcesTradeToOtherAndClearsOnNextSystemTradeSwitch() {
        UUID id = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        com.majstr.backend.entity.UserTrade custom =
                com.majstr.backend.entity.UserTrade.builder().id(UUID.randomUUID()).name("Натяжні стелі").build();
        EstimateTemplate mine = EstimateTemplate.builder()
                .id(id).name("Моя стеля").isDefault(false).owner(owner).trade(null).build();
        given(templateRepository.findById(id)).willReturn(Optional.of(mine));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(id)).willReturn(List.of());
        given(userTradeRepository.findByIdAndUserId(custom.getId(), ownerId)).willReturn(Optional.of(custom));

        EstimateTemplateSummary out = service.setTrade(id, Trade.TILING, custom.getId(), ownerId);

        assertThat(mine.getTrade()).isEqualTo(Trade.OTHER);
        assertThat(out.customTradeId()).isEqualTo(custom.getId());

        // Switching back to a plain system trade clears the custom link.
        service.setTrade(id, Trade.TILING, null, ownerId);
        assertThat(mine.getTrade()).isEqualTo(Trade.TILING);
        assertThat(mine.getCustomTrade()).isNull();
    }

    @Test
    void setTrade_onSystemDefault_isRefused_andTheSharedRowStaysWhereItShipped() {
        UUID id = UUID.randomUUID();
        EstimateTemplate def = EstimateTemplate.builder()
                .id(id).name("ГІПСОКАРТОН").isDefault(true).trade(Trade.DRYWALL).build();
        given(templateRepository.findById(id)).willReturn(Optional.of(def));

        assertThatThrownBy(() -> service.setTrade(id, Trade.PAINTER, null, ownerId))
                .isInstanceOf(DefaultTemplateTradeLockedException.class);
        assertThat(def.getTrade()).isEqualTo(Trade.DRYWALL);
    }

    // ---- access on read / preview -----------------------------------------

    @Test
    void get_allowsADefaultTemplate() {
        UUID id = UUID.randomUUID();
        EstimateTemplate def = EstimateTemplate.builder().id(id).name("Санвузол").isDefault(true).build();
        given(templateRepository.findById(id)).willReturn(Optional.of(def));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(id)).willReturn(List.of(
                templateItem(def, "Грунтовка", Unit.M2, 0)));

        EstimateTemplateDetail detail = service.get(id, ownerId);

        assertThat(detail.name()).isEqualTo("Санвузол");
        assertThat(detail.items()).hasSize(1);
    }

    @Test
    void delete_onASystemDefault_hidesItForThisMasterOnly() {
        UUID id = UUID.randomUUID();
        EstimateTemplate def = EstimateTemplate.builder().id(id).isDefault(true).build();
        given(templateRepository.findById(id)).willReturn(Optional.of(def));
        given(defaultOverrideRepository.findByUserIdAndTemplateId(ownerId, id)).willReturn(Optional.empty());

        service.delete(id, ownerId);

        // The row is SHARED — really deleting it would empty every other master's picker too.
        verify(templateRepository, never()).delete(any());
        ArgumentCaptor<TemplateDefaultOverride> captor =
                ArgumentCaptor.forClass(TemplateDefaultOverride.class);
        verify(defaultOverrideRepository).save(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo(ownerId);
        assertThat(captor.getValue().getTemplateId()).isEqualTo(id);
        assertThat(captor.getValue().getForkedTemplateId()).as("hidden, not forked").isNull();
    }

    @Test
    void listForUser_dropsADefaultIRetired() {
        UUID hidden = UUID.randomUUID();
        UUID kept = UUID.randomUUID();
        User user = User.builder().id(ownerId).trades(new LinkedHashSet<>(Set.of(Trade.PAINTER))).build();
        given(templateRepository.findDefaultsForTrades(any())).willReturn(List.of(
                EstimateTemplate.builder().id(hidden).name("Фасадні роботи").isDefault(true).build(),
                EstimateTemplate.builder().id(kept).name("Малярні роботи").isDefault(true).build()));
        given(templateRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId)).willReturn(List.of());
        given(defaultOverrideRepository.findByUserId(ownerId)).willReturn(List.of(
                TemplateDefaultOverride.builder().userId(ownerId).templateId(hidden).build()));
        given(templateItemRepository.countByTemplateIds(anyList())).willReturn(List.of());

        assertThat(service.listForUser(user)).extracting(EstimateTemplateSummary::name)
                .containsExactly("Малярні роботи");
    }

    @Test
    void restoreDefaults_dropsEveryRetirementRowForTheMaster() {
        service.restoreDefaults(ownerId);
        verify(defaultOverrideRepository).deleteByUserId(ownerId);
    }

    // ---- edit own template items -------------------------------------------

    @Test
    void addItem_appendsToOwnTemplateWithNextSortOrder() {
        UUID templateId = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        EstimateTemplate template = EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(owner).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(new ArrayList<>(List.of(templateItem(template, "Існуюча", Unit.M2, 0))));
        given(templateItemRepository.save(any())).willAnswer(inv -> {
            EstimateTemplateItem i = inv.getArgument(0);
            i.setId(UUID.randomUUID());
            return i;
        });

        var detail = service.addItem(
                templateId, new TemplateItemRequest("Нова позиція", ItemType.WORK, Unit.PIECE), ownerId);

        ArgumentCaptor<EstimateTemplateItem> captor = ArgumentCaptor.forClass(EstimateTemplateItem.class);
        verify(templateItemRepository).save(captor.capture());
        assertThat(captor.getValue().getName()).isEqualTo("Нова позиція");
        assertThat(captor.getValue().getSortOrder()).isEqualTo(1); // appended after sortOrder 0
        assertThat(detail.items()).extracting(d -> d.name())
                .containsExactly("Існуюча", "Нова позиція");
    }

    @Test
    void addItem_onASystemDefault_forksItIntoMyOwnEditableCopy() {
        UUID defId = UUID.randomUUID();
        UUID forkId = UUID.randomUUID();
        EstimateTemplate def = EstimateTemplate.builder()
                .id(defId).name("Малярні роботи").trade(Trade.PAINTER).isDefault(true).build();
        given(templateRepository.findById(defId)).willReturn(Optional.of(def));
        given(defaultOverrideRepository.findByUserIdAndTemplateId(ownerId, defId)).willReturn(Optional.empty());
        given(userRepository.findById(ownerId)).willReturn(Optional.of(User.builder().id(ownerId).build()));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(defId))
                .willReturn(List.of(templateItem(def, "Грунтування", Unit.M2, 0)));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(forkId))
                .willReturn(new ArrayList<>());
        given(templateRepository.save(any())).willAnswer(inv -> {
            EstimateTemplate t = inv.getArgument(0);
            t.setId(forkId);
            return t;
        });
        given(templateItemRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        var detail = service.addItem(
                defId, new TemplateItemRequest("Шліфування", ItemType.WORK, Unit.M2), ownerId);

        ArgumentCaptor<EstimateTemplate> fork = ArgumentCaptor.forClass(EstimateTemplate.class);
        verify(templateRepository).save(fork.capture());
        assertThat(fork.getValue().isDefault()).isFalse();
        assertThat(fork.getValue().getOwner().getId()).isEqualTo(ownerId);
        assertThat(fork.getValue().getName()).isEqualTo("Малярні роботи");
        assertThat(fork.getValue().getTrade()).isEqualTo(Trade.PAINTER);

        // Every position comes across — a fork is the bundle, not an empty shell with one new line.
        // Saved ONE BY ONE on purpose (B-05): the copy's id is the only way to translate the item id
        // the request in flight is still naming, and a batch save never hands those back.
        ArgumentCaptor<EstimateTemplateItem> copied = ArgumentCaptor.forClass(EstimateTemplateItem.class);
        verify(templateItemRepository, times(2)).save(copied.capture());
        assertThat(copied.getAllValues()).extracting(EstimateTemplateItem::getName)
                .containsExactly("Грунтування", "Шліфування");

        // And the shared default steps out of this master's list, pointing at the copy.
        ArgumentCaptor<TemplateDefaultOverride> retired =
                ArgumentCaptor.forClass(TemplateDefaultOverride.class);
        verify(defaultOverrideRepository).save(retired.capture());
        assertThat(retired.getValue().getForkedTemplateId()).isEqualTo(forkId);
        assertThat(detail.id()).as("the client follows the id it gets back").isEqualTo(forkId);
        assertThat(detail.isDefault()).isFalse();
    }

    @Test
    void aSecondWriteOnTheSameDefaultLandsInTheSameFork_notASecondCopy() {
        // Without the recorded fork an offline replay would leave two half-edited bundles.
        UUID defId = UUID.randomUUID();
        UUID forkId = UUID.randomUUID();
        given(templateRepository.findById(defId)).willReturn(Optional.of(
                EstimateTemplate.builder().id(defId).isDefault(true).build()));
        given(templateRepository.findById(forkId)).willReturn(Optional.of(EstimateTemplate.builder()
                .id(forkId).isDefault(false).owner(User.builder().id(ownerId).build()).build()));
        given(defaultOverrideRepository.findByUserIdAndTemplateId(ownerId, defId)).willReturn(
                Optional.of(TemplateDefaultOverride.builder()
                        .userId(ownerId).templateId(defId).forkedTemplateId(forkId).build()));
        given(templateItemRepository.findById(any())).willReturn(Optional.empty());
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(forkId)).willReturn(List.of());

        var detail = service.removeItem(defId, UUID.randomUUID(), ownerId);

        assertThat(detail.id()).isEqualTo(forkId);
        verify(templateRepository, never()).save(any());
    }

    @Test
    void removeItem_deletesFromOwnTemplate() {
        UUID templateId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        EstimateTemplate template = EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(owner).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        EstimateTemplateItem item = templateItem(template, "Видалити", Unit.M2, 0);
        given(templateItemRepository.findById(itemId)).willReturn(Optional.of(item));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(List.of());

        service.removeItem(templateId, itemId, ownerId);

        verify(templateItemRepository).delete(item);
    }

    @Test
    void updateItem_rewritesNameTypeAndUnitInPlace() {
        UUID templateId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        EstimateTemplate template = EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(owner).build();
        EstimateTemplateItem item = templateItem(template, "Грунтовка", Unit.M2, 0);
        item.setId(itemId);
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        given(templateItemRepository.findById(itemId)).willReturn(Optional.of(item));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(List.of(item));

        service.updateItem(templateId, itemId,
                new TemplateItemRequest("  Ґрунтівка глибокого проникнення  ", ItemType.MATERIAL, Unit.PIECE),
                ownerId);

        assertThat(item.getName()).isEqualTo("Ґрунтівка глибокого проникнення"); // trimmed
        assertThat(item.getType()).isEqualTo(ItemType.MATERIAL);
        assertThat(item.getUnit()).isEqualTo(Unit.PIECE);
    }

    @Test
    void updateItem_ofAnAlreadyGonePosition_isANoOp_notA404() {
        UUID templateId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(User.builder().id(ownerId).build()).build()));
        given(templateItemRepository.findById(itemId)).willReturn(Optional.empty());
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(List.of());

        var detail = service.updateItem(
                templateId, itemId, new TemplateItemRequest("x", ItemType.WORK, Unit.M2), ownerId);

        assertThat(detail.items()).isEmpty();
    }

    @Test
    void reorderItems_renumbersFromTheListAndKeepsUnmentionedPositionsAfterThem() {
        UUID templateId = UUID.randomUUID();
        EstimateTemplate template = EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(User.builder().id(ownerId).build()).build();
        EstimateTemplateItem a = templateItem(template, "Демонтаж", Unit.M2, 0);
        EstimateTemplateItem b = templateItem(template, "Грунтування", Unit.M2, 1);
        EstimateTemplateItem c = templateItem(template, "Фарбування", Unit.M2, 2);
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(new ArrayList<>(List.of(a, b, c)));

        // A duplicate and an unknown id — what a replayed offline drag can actually send.
        service.reorderItems(templateId, new TemplateItemsOrderRequest(
                List.of(c.getId(), a.getId(), c.getId(), UUID.randomUUID())), ownerId);

        assertThat(c.getSortOrder()).isZero();
        assertThat(a.getSortOrder()).isEqualTo(1);
        assertThat(b.getSortOrder()).as("unmentioned — kept, after the named ones").isEqualTo(2);
    }

    @Test
    void reorderItems_replayedTwice_landsInTheSamePlace() {
        UUID templateId = UUID.randomUUID();
        EstimateTemplate template = EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(User.builder().id(ownerId).build()).build();
        EstimateTemplateItem a = templateItem(template, "Демонтаж", Unit.M2, 0);
        EstimateTemplateItem b = templateItem(template, "Фарбування", Unit.M2, 1);
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(new ArrayList<>(List.of(a, b)));
        var req = new TemplateItemsOrderRequest(List.of(b.getId(), a.getId()));

        service.reorderItems(templateId, req, ownerId);
        service.reorderItems(templateId, req, ownerId);

        assertThat(b.getSortOrder()).isZero();
        assertThat(a.getSortOrder()).isEqualTo(1);
    }

    @Test
    void reorderItems_rejectsAnotherMastersTemplate() {
        UUID templateId = UUID.randomUUID();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(User.builder().id(UUID.randomUUID()).build()).build()));

        assertThatThrownBy(() -> service.reorderItems(
                templateId, new TemplateItemsOrderRequest(List.of(UUID.randomUUID())), ownerId))
                .isInstanceOf(AccessDeniedException.class);
    }

    // ---- offline authoring: client-provided id (X-Entity-Uuid) --------------

    @Test
    void addItem_withClientId_replayIsIdempotent() {
        UUID templateId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        EstimateTemplate template = EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(owner).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        EstimateTemplateItem already = templateItem(template, "Вже додана", Unit.M2, 0);
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(new ArrayList<>(List.of(already)));
        given(templateItemRepository.findById(itemId)).willReturn(Optional.of(already));

        var detail = service.addItem(
                templateId, new TemplateItemRequest("Вже додана", ItemType.WORK, Unit.M2), ownerId, itemId);

        assertThat(detail.items()).hasSize(1);
        verify(templateItemRepository, never()).save(any());
    }

    @Test
    void addItem_withClientId_rejectsAnIdFromAnotherTemplate() {
        UUID templateId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        EstimateTemplate template = EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(owner).build();
        EstimateTemplate other = EstimateTemplate.builder()
                .id(UUID.randomUUID()).isDefault(false).owner(owner).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(new ArrayList<>());
        given(templateItemRepository.findById(itemId))
                .willReturn(Optional.of(templateItem(other, "Чужа", Unit.M2, 0)));

        assertThatThrownBy(() -> service.addItem(
                templateId, new TemplateItemRequest("x", ItemType.WORK, Unit.M2), ownerId, itemId))
                .isInstanceOf(AccessDeniedException.class);
        verify(templateItemRepository, never()).save(any());
    }

    @Test
    void addItem_withClientId_firstTimeKeepsTheSuppliedId() {
        UUID templateId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        EstimateTemplate template = EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(owner).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(new ArrayList<>());
        given(templateItemRepository.findById(itemId)).willReturn(Optional.empty());
        given(templateItemRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        service.addItem(templateId, new TemplateItemRequest("Нова", ItemType.WORK, Unit.M2), ownerId, itemId);

        ArgumentCaptor<EstimateTemplateItem> captor = ArgumentCaptor.forClass(EstimateTemplateItem.class);
        verify(templateItemRepository).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(itemId);
    }

    @Test
    void removeItem_alreadyGoneIsANoOp_notA404() {
        UUID templateId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(
                EstimateTemplate.builder().id(templateId).isDefault(false).owner(owner).build()));
        given(templateItemRepository.findById(itemId)).willReturn(Optional.empty());
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(List.of());

        service.removeItem(templateId, itemId, ownerId); // replayed offline delete

        verify(templateItemRepository, never()).delete(any());
    }

    @Test
    void delete_alreadyGoneIsANoOp_notA404() {
        UUID templateId = UUID.randomUUID();
        given(templateRepository.findById(templateId)).willReturn(Optional.empty());

        service.delete(templateId, ownerId);

        verify(templateRepository, never()).delete(any());
    }


    // ---- the finish level the bundle promised (V121) ------------------------

    @Test
    void applyToProject_snapshotsTheBundlesExplanationOntoTheEstimate() {
        UUID templateId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID estimateId = UUID.randomUUID();
        String level = "Рівень Q4 (еліт) — максимальна підготовка. Сумісні фарби: будь-які.";

        EstimateTemplate template = EstimateTemplate.builder()
                .id(templateId).isDefault(true).description(level).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        Project project = Project.builder().id(projectId).build();
        given(projectService.loadOwned(projectId, ownerId)).willReturn(project);
        given(catalogRepository.findByOwnerIdOrderByNameAsc(ownerId)).willReturn(List.of());
        given(estimateRepository.save(any()))
                .willReturn(Estimate.builder().id(estimateId).project(project).build());
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(List.of(templateItem(template, "Шліфування стиків ГКЛ", Unit.M2, 0)));
        given(estimateService.get(estimateId, ownerId)).willReturn(stubResponse(estimateId, projectId));

        service.applyToProject(projectId, templateId,
                new EstimateCreateRequest(null, null, "Спальня"), ownerId);

        ArgumentCaptor<Estimate> captor = ArgumentCaptor.forClass(Estimate.class);
        verify(estimateRepository).save(captor.capture());
        assertThat(captor.getValue().getQualityNote())
                .as("клієнт має прочитати під таблицею, що саме йому пообіцяли")
                .isEqualTo(level);
    }

    @Test
    void applyToProject_fromSeveralDescribedBundles_joinsTheirParagraphs_eachOnce() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID estimateId = UUID.randomUUID();

        EstimateTemplate level = EstimateTemplate.builder()
                .id(first).isDefault(true).description("Рівень Q3 — під матову фарбу.").build();
        // A plain list of works: the vast majority of bundles explain nothing.
        EstimateTemplate plain = EstimateTemplate.builder().id(second).isDefault(true).build();
        // The master picked the same level twice through two bundles — the client reads it once.
        EstimateTemplate again = EstimateTemplate.builder()
                .id(third).isDefault(true).description("Рівень Q3 — під матову фарбу.").build();
        given(templateRepository.findById(first)).willReturn(Optional.of(level));
        given(templateRepository.findById(second)).willReturn(Optional.of(plain));
        given(templateRepository.findById(third)).willReturn(Optional.of(again));
        Project project = Project.builder().id(projectId).build();
        given(projectService.loadOwned(projectId, ownerId)).willReturn(project);
        given(catalogRepository.findByOwnerIdOrderByNameAsc(ownerId)).willReturn(List.of());
        given(estimateRepository.save(any()))
                .willReturn(Estimate.builder().id(estimateId).project(project).build());
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(any(UUID.class)))
                .willReturn(List.of());
        given(estimateService.get(estimateId, ownerId)).willReturn(stubResponse(estimateId, projectId));

        service.applyToProject(projectId, ApplyTemplatesRequest.wholeBundles(List.of(first, second, third),
                        new EstimateCreateRequest(null, null, "Квартира")), ownerId);

        ArgumentCaptor<Estimate> captor = ArgumentCaptor.forClass(Estimate.class);
        verify(estimateRepository).save(captor.capture());
        assertThat(captor.getValue().getQualityNote()).isEqualTo("Рівень Q3 — під матову фарбу.");
    }

    @Test
    void applyToProject_fromBundlesThatExplainNothing_leavesTheNoteEmpty() {
        UUID templateId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID estimateId = UUID.randomUUID();

        EstimateTemplate template = EstimateTemplate.builder().id(templateId).isDefault(true).build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        Project project = Project.builder().id(projectId).build();
        given(projectService.loadOwned(projectId, ownerId)).willReturn(project);
        given(catalogRepository.findByOwnerIdOrderByNameAsc(ownerId)).willReturn(List.of());
        given(estimateRepository.save(any()))
                .willReturn(Estimate.builder().id(estimateId).project(project).build());
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(List.of());
        given(estimateService.get(estimateId, ownerId)).willReturn(stubResponse(estimateId, projectId));

        service.applyToProject(projectId, templateId,
                new EstimateCreateRequest(null, null, "Кухня"), ownerId);

        ArgumentCaptor<Estimate> captor = ArgumentCaptor.forClass(Estimate.class);
        verify(estimateRepository).save(captor.capture());
        assertThat(captor.getValue().getQualityNote())
                .as("порожній блок «Стандарт робіт» гірший, ніж жодного")
                .isNull();
    }

    @Test
    void updateMeta_writesTheDescription_andAPlainRenameLeavesItAlone() {
        UUID templateId = UUID.randomUUID();
        User owner = User.builder().id(ownerId).build();
        EstimateTemplate mine = EstimateTemplate.builder()
                .id(templateId).isDefault(false).owner(owner).name("Q4").build();
        given(templateRepository.findById(templateId)).willReturn(Optional.of(mine));
        given(templateItemRepository.findByTemplateIdOrderBySortOrderAscIdAsc(templateId))
                .willReturn(List.of());

        service.updateMeta(templateId, "Підготовка Q4", "Допуски: без світлотіней.", ownerId);
        assertThat(mine.getDescription()).isEqualTo("Допуски: без світлотіней.");

        // A rename from the estimate editor (or replayed from the outbox) carries no description.
        EstimateTemplateSummary renamed = service.updateMeta(templateId, "Підготовка Q4 (еліт)", null, ownerId);

        assertThat(mine.getName()).isEqualTo("Підготовка Q4 (еліт)");
        assertThat(renamed.description())
                .as("null = «не чіпай», інакше перейменування мовчки стерло б текст для клієнта")
                .isEqualTo("Допуски: без світлотіней.");

        // Blank IS an instruction — «прибрати пояснення».
        assertThat(service.updateMeta(templateId, "Підготовка Q4 (еліт)", "  ", ownerId).description())
                .isNull();
    }
    // ---- helpers -----------------------------------------------------------

    private EstimateTemplateItem templateItem(EstimateTemplate t, String name, Unit unit, int sort) {
        return EstimateTemplateItem.builder()
                .id(UUID.randomUUID()).template(t).name(name).type(ItemType.WORK).unit(unit).sortOrder(sort).build();
    }

    private EstimateItem estimateItem(String name, ItemType type, Unit unit,
                                      BigDecimal qty, BigDecimal price, int sort) {
        return EstimateItem.builder()
                .id(UUID.randomUUID()).name(name).type(type).unit(unit)
                .quantity(qty).unitPrice(price).sortOrder(sort).build();
    }

    private static TemplateItemCount count(UUID id, long n) {
        return new TemplateItemCount() {
            public UUID getTemplateId() { return id; }
            public long getCnt() { return n; }
        };
    }

    private static EstimateResponse stubResponse(UUID estimateId, UUID projectId) {
        return new EstimateResponse(estimateId, projectId, "Кухня",
                com.majstr.backend.entity.EstimateStatus.DRAFT, null, null, null, null, null, null,
                List.of(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null, BigDecimal.ZERO, List.of(), null, null, null);
    }
}
