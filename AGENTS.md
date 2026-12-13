# Инструкции для агентов (Codex, Claude Code и других)

Проект: Android-приложение **Tesla Cat** (пакет `com.chargewatch`) для мониторинга Tuya-зарядки. Описание — `README.md`, дизайн — `design/README.md`, разбор облака Tuya и модема Huawei с проверками для облачного кода — `docs/CLOUD_REVIEW.md`.

## Телефон: подключение по Wi-Fi, без кабеля

Если владелец просит «подключись к телефону», «проверь на телефоне» или «по Wi-Fi», выполни:

```powershell
powershell -ExecutionPolicy Bypass -File tools\phone.ps1
```

- Вывод `CONNECTED <ip>:5555` значит, что телефон подключён. Дальше используй `adb -s <ip>:5555 ...`.
- Как это устроено: телефон раздаёт Wi-Fi (к раздаче подключены зарядка и ноутбук), поэтому IP телефона — это шлюз Wi-Fi ноутбука. adb на телефоне слушает TCP-порт **5555**.
- `NOT CONNECTED` обычно означает, что телефон перезагружался и режим TCP сбросился. Попроси владельца один раз подключить USB и выполни `tools\phone.ps1 -Enable`, после этого снова можно работать по Wi-Fi.
- adb лежит в `%LOCALAPPDATA%\Android\platform-tools\adb.exe`. В Git Bash ставь `MSYS_NO_PATHCONV=1`, иначе пути `/sdcard/...` портятся.

Работа с телефоном (Galaxy Z Fold3):

- Скриншот внешнего экрана: `adb shell screencap -d 4630947232161729155 -p /sdcard/s.png`, затем `adb pull`. Без `-d` adb жалуется на несколько дисплеев. `...155` — внешний узкий экран (на нём обычно и работают), `...154` — внутренний большой; если снимок чёрный, попробуй другой id из `adb shell dumpsys SurfaceFlinger --display-id`.
- Разбудить экран: `adb shell input keyevent KEYCODE_WAKEUP`. Не гасить экран при USB: `adb shell svc power stayon usb`; по окончании верни `svc power stayon false`.
- Установка: `adb install -r build\ChargeWatch.apk`. На Samsung по USB добавляй `--user 0`, иначе появится копия в «Двойных приложениях».
- Если на телефоне открыт не наш экран (рабочий стол, другое приложение), значит, владелец им пользуется. Ничего не нажимай, только смотри.

## Сборка и тесты

- `build.ps1` в UTF-8 без BOM, Windows PowerShell 5.1 его не разбирает. Запускай через копию с BOM:
  `printf '\xEF\xBB\xBF' > .b.ps1 && cat build.ps1 >> .b.ps1 && powershell -NoProfile -ExecutionPolicy Bypass -File .b.ps1; rm -f .b.ps1`
  Результат: `build\ChargeWatch.apk`.
- Тесты так же, через копию с BOM: `tools\tests\test-logic.ps1` и `tools\tests\test-protocol.ps1`.

## Границы

- Команды станции (ток, старт и стоп, таймеры) отправляй только по явной просьбе владельца. Включение мониторинга тоже согласуй.
- Не коммить секреты: `local_key`, Access Secret, токен Telegram. IP-адрес телефона в репозиторий не пиши: репозиторий публичный, а скрипт находит телефон сам.
- Изменения делай в отдельной ветке и через pull request в `main`. Сливай только по слову владельца.
