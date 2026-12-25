# Этап 1. Четыре агента по блокам (итог)

Исходные тексты отчётов не сохранились (сжатие контекста). Ниже — их итог, как он был сведён.

- GTW (Freescale SPC5668G) внутри корпуса CID (Pen Test Partners). Модем Sierra AR8552/AR8550, отдельный модуль, USB к CID. Нумерация шин шлюза: 1 OBD-II, 2 Body, 3 PT, 4 BFT, 5 нет, 6 Chassis. BFT 125k (ISO 11898-3), PT 500k, Chassis 500k, Body 125k.
- THC: тепловой «мозг», на блоке HVAC за MCU, CAN1 на X051 пины 18/19 (PT по алертам BMS_w089). Управляет насосами, клапанами, вентиляторами конденсатора, соленоидами чиллера/испарителя, компрессором (2013: CompEN/PWM/PWRSns/DiagStat на X051 7–10), жалюзи по LIN0.
- RCCM: воздушная часть (вентилятор, заслонки), K-line на X055. Ошибки RCCM пишутся кодами THC (THC_w0195/0196, THC_d0021/0022) → THC решает тепло/холод.
- BMS: KL30 + SW12V_Drive (F12-DRV-5A-BMS, общий с TTC/THC), реле R4. Контакторы: предзаряд → main1 → main2. Компрессор, PTC салона и PTC ОЖ — на HV и на петле HVIL. DC-DC gen1 спереди справа.
- IC X434 пин 13 = WAKE (12 В = бодрствует). Кто ведёт линии пробуждения — неизвестно.
- Процессы MCU1: QtCar, QtCarServer, QtCarVehicle, ModelSVehicleLink, KeepAliveManager (syslog wk057). Имена CarServer/hermes — только Model 3.
- Публичный кадр климата: 0x2AA "HVAC selection" на PT (ScanMyTesla), без позиций бит. Кадров включения/пробуждения публично нет.
- X437 (до 09/2015): под экраном за нишей или за левой боковой крышкой панели (конфликт). Пины по OVMS: 1/6 PT, 4/11 Chassis, 2/7 BFT, 3 K-line, 9 GND, 10 +12V. Корпус 174933-1/173645-1, ответная часть 173851-2/173630-1. Кабель OVT1 (DB9): CAN0 7/2, CAN1 5/4, CAN2 8/6, K-line 1, GND 3, +12V 9.
- Ethernet MCU: 4-пин HSD, 192.168.90.x, закрыт seceth.
- Запись: TJA1055 без listen-only → контроллер в listen-only (ESP32 TWAI_MODE_LISTEN_ONLY), TXD подтянуть к VCC 10k, RTH/RTL 4.7–5.6k, не 120 Ом, предохранитель 1 А. DIY ~$40–55; PCAN-USB + PCAN-TJA1054 ~$433.
