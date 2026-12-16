# «Що нового» after an update (PWA 1.111.0, PWA-only)

- **Status:** ✅ shipped with [iteration-public-pages.md](iteration-public-pages.md) (one push, owner's OK 2026-12-16).
- **Migration:** none. **Backend:** none (CLAUDE.md rule only).

## Goal (masters via the owner, 2026-12-15)

«Кожен раз бачимо "Оновити застосунок", а що саме оновилось — інформації немає.» A place to read what changed.

## What shipped
- **`src/features/whatsNew/releases.ts`** — one entry per version, newest first: ≤ 3 points in the master's words
  (`whatsNew.items.<id>`, uk + en), an optional `to` for «Подивитися», or `technical: true` for fixes only.
  History starts at 1.109.0 (progress on the object card); 1.110.0 is technical.
- **Small things are never points (owner, 2026-12-15):** a reworded text, a renamed button, fixes. Beside real points
  they are one grey line «та дрібні покращення й виправлення» (`minor: true`, or a skipped `technical` release);
  a release of only small things is `technical: true` — no sheet. Expect a sheet every week or two, not per update.
- **`whatsNew.ts`** — `decide(current, seen, createdAt, now)`:
  - a brand-new account (< 24 h) is never told — its version is remembered silently (it saw no older one);
  - a master who never had the sheet (first run of 1.111.0) is told about the CURRENT release only;
  - otherwise every non-technical release after `seen` up to the current one, newest first, capped at 3;
  - a fixes-only update is remembered silently. `seen` is per user, in localStorage
    (`majstr.whatsNew.seen.<userId>`); blocked storage only means the sheet may come back once.
- **`WhatsNewSheet`** on the home screen only — reached past «Чим займаєтесь?», and no «Що далі?» sheet opens
  there, so it never lands on top of onboarding. It also waits while «Ваш каталог оновлено» / «Ринкова ціна змінилась»
  (`CatalogUpdateNotice`, mounted app-wide) is on screen and follows once it is closed — `useCatalogNoticeOpen`,
  the same query, a failed load never blocks it; the calculator's «Створити обʼєкт…?» waits the same way. Found
  on the 375 px look (2026-12-16): the two sheets stacked. Closing it any way counts as seen; «Подивитися» closes and goes.
- **Profile → «Версія застосунку»** is now a button (sub-line «Що нового») opening the history of the last 10
  releases with points. A point may read shorter there (`whatsNew.inHistory.<id>`, falling back to the sheet's
  text): «…у Профілі, рядок «Версія застосунку»» is dropped in the history the master is already reading (owner,
  2026-12-16; PWA 1.111.1, technical).
- **The rule**, in both CLAUDE.md files: every version bump adds its entry; `releases.test.ts` fails the gate when
  package.json's version has none, when an entry has > 3 points, or a point lacks its uk or en text.

## Not changed / confirmed
- The update banner itself is unchanged: before «Оновити» the running (old) build cannot know the new build's
  notes, so they are shown right after the update instead.

## Text for the Telegram channel (1.111.0)
- Після оновлення тепер видно, що саме змінилось. Усі зміни — у Профілі, рядок «Версія застосунку».
- На сайті зразки кошторису й акта тепер можна завантажити в PDF — покажіть клієнту, як виглядатиме документ.
- (сірим) та дрібні покращення й виправлення

## Tests
- `releases.test.ts` (the rule; order; ≤ 3; uk + en; `decide` — new account, first run, seen, technical, several
  skipped releases, numeric version compare). `WhatsNewSheet.test.tsx` (new master sees nothing and is remembered;
  same version sees nothing; points + one «Подивитися» only where there is a `to`); `WhatsNewSheet.catalogNotice.test.tsx` (waits behind a catalog notice);
  `CalcCarryHandler.test.tsx` (the question waits the same way).
