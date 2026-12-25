# Статус

## Этап 0. Стенд качества подсказок

Состояние: код этапа перенесён в `miishook/therapy-copilot`, ворота не пройдены.

Локально подтверждено:

- JVM-тесты `:hint-core` (8) и `:gigachat` (11).
- Сборки `offlineDebug` и `labDebug`.
- В итоговом манифесте offline нет `INTERNET`.
- В обеих сборках нет `RECORD_AUDIO`.
- Сетевой код GigaChat есть только в lab.

GitHub Actions:

- Работа перенесена из `petrovpmv29-creator/therapy-copilot`, где Actions останавливались из-за блокировки оплаты.
- Первый запуск в новом репозитории упал на шаге Android SDK: `setup-android@v3` искал снятый пакет `tools`.
- Workflow обновлён: `setup-android@v4` и актуальные версии checkout, setup-java и upload-artifact.

Ещё не закрыто:

- Успешная сборка в GitHub Actions и артефакты `therapy-offline-debug` и `therapy-lab-debug`.
- Проверка владельцем на Android: установка, ключ, подключение, учебная подсказка, оценки и повтор через 30 минут.
- Этапы 1–3 не начаты.

Без оценок владельца этап 0 не пройден. К микрофону и наушнику не переходить.
