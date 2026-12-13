# Кто запускает климат на парковке у Model S P85 2013 (MCU1) и можно ли вызвать это локально

Исследование, 13.12.2026. Только чтение открытых источников; в машину ничего не отправлялось.
Метки: **[Ф]** факт из первичного или прямого источника, **[В]** сильный вывод из нескольких фактов, **[Г]** гипотеза, нужна проверка.

Обновление 13.12.2026: сверено с перепиской Codex (ChatGPT, «Исследовать удалённый прогрев Tesla», прочитана в Chrome владельца). Строки, которые взяты из той переписки и не перепроверены мной по первоисточнику, помечены «(Codex)». Отдельного документа «спецификация v0.1» в этой переписке нет; есть согласованные решения Q1–Q26, и сверка ниже идёт с ними.

---

## 0. Короткий ответ

**Кто запускает.** Штатную климатическую сессию на парковке у MCU1-машины инициирует программное обеспечение центрального экрана (MCU/CID). Команда от приложения приходит туда через сервер Tesla. MCU передаёт запрос через шлюз (GTW) на шину Body Fault-Tolerant CAN. Там его исполняет **RCCM** (Remote Climate Control Module). По сервисному мануалу это и есть контроллер HVAC: он прикручен к корпусу климатического блока. Компрессор и контур охлаждения ведёт термоконтроллер **THC** на шине Powertrain CAN.
- Звено «MCU → GTW → RCCM»: уверенность высокая, около 80 %. Опора: сервисный мануал, карта шин, отчёт NHTSA, исследования Keen Lab.
- Имя процесса на MCU (QtCarServer или QtCar): уверенность средняя, около 60 %.
- Конкретные CAN-ID команды климата публично не описаны нигде.

**Можно ли вызвать локально.** Документированного владельцу локального способа будить машину и включать климат удалённо **нет**. Локально внутри машины работают экран и, если они есть в вашей прошивке, «Keep Climate On» и расписание предварительного прогрева. Есть два реальных пути, оба проверяются без риска:
1. **Вернуть машине интернет через Wi-Fi от вашего же 4G-роутера.** Tesla прямо пишет, что Wi-Fi возвращает функции, потерянные из-за отключения 3G. Тогда штатная команда `auto_conditioning_start` из официального API пройдёт обычным путём. Главный неизвестный: проснётся ли спящая машина по Wi-Fi без сотовой связи. Это первый эксперимент.
2. **Пассивно записать шины при включении климата с экрана** и найти кадры, которые шлюз шлёт в RCCM. Это путь к собственной реализации. Передавать что-либо в шину до полного понимания протокола опасно, см. раздел 5.

### 0.1. Вердикт в формате запроса Codex

**Подтверждён только один переход.** Исполнение тепла (RCCM/PTC на BFT, THC на PT, HV через BMS) подтверждено схемами и мануалом. Приём запроса во сне и штатное пробуждение не доказаны ни для облака без 3G, ни для локального входа. Локальный вход для запуска прогрева из сна в просмотренных источниках не найден. Вывод совпадает с выводом Codex.

| Переход | Узел/сервис | Физический путь | Состояние и условия | Прямое доказательство | Что ещё неизвестно |
|---|---|---|---|---|---|
| 1. Приём запроса во сне | Модем (отдельный Sierra Wireless HSPA, Codex) + MCU, облачный агент QtCar/QtCarServer [Г] | Сотовая связь или Wi-Fi → OpenVPN к серверу Tesla → MCU | Always Connected держит сотовую связь во сне [Ф]; 3G в регионе отключён; держит ли MCU1 Wi-Fi во сне, неизвестно | Мануал (Energy Saving), страница Tesla про 3G, Lookout 2015 | Чем сервер будит машину: SMS, wake-выход модема, data-канал. Есть ли локальный вход в модем/MCU |
| 2. Штатное пробуждение | MCU → GTW → шины; WAKE-линии | Wake-провод, затем CAN/UDP 20100/20101 | Нужна 12 В, затем HV (контакторы) | Схема 2012 (WAKE на X434), Keen Lab (UDP→CAN), Edmunds 2013 (удалённое пробуждение работало на 5.8, Codex) | Какой кадр/линия будит всю машину до 2016 г.; кто разрешает HV на парковке |
| 3. Запуск тепла | RCCM, PTC (BFT), THC (PT), BMS → DCDC_ENA | BFT 125 кбит/с (ISO 11898-3), PT 500 кбит/с | Машина бодрствует, HV включено | Схемы SOP1 стр. 88 и SOP2 стр. 33 (Codex), мануал GUID-7411034F, алерт GTW_w045_rccmMia | CAN-ID и формат команды GTW → RCCM |

