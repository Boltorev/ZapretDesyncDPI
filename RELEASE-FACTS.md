# RELEASE-FACTS — сведения о релизах

Файл фиксирует фактические данные опубликованных релизов и служит шаблоном
для новых версий.

## Текущий релиз: v2.3.0

**Статус:** опубликован вручную до внедрения release workflow. Build
provenance attestations для этой версии отсутствуют; доступны SHA-256
контрольные суммы и подпись APK.

- Релиз: https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/v2.3.0
- Тег: `v2.3.0`
- `versionCode` / `versionName`: `230` / `2.3.0`
- Подпись APK: тот же release-ключ, что и у предыдущих версий.
- SHA-256 отпечаток сертификата APK:
  `2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b`

| Asset | Bytes | SHA-256 |
|---|---:|---|
| `ZapretDesyncDPI-2.3.0-universal.apk` | 15 023 250 | `011ED4FB435CB4F3923FE627354DFD7064ED9C79353AC0E9AC49D28314799C3D` |
| `ZapretDesyncDPI-2.3.0-arm64-v8a.apk` | 8 941 021 | `06B56663B9BDDE15FC2210A4560AA77BFA9EAD37D2FBBF4A8CABBC9E985CE9C6` |
| `ZapretDesyncDPI-2.3.0-armeabi-v7a.apk` | 7 688 431 | `3AAF5AE1F666463323F3CE98CA39888B820A9D8796D8F5415FE8689F3BC664E4` |
| `ZapretDesyncDPI-2.3.0-x86_64.apk` | 6 797 422 | `54C0D73C164B782DE492E4A8A2BB5E79F43E19EC89A3D988CF8D78B3B6522D14` |
| `ZapretDesyncDPI-2.3.0-x86.apk` | 6 866 422 | `6DC56B714CA50AD9FEACB3D3BEA68C741C659A06765EDE5AE9562CF52D7B4B5B` |
| `ZapretDesyncDPI-2.3.0-windows-x64.zip` | 25 804 163 | `E485D07437303AD2005847B27018EAC947447ED638F03AD420665563B49DDAA0` |
| `ZapretDesyncDPI-2.3.0-macOS-universal.zip` | 46 426 992 | `284018EA63F2E866C8F8989A6549771EEA9FB6E488EAC648D3F5CEE7F6950E4D` |
| `ZapretDesyncDPI-2.3.0-linux-x64.tar.gz` | 63 038 978 | `4A863AE9B7CDDA18051ADA6E943B27439A845EA912799707FDA3181A0137FFF2` |
| `SHA256SUMS.txt` | 820 | — |

### Предыдущие релизы

- `v2.2.0` — 2026-12-22, 9 ассетов, подпись тем же сертификатом.
- `v2.1.0`, `v2.0.4`, `v2.0.1`, `v2.0.0` — предыдущие версии successor-ветки.

## Шаблон записи для нового релиза

Заполняется после успешного запуска `.github/workflows/release.yml`.

```markdown
## Релиз: vX.Y.Z

- **Статус:** опубликован release workflow (или dry-run)
- **Тег:** `vX.Y.Z`
- **Коммит:** `<full commit SHA>`
- **Workflow run:** <https://github.com/Boltorev/ZapretDesyncDPI/actions/runs/...>
- **Release:** <https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/vX.Y.Z>
- **Attestation:** `gh attestation verify ZapretDesyncDPI-X.Y.Z-universal.apk --repo Boltorev/ZapretDesyncDPI`
  (ссылка на attestation/run: ...)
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
| `SHA256SUMS.txt` | ... | — |
```

## Legacy-теги

`v0.7.4.5`, `v0.7.3.5`, `v0.7.2.1`, `v0.7.1`, `v0.7.0`, `v0.6.7`, `v0.6.6`,
`v0.6.4`, `v0.6.2` — старые релизы ZapretByeDPI, сохранены в истории.
