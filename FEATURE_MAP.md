# FEATURE MAP

Index of domain packages, Spring Security endpoints, database entities, and test commands.

## Display Name

- **Packages**: `com.axel.pennywise.domain.user`, `com.axel.pennywise.api.controller`, `com.axel.pennywise.api.dto.user`.
- **Primary classes**: `UserController`, `UserService`, `UserEntity`, `MeUpdateRequest`, `MeResponse`.
- **Endpoints**: `GET /api/v1/me` returns `displayName`; `PATCH /api/v1/me` sets or clears it while preserving omitted fields.
- **Database**: `users.display_name`, added by `src/main/resources/db/migration/V11__users_display_name.sql`.
- **Verification**: `./gradlew test --tests "com.axel.pennywise.domain.user.UserServiceDisplayNameTest" --tests "com.axel.pennywise.api.controller.UserControllerTest"`.

## Backend Capacity Protection

- **Packages**: `com.axel.pennywise.config`, `com.axel.pennywise.security.admission`, `com.axel.pennywise.security.ratelimit`, `com.axel.pennywise.exception`.
- **Primary classes**: `CapacityFilterConfig`, `AdmissionFilter`, `LoginRateLimitFilter`, `GlobalExceptionHandler`.
- **Behavior**: Admission runs before authentication and database work. Up to five requests run at once; others wait up to five seconds for a slot, then receive `503`; excess password logins receive `429`. Both include `Retry-After`. Database acquisition failures receive `503` with `Retry-After`.
- **Configuration**: `src/main/resources/application.properties` contains the Hikari acquisition timeout, Tomcat worker cap and accept backlog, and login limit. Admission defaults are in `CapacityFilterConfig`.
- **Database**: No schema change; the filters protect the existing connection pool and login path.
- **Verification**: `./gradlew test --tests "com.axel.pennywise.config.CapacityFilterConfigTest" --tests "com.axel.pennywise.security.admission.*" --tests "com.axel.pennywise.security.ratelimit.LoginRateLimitFilterTest" --tests "com.axel.pennywise.exception.GlobalExceptionHandlerTest"`.

## Custom Payment Methods

- **Packages**: `com.axel.pennywise.domain.paymentmethod`, `com.axel.pennywise.domain.transaction`, `com.axel.pennywise.api.dto.paymentmethod`.
- **Primary classes**: `PaymentMethodController`, `PaymentMethodService`, `PaymentMethodEntity`.
- **Endpoints**: `GET` and `POST /api/v1/payment-methods`; `PATCH` and `DELETE /api/v1/payment-methods/{paymentMethodId}`. Transactions accept `paymentMethodId` and return it with `paymentMethodName`; search, analysis and filtered export can filter on it.
- **Behavior**: Methods belong to the user, not a book. `transactions.payment_method` always holds the custom method's kind, so older apps still show one. Deleted methods stay on past transactions. Import matches custom names before the built-in ones.
- **Database**: `payment_methods` and `transactions.payment_method_id`, added by `src/main/resources/db/migration/V13__payment_methods.sql`.
- **Verification**: `./gradlew test --tests "com.axel.pennywise.api.controller.PaymentMethodIT"`.

## AI Filter Proposals

- **Package**: `com.axel.pennywise.domain.transaction.query.ai`.
- **Primary classes**: `AiFilterController`, `FilterProposalService`, `GeminiFilterClient`.
- **Endpoint**: `POST /api/v1/books/{bookId}/filter-proposals`.
- **Prompt**: `src/main/resources/prompts/filter-proposal-system-instruction.md`.
- **Entities / tables**: Read-only queries over `transactions`; `ai_filter_quota` tracks quota.
- **Verification**: `./gradlew test --tests "com.axel.pennywise.domain.transaction.query.ai.*"`.

## Support Messages

- **Package**: `com.axel.pennywise.domain.support`.
- **Primary classes**: `SupportController`, `SupportMessageService`, `SupportMessageRequest`.
- **Endpoint**: `POST /api/v1/support/contact` stores a message once per `Idempotency-Key` and returns `204`. Nothing is emailed; read messages from the table.
- **Database**: `support_messages`, added by `src/main/resources/db/migration/V12__support_messages.sql`.
- **Verification**: `./gradlew test --tests "com.axel.pennywise.api.controller.MobileClientReliabilityIT"`.