Владелец уже видел, что штатный прогрев по расписанию работает без зарядного кабеля. Значит, переход 2 и 3 машина делает сама по внутреннему таймеру MCU. Это сильное указание, что вход «по времени» живёт в MCU [В]. Но это не отвечает, работает ли он без связи с сервером, и не даёт внешнего входа.

**Следующий шаг (один):** Wi-Fi-тест из раздела 5.2. Он дешевле всего и прямо отвечает на переход 1.

**Что нужно от владельца для точной ревизии (Codex просил то же):** месяц сборки с наклейки в проёме двери (до или после 31.05.2013 = SOP1 или SOP2), версия ПО, тип процессора в «Additional Vehicle Information».

---

## 1. Архитектура MCU1-машины, относящаяся к климату

| # | Утверждение | Метка | Источник |
|---|---|---|---|
| 1.1 | RCCM расшифровывается как «Remote Climate Control Module». Процедура замены называется «Module - HVAC Controller - RCCM». Модуль крепится 4 винтами к корпусу HVAC под панелью приборов. «Remote» означает вынесенный блок управления, а не удалённый запуск. | Ф (название, место); В (смысл слова «Remote») | Service Manual 2012-2020 Model S, GUID-7411034F; Abbreviations GUID-4A51F904 |
| 1.2 | В аббревиатурах мануала отдельно указаны THC (Thermal Controller), RCCM, GTW (Gateway Module), MCU (Media Control Unit), BDY (Body Controller/CAN bus). | Ф | Abbreviations GUID-4A51F904 |
| 1.3 | Body Fault-Tolerant CAN: BCS, GTW, MSM, PTC (воздушный нагреватель), RCCM. Powertrain CAN: BMS, CHG, DI, DCDC, PM, **THC** и др. Body CAN: DDM/PDM, LFT, SEC, SUN и др. | Ф (вторичный, согласуется с 1.4) | tinkla.us «Tesla CAN Bus» |
| 1.4 | Шлюз ждёт от RCCM периодическое сообщение о состоянии. Если оно не приходит, шлюз ставит алерт `GTW_w045_rccmMia` (Model S 2012-2020). | Ф | stats.tessie.com/alerts/GTW_w045_rccmMia |
| 1.5 | Скорости шин: PT 500k, Chassis 500k, Body 125k. BFT (в OVMS это CAN4) — 125k; обработчик CAN4 в OVMS пустой, «проснулась ли машина» OVMS определяет по активности CAN6. | Ф (вторичный; BFT и OVMS — Codex) | youcanic.com; OVMS vehicle_teslamodels.cpp L57-59, L403-406 |
| 1.6 | В оглавлении электросхемы 2012 года есть разделы «HVAC - Thermal Controller…» (23) и «Body Fault-Tolerant CAN Network» (37). Листы сетей в PDF графические, текстом не читаются. | Ф | service.tesla.com CircuitDiagram 2012_ModelS_LHD_Release.pdf |
| 1.7 | MCU говорит с CAN только через шлюз. Шлюз принимает UDP-широковещание на портах **20100/20101** и превращает его в CAN-кадры («works by design»). Порт **3500** — диагностический сервис шлюза (`gw-diag`, в т.ч. функция отправки CAN 0x04). Порт **1050** — файловый агент. Маршрутизация между шинами задаётся таблицей в прошивке шлюза. | Ф | Keen Lab, Black Hat USA 2017 (Free-Fall) wp и слайды; Black Hat USA 2018 (Over-The-Air) wp |
| 1.8 | Пример трансляции: MCU шлёт UDP на 20100 с ID `0x21e`, шлюз выдаёт на Body CAN кадр `0x268`. Нажатие брелока (`0x231` на Body CAN) уходит на MCU как UDP `0x433`. ID при переходе через шлюз меняются. | Ф (Model X, тот же класс шлюза) | Keen Lab BH 2018 wp |
| 1.9 | На MCU работают `QtCar` и `QtCarServer`. Keen называет их облачным агентом, который передаёт сообщения сервера (в контексте OTA). Есть `cid-updater`, `QtCarVehicle`, `QtCarNetManager` и др. | Ф | Keen Lab BH 2018 wp; unofficial-tesla-tech.com «Rooting MCU1» |
| 1.10 | На MCU есть HTTP-интерфейс «значений данных»: `http://cid:4035/set_data_value?name=…&value=…`. Есть и утилита `sdv <NAME> <value>` (переменные вида `GUI_*`). | Ф (вики сообщества, root-доступ) | unofficial-tesla-tech.com «Rooting MCU1» |
| 1.11 | 2015 год: машина держит OpenVPN-туннель к серверу Tesla («mothership»), внешних открытых портов нет. Шлюз даёт Vehicle API (VAPI) с фиксированным набором действий. По оценке Lookout, инфотейнмент тогда не мог слать сырые CAN-кадры. | Ф (на 2015 год) | Lookout, «Hacking a Tesla Model S» (DEF CON 23) |
| 1.13 | Схемы делятся на ревизии SOP1 и SOP2, граница 31.05.2013. На BFT по схемам SOP1 (стр. 88) и SOP2 (стр. 33): Center Display, RCCM, PTC Air Heater. Значит, центральный экран сидит на BFT напрямую, а не только через шлюз. | Ф (Codex) | Tesla Circuit Diagrams SOP1/SOP2 |
| 1.14 | BMS управляет линией DCDC_ENA (включение DC-DC). | Ф (Codex) | Схема SOP2, стр. 36 |
| 1.15 | Модем раннего MCU1 — отдельный модуль Sierra Wireless HSPA, не часть Tegra. | Ф (Codex) | IHS teardown |
| 1.16 | Waveshare ESP32-S3-CAN-2CH: поддержку отказоустойчивого CAN подтвердить не удалось. Кабель OVT1 не выводит Body CAN2. | Ф (Codex) | Документация Waveshare, OVMS |
| 1.12 | Диагностический Ethernet MCU1 закрыт шлюзовым механизмом «seceth». Разблокировка — процедура Toolbox, доступна аккредитованным сервисам. | Ф | Service manual (Toolbox 3); unofficial-tesla-tech.com; заметки прошлого исследования адаптеров |

