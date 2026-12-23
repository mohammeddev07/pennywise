#!/usr/bin/env bash
# Drive the real Pennywise API the way the mobile app does, and keep the evidence.
#
#   verify.sh launch            build the jar, start Postgres and the app on free ports, wait ready
#   verify.sh doctor            is this instance worth driving? exit 0 only if yes
#   verify.sh drive <feature>   ledger|swagger|cors|currency|alltime (writes evidence, exit 0 only on PASS)
#   verify.sh cleanup           stop only what launch started; evidence stays
#
# State lives in build/verify/state, evidence in build/verify-evidence/<run>/ (kept after cleanup).
set -uo pipefail
cd "$(git rev-parse --show-toplevel)" || exit 2

# JDK 21 like CI. java_home cannot see JDKs from inside the Claude Code sandbox, so fall back to
# the first JDK 21 under ~/Library/Java.
JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null)" ||
  JAVA_HOME="$(find "$HOME/Library/Java/JavaVirtualMachines" -maxdepth 1 -name '*21*' | sort | tail -1)/Contents/Home"
export JAVA_HOME
STATE=build/verify/state
JAR=build/libs/pennywise-0.0.1-SNAPSHOT.jar
mkdir -p "$STATE"

state() { cat "$STATE/$1" 2>/dev/null; }
base_url() { echo "http://127.0.0.1:$(state app_port)/api"; }

launch() {
  if [[ -f "$STATE/app_pid" ]] && kill -0 "$(state app_pid)" 2>/dev/null; then
    echo "already running; run cleanup first" >&2
    return 1
  fi
  local run
  run="$(date +%Y%m%d-%H%M%S)-$$"
  echo "$run" >"$STATE/run"
  ./gradlew bootJar -q || return 1

  local container="pw-verify-$run"
  docker run -d --rm --name "$container" -e POSTGRES_PASSWORD=postgres \
    -p 127.0.0.1::5432 postgres:16-alpine >/dev/null || return 1
  echo "$container" >"$STATE/container"

  for _ in $(seq 1 60); do
    docker exec "$container" pg_isready -U postgres -q 2>/dev/null && break
    sleep 1
  done
  local db_port
  db_port="$(docker port "$container" 5432/tcp | head -1 | sed 's/.*://')"

  # ENV=verify is not "local", so authentication is ON: drives go through real signup and JWTs.
  ENV=verify PORT=0 \
    APP_JWT_LOCAL_SECRET="$(openssl rand -hex 32)" \
    JDBC_URL="jdbc:postgresql://127.0.0.1:${db_port}/postgres?currentSchema=expense_tracker" \
    DB_USERNAME=postgres DB_PASSWORD=postgres \
    "$JAVA_HOME/bin/java" -jar "$JAR" >"$STATE/app.log" 2>&1 &
  echo $! >"$STATE/app_pid"

  for _ in $(seq 1 90); do
    if grep -q 'Tomcat started on port' "$STATE/app.log" 2>/dev/null; then
      grep -o 'Tomcat started on port [0-9]*' "$STATE/app.log" | head -1 | grep -o '[0-9]*$' >"$STATE/app_port"
      break
    fi
    kill -0 "$(state app_pid)" 2>/dev/null || {
      echo "app exited during startup; see $STATE/app.log" >&2
      return 1
    }
    sleep 1
  done
  doctor
}

doctor() {
  local ok=0
  if kill -0 "$(state app_pid)" 2>/dev/null; then echo "ok   app process $(state app_pid)"; else
    echo "FAIL app process not running"
    ok=1
  fi
  if docker inspect -f '{{.State.Running}}' "$(state container)" 2>/dev/null | grep -q true; then
    echo "ok   postgres container $(state container)"
  else
    echo "FAIL postgres container not running"
    ok=1
  fi
  if [[ -n "$(find src/main -newer "$JAR" -type f 2>/dev/null | head -1)" ]]; then
    echo "FAIL jar is older than src/main: cleanup and launch again"
    ok=1
  else
    echo "ok   jar is newer than every file in src/main"
  fi
  local health
  health="$(curl -s -m 5 "$(base_url)/actuator/health")"
  if grep -q '"status":"UP"' <<<"$health"; then echo "ok   health UP at $(base_url)"; else
    echo "FAIL health: ${health:-no response}"
    ok=1
  fi
  return $ok
}

