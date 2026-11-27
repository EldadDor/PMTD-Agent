# P1F-03 grounded preview explanation adapter

Reviewed 2026-11-26 (Asia/Jerusalem). The user approved G2 for the preview
option and Spring AI wiring.

[The synthetic Spark screen](llm-explanation-assessment.md#thinking-disabled-follow-up)
passed with thinking disabled and 256 generated tokens. It also surfaced a
wording ambiguity about viewing history. The adapter would test whether a
local model can pick the most useful supported facts without introducing
that ambiguity into the preview.

## Proposed behavior

Add the opt-in `--recommend-explain-local` flag to the existing read-only
recommendation preview. Apply it after ranking, audience classification and
pagination. Explain at most three displayed entries per invocation, taking
the shortlist first and then manual review in the displayed order. Keep the
existing reason for entries without a usable result. Ranking, audience
decisions and delivery remain deterministic. Default startup and preview
retain their existing behavior.

Carry the positive genre matches from the existing scoring calculation
without changing scores or sorting. Use a small reviewed mapping for names
of supported genre IDs, omitting unknown IDs. Assemble request-local evidence
from those named matches and applicable audience review reasons. Exclude title
history, individual ratings, synopsis and provider free text. The response
contract is a JSON object with one or two unique evidence IDs from the
current request. Render the explanation in app-owned wording from the
selected facts. Review status and relevant caveats remain app-owned, including
when the model omits them. If evidence is too thin to make a personalized
reason, display that limitation without calling the model.

Use the existing Spring AI 2.0.2 and Ollama client with default chat still
disabled and the experimental client built only for the explicit preview
flag. Verify the serialized request locally. Pin the initial model to the
trial tag, use a local Ollama origin configured by the operator, disable
redirects, use `think:false`, 256 generated tokens, temperature zero and
one request per selected entry. Use finite connect and read timeouts
(proposed 2 and 12 seconds), with no retry. Malformed, oversized, unknown
or duplicate ID output, HTTP failure or timeout falls back to the existing
reason. Stop model calls for that invocation after a transport failure.
Keep payloads and responses out of application logs. No dependency version,
migration, webhook or deployment change is needed.

## Files and validation

- Recommendation scorer and a small adapter in the existing recommendation
  package, preview wiring in `MovieTvAgentApplication.kt`, README and focused
  fixtures. The cached Spring AI 2.0.2 JAR exposes an Ollama thinking control.
  Confirm through a serialized-request fixture that the adapter uses it.
- Run offline `gradlew.bat --offline --no-daemon test bootJar`. Verify stable
  ranking and preview defaults, request minimization, evidence ID validation,
  formatter output, bounded calls, and fallback with stub Ollama responses.
  Use the relevant synthetic assessment cases for the input contract. Compare
  rendered output with a deterministic explanation that uses the same facts.
  Later laptop validation needs explicit authorization for its specific run.
- Rollback is a code revert. Operators can use the existing preview without
  the flag during evaluation.

Leaving the generic fixed reason is simpler but gives little evidence about
why a specific candidate qualifies. Allowing model-written prose is more
flexible, but evidence ID membership alone cannot validate the prose. The
proposed adapter tests evidence selection with constrained rendering. If it
does not improve on a deterministic explanation using the same evidence,
prefer the simpler deterministic wording. The comparison across model sizes
remains a separate Phase 1F deliverable.

## Implementation and verification

The adapter uses the Spring AI `OllamaApi` native chat client to make one
request per selected entry without model orchestration. It permits HTTP
loopback and private IPv4 origins, bypasses proxies, and rejects redirects.
The app validates the closed JSON object, preserves manual-review reasons,
and renders only its own text. Unknown genre IDs are omitted. TMDB documents
separate [movie](https://developer.themoviedb.org/reference/genre-movie-list)
and [TV](https://developer.themoviedb.org/reference/genre-tv-list) genre lists.

The delegated tester ran `gradlew.bat --offline --no-daemon test bootJar`.
The final run passed 93 tests with no failures or skips. An earlier build
failed at compile time and passed after the parser was corrected. The
loopback stub verified request serialization, model and token settings,
evidence-only input and redirect refusal. Other fixtures checked ranking
evidence, the three-entry limit, transport fallback, invalid responses and
CLI arguments. A synthetic selector picked a different valid genre than
the deterministic first fact. This confirms that selection can vary and
does not establish that the model makes better choices. Live Ollama, the
application database, and provider services were outside this validation.
No commit exists for the adapter.

The proposed live verification uses the built preview with synthetic rated
history and mixed-media candidates in a fresh disposable
`pmtd_agent_test` schema. Compare the deterministic reason using the same
facts, then run up to two flagged previews with three explanations each
against the installed Spark model on the existing laptop Ollama server.
Check stability of the candidate lists, valid rendered reasons, manual
review caveats and wall time. No real candidate data is required.

## Laptop verification and comparison

The user authorized the run on 2026-11-26. The delegated tester used the
packaged JAR against the fresh synthetic schema
`pmtd_agent_test.pmtd_test_explain_38867b746480`, with V1–V7 verified, and
confirmed Ollama 0.40.16 and the Spark digest prefix `44ca4d700630`.
The unflagged preview completed in 3.495 seconds. Both
`--recommend-explain-local` previews exited successfully, in 19.260 and
9.382 seconds. These are whole-command timings, including startup and the
database read. Raw run evidence and command details are retained privately.

| Synthetic candidate | Spark-selected genres | Deterministic first two from the same supplied facts |
| --- | --- | --- |
| Shortlisted movie | Drama | Drama, Action |
| Manual-review movie | Adventure, Drama | Adventure, Drama |
| Manual-review TV series | Crime, Sci-Fi & Fantasy | Crime, Sci-Fi & Fantasy |

Both flagged runs preserved candidate order, audience decisions and
manual-review caveats. All six selections produced usable app-rendered
reasons, with zero observed fallbacks. The deterministic comparison was
derived from the fixture's equal-strength genre matches. On these three
cases Spark matched two selections and omitted a supported genre on the
third. This verifies the adapter path and provides no evidence that Spark
adds value over same-facts deterministic wording in this narrow task.
Keep the adapter experimental and favor deterministic wording for the
current genre-only evidence. The cross-model assessment and evaluation
with richer trusted evidence remain open.

The schema remains for inspection. This run used synthetic data, made
no calls to the application database or discovery providers, and made no
code or model changes. The earlier 93-test offline result was not rerun.
The adapter remains uncommitted.
