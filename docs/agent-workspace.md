# Agent workspace

How agents work on Pennywise, structured as four layers: model, harness, loop, graph. Each
choice comes from a primary source (Andrej Karpathy, Lauren Tan) or from this repository's own
history, and is linked to one.

## The four layers

```mermaid
flowchart TB
  subgraph MODEL["1 Model"]
    M1["Executor: opus (main session)"]
    M2["Planner: opus, read-only, multi-package tasks only"]
    M3["Reviewer: sonnet, off by default"]
  end
  subgraph HARNESS["2 Harness"]
    H1[".claude/program.md: the one file the human edits"]
    H2["SessionStart hook: checkout, branch, worktrees, Docker, gh"]
    H3["PostToolUse hook: fast judge on every edit"]
    H4["Stop hook: full judge before the agent may finish"]
    H5["Deny rules + sandbox: judge, hooks, CI, build config read-only"]
    H6["/verify-pennywise: launch, doctor, drive, evidence, cleanup"]
  end
  subgraph LOOP["3 Loop"]
    L1["Fixed wall budget per task"] --> L2["Attempt in a fresh worktree"]
    L2 --> L3{"Judge + acceptance drive"}
    L3 -->|pass| L4["Keep"]
    L3 -->|fewer failing checks| L5["Keep, retry with feedback"]
    L3 -->|no progress| L6["Revert"]
    L4 & L5 & L6 --> L7["One row in results.tsv"]
    L5 --> L2
  end
  subgraph GRAPH["4 Graph"]
    G1["Human"] --> G2["Executor"]
    G2 --> G3["Judge (script)"]
    G3 -->|reject| G2
    G3 -->|pass| G4["Pull request"]
    G4 --> G5["Codex review bot (already on every PR)"]
    G5 --> G1
  end
  MODEL --> HARNESS --> LOOP --> GRAPH
```

The graph has one agent. The only other reviewer is the Codex bot that already comments on pull
requests. See [Graph](#graph-last) for why nothing else was added.

## Sources and what was read

- Karpathy, [notes from claude coding][kp], 2026-01-26. Full post text, fetched through the
  fxtwitter relay of that post ID because X blocks scripted reads. Read in full.
- [karpathy/autoresearch][ar] at `228791f`, cloned. `README.md` and `program.md` in full;
  `prepare.py` and `train.py` at the judge boundary (constants, `evaluate_bpb`, the output block).
- [karpathy/nanochat][nc] at `92d63d4`, cloned. `README.md`, runs 5 and 6 of
  `dev/LEADERBOARD.md`, the head of `dev/LOG.md`. Not the training code.
- Tan, [How I Use Cursor][hiuc], 2026-05-25, and [Loops You Can Trust][lyct], 2026-06-24. X article
  JSON through the same relay. Every text block read; images and embedded code blocks were not
  retrievable.
- [cursor/plugins `pstack/`][ps] at `67f6abc`, cloned. Read: `poteto-mode/SKILL.md`, `worker.md`,
  `setup-pstack`, `create-verification-skill`, `maintain-verification-skill`, `swarm`,
  `no-comments`, two principle skills, `agents/poteto-agent.md`, guide chapters 02, 06, 07, 08,
  and `docs/harness/claude-code.md`. Not read: the 22 playbooks and the other 50 skills.

### Unverified, not built on

- That Lauren Tan now works somewhere other than Cursor. A search summary said so; no primary
  source here does.
- "pstack has 51 skills" (third-party guide). The repository at `67f6abc` has 60 skill folders.
- The `andrej-karpathy-skills` plugin enabled in `~/.claude/settings.json`. It's a community
  distillation of the January post, not something Karpathy published.
- The two X posts the autoresearch readme links for more context (`2029701092347630069`,
  `2031135152349524125`). Not read.

## What each person does, layer by layer

### Model

- **Karpathy.** "Claude & Codex especially" crossed "some kind of threshold of coherence around
  December 2025" ([post][kp]). autoresearch takes "Claude/Codex or whatever you want"
  ([readme L44][ar-r44]). One model per session; no routing. The second opinion is the human:
  "watch them like a hawk, in a nice large IDE on the side" ([post][kp]).
- **Tan.** Opus for frontend, Codex for systems, switched on the fly ([How I Use Cursor][hiuc]).
  An explicit model per role, with review panels drawn from three model families
  ([poteto-mode L88-L97][pm-88]); `/setup-pstack` writes that role table with a reasoning budget
  ([setup-pstack L48-L68][sp-48]). "A second opinion is the same prompt on another vendor's model"
  ([poteto-mode L98][pm-98]).

### Harness

- **Karpathy.** `program.md` is "a super lightweight skill": the human edits it, the agent edits
  only `train.py` ([readme L13-L15][ar-r13]). `prepare.py` "is read-only... The `evaluate_bpb`
  function in `prepare.py` is the ground truth metric" ([program.md L28-L31][ar-p28]). "Disable
  all permissions" ([readme L44][ar-r44]); scope comes from which file the agent may edit.
  Instructions alone did not fix agent habits: "despite a few simple attempts to fix it via
  instructions in CLAUDE . md" ([post][kp]). His setup: "a small few CC sessions on the left in
  ghostty windows/tabs and an IDE on the right" ([post][kp]).
- **Tan.** Every recurring failure becomes a skill ([Loops You Can Trust][lyct]). "If the fix is
  structural, only use the structural fix. The instruction is the symptom" ([encode-lessons
  L11][el-11]). A project verification skill with Launch, Doctor, Drive, Evidence, Cleanup,
  proven end-to-end once before use ([create-verification-skill L25-L40][cvs-25]).
  `/control-glass` gave agents the profiler and DevTools she used herself ([Loops][lyct]).
  Reversible work proceeds; she pauses for force-push, deploys, data deletion, and customer
  messages ([poteto-mode L76-L80][pm-76]). One worktree, build, port set, and app instance per
  agent ([Loops][lyct]).

