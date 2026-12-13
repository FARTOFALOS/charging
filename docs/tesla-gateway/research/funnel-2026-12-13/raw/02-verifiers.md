# Этап 2. Два независимых проверяющих

## 2a. Пробуждение / SIM / модем (agent aee99f2…)
- FACT: PTP разобрали машину из UK: Sierra AirPrime AR8552 на Qualcomm MDM6200, SIM O2, работал и с EE. https://pentestpartners.com/security-blog/reverse-engineering-tesla-hardware
- FACT: руководство AR8550/AR8552 (копия FCC-файла, FCC ID N7NAR8550 — не первоисточник): AR8550 — quad-band GSM + WCDMA Band II/IV/V; AR8552 — quad-band GSM + Band I/VI/VIII. Оба GSM/GPRS/EDGE 850/900/1800/1900. https://usermanual.wiki/Sierra-Wireless-ULC/AR8550/html
- INFERENCE: в машине для США скорее AR8550 (пост TMC «AR8550 … for the AT&T network», https://teslamotorsclub.com/tmc/threads/it-looks-like-i-have-lte-enabled.48305/page-18). Его 3G-диапазоны не украинские 2100 → в Украине машина, если в сети, скорее уже на GSM/EDGE; отключение 3G ничего не меняет.
- FACT (сторонний сервис): «Your Tesla wakes up by Tesla sending it a text message.» https://help.tessie.com/article/92-unable-to-wake
- HYPOTHESIS (форум): оператор не отправлял «poke SMS»; швейцарский сервис: SMS Poke не работал с SIM Swisscom. TMC 219380 post-5304983; TMC 206880 page-10.
- FACT (форум): в машинах США SIM AT&T; владелец в 2014 поставил местную MTS и всё работало. TMC 19561 page-2.
- FACT: страницы Tesla о 3G винят операторов, про 2G молчат. https://www.tesla.com/en_gb/support/3g-cellular-network-retirement
- FACT: Киевстар закончил выключать 3G, lifecell выключает по регионам. https://en.interfax.com.ua/news/telecom/1200070.html
- FACT (владельцы): в строке состояния «E» = EDGE (и на GPRS). TMC 43006.
- Оценка: пробуждение сервером по 2G в Украине правдоподобно ~45% до проверки; если приложение видит машину по сотовой сейчас — ~75–80%.
- Сомнения: AR8550 vs AR8552 (один пост); SMS-пробуждение без первоисточника (альтернатива — постоянное соединение); статус роуминга SIM AT&T неизвестен.

## 2b. План записи / THC / X437 (agent aafa093…)
- FACT: в схеме 2013 (2013_ModelS_LHD_Release.pdf, текст прочитан частично, листы 35–39 не дошли) компрессор на дискретных проводах: X085/X086 On/Off, PWMin, Vign, Diag, Power(FB); X051 THC CompEN, CompPWM, CompPWRSns, CompDiagStat. В схеме 2014.3 добавлен «PT_CAN_COMP».
- FACT: RCCM — I/O воздушного блока (вентилятор, заслонки, датчики, K-line, лист 22.3). CAN-пинов в тексте нет.
- FACT: THC пишет ошибки про RCCM (THC_d0021_RCCMActuator, THC_d0022_RCCMSensor; TMC 309064), THC_w0114 coolantHeaterOpenShort (Tessie).
- INFERENCE: THC на PT (BMS_w089_SW_THC_MIA, Tessie; YouCanic), схема пишет «CAN1».
- FACT (сообщество): RCCM на BFT (OVMS, Webb-Johnson 2018).
- FACT: X437 в LHD — за нишей под экраном: руководство EVTV 2015 (cdn.shopify…TeslaModelSCANDueUserManual…pdf), владелец S85 сборки 09/2013 (https://blog.widodh.nl/2020/03/exploring-the-can-bus-of-my-tesla-model-s/), TMC 98663. Нишу на старых машинах трудно ставить обратно.
- FACT: сервис-мануал: до 08/2014 «diagnostic connector» за левой боковой крышкой панели. INFERENCE: это Ethernet-порт Toolbox, не X437 (Dragtimes 2014: 4-пин Ethernet слева).
- FACT: распиновка X437 (EVTV и OVMS совпадают): 1/6 PT, 4/11 Chassis, 2/7 BFT, 5/12 Body (только EVTV), 3 K-line, 9 GND, 10 +12V.
- INFERENCE: пин 10 постоянный (в схеме «KL30_CAN_DIAG → 39.1»; TeslaTap: адаптеры остаются под питанием на машинах до 2021).
- INFERENCE: X437 — прямой отвод от шин (видны сырые кадры BMS/DI), не фильтр шлюза; первоисточника нет.
- FACT: listen-only не шлёт ни ACK, ни ошибок (Microchip). Риски: неверный битрейт/автобод в normal, лишний терминатор 120 Ом, ELM-адаптеры могут передавать, BFT — низкоскоростной ISO 11898-3, ~1 Вт = ~2 А·ч/сутки.
- FACT: руководство 2012–2020: машина сама считает время прогрева, греет и без зарядки. MCU1 2015 получил функцию обновлением (TMC 177531). HYPOTHESIS: работает без интернета.
- FACT: ScanMyTesla 0x2AA «HVAC selection» (вкл/выкл, A/C, вентилятор 4 бита, темп. Л/П по 7 бит, ноги, стекло, сиденье); шина/биты/отправитель не указаны. 0x318 температуры, 0x308 жалюзи.
- Лучшая первая сессия: PT на X437 1/6, 500 кбит/с, gs_usb/candleLight или PCAN-USB в listen-only, без терминатора, питание от ноутбука; при людях: 2 мин фон, климат вкл/выкл ×3, шаги темп/вентилятор/A-C/обдув по 10 с с отметкой времени, затем закрыть и писать до тишины. Смотреть 0x2AA, новые ID при климате, ток BMS 0x102.
- Сомнения: THC на PT не из первоисточника (альтернатива — писать и Body); фильтрация X437; управление PTC 2013 не найдено; пробуждение может идти по проводам, а не CAN.
