package com.majstr.backend.entity;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.BatchSize;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * {@code @DynamicUpdate} (deep review B3, 2026-12-23): an UPDATE writes only the columns this transaction changed. A
 * profile save that loaded him before a payment landed would otherwise write the old plan, expiry, credits and card
 * back over it; the billing writes themselves lock the row ({@code findByIdForUpdate}).
 */
@Entity
@Table(name = "users")
@org.hibernate.annotations.DynamicUpdate
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(of = "id")
@ToString(exclude = {"passwordHash", "trades", "cardToken"})
public class User {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "email", nullable = false, unique = true, length = 255)
    private String email;

    /** Canonical form of {@link #email} for duplicate-account detection only (NOT the
     *  login address). Gmail aliases (dots, +tag) collapse to one value — see
     *  {@code EmailPolicyService}. Set on register / unverified email change. */
    @Column(name = "email_canonical", nullable = false, length = 255)
    private String emailCanonical;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    /** Optional since V190: asked when the first document leaves for a client (SendReadiness). */
    @Column(name = "full_name", length = 255)
    private String fullName;

    /**
     * Trades the contractor works in — none until he picks them after registration. Modeled as an
     * {@link ElementCollection} (a value set owned by the user) rather than
     * a separate entity: trades have no identity or attributes of their own
     * and nothing references them. LAZY + {@link BatchSize} keeps it cheap;
     * callers that serialize trades outside a transaction must load them in
     * a session (see {@code /auth/me} and the admin user list).
     */
    @ElementCollection(fetch = jakarta.persistence.FetchType.LAZY)
    @CollectionTable(name = "user_trades", joinColumns = @JoinColumn(name = "user_id"))
    @Column(name = "trade", nullable = false, length = 50)
    @Enumerated(EnumType.STRING)
    @BatchSize(size = 100)
    @Builder.Default
    private Set<Trade> trades = new LinkedHashSet<>();

    /** Optional since V190 — an empty phone prints no phone line. */
    @Column(name = "phone", length = 50)
    private String phone;

    /** Optional since V190 — an empty company prints the name ({@code ContractorName}). */
    @Column(name = "company_name", length = 255)
    private String companyName;

    @Column(name = "logo_url", length = 512)
    private String logoUrl;

    // ---- Document requisites (acts iteration, V103) — all optional; used to render an «Акт
    //      виконаних робіт» PDF. Fallbacks at render time: legalName → companyName → fullName;
    //      a blank docCity omits the city line. ---------------------------------------------------

    /** ПІБ ФОП / повна назва юрособи (fallback for the PDF: companyName → fullName). */
    @Column(name = "legal_name", length = 255)
    private String legalName;

    /** РНОКПП — the individual tax number. Distinct from {@link #vatId}. */
    @Column(name = "tax_id", length = 20)
    private String taxId;

    @Column(name = "legal_address", length = 512)
    private String legalAddress;

    @Column(name = "iban", length = 64)
    private String iban;

    @Column(name = "bank_name", length = 255)
    private String bankName;

    // ---- Where a client pays (V217, iteration-client-pay) — optional, shown on the portal behind
    //      «Оплатити». Bank-neutral; the IBAN above (with taxId) becomes the NBU payment QR. ------

    /** A card number of any bank, digits only, Luhn-checked on save. */
    @Column(name = "payout_card", length = 19)
    private String payoutCard;

    /** Any https payment page the master has (his bank's, LiqPay, WayForPay, ...). */
    @Column(name = "payout_link", length = 500)
    private String payoutLink;

    /** Whether the master is a VAT payer. When true the PDF prints the VAT block
     *  ({@link #vatId} + «Разом без ПДВ / ПДВ 20% / Разом з ПДВ»); when false, «Не є платником ПДВ»
     *  + the simplified-tax line. */
    @Builder.Default
    @Column(name = "vat_payer", nullable = false)
    private boolean vatPayer = false;

    /** ІПН платника ПДВ — the VAT payer number, only meaningful when {@link #vatPayer}. */
    @Column(name = "vat_id", length = 20)
    private String vatId;

    /** Єдиний податок group (2 / 3); null = not on the simplified system, or unset. */
    @Column(name = "tax_group")
    private Short taxGroup;

    /** Єдиний податок rate, %. */
    @Column(name = "tax_rate", precision = 5, scale = 2)
    private java.math.BigDecimal taxRate;

    /** Місто складання документів; blank → the city line is simply omitted from the PDF. */
    @Column(name = "doc_city", length = 120)
    private String docCity;

    /** How act numbers are formatted for this master («7» vs «7/2026»). */
    @Enumerated(EnumType.STRING)
    @Builder.Default
    @Column(name = "act_number_format", nullable = false, length = 20)
    private ActNumberFormat actNumberFormat = ActNumberFormat.PLAIN;

    @Enumerated(EnumType.STRING)
    @Column(name = "plan", nullable = false, length = 20)
    @Builder.Default
    private Plan plan = Plan.FREE;

    /** Objects this master has EVER created (never decremented on delete) — the basis for the FREE
     *  object cap, so a delete can't be used to slip past it. Seeded from the current object count
     *  for accounts predating V107. */
    @Column(name = "lifetime_project_count", nullable = false)
    private int lifetimeProjectCount;

    /** One-off objects bought and not created yet (V214). The next create at the FREE object cap
     *  spends one and is stamped {@code Project.paidAt}; a plan that has no cap never spends it. */
    @Column(name = "object_credits", nullable = false)
    private int objectCredits;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    @Builder.Default
    private Role role = Role.USER;

    @Column(name = "last_active_at")
    private Instant lastActiveAt;

    /** An access token issued before this is refused: a password reset ends them at once (B-126). */
    @Column(name = "tokens_valid_after")
    private Instant tokensValidAfter;

    /** Device the master last used, parsed from the User-Agent (throttled with
     *  last_active_at). MOBILE/TABLET/DESKTOP/UNKNOWN; null until first seen. */
    @Column(name = "last_device_type", length = 20)
    private String lastDeviceType;

    /** OS the master last used (iOS/Android/Windows/macOS/Linux/ChromeOS); null until seen. */
    @Column(name = "last_os", length = 40)
    private String lastOs;

    /** Soft email verification — new users start false; only "send to client" actions require it. */
    @Column(name = "email_verified", nullable = false)
    @Builder.Default
    private boolean emailVerified = false;

    /** Catalog-template version the user last pulled defaults from. "Add new from
     *  catalog" only offers templates added in a newer version (never re-adds what
     *  the master deleted/renamed). Set to the current version on register/reset. */
    @Column(name = "last_synced_catalog_version", nullable = false)
    @Builder.Default
    private int lastSyncedCatalogVersion = 0;

    /** When the master agreed to the Privacy Policy — set at registration (consent
     *  checkbox) or via the one-time login modal for users who registered before
     *  the checkbox existed. NULL = not yet consented. */
    @Column(name = "consented_to_privacy_at")
    private Instant consentedToPrivacyAt;

    /** When the master confirmed responsibility for entering client data (the
     *  controller/operator distinction). NULL = acknowledgement not accepted yet. */
    @Column(name = "acknowledged_client_data_at")
    private Instant acknowledgedClientDataAt;

    /** When a billing-granted PRO subscription ends. NULL = FREE, or an
     *  admin-granted plan with no expiry (admin owns that — never auto-downgraded).
     *  A successful payment extends it; the daily expiry job downgrades to FREE
     *  once it (+ grace) passes. */
    @Column(name = "plan_expires_at")
    private Instant planExpiresAt;

    /** When the master activated the one-time 5-day PRO trial. NULL = never used;
     *  set once and never cleared (even after the trial lapses to FREE), so the
     *  trial can be claimed at most once and admin can see who tried PRO. */
    @Column(name = "trial_started_at")
    private Instant trialStartedAt;

    /** When he asked us to call and help him set up (V191). NULL = never asked. */
    @Column(name = "help_requested_at")
    private Instant helpRequestedAt;

    /** The number he left for that call (V193) — never printed on a document, unlike {@link #phone}. */
    @Column(name = "help_phone", length = 50)
    private String helpPhone;

    /** When the admin marked the call done (V193). */
    @Column(name = "help_handled_at")
    private Instant helpHandledAt;

    /** Why the help card was offered when he asked for the call (V226) — the admin's call list says it. */
    @Enumerated(EnumType.STRING)
    @Column(name = "help_reason", length = 20)
    private HelpReason helpReason;

    /** Send the app's notifications to his linked Telegram chat too (V226). On by default. */
    @Builder.Default
    @Column(name = "telegram_notify", nullable = false)
    private boolean telegramNotify = true;

    /** «Розмітка на фото» is on for him (V233, iteration-photo-markup) — a beta the admin switches on
     *  per master. Off, the PWA shows nothing of it and the markup writes answer 403. */
    @Builder.Default
    @Column(name = "beta_photo_markup", nullable = false)
    private boolean betaPhotoMarkup = false;

    /** His own number, shared with the bot (V226) — how we reach him. NEVER printed on a document and
     *  never shown to a client, unlike {@link #phone}; it reaches {@link #phone} only by his tap. */
    @Column(name = "contact_phone", length = 32)
    private String contactPhone;

    @Column(name = "contact_phone_at")
    private Instant contactPhoneAt;

    /** Where he works (V219) — the oblast prices will be split by. NULL = not answered yet. */
    @Enumerated(EnumType.STRING)
    @Column(name = "region", length = 30)
    private Region region;

    /** When the home screen last asked him to rate Majstr — answered or «Не зараз» (V218). */
    @Column(name = "review_prompt_at")
    private Instant reviewPromptAt;

    /** When he answered «Чим займаєтесь?» — picked trades or skipped (V193). NULL = not yet asked. */
    @Column(name = "trades_onboarded_at")
    private Instant tradesOnboardedAt;

    /** First-touch referral source for partner rev-share (DIRECT by default; a
     *  partner code like LIGA when the master arrived via a ?ref= link or promo).
     *  Set ONCE at registration, never auto-overwritten — only an admin can edit
     *  it (conflicts / survey leads). Source of truth for future rev-share. */
    @Column(name = "referral_source", nullable = false, length = 40)
    @Builder.Default
    private String referralSource = "DIRECT";

    /** First-touch UTM tags (V114) — the CHANNEL the master arrived through, kept apart from
     *  {@link #referralSource}, which is the PARTNER. Both dimensions are real at once: a master
     *  can follow a partner link from TikTok. Stamped once at registration, never overwritten.
     *  <b>NULL is legitimate</b> ("arrived with no tags") — there is no DIRECT-style sentinel,
     *  because that would merge "no tags" with "a tag that said direct". */
    @Column(name = "utm_source", length = 60)
    private String utmSource;

    @Column(name = "utm_medium", length = 60)
    private String utmMedium;

    @Column(name = "utm_campaign", length = 100)
    private String utmCampaign;

    /** First-touch referrer HOST (V178) — «google.com», never a full URL. Search traffic carries no
     *  UTM, so without it organic visitors were indistinguishable from typed-in ones. NULL = no
     *  referrer. Stamped once at registration, never overwritten. */
    @Column(name = "first_referrer_host", length = 100)
    private String firstReferrerHost;

    /** The PATH of the first page the visitor landed on (V178) — «/kalkulyator-plytky», never the
     *  query. Says which public page brought him. NULL = unknown. Stamped once. */
    @Column(name = "first_entry_path", length = 100)
    private String firstEntryPath;

    /** This master's own personal referral code — the shareable link is
     *  {@code majstr.pro/?ref=m-<referralCode>}. Generated uniquely at registration
     *  (backfilled for existing users in V41). UNIQUE. */
    @Column(name = "referral_code", nullable = false, unique = true, length = 16)
    private String referralCode;

    /** The Google account id this master signs in with (V210); null = he never used Google. */
    @Column(name = "google_sub", length = 255)
    private String googleSub;

    /** The Telegram account this master signs in with (V244): the ID token's numeric {@code id}; null = never. */
    @Column(name = "telegram_id")
    private Long telegramId;

    /** Its @username as Telegram sent it at sign-in (V244). The photo is never kept. */
    @Column(name = "telegram_username", length = 64)
    private String telegramUsername;

    /**
     * He knows a password of his own (V244). An account made through Google or Telegram carries a random one
     * he never sees — then Telegram may not be unlinked while it is his only way in.
     */
    @Column(name = "password_set", nullable = false)
    @Builder.Default
    private boolean passwordSet = true;

    /** The master who invited this one (first-touch via their {@code m-<code>} link
     *  or promo code). Set once at registration, never auto-changed. NULL = not
     *  referred by another master. Drives the referral reward on this user's first
     *  payment. */
    @Column(name = "referred_by_user_id")
    private UUID referredByUserId;

    /** Period auto-renew recharges with — the one the master bought while opting in
     *  ({@code MONTH} → 299/30d, {@code HALF_YEAR} → 1494/180d, {@code YEAR} → 2748/360d).
     *  NULL when auto-renew is off. Set on the tokenizing checkout so a 6-month or annual
     *  subscription renews for the same span, not one month. */
    @Enumerated(EnumType.STRING)
    @Column(name = "renew_period", length = 20)
    private BillingPeriod renewPeriod;

    /** Auto-renewal of a billing-granted PRO. When true and a card token is stored,
     *  the scheduled job charges the saved card before {@code planExpiresAt}. The
     *  master can disable it in one tap (token kept for quick re-enable). */
    @Column(name = "auto_renew", nullable = false)
    @Builder.Default
    private boolean autoRenew = false;

    /** monobank card token for merchant-initiated auto-renew charges. SENSITIVE —
     *  never logged (excluded from toString), never returned by any API. */
    @Column(name = "card_token", length = 255)
    private String cardToken;

    /** Masked PAN for display only (e.g. {@code 424242****4242}). Safe to show. */
    @Column(name = "card_mask", length = 40)
    private String cardMask;

    /** The monobank wallet id we generated to tokenize the card at checkout. */
    @Column(name = "wallet_id", length = 64)
    private String walletId;

    /** When the T-3 auto-renew reminder was sent for the current period — cleared
     *  on every extension so exactly one reminder goes out per cycle. */
    @Column(name = "renew_reminder_sent_at")
    private Instant renewReminderSentAt;

    /**
     * When the "your trial is ending" reminder last went out.
     *
     * <p>Compared against TODAY, not against the billing cycle — unlike {@link #renewReminderSentAt}
     * this reminder repeats, once a day over the trial's last three days. A trial running out is
     * the master losing features he is actively using, and that is worth saying more than once;
     * the field exists so a job restart on the same day cannot say it twice.</p>
     */
    @Column(name = "trial_reminder_sent_at")
    private Instant trialReminderSentAt;

    /** When «PRO закінчується» last went out for a non-trial term (V200, PlanEndingReminderService). */
    @Column(name = "plan_ending_reminded_at")
    private Instant planEndingRemindedAt;

    /** «Не надсилати мені такі листи» from a broadcast (V180). Transactional mail ignores it. */
    @Column(name = "broadcast_opt_out_at")
    private Instant broadcastOptOutAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        if (id == null) {
            id = UUID.randomUUID();
        }
        if (plan == null) {
            plan = Plan.FREE;
        }
        if (role == null) {
            role = Role.USER;
        }
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
