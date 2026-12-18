# Настройки Qaryx на Android TV

На Android TV обычная сборка автоматически включает меню Qaryx. Поддержка
определяется по режиму TV или наличию Leanback. При открытии раздела
лаунчер проверяет права доступа и доступные системные экраны. Если отдельного
экрана нет, попасть в штатные настройки можно из раздела «Система».
Приложение не запрашивает дополнительных прав при запуске.

На непроверенных моделях управление изображением, обработкой звука и HDMI
остаётся за прошивкой. Для прямого доступа к этим параметрам нужны совпадение
модели и платы с проверенным устройством и выданное WRITE_SECURE_SETTINGS.
Смена системного обработчика настроек доступна только в сборке tv и зависит
от прошивки.

## Проверка обычной сборки

На эмуляторе Android TV без расширенных прав можно проверить все девять
разделов и отсутствие аппаратных регуляторов конкретной модели.

```sh
./gradlew assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e tvSettings true dev.qaryx.launcher.test/dev.qaryx.launcher.HomeChecks
```

## Специальная сборка для ST5461D18-2

Сборка `tv` предназначена для локальной установки на Android 9, плата
`m7332_eu`. Она использует локальную подпись debug, совпадающую с ранее
установленной тестовой сборкой, с выключенной отладкой приложения.
Сборки debug и release не регистрируются обработчиками системных настроек
и не запрашивают WRITE_SECURE_SETTINGS.

## Установка

Выберите телевизор через переменную окружения ANDROID_SERIAL. Сохраните
исходный APK и проверьте его подпись перед обновлением. Не удаляйте
установленный пакет при несовпадении подписей, чтобы сохранить данные.

```sh
adb shell getprop ro.product.name
adb shell getprop ro.product.board
adb shell appops get dev.qaryx.launcher WRITE_SETTINGS
adb pull "$(adb shell pm path dev.qaryx.launcher | tr -d '\r' | sed -n '1s/^package://p')" before-tv.apk
./gradlew assembleTv testTvUnitTest lintTv
adb install -r app/build/outputs/apk/tv/app-tv.apk
adb shell pm grant dev.qaryx.launcher android.permission.WRITE_SECURE_SETTINGS
adb shell appops set dev.qaryx.launcher WRITE_SETTINGS allow
adb shell input keyevent 176
```

Выберите «Настройки» с подписью Qaryx Launcher и нажмите «Всегда».
Проверка через `adb shell cmd package resolve-activity --brief -a android.settings.SETTINGS`
должна показать `dev.qaryx.launcher/.TvSettings`.

WRITE_SECURE_SETTINGS даёт приложению широкий доступ к системным параметрам.
Выдавайте его только проверенной локальной сборке. Приложение не выполняет
команды root. Изменения параметров сохраняются сразу. Для регулировки уровней
используйте стрелки влево и вправо. Для переключателей нажимайте ОК.

## Проверка и ограничения

- Служба TVMenuSettingsService из com.android.tv.settings применяет параметры
  изображения и звука через MediaTek. Нельзя отключать этот пакет при использовании
  интеграции. Активных наблюдателей показывает `adb shell dumpsys content`.
- Проверьте кнопку настроек с главного экрана и из другого приложения.
  Явный вызов компонента MainSettings по-прежнему открывает штатный интерфейс.
- Для проверки подсветки запишите `adb shell settings get global picture_backlight`,
  измените уровень на один шаг и верните прежнее значение. В журнале
  TV_MtkTvConfig проверяйте g_disp__disp_back_light.
- В разделе заставки выбирайте установленную службу. На проверенной прошивке
  исходное значение screensaver_components указывало на отсутствующий пакет.
- Выбор сети, сопряжение, вход в аккаунт, системные операции с приложениями,
  язык и некоторые дополнительные параметры открывают отдельные экраны Android TV
  или провайдера. Таймер открывает штатный выбор времени выключения.
- Если ADB работает по Wi-Fi, отключение сети прервёт соединение. Отключение
  Bluetooth может лишить пользователя управления с пульта.

## Откат

Для разового открытия штатного меню выполните
`adb shell am start -n com.android.tv.settings/.MainSettings`.

Чтобы вернуть прежнюю сборку с сохранением данных, выполните команды ниже.
Для этого телевизора исходное состояние WRITE_SETTINGS было default, а
WRITE_SECURE_SETTINGS не запрашивалось. На других устройствах восстановите
их исходные значения.

```sh
adb shell pm revoke dev.qaryx.launcher android.permission.WRITE_SECURE_SETTINGS
adb shell appops set dev.qaryx.launcher WRITE_SETTINGS default
adb install -r before-tv.apk
adb shell cmd package resolve-activity --brief -a android.settings.SETTINGS
```

После отката обработчиком снова должен быть com.android.tv.settings/.MainSettings.
Откат APK не меняет сохранённые значения изображения, звука или других настроек.
