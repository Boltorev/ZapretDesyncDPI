# RELEASE-FACTS — сведения о релизах

Файл фиксирует фактические данные опубликованных релизов и служит шаблоном
для новых версий.

## Текущий релиз: v2.3.1

**Статус:** собран и опубликован workflow `.github/workflows/release.yml`
(тег `v2.3.1`, GitHub Actions run
https://github.com/Boltorev/ZapretDesyncDPI/actions/runs/52163659430).
Для всех файлов созданы build provenance attestations.

- Релиз: https://github.com/Boltorev/ZapretDesyncDPI/releases/tag/v2.3.1
- Тег: `v2.3.1`
- Коммит: `2f2bf7a50bd875fbdf51b9fc37b3d0b1919b3c6f`
- `versionCode` / `versionName`: `231` / `2.3.1`
- Подпись APK: тот же release-ключ, что и у предыдущих версий.
- SHA-256 отпечаток сертификата APK:
  `2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b`
- Проверка attestation:
  `gh attestation verify ZapretDesyncDPI-2.3.1-universal.apk --repo Boltorev/ZapretDesyncDPI`

| Asset | Bytes | SHA-256 |
|---|---:|---|
| `ZapretDesyncDPI-2.3.1-universal.apk` | 15 023 238 | `71064c216b630b06d11b233a549f9549a52df8745c6203ec74436d708c9861e1` |
| `ZapretDesyncDPI-2.3.1-arm64-v8a.apk` | 8 941 009 | `53bf25eb5663b0ae0cac2642dcb6ddec35c6f9be108f9733f9954173e6de3ca8` |
| `ZapretDesyncDPI-2.3.1-armeabi-v7a.apk` | 7 688 419 | `9c1670fdad9aeb5a785eca10fb2f92a265ff6837a1d8904e53f9fed3286d34b8` |
| `ZapretDesyncDPI-2.3.1-x86_64.apk` | 6 797 410 | `a4010b1ec3414efc119ce67d4599a85ed7772789aaf494273d988efa20f0de87` |
| `ZapretDesyncDPI-2.3.1-x86.apk` | 6 866 410 | `b802e5c5002d319a83491cfd0e743da00f8e8498d9293f59457367af1a771b5d` |
| `ZapretDesyncDPI-2.3.1-windows-x64.zip` | 25 960 788 | `50b51a2f5d8efc0ceed96aea38ac5641fa43df910a2a36fb442922987eeffff1` |
| `ZapretDesyncDPI-2.3.1-macOS-universal.zip` | 113 959 455 | `04c89767ee0d314877a7a09fdb216918d7be56f018d24144343569fa3accd695` |
| `ZapretDesyncDPI-2.3.1-linux-x64.tar.gz` | 63 738 010 | `21e766d1c0d61394bb3bc201100cac9d6030a7a52110f86ed135a1201db068ce` |
| `SHA256SUMS.txt` | 820 | `f3fbe68a6bf8c9f5881773f933d8a9cb1b36c26b41a2f987afaee4bf02115832` |

## Предыдущие релизы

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
