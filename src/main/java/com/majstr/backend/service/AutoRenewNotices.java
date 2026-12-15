package com.majstr.backend.service;

import com.majstr.backend.email.EmailService;
import com.majstr.backend.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Everything auto-renew tells a master (iteration-auto-renew-2): the letter as before AND the same news
 * through {@link MasterNotifier} (push + Telegram). The words live here so the charge job, the webhook
 * and the card capture say the same thing. Nothing here carries a token or a full card number — only the
 * mask monobank printed.
 */
@Component
@RequiredArgsConstructor
public class AutoRenewNotices {

    private static final ZoneId KYIV = ZoneId.of("Europe/Kyiv");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final String PROFILE = "/profile";

    private final EmailService emailService;
    private final MasterNotifier masterNotifier;

    /** T-3: what, when, how much, and how to switch it off. */
    public void reminder(User user, Instant chargeDate, BigDecimal amount) {
        emailService.sendRenewReminderEmail(user, chargeDate, amount);
        String title = "Автопродовження PRO " + date(chargeDate);
        String body = date(chargeDate) + " спишемо " + money(amount) + card(user)
                + ". Вимкнути можна в Профілі → Підписка.";
        notify(user, title, body, "🔁 ");
    }

    /** A charge went through. */
    public void renewed(User user, BigDecimal amount) {
        emailService.sendRenewReceiptEmail(user, user.getPlanExpiresAt(), amount);
        String title = "PRO продовжено до " + date(user.getPlanExpiresAt());
        String body = "Списано " + money(amount) + card(user) + ". Вимкнути можна в Профілі → Підписка.";
        notify(user, title, body, "✅ ");
    }

    /**
     * A charge failed. {@code retriesLeft} > 0: we will try again; 0: we stopped, PRO holds until
     * {@code accessUntil} and the master can pay by hand from the profile.
     */
    public void chargeFailed(User user, BigDecimal amount, Instant accessUntil, int retriesLeft) {
        emailService.sendRenewFailedEmail(user, accessUntil, amount);
        String title = "Не вдалося списати " + money(amount);
        String body = retriesLeft > 0
                ? "Спробуємо ще раз. PRO діє до " + date(accessUntil)
                        + ". Якщо картка змінилась — оплатіть у Профілі → Підписка."
                : "Більше не пробуємо. PRO діє до " + date(accessUntil)
                        + " — оплатіть у Профілі → Підписка, щоб не перейти на FREE.";
        notify(user, title, body, "⚠️ ");
    }

    /**
     * The checkout asked to save the card and monobank did not — the box did nothing; say so.
     * {@code paidInApp}: he paid in the monobank app, which never saves a card — say what to choose next time.
     */
    public void cardNotSaved(User user, boolean paidInApp) {
        String title = "Автопродовження не ввімкнулося";
        String until = user.getPlanExpiresAt() != null ? " PRO діє до " + date(user.getPlanExpiresAt()) + "." : "";
        String body = paidInApp
                ? "Оплата через застосунок monobank не зберігає картку." + until
                        + " Наступного разу оплатіть карткою, Apple Pay чи Google Pay."
                : "Картку не вдалося зберегти." + until + " Наступну оплату можна зробити в Профілі → Підписка.";
        notify(user, title, body, "⚠️ ");
    }

    private void notify(User user, String title, String body, String icon) {
        masterNotifier.notify(user, new MasterNotifier.Notice(title, body, PROFILE, icon + title + ". " + body));
    }

    private static String card(User user) {
        return user.getCardMask() == null ? "" : " з картки " + user.getCardMask();
    }

    static String date(Instant instant) {
        return DATE.format(instant.atZone(KYIV));
    }

    private static String money(BigDecimal amount) {
        return amount.stripTrailingZeros().toPlainString() + " ₴";
    }
}
