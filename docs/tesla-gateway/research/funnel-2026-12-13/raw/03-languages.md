# Этап 3. Шесть языковых агентов по блокам

Общий лимит поиска кончился в ходе этого круга — у всех покрытие неполное.

## EN (a7bc1f8…)
- GTW: Freescale MPC5668G, FreeRTOS, SD-карта; на плате CID; все CAN, 1 LIN (рулевая колонка), Ethernet-коммутатор; UDP 3500 (gwxfer), UDP 1050 (CAN-команды). PTP hw/fw, схема 2013. FACT 2+.
- CID: Tegra, Marvell 88E6061, AR8552 (SIM в отдельном модуле), Parrot Wi-Fi/BT. PTP.
- IC: Tegra 2, Ethernet + Chassis CAN; WAKE X434 пин 13; KL30 17, KL31 8, CANin 6/7, CANout 15/16. Схемы 2012/2013. FACT.
- THC: CAN1 X051 18/19; LIN0 X052 пин 3; IGN X050 пин 2, Vbatt X050 1/11; насосы PWM, клапаны PWM, реле вентилятора, компрессор X051 7–10. HtrControl/HtrStatus X052 12/2 — только в схеме 2014.2.
- Компрессор 2013: без CAN; Vign X085 7, On/Off X086 2, PWMin X086 6. 2014.2: CAN (X085 2/3 PT_CAN_COMP). FACT.
- RCCM: K-line X055 пин 16, CAN-пинов в схеме нет; BATT X055 8, IGN нет; K-RCCM → лист 39 (диагностика). PTP: «K-Line used for HVAC». FACT 2+.
- Жалюзи X092–X095 по LIN; подогрев сидений LIN (P11/P21/P31); обогрев заднего стекла BCM X022 19 через K5.
- BMS: 0x302 SOC (TMC obrien28).
- Нумерация (2016, PTP/obrien28): CAN2 Body, CAN3 PT, CAN4 BFT («климат и сиденья» по PTP), CAN6 Chassis.
- X437 по OVMS (один автор, два поста): 1/6 PT, 4/11 Ch, 2/7 BFT, 3 K-line, 9 GND, 10 +12V; Body CAN нет.
- Против модели: сервис-мануал — до 08/2014 разъём за левой крышкой; RCCM на K-line, не BFT; THC имеет провод IGN; PTC-управление в 2013 не видно.

## DE (ade2d6a…)
- Схема 2013 (англ.) — главная находка. THC: X051 7 CompEN, 8 CompPWM, 9 CompPWRSns, 10 CompDiagStat; насосы X051 13–15; вентиляторы X053; клапаны X052; LIN0 X052 3.
- Коды: THC_w0220_PTC_PtcFault, THC_d0015_cabinPTCHeater, THC_w0115_sanityBatHeater, THC_w0196_RCCMRightTempAct, THC_d0018_activeAero, THC_d0016_chiller, THC_d0011/12, THC_w0145; BMS_w089. tff-forum.de «Heizung ausgefallen», «Fehlercode Liste».
- PTC салона в нише ног пассажира, снятие — с каркасом панели (tff).
- RCCM: X055 16 K-LINE, вентилятор пин 10 (F57 25 A), заслонки 7–9/11–13. Конфликт с OVMS (BFT). *[Поправка 25.12: по тексту листа 22.3 у X055 пин 10 — GND, пин 7 — INCAR_MOT-, пинов 11/12 нет; эта строка не подтверждена.]*
- Зарядное X042 FC_CAN 4/3; DC-DC в HVJB, CAN X046/X047. Двери X302/X332 16/15 Body CAN.
- X437 после 09/2015 (X437A) — другая распиновка. Немецкие страницы Tesla: приложение по сотовой или Wi-Fi.

## Скандинавские + NL (a14d4ff…)
- GTW в CID, на разъёмах X900/X901; UDP 3500. CID: Ethernet к IC через X860/X861, LIN к датчику 12В (LIN-IBS-MCU). Антенны модема X802/X805.
- THC: IGN X050 2, F27 10 A; THC_w0093, THC_w0114 — THC узнаёт об обрыве нагревателя «через сигнал DC-DC» (Tessie).
- PTC салона и ОЖ: в листе 24.1 без низковольтных проводов → включение может быть в DC-DC/HV-узле. INFERENCE.
- BCM: антенны PEPS X480–X489, приёмник брелока X825 → BCM X028.
- X437: 5/12 Body CAN (EVTV + widodh?), 8 не используется.
- Tesla Норвегия: до 06/2015 без 3G прогрев теряется; LTE-апгрейд 1607 NOK.
- blog.widodh.nl — голландский владелец, X437 под экраном.

