# «Помічник» — тексти: було → стало

**Статус:** застосовано 2026-12-24 після ОК власника, з його винятками: №1 «{{month}}: {{count}} … клієнтам, перевірка
додала {{sum}}»; №6 лишився «Запамʼятав: …» (без «Моя помилка»); №10 лишився «Ціну надіслано!»; №11 «Перевірка додала вам
+{{sum}}»; №15 «Клієнт погодився»; №16 лишився «Завтра»; №26 «Доступно в плані {2}.»; assumedLine «типовий розмір —
натисніть на назву, щоб змінити», assumed «… Змінити: натисніть на назву.»; «Поставте Majstr на телефон / компʼютер»;
«Що нового»: «Перевірка» додана до assistantSend, не замість; error.limit.projects — без поради «видаліть непотрібний
обʼєкт». FORGOT тепер має «чому» (див. iteration-assistant-6, прохід наживо, п. 5).

Тон (власник): друг-напарник, на «ви»; спершу користь, потім дія; порада каже чому; коротко, без повчань, лестощів і
технічних слів; не обіцяти того, чого застосунок не робить; uk і en однакові за структурою. Плюс: ≤ 2 коротких речення;
ім'я — не більше разу на екран і без вгаданого кличного; «Моя помилка, запамʼятав» — лише коли справді збережено.

Ключ — у `majstr-pwa/src/locales/uk.json` (en — той самий ключ в `en.json`); для тексту в коді чи на бекенді — файл і рядок.
У колонці «стало» — uk, нижче en. Позначка ⚠ — сумнів, питання наприкінці.

## Що міняється

