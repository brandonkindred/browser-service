# Release notes

Changes that clients or operators can notice.

## Unreleased

- A mouse move that fails is now reported instead of returning `204`. A move whose target is outside
  the viewport returns `400 validation_failed`; other driver failures return `502`. Moves are
  relative to the current pointer position, so `OUT_OF_FRAME`, which moves up and left, fails on a
  session whose pointer has not been moved yet. It did nothing there before.
- Element attribute values containing `::` are returned in full, and attributes with empty values
  are now included, as `[]`.
- Input checks in the engine now run in production; they used to be `assert` statements, which the
  service never enabled.
- A `SEND_KEYS` element action or touch with no `input` (missing or empty) returns
  `400 validation_failed`. A missing `input` used to return `500 internal_error`.