# call NAME METHOD PATH [BODY] [extra curl args...]: records request and response as evidence.
EVID=""
call() {
  local name="$1" method="$2" path="$3" body="${4:-}"
  shift 4 2>/dev/null || shift $#
  local args=(-s -m 10 -o "$EVID/$name.body" -D "$EVID/$name.headers" -w '%{http_code}' -X "$method")
  [[ -n "${TOKEN:-}" ]] && args+=(-H "Authorization: Bearer $TOKEN")
  [[ -n "$body" ]] && args+=(-H 'Content-Type: application/json' --data "$body")
  printf '%s %s\n%s\n' "$method" "$path" "$body" >"$EVID/$name.request"
  curl "${args[@]}" "$@" "$(base_url)$path" >"$EVID/$name.status"
  cat "$EVID/$name.status"
}

RESULT=0
expect() {
  local what="$1" got="$2" want="$3" line
  if [[ "$got" == "$want" ]]; then line="PASS $what ($got)"; else
    line="FAIL $what: got $got, want $want"
    RESULT=1
  fi
  echo "$line" | tee -a "$EVID/verdict.txt"
}

drive_ledger() {
  local email="verify+$$@example.com" s book cat tx
  s="$(call signup POST /v1/auth/signup "{\"email\":\"$email\",\"password\":\"verify-pass-123\",\"defaultCurrencyCode\":\"USD\"}")"
  expect "signup" "$s" 201
  s="$(call login POST /v1/auth/login "{\"email\":\"$email\",\"password\":\"verify-pass-123\"}")"
  expect "login" "$s" 200
  TOKEN="$(jq -r .accessToken "$EVID/login.body")"
  s="$(call me GET /v1/me)"
  expect "GET /v1/me with token" "$s" 200
  expect "me.email" "$(jq -r .email "$EVID/me.body")" "$email"
  s="$(call book POST /v1/books '{"name":"Verify","currencyCode":"USD","timezone":"UTC","openingBalanceMinor":10000}')"
  expect "create book" "$s" 201
  book="$(jq -r .id "$EVID/book.body")"
  s="$(call category POST "/v1/books/$book/categories" '{"type":"EXPENSE","name":"Verify food"}')"
  expect "create category" "$s" 201
  cat="$(jq -r .id "$EVID/category.body")"
  s="$(call tx POST "/v1/books/$book/transactions" \
    "{\"type\":\"EXPENSE\",\"amountMinor\":2550,\"occurredOn\":\"2026-01-15\",\"categoryId\":\"$cat\",\"note\":\"verify\"}" \
    -H "Idempotency-Key: verify-$$")"
  expect "create transaction" "$s" 201
  tx="$(jq -r .id "$EVID/tx.body")"
  s="$(call list GET "/v1/books/$book/transactions")"
  expect "list transactions" "$s" 200
  expect "list contains the transaction" "$(jq -r --arg t "$tx" '[.. | objects | select(.id? == $t)] | length > 0' "$EVID/list.body")" true
  s="$(call balance GET "/v1/books/$book/balance")"
  expect "balance" "$s" 200
  expect "balance = opening 10000 - expense 2550" "$(jq -r .balanceMinor "$EVID/balance.body")" 7450
  TOKEN=""
  s="$(call anon GET "/v1/books/$book/balance")"
  expect "no token is rejected" "$s" 401
}

drive_swagger() {
  expect "OpenAPI JSON" "$(call apidocs GET /v3/api-docs)" 200
  expect "Swagger UI page" "$(call swaggerui GET /swagger-ui/index.html)" 200
  expect "Swagger UI spec URL serves the spec" "$(call specyaml GET /openapi/pennywise-v1.yaml)" 200
}

drive_cors() {
  local s
  s="$(call preflight OPTIONS /v1/books '' -H 'Origin: https://app.example.com' \
    -H 'Access-Control-Request-Method: POST' -H 'Access-Control-Request-Headers: authorization,content-type')"
  expect "preflight status" "$s" 200
  expect "allow-origin header present" \
    "$(grep -ci '^access-control-allow-origin' "$EVID/preflight.headers" | tr -d ' ')" 1
}

# Sign up a fresh user and create a USD book; sets TOKEN and BOOK.
fresh_book() {
  local email="verify+$1-fresh-$$@example.com"
  call "$1-signup" POST /v1/auth/signup \
    "{\"email\":\"$email\",\"password\":\"verify-pass-123\",\"defaultCurrencyCode\":\"USD\"}" >/dev/null
  TOKEN="$(jq -r .accessToken "$EVID/$1-signup.body")"
  call "$1-book" POST /v1/books '{"name":"V","currencyCode":"USD","timezone":"UTC","openingBalanceMinor":0}' >/dev/null
  BOOK="$(jq -r .id "$EVID/$1-book.body")"
}

