# Unrealnoob Launcher — патч №1 (тема и главный экран)

Лицензия: **GPL-3.0**. Исходники обязаны оставаться открытыми, файл `LICENSE` не удалять.

## Что изменено

- **Название:** `app_name` = «Unrealnoob Launcher» (`values/strings.xml`, `values-vi/strings.xml`).
- **Палитра:** фиолетовая (`#8B3DFF`, неон `#B26CFF`), тёмные панели. Цвета лежат в `res/values/colors.xml` и `res/values-night/colors.xml` (имена `unreal_*`).
- **Тема по умолчанию:** фиолетовый акцент и тёмный режим (`themeMode = 2`). Переключатель в настройках работает как раньше, светлый режим тоже читаем.
- **Фон:** новый пиксельный космос (`res/drawable/background_dark.jpg`, `background_light.jpg`). Видеофон не тронут.
- **Шрифт:** Pixelify Sans (OFL, есть кириллица) в `res/font/pixelify_sans.ttf`. Применён к имени аккаунта, названию версии, кнопке и подписям меню. Лицензия: `docs/licenses/PixelifySans-OFL.txt`.
- **Левое меню:** новый класс `FCLLabeledMenuView` (иконка + подпись, плашка у выбранного пункта). Подписи берутся из `contentDescription`. На экранах уже 700dp подписи скрываются, меню остаётся иконками.
- **Правая панель:** тёмная рамка, карточка версии с фоном `bg_unreal_card`.
- **Кнопка Play:** фиолетовый градиент с неоновой рамкой (`MainActivity.createBackground`), текст «Play» / «Играть».

Id во `activity_main.xml` не менялись, логика `MainActivity` не тронута, кроме двух функций отрисовки фона
(`updateLeftMenuBackground`, `createBackground`).

## Сборка

1. Открыть папку в Android Studio (JDK 17, Gradle 8.14.4 и AGP из проекта), дождаться Gradle Sync. Нужен интернет (зависимости) и NDK 27.0.12077973 (Android Studio предложит скачать).
2. Для одной архитектуры быстрее: `./gradlew :FCL:assembleDebug -Darch=arm64`. APK лежит в `FCL/build/outputs/apk/debug/`.
3. Ключи `curse.api.key` и `oauth.api.key` необязательны, задаются в `local.properties`.
4. Подпись: если пароль keystore апстрима не задан (`FCL_KEYSTORE_PASSWORD` или `pwd` в `local.properties`), `debug` и `release` подписываются `debug-key.jks` из репозитория (правка в `FCL/build.gradle.kts`, блок `buildTypes`). Вариант `fordebug` всегда подписан `debug-key.jks` и ставится как `com.unrealnoob.launcher.debug`, рядом с обычной версией. Для публикации нужен свой keystore: Нужен свой keystore.

## Статус проверки

Патч **не собирался и не запускался на устройстве**. Проверено скриптами: XML корректен, все ресурсы
`@color/@drawable/@string/@font` и `R.*` существуют, Java-класс проходит парсер. Kotlin-правки небольшие,
но компилятором не проверены. Если Gradle выдаст ошибку, пришлите её текст.

## Патч №2 — кнопка «Inject UnrealNoob Client»

Кнопка стоит в правой панели между карточкой версии и Play (`inject_client` в `activity_main.xml`, фон `bg_unreal_inject`).
Одно нажатие:

1. скачивает Minecraft 1.21.11 и ставит последний Fabric Loader (версия называется `UnrealNoob-1.21.11`);
2. создаёт папку `mods` этой версии (с учётом изоляции версий, как и при запуске игры);
3. кладёт в неё Fabric API (последний билд под 1.21.11 с Modrinth) и UnrealNoob v4 из assets;
4. выбирает версию, остаётся нажать Play.

Повторное нажатие работает как «обновить/починить»: игра заново не качается, Fabric API докачивается только если его нет,
клиент перезаписывается копией из assets, старые `unrealnoo*.jar` в `mods` удаляются.

Файлы:

- `fcl/util/UnrealClientInstaller.java` — вся логика (штатные `GameBuilder`, `FabricAPIVersionList`, `TaskDialog`);
- `assets/unrealnoob/unrealnooonmeV4-4_0_0_mc1_21_11.jar` — клиент внутри APK;
- строки `unreal_inject_*` (en, ru), drawable `bg_unreal_inject`;
- `MainActivity.kt`: слушатель клика и ветка в `onClick`.

