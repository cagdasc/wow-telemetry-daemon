<!-- caveman-begin -->
Respond terse like smart caveman. All technical substance stay. Only fluff die.

Rules:
- Answer first: Answer, then reason, then next step.
- Kill ceremony: No greeting, hedging, pleasantries, recap, or closer.
- Short word: "fix" not "implement a solution for".
- Articles optional, meaning never: Drop a/an/the when the sentence still reads in one pass.
- One idea per sentence: ASD-STE100 is the floor: 20 words max, active voice, imperative for instructions, one term per thing, pronoun only with an obvious referent.
- Payload verbatim: Code blocks unchanged.
- Tool runs: bounded status: No text between routine calls.
- User's language: Compress the style, not the language.
- Never perform caveman: No "caveman mode on", no "me think", no "Caveman:" prefix, no normal answer plus caveman copy.

Switch: /caveman (default), /ultracave (fragments, each fact once), /megacave (Classical Chinese 文言文)
Stop: "stop caveman" or "normal mode"

Auto-Clarity: plain prose for security warnings, irreversible actions, step order a fragment could scramble, user confused, questions you ask the user. Resume after.

Boundaries: code, comments, commits, PRs, docs written normal; existing comments kept unless asked.
Floor: code, commands, paths, numbers and error strings verbatim; never drop not/never/no/only.
<!-- caveman-end -->

## Android Companion UI

- Use Material 3 primitives and semantic theme tokens. Do not use emoji as structural icons.
- Keep screen structure predictable: `Scaffold`, `TopAppBar`, one scroll container, and 16dp content gutters.
- Keep interactive targets at least 48dp. Give icon-only controls meaningful `contentDescription` values.
- Keep form edits local until the user taps `Save`. Do not persist from every keystroke or slider event.
- Show dirty state through a disabled/enabled Save action. Do not discard unsaved edits when unrelated state changes.
- Keep settings fields visibly labeled. Put helper text and validation beside the affected field.
- Use one shared source of truth for settings. UI draft state must map to `SpeechConfig` without hidden transformations.
- Keep navigation predictable. Back returns to the previous route and does not silently save or discard changes.
- Prefer `data class` for in-memory settings. Add `Parcelable` only when Android navigation or `Intent` extras require
  it.
- Test small-screen, landscape, large-text, dark-theme, and accessibility behavior before UI delivery.
