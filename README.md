# Unrealnoob Launcher

Android-лаунчер Minecraft: Java Edition с кнопкой «Inject UnrealNoob Client» и быстрым редактором управления.

Проект распространяется под лицензией **GPL-3.0** (файл `LICENSE`), исходный код должен оставаться открытым.

## Сборка APK без компьютера и Android Studio (GitHub Actions)

1. Создайте репозиторий на GitHub и загрузите в него содержимое папки `UnrealNoob-src`.
2. Вкладка **Actions → Build APK → Run workflow** (архитектура `arm64`, вариант `Debug`).
3. Через 15–30 минут APK появится в разделе **Artifacts** запуска. Workflow сам собирает мод «Add mods» (JDK 21), потом APK (JDK 17, NDK 27.0.12077973).

## Локальная сборка

1. JDK 17, Android SDK (platform 35, build-tools 35.0.0, NDK 27.0.12077973, CMake 3.18.1). Скопируйте `local.properties.example` в `local.properties`.
2. Мод «Add mods» (нужен JDK 21): `JAVA21_HOME=/путь/к/jdk-21 ./scripts/build-addmods.sh`
3. `./gradlew :FCL:assembleDebug -Darch=arm64`
4. APK: `FCL/build/outputs/apk/debug/`

Без шага 2 лаунчер тоже соберётся, но кнопки «Add mods» в игре не будет.