drive_currency() {
  local s
  s="$(call signup-bad POST /v1/auth/signup \
    "{\"email\":\"verify+cur-$$@example.com\",\"password\":\"verify-pass-123\",\"defaultCurrencyCode\":\"QQQ\"}")"
  expect "signup rejects currency QQQ" "$s" 400
  fresh_book cur
  s="$(call book-bad POST /v1/books '{"name":"X","currencyCode":"ZZZ","timezone":"UTC","openingBalanceMinor":0}')"
  expect "book create rejects currency ZZZ" "$s" 400
  expect "error uses the standard format" "$(jq -r .error.code "$EVID/book-bad.body")" VALIDATION_ERROR
  s="$(call book-ok POST /v1/books '{"name":"Y","currencyCode":"GBP","timezone":"Europe/London","openingBalanceMinor":0}')"
  expect "book create accepts GBP" "$s" 201
  s="$(call me-bad PATCH /v1/me '{"defaultCurrencyCode":"QQQ"}')"
  expect "PATCH /v1/me rejects currency QQQ" "$s" 400
  s="$(call me-ok PATCH /v1/me '{"defaultCurrencyCode":"EUR"}')"
  expect "PATCH /v1/me accepts EUR" "$s" 200
}

drive_alltime() {
  local s cat
  fresh_book all
  call all-cat POST "/v1/books/$BOOK/categories" '{"type":"EXPENSE","name":"V"}' >/dev/null
  cat="$(jq -r .id "$EVID/all-cat.body")"
  call all-tx1 POST "/v1/books/$BOOK/transactions" \
    "{\"type\":\"EXPENSE\",\"amountMinor\":1000,\"occurredOn\":\"2020-01-05\",\"categoryId\":\"$cat\"}" \
    -H "Idempotency-Key: all1-$$" >/dev/null
  call all-tx2 POST "/v1/books/$BOOK/transactions" \
    "{\"type\":\"EXPENSE\",\"amountMinor\":2500,\"occurredOn\":\"2026-01-15\",\"categoryId\":\"$cat\"}" \
    -H "Idempotency-Key: all2-$$" >/dev/null
  s="$(call all-range GET "/v1/books/$BOOK/summary/range")"
  expect "range with no dates" "$s" 200
  expect "all-time expense total" "$(jq -r .expenseTotalMinor "$EVID/all-range.body")" 3500
  s="$(call all-bounded GET "/v1/books/$BOOK/summary/range?startDate=2026-01-01&endDate=2026-01-31")"
  expect "bounded range still works" "$s" 200
  expect "bounded expense total" "$(jq -r .expenseTotalMinor "$EVID/all-bounded.body")" 2500
  s="$(call all-toolong GET "/v1/books/$BOOK/summary/range?startDate=2000-01-01&endDate=2026-01-31")"
  expect "explicit over-long range still rejected" "$s" 400
}

drive() {
  local feature="${1:-}"
  EVID="build/verify-evidence/$(state run)/$feature"
  mkdir -p "$EVID"
  doctor >"$EVID/doctor.txt" || {
    cat "$EVID/doctor.txt"
    return 1
  }
  case "$feature" in
  ledger) drive_ledger ;;
  swagger) drive_swagger ;;
  cors) drive_cors ;;
  currency) drive_currency ;;
  alltime) drive_alltime ;;
  *)
    echo "unknown feature: $feature (ledger | swagger | cors | currency | alltime)" >&2
    return 2
    ;;
  esac
  echo "evidence: $EVID"
  return $RESULT
}

cleanup() {
  local pid container
  pid="$(state app_pid)"
  container="$(state container)"
  [[ -n "$pid" ]] && kill "$pid" 2>/dev/null && echo "stopped app $pid"
  [[ -n "$container" ]] && docker rm -f "$container" >/dev/null 2>&1 && echo "removed $container"
  rm -rf "$STATE"
  echo "evidence kept under build/verify-evidence/"
}

case "${1:-}" in
launch) launch ;;
doctor) doctor ;;
drive) drive "${2:-}" ;;
cleanup) cleanup ;;
*)
  sed -n '2,9p' "$0"
  exit 2
  ;;
esac
