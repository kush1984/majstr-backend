package com.majstr.backend.feature;

import com.majstr.backend.entity.Plan;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Single source of truth for what each plan allows. To add a feature to
 * a plan or change a quota, edit one entry below — call sites never
 * mention the plan name directly. To add a new {@link Feature} or
 * {@link Limit}, declare the enum value and add it here.
 *
 * <p>Limit value {@code -1} = unlimited.</p>
 */
public final class PlanConfig {

    public record Definition(Map<Limit, Integer> limits, Set<Feature> features) {}

    private static final Map<Plan, Definition> MATRIX;

    static {
        MATRIX = new EnumMap<>(Plan.class);

        // FREE gets the full value-demonstrating workflow — portal, online
        // signing and photo reports — so a contractor can actually show a client
        // the product. It's capped on BOTH quantity and features: up to 2 projects
        // and up to 3 estimates PER project (enough for econom/mid/premium
        // variants, but it closes the "unlimited drafts on 2 projects" hole that
        // sidestepped the paid plan), and whatever is not in the set below is paid —
        // the branded PDF and the AI imports above all. The set is the rule; this
        // comment only explains it.
        //
        // OBJECT_ECONOMY, MEASUREMENTS and WORK_ACTS are a TEMPORARY addition (business decision,
        // revert by removing these lines): opened up to FREE while the AI-calling flows
        // (SKETCH_IMPORT, PROJECT_IMPORT — still PRO-only below; RECEIPT_IMPORT and ESTIMATE_IMPORT see below)
        // are hidden in the PWA to cut AI spend, to give FREE masters more value while that's the
        // case. None of the three calls an LLM, so this doesn't reintroduce the cost that was just
        // cut. The PWA mirrors this at features/plan/tempFreeUnlocks.ts — revert both sides together.
        MATRIX.put(Plan.FREE, new Definition(
                Map.of(
                        Limit.MAX_PROJECTS, 2,
                        Limit.MAX_ESTIMATES_PER_PROJECT, 3,
                        Limit.MAX_PHOTOS_PER_OBJECT, 5,
                        // Receipt PHOTOS are not receipt IMPORT: filing a photographed receipt into
                        // the receipts folder (or letting an act keep a gallery copy) calls no LLM,
                        // so FREE gets the same budget as progress photos. This was 0 — a backstop
                        // from when the only way to create one was the PRO-gated import — and it
                        // made both flows fail silently for a FREE master (master decision).
                        Limit.MAX_RECEIPT_PHOTOS_PER_OBJECT, 5
                ),
                EnumSet.of(
                        Feature.CLIENT_PORTAL,
                        Feature.ONLINE_SIGNATURE,
                        Feature.PHOTO_REPORTS,
                        Feature.OBJECT_ECONOMY,
                        Feature.MEASUREMENTS,
                        Feature.WORK_ACTS,
                        // TEMPORARY too (master decision, 2026-11-11), revert by removing this line
                        // and flipping TEMP_FREE_GETS_RECEIPT_IMPORT in the PWA's tempFreeUnlocks.ts:
                        // a receipt with no QR is read by AI on the object and in an act for FREE,
                        // so the estimate's «Додати з чеку» did the same. It DOES call an LLM —
                        // bounded by AiFlowBudget and the verified-email rule every FREE AI call has.
                        Feature.RECEIPT_IMPORT,
                        // TEMPORARY too (master decision, 2026-11-12), same revert: «Перенести в
                        // Majstr» and the PDF/photo price list read by the same model, so the door
                        // a new master moves his existing work through is open on FREE.
                        // TEMP_FREE_GETS_ESTIMATE_IMPORT mirrors it in the PWA.
                        Feature.ESTIMATE_IMPORT
                )
        ));

        MATRIX.put(Plan.PRO, new Definition(
                Map.of(
                        Limit.MAX_PROJECTS, -1,
                        Limit.MAX_ESTIMATES_PER_PROJECT, -1,
                        Limit.MAX_PHOTOS_PER_OBJECT, 50,
                        Limit.MAX_RECEIPT_PHOTOS_PER_OBJECT, 50
                ),
                EnumSet.of(
                        Feature.BRANDED_PDF,
                        Feature.CLIENT_PORTAL,
                        Feature.ONLINE_SIGNATURE,
                        Feature.PHOTO_REPORTS,
                        Feature.OBJECT_ECONOMY,
                        Feature.ESTIMATE_IMPORT,
                        Feature.MEASUREMENTS,
                        Feature.RECEIPT_IMPORT,
                        Feature.SKETCH_IMPORT,
                        Feature.PROJECT_IMPORT,
                        Feature.WORK_ACTS,
                        Feature.VOICE_NOTES,
                        Feature.REGIONAL_PRICES,
                        Feature.SECOND_EYE,
                        Feature.PHOTO_MARKUP
                )
        ));

        MATRIX.put(Plan.TEAM, new Definition(
                Map.of(
                        Limit.MAX_PROJECTS, -1,
                        Limit.MAX_ESTIMATES_PER_PROJECT, -1,
                        Limit.MAX_PHOTOS_PER_OBJECT, 50,
                        Limit.MAX_RECEIPT_PHOTOS_PER_OBJECT, 50
                ),
                EnumSet.of(
                        Feature.BRANDED_PDF,
                        Feature.CLIENT_PORTAL,
                        Feature.ONLINE_SIGNATURE,
                        Feature.PHOTO_REPORTS,
                        Feature.AI_ASSISTANT,
                        Feature.OBJECT_ECONOMY,
                        Feature.ESTIMATE_IMPORT,
                        Feature.MEASUREMENTS,
                        Feature.RECEIPT_IMPORT,
                        Feature.SKETCH_IMPORT,
                        Feature.PROJECT_IMPORT,
                        Feature.WORK_ACTS,
                        Feature.VOICE_NOTES,
                        Feature.REGIONAL_PRICES,
                        Feature.SECOND_EYE,
                        Feature.PHOTO_MARKUP
                )
        ));
    }

    private PlanConfig() {}

    public static int limit(Plan plan, Limit limit) {
        Integer value = MATRIX.get(plan).limits().get(limit);
        return value == null ? -1 : value;
    }

    public static boolean has(Plan plan, Feature feature) {
        return MATRIX.get(plan).features().contains(feature);
    }

    public static Set<Feature> featuresOf(Plan plan) {
        return MATRIX.get(plan).features();
    }

    /**
     * Lowest plan in enum-declaration order that grants this feature.
     * Used to build upgrade-suggestion messages ("available on plan PRO").
     */
    public static Plan minimumPlanFor(Feature feature) {
        for (Plan plan : Plan.values()) {
            if (has(plan, feature)) {
                return plan;
            }
        }
        throw new IllegalStateException("No plan grants feature " + feature);
    }
}