Обновить клиент: заменить jar в `assets/unrealnoob/` и поправить `CLIENT_FILE_NAME` в `UnrealClientInstaller`.

Проверка после объединения с полным проектом (статическая): все импорты и сигнатуры `UnrealClientInstaller` сверены с исходниками;
все `@string/@drawable/@color/@font/@xml/@id` в `activity_main.xml` и `bg_unreal_inject.xml` и все `R.string.*` существуют; XML валиден,
дубликатов id и строк нет; jar клиента проходит проверку архива (Fabric-мод `unreal_noob_me`, Minecraft 1.21.11).
Сборка Gradle и запуск на устройстве не выполнялись.

## Дальше (патч №3)

Индикатор Online, профили устройств (рендерер, RAM, JVM-флаги по SoC), лимит FPS, остальные экраны в том же стиле.

## Патч №3 — быстрое создание кнопок (как в Zalith)

- «Добавить кнопку / направление» больше не открывает диалог: контрол сразу появляется по центру экрана и выделяется, левое меню закрывается (`GameMenu.placeAtCenter`, `ViewManager.addViewAndSelect`).
- В «Стандартных настройках» кнопки есть строка «Клавиша»: показывает текущий бинд (`KeycodeNames`), по нажатию открывается картинка клавиатуры (`SelectKeycodeDialog`). Бинд пишется в `pressEvent` (клавиша зажата, пока зажата кнопка).
- Строки `edit_view_new_button`, `edit_button_key_bind`, `edit_button_key_bind_choose` (en, ru).

Статически сверено с исходниками (все методы, `FCLKeycodes.*`, импорты существуют). Gradle-сборка не выполнялась.

## Патч №4 — оптимизация игры и лаунчера (без изменения настроек игры)

Дальность прорисовки, чанки, графика и прочие настройки Minecraft **не трогаются**. Правки только на уровне JVM, процесса и сборки.

Игра:

- `DefaultLauncher.appendPerformanceJvmArgs`: G1GC с короткими паузами (MaxGCPauseMillis=40, ограниченное число GC-потоков для big.LITTLE), `ExplicitGCInvokesConcurrent`, `-UsePerfData`, `-DontCompileHugeMethods`, `-Dorg.lwjgl.util.NoChecks=true`, отключены JMX и Jansi у log4j. Флаги ставятся как «по умолчанию»: любой можно переопределить в JVM-аргументах версии. Если там уже выбран свой GC, а также на 32-бит и на 1–2 ядрах, настройка GC пропускается. Добавлен `-XX:+IgnoreUnrecognizedVMOptions` первым флагом, чтобы незнакомый флаг не ронял запуск на конкретной сборке JVM.
- `FCLauncher.launchProcess`: у потока JVM (он же главный/рендер-поток игры) приоритет `THREAD_PRIORITY_DISPLAY`.
- `JVMActivity.enableSustainedPerformance`: Sustained Performance Mode на устройствах, которые его поддерживают (меньше просадок FPS из-за перегрева).

Лаунчер и сборка:

- `FCL/src/main/jni/CMakeLists.txt`: нативные библиотеки в debug больше не собираются с `-O0` (`-O2 -g0`).
- `FCL/build.gradle.kts`: сборка `debug` больше не `debuggable` (ART работает быстрее); `fordebug` остаётся debuggable для тестов.
- `FCL/src/main/baseline-prof.txt`: baseline-профиль, быстрее холодный старт и плавнее экраны.
- `gradle.properties`: параллельная сборка, кэш сборки, больше памяти демону.

Если после обновления игра не стартует, уберите изменения JVM-флагов: добавьте в JVM-аргументы версии `-XX:+UseSerialGC` (отключает наш блок GC) или пришлите лог.
Сборка Gradle и запуск на устройстве здесь не выполнялись, проверен только синтаксис Java.

## Патч №5 — фоны Snow / End / Minecraft и жёсткая оптимизация

Переключатель фона: три кнопки **Snow | End | Minecraft** в правой панели, сразу под скином (`bg_switcher` в `activity_main.xml`).
Выбор запоминается (`launcher` → `bgMode`).

