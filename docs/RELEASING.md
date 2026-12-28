# Release pipeline

Релиз **2.4.0** собирается через этот workflow; первым через него был
выпущен **2.3.1**. Релиз 2.3.0 был собран до его внедрения.
Workflow `.github/workflows/release.yml` описывает сборку, подпись,
аттестацию и публикацию.

## Как это работает

- **Push тега `v*`** запускает полный релиз и публикацию.
- **`workflow_dispatch`** запускает сборку с `publish=false` по умолчанию:
  это dry-run, который собирает все ассеты, `SHA256SUMS.txt` и attestations,
  но не создаёт GitHub Release. Для публикации нужно вручную выбрать
  `publish=true`.
- Job `guard` проверяет, что:
  - тег `vX.Y.Z` совпадает с `versionName` в `app/build.gradle`;
  - `versionCode` соответствует схеме `X.Y.Z → X*100 + Y*10 + Z`;
  - версия в `desktop/Cargo.toml` и `APP_VERSION` в `desktop/src/app.rs`
    совпадает с версией приложения.
- Android-job собирает 5 APK (`arm64-v8a`, `universal`, `armeabi-v7a`,
  `x86_64`, `x86`), подписывает их release-ключом из secrets и проверяет
  SHA-256 отпечаток сертификата через `apksigner`.
- Desktop-job переиспользует `.github/workflows/desktop.yml` и собирает
  Windows x64, macOS universal и Linux x64 архивы.
- Release-job (только он имеет `contents: write`, `id-token: write`,
  `attestations: write`) скачивает все ассеты, создаёт `SHA256SUMS.txt`,
  формирует тело релиза из `release-notes-<version>.md` и создаёт
  build provenance attestations для всех файлов через
  `actions/attest-build-provenance`. При `publish=true` публикует релиз
  через `gh release create`; при `publish=false` только загружает
  `release-dry-run-assets` как artifact workflow.

## Secrets (задаёт владелец, значения не коммитятся)

Нужны четыре repository secret:

| Secret | Назначение |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | Base64 от существующего `release.keystore` (не новый ключ!) |
| `ANDROID_KEYSTORE_PASSWORD` | Пароль keystore |
| `ANDROID_KEY_ALIAS` | Alias ключа |
| `ANDROID_KEY_PASSWORD` | Пароль ключа |

### Необязательная подпись desktop-сборок

Если секреты не заданы, desktop-сборки остаются без подписи (macOS — ad-hoc).
Для нормальной подписи можно добавить:

| Secret | Назначение |
|---|---|
| `WINDOWS_CERT_PFX_BASE64` | Base64 от PFX-сертификата подписи кода Windows |
| `WINDOWS_CERT_PASSWORD` | Пароль PFX |
| `MACOS_CERT_P12_BASE64` | Base64 от P12-сертификата Developer ID Application |
| `MACOS_CERT_PASSWORD` | Пароль P12 |
| `MACOS_KEYCHAIN_PASSWORD` | Пароль временной связки ключей (необязательно) |
| `MACOS_NOTARY_APPLE_ID` | Apple ID для notarytool |
| `MACOS_NOTARY_TEAM_ID` | Team ID для notarytool |
| `MACOS_NOTARY_PASSWORD` | App-specific password для notarytool |

Workflow сам подписывает `ZapretDesyncDPI.exe` через `signtool` и подписывает
`TgWsProxy.app`/`ZapretDesyncDPI.app` через `codesign`; при наличии
notary-секретов macOS-приложение отправляется в `notarytool` и stapler.

Загрузить секреты можно скрытым вводом через GitHub CLI (значения не
попадают в историю команд и чат):

```sh
gh secret set ANDROID_KEYSTORE_PASSWORD --repo Boltorev/ZapretDesyncDPI
gh secret set ANDROID_KEY_ALIAS --repo Boltorev/ZapretDesyncDPI
gh secret set ANDROID_KEY_PASSWORD --repo Boltorev/ZapretDesyncDPI
```

Для base64-keystore:

```sh
# Linux / macOS
base64 -w 0 keystore/release.keystore > /tmp/release.keystore.b64
gh secret set ANDROID_KEYSTORE_BASE64 --repo Boltorev/ZapretDesyncDPI < /tmp/release.keystore.b64
shred -u /tmp/release.keystore.b64
```

```powershell
# Windows PowerShell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("keystore\release.keystore")) | Set-Content -NoNewline "$env:TEMP\release.keystore.b64"
Get-Content -Raw "$env:TEMP\release.keystore.b64" | gh secret set ANDROID_KEYSTORE_BASE64 --repo Boltorev/ZapretDesyncDPI
Remove-Item "$env:TEMP\release.keystore.b64"
```

Ожидаемый SHA-256 отпечаток сертификата APK (проверяется workflow и должен
остаться неизменным):

`2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b`

## Проверка перед релизом

1. Обновите версию во всех местах (для текущего релиза используется
   **2.4.0**; первый релиз через этот workflow — **2.3.1**):
   - `app/build.gradle`: `versionName` и `versionCode`;
   - `desktop/Cargo.toml`: `version` (и `desktop/Cargo.lock` после `cargo check`);
   - `desktop/src/app.rs`: `APP_VERSION`;
   - создайте `release-notes-<version>.md`.
2. Проверьте локально:

   ```sh
   python3 scripts/check-release-version.py
   cargo test --manifest-path desktop/Cargo.toml
   cd desktop && cargo build --release
   cd .. && ./gradlew assembleDebug
   actionlint -shellcheck=
   gitleaks detect --source . --log-opts="--all" --config .gitleaks.toml --redact
   ```

3. Запустите `Release` workflow вручную с `publish=false` и убедитесь, что
   все jobs зелёные, а `release-dry-run-assets` содержит 9 файлов
   (8 ассетов + `SHA256SUMS.txt`).
4. Создайте и запушьте тег `v<version>` — он запустит публикацию.

## Проверка скачанного релиза

```sh
sha256sum -c SHA256SUMS.txt
gh attestation verify "ZapretDesyncDPI-<version>-universal.apk" --repo Boltorev/ZapretDesyncDPI
apksigner verify --print-certs "ZapretDesyncDPI-<version>-universal.apk"
```

Attestations создаются для всех файлов релиза, включая `SHA256SUMS.txt`.
Релиз `v2.3.0` был собран до внедрения этого workflow и не имеет
attestation; для него доступны проверка SHA-256 и подписи APK.

## Upstream-зависимости

Desktop-скрипты скачивают `TgWsProxy` и `hev-socks5-tunnel` только после
сверки SHA-256 с `desktop/scripts/upstream-hashes.txt`; при обновлении
версий upstream нужно обновить и манифест хешей.

## TODO по лицензированию

См. [`docs/TODO-GPLV3.md`](TODO-GPLV3.md).
