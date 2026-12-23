# Cepu

Aplikasi Android yang meneruskan notifikasi ke webhook HTTP yang bisa dikonfigurasi. Status: engine pengiriman jalan, UI belum ada.

## Build

Butuh JDK 17+ dan Android SDK (`ANDROID_HOME`, atau `sdk.dir` di `local.properties`).

```sh
./gradlew assembleDebug
./gradlew lintRelease assembleRelease
```

## Release signing

Keystore dan password tidak pernah masuk repo. Set di `~/.gradle/gradle.properties`:

```properties
cepu.signing.properties=<path absolut ke keystore.properties>
```

File itu berisi `storeFile` (path absolut), `storePassword`, `keyAlias`, dan `keyPassword`. Tanpa itu `assembleRelease` menghasilkan APK unsigned.

Backup keystore-nya: kalau hilang, update berikutnya memaksa uninstall, dan rules serta secrets ikut terhapus.