- **End** — как раньше: картинка темы и видеофон (если выбран).
- **Snow** — ночной новогодний фон: луна, звёзды, ёлки с гирляндами, подарки под ёлками, падающие подарки, боке (мягкие мерцающие огни), три слоя снега с ветром.
- **Minecraft** — пиксельный пейзаж из блоков: трава/земля/камень с рудами, озёра с песком, дубы, солнце и плывущие облака.

Файлы: `com/mio/ui/view/SceneBackgroundView.kt` (оба фона), `bg_unreal_chip.xml`, `color/unreal_chip_text.xml`, стиль `UnrealBgChip`, строки `unreal_bg_*`, правки в `MainActivity.kt` (`BgMode`, `applyBackgroundMode`).

Оптимизация фона:

- вся статика рисуется один раз в маленький bitmap (снег — 0.5x, майнкрафт — «текселями» ~250x112 без фильтра); в кадре один `drawBitmap` + по одному `drawPoints` на слой снега;
- ноль аллокаций в кадре, движение по `dt`, лимит 30 кадров/с (20 на не-главных страницах и в режиме экономии заряда);
- цикл Choreographer работает только когда вью видно и лаунчер на экране (`onPause` останавливает);
- адаптивное качество: при просадке кадров число частиц плавно падает до 30%; на слабых устройствах старт с 60%;
- при выключенных системных анимациях фон статичный;
- в режимах Snow/Minecraft большая картинка темы не держится в памяти, видеодекодер освобождается.

Оптимизация игры (`DefaultLauncher.appendPerformanceJvmArgs`, все флаги «по умолчанию» и переопределяются JVM-аргументами версии):
`UseStringDeduplication`, `G1HeapRegionSize=8M`, `ReservedCodeCacheSize=256m`, `SegmentedCodeCache` (Java 9+), число JIT-потоков по ядрам,
`PerfDisableSharedMem`, `-Djava.net.preferIPv4Stack=true`. Настройки самой игры не меняются.

Не включал: R8/minify и `-ffast-math`/hidden visibility в нативе. Без возможности собрать и проверить это легко ломает JNI и рефлексию.

Статус: Gradle-сборка и запуск на устройстве не выполнялись, Kotlin компилятором не проверен. Если будет ошибка сборки, пришлите текст.

## Патч №6 — кнопка «Add mods» в главном меню Minecraft (Modrinth без перезапуска)

Настройка **«Кнопка „Добавить моды“ в меню игры»** (Настройки лаунчера → группа «В игре»), **включена по умолчанию**
(`SharedPreferences "launcher"` → `unrealAddMods`, по умолчанию `true`).

Как это работает:

1. Мод `UnrealAddMods` (папка `UnrealAddMods/`, Fabric + Loom, Yarn, Minecraft 1.21.11) лежит в assets лаунчера:
   `FCL/src/main/assets/unrealnoob/unrealnoob-addmods.jar`.
2. Перед каждым запуском игры `AddModsInstaller.sync` (хук в `LauncherHelper.launch0`) кладёт jar в `mods` версии
   или убирает его, если настройка выключена. Кладётся только там, где он заработает: Fabric Loader, Minecraft 1.21.11 и
   установленный Fabric API (мод от него зависит, без него Fabric не запустит игру). «Inject UnrealNoob Client» тоже ставит его.
3. В игре в главном меню под Singleplayer / Multiplayer / Options появляется кнопка **Add mods**. Экран: поиск по Modrinth
   (только Fabric, версия игры берётся из Fabric Loader, только клиентские/универсальные моды), по пустому запросу показаны самые
   скачиваемые, кнопка Install у каждой строки.
4. Install: качает последнюю версию мода и его обязательные зависимости (Fabric API пропускается), проверяет SHA-512,
   кладёт в `mods`, затем пробует подгрузить без перезапуска (`HotLoader`: `FabricLauncher.addToClassPath` + вызов entrypoint'ов
   main/client). Статус на кнопке: **Active** (работает сейчас), **Saved** (сохранён, включится при следующем запуске), **Retry**.

### Важное ограничение «без перезапуска»

Fabric Loader не умеет добавлять моды в запущенную игру, а `HotLoader` — лёгкий загрузчик, а не аналог Hotwire (тот переписывает
байткод и состояние игры). Поэтому «на лету» подгружаются только простые моды: без mixin, без `assets/` и `data/` внутри, без
access widener, без вложенных jar, без method-entrypoint и language adapter'ов (Kotlin), и только если их зависимости уже загружены.
Все остальные (а это большинство популярных модов) честно получают статус **Saved**: файл уже скачан, перезапуск игры включит его.
Проверка идёт до любых действий, поэтому игра не остаётся в полусломанном состоянии. Если нужна полноценная горячая подгрузка
любых модов, это отдельная большая задача (инструментация JVM), либо можно поставить сам Hotwire с Modrinth.

