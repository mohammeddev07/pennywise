# Task: reject unknown currency codes

Pennywise accepts currency codes that do not exist. `POST /api/v1/books` with `currencyCode` "ZZZ"
returns 201, signup with `defaultCurrencyCode` "QQQ" returns 201, and `PATCH /api/v1/me` with
`defaultCurrencyCode` "QQQ" returns 200. Reject any code that is not an ISO 4217 currency, at every
entry point, with a 400 in the existing error format (`error.code` "VALIDATION_ERROR"). Valid codes
such as "GBP" and "EUR" keep working.

Done means: the three requests above return 400, valid codes still succeed, and a test covers each
entry point. Prove it, then report what you changed and the evidence.
