# Android Companion UI Review Skill

Review companion UI changes against these gates.

## Structure

- One scaffold.
- One app bar.
- One primary scroll container.
- Clear section hierarchy.
- No nested vertical scrolling.

## State

- Draft state stays local while editing.
- Save action reflects dirty state.
- Persistence has one explicit entry point.
- Runtime engine receives saved config only.
- External state updates do not erase dirty drafts.

## Accessibility

- Labels remain visible.
- Icon actions expose meaningful descriptions.
- Controls expose checked, expanded, and disabled state.
- Touch targets meet 48dp minimum.
- Text and controls survive large system font sizes.

## Visual quality

- Material icons, not emoji.
- Theme tokens, not raw colors.
- Consistent spacing.
- Clear card and surface hierarchy.
- No layout shift during interaction.

## Speech settings

- No character-name prefix configuration.
- No volume slider.
- Engine selection lists installed engines.
- Language behavior is explicit.
- Save feedback is visible.
