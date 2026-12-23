# Working agreement for this repository

@.claude/program.md

## Branching and commits

- Fetch, then branch fresh off `origin/develop`; never stack on an old feature branch.
- Name every branch `feature/<kebab-case-description>`, whatever the change type; older `fix/`, `ci/`, and `codex/` branches in the history are not precedent.
- Put the change type in the commit prefix (`feat`, `fix`, `chore`, `docs`, `ci`, `test`, `refactor`), and explain _why_ in the body when not obvious.
- Open pull requests into `develop`, never `main`; no direct pushes to `develop`, even for one line.

## Architecture and AI contracts

- Put feature logic in `domain/<feature>/`, controllers in `api/controller/`, and request/response types in `api/dto/<feature>/`; add to a `common/` package only what more than two features use.
- When you add or significantly alter a feature or endpoint, update its `FEATURE_MAP.md` entry.
- Keep AI prompts in `src/main/resources/prompts/*.md`, never in Java string literals.
- Enforce Gemini output constraints with `required` and `minItems` in the response schema; the model can ignore prompt prose.
- If Gemini calls start failing with 404, suspect a retired model ID: have the human check Render logs for `Gemini call failed: model=`, then change `application.properties`, the `GeminiFilterClient` `@Value` fallback, `docs/ai-filter-proposals.md`, and Render's `AI_MODEL` (human-only) together.

## Render (human-only)

- Never deploy or touch Render unless the human explicitly asks in this session; this includes running the `deploy-render.yml` workflow.
- Backend secrets and config live in Render's Environment tab; never commit them, and never copy them to GitHub Actions secrets unless a workflow itself calls the database or a third-party API.
- A 30-60s first request after ~15 idle minutes is Render's free tier cold-starting, not a bug to fix in code.
