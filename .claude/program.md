# Program

This is the one instruction file a human edits. Agents read it; they never change it. Repository
conventions stay in `CLAUDE.md`. This file says how an agent works a task here.

## The judge

`.claude/judge/judge.sh full` is the only definition of "done". It runs the build with every test
rerun against a real Postgres, the CI linters on the whole tree, google-java-format, and the
migration, hygiene, and protected-path rules. Hooks run it for you: the fast half after every file
edit, the full judge when you try to stop. You cannot edit it, the hooks, CI config, or build
config, and a change that touches them fails.

- A skipped test is an unverified test. Docker must be up.
- Never report a task as done while the judge fails. Report the failing checks instead.
- Applied Flyway migrations are immutable. Add the next `V<n>__*.sql`.

## How to work a task

1. Restate the goal and the smallest change that meets it, in two sentences, before reading code.
2. Name the check that proves it: a test you will add, or a drive of the running app through
   `/verify-pennywise`. Write the failing test first when the change has logic.
3. Make the change. Touch only what the goal needs. No new abstractions, no drive-by edits.
4. Prove it on the real artifact: the judge, plus `/verify-pennywise` for any change to an
   endpoint, its response, security, or configuration that tests mock out. Quote the evidence.
5. If two fixes that share an assumption both fail the judge, stop and test the assumption.

## Hard rules

- Ask before any change to a response shape, a database column, or an endpoint the mobile app
  calls. Additive and optional is fine without asking.
- No comments in code you write under `src/`: no `//`, no `/* */`, no Javadoc. A comment goes
  stale the moment the code next to it changes, and then it misleads. Put intent in names, types,
  and tests. When you change code that an existing comment describes, delete the comment or make
  it true again; never leave it describing old behavior.
- Commit only what the task needs. Never commit plans, scratch notes, spreadsheets, or `bin/`.
- Say which checkout and branch you changed. If `gh` is missing, say you did not open a pull
  request.
- Do not push, deploy, or touch Render unless the human asked in this session.

## Roles

- Executor: this session, `opus`. Writes the change and runs the judge.
- Planner: `.claude/agents/planner.md`. Use it only for a task that spans more than one package.
- Reviewer: `.claude/agents/reviewer.md`. Not in the default loop. The pull request already gets
  an independent review bot; add this node only when `results.tsv` shows judge-passing changes
  that later got reverted.

## Loop

`.claude/loop/run-task.sh` runs a task Karpathy-style: fixed time budget per attempt, judge after
each attempt, keep only a judge pass or an improvement, one row per attempt in `results.tsv`.