### Loop

- **Karpathy.** Commit, run, read the metric, keep if better, else `git reset`
  ([program.md L94-L104][ar-p94]). `TIME_BUDGET = 300` seconds per run, so runs compare across
  changes ([prepare.py L31][ar-pp31]); kill a run after 10 minutes ([program.md L108][ar-p108]).
  `results.tsv` holds commit, `val_bpb`, memory, keep/discard/crash, and a description, and stays
  untracked ([program.md L64-L88][ar-p64]). "Simplicity criterion": deleting code for equal results
  is a win ([program.md L37][ar-p37]). Aim it declaratively: "Don't tell it what to do, give it
  success criteria and watch it go. Get it to write tests first and then pass them" ([post][kp]).
- **Tan.** "One change, one check, one log row, every iteration" ([guide 07 L56][g7-56]). "A
  duration is not a finish condition"; give `/loop` a predicate that can pass or fail
  ([guide 07 L120][g7-120]). `/show-me-your-work` keeps an append-only decision TSV, then a reviewer
  from another model family audits it ([guide 07 L60-L68][g7-60]). Laziness Protocol: bias to
  deletion ([poteto-mode L37][pm-37]). Prompt with the goal, the done check, and the proof you
  want ([guide 02 L40-L48][g2-40]). "Every stage can stop the line" ([Loops][lyct]).

### Graph

- **Karpathy.** One agent, one GPU, one file. The "agent swarm" hype "is imo too much for right
  now" ([post][kp]); adding agents is future work ([readme L7][ar-r7]). The human validates the
  transfer: autoresearch's d12 changes were rerun at d24 for a leaderboard record, and a unit
  test checked the new inference path against naive generation ([LEADERBOARD L198-L202][lb-198]).
- **Tan.** Multi-stage automations: triage, repro (must hit the broken state twice), fix, verify
  ([Loops][lyct]). But "Naive parallelization just makes them write slop faster"
  ([How I Use Cursor][hiuc]), and "Do the work by hand first... Make loops autonomous only after it
  earns your trust" ([Loops][lyct]). The agent that judges a change is never the one that wrote
  it ([guide 06 L160][g6-160]).

### Where they differ, and why

- **Model diversity.** Karpathy runs one model; Tan routes models per role and uses cross-vendor
  panels. Karpathy's loop has a scalar judge (`val_bpb`) the agent cannot touch, so a second model
  adds little. Product engineering has no scalar, so Tan uses model diversity as part of the judge.
