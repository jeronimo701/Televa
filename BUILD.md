# Сборка «Телевы» 0.2.0

Это исходный проект Android-приложения: Kotlin/Java, разметка и ресурсы, Gradle, тесты и код аудиодекодера MP2. Версия APK: 0.2.0, versionCode 37, пакет ru.jeronimo701.evatv.

## Android
- JDK 17
- Gradle 8.11.1
- Android SDK Platform 35 и Build Tools 35.0.0
- Доступ к Google Maven и Maven Central для первого запуска

Укажите путь к Android SDK через ANDROID_HOME или в локальном файле local.properties (его нет в репозитории).

~~~sh
gradle --no-daemon -PtelevaPublic=true :app:testDebugUnitTest :app:assembleRelease
~~~

Результат: app/build/outputs/apk/release/app-release.apk. Собственная сборка в этом режиме использует локальный Android debug-ключ сборщика. Он не входит в архив. Сборка с другим сертификатом не обновит официальный APK поверх существующей установки Android.

## MP2
Предсобранные библиотеки лежат в app/src/main/jniLibs. Для их пересборки: распакуйте native-mp2/ffmpeg-6.1.7.tar.xz, установите Android NDK r28c (28.2.13676358), Bash и make. Запустите из корня для каждого ABI:

~~~sh
bash native-mp2/build-mp2.sh /path/to/ffmpeg-6.1.7 /path/to/android-ndk arm64-v8a 2
~~~

ABI в поставке: arm64-v8a, armeabi-v7a, x86_64 и x86. Скрипт кладёт библиотеки в app/src/main/jniLibs/ABI. Уведомления и лицензии FFmpeg и AndroidX находятся в app/src/main/assets/licenses/mp2/ и сохраняются в APK.

В публичном проекте нет локальных плейлистов, кэша EPG, данных пользователей и файлов подписи. Источники по умолчанию приложение загружает по сети.