## 2. Цепочка штатной команды «включить климат» на парковке

```
Приложение ─HTTPS─▶ сервер Tesla (Fleet/Owner API: POST …/command/auto_conditioning_start)
      ─(сотовая связь или Wi-Fi, OpenVPN)─▶ MCU1: облачный агент QtCar/QtCarServer
      ─ сохранённое состояние климата (GUI_*/data values) ─▶ UDP 20100/20101 ─▶ GTW
      ─ таблица маршрутизации ─▶ BFT CAN ─▶ RCCM (заслонки, вентилятор, PTC)
                                            └▶ (через GTW) PT CAN ─▶ THC (компрессор, насосы, клапаны)
      + условие: включено высокое напряжение (BMS/контакторы), машина «проснулась»
```

| # | Утверждение | Метка | Опора |
|---|---|---|---|
| 2.1 | Команда называется `auto_conditioning_start` / `auto_conditioning_stop`. Для Model S/X до 2021 года прокси с подписью команд (Vehicle Command Protocol) не нужен. | Ф | developer.tesla.com, Fleet API vehicle commands |
| 2.2 | Команды приложения идут через сервер Tesla, а не напрямую в машину. Bluetooth-управления у старых S нет. | Ф (мануал/форум), В | Owner's manual; TMC «Can the app wake an MS without internet» |
| 2.3 | Мастером уставок климата является MCU. При отказе MCU NHTSA фиксирует потерю управления HVAC (обдув, обогрев стёкол), если до отказа HVAC был выключен. Владельцы описывают кондиционер, который не выключается при чёрном экране. Значит, RCCM исполняет последнее полученное состояние, а источник команд — MCU. | В (высокая) | NHTSA EA20003 (INCLA-EA20003-11955); TMC «possible failed MCU, AC won’t shut off» |
| 2.4 | Запрос климата от MCU доходит до RCCM через шлюз: RCCM висит на BFT (1.3), шлюз мониторит RCCM (1.4). Поправка после сверки: по схемам (1.13) Center Display тоже подключён к BFT. Поэтому MCU может говорить с RCCM напрямую по BFT, а не через UDP шлюза. Какой из двух путей несёт команду, решит только запись BFT. | В (снижена до средней) | 1.3, 1.4, 1.7, 1.13 |
| 2.5 | Облачную команду внутри MCU принимает QtCarServer/QtCar и переводит её в состояние климата. | Г (средняя) | 1.9 (агент назван в контексте OTA, не климата) |
| 2.6 | Включение компрессора и PTC требует высокого напряжения. Значит, «парковочная сессия» — это пробуждение машины плюс замыкание контакторов. Кто именно (GTW или BMS) решает «можно включить HV на парковке», публично не описано. | Г | Логика архитектуры; прямого источника нет |
| 2.7 | Климат, включённый из приложения, сам выключается через 2 часа. «Keep Climate On / Pet / Camp» работают только в Park. | Ф | Owner's manual 2012-2020, Operating Climate Controls |

