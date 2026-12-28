# Сборка Телева 0.2.2

Пакет production `ru.jeronimo701.evatv`, namespace `ru.jeronimo701.evatv`, versionName `0.2.2` и versionCode 70. Release без отладки, оптимизация R8. Отдельная Preview использует `televaPreview=true`; это не production APK.

## Gradle
JDK 17, Gradle 8.11.1, AGP 8.9.2/Kotlin 2.0.21, Android SDK Platform 35 / Build Tools 35.0.0. Укажите ANDROID_HOME вашего Android SDK. В корне проекта:

```
gradle --no-daemon -PtelevaPublic=true :app:testReleaseUnitTest :app:assembleRelease
```

Host-тесты, проверяющие исходные XML/Gradle-файлы, запускайте с рабочей директорией корня проекта. Release создаётся **неподписанным**: подпишите отдельно своим ключом; производственный ключ проекта не публикуется. Не используйте произвольный debug-ключ для обновления существующей установки.

## Проверенная standalone-сборка опубликованного APK
JDK17, Python3.13, Kotlin 2.0.21 K2, Android SDK android-37.1/android.jar, Build Tools 37.0.0 и R8 8.7.18 из AGP builder 8.7.3. `build-preview/package-stable.py` — производственная адаптация ранее проверенного Preview30 builder: оригинальный production AndroidManifest, code70, точное R8-правило с AAPT2/consumer rules, DEX compressed, JNI stored и zipalign -P 16. Все runtime/compiler/r8 зависимости сверяются с опубликованными SHA256 списками в `build-preview/`; используйте только эти официальные Maven/Google артефакты. `build-preview/package-preview.py` оставлен для воспроизведения исторической Preview29.

Задайте `TELEVA_SOURCE` (корень проекта), `TELEVA_TOOLCHAIN` (каталог с `runtime`, `compiler`, `r8` и новым `manual-package`), `ANDROID_BUILD_TOOLCHAIN` (build-tools 37.0.0), `TELEVA_ANDROID_JAR` (android-37.1/android.jar); JDK17 в PATH, затем `python build-preview/package-stable.py`. Скрипт выполняет 266 host unit-теста. Итог `manual-package/aligned.apk` неподписан; подпись выполняется отдельно. Официальные ABI и библиотеки в репозитории сохраняются byte-identical.

## Нативный FFmpeg MP2 / AC-3 / E-AC-3
Все четыре prebuilt ABI сохранены. Полный upstream FFmpeg 6.1.7 с detached signature, JNI и сценарий сборки присутствуют в `native-mp2`; исходный архив SHA256 `bda602e66efa78163a8c6d3280b984f75e680d6fe4d521761fa8d72c816e2e08`. Распакуйте его, установите Android NDK r28c (28.2.13676358), Bash и make. Для каждого ABI `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` выполните `bash native-mp2/build-mp2.sh /path/to/ffmpeg-6.1.7 /path/to/android-ndk ABI 2`. Сохраните LGPL/Apache notices в `app/src/main/assets/licenses/mp2/`, не удаляйте исходники и обязательные уведомления при перераспространении.

## Проверки
266/266 host JUnit tests; R8, ZIP CRC and 16 KiB alignment verified, all 16 original JNI libraries byte-identical. Physical Preview30 accepted by the user; production 0.2.2 installation not exercised on a device by the builder. Prior production 0.2.0 to 0.2.1 was tested on Android35 with synthetic preferences and local silent HLS, not a production 0.2.2 test. See CHANGELOG-0.2.2.md. Public source excludes private playlists, EPG databases, QA logs, keys and caches.
