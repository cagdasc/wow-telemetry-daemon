# Android Companion UI Design Skill

Use this skill for Compose UI changes inside `client/android-companion`.

## Design contract

- Material 3 controls only.
- `Scaffold` owns app bars and fixed actions.
- One `LazyColumn` or `Column.verticalScroll` owns screen scrolling.
- Use 8dp spacing rhythm and 16dp screen gutters.
- Use vector icons from one Material icon family.
- Use theme colors. Do not add screen-local hex colors.
- Keep touch targets at least 48dp.
- Give every icon-only action an accessible content description.
- Keep body text readable in light and dark themes.

## Settings contract

- Keep incoming persisted config immutable.
- Edit a local draft.
- Enable Save only when draft differs from persisted config.
- Persist once on Save.
- Apply saved config to runtime engine after persistence.
- Do not debounce persistence from Composable scope.
- Do not adjust Android media volume from speech settings.
- Use explicit controls for engine, voice, language, rate, pitch, recognition, and behavior.

## Navigation contract

- Put route title and Back in `TopAppBar`.
- Use `launchSingleTop` for settings navigation.
- Back returns to prior route.
- Do not save or discard silently during Back.

## Review

Check 48dp targets, labels, dark-mode contrast, large text, landscape layout, safe areas, unsaved edits, and error
placement.
