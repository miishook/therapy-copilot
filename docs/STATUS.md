# Статус

## Этап 0. Стенд качества подсказок

Состояние: код этапа собран, ворота не пройдены.

Локально подтверждено:

- JVM-тесты `:hint-core` (8) и `:gigachat` (11).
- Сборки `offlineDebug` и `labDebug`.
- В итоговом манифесте offline нет `INTERNET`.
- В обеих сборках нет `RECORD_AUDIO`.
- Сетевой код GigaChat есть только в lab.

GitHub Actions:

- Запуск ветки состоялся и сразу завершился с `startup_failure`, без задач и без артефактов.
- Первый запуск: https://github.com/petrovpmv29-creator/therapy-copilot/actions/runs/51515291337
- Служебная запись `BuildFailed`: https://github.com/petrovpmv29-creator/therapy-copilot/actions/runs/51517894627
- Повтор после правки статуса: https://github.com/petrovpmv29-creator/therapy-copilot/actions/runs/51518082851
- Файл workflow проходит проверку схемы GitHub. Причина остановки видна только на странице запуска после входа владельца. Для закрытого репозитория такая остановка часто связана с оплатой или лимитом Actions.

Ещё не закрыто:

- Успешная сборка в GitHub Actions и артефакты `therapy-offline-debug` и `therapy-lab-debug`.
- Проверка владельцем на Android: установка, ключ, подключение, учебная подсказка, оценки и повтор через 30 минут.
- Этапы 1–3 не начаты.

Без оценок владельца этап 0 не пройден. К микрофону и наушнику не переходить.
