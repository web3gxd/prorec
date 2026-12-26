# Компоненты prorec

## Solar

Иконки интерфейса — [Solar Icon Set](https://www.figma.com/community/file/1166831539721848736), автор 480 Design, лицензия [Creative Commons Attribution 4.0 International](https://creativecommons.org/licenses/by/4.0/). Подборка получена через [Iconify](https://icon-sets.iconify.design/solar/) из пакета `@iconify-json/solar` 1.2.18. SVG переведены в Android VectorDrawable, цвет адаптирован под темы приложения. Для двух крупных векторов координаты округлены до сотых, внешний контур шестерёнки разделён на участки. Иконка запуска и условные обозначения эффектов нарисованы отдельно для prorec.

## dr_flac

Аудиодекодер [dr_flac 0.13.4](https://github.com/mackron/dr_libs/blob/806ee9ada8ca9827b22f76827f739c290f37ba48/dr_flac.h) разработал David Reid. Выбрана лицензия MIT No Attribution. Полный текст в [LICENSE.dr_flac.txt](app/src/main/cpp/LICENSE.dr_flac.txt).

## Сборка

В проекте поставляется [Gradle Wrapper](https://github.com/gradle/gradle) под лицензией [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0). Зависимости Kotlin и AndroidX перечислены в build.gradle.kts и app/build.gradle.kts.