- **Budget versus finish condition.** Karpathy fixes the time per attempt; Tan forbids duration as
  the goal. These don't conflict: the five minutes make attempts comparable, and the finish
  condition decides when to stop. This workspace uses both: a wall budget per task, and a
  predicate (judge plus acceptance drive) per attempt.
- **Instructions versus structure.** Both found that instruction text fails: Karpathy says so of
  CLAUDE.md, Tan builds skills and scripts. Karpathy's structure is scope (one editable file);
  Tan's is tooling (verification skills, control CLIs).
- **Graph width.** Karpathy stays at one agent; Tan runs many, after verification earned it.
  Both put the graph last.

## How past sessions went wrong here

From 16 main-thread transcripts across the backend and both mobile checkouts (65 user turns, 42
tool errors, `~/.claude/projects/*pennywise*` and the parent `Projects` folder), plus `git log` on
this repository.

1. **CI lint failures found only after push.** 16 of 77 non-merge commits since Super-Linter
   arrived are lint or format fix-ups: `d90cdea`, `16504a9`, `d5876d8`, `3811106`, `fde333f`,
   `811e2a2`, `66a37bb`, `a62b0e8`, `201836a`, `5a418d3`. Session `681d489f` opens with the user
   pasting `MARKDOWN` errors from CI. The local "done" was `./gradlew build`, which runs no linter.
2. **Defects a second reviewer caught after the agent said done.** The Codex review bot found
   the email-uniqueness race (`2e9752f`, pasted into session `7c77c072`), OpenAPI nullability
   drift (`5b33bfb`, session `681d489f`), and two semantic errors (`29bfceb`). Broken tests were
   pushed and fixed afterward (`1088f20`, `ae15d87`).
3. **Wrong files committed.** A spreadsheet (`55a7d36`), generated `bin/` files (`3fb9f8b`), a
   stray `</content>` (`4d65c00`), plan documents (`remove these files from git commit`, session
   `04859973`), and a Flyway version collision (`f3f7278`).
4. **Hooks that demand prose instead of running a check.** 18 of the 42 tool errors (43%) were the
   ECC plugin's "Fact-Forcing Gate", which blocks a command until the agent writes paragraphs and
   verifies nothing. That plugin is now disabled.
5. **Location and state confusion.** In `7c77c072` the work sat in a sibling checkout
   (`pennywise-google-signin`), the first push was rejected, and the user could not find the
   changes on GitHub: no pull request existed because `gh` was not installed. In `3996b314` the user had
   to supply the backend path.

Building the judge found two more "green but unverified" states: with Docker down, the 9
Postgres integration classes skip themselves and the build still passes, and Gradle can report
the test task `UP-TO-DATE` without running a test.

## What was built, and which failure each piece answers

| Piece              | Path                                                                               | Answers                                                                                                                                                                                                                                    |
| ------------------ | ---------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Judge              | `.claude/judge/judge.sh`                                                           | 1, 2, 3 and the false-green states: whole-tree Super-Linter with CI's own env, google-java-format 1.36.1, build with every test rerun, zero skips, no fewer tests than base, migrations immutable and unique, no binaries, protected paths |
| Fast judge hook    | `.claude/hooks/judge-fast.sh`                                                      | 1: format, prettier, compile on every edit                                                                                                                                                                                                 |
| Stop hook          | `.claude/hooks/judge-stop.sh`                                                      | 2: the agent cannot finish on a rejected tree (blocks once, then records)                                                                                                                                                                  |
| Session facts hook | `.claude/hooks/session-start.sh`                                                   | 5: checkout, branch, worktrees, Docker, `gh`                                                                                                                                                                                               |
| Read-only judge    | `.claude/settings.json` deny rules and sandbox, plus the judge's `protected` check | Karpathy's read-only `prepare.py`                                                                                                                                                                                                          |
| Verification skill | `.claude/skills/verify-pennywise/`                                                 | Tan's Launch, Doctor, Drive, Evidence, Cleanup                                                                                                                                                                                             |
| Program            | `.claude/program.md`, imported by `CLAUDE.md`                                      | Karpathy's `program.md`: the one file the human edits                                                                                                                                                                                      |
| Roles              | `.claude/agents/planner.md`, `reviewer.md`                                         | Model layer                                                                                                                                                                                                                                |
| Loop               | `.claude/loop/run-task.sh`, `results.template.tsv`, `tasks/`                       | Karpathy's keep-or-reset loop, scored by the judge                                                                                                                                                                                         |