## 3. Пробуждение спящей машины

| # | Утверждение | Метка | Источник |
|---|---|---|---|
| 3.1 | Настройка Energy Saving у старых S, опция «Always Connected»: «сохраняет сотовую связь, когда энергосбережение активно… приложение подключается быстрее». То есть в режиме сна сотовый модуль может оставаться на связи. | Ф | Owner's manual 2012-2020, «Getting Maximum Range» |
| 3.2 | Как сервер будит машину (SMS на модем, отдельный wake-выход модема или постоянный data-канал), Tesla не документирует. На форуме прямо противоречивые утверждения без источников. | Ф (что неизвестно) | TMC «Handshaking protocol for app», «Can the app wake an MS without internet» |
| 3.3 | Модели S до июня 2015 без LTE теряют в приложении прогрев, местоположение, удалённое открытие и Scheduled Departure. **Wi-Fi возвращает** эти функции. LTE-апгрейд в UK стоит £143 с установкой. | Ф | tesla.com/en_gb/support/3g-cellular-network-retirement |
| 3.4 | Будит ли сервер спящую MCU1-машину, у которой есть только Wi-Fi без сотовой связи, публично не подтверждено. Один владелец пишет, что его S держит Wi-Fi во сне; другой — что сервер будит только через сотовую связь. | Г (главная неизвестная) | TMC «Can the app wake an MS without internet» (2021) |
| 3.5 | На стенде комбинация приборов просыпалась только при 12 В на wake-пине и CAN-кадре. У разъёма X434 есть пин WAKE 13. Публичного кадра, будящего всю машину, для S до 2016 года нет. | Ф (стенд), В | Схема 2012, лист 7.1; TMC «Let the hacking begin», заметки прошлого исследования |

## 4. Локальные пути для владельца

| Путь | Что даёт | Статус | Риск |
|---|---|---|---|
| A. Экран: климат вручную, Keep Climate On / Camp, если есть в прошивке | Климат при сидящем в машине или до выхода | Штатно; наличие режимов в прошивке MCU1 проверить на экране | Нет |
| B. Расписание прогрева на экране (Schedule / Scheduled Departure), если есть в прошивке | Машина сама просыпается к заданному времени и греет/охлаждает | Владелец видел, что это работает без кабеля. Работает ли без связи с сервером на MCU1, неизвестно: страница 3G пишет, что Scheduled Departure теряется | Нет |
| C. Cabin Overheat Protection | Автоматическое охлаждение выше 40 °C до 12 ч после выхода | Есть в мануале; наличие на вашей прошивке проверить | Нет; расход батареи |
| D. **Wi-Fi от своего 4G-роутера в машине + официальный API** | Штатная `auto_conditioning_start`, без вмешательства в машину | Tesla подтверждает, что Wi-Fi возвращает функции. Пробуждение из сна по Wi-Fi не подтверждено | Нет (нужна учётка Tesla и доступ к Fleet API или к приложению) |
| E. LTE-апгрейд у Tesla | Полностью штатный путь, включая пробуждение | Платно, нужен сервис Tesla (ближайшие в Польше) | Нет |
| F. Свой шлюз пишет в CAN кадры «как шлюз → RCCM» | Независимость от облака | Кадры неизвестны, нужен сниффинг. RCCM может требовать совпадения с «бодрствующим» состоянием всей машины и HV | **Высокий** до полного понимания протокола |
| G. Внутренний Ethernet MCU: порт 4035 / UDP 20100 | Тот же путь, что у штатного ПО | Нужен root на MCU1 или разблокировка seceth; не документировано для владельца | **Высокий** (root через выпайку eMMC, гарантия и безопасность) |

