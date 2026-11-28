# Configurable payment roles

Start the simulator with Java 24 and the [four-role scenario](../uv_configs/four-roles.properties).

```sh
./run-uv.sh uv_configs/four-roles.properties
```

In the terminal, enter `boot`, wait for bootstrap to finish, then enter `inv`. The scenario sets the payment rate, endpoints and invoice size distribution. The terminal asks for the duration, fee budget and routing strategy. An explicit batch API call with an amount range still uses the caller's bounds.

## Compare two hubs

Both hubs draw capital, channel sizes and peer-profile preferences from the structural hub profile. The example gives their operators the following behavior. The figures illustrate an experiment and have no empirical calibration.

| Hub role | Own opening target | Peer target weight | Send weight | Receive weight | Chance of 50 ppm |
| --- | ---: | ---: | ---: | ---: | ---: |
| Payer | 4–8 | 1 | 1.00 | 0.10 | 50% |
| Merchant | 8–16 | 3 | 0.55 | 3.00 | 30% |
| Router | 100–150 | 1 | 0.10 | 0.10 | 70% |
| Personal user | 2–4 | 1 | 0.15 | 0.10 | 50% |

The merchant is three times as attractive as the router when both are eligible targets of an opening. It receives 30 times the router's payment selection weight from the same eligible sender. An opening target is an inclusive uniform draw. Available peers, funding, retries and the simulator cap of half the currently registered nodes constrain realized openings. A node can also accept channels opened by others.

Each node draws one forwarding policy for all its outgoing channel directions. The example has a 1-sat base and either 50 or 300 ppm. A 100,000-sat forward costs 6 or 31 sats. This is a forwarding price. A merchant can receive a payment even when its posted forwarding fee is high.

## Edit a scenario

Use `@include` for structural defaults. Set `journal.roles.enabled=true`, a positive `journal.roles.seed` and the ordered list `journal.roles.names`. Declare a new role by name in that list, assign its `profile.<profile>.role_<name>` probabilities, and add its behavior. Use lowercase identifiers beginning with a letter, with optional digits and underscores.

| Setting | Meaning |
| --- | --- |
| `profile.<profile>.role_<name>` | Conditional role probability. Each eligible profile needs a complete row summing to one, including `default` when explicitly named profiles leave residual probability. |
| `role.<name>.open.<profile>.min_channels`, `max_channels` | Optional bounds for this role's own opening target. Omitted bounds inherit from the profile. |
| `role.<name>.peer_target_weight` | Positive relative weight within structural peer-profile selection. |
| `role.<name>.send_weight`, `receive_weight` | Per-node request weights. Zero disables the corresponding endpoint behavior. |
| `demand.default_affinity`, `demand.affinity.<sender_role>.<recipient_role>` | Receiver weight multiplier conditional on sender role. Default 1. Self-payments are excluded. Each realized sender must have an eligible recipient. |
| `demand.rate_per_node_per_block`, `demand.amount_law` | Expected requests per node per block. Supported amount laws are `uniform_1k_100k`, `loguniform_1k_1m` and `mixture_90_8_2`. The mixture draws 90% in 1,000–100,000 sat, 8% in 100,001–500,000 sat and 2% in 500,001–1,000,000 sat, uniformly within each band. |
| `fee_policy.<policy>.base_msat`, `rate_ppm` | Nonnegative integer base and proportional forwarding charge. |
| `role.<name>.fee_probability.<policy>` | Probability of drawing that named fee policy. Omitted entries have zero probability. Each role's row must sum to one. |

Legacy three-role files use the existing assignment and fee mechanisms when the named registry is absent. The named scenario uses separate role and fee draws keyed by node and seed. Role labels are private. Realized directional fees appear in the public graph.

## Replay multiple payment sequences on one opening

The experiment launcher uses Python 3 (standard library), Git and Java 24. Run these commands from the repository root. Choose new output directories. Each replay restores the same settled opening, including its balances and fees.

```sh
python3 -B tools/journal/role_experiment.py open uv_configs/four-roles.properties /tmp/uv-opening
python3 -B tools/journal/role_experiment.py replay /tmp/uv-opening /tmp/uv-seq1 --seed 101 --checkpoint early=5 --checkpoint late=10
python3 -B tools/journal/role_experiment.py replay /tmp/uv-opening /tmp/uv-seq2 --seed 102 --checkpoint early=5 --checkpoint late=10
```

Each checkpoint argument gives the number of **additional blocks** in that segment. The sample has 100 nodes and a rate of 0.02, so these two segments offer 10 and 20 requests, respectively. Scheduled replay requires an integer number of requests per block. The replay fee budget is the larger of 1,000 sat and 1% of the payment, rounded up. The optional `--timeout` sets the time limit per simulator process in seconds.

The opening stores its resolved properties, private roles, snapshot, simulator source archive and completion receipt. Each sequence stores its private schedule with offered counts per role, actual invoice outcomes, successful routes and settled checkpoints. Supply only the public graph to predictors. Schedules are repeatable for the same opening and schedule seed. Thread scheduling can affect live routing outcomes.