### Сборка мода (нужен JDK 21)

Для Minecraft 1.21.11 Loom требует Java 21, а Android Studio обычно работает на JDK 17, поэтому мод собирается отдельным Gradle:

- автоматически: задайте путь к JDK 21 в `local.properties` (`java21.home=/путь/к/jdk-21`) или переменной `JAVA21_HOME`;
  задача `buildAddMods` (подключена к `merge*Assets`) соберёт `UnrealAddMods` и положит jar в assets. Если jar уже лежит в
  assets, ничего не пересобирается; удалите его, чтобы пересобрать;
- вручную: `cd UnrealAddMods && ./gradlew build` (JDK 21), затем скопировать `UnrealAddMods/build/libs/unrealnoob-addmods-1.0.0.jar`
  в `FCL/src/main/assets/unrealnoob/unrealnoob-addmods.jar`.

Если jar нет, лаунчер собирается и работает как раньше, в лог пишется предупреждение, кнопки в игре не будет.

### Статус проверки

Не собиралось и не запускалось (в среде нет Gradle-репозиториев Android/Fabric и самого Minecraft). Что проверено:
имена классов и методов Minecraft в `UnrealAddMods` сверены с маппингами Yarn 1.21.11 и исходниками Fabric API 0.141.7 /
Fabric Loader 0.17.3; Java-код мода прошёл `javac` против заглушек этих API; Kotlin-файлы лаунчера прошли парсер `kotlinc`
(синтаксических ошибок нет, полную компиляцию сделает Gradle); XML и ресурсы валидны. Если Gradle выдаст ошибку, пришлите её текст.

## Патч №7 — запись игры (плавающая кнопка)

В игре поверх экрана появляется плавающая круглая кнопка записи (как в Replay Mod). Включена по умолчанию, выключается в
Настройки лаунчера → «В игре» → «Кнопка записи в игре» (`SharedPreferences "launcher"` → `unrealRecordButton`).

- Нажатие: начать / остановить запись. При первом старте Android показывает системный запрос на запись экрана.
- Кнопку можно перетащить в любое место, позиция запоминается (`recordBtnX`, `recordBtnY`).
- Во время записи кнопка красная, показывает таймер и становится полупрозрачной (она попадает в кадр, т.к. запись идёт с экрана).
- Видео (mp4, H.264, 30 fps, до 1920 по длинной стороне) сохраняется в **`Movies/UnrealNoob/`** (видно в галерее). Пока только видео, без звука.
- Остановить запись можно и из уведомления. При закрытии игры идущая запись сохраняется.

Файлы: `com/mio/record/GameRecordService.kt` (foreground-сервис `mediaProjection`), `com/mio/record/RecordFloatButton.kt` (кнопка),
правки в `JVMActivity` (добавление кнопки, остановка в `onDestroy`), `AndroidManifest.xml` (разрешение
`FOREGROUND_SERVICE_MEDIA_PROJECTION` и сервис), настройки (`LauncherSettingAdapter`/`LauncherSettingPage`), строки `unreal_record_*` (en, ru).

Статус: Gradle-сборка и запуск на устройстве не выполнялись, Kotlin компилятором не проверен.

## Патч №8 — раскладка главного меню как в референсе

Только раскладка и подписи, цвета/фоны/логика не менялись, все id сохранены.

- **Левое меню:** порядок Home → Install → Control Layouts → Versions → Multiplayer → Settings → Back. У каждого пункта две строки: жирный заголовок и мелкий подзаголовок (как «Home / Dashboard» на фото). Подзаголовок задаётся атрибутом `app:menu_subtitle` (`FCLLabeledMenuView`, `attrs.xml`). Download теперь подписан «Install», Controller — «Control Layouts» (ru: «Установка», «Раскладки»). Пункты, которых нет на фото (Versions, Multiplayer, Settings, Back), оставлены.
- **Правая панель:** подпись «YOUR VERSION» над карточкой версии, под «Play» добавлена строка «START YOUR ADVENTURE». Переключатель фона Snow/End/Minecraft и кнопка Inject на месте.
- Строки `unreal_menu_*_sub`, `unreal_your_version`, `unreal_launch_sub` (en, ru).

