# WebUI component policy

The WebUI targets the current Material 3 specification while remaining fully
offline in the Android asset bundle.

## Component sources

- **Material Web stable:** icons, text fields, selects, and select options.
  These retain the library's behavior and
  accessibility implementation and are themed by `theme.css` and `app.css`.
- **Local current-M3 primitives:** action buttons, icon buttons, navigation
  rail/bar, cards, status labels, snackbar, native dialogs, and the single
  date picker. The picker provides calendar, year, and text-input modes with
  keyboard navigation and uses a native dialog for focus management.
  Material Web either has no
  stable element for these patterns or its stable element still uses the older
  baseline token set. Local primitives use semantic HTML and current tokens.
- **Native media:** video and canvas remain native elements.

Do not import a Labs component into production without first proving that it
builds with Vite, matches the current token version, and has the required
keyboard and screen-reader behavior. Do not use interactive chips for static
status labels or notification badges for service state.

## Layout

Page structure uses semantic HTML plus CSS Grid. Layout containers are not
components and should not be replaced with custom elements. Compact, medium,
and expanded layouts are verified at representative viewport widths.
