<p align="center"><img src="design-kit/cover.svg" alt="prorec" width="100%"></p>

[English](README.md) · [Сборка](docs/build.md) · [Дизайн-кит](design-kit)

# prorec

**Записывай в WAV или FLAC. Настраивай звук после записи.** prorec хранит оригинал и сохраняет правки отдельно.

Android 10+ · Интерфейс на русском · Работает без интернета

<p align="center">
  <img src="docs/screens/recorder.png" width="31%" alt="Волна и уровни сигнала">
  <img src="docs/screens/voice.png" width="31%" alt="Пресет «Голос» и эффекты">
  <img src="docs/screens/take.png" width="31%" alt="Запись с метками">
</p>

## Первая запись

1. Выбери **Микрофон** и нажми коралловую кнопку записи.
2. Двигай ползунок **Усиление**. Нажми **Метка**, чтобы отметить важный момент.
3. Останови запись. Открой её в библиотеке и нажми **Аудио**, чтобы сохранить оригинал или микс.

Свою папку можно выбрать в **Настройки → Место сохранения**. При удалении prorec Android сотрёт записи, которые хранятся только в приложении.

## Цвета

На Android 12+ открой **Настройки → Палитра**. Оставь **Фиолетовую** или выбери **Системную**, чтобы повторять цвета телефона. Светлая и тёмная темы работают с обеими палитрами.

<p align="center">
  <img src="docs/screens/material-light.png" width="31%" alt="Светлая тема с цветами Android">
  <img src="docs/screens/palette.png" width="31%" alt="Выбор палитры">
  <img src="docs/screens/material-dark.png" width="31%" alt="Тёмная тема с цветами Android">
</p>

## DaVinci Resolve

Нажми **Для Resolve** и выбери частоту кадров проекта. XML переносит метки на клип, EDL — на таймлайн. [Как импортировать метки](tools/resolve/README.ru.md)

[Лицензия MIT](LICENSE) · [Авторы компонентов](NOTICE.md)
