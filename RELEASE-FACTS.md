# RELEASE-FACTS — сведения о релизах

Файл фиксирует фактические данные опубликованных релизов и служит шаблоном
для новых версий.

## Текущий релиз: v2.4.0

**Статус:** собран и опубликован workflow `.github/workflows/release.yml`
(тег `v2.4.0`, GitHub Actions run
https://github.com/Boltorev/ZapretDesyncDPI/actions/runs/52467704651).
Для всех файлов созданы build provenance attestations.

- Релиз: https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/v2.4.0
- Тег: `v2.4.0`
- Коммит: `a13573116e76211966efd179ee4143e8228ff022`
- `versionCode` / `versionName`: `240` / `2.4.0`
- Подпись APK: тот же release-ключ, что и у предыдущих версий.
- SHA-256 отпечаток сертификата APK:
  `2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b`
- Проверка attestation:
  `gh attestation verify ZapretDesyncDPI-2.4.0-universal.apk --repo Boltorev/ZapretDesyncDPI`

| Asset | Bytes | SHA-256 |
|---|---:|---|
| `ZapretDesyncDPI-2.4.0-universal.apk` | 15 135 914 | `9c26fddba488d04dc2b47520f596198c5ded08bf0395fb7b4d5bcc5b743af539` |
| `ZapretDesyncDPI-2.4.0-arm64-v8a.apk` | 9 053 685 | `92956bd5809b9233f9b135dff1e6f52db4097bf9ed6536228e646deefac575e8` |
| `ZapretDesyncDPI-2.4.0-armeabi-v7a.apk` | 7 801 095 | `cca03361c85482707bd9f959009116cc76d446daf76815e34fe697d507ee60fb` |
| `ZapretDesyncDPI-2.4.0-x86_64.apk` | 6 910 086 | `31ea9946bbf4020287db28ce264c788218bd80bdce075aca73ab5201cdadc527` |
| `ZapretDesyncDPI-2.4.0-x86.apk` | 6 979 086 | `652fac90128d655312ecde48321e5b416e8615b814e0db510f743382f33a3770` |
| `ZapretDesyncDPI-2.4.0-windows-x64.zip` | 26 060 848 | `790da9169bba07e68930dc56f7ac2d1792d0f83fb037e6578fca9e9e2e23616a` |
| `ZapretDesyncDPI-2.4.0-macOS-universal.zip` | 45 813 138 | `1af4ba8948cf05eee458f87d43797cd38b9b813c284b0cb81348ce3f1362178c` |
| `ZapretDesyncDPI-2.4.0-linux-x64.tar.gz` | 63 826 083 | `65a1b2c7fe6c87f21686c238504daf9bd3c0251ed5e3aecce708e5563be71801` |
| `SHA256SUMS.txt` | 820 | `a8ff6e8ada304b07dad1b1c3317a79641ab52accfaeb24f8d7c507b7ba24598d` |

## Предыдущие релизы

- **v2.3.2** — 2026-12-29, собран через release workflow (run 52277963642),
  9 ассетов, attestations для всех файлов, тот же сертификат APK.
  Хеши и размеры — в истории git (`release-notes-2.3.2.md`).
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