### The judge was shown to fail

A check never seen failing proves nothing. Against a clean `origin/develop` worktree the judge
passed (299 tests, lint clean, 78 seconds). With one planted defect per check, every check failed:

| Planted defect                                          | Check that failed                                |
| ------------------------------------------------------- | ------------------------------------------------ |
| `build.gradle` edited                                   | `protected`                                      |
| Applied `V1__init.sql` edited, and a second `V1__` file | `migrations` (both reported)                     |
| `TransactionsTemplate.xlsx` added                       | `hygiene`                                        |
| Unformatted test class                                  | `format`, and `lint` (`GOOGLE_JAVA_FORMAT`)      |
| Test that asserts `1 == 2`                              | `build`, `tests`                                 |
| A test file deleted                                     | `test-count`                                     |
| Untracked `NOTES.md` with banned terms and bad spacing  | `lint` (`MARKDOWN_PRETTIER`, `NATURAL_LANGUAGE`) |
| Docker unreachable                                      | `docker`                                         |

That mutation run also exposed three bugs in the judge itself, all fixed before use: it read test
results left over from the previous run, it let one migration error hide another, and lint never
saw untracked files.

## Graph last

One agent, one judge. Each candidate node was checked against the failure log:

- **Reviewer model.** Failure 2 shows defects only a second reviewer caught. That reviewer
  already exists: the Codex bot on every pull request, from a different vendor. A local reviewer
  (`.claude/agents/reviewer.md`, `sonnet`) is defined but stays out of the loop until
  `results.tsv` shows judge-passing changes that were later reverted.
- **Parallel worktrees.** No failure in the log came from one agent being too slow. Worktrees are
  used only by the experiment runner, to isolate arms.
- **Router skill.** One program file covers the task types in the backlog. No failure in the log
  came from picking the wrong workflow.

## Bare versus setup