| № | екран | ключ у uk.json (або файл і рядок) | було | стало | чому |
|---|---|---|---|---|---|
| 1 | Картка на головній | `assistant.home.monthAdded_one/_few/_many/_other` | {{month}}: {{count}} ціна клієнтам, забутого додано на {{sum}} (… ціни … / … цін … / … ціни …) | `_one`: {{month}}: {{count}} ціна клієнтам, після перевірки додано {{sum}}; `_few`/`_other`: {{month}}: {{count}} ціни клієнтам, після перевірки додано {{sum}}; `_many`: {{month}}: {{count}} цін клієнтам, після перевірки додано {{sum}} ⚠<br>en: `_one`: {{month}}: {{count}} price to clients, {{sum}} added after the check; `_other`: {{month}}: {{count}} prices to clients, {{sum}} added after the check | Сума рахує прийняті FORGOT **і** CHEAP (`AssistantService.addedByCheck`) — «забутого» неправда, коли піднято занижену ціну. en «added for {{sum}}» звучало криво. |
| 2 | Розкажіть | `assistant.entry.text` | Адреса, що робити — і одразу ціна для клієнта | Адреса, що робити — і одразу ціна для клієнта за вашими цінами<br>en: Address, what to do — and a client price at your prices right away | «за вашими цінами» — чому цій ціні можна вірити. |
| 3 | Розкажіть | `assistant.tell.choiceReadOnly` | Лише перегляд — сюди кошторис не додати | Лише перегляд на безкоштовному плані — сюди кошторис не додати<br>en: View only on the free plan — an estimate can't be added here | Додано «чому» (`ObjectWriteGuard` = лише понад FREE-ліміт). |
| 4 | Ціна | `assistant.price.approximate` | Орієнтовна ринкова ціна, бо в каталозі своєї немає: {{names}}. Змінити можна в кошторисі. | Своєї ціни в каталозі нема — поставив орієнтовну ринкову: {{names}}. Змінити можна в кошторисі.<br>en: Your catalog has no price — used the approximate market one: {{names}}. Change it in the estimate. | Спершу причина, далі що зроблено. |
| 5 | Ціна | `assistant.price.rememberPrice` (галочка під питанням ціни, лише для роботи, якої нема в каталозі) | Запамʼятати ціну в каталозі | Запамʼятати ціну в каталозі — більше не спитаю<br>en: Save the price to the catalog — I won't ask again | Додано «чому» — економія часу наступного разу. |
| 6 | Ціна | `assistant.price.taught` (тост, лише коли пару слів збережено) | Запамʼятав: «{{words}}» — це «{{name}}» | Моя помилка, запамʼятав: «{{words}}» — це «{{name}}»<br>en: My mistake, noted: “{{words}}” means “{{name}}” | Формула власника; тост показується лише при `done.words` — отже, справді збережено. |
| 7 | Перевірка / «Друге око» | `assistant.check.teaser_one/_few/_many/_other` | Ще {{count}} підказка ≈ {{sum}} — у PRO. (підказки / підказок / підказки) | `_one`: ≈ {{sum}} ще в {{count}} підказці — у PRO.; `_few`/`_other`: ≈ {{sum}} ще в {{count}} підказках — у PRO.; `_many`: ≈ {{sum}} ще в {{count}} підказках — у PRO.<br>en: `_one`: ≈ {{sum}} more in {{count}} hint — in PRO.; `_other`: ≈ {{sum}} more in {{count}} hints — in PRO. | Гривні першими. |
| 8 | Перевірка / «Друге око» | **сервер** CHEAP `detail` — `majstr-backend/src/main/java/com/majstr/backend/service/SecondEyeService.java:389` | у вас {ціна}, в області зазвичай {медіана} ({N} майстрів) | у вас {ціна}, у вашій області зазвичай {медіана} ({N} майстрів)<br>en: yours {price}, usually {median} in your oblast ({N} masters) | Уже каже «чому»; «у вашій» — щоб не гадати, яка область. |
| 9 | Перевірка / «Друге око» | **сервер** MISMATCH `detail` — `majstr-backend/src/main/java/com/majstr/backend/service/SecondEyeService.java:442` | рахує {q} м², а плитки {tiles} м² | тут {q} м², а плитки {tiles} м²<br>en: {q} m² here, but {tiles} m² of tile | «рахує» — незрозуміло, хто рахує. |
| 10 | Готово | `assistant.done.title` | Ціну надіслано! | Ціну надіслано ⚠<br>en: Price sent | Без оклику — спокійний тон напарника. ⚠ Для «Текст»/PDF ми не бачимо, чи він справді надіслав. |
| 11 | Готово | `assistant.done.added` (лише коли > 0) | Ви додали забуте: +{{sum}} | Ви додали після перевірки: +{{sum}} ⚠<br>en: You added after the check: +{{sum}} | Сума = прийняті FORGOT **і** CHEAP (`addedByCheck`): «забуте» неправда, коли піднято занижену ціну. «Ви додали» лишаємо — рішення було його. |
| 12 | «Помічник запамʼятав» | `assistant.memory.rowSub` | Ваші слова і поради, які ви вимкнули | Ваші слова і поради, яких більше не показую<br>en: Your words and the tips I no longer show | «вимкнули» — неправда: окремого вимикача нема, підказка ховається сама після трьох «Лишити». |
| 13 | «Помічник запамʼятав» | `assistant.memory.wordsHint` | Так ви називаєте роботи з каталогу — Помічник бере саме їх. | Так ви називаєте роботи з каталогу — за цими словами беру потрібний рядок без перепитувань.<br>en: This is how you name jobs from your catalog — with these words I take the right line without asking. | «Чому» — економія часу; перша особа, як скрізь у «Помічнику» («візьму», «запамʼятаю»). |
| 14 | «Нагадати клієнту» — мітки для майстра | `nudges.viewed` | відкрив {{when}}, не підписав | відкрито {{when}}, не підписано ⚠<br>en: opened {{when}}, not signed | Клієнтом може бути жінка — безособова форма не вгадує рід. |
| 15 | «Нагадати клієнту» — мітки для майстра | `nudges.agreed` | Він погодився | Клієнт погодився ⚠<br>en: The client agreed | «Він» вгадує рід; `agreeTitle` уже каже «Клієнт». |
| 16 | «Нагадати клієнту» — мітки для майстра | `nudges.tomorrow` | Завтра | Нагадати завтра<br>en: Remind me tomorrow | Одне слово не каже, що станеться. |
| 17 | «Нагадати клієнту» — мітки для майстра | `nudges.settings.title` | Підказки | Нагадування<br>en: Reminders | uk і en розходились; «Підказки» вже зайняті «Перевіркою». |
| 18 | Тексти нагадувань — push і Telegram | CLIENT_SILENT push, текст — `majstr-backend/src/main/java/com/majstr/backend/service/nudge/NudgeService.java:209` | Ціну надіслано {ago} — відповіді ще нема. [Клієнт відкривав її, але не підписав.] | Ціну надіслано {ago}, відповіді нема[, клієнт відкривав, але не підписав]. Готовий текст нагадування — в Majstr.<br>en: Price sent {ago}, no reply[; the client opened it but didn't sign]. A ready reminder is in Majstr. | ≤ 2 речення навіть з «відкривав»; дія — і чому варто відкрити: текст уже складено. |
| 19 | Тексти нагадувань — push і Telegram | ACT_NOT_SIGNED push, текст — `majstr-backend/src/main/java/com/majstr/backend/service/nudge/NudgeService.java:214` | Акт надіслано {ago} — клієнт ще не підтвердив приймання робіт. | Акт надіслано {ago}, клієнт ще не підтвердив. Готовий текст нагадування — в Majstr.<br>en: Act sent {ago}, not confirmed yet. A ready reminder is in Majstr. | Додано дію. |
| 20 | Тексти нагадувань — push і Telegram | CLIENT_OWES push, текст — `majstr-backend/src/main/java/com/majstr/backend/service/nudge/NudgeService.java:217` | Роботу закрито {ago}, а розрахунку ще нема. | Роботу закрито {ago}, розрахунку ще нема. Готовий текст нагадування — в Majstr.<br>en: Work closed {ago}, no payment yet. A ready reminder is in Majstr. | Додано дію. |
| 21 | Тексти нагадувань — push і Telegram | CLIENT_OWES Telegram — `majstr-backend/src/main/java/com/majstr/backend/service/nudge/NudgeService.java:218` | 🔔 Оплата ще не надійшла: роботу закрито {ago}. | 🔔 Оплата ще не надійшла: роботу закрито {ago}. Нагадати — в Majstr.<br>en: 🔔 Payment not received: work closed {ago}. Remind them in Majstr. | Єдиний з трьох без дії. |
| 22 | «Що нового» 1.117.0 | `whatsNew.items.assistantTell` | Розкажіть про роботу голосом — отримаєте ціну для клієнта. | Розкажіть про роботу голосом — отримаєте ціну для клієнта за вашими цінами.<br>en: Tell about the job by voice — get a price for the client at your prices. | «за вашими цінами» — чому цій ціні вірити. |
| 23 | «Що нового» 1.117.0 | `whatsNew.items.assistantSketch` | PRO: з ескізу замірів — одразу кошторис по кімнатах. Відмітьте, що робите, відповідайте «Так» чи «Ні» — кількості з ескізу, ціни ваші. | PRO: кошторис по кімнатах прямо із замірів — кількості з ескізу, ціни ваші.<br>en: PRO: an estimate room by room straight from the measurements — quantities from the sketch, your prices. | Друге речення — інструкція з назвами кнопок; він побачить її на екрані. |
| 24 | Порожні стани й помилки «Помічника» | `assistant.tell.emailConfirmed` | Я підтвердив — скласти ціну | Пошту підтверджено — скласти ціну<br>en: Email confirmed — make the price | Без роду («підтвердив/ла»). |
| 25 | Порожні стани й помилки «Помічника» | `assistant.memory.wordsEmpty` / `mutedEmpty` | (див. розділ 7) | — | — |
| 26 | Порожні стани й помилки «Помічника» | **сервер** `error.feature.unavailable` (403: «Так» на підказці-тизері, заміри без PRO) — `majstr-backend/src/main/resources/messages.properties:180` | Функція {0} недоступна на плані {1}. Доступно у плані {2} або вищому. | Це є в плані {2}. ⚠<br>en: This is in the {2} plan. | `{0}` і `{1}` підставляються як коди (`SECOND_EYE`, `FREE`) — технічні слова на екрані. Без коду їх не перекласти, тож прибираємо з тексту. ⚠ Ключ спільний для всіх функцій. |

## Тексти, які свідомо не змінено

Уже відповідають правилу (у дужках — екран; en — як зараз або як у примітці):

- (Картка на головній) `assistant.home.label`: «Помічник» (en: Assistant) — aria-мітка картки.
- (Картка на головній) `assistant.home.price`: «Порахувати ціну» (en: Make a price) — Дія, по яку він прийшов.
- (Картка на головній) `assistant.home.priceExample.TILING` / `PAINTER` / `ELECTRICAL` / `PLUMBING`: ««ванна 2 на 2, плитка на стіни» / «кімната, стіни 40 квадратів, шпаклівка й фарба» / «квартира, 12 розеток, штроби 30 метрів» / «санвузол: унітаз, умивальник, два змішувачі»» (en: без змін (“bathroom 2 by 2, tiles on the walls” …)) — Приклад під його ремесло показує, як говорити, — перша спроба коротша.
- (Картка на головній) `assistant.home.note`: «Записати» (en: Note down) — Одне дієслово; що буде — видно з прикладу.
- (Картка на головній) `assistant.home.noteExample`: ««купити клей, 6 мішків»» (en: “buy tile glue, 6 bags”) — Показує, що сюди йдуть дрібниці на потім, а не ціна.
- (Картка на головній) `assistant.home.waiting_one/_few/_many/_other`: «{{count}} запис чекає розбору / записи чекають / записів чекають / запису чекають» (en: `_one`: {{count}} note waits to be sorted; `_other`: {{count}} notes wait to be sorted) — aria до числа на кнопці; факт.
- (Картка на головній) `assistant.home.month_one/_few/_many/_other`: «{{month}}: {{count}} ціна клієнтам / ціни / цін / ціни клієнтам» (en: `_one`: {{month}}: {{count}} price to clients; `_other`: {{month}}: {{count}} prices to clients) — Факт з його даних; показується лише від першої ціни за місяць.
- (Картка на головній) `assistant.resume.newObject`: «Новий об'єкт» (en: New project) — Мітка.
- (Картка на головній) `assistant.resume.tell`: «Слова збережено — лишилось скласти ціну» (en: Words saved — the price is next) — Каже, що нічого не втрачено, і що далі.
- (Картка на головній) `assistant.resume.price` / `check` / `checkOpen` / `send`: «Ціну складено — лишилось перевірити й надіслати / Перевірено — лишилось надіслати клієнту / Лишилось вирішити підказки й надіслати / Лишилось надіслати клієнту» — Один крок до кінця — факт і дія.
- (Картка на головній) `assistant.resume.continue`: «Продовжити — крок {{n}} з {{total}}» (en: Continue — step {{n}} of {{total}})
- (Картка на головній) `assistant.resume.dismiss`: «Прибрати» (en: **Dismiss** (було «Put away»)) — en «Put away» — не про картку на екрані.
- (Розкажіть) `assistant.title`, `stepOf`, `backTo`, `steps.*`: «Помічник / Крок {{n}} з {{total}} / Назад на «{{step}}» / Розкажіть · Ціна · Перевірка · Клієнту» — Навігація.
- (Розкажіть) `assistant.entry.title`: «Розкажіть — я заповню» (en: Tell me — I'll fill it in) — Коротко про економію часу.
- (Розкажіть) `assistant.entry.write` / `writeHint` / `orByHand` / `inObject`: «Написати / те саме, текстом / або заповніть самі / Розказати — складу кошторис» — Мітки.
- (Розкажіть) `assistant.tell.title` / `titleObject` / `kickerNew` / `kickerObject`: «Розкажіть про об'єкт / Розкажіть, що зробити / Новий об'єкт / Обʼєкт»
- (Розкажіть) `assistant.tell.howTitle`: «Говоріть, як пояснили б клієнту» (en: Speak as you would to the client) — Скорочує спробу.
- (Розкажіть) `assistant.tell.howText` / `howTextObject`: «Де, що робимо, розміри. Ціни візьму з вашого каталогу. / Що робимо і розміри. Ціни візьму з вашого каталогу.» (en: Where, what we do, the sizes. I'll take the prices from your catalog. / (Object — без змін)) — Каже, звідки ціни. en `howText` вирівняно з `howTextObject` (обидва «I'll take…»).
- (Розкажіть) `assistant.tell.placeholderVoice*` / `placeholderText*`: «Натисніть мікрофон і говоріть: «Садова 14, ванна два на два…» / Напр.: Садова 14, ванна 2 на 2…» — Приклад = швидше.
- (Розкажіть) `assistant.tell.example`: «Спробувати на прикладі» (en: Try an example) — Пройти кроки, не вигадуючи об'єкт.
- (Розкажіть) `assistant.tell.examplePhrase.TILING` / `PAINTER` / `ELECTRICAL` / `PLUMBING`: «Ванна. Демонтаж плитки 25 квадратів… / Кімната. Шпаклювання стін 40 квадратів… / Квартира. Штроби під кабель 30 метрів… / Санвузол. Демонтаж унітазу…» — Готова фраза під його ремесло; це приклад, а не його дані.
- (Розкажіть) `assistant.tell.keyboardMic` / `micSilent`: «Можна диктувати: натисніть 🎤 на клавіатурі. / Нічого не почув — натисніть мікрофон і говоріть.» — Причина + дія.
- (Розкажіть) `assistant.tell.hearing` / `fieldLabel` / `speak` / `stop` / `tapToSpeak` / `listening` / `rather` / `more` / `submit` / `working`: «Чую / Що робимо / Говорити / Зупинити запис / Натисніть і говоріть / Слухаю… натисніть, коли закінчите / Краще напишу / Додати ще голосом / Скласти ціну › / Складаю ціну…» — Мітки й стани.
- (Розкажіть) `assistant.tell.workingHint`: «Беру ціни з вашого каталогу — кілька секунд.» (en: Taking prices from your catalog — a few seconds.) — Скільки чекати і звідки ціни.
- (Розкажіть) `assistant.tell.whereLabel` / `whereNew` / `whereExisting` / `noObjects`: «Куди / Новий обʼєкт / У наявний / Поки нема обʼєктів у роботі.»
- (Розкажіть) `assistant.tell.choiceTitle` / `choiceInto` / `choiceNew` / `choiceScreen`: «Це один з ваших обʼєктів? / Додати в «{{name}}» / Ні, новий обʼєкт / Куди додати кошторис?» — Питає, а не плодить дубль.
- (Ціна) `assistant.price.title` / `worksLabel` / `materialsApart` / `whatsIn` / `sections_*`: «Ціна для клієнта / Роботи, з вашими цінами / Матеріали окремо / Що входить / {{count}} розділ…»
- (Ціна) `assistant.price.assumed`: «Не сказали, яка — взяв: {{names}}. Змінити можна в кошторисі.» — Чесно: сервер бере найчастіший у нього розмір, інакше найдешевший, — і не каже, який випадок. Сказати «вашу звичну» без правки коду не можна.
- (Ціна) `assistant.price.assumedLine`: «типовий розмір, інший — у кошторисі» (en: typical size, change it in the estimate)
- (Ціна) `assistant.price.questionsTitle_*`: «Ще {{count}} число — і ціна готова (числа / чисел / числа)» — Скільки лишилось = час.
- (Ціна) `assistant.price.askQuantity` / `askPrice` / `quantityOf`: «скільки, {{unit}}? / ціна за {{unit}}? / Скільки — {{name}}»
- (Ціна) `assistant.price.suggestedFrom` / `suggestedMarkup`: «Як у «{{name}}» — перевірте й додайте. / З розмітки на фото — перевірте й додайте.» — Каже, звідки число.
- (Ціна) `assistant.price.add` / `skip` / `openEstimate` / `next`: «Додати / Не треба / Відкрити повний кошторис / Далі — перевірити ›»
- (Ціна) `assistant.price.skipTitle` / `skipText` / `skipBack` / `skipGo`: «Без числа / Ці роботи не ввійдуть у ціну: / Повернутись / Далі без них» — Попереджає про втрату грошей.
- (Ціна) `assistant.price.fromCatalog`: «Вибрати з каталогу» (en: Pick from the catalog)
- (Ціна) `assistant.price.teachHint` (поки «Помічник запамʼятав» порожній): «Не та робота? Натисніть на назву — запамʼятаю.» (en: Wrong job? Tap its name — I'll remember.) — Причина й дія в одному. ⚠ «запамʼятаю» правда, коли з фрази були слова для цього рядка; без слів сервер лише замінює (`taught() == false`).
- (Ціна) `assistant.price.pickTitle` / `pickFor` / `notThisWork`: «Яка це робота? / Замість «{{name}}» — виберіть зі свого каталогу. / Це не та робота: {{name}}» — Шторка вибору і aria.
- (Ціна) `assistant.price.replaced` (тост, слів не було — нічого не збережено): «Замінено» (en: Replaced) — «Запамʼятав» тут було б неправдою.
- (Ціна) `assistant.price.undo`: «Скасувати» (en: Undo)
- (Ціна) `assistant.price.empty`: «Поки жодної позиції — підставте числа вище.» (en: No lines yet — fill in the numbers above.) — en «put the numbers» — криво.
- (Перевірка / «Друге око») `assistant.check.title` / `total`: «Перевірка / Роботи зараз»
- (Перевірка / «Друге око») `assistant.check.kinds.FORGOT` / `CHEAP` / `MISMATCH`: «Схоже, забули / Дешевше за ринок / Не сходиться»
- (Перевірка / «Друге око») `assistant.check.teaserNoSum_*`: «Ще {{count}} підказка — у PRO. (…)» — Суми нема — не вигадуємо.
- (Перевірка / «Друге око») `assistant.check.acceptAll_*`: «Додати {{count}} підказку / Додати всі {{count}} підказки / підказок / підказки»
- (Перевірка / «Друге око») `assistant.check.quantity` / `howMany` / `perUnit`: «Скільки: {{name}} / ? / {{price}} за {{unit}}»
- (Перевірка / «Друге око») `assistant.check.yes` / `keep` / `added` / `left` / `next`: «Так / Лишити / ✓ Додано в кошторис / Лишили як є / Далі — клієнту ›»
- (Перевірка / «Друге око») **сервер** FORGOT `detail` (`SecondEyeService.forgot`, зараз `null`) — `majstr-backend/src/main/java/com/majstr/backend/service/SecondEyeService.java:295`: «— (картка: назва з його каталогу + сума, без пояснення)» — Правило «порада каже чому» без коду не виконати: сервер не шле `detail` для FORGOT. Текст на картці лишаємо; пояснення («є у вашому каталозі, тут нема · N м² — як підлога») — лише після правки `Found.detail`.
- (Перевірка / «Друге око») **сервер** `title` підказок — `majstr-backend/src/main/java/com/majstr/backend/service/SecondEyeService.java:295` (FORGOT), `:389` (CHEAP), `:442` (MISMATCH): «назва з його каталогу / рядка» — Його ж слова.
- (Клієнту) `assistant.send.title` / `format` / `formats.*` / `preparing`: «Клієнту / Як надіслати / Текст · PDF / Готую…»
- (Клієнту) `assistant.send.kicker`: «Як ви звикли — у месенджер» (en: The way you're used to — a messenger) — Каже, чому текст: так він уже працює.
- (Клієнту) `assistant.send.pdfCard`: «PDF кошторису — з вашим іменем і телефоном.» — Що побачить клієнт.
- (Клієнту) `assistant.send.linkTitle`: «Додати посилання для підпису»
- (Клієнту) `assistant.send.linkHint`: «Клієнт підтвердить ціну одним дотиком — і потім не скаже «ми так не домовлялись».» — Користь у грошах, одне речення.
- (Клієнту) `assistant.send.share` / `copy` / `copied` / `shareFailed`: «Надіслати (Viber, Telegram…) / Скопіювати текст / Скопійовано — вставте в чат з клієнтом / Не вдалося — спробуйте «Скопіювати текст»» — Дія + що далі.
- (Клієнту) `assistant.send.exampleTitle`: «Це приклад — клієнту не надсилається» (en: This is an example — it doesn't go to a client) — Знімає страх «надішлю комусь».
- (Клієнту) `assistant.send.exampleText`: «Ціну складено на навчальному обʼєкті. Розкажіть про свою роботу — і ціну можна буде надіслати клієнту.» (en: The price was made on the training project. Tell me about your own job — and that price can go to a client.) — en «Tell about» — неграмотно; «object» → «project», як скрізь.
- (Клієнту) `assistant.send.exampleOwn`: «Розповісти про свою роботу» (en: Describe my job) — en «Tell about my job» — неграмотно.
- (Готово) `assistant.done.took` / `tookSketch` + `minutes` / `seconds`: «Від першого слова — / Від замірів до клієнта — / {{m}} хв {{s}} с / {{s}} с» — Час — друга користь, факт.
- (Готово) `assistant.done.ready` / `object` / `estimate` / `toObject`: «Уже готово / Об'єкт «{{name}}» / Кошторис на {{sum}} / До об'єкта» — Факти.
- («Помічник запамʼятав») `assistant.memory.title` (і назва рядка в «Я»): «Помічник запамʼятав» (en: What the assistant remembers)
- («Помічник запамʼятав») `assistant.memory.wordsTitle`: «Ваші слова» (en: Your words)
- («Помічник запамʼятав») `assistant.memory.forget` (aria ✕): «Забути «{{words}}»» — Доступність.
- («Помічник запамʼятав») `assistant.memory.wordsEmpty`: «Поки нічого. Коли виправите рядок на «Ціні», слова зʼявляться тут.» — Порожній стан каже, як наповнити.
- («Помічник запамʼятав») `assistant.memory.mutedTitle`: «Більше не раджу» (en: No longer suggested)
- («Помічник запамʼятав») `assistant.memory.mutedHint`: «Ви тричі поспіль відповіли «Лишити» — ця порада більше не зʼявляється.» (en: You answered «Keep» three times in a row — this tip no longer appears.) — Каже чому. **en**: кнопка називається «Keep» (`assistant.check.keep`), а не «Leave».
- («Помічник запамʼятав») `assistant.memory.mutedEmpty`: «Поки нічого.» (en: Nothing yet.) — Пояснення вже над списком (`mutedHint`).
- («Помічник запамʼятав») `assistant.memory.return`: «Повернути» (en: Bring back) — Як `nudges.settings.unmute`.
- («Помічник запамʼятав») `assistant.memory.kind.FORGOT` / `CHEAP`: «Схоже, забули / Дешевше за ринок» — Ті самі назви, що на «Перевірці».
- («Нагадати клієнту» — мітки для майстра) `nudges.title.ESTIMATE_NOT_SENT` / `CLIENT_SILENT` / `ACT_NOT_SIGNED` / `CLIENT_OWES`: «Кошторис готовий, але не надісланий / Клієнт мовчить / Акт чекає підпису / Клієнт ще не розрахувався» — Факти.
- («Нагадати клієнту» — мітки для майстра) `nudges.since.*`: «Востаннє правили {{days}} тому / Ціну надіслано … / Акт надіслано … / Роботу закрито {{days}} тому» — «Чому» нагадуємо — скільки минуло.
- («Нагадати клієнту» — мітки для майстра) `nudges.days_*`: «{{count}} день / дні / днів / дня»
- («Нагадати клієнту» — мітки для майстра) `nudges.viewedToday` / `viewedYesterday`: «сьогодні / учора»
- («Нагадати клієнту» — мітки для майстра) `nudges.remindClient` / `sendDraft`: «Нагадати клієнту / Надіслати клієнту»
- («Нагадати клієнту» — мітки для майстра) `nudges.moreLabel` / `mute.*` / `muteKind`: «Інші дії / Не нагадувати про цей кошторис / акт / обʼєкт / Не нагадувати про такі»
- («Нагадати клієнту» — мітки для майстра) `nudges.agreeTitle` / `agreeConfirm` / `agreedDone`: «Клієнт погодив цю ціну? / Так, погодив / Позначено: погоджено усно»
- («Нагадати клієнту» — мітки для майстра) `nudges.agreeMessage`: «Кошторис стане незмінним; змінити можна через «Перевідкрити для змін».» — Наслідок + вихід.
- («Нагадати клієнту» — мітки для майстра) `nudges.remind.title`: «Нагадати клієнту»
- («Нагадати клієнту» — мітки для майстра) `nudges.remind.hint`: «Готовий текст — надішліть самі у Viber, Telegram чи SMS. Ми клієнту нічого не шлемо.» — Чесно, що робимо і чого ні.
- («Нагадати клієнту» — мітки для майстра) `nudges.remind.send` / `copy` / `copied` / `retry` / `failed`: «📤 Надіслати (Viber, Telegram…) / Скопіювати текст / Текст скопійовано / Спробувати ще раз / Не вдалося — скопіюйте текст вручну»
- («Нагадати клієнту» — мітки для майстра) `nudges.settings.rowSub` / `hint`: «Коли нагадувати про клієнтів / Нагадаю не більше двох разів про одну річ і не частіше раз на день.» — Правила, без вигадок.
- («Нагадати клієнту» — мітки для майстра) `nudges.settings.kind.*` / `sub.*`: «Клієнт мовчить / Ціну надіслано 2+ дні, без підпису й відповіді / …»
- («Нагадати клієнту» — мітки для майстра) `nudges.settings.push`: «Сповіщення і Telegram — лише про клієнтів, о 9:00, без імен і сум.» — Сервер шле о 9:05 — «о 9:00» достатньо точно.
- («Нагадати клієнту» — мітки для майстра) `nudges.settings.muted` / `noneMuted` / `unmute`: «Не нагадувати / Поки нічого. / Повернути» (en: **Muted** (було «Not reminded») / Nothing yet. / Bring back) — en «Not reminded» — незграбно.
- (Тексти нагадувань — push і Telegram) CLIENT_SILENT push, заголовок — `majstr-backend/src/main/java/com/majstr/backend/entity/Estimate.java:151`: «Клієнт мовчить» (en: The client is silent)
- (Тексти нагадувань — push і Telegram) CLIENT_SILENT Telegram — `majstr-backend/src/main/java/com/majstr/backend/service/nudge/NudgeService.java:211`: «🔔 Клієнт мовчить: ціну надіслано {ago}. Нагадати — в Majstr.» (en: 🔔 The client is silent: price sent {ago}. Remind them in Majstr.) — Факт + дія.
- (Тексти нагадувань — push і Telegram) ACT_NOT_SIGNED push, заголовок — `majstr-backend/src/main/java/com/majstr/backend/service/nudge/NudgeService.java:213`: «Акт чекає підпису» (en: The act awaits a signature)
- (Тексти нагадувань — push і Telegram) ACT_NOT_SIGNED Telegram — `majstr-backend/src/main/java/com/majstr/backend/service/nudge/NudgeService.java:215`: «🔔 Акт чекає підпису: надіслано {ago}. Нагадати — в Majstr.» (en: 🔔 The act awaits a signature: sent {ago}. Remind them in Majstr.)
- (Тексти нагадувань — push і Telegram) CLIENT_OWES push, заголовок — `majstr-backend/src/main/java/com/majstr/backend/service/nudge/NudgeService.java:216`: «Оплата ще не надійшла» (en: Payment not received yet)
- («Що нового» 1.117.0) `whatsNew.items.assistantSend`: «Ціну клієнту — одним текстом у Viber чи Telegram, а посилання для підпису — за бажанням.» — ⚠ Найбільша користь у гривнях — «Перевірка» (забуте й нижче за область) — у пунктах не згадана. Варіант на заміну: «Перед надсиланням «Помічник» покаже забуті роботи й ціни, нижчі за вашу область.» / «Before sending, the assistant shows forgotten work and prices below your oblast.»
- (Порожні стани й помилки «Помічника») `assistant.tell.heardNothing`: «Не розчув, що робити. Розкажіть ще раз: де, що й скільки.» — Причина + що сказати.
- (Порожні стани й помилки «Помічника») `assistant.tell.keptTitle` / `keptRetry`: «Ваші слова збережено — ціна ще не складена. / Скласти ціну з них» — Не треба диктувати знову.
- (Порожні стани й помилки «Помічника») `assistant.tell.emailTitle` / `emailText`: «Підтвердьте пошту — лист уже надіслано / Ваші слова збережено. Натисніть посилання в листі — і ціна складеться сама.» — Чому стоїмо і що зробити.
- (Порожні стани й помилки «Помічника») `assistant.tell.emailResend` / `emailResent` / `emailResendFailed`: «Надіслати ще раз / Лист надіслано ще раз / Не вдалося надіслати — спробуйте пізніше»
- (Порожні стани й помилки «Помічника») `assistant.price.empty`: «Поки жодної позиції — підставте числа вище.» (en: (див. розділ 3))
- (Порожні стани й помилки «Помічника») `assistant.check.nothing`: «Все сходиться — нічого не знайшов.» — Факт перевірки.
- (Порожні стани й помилки «Помічника») `assistant.check.stale` (тост на 409/404 при «Так»): «Рядок змінився — підказки оновлено» (en: The line changed — hints updated) — Причина + що зроблено.
- (Порожні стани й помилки «Помічника») **сервер** `error.rate.dictation` (429) — `majstr-backend/src/main/resources/messages.properties:205`: «Забагато диктувань за годину. Спробуйте трохи пізніше.» (en: Too many dictations this hour. Try again a bit later.) — Причина + дія; слова збережено.
- (Порожні стани й помилки «Помічника») **сервер** `error.ai.unavailable` (503, спільний з імпортом) — `majstr-backend/src/main/resources/messages.properties:80`: «Не вдалося розпізнати. Спробуйте ще раз або введіть позиції вручну.» — ⚠ Ключ спільний з імпортом Excel/фото; на «Розкажіть» PWA і так показує `keptTitle`.
- (Порожні стани й помилки «Помічника») **сервер** `error.object.read-only` — `majstr-backend/src/main/resources/messages.properties:186`: «Цей об''єкт лише для перегляду. На безкоштовному плані змінювати можна тільки перші {0} {1} — оформіть PRO, щоб змінювати всі.» — Чому + що зробити; 2 речення.
- (Порожні стани й помилки «Помічника») **сервер** `error.limit.projects` (новий об'єкт з «Помічника» понад ліміт) — `majstr-backend/src/main/resources/messages.properties:181`: «Ви досягли ліміту у {0} {1} на безкоштовному плані. Скасований об''єкт теж рахується в ліміті — видаліть непотрібний об''єкт або оновіть до PRO для необмеженої кількості.» — ⚠ Спільний ключ; «видаліть непотрібний» суперечить правилу «видалення не повертає слот» (V107: ліміт рахує всі створені). Поза «Помічником» — лише позначаю.
- (Порожні стани й помилки «Помічника») **сервер** `error.limit.estimates` — `majstr-backend/src/main/resources/messages.properties:185`: «Ви досягли ліміту у {0} {1} на цьому об''єкті на безкоштовному плані. Оновіть до PRO для необмеженої кількості.» — Спільний ключ.
- (Порожні стани й помилки «Помічника») **сервер** `error.email-not-verified` — `majstr-backend/src/main/resources/messages.properties:171`: «Підтвердіть email, щоб продовжити» — «Помічник» показує свій екран пошти.
- (Порожні стани й помилки «Помічника») **сервер** 404 `ResourceNotFoundException` — `majstr-backend/src/main/java/com/majstr/backend/service/AssistantService.java:105, 517, 1030` … («Assistant run not found», «Nothing to check», «Nothing to send yet», «Line not found»…): «майстер бачить `error.not-found` = «Запис не знайдено»» — Рідкісний збій; англ. тексти до нього не доходять.
- (Порожні стани й помилки «Помічника») **сервер** 400 «This hint needs a quantity», 409 `SecondEyeService.stale(...)` (англ.) — `majstr-backend/src/main/java/com/majstr/backend/service/SecondEyeService.java:529, 82`: «не доходить: «Так» неактивна без числа; 409 → `assistant.check.stale`»

Бачить клієнт — не чіпаємо:

- `AssistantService.clientText()` (сервер): «Добрий день!» · «{об'єкт}:» · «• {розділ} — {сума}» · «Разом роботи: {сума}.» · [«Матеріали окремо.»] · «{Ім'я}, майстер» — Повідомлення клієнту.
- `assistant.send.signHere`: Підтвердити ціну: — Рядок усередині повідомлення клієнту.
- `nudges.remind.hello` / `estimateLink` / `estimateText` / `act` / `owes` (`reminderText.ts`): Добрий день! / Нагадую про ціну за роботи — тут можна переглянути й підписати: {{url}}… / Нагадую про ціну, яку надсилав {{date}}. Що скажете? / Акт виконаних робіт чекає вашого підтвердження: {{url}} / Роботи завершено. Нагадую, будь ласка, про розрахунок. Дякую! — Текст, який майстер сам надсилає клієнту.
- Портал / PDF «Погоджено усно» (`agreed_offline`): Погоджено усно — Клієнтська поверхня.

## Питання власнику (⚠)

1. **`assistant.done.title`** — «Ціну надіслано» без оклику? І чи можна так казати, коли він обрав «Текст» і, можливо, лише скопіював?
2. **«забуте» → «після перевірки»** (`done.added`, `home.monthAdded_*`): сума включає й підняті занижені ціни (CHEAP). Беремо «після перевірки» чи краще рахувати лише FORGOT (тоді це правка коду, не тексту)?
3. **FORGOT без пояснення** — сервер не шле `detail`, тож правило «порада каже чому» на цій картці не виконане. Робимо правку бекенду окремо?
4. **`assistant.price.assumed`** — сказати «взяв вашу звичну» можна лише якщо сервер розрізнить «найчастіший» і «найдешевший». Лишаємо нейтральне «взяв:»?
5. **`assistant.price.teachHint`** — «запамʼятаю» не завжди правда (коли слів для рядка не було, лише замінюємо). Лишити чи «Натисніть на назву й виберіть свою»?
6. **Рід клієнта** — `nudges.viewed` («відкрито… не підписано») і `nudges.agreed` («Клієнт погодився») замість «відкрив/Він»: погоджуєте?
7. **`error.feature.unavailable`** — коротко «Це є в плані {2}.» (без кодів SECOND_EYE/FREE)? Ключ спільний для всіх платних функцій.
8. **`error.ai.unavailable` / `error.limit.projects`** — спільні ключі; останній радить «видаліть непотрібний об'єкт», хоча видалення слот не повертає. Виправити тут чи окремо?
9. **«Що нового» 1.117.0** — замінити пункт `assistantSend` пунктом про «Перевірку» (забуте й ціни нижчі за область)?
