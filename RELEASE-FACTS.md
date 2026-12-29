# RELEASE-FACTS — сведения о релизах

Файл фиксирует фактические данные опубликованных релизов и служит шаблоном
для новых версий.

## Текущий релиз: v2.4.1

**Статус:** собран и опубликован workflow `.github/workflows/release.yml`
(тег `v2.4.1`, GitHub Actions run
https://github.com/Boltorev/ZapretDesyncDPI/actions/runs/52494969153).
Для всех файлов созданы build provenance attestations.

- Релиз: https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/v2.4.1
- Тег: `v2.4.1`
- Коммит: `300b2e8bd0752da2da3536a0db40c6a8c243e9cc`
- `versionCode` / `versionName`: `241` / `2.4.1`
- Подпись APK: тот же release-ключ, что и у предыдущих версий.
- SHA-256 отпечаток сертификата APK:
  `2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b`
- Проверка attestation:
  `gh attestation verify ZapretDesyncDPI-2.4.1-universal.apk --repo Boltorev/ZapretDesyncDPI`

| Asset | Bytes | SHA-256 |
|---|---:|---|
| `ZapretDesyncDPI-2.4.1-universal.apk` | 15 167 567 | `2971c3bbb8fc75fd61507fb2a0b51c3a9b414cc5a1f91dd7bfcf1532ce31cbfd` |
| `ZapretDesyncDPI-2.4.1-arm64-v8a.apk` | 9 085 338 | `bcb1f70ea2ac9676dd59dbf5ace8be50bfed0059f8d4e6b6fe838883f0e2bc09` |
| `ZapretDesyncDPI-2.4.1-armeabi-v7a.apk` | 7 832 748 | `015db3652e2fade09762669bcccb5a9393b315796a9166045de4d951805aadcc` |
| `ZapretDesyncDPI-2.4.1-x86_64.apk` | 6 941 739 | `c4bd68996883e37941358441828cab75f71aaeff044a1133d885c7803985fe4a` |
| `ZapretDesyncDPI-2.4.1-x86.apk` | 7 010 739 | `a7e3bce8b501c6a3c9c089387c4790db3d927aaa4e57957b92826f03dc362ede` |
| `ZapretDesyncDPI-2.4.1-windows-x64.zip` | 26 061 191 | `92c889276ee5b826d901427250566b36e24624c199b0187c841824f792a39dfa` |
| `ZapretDesyncDPI-2.4.1-macOS-universal.zip` | 45 809 854 | `51a268787e75c5de381f1e9a8d07719781164939bc0dd1a6a3af5722e888f67b` |
| `ZapretDesyncDPI-2.4.1-linux-x64.tar.gz` | 63 825 688 | `e6a36259f72a40b1607751109ec5e9be40cf9854903b22fd9a2e194b0c398f05` |
| `SHA256SUMS.txt` | 820 | `cceefeb55e0878977cef7ac8bb7f59ed436a4c6056e59fc2254386d35cbdfe3c` |

## Предыдущие релизы

- **v2.4.0** — 2026-12-29, собран через release workflow (run 52467704651),
  9 ассетов, attestations для всех файлов, тот же сертификат APK.
  Хеши и размеры — в истории git (`docs/releases/release-notes-2.4.0.md`).
- **v2.3.2** — 2026-12-29, собран через release workflow (run 52277963642),
  9 ассетов, attestations для всех файлов, тот же сертификат APK.
  Хеши и размеры — в истории git (`docs/releases/release-notes-2.3.2.md`).
- **v2.3.1** — 2026-12-27, первый релиз, собранный через release workflow;
  9 ассетов, attestations для всех файлов, тот же сертификат APK.
  Хеши и размеры — в истории git (`docs/releases/release-notes-2.3.1.md`).
- **v2.3.0** — 2026-12-26, собран локально до внедрения release workflow;
  attestations отсутствуют. 9 ассетов, тот же сертификат APK.
  Хеши и состав зафиксированы в `docs/releases/release-notes-2.3.0.md` и истории git.
- **v2.2.0** — 2026-12-22, 9 ассетов, подпись тем же сертификатом.
- **v2.1.0**, **v2.0.4**, **v2.0.1**, **v2.0.0** — предыдущие версии
  successor-ветки.

## Шаблон записи для нового релиза

Заполняется после успешного запуска `.github/workflows/release.yml`.

```markdown
## Релиз: vX.Y.Z

- **Статус:** опубликован release workflow
- **Тег:** `vX.Y.Z`
- **Коммит:** `<full commit SHA>`
- **Workflow run:** <https://github.com/Boltorev/ZapretDesyncDPI/actions/runs/...>
- **Release:** <https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/vX.Y.Z>
- **Attestation:** `gh attestation verify ZapretDesyncDPI-X.Y.Z-universal.apk --repo Boltorev/ZapretDesyncDPI`
- **versionCode / versionName:** `XXX` / `X.Y.Z`
- **SHA-256 отпечаток сертификата APK:**
  `2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b`

| Asset | Bytes | SHA-256 |
|---|---:|---|
| `ZapretDesyncDPI-X.Y.Z-universal.apk` | ... | `...` |
| `ZapretDesyncDPI-X.Y.Z-arm64-v8a.apk` | ... | `...` |
| `ZapretDesyncDPI-X.Y.Z-armeabi-v7a.apk` | ... | `...` |
| `ZapretDesyncDPI-X.Y.Z-x86_64.apk` | ... | `...` |
| `ZapretDesyncDPI-X.Y.Z-x86.apk` | ... | `...` |
| `ZapretDesyncDPI-X.Y.Z-windows-x64.zip` | ... | `...` |
| `ZapretDesyncDPI-X.Y.Z-macOS-universal.zip` | ... | `...` |
| `ZapretDesyncDPI-X.Y.Z-linux-x64.tar.gz` | ... | `...` |
| `SHA256SUMS.txt` | ... | `...` |
```

## Legacy-теги

`v0.7.4.5`, `v0.7.3.5`, `v0.7.2.1`, `v0.7.1`, `v0.7.0`, `v0.6.7`, `v0.6.6`,
`v0.6.4`, `v0.6.2` — старые релизы ZapretByeDPI, сохранены в истории.
