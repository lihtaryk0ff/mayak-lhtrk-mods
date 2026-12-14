# Процес розробки та тестування (Git Flow)

Щоб не ламати продакшн-сервер і уникати конфліктів між розробниками, у репозиторії використовується модель із гілками та обов'язковим CI:

## Гілки
- **`main`** — стабільна продакшн-гілка (захищена: прямий force-push заборонено, мердж лише після зеленого CI `build`).
- **`dev`** — інтеграційна гілка для тестування нових змін перед випуском у `main`.
- **`feat/<назва>`**, **`fix/<назва>`**, **`chore/<назва>`** — короткі робочі гілки під конкретні задачі.

## Як вносити зміни
1. Створи гілку від `dev` (або `main`):
   ```bash
   git checkout dev
   git pull origin dev
   git checkout -b feat/my-feature
   ```
2. Зроби зміни та перевір локально:
   ```bash
   ./gradlew test build
   ```
3. Запуш гілку та відкрий **Pull Request** у `dev` (або напряму в `main` для хотфіксів):
   - GitHub Actions автоматично запустить компіляцію всіх модулів, усі JUnit-тести (`PluralPlayersTest`, `ProfileDialogFontTest`, `ProfileStorageCacheTest`, `ZoneNameAndBoundsTest`, `CrossServerTabOrderTest`, `ResourcePackIntegrityTest`), перевірить цілісність `mayak-resourcepack.zip` (відсутність Windows `\` шляхів, наявність `pack.mcmeta`, шрифтів і PNG) та збере артефакти для тесту.
4. Після зеленого CI і рев'ю — мердж у `main`, підняття версії у `gradle.properties` + `CHANGELOG.md` і тег `vX.Y.Z` (GitHub Actions `release.yml` сам збере й опублікує реліз).
