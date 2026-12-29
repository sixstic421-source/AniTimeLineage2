# AniTimeLineage

An Xposed / LSPosed module that ports the classic **AniTime** animated character sprite clock to the AOSP / LineageOS lock screen, **Wallpaper & style** picker, and **Always-on Display (AoD)**.

## Previews

<table>
  <tr>
    <td align="center"><b>Wallpaper & style</b></td>
    <td align="center"><b>Lock screen</b></td>
    <td align="center"><b>Compact (Notifications)</b></td>
  </tr>
  <tr>
    <td><img src="screenshots/photo_2026-12-29_15-09-06.jpg" width="240"/></td>
    <td><img src="screenshots/photo_2026-12-29_15-09-21.jpg" width="240"/></td>
    <td><img src="screenshots/photo_2026-12-29_15-09-25.jpg" width="240"/></td>
  </tr>
</table>

## Features
- **Native `ClockRegistry` Integration:** Hooks directly into the system clock registry with a valid `ClockAxisStyle`, ensuring the clock survives device reboots without reverting to the stock clock.
- **Flicker-Free Size Transitions:** Smoothly switches between the centered 2x2 large lock screen clock and the horizontal compact layout with a separator colon when notifications arrive, with zero stock clock artifacts.
- **Full Always-on Display (AoD) Support:** Properly adapts to doze mode (`dozeAmount`) and screen state transitions.
- **Material You Color Tinting:** Supports custom tinting from **Settings -> Wallpaper & style -> Color** across both the live lock screen and the picker preview.
- **Native Picker Support:** Appears directly inside the system **Wallpaper & style -> Clock** carousel without requiring a separate companion app UI.

## Requirements
- **Android 12 – 17** (AOSP / LineageOS; tested on LineageOS 24)
- Root access with **LSPosed** (Zygisk / Vector)

## Installation
1. Download the latest **`AniTime-v1.0.apk`** from the **Releases** page.
2. Install the APK on your device.
3. Open **LSPosed Manager -> Modules -> AniTime** and enable the module.
4. Make sure **all three** target scopes are checked:
   - **System Framework** (`android`)
   - **System UI** (`com.android.systemui`)
   - **Wallpaper & style** (`com.google.android.apps.wallpaper` / `com.android.wallpaper`)
5. **Reboot** your device *(a simple SystemUI restart is not enough for `system_server` hooks)*.
6. Go to **Settings -> Wallpaper & style -> Lock screen**, swipe the **Clock** carousel to **AniTime**, and tap **Apply**.

## Troubleshooting
- **Clock resets to default after reboot:** Verify that **System Framework (`android`)** is checked in the LSPosed module scope and perform a full reboot.
- **Clock doesn't show up immediately after enabling:** Open **Wallpaper & style**, switch to any other clock style, tap **Apply**, then switch back to **AniTime** and tap **Apply**.

## Credits
- Original **AniTime** sprite assets and concept by the AniTime / iMod community.

---

# AniTimeLineage (Русская версия)

Xposed / LSPosed модуль, который переносит классические анимированные спрайтовые часы **AniTime** на экран блокировки AOSP / LineageOS, в стандартное меню **Обои и стиль** и в режим **Always-on Display (AoD)**.

## Скриншоты

<table>
  <tr>
    <td align="center"><b>Обои и стиль</b></td>
    <td align="center"><b>Экран блокировки</b></td>
    <td align="center"><b>Компактный вид (с уведомлениями)</b></td>
  </tr>
  <tr>
    <td><img src="screenshots/photo_2026-12-29_15-09-06.jpg" width="240"/></td>
    <td><img src="screenshots/photo_2026-12-29_15-09-21.jpg" width="240"/></td>
    <td><img src="screenshots/photo_2026-12-29_15-09-25.jpg" width="240"/></td>
  </tr>
</table>

## Возможности
- **Нативная интеграция в `ClockRegistry`:** модуль встраивается напрямую в системный реестр часов с корректным `ClockAxisStyle`, благодаря чему часы не сбрасываются на стоковые после перезагрузки устройства.
- **Плавное переключение размеров без мерцания:** корректный переход между крупными часами сеткой 2x2 по центру экрана и горизонтальным компактным рядом с двоеточием при появлении уведомлений (без мелькания стандартного шрифта).
- **Полноценная поддержка Always-on Display (AoD):** автоматическая адаптация к режиму ожидания (`dozeAmount`) и смене состояний экрана.
- **Поддержка оттенков Material You:** тонирование спрайтов через **Настройки -> Обои и стиль -> Цвет** работает как на превью в настройках, так и на самом экране блокировки.
- **Встроенный выбор в системе:** часы появляются прямо в стандартной карусели **Обои и стиль -> Часы** без необходимости запускать отдельное приложение.

## Требования
- **Android 12 – 17** (AOSP / LineageOS; протестировано на LineageOS 24)
- Root-права и установленный **LSPosed** (Zygisk / Vector)

## Установка
1. Скачайте актуальный **`AniTime-v1.0.apk`** из раздела **Releases**.
2. Установите APK на устройство.
3. Откройте **LSPosed Manager -> Модули -> AniTime** и активируйте модуль.
4. Убедитесь, что галочки стоят на **всех трёх** целевых пакетах:
   - **Система Android** (`android`)
   - **Системный интерфейс** (`com.android.systemui`)
   - **Обои и стиль** (`com.google.android.apps.wallpaper` / `com.android.wallpaper`)
5. **Перезагрузите** телефон *(обычного перезапуска `SystemUI` недостаточно для применения хуков в `system_server`)*.
6. Перейдите в **Настройки -> Обои и стиль -> Экран блокировки**, выберите **AniTime** в списке часов и нажмите **Применить**.

## Решение проблем
- **После перезагрузки часы сбрасываются на стандартные:** проверьте, что в области действия (скоупе) модуля в LSPosed отмечена **Система Android (`android`)**, и выполните полную перезагрузку устройства.
- **Часы не появились сразу после включения:** откройте **Обои и стиль**, переключитесь на любой другой стиль часов, нажмите **Применить**, затем снова выберите **AniTime** и нажмите **Применить**.

## Благодарности
- Оригинальные спрайты и концепция **AniTime** от сообщества AniTime / iMod.