## 5. Что проверить на машине без риска

Порядок от дешёвого к дорогому. Все шаги ничего не отправляют в машину.

1. **Посмотреть на экран (5 минут).** Номер версии ПО. Есть ли в Controls пункты Schedule / Scheduled Departure, Keep Climate On, Camp, Cabin Overheat Protection, Energy Saving + Always Connected. Это сразу отвечает на пути A-C.
2. **Wi-Fi-тест (путь D).** Подключить машину к Wi-Fi вашего 4G-роутера. Проверить приложение при бодрствующей машине: видна ли она, работает ли климат. Затем оставить машину на 1-2 часа (уснёт), Energy Saving выкл., и попробовать разбудить и включить климат. Записать время и результат. Повторить с Energy Saving вкл. + Always Connected.
3. **Проверить расписание без связи (путь B).** Поставить прогрев на время через 1-2 часа с выключенным Wi-Fi и посмотреть, включился ли климат сам.
4. **Пассивная запись шин (путь F, подготовка).** Это совпадает с решением Q-списка, что коробка заодно служит пассивным логгером. Адаптер только в режиме listen-only, без подтверждения кадров (ACK) и без передачи. PT и Chassis — обычный high-speed CAN. **BFT — отказоустойчивый CAN (ISO 11898-3):** на него нужен соответствующий трансивер (класса TJA1055), а не high-speed. Сначала уточнить по схеме вашего года, на каких пинах X437 сидит BFT (по OVMS: пины 2/7, не подтверждено для 2013; кабель OVT1 BFT не выводит, см. 1.16). Сценарий записи: машина спит → открыть дверь → включить климат с экрана → менять температуру и вентилятор → выключить. По разнице трафика на BFT найти кадры от GTW к RCCM и статус RCCM (то самое сообщение, по пропаже которого шлюз ставит `rccmMia`). На PT найти запросы к THC.
5. **Записать UDP-трафик MCU невозможно без доступа к внутреннему Ethernet**, а он закрыт seceth. Этот шаг откладывается.

## 6. Что рискованно и делать не стоит до отдельного решения

- Любая **передача** в шины (PT, Chassis, BFT), в т.ч. «повтор» записанных кадров. Чужой кадр с правильным ID конфликтует со штатным отправителем, а на PT ходят команды инвертора, BMS и контакторов.
- Подключение high-speed трансивера к BFT. Может нарушить работу отказоустойчивой шины.
- UDS/диагностические сессии, порт шлюза 3500, изменение `gateway.cfg`: это сервисные функции, ошибка приводит к алертам или к неработающей машине.
- Root на MCU1 (выпайка eMMC) — отдельное решение по стоимости и риску.
- Частое пробуждение машины для экспериментов: каждый подъём стоит энергии 12 В и тяговой батареи; при низком 12 В машина может не проснуться.

## 7. Открытые вопросы

1. Механизм пробуждения сервером: SMS, wake-выход модема или data-канал (3.2, 3.4). Wi-Fi-тест (5.2) закрывает практическую часть.
2. CAN-ID и формат «запрос климата» GTW → RCCM и статуса RCCM (сниффинг 5.4).
3. Кто разрешает HV на парковке (2.6).
4. Есть ли в вашей прошивке расписание и Keep Climate On (5.1).
5. Ревизия машины (SOP1/SOP2), версия ПО и процессор — нужны от владельца (0.1).
6. Идёт ли команда MCU → RCCM по BFT напрямую или через UDP шлюза (2.4).

## 8. Источники