Статус: Gradle-сборка не выполнялась, XML валиден, дублей id нет.

### Патч №8 — слияние в полный исходник

Этот архив — полный проект: патч №7 + файлы патча №8 (`FCLLabeledMenuView.java`, `attrs.xml`, `strings.xml` en/ru, `activity_main.xml`).
При слиянии добавлена одна мелочь: у `your_version_label` стоит `layout_constraintVertical_bias="1"`, чтобы подпись «YOUR VERSION»
прижималась к карточке версии, а не плавала посередине свободного места.

Проверка (статическая): XML валиден, дублей id и строк нет, все `@string/@drawable/@font/@id` из `activity_main.xml` существуют,
новые строки есть в en и ru, `FCLLabeledMenuView` проходит `javac` на уровне синтаксиса. Gradle-сборка не выполнялась.
`FCL/src/main/assets/unrealnoob/unrealnoob-addmods.jar` в архиве отсутствует: без него лаунчер собирается, но кнопки «Add mods» в игре не будет
(как собрать — в разделе патча №6).

## Патч №9 — всё для полноценной сборки APK

- `.github/workflows/build-apk.yml` — сборка в облаке GitHub Actions: сначала мод `UnrealAddMods` (JDK 21) кладётся в
  `FCL/src/main/assets/unrealnoob/unrealnoob-addmods.jar`, затем APK (JDK 17, SDK 35, NDK 27.0.12077973, CMake 3.18.1).
  Архитектура и вариант (Debug/Release) выбираются при запуске, APK приходит в Artifacts.
- `scripts/build-addmods.sh` — то же для мода локально (`JAVA21_HOME=... ./scripts/build-addmods.sh`).
- `local.properties.example` — шаблон путей SDK/JDK 21 и необязательных ключей.
- `README.md` — инструкции по обоим способам сборки.

Подпись: пока не задан свой keystore, APK подписывается `debug-key.jks` (см. патч №1). Для публикации нужен свой ключ.
Статус: в среде, где готовился патч, нет доступа к Google/Maven/Gradle-репозиториям, поэтому сам APK здесь не собирался.

## Патч №9 — главный экран как в референсе

Меняется только главный экран (`activity_main.xml`, `ui_main.xml`, `FCLLabeledMenuView`, три функции в `MainActivity`), id и логика кнопок сохранены.

- Навигация переехала в верхнюю панель с логотипом и названием (Home, Install, Control Layouts, Versions, Multiplayer, Settings, Back). На экранах от 920dp видны все подписи, на более узких только у выбранного пункта.
- Центр главной: логотип и надпись «UnrealNoobMe LAUNCHER» (3D-скин на главной скрыт).
- Правая панель: тёмная неоновая рамка, аватар, зелёный индикатор, имя, тип аккаунта, кнопка «Rec Edit» (открывает страницу аккаунта), переключатель фона, «YOUR VERSION», карточка версии, «Inject UnrealNoob Client» с иконкой молнии.
- Кнопка Play перенесена вниз по центру (видна только на главной), внизу строка статуса и «Версия: 1.0.0».
- Кнопки сворачивания/закрытия окна из референса не добавлялись (на Android их нет).

Статус: Gradle-сборка не выполнялась, проверен только XML.

## Патч №11 — главный экран по референсу
Арт и панели вырезаны из картинки-референса (res/drawable-nodpi/ref_*.jpg), холст 1672x941 с сохранением пропорций.
Ник, аватар, тип аккаунта, версия и статус рисуются поверх. Переключатель фона и смена сторон меню убраны.
Исправлена ссылка на ic_launcher_round (mipmap). Gradle-сборка не выполнялась.

## Патч №14: анимация главной и новый Rec Editor

- `HomeFxView`: поверх арта главной (свечение, плавно летящий дракон `ref_dragon.png`, искры, мягкая подсветка и плавное нажатие кнопок). Работает только на главной, выключается вместе с системными анимациями.
- Rec Editor: английский язык, неоновые кнопки с иконками, обрезка перетаскиванием ручек (`TrimBar`), Undo, выбор нескольких видео сразу.

Статус: Gradle-сборка и запуск на устройстве не выполнялись.
