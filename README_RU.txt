ИСПРАВЛЕНИЕ СБОРКИ GHOSTCANDYEGGS 3.1.0

Этот патч подготовлен для текущего расположения файлов в корне GitHub-репозитория:
- GhostCandyEggs.java
- plugin.yml
- config.yml
- tiger.yml, skeleton.yml, blaze.yml, sea_serpent.yml,
  ravager.yml, vampire.yml, mancubus.yml, ghost_wisp.yml

ЗАГРУЗИ/ЗАМЕНИ В РЕПОЗИТОРИИ:
1. build.gradle (в корне)
2. plugin.yml (в корне)
3. .github/workflows/main.yml (по указанному пути)

Не создавай вложенную папку вокруг этих файлов. Сохрани структуру путей.

Workflow собирает build/libs/GhostCandyEggs-3.1.0.jar и проверяет, что внутри есть:
- plugin.yml
- config.yml
- net/ghostcandy/eggs/GhostCandyEggs.class
- ecopets-pets/ghost_wisp.yml

После Commit changes открой GitHub Actions. Скачивай артефакт только если шаг Verify plugin JAR contents прошёл успешно.