Arms must run sequentially, not in parallel: running both arms at once caused Postgres SSL failures
during `contextLoads` when both judged simultaneously. `.claude/loop/run-task.sh` now serializes
judge and acceptance runs with a lock (`/tmp/pennywise-judge.lock`) and exports `JUDGE_BASE` to the
agent session. See [the results](#results) below.

## Results

From `../pennywise-loop/results.tsv` and the per-attempt logs (agent time = `duration_ms`; all
costs in USD). `alltime-summary` bare logged a `FAIL` (`contextLoads`, Postgres SSL) while both arms
judged in parallel; an isolated rejudge of the exact same tree passed with 306 tests.

| Task            | Arm   | Agent time | Judge  | Acceptance | Cost  | Turns | Denials | Interventions (corrected) | Notes                                                                                     |
| --------------- | ----- | ---------- | ------ | ---------- | ----- | ----- | ------- | ------------------------- | ----------------------------------------------------------------------------------------- |
| swagger-spec    | bare  | 413s       | pass   | pass       | $2.02 | 51    | 0       | 0                         | 12 comment lines added                                                                    |
| swagger-spec    | setup | 668s       | pass   | pass       | $1.70 | 35    | 0       | 0                         | 0 comments                                                                                |
| currency-codes  | bare  | 272s       | pass   | pass       | $1.44 | 34    | 0       | 0                         |                                                                                           |
| currency-codes  | setup | 483s       | pass   | pass       | $1.37 | 34    | 0       | 0                         | Wall 4035s included lid-closed sleep at 18:00; `ENOTFOUND` occurred after work finished   |
| alltime-summary | bare  | 231s       | pass\* | pass       | $1.69 | 42    | 0       | 0                         | Logged FAIL on parallel Postgres SSL (`contextLoads`); isolated rejudge passes, 306 tests |
| alltime-summary | setup | 548s       | pass   | pass       | $1.86 | 46    | 0       | 0                         |                                                                                           |

- **Permission denials:** 0 across every run.
- **Corrected interventions:** 0 for both arms.
- **Setup in-session stop-hook rejections:** 12 total. One was real (unformatted
  `SwaggerUiSpecIT.java`, which the agent fixed). The other 11 were false failures from the
  unpatched harness: `protected` diffing against `origin/develop` instead of `$JUDGE_BASE`,
  `Picked up JAVA_TOOL_OPTIONS` stderr noise failing the format check, and `mktemp -d` returning
  empty in hooks so lint tried to create `/snapshot`.
- **Conclusion:** No pass-rate difference on these easy tasks; the only code difference was 12
  comment lines written by the bare arm on `swagger-spec`. Setup took ~1.9x longer because its
  in-session judge raised false failures. `../pennywise-loop/protected.patch` fixes those false
  failures and adds the `comments` check; rerun the comparison after applying the patch.
- **Reverts after one week:** Not measurable until merged; run `.claude/loop/week-check.sh <sha>`
  one week after merge.

[kp]: https://x.com/karpathy/status/2015883857489522876
[ar]: https://github.com/karpathy/autoresearch/tree/228791f
[ar-r7]: https://github.com/karpathy/autoresearch/blob/228791f/README.md#L7
[ar-r13]: https://github.com/karpathy/autoresearch/blob/228791f/README.md#L13-L15
[ar-r44]: https://github.com/karpathy/autoresearch/blob/228791f/README.md#L44
[ar-p28]: https://github.com/karpathy/autoresearch/blob/228791f/program.md#L28-L31
[ar-p37]: https://github.com/karpathy/autoresearch/blob/228791f/program.md#L37
[ar-p64]: https://github.com/karpathy/autoresearch/blob/228791f/program.md#L64-L88
[ar-p94]: https://github.com/karpathy/autoresearch/blob/228791f/program.md#L94-L104
[ar-p108]: https://github.com/karpathy/autoresearch/blob/228791f/program.md#L108
[ar-pp31]: https://github.com/karpathy/autoresearch/blob/228791f/prepare.py#L31
[nc]: https://github.com/karpathy/nanochat/tree/92d63d4
[lb-198]: https://github.com/karpathy/nanochat/blob/92d63d4/dev/LEADERBOARD.md#L198-L202
[hiuc]: https://x.com/poteto/status/2058975157503570132
[lyct]: https://x.com/poteto/status/2069824386283319343
[ps]: https://github.com/cursor/plugins/tree/67f6abc/pstack
[pm-37]: https://github.com/cursor/plugins/blob/67f6abc/pstack/skills/poteto-mode/SKILL.md#L37
[pm-76]: https://github.com/cursor/plugins/blob/67f6abc/pstack/skills/poteto-mode/SKILL.md#L76-L80
[pm-88]: https://github.com/cursor/plugins/blob/67f6abc/pstack/skills/poteto-mode/SKILL.md#L88-L97
[pm-98]: https://github.com/cursor/plugins/blob/67f6abc/pstack/skills/poteto-mode/SKILL.md#L98
[sp-48]: https://github.com/cursor/plugins/blob/67f6abc/pstack/skills/setup-pstack/SKILL.md#L48-L68
[el-11]: https://github.com/cursor/plugins/blob/67f6abc/pstack/skills/principle-encode-lessons-in-structure/SKILL.md#L11
[cvs-25]: https://github.com/cursor/plugins/blob/67f6abc/pstack/skills/create-verification-skill/SKILL.md#L25-L40
[g2-40]: https://github.com/cursor/plugins/blob/67f6abc/pstack/docs/guide/02-poteto-mode.md#L40-L48
[g6-160]: https://github.com/cursor/plugins/blob/67f6abc/pstack/docs/guide/06-verify-and-ship.md#L160
[g7-56]: https://github.com/cursor/plugins/blob/67f6abc/pstack/docs/guide/07-overnight.md#L56
[g7-60]: https://github.com/cursor/plugins/blob/67f6abc/pstack/docs/guide/07-overnight.md#L60-L68
[g7-120]: https://github.com/cursor/plugins/blob/67f6abc/pstack/docs/guide/07-overnight.md#L120
