# Tasks and notes — one entry, one sheet (2026-12-02, PWA `c4d7905` 1.99.0, PWA-only)

**The owner:** «є от в нас Швидкий запис: що треба зробити? — це на головній, дальше в меню обєкта є — Що
треба зробити і ще одне меню в обєкта — Нотатки, як на мене це все дуже плутає». Three names that read as
one thing. No data, no backend and no bot behaviour changed.

## What the three were

- **Home «Швидкий запис: що треба зробити?»** — «Вхідні» (`InboxHomeStrip`, majster-bot): free text or
  dictation, filed by AI into tasks, notes, the shopping list, an estimate, an expense or income; what it
  cannot file waits there. The same door as the Telegram bot. Not a list of its own.
- **Object ⋮ → «Що треба зробити»** — object tasks with a done tick (`TasksSheet`).
- **Object ⋮ → «Нотатки»** — reference with no tick: a contact, where the keys are (`NotesSheet`).

## What changed

- **Home row** reads «✍️ Запиши — розкладу по обʼєктах» (📥 «Вхідні — чекає розбору» while something
  waits, unchanged). «Запиши чи надиктуй — …» was cut off at 375 px; the mic is inside.
- **Object ⋮**: one «📋 Задачі й нотатки», counting only what is there — «☑️ 2 · 📝 1», «📝 1», or no count.
  «· 0 · 1» (the first cut) read as a riddle.
- **One sheet** `TasksNotesSheet`: `TasksSection` on top (field + «Додати», ticks, «Зроблено · N»),
  `NotesSection` under it («+ Нотатка», the same form). Both empty → one hint at the top
  (`tasksNotes.emptyText`), the halves stay silent (`quiet`); otherwise each half has a one-line empty text.
  Read-only on a closed object, as before.
- **Modal** (every sheet): only the panel's OWN fields make it ask «Скасувати зміни?» — React bubbles a
  sheet-on-a-sheet's input through the portal, so a saved note form left the sheet under it asking. And a
  field marked `data-empty-is-clean` (the task field: sent and cleared by «Додати») counts only while it
  holds text — a tap past the sheet after adding a task asked about a task already saved (this was so in
  the old tasks sheet too). Unsent text in it still asks.

## Not done

- Nothing removed: whether masters write notes/tasks by hand at all (vs the bot and «Вхідні») is a prod
  query nobody has run yet; decide on that before dropping either.
