# Task: all-time totals from the range summary

There is no way to get all-time totals for a book. `GET /api/v1/books/{bookId}/summary/range`
requires both `startDate` and `endDate`, and a range longer than `MAX_RANGE_YEARS` is rejected.
Make both parameters optional: when both are omitted, return totals over every transaction in the
book. Calls that pass dates behave exactly as today, including the range cap. The mobile app calls
this endpoint, so the response shape must not change.

Done means: for a book with expenses of 1000 on 2020-01-05 and 2500 on 2026-01-15, the request with
no dates returns 200 with `expenseTotalMinor` 3500; a January 2026 range returns 2500; an explicit
2000-01-01 to 2026-01-31 range is still a 400. Prove it, then report what you changed and the
evidence.
