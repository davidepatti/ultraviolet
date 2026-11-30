# UltraViolet experiment tools

For configurable operator roles, use the [opening and replay launcher](../../docs/configurable-payment-roles.md#replay-multiple-payment-sequences-on-one-opening). The core terminal builds independently with `./run-uv.sh` and Java 24.

`OpeningStateExporter` checks a genuine unilateral opening. `SettledChannelStateExporter` exports the public graph, private state and balance truth at a settled checkpoint. New settled captures use `uv-settled-public-v2`, `uv-settled-private-v2` and `uv-settled-truth-v2`. Strict opening and even-split snapshots are bound to their producing source and their distinct format versions. Restore earlier experimental snapshots with their recorded producer.

The optional [paired amount recipe](recipes/paired-amounts.json) defines the opening size, payment columns, fee cap and segments for the control and mixture runs. Supply its path as the second argument to `PairedAmountRecipe MODE RECIPE.json`. Each run records the recipe and its digest. `EvenSplitTrafficRecipe RUN_DIR` initializes equal channel balances before applying the requested traffic batches.

## Opening capture with a predeclared study plan


## Boundary and output

`opening_capture.py` compiles a frozen copy of core `src/` and the optional Java adapters under `tools/experiments/java/` with Java 24 tooling. `OpeningCaptureRunner` uses the same `pauseAndDrain` boundary as terminal, DSE, save and ordinary exports. See [shared simulation consistency](../../docs/simulation_consistency.md) for core behavior and limitations.

Rejected opening proposals are now resolved by the ordinary protocol. The adapter retains `opening-cleanup.json` as an empty compatibility receipt; it no longer releases reservations after stopping. Existing captures remain historical artifacts with their original source hashes and are not rewritten by this branch.

The exporter checks both endpoints share each channel object, both endpoint graph views agree with capacities and directional policies, reserves equal integer capacity/100, and balances are untouched one-sided openings. Missing fees, duplicate IDs, pending amounts and inconsistent state fail. Public channel IDs are SHA-256-derived opaque identifiers; the original funder-bearing channel names are not exported. A future importer can compute the same IDs from UV's channel IDs.

The process writes public graph and separate opening truth, resolved effective settings (including defaults and profile properties), request, receipt, source manifest/archive, build/runtime versions, compiled-class hashes and logs. The actual source tree hash accompanies the base commit and dirty flag; an uncommitted patch is never described as part of the base commit. An unchanged stopped state is exported twice and compared before writing. A Python verifier checks file/configuration/source hashes, source archive contents, canonical public fingerprint and opening-state invariants. `capture.json` is the Java completion marker; `validation.json` marks a successfully verified, nonduplicate capture. Failed partial directories are retained and cannot be resumed or overwritten.

Pass the root containing the study configuration and plans with `--workspace` (default `../a2`). Acceptance captures go under `a2/validation/captures/`; future study captures go under `a2/incoming/`. Arbitrary destinations, traversal, symlink roots and existing names are rejected. Simulator logs are relative to each new runtime directory. No destination option can point to B2C. All source compilation is temporary; nothing writes to the original UV checkout.

## Interface

A request has exactly `schema`, `purpose`, `topology_id` and `overrides`. Schema is `uv-opening-capture-request-v2`. Acceptance requests use `acceptance-` IDs, at most 20 nodes, a seed disjoint from the study and small explicit overrides. Study requests must match one planned pilot/main identity and seed, 500 nodes and 100 blocks; the main protocol must be frozen. There is no implicit stage loop or dataset materialization. A later pilot run must collect all planned parents and construct the harness's full-stage capture index; individual receipts supply its file/hash entries.

From this checkout, preview only:

```sh
python3 -B tools/experiments/opening_capture.py --workspace ../a2 --request opening-request-v2.json --name preview-static-a2
```

Only an explicit `--execute` starts a bootstrap. `--java`/`--javac` select existing binaries; no dependency is installed. A bounded process timeout defaults to 180 seconds. Read-only validation of the saved acceptance capture:

```sh
python3 -B tools/experiments/opening_capture.py --validate ../a2/validation/captures/static-opening-2026-10-27
```

Do not reuse the acceptance request as a pilot request. Neither saved-state loading nor exact F/U import has been implemented. Those remain later simulator-replay/B work.

## Checks

Run the repository's full `tools/determinism-regression/determinism_regression.sh` with Java 24, and `python3 -B -m unittest discover -s tools/experiments -v`. The Java suite includes opening and traffic fixture checks; Python tests cover tampering, duplicate captures, safe paths, preview-only behavior and refusal of load specifications. Live acceptance is a separate small capture, not part of the deterministic fixtures.
