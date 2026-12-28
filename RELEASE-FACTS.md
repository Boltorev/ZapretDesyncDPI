# RELEASE-FACTS — сведения о релизах

Файл фиксирует фактические данные опубликованных релизов и служит шаблоном
для новых версий.

## Текущий релиз: v2.3.2

**Статус:** собран и опубликован workflow `.github/workflows/release.yml`
(тег `v2.3.2`, GitHub Actions run
https://github.com/Boltorev/ZapretDesyncDPI/actions/runs/52277963642).
Для всех файлов созданы build provenance attestations.

- Релиз: https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/v2.3.2
- Тег: `v2.3.2`
- Коммит: `cc82ed0141b97f3cc6949cc4ca0427c5e6585011`
- `versionCode` / `versionName`: `232` / `2.3.2`
- Подпись APK: тот же release-ключ, что и у предыдущих версий.
- SHA-256 отпечаток сертификата APK:
  `2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b`
- Проверка attestation:
  `gh attestation verify ZapretDesyncDPI-2.3.2-universal.apk --repo Boltorev/ZapretDesyncDPI`

| Asset | Bytes | SHA-256 |
|---|---:|---|
| `ZapretDesyncDPI-2.3.2-universal.apk` | 15 023 854 | `01618b5bc7467c94e999c4ed9e0fe87c5c3594d87a37ec6fb0f4c07aee576761` |
| `ZapretDesyncDPI-2.3.2-arm64-v8a.apk` | 8 941 625 | `9e0e2494bca22f02ce18a39026ee1552d1b845e2df45c55fcb47335222d06aed` |
| `ZapretDesyncDPI-2.3.2-armeabi-v7a.apk` | 7 689 035 | `ad2dc22f33f4b233e3df7745c24226319c139ec34fec7debd262150a0bfb2ee4` |
| `ZapretDesyncDPI-2.3.2-x86_64.apk` | 6 798 026 | `acdc14367e49764d633e64e3a6b810d635cd1f46c291956c254f580eb2a3d2b3` |
| `ZapretDesyncDPI-2.3.2-x86.apk` | 6 867 026 | `a1782798b9c52aa50126359f2a4a3c70bcca2dcee88b21aaa63ca5f2e3c503e6` |
| `ZapretDesyncDPI-2.3.2-windows-x64.zip` | 25 960 332 | `8156b92c91a9c97c5b658b5874a0ecf61f1aa0cec33292bc1feb3b9959cd681b` |
| `ZapretDesyncDPI-2.3.2-macOS-universal.zip` | 113 959 676 | `baccf1317ccd82928351ad3bf4cc1ac97fc842038eda33c7bfa7d2d7ae9ba557` |
| `ZapretDesyncDPI-2.3.2-linux-x64.tar.gz` | 63 737 763 | `748788b709eb87244f8ba13b08822da90921efa464af2ccf515e0e955892439c` |
| `SHA256SUMS.txt` | 820 | `8d8358a3c804e3ce7bcf2a37c4386e71a2f2fcab8db60956d2657cbc7407e4db` |

## Предыдущие релизы

- **v2.3.1** — 2026-12-27, первый релиз, собранный через release workflow;
  9 ассетов, attestations для всех файлов, тот же сертификат APK.
  Хеши и размеры — в истории git (`release-notes-2.3.1.md`).
- **v2.3.0** — 2026-12-26, собран локально до внедрения release workflow;
  attestations отсутствуют. 9 ассетов, тот же сертификат APK.
  Хеши и состав зафиксированы в `release-notes-2.3.0.md` и истории git.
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