- Tesla Service Manual 2012-2020 Model S: «Module - HVAC Controller - RCCM (Remove and Replace)» — https://service.tesla.com/docs/ModelS/ServiceManual/en-us/GUID-7411034F-4FBF-47A6-8795-397FD824C89C.html
- Tesla Service Manual, Abbreviations and Symbols — https://service.tesla.com/docs/ModelS/ServiceManual/en-us/GUID-4A51F904-E94C-4120-B32B-6172F575FABD.html
- Tesla Circuit Diagram 2012 Model S LHD — https://service.tesla.com/docs/ModelS/CircuitDiagram/2012_ModelS_LHD_Release.pdf
- Tesla Owner's Manual 2012-2020, Operating Climate Controls — https://www.tesla.com/ownersmanual/2012_2020_models/en_jp/GUID-4F3599A1-20D9-4A49-B4A0-5261F957C096.html
- Tesla Owner's Manual 2012-2020, Scheduled Precondition and Charge — https://www.tesla.com/ownersmanual/2012_2020_models/en_au/GUID-76995CEC-6402-4BFF-99FA-CEFA36E64A19.html
- Tesla Owner's Manual 2012-2020, Getting Maximum Range (Energy Saving, Always Connected) — https://www.tesla.com/ownersmanual/2012_2020_models/en_gb/GUID-4AC32116-979A-4146-A935-F41F8551AFE6.html
- Tesla, 3G Cellular Network Retirement (UK) — https://www.tesla.com/en_gb/support/3g-cellular-network-retirement
- Tesla Fleet API, Vehicle Commands — https://developer.tesla.com/docs/fleet-api/endpoints/vehicle-commands
- NHTSA EA20003, MCU failure consequences — https://static.nhtsa.gov/odi/inv/2020/INCLA-EA20003-11955.pdf
- Keen Security Lab, «Free-Fall: Hacking Tesla from Wireless to CAN Bus», Black Hat USA 2017 — https://www.blackhat.com/docs/us-17/thursday/us-17-Nie-Free-Fall-Hacking-Tesla-From-Wireless-To-CAN-Bus-wp.pdf и слайды https://www.blackhat.com/docs/us-17/thursday/us-17-Nie-Free-Fall-Hacking-Tesla-From-Wireless-To-CAN-Bus.pdf
- Keen Security Lab, «Over-The-Air: How We Remotely Compromised the Gateway, BCM, and Autopilot ECUs of Tesla Cars», Black Hat USA 2018 — https://i.blackhat.com/us-18/Thu-August-9/us-18-Liu-Over-The-Air-How-We-Remotely-Compromised-The-Gateway-Bcm-And-Autopilot-Ecus-Of-Tesla-Cars-wp.pdf
- Lookout, «Hacking a Tesla Model S» (DEF CON 23, 2015) — https://protection.lookout.com/life/blog/hacking-a-tesla
- Tessie, алерт GTW_w045_rccmMia — https://stats.tessie.com/alerts/GTW_w045_rccmMia
- Tinkla, Tesla CAN Bus — https://tinkla.us/index.php/Tesla_CAN_Bus
- YouCanic, Model S/X Powertrain CAN — https://www.youcanic.com/tesla-model-s-x-powertrain-can/
- Unofficial Tesla Tech, Rooting MCU1 — https://unofficial-tesla-tech.com/index.php?title=Rooting_MCU1
- OVMS, Tesla Model S (поддержка климата: «Not currently supported») — https://docs.openvehicles.com/en/latest/components/vehicle_teslamodels/docs/index.html
- TMC: «Can the app wake an MS without internet?» — https://teslamotorsclub.com/tmc/threads/can-the-app-wake-an-ms-without-internet.247630/
- TMC: «Handshaking Protocol for App» — https://teslamotorsclub.com/tmc/threads/handshaking-protocol-for-app.255675/
- TMC: «Possible failed MCU, AC won’t shut off» — https://teslamotorsclub.com/tmc/threads/possible-failed-mcu-ac-won%E2%80%99t-shut-off.180435/
- Переписка Codex (ChatGPT) «Исследовать удалённый прогрев Tesla», ссылки внутри: схемы SOP1/SOP2, OVMS vehicle_teslamodels.cpp, IHS teardown, Edmunds long-term 2013, Service Manual GUID-291C383D. Codex собрал RESEARCH.md с 33 источниками в своём репозитории.
- TMC: «Let the hacking begin… (Model S parts on the bench)» — https://teslamotorsclub.com/tmc/threads/let-the-hacking-begin-model-s-parts-on-the-bench.58951/page-42
