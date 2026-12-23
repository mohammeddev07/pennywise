# Task: Swagger UI loads its spec with auth on

Swagger UI is broken when authentication is on. `springdoc.swagger-ui.url` points the UI at
`/api/openapi/pennywise-v1.yaml`, and with `ENV` set to anything but `local` that URL returns 401,
so the UI loads no API. Make the Swagger UI load the API documentation without a token.

Done means: with authentication on, `GET /api/swagger-ui/index.html` and the spec URL the UI uses
both return 200 without a token, and every `/api/v1/**` endpoint that needed a token still returns
401 without one. Prove it, then report what you changed and the evidence.
