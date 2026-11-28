![UV](uvpics/uvlogo.svg)

_**U**nifying **L**ightning **T**opology and **R**outing **A**bstractions **VI**sible **O**n **LE**vel **T**imechain_

## Audio Introduction
Ai-generared podcast discussion: [Google NotebookLM Audio](https://notebooklm.google.com/notebook/1a1c5193-65ed-4d0e-958e-a3c218da7831/audio)

## Paper
D. Patti, S. Monteleone, E. Russo, and M. Palesi, "Timechain-level modeling and analysis of the bitcoin lightning network," _Computer Networks_, vol. 275, Feb. 2026, Art. no. 111891. [https://doi.org/10.1016/j.comnet.2025.111891](https://doi.org/10.1016/j.comnet.2025.111891)

## Description

UltraViolet (UV) is an open-source extensible high-level simulation platform for the Bitcoin
Lightning Network, abstracting some of the major complexities of the underlying elements, while still providing a
timechain-level accuracy. UV makes a massive usage of independent threads to make each abstracted Lightning Node a living entity in
its own "behavioral space".

### Main features of Ultraviolet:

* **Timechain-level abstraction**: all the BOLT protocol events, Gossip/P2P messages, and funding/closing on-chain
  transactions, are simulated according to a scaled-down timechain flow, allowing a fast evaluation of several LN
  scenarios, while still providing a fine-grained block-level "vision" of the interactions with the base Bitcoin layer
* **Large-scale simulation**: Possibility of instantiating thousands of running nodes, where each can be characterized
  according to some common node features (funding, channel sizes distribution, frequency of opening/closing, cltv
  deltas, fees etc..)
* **Real Topology Testing**: support for pre-existing topologies imported from a json file, e.g. using the output of
  the _lncli describegraph_ command executed on a real node.
* **Pathfinding and Routing**: it is possible to test the routing of payment invoices, emulating the exchange of HTLC
  update/fulfill messages to experiment with new potential protocol evolutions, e.g., new routing strategies etc...

* [Development Milestones](Development_Milestones.md)

## Quick Start

* compile using the script from src dir: `./compile.sh`
* return to the main directory and execute:  _`java -jar UltraViolet.jar ./uv_configs/template.properties`_

The basic template file just considers 100 nodes for a quick test, but by customizing the properties file you can
experiment play with larger networks and other aspects of the deployed LN, including nodes behavior, channels,
fee/routing policies, p2p/gossip etc...
If no config path is provided, UV now defaults to `uv_configs/template.properties`.

See the [default role population](uv_configs/four-roles.properties) and [structural profiles](uv_configs/structural.properties) for the settings used in a fresh bootstrap.

Config files can now inherit from another config with `@include=other.properties` (or `@import=...`).
Included files are loaded first, and properties defined later in the current file override the inherited ones.
See [uv_configs/example_include.properties](uv_configs/example_include.properties) for a concrete example based on `template.properties`.

## Documentation

The visual walkthrough below gives a quick sense of the interface. For detailed usage and interpretation, see:

* [Documentation index](docs/README.md)
* [Interactive menu and workflows](docs/simulator_usage.md)
* [Configuration reference](docs/configuration.md)
* [Results and report interpretation](docs/results.md)
* [Invoice report CSV schema](docs/invoice_report_format.md)
* [Simulation model](docs/simulation_model.md)
* [Class and package map](docs/classes.md)
* [Determinism and regression-test scope](docs/determinism.md)
* [Tooling index](tools/README.md)


### Exploring with UV

The above command will start the main menu.

<img src="uvpics/main_menu.png" alt="main_menu" width="760">

You can try to bootstrap a network using the commmand "boot". After a while depending on your hardware and the number of
nodes, you will have a LN deployed.
*ALWAYS* check the log files to get a detailed understanding of what's happening under the hood. For example, you may see
here different events, and the related block time:

![log_boot](uvpics/log_boot.png) 

Also, as you can see when you refresh the menu hitting enter, the timechain is now up and running, and you can magically
start and stop it (with the "t" command"), actually freezing the time flow.

To experiment with payer, merchant, router and personal-user behavior, see [Configurable payment roles](docs/configurable-payment-roles.md). The example config controls channel opening targets, payment demand and forwarding fees and supports replaying multiple payment sequences from one opening.

### Showing Nodes


The commands `all`, `net`, `node`, `graph`, and `stat` are all useful for displaying, at various levels, the current LN.
Please notice how, for sake of simplicity, each node and channel is given a simple handle to quickly.
Please notice that each node has its own channel graph, built according to the received gossip messages (as in real LN).

The newer `net` view provides a denser network-wide table, with aligned capacities and balances so it is easier to scan
large simulated topologies from the terminal.

<img src="uvpics/net_view.png" alt="net_view" width="780">

The `all` command has also been refreshed into a per-node dashboard: each block now highlights node balances, channel
counts, and a compact channel table with outbound/inbound liquidity and fee directions.

<img src="uvpics/all_view.png" alt="all_view" width="560">

### Deploying Events

The most basic action is performed with the "route" command, that simply tries to generate and route and invoice:

![route](uvpics/route.png) 

Again, don't forget to give a look to the logs to follow the details of what actually happened at the protocol level.

![log_route](uvpics/log_route.png) 

Also, an interesting possibility is to use the "inv" command to inject a whole set of LN events, automatically deployed over the network:

<img src="uvpics/inv.png" alt="inv" width="720">

And the collected and characterized to produce statistical data such as failure rate and motivation of the failures,
e.g. missing liquidity, insufficient channel capacity, no routes, expired timelocks and so on. See the command "rep" for
a complete report, and "wr" to the export reports.
The exported result files are documented in [docs/results.md](docs/results.md), and the invoice CSV schema is documented in [docs/invoice_report_format.md](docs/invoice_report_format.md).

The `stat` command now renders the same information as a readable terminal dashboard, combining a small network summary
with aligned min/max/average/quartile tables for graph size, channel counts, balances, invoices, and outbound ratios.

<img src="uvpics/stats_view.png" alt="stats_view" width="620">

### Misc

The current status of the LN can be saved and restored later. 

The project is under development, and new features will be added. 
For example, we recently added a "bal" command to simulate a given umbalancing status of the channel.

## About

We started this project as part of our academic work at University of Catania, as a concrete way to contribute to the
Bitcoin/LN community that could create the basis for a future research activity and collaborations.
Use this software and have fun, every suggestion/help is welcome.
PS. We have a few scientific publication coming in the next months to be used as reference (shared here soon).

Feel free to join our LN node *lynchlight*,  pubkey:

03740f82191202480ace717fcdf00f71a8b1eb9bdc2bb5e2106cd0ab5cb4d7a54e















