# TODO: GPLv3-компонент `libtgwsproxy.so`

В этом PR сознательно **не** менялись лицензионные документы и способ
распространения GPLv3-компонента `libtgwsproxy.so` (Telegram WS proxy из
`amurcanov/tg-ws-proxy-android` / Flowseal `tg-ws-proxy`).

Перед следующим публичным релизом нужно отдельно проверить:

- соответствует ли распространение prebuilt `libtgwsproxy.so` в APK условиям
  GPLv3 (включая предоставление исходников и лицензионных текстов);
- корректно ли оформлены `THIRD_PARTY_NOTICES.md`, README и состав релизных
  архивов;
- не требуется ли изменить формат поставки Telegram-прокси.

Это задача для отдельного PR/аудита лицензий; release pipeline её не решает.
