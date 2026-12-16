# «Акт з КЕП для компанії» — a hint on the master's act screen (PWA 1.112.1, PWA-only)

- **Status:** ✅ code + tests, not pushed (owner's OK pending).
- **Migration:** none. **Backend:** none.

## Goal (owner, 2026-12-16)

Masters who work for companies ask for an act with legal force (КЕП / Дія.Підпис). No integration yet — a
working road instead: the PDF from Majstr, signed in Diia.

## What shipped

- `ActNextStep` («Що далі?» at the end of the act, where the PDF is on every status — draft, sent, signed,
  rejected, a new one): one grey line under the actions, «Потрібен акт з КЕП для компанії? Завантаж PDF і
  підпиши його в Дії →» → https://diia.gov.ua/services/pidpisannya-dokumentiv (new tab,
  `rel="noopener noreferrer"`), and an ⓘ (`InfoPopover`): «Підтвердження в Majstr фіксує, хто й коли прийняв
  роботу. Компанії зазвичай просять акт, підписаний КЕП…». Never says a Majstr confirmation is a qualified
  signature (the «Підтвердити приймання робіт» rule). Not in the client's portal, not in the PDF.
- PostHog `act_kep_hint_click` — no properties, only that it happened.
- uk + en; «Що нового» 1.112.1: «Акт для компанії: підказка, як підписати його КЕП у Дії.»

## Tests

`ActNextStep.test.tsx`: the link on every status with its href/target/rel; the tap tracked with no data; the
popover says what a Majstr confirmation records and never «юридична сила».