## RU/UA (a8b5528…)
- drive2, teesla.ru, hddhelp недоступны; главный источник — forum.teslaservice.kiev.ua (TSK).
- Модем: SMS или звонок на SIM будит спящую машину, затем приложение подключается — 3 независимых источника: teslapartsukraine.com.ua/ru/poslugy/modem; TSK тема 137 (vladstav 2019; Igor 1977 2021).
- CID MCU1 держит постоянный OpenVPN к Tesla; сертификаты истекают, без них приложение не работает; восстанавливает сервис по кабелю (habr 551534; TSK 453).
- Украина: модератор TSK Knez (2020) — родная SIM в Украине не работает. С местной SIM (Киевстар, Vodafone, lifecell) машина на 2G/EDGE, приложение (зарядка, климат, охрана) работает — несколько постов 2019–2021. Vodafone отваливался ежедневно, Киевстар 2 раза за 3 недели; недовставленная SIM даёт «в приложении есть, связи нет».
- LTE: модем США не видит B3/B7/B20; Полтава (teslapartsukraine) ставит EU LTE-модем от 4600 ₴ работы + деталь; после — приложение/климат/OTA, но сначала восстановить сертификаты.
- Waiver на замену SIM не нужен с 10.2020 (vladstav).
- Коды: THC_w0016, THC_d0013, THC_w0148 (2013).
- Компрессор: аналог GC-33CC — PWM и CAN (HYPOTHESIS для OEM 2013).
- X437: корпус AMP 173851-2 до 09/2015, Sumitomo 6098-5622 (X437A) позже (TMC 98663); попиновой карты старого нет; 2015 RHD — 12 В между 1 и 20 (это 20-пин X437A).
- Ссылки: TSK темы 61, 137, 453, 2008, 4505; timofeev-cars.com/blog/vstanovlennya-sim-kart-na-tesla/; habr.com/en/articles/551534; tesla.com/cs_cz/support/3g-cellular-network-retirement.

## PL/FR/IT (a6feda4…)
- PTP: CAN4 BFT «climate, seats»; RCCM X055 BATT 8, K-LINE 16, GND 9/10, F24 5 A.
- X437A (2015, 20 пин, TMC): 1 +12V/5A (F219), 2/3 CAN4 BFT, 6 K-line, 9/10 CAN2 Body, 13/14 CAN6 Ch, 18/19 CAN3 PT, 20 GND. До 09/2015 — AMP 173851-2 (X437); teslatap: старый порт 12-пин чёрный.
- Серый рынок: связь и OTA «не гарантируются». LTE-апгрейд 747 zł / $200, 1–1.5 ч. elektrowoz.pl: модемы 3G падают на 2G (GPRS/EDGE), базовая связь есть.
- poznex.pl, xstage.pl, iusac.pl — адаптация модема под польские SIM (без деталей).
- TMC: при смене условий Movistar многие не могли разбудить машину — косвенно за сотовое пробуждение.

## ZH/JA (a318adf…)
- Keen Lab «特斯拉网关的逆向揭秘» (https://pic.huodongjia.com/ganhuodocs/2017-10-09/1507534721.11.pdf), BlackHat US-17 Nie, US-18 Liu.
- GTW: MPC5668G FreeRTOS (shellTask, ethTask, diagTask, canEthTask); каналы PT, CHASSIS, BDY, BFT и отдельный «OBDII»; в CID с SD; TCP 23, TCP 1050, UDP 3500, UDP 21000/38001; UDP 20100/20101 → CAN.
- Облачный агент: после доверенного канала сервер пушит сообщения; непрочитанные можно забрать из ящика. OpenVPN UDP 1194 (владелец 2014, TMC 29157). Wi-Fi выключается во сне → сотовая — единственный путь пробуждения (форум).
- Parrot FC6050W, Linux 2.6.36, USB-Ethernet к CID; reset на GPIO CID (secrss.com/articles/16367).
- Против модели: команды идут по постоянному каналу; SMS лишь будит. «OBDII» — отдельный канал шлюза → OBD может быть фильтрован.
