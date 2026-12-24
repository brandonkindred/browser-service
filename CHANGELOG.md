# Release notes

Changes that clients or operators can notice.

## Unreleased

- Input checks in the engine now run in production; they used to be `assert` statements, which the
  service never enabled.
- A `SEND_KEYS` element action or touch with no `input` (missing or empty) returns
  `400 validation_failed`. A missing `input` used to return `500 internal_error`.
