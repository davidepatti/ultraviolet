import misc.UVConfig;
import network.*;
import stats.*;
import topology.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.DoubleFunction;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.DoubleStream;


public class UltraViolet {
    private static final String MENU_SEPARATOR = "__________________________________________________";
    private static final int MENU_KEY_WIDTH = 8;
    private static final int BOOTSTRAP_PROGRESS_BAR_WIDTH = 32;
    private static final String CONFIG_DIRECTORY = "uv_configs";
    private static final String DEFAULT_CONFIG_FILE = "template.properties";
    private static final Pattern ANSI_ESCAPE_PATTERN = Pattern.compile("\\u001B\\[[;\\d]*m");
    private static final Pattern SYNTHETIC_PUBKEY_PATTERN = Pattern.compile("^pk\\d+$");
    private static final int NODE_LABEL_MAX_WIDTH = 32;
    private static final int NODE_SHORT_ID_WIDTH = 14;

    private UVNetwork networkManager;
    boolean quit = false;
    private static final int LOOP_SLEEP_TIME = 500;
    private final Scanner menuInputScanner;
    private final TerminalStyle ui;
    private final Object consoleOutputLock = new Object();
    private String selectedConfigPath;
    private String lastBootstrapProgressLine;
    private int bootstrapProgressWidth;
    private boolean bootstrapProgressVisible;

    private static final class TerminalStyle {
        private record RgbColor(int red, int green, int blue) {}

        private static final String RESET = "\033[0m";
        private static final String BOLD = "\033[1m";
        private static final String DIM = "\033[2m";
        private static final String BLUE = "\033[34m";
        private static final String CYAN = "\033[36m";
        private static final String GREEN = "\033[32m";
        private static final String MAGENTA = "\033[35m";
        private static final String RED = "\033[31m";
        private static final String YELLOW = "\033[33m";
        private static final RgbColor[] BOOTSTRAP_RAINBOW = {
                new RgbColor(255, 48, 48),
                new RgbColor(255, 140, 0),
                new RgbColor(255, 215, 0),
                new RgbColor(70, 200, 70),
                new RgbColor(0, 190, 255),
                new RgbColor(45, 85, 255),
                new RgbColor(148, 0, 211)
        };
        private final boolean enabled;

        private TerminalStyle(boolean enabled) {
            this.enabled = enabled;
        }

        static TerminalStyle detect() {
            if (System.getenv("NO_COLOR") != null) {
                return new TerminalStyle(false);
            }

            String mode = System.getenv("UV_COLOR");
            if (mode != null) {
                if ("always".equalsIgnoreCase(mode)) return new TerminalStyle(true);
                if ("never".equalsIgnoreCase(mode)) return new TerminalStyle(false);
            }

            String term = System.getenv("TERM");
            boolean supportsAnsi = term != null && !term.isBlank() && !"dumb".equalsIgnoreCase(term);
            return new TerminalStyle(supportsAnsi && System.console() != null);
        }

        private String apply(String prefix, String text) {
            return enabled ? prefix + text + RESET : text;
        }

        private String applyTrueColor(int red, int green, int blue, String text) {
            return enabled
                    ? BOLD + String.format(Locale.ROOT, "\033[38;2;%d;%d;%dm", red, green, blue) + text + RESET
                    : text;
        }

        String separator() {
            return apply(DIM, MENU_SEPARATOR);
        }

        String title(String text) {
            if (!enabled) {
                return text;
            }
            return applyGradient(text);
        }

        String key(String text) {
            return apply(BOLD + CYAN, text);
        }

        String label(String text) {
            return apply(BOLD, text);
        }

        String running(String text) {
            return apply(BOLD + GREEN, text);
        }

        String stopped(String text) {
            return apply(BOLD + YELLOW, text);
        }

        String hint(String text) {
            return apply(DIM, text);
        }

        String section(String text) {
            return apply(BOLD + BLUE, text);
        }

        String value(String text) {
            return apply(BOLD + GREEN, text);
        }

        String accent(String text) {
            return apply(BOLD + YELLOW, text);
        }

        String detail(String text) {
            return apply(MAGENTA, text);
        }

        String error(String text) {
            return apply(BOLD + RED, text);
        }

        String bootstrapProgressFilled(char c, int index, int width) {
            if (!enabled) {
                return String.valueOf(c);
            }
            if (width <= 1) {
                RgbColor single = BOOTSTRAP_RAINBOW[BOOTSTRAP_RAINBOW.length - 1];
                return applyTrueColor(single.red(), single.green(), single.blue(), String.valueOf(c));
            }
            double ratio = (double) index / (width - 1);
            double scaled = ratio * (BOOTSTRAP_RAINBOW.length - 1);
            int lowerIndex = (int) Math.floor(scaled);
            int upperIndex = Math.min(BOOTSTRAP_RAINBOW.length - 1, lowerIndex + 1);
            double blend = scaled - lowerIndex;

            RgbColor lower = BOOTSTRAP_RAINBOW[lowerIndex];
            RgbColor upper = BOOTSTRAP_RAINBOW[upperIndex];

            int red = interpolate(lower.red(), upper.red(), blend);
            int green = interpolate(lower.green(), upper.green(), blend);
            int blue = interpolate(lower.blue(), upper.blue(), blend);

            return applyTrueColor(red, green, blue, String.valueOf(c));
        }

        String bootstrapProgressPending(char c) {
            return apply(DIM, String.valueOf(c));
        }

        private int interpolate(int start, int end, double blend) {
            return (int) Math.round(start + (end - start) * blend);
        }

        private String applyGradient(String text) {
            int visibleChars = 0;
            for (int i = 0; i < text.length(); i++) {
                if (!Character.isWhitespace(text.charAt(i))) {
                    visibleChars++;
                }
            }
            if (visibleChars == 0) {
                return text;
            }

            StringBuilder gradientText = new StringBuilder(text.length() * 12);
            int visibleIndex = 0;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (Character.isWhitespace(c)) {
                    gradientText.append(c);
                    continue;
                }

                double ratio = visibleChars == 1 ? 1.0 : (double) visibleIndex / (visibleChars - 1);
                double scaled = ratio * (BOOTSTRAP_RAINBOW.length - 1);
                int lowerIndex = (int) Math.floor(scaled);
                int upperIndex = Math.min(BOOTSTRAP_RAINBOW.length - 1, lowerIndex + 1);
                double blend = scaled - lowerIndex;

                RgbColor lower = BOOTSTRAP_RAINBOW[lowerIndex];
                RgbColor upper = BOOTSTRAP_RAINBOW[upperIndex];

                int red = interpolate(lower.red(), upper.red(), blend);
                int green = interpolate(lower.green(), upper.green(), blend);
                int blue = interpolate(lower.blue(), upper.blue(), blend);

                gradientText.append(applyTrueColor(red, green, blue, String.valueOf(c)));
                visibleIndex++;
            }
            return gradientText.toString();
        }
    }


    private static class MenuItem {
        public final String key;
        private final Supplier<String> descriptionSupplier;

        public final Consumer<Void> func;

        public MenuItem() {
            key = "";
            descriptionSupplier = () -> "";
            func = __ -> {};
        }

        public MenuItem(String key, String desc, Consumer<Void> func) {
            this(key, () -> desc, func);
        }

        public MenuItem(String key, Supplier<String> descriptionSupplier, Consumer<Void> func) {
            this.key = key;
            this.descriptionSupplier = descriptionSupplier;
            this.func = func;
        }

        public String render(TerminalStyle ui) {
            if (key.isEmpty()) {
                return ui.separator();
            }
            return ui.key(padRight(key, MENU_KEY_WIDTH)) + "- " + descriptionSupplier.get();
        }
    }

    private record ChannelDisplayRow(
            String channelId,
            String peerId,
            String capacity,
            String outbound,
            String inbound,
            String selfFees,
            String peerFees
    ) {}

    private record NodeOverviewRow(
            String pubkey,
            String alias,
            String capacity,
            String channels,
            String onChain,
            String local,
            String remote,
            String outbound,
            String profile
    ) {}

    private record GraphDisplayRow(
            String source,
            String destination,
            String channelId,
            String capacity,
            String policy
    ) {}

    private record NetworkStatRow(
            String label,
            String min,
            String max,
            String average,
            String stdDev,
            String firstQuartile,
            String median,
            String thirdQuartile
    ) {}

    private record InvoiceDisplayRow(
            String hash,
            String sender,
            String dest,
            String amount,
            String returnedPaths,
            String candidates,
            String attempts,
            String filteredPolicy,
            String searchCapacity,
            String filteredCapacity,
            String filteredLiquidity,
            String filteredFees,
            String temporaryFailures,
            String expirySoon,
            String success
    ) {}


    public UltraViolet(String configPath) {
        this.ui = TerminalStyle.detect();
        UVNetwork.Log = this::printNetworkLogLine;
        ArrayList<MenuItem> menuItems = new ArrayList<>();
        menuInputScanner = new Scanner(System.in);
        networkManager = createNetworkManager(configPath);

        menuItems.add(new MenuItem(
                "cfg",
                () -> "Select Config [" + new File(getSelectedConfigPath()).getName() + "]",
                this::selectPropertiesConfig
        ));
        menuItems.add(new MenuItem("boot", "Bootstrap LN from scratch", this::bootstrapNetwork));
        menuItems.add(new MenuItem("t", "Start/Stop Timechain and P2P messages", this::handleTimeChainAndP2PMessages));
        menuItems.add(new MenuItem("path", "Find paths between nodes", x -> findPathsCmd()));
        menuItems.add(new MenuItem("route", "Route Invoice", x -> testInvoiceRoutingCmd()));
        menuItems.add(new MenuItem("inv", "Generate Invoice Events", this::generateInvoiceEventsMethod));
        menuItems.add(new MenuItem("bal", "Set Local Channels balances", this::setLocalChannelsBalances));
        menuItems.add(new MenuItem("rndbal", "Set Random Channels balances", this::setRandomChannelsBalances));
        menuItems.add(new MenuItem());
        menuItems.add(new MenuItem("all", "Show Nodes and Channels", this::showNodesAndChannels));
        menuItems.add(new MenuItem("net", "Show All Nodes ", this::showAllNodes));
        menuItems.add(new MenuItem("node", "Show Node ", this::showNode));
        menuItems.add(new MenuItem("graph", "Show Node Graph", this::showNodeGraph));
        menuItems.add(new MenuItem("gexp", "Export Node Graph JSON", this::exportNodeGraphJson));
        menuItems.add(new MenuItem("gexpall", "Export Omniscient Graph JSON", this::exportOmniscientGraphJson));
        menuItems.add(new MenuItem("qs", "Show Queues Status", this::showQueuesStatus));
        menuItems.add(new MenuItem("rep", "Show Invoice Reports", this::invoiceReportsMethod));
        menuItems.add(new MenuItem("stat", "Show Network Stats", this::showNetworkStatsMethod));
        //menuItems.add(new MenuItem("reset", "Reset the UVM (experimental)", x -> { networkManager.resetUVM(); }));
        //menuItems.add(new MenuItem("free", "Try to free memory", x -> { System.gc(); }));

        menuItems.add(new MenuItem());
        menuItems.add(new MenuItem("save", "Save UV Network Status", this::saveUVNetworkStatus));
        menuItems.add(new MenuItem("load", "Load UV Network Status", this::loadUVNetworkStatus));
        menuItems.add(new MenuItem("wr", "Write Reports", this::writeReports));
        menuItems.add(new MenuItem("import", "Import Topology Graph", this::myMethod));
        //menuItems.add(new MenuItem("purge", "Purge graph null channels", this::purgeGraph));
        menuItems.add(new MenuItem());
        menuItems.add(new MenuItem("q", "Quit ", this::quitMenu));

        try {
            while (!quit) {
                System.out.print("\033[H\033[2J");
                System.out.flush();
                System.out.println(ui.separator());
                System.out.println(ui.title(" U l t r a v i o l e t "));
                System.out.println(ui.separator());
                menuItems.forEach(item -> System.out.println(item.render(ui)));
                System.out.println(ui.separator());
                System.out.print(ui.label("Timechain: ") + networkManager.getTimechain().getCurrentBlockHeight());
                if (!networkManager.getTimechain().getStatus()) {
                    System.out.println(" " + ui.stopped("(NOT RUNNING)"));
                } else {
                    System.out.println(" " + ui.running("Running..."));
                }
                System.out.println(ui.label("Topology: ") + networkManager.describeTopologyMode());

                System.out.print("\n" + ui.label(" -> "));
                var ch = menuInputScanner.nextLine();

                for (MenuItem item : menuItems) {
                    if (item.key.equals(ch)) {
                        item.func.accept(null);
                        break;
                    }
                }
                System.out.println("\n" + ui.hint("[ Press ENTER to continue... ]"));
                menuInputScanner.nextLine();
            }
        } finally {
            networkManager.shutdown();
        }
        System.out.println("Exiting...");
        System.exit(0);
    }

    // menu implementations ////////////////////////////////////////

    void bootstrapNetwork(Object x) {
        var config = networkManager.getConfig();
        if (networkManager.isBootstrapStarted() || networkManager.isBootstrapCompleted()) {
            System.out.println("ERROR: network already bootstrapped!");
            return;
        }
        System.out.println("Bootstrap started, check " + config.logfile + " for details...");
        var bootstrapExec = Executors.newSingleThreadExecutor();
        Future<?> bootstrapOutcome = bootstrapExec.submit(networkManager::bootstrapNetwork);
        System.out.println("waiting bootstrap to finish...");
        resetBootstrapProgressOutput();
        while (!bootstrapOutcome.isDone()) {
            renderBootstrapProgressLine(formatBootstrapProgressLine(config.bootstrap_nodes));
            try {
                Thread.sleep(LOOP_SLEEP_TIME);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }
        finishBootstrapProgressOutput();
        bootstrapExec.shutdown();
        try { bootstrapOutcome.get(); }
        catch (java.util.concurrent.ExecutionException e) { throw new IllegalStateException("Bootstrap failed", e.getCause()); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Bootstrap interrupted", e); }
        System.out.println("Done!");
    }
    private void myMethod(Object x) {
        System.out.println("A graph topology will be imported using the json output of 'lncli describegraph' command on some root node");
        showAvailableFiles(".json");
        System.out.print("Enter a JSON file: ");
        String json = menuInputScanner.nextLine();
        System.out.print("Enter root node pubkey or alias:");
        String root = menuInputScanner.nextLine();
        new Thread(()-> networkManager.importTopology(json,root)).start();
    }

    private void handleTimeChainAndP2PMessages(Object x) {
        if (!networkManager.isBootstrapCompleted()) {
            System.out.println("ERROR: must execute bootstrap or load/import a network!");
            return;
        }
        if (!networkManager.getTimechainStatus()) {
            System.out.println("Starting Timechain, check " + networkManager.getConfig().logfile);
            networkManager.resume();
        } else {
            System.out.print("Waiting for Timechain services to stop...");
            networkManager.pauseAndDrain();
        }
    }

    private void showAllNodes(Void unused) {
        if (networkManager.getUVNodeList().isEmpty()) {
            System.out.println("EMPTY NODE LIST");
            return;
        }
        printNodeOverviewTable(" Network Nodes ", networkManager.getSortedNodeListByPubkey());
    }

    public void showNodesAndChannels(Object x) {
        if (networkManager.getUVNodeList().isEmpty()) {
            System.out.println("EMPTY NODE LIST");
            return;
        }
        var nodes = networkManager.getSortedNodeListByPubkey();
        System.out.println(ui.separator());
        System.out.println(ui.title(" Nodes And Channels "));
        printNodeCollectionSummary(nodes);
        int nodeAmountWidth = computeNodeAmountWidth(nodes);
        for (UVNode node : nodes) {
            printNodeAndChannels(node, nodeAmountWidth);
        }
        System.out.println(ui.separator());
    }

    private void showNode(Object x) {
        System.out.print("insert node public key or alias:");
        String node = menuInputScanner.nextLine();
        showNodeCommand(node);
    }

    private void purgeGraph(Object x) {
        int purged;
        for (UVNode node : networkManager.getUVNodeList().values()) {
            purged = node.getChannelGraph().purgeNullPolicyChannels();
            if (purged > 0) System.out.println("Pruned " + purged + " null policy nodes on " + displayNodeId(node.getPubKey()));
        }
    }

    private void showNodeGraph(Object x) {
        System.out.print("Insert node public key or alias:");
        String node = menuInputScanner.nextLine();
        showGraphCommand(node);
    }

    private void showQueuesStatus(Object x) {
        if (!networkManager.isBootstrapCompleted()) return;
        System.out.println("Showing not empty queues...");
        for (UVNode n : networkManager.getUVNodeList().values()) {
            n.showQueuesStatus();
        }
    }

    private void writeReports(Object x) {

        if (!networkManager.isBootstrapCompleted()) {
            System.out.println("Bootstrap not completed!");
            return;
        }

        System.out.print("Enter description prefix:");
        var prefix = menuInputScanner.nextLine();
        try {
            for (ReportExporter.WrittenReport report : ReportExporter.writeTimestampedReports(networkManager, Path.of("."), prefix)) {
                System.out.println("Written " + report.path().getFileName());
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }

    private void exportNodeGraphJson(Object x) {
        if (!networkManager.isBootstrapCompleted()) {
            System.out.println("Bootstrap not completed!");
            return;
        }

        String defaultNode = networkManager.isImportedObserverView()
                ? nodeInputDefault(networkManager.getImportedRootNodeGraph())
                : "pk0";
        String pubkey = readLineOrDefault("Node pubkey or alias", defaultNode);
        UVNode node = searchNodeForInput(pubkey);
        String defaultOutput = "uv_graph_" + sanitizeFileStem(node.getPubKey()) + "." + ReportExporter.timestampNow() + ".json";
        String output = readLineOrDefault("Output JSON file", defaultOutput);

        try {
            GraphJsonExporter.WrittenGraph written = GraphJsonExporter.writeNodeGraph(networkManager, node, Path.of(output));
            System.out.println("Written " + written.path());
            System.out.println(
                    "Nodes: " + written.nodes()
                            + ", channels: " + written.channels()
                            + ", directed edges: " + written.directedEdges()
                            + ", missing policies: " + written.missingPolicies()
            );
            System.out.println("Convert with: tools/uv-graph-to-pyg/uv_graph_to_pyg " + written.path() + " <output-dir>");
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }

    private void exportOmniscientGraphJson(Object x) {
        if (!networkManager.isBootstrapCompleted()) {
            System.out.println("Bootstrap not completed!");
            return;
        }

        String defaultOutput = "uv_omnigraph." + ReportExporter.timestampNow() + ".json";
        String output = readLineOrDefault("Output JSON file", defaultOutput);

        try {
            GraphJsonExporter.WrittenGraph written = GraphJsonExporter.writeOmniscientGraph(networkManager, Path.of(output));
            System.out.println("Written " + written.path());
            System.out.println(
                    "Nodes: " + written.nodes()
                            + ", channels: " + written.channels()
                            + ", directed edges: " + written.directedEdges()
                            + ", missing policies: " + written.missingPolicies()
            );
            System.out.println("Schema: uv-omniscient-graph-v1");
            System.out.println("Convert with: tools/uv-graph-to-pyg/uv_graph_to_pyg " + written.path() + " <output-dir>");
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }

    // Method for "Generate Invoice Events"
    public void generateInvoiceEventsMethod(Object x) {
        // Default values for invoice generation
        final double DEFAULT_NODE_EVENTS_PER_BLOCK = 0.1;
        final int DEFAULT_N_BLOCKS = 500;
        final int DEFAULT_AMT_MIN = 1000;
        final int DEFAULT_AMT_MAX = 1000000;
        final int DEFAULT_FEES = 1000;
        if (!networkManager.isBootstrapCompleted()) {
            System.out.println("Bootstrap not completed, cannot generate events!");
            return;
        }
        if (!networkManager.getTimechainStatus()) {
            System.out.println("Timechain not running, please start the timechain");
            return;
        }

        if (networkManager.isImportedObserverView()) {
            String rootPubkey = networkManager.getImportedRootNodeGraph();
            UVNode root = networkManager.getUVNode(rootPubkey);
            if (root == null) {
                System.out.println("Imported observer root not found: " + rootPubkey);
                return;
            }

            System.out.println(ui.hint(
                    "Imported observer-view mode: invoices will be generated only from root node " + displayNodeId(rootPubkey) + "."
            ));
            System.out.println(ui.hint("Press ENTER to accept defaults."));
            double events_per_block = readDoubleOrDefault(
                    "Root invoice generation rate (events/block)",
                    1.0
            );
            int n_blocks = readIntOrDefault("Timechain duration (blocks)", DEFAULT_N_BLOCKS);
            int amt_min = readIntOrDefault("Min amount", DEFAULT_AMT_MIN);
            int amt_max = readIntOrDefault("Max amount", DEFAULT_AMT_MAX);
            int fees = readIntOrDefault("Max fees", DEFAULT_FEES);

            applyPathFinderStrategy(root, readPathFinderStrategyOrDefault(), Math.max(amt_min, 0));

            networkManager.generateRootInvoiceEvents(events_per_block, n_blocks, amt_min, amt_max, fees);
            return;
        }

        System.out.println(ui.hint("Press ENTER to accept defaults."));
        var roles = networkManager.getPaymentRoles();
        if (roles != null && roles.scenario() != null) {
            System.out.println(ui.hint("Using the configured role weights, invoice sizes and payment rate of "
                    + roles.scenario().rate + " events/node/block."));
            int blocks = readIntOrDefault("Timechain duration (blocks)", DEFAULT_N_BLOCKS);
            int fees = readIntOrDefault("Max fees", DEFAULT_FEES);
            applyPathFinderStrategyToAllNodes(readPathFinderStrategyOrDefault());
            networkManager.generateRoleInvoiceEvents(blocks, fees);
            return;
        }
        double node_events_per_block = readDoubleOrDefault(
                "Invoice generation rate (events/node/block)",
                DEFAULT_NODE_EVENTS_PER_BLOCK
        );
        int n_blocks = readIntOrDefault("Timechain duration (blocks)", DEFAULT_N_BLOCKS);
        int amt_min = readIntOrDefault("Min amount", DEFAULT_AMT_MIN);
        int amt_max = readIntOrDefault("Max amount", DEFAULT_AMT_MAX);
        int fees = readIntOrDefault("Max fees", DEFAULT_FEES);

        applyPathFinderStrategyToAllNodes(readPathFinderStrategyOrDefault());

        networkManager.generateInvoiceEvents(node_events_per_block, n_blocks, amt_min, amt_max, fees);

    }

    // Method for "Invoice Reports"
    public void invoiceReportsMethod(Object x) {
        if (networkManager.isBootstrapCompleted()) {
            System.out.println(networkManager.getStats().generateInvoiceReport());
        } else {
            System.out.println("Bootstrap not completed!");
        }
    }

    // Method for "Show Network Stats"
    public void showNetworkStatsMethod(Object x) {
        if (networkManager.isBootstrapCompleted()) {
            printNetworkStatsDashboard();
        } else {
            System.out.println("Bootstrap not completed!");
        }
    }
    private void saveUVNetworkStatus(Object x) {
        System.out.print("Save to:");
        String file_to_save = menuInputScanner.nextLine();
        System.out.println("Start saving status, please wait... ");
        networkManager.saveStatus(file_to_save);
    }

    private void loadUVNetworkStatus(Object x) {
        showAvailableFiles(".dat");
        System.out.print("Load from:");
        String file_to_load = menuInputScanner.nextLine();
        if (networkManager.loadStatus(file_to_load)) {
            updateSelectedConfigPath(networkManager.getConfig(), selectedConfigPath);
            System.out.println("UVM LOADED");
        } else {
            String error = networkManager.getLastLoadStatusError();
            if (error == null || error.isBlank()) {
                error = "ERROR LOADING UVM from " + file_to_load;
            }
            System.out.println(ui.error(error));
        }
    }

    private void setLocalChannelsBalances(Object x) {
        System.out.println("This will set the local balance of channels initiators");
        System.out.print("Enter a local level [0..1]:");
        double level = menuInputScanner.nextDouble();
        networkManager.setLocalBalances(level,10000);
    }

    private void setRandomChannelsBalances(Object x) {
        networkManager.setRandomLiquidity(10000);
    }

    private void quitMenu(Object x) {
        quit = true;
    }


    private void showNodeCommand(String pubkey) {

        if (networkManager.getUVNodeList().isEmpty()) {
            System.out.println("EMPTY NODE LIST");
            return;
        }
        var node = searchNodeForInput(pubkey);
        printNodeAndChannels(node, computeNodeAmountWidth(List.of(node)));
        printNodeGraphSummary(node);
        printNodeHtlcStats(node);
        printInvoiceReports(node);
        node.showQueuesStatus();
        System.out.println(ui.separator());
    }


    public static void main(String[] args) {

        if (args.length > 1) {
            System.out.println("Usage: UltraViolet [config.properties]");
            System.exit(-1);
        }

        String configPath = args.length == 1
                ? args[0]
                : new File(CONFIG_DIRECTORY, DEFAULT_CONFIG_FILE).getPath();

        new UltraViolet(configPath);
    }

    private String readLineOrDefault(String prompt, String defaultValue) {
        System.out.print(ui.label(prompt) + " " + ui.hint("[" + defaultValue + "]:"));
        String value = menuInputScanner.nextLine();
        return value.isBlank() ? defaultValue : value;
    }

    private int readIntOrDefault(String prompt, int defaultValue) {
        String value = readLineOrDefault(prompt, Integer.toString(defaultValue));
        return Integer.parseInt(value);
    }

    private double readDoubleOrDefault(String prompt, double defaultValue) {
        String value = readLineOrDefault(prompt, Double.toString(defaultValue));
        return Double.parseDouble(value);
    }

    private UVNode searchNodeForInput(String identifier) {
        String value = identifier;
        UVNode node = resolveNodeForInput(value);
        while (node == null) {
            System.out.println("Node " + value + " not found or alias is ambiguous.");
            System.out.print("Please enter a valid pubkey or unique alias:");
            value = menuInputScanner.nextLine();
            node = resolveNodeForInput(value);
        }
        return node;
    }

    private UVNode resolveNodeForInput(String identifier) {
        String value = identifier == null ? "" : identifier.trim();
        if (value.isBlank()) {
            return null;
        }

        UVNode byPubkey = networkManager.getUVNode(value);
        if (byPubkey != null) {
            return byPubkey;
        }

        UVNode exactAliasMatch = findUniqueAliasMatch(value, false);
        if (exactAliasMatch != null) {
            return exactAliasMatch;
        }

        return findUniqueAliasMatch(value, true);
    }

    private UVNode findUniqueAliasMatch(String alias, boolean ignoreCase) {
        UVNode match = null;
        int matches = 0;
        for (UVNode node : networkManager.getUVNodeList().values()) {
            String nodeAlias = cleanAlias(node.getAlias());
            if (nodeAlias.isBlank()) {
                continue;
            }
            boolean matchesAlias = ignoreCase
                    ? nodeAlias.equalsIgnoreCase(alias)
                    : nodeAlias.equals(alias);
            if (!matchesAlias) {
                continue;
            }
            match = node;
            matches++;
            if (matches > 1) {
                return null;
            }
        }
        return matches == 1 ? match : null;
    }

    private String nodeInputDefault(String pubkey) {
        UVNode node = networkManager.getUVNode(pubkey);
        if (node == null || isSyntheticPubkey(node.getPubKey())) {
            return pubkey == null ? "" : pubkey;
        }

        String alias = cleanAlias(node.getAlias());
        UVNode aliasAsPubkey = networkManager.getUVNode(alias);
        if (!alias.isBlank() && isAliasUnique(alias) && (aliasAsPubkey == null || aliasAsPubkey == node)) {
            return alias;
        }
        return node.getPubKey();
    }

    private boolean isAliasUnique(String alias) {
        return buildAliasCounts().getOrDefault(cleanAlias(alias), 0) == 1;
    }

    private String displayNodeId(String pubkey) {
        return displayNodeId(pubkey, buildAliasCounts());
    }

    private String displayNodeId(String pubkey, Map<String, Integer> aliasCounts) {
        UVNode node = networkManager.getUVNode(pubkey);
        if (node == null) {
            return shortNodeId(pubkey);
        }
        return displayNodeId(node, aliasCounts);
    }

    private String displayNodeId(UVNode node, Map<String, Integer> aliasCounts) {
        if (node == null) {
            return "-";
        }

        String pubkey = node.getPubKey();
        if (isSyntheticPubkey(pubkey)) {
            return pubkey;
        }

        String alias = cleanAlias(node.getAlias());
        if (!alias.isBlank()) {
            if (aliasCounts.getOrDefault(alias, 0) > 1) {
                String suffix = " [" + shortNodeId(pubkey) + "]";
                int aliasWidth = Math.max(1, NODE_LABEL_MAX_WIDTH - suffix.length());
                return abbreviateMiddle(alias, aliasWidth) + suffix;
            }
            return abbreviateMiddle(alias, NODE_LABEL_MAX_WIDTH);
        }

        return shortNodeId(pubkey);
    }

    private String nodeSecondaryLabel(UVNode node) {
        if (node == null) {
            return "";
        }
        if (isSyntheticPubkey(node.getPubKey())) {
            return cleanAlias(node.getAlias());
        }
        return shortNodeId(node.getPubKey());
    }

    private String formatTopologyModeForDisplay(Map<String, Integer> aliasCounts) {
        if (networkManager.isImportedObserverView()) {
            return "imported observer view, root=" + displayNodeId(networkManager.getImportedRootNodeGraph(), aliasCounts);
        }
        return networkManager.describeTopologyMode();
    }

    private Map<String, Integer> buildAliasCounts() {
        Map<String, Integer> aliasCounts = new HashMap<>();
        for (UVNode node : networkManager.getUVNodeList().values()) {
            String alias = cleanAlias(node.getAlias());
            if (!alias.isBlank()) {
                aliasCounts.merge(alias, 1, Integer::sum);
            }
        }
        return aliasCounts;
    }

    private boolean usesImportedDisplayLabels() {
        return networkManager.isImportedObserverView();
    }

    private boolean isSyntheticPubkey(String pubkey) {
        return pubkey != null && SYNTHETIC_PUBKEY_PATTERN.matcher(pubkey).matches();
    }

    private String shortNodeId(String pubkey) {
        if (pubkey == null || pubkey.isBlank()) {
            return "-";
        }
        return abbreviateMiddle(pubkey, NODE_SHORT_ID_WIDTH);
    }

    private String cleanAlias(String alias) {
        if (alias == null) {
            return "";
        }
        return alias.replaceAll("\\s+", " ").trim();
    }

    private PathFinderFactory.Strategy parsePathFinderStrategy(String value) {
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "lnd" -> PathFinderFactory.Strategy.LND;
            case "mini_dijkstra", "mini", "dijkstra" -> PathFinderFactory.Strategy.MINI_DIJKSTRA;
            case "shortest_hop", "shortest", "hop" -> PathFinderFactory.Strategy.SHORTEST_HOP;
            case "bfs" -> PathFinderFactory.Strategy.BFS;
            default -> throw new IllegalArgumentException("Unknown path finder: " + value);
        };
    }

    private PathFinderFactory.Strategy readPathFinderStrategyOrDefault() {
        return parsePathFinderStrategy(
                readLineOrDefault("Path finder [lnd|mini_dijkstra|shortest_hop|bfs]", "lnd")
        );
    }

    private String readPathFinderChoiceOrDefault(boolean allowAll) {
        String prompt = allowAll
                ? "Path finder [lnd|mini_dijkstra|shortest_hop|bfs|all]"
                : "Path finder [lnd|mini_dijkstra|shortest_hop|bfs]";
        return readLineOrDefault(prompt, "lnd").trim().toLowerCase(Locale.ROOT);
    }

    private void applyPathFinderStrategy(UVNode node, PathFinderFactory.Strategy strategy, int amount) {
        var pathFinder = PathFinderFactory.of(strategy, networkManager.getConfig());
        pathFinder.setPaymentAmount(amount);
        node.setPathFinder(pathFinder);
    }

    private void applyPathFinderStrategyToAllNodes(PathFinderFactory.Strategy strategy) {
        for (UVNode node : networkManager.getUVNodeList().values()) {
            node.setPathFinder(PathFinderFactory.of(strategy, networkManager.getConfig()));
        }
    }

    private void testInvoiceRoutingCmd() {

        if (!networkManager.isBootstrapCompleted()) {
            System.out.println("Bootstrap not completed, cannot generate events!");
            return;
        }
        if (!networkManager.getTimechainStatus()) {
            System.out.println("Timechain not running, please start the timechain");
            return;
        }

        String start_id;
        UVNode sender;
        if (networkManager.isImportedObserverView()) {
            start_id = networkManager.getImportedRootNodeGraph();
            System.out.println(ui.hint(
                    "Imported observer-view mode: sender is locked to root node " + displayNodeId(start_id) + "."
            ));
            sender = networkManager.getUVNode(start_id);
            if (sender == null) {
                System.out.println("Imported observer root not found: " + start_id);
                return;
            }
        } else {
            start_id = readLineOrDefault("Starting node pubkey or alias", nodeInputDefault("pk0"));
            sender = searchNodeForInput(start_id);
            start_id = sender.getPubKey();
        }
        String end_id = readLineOrDefault("Destination node pubkey or alias", nodeInputDefault("pk99"));
        var dest = searchNodeForInput(end_id);
        int amount = readIntOrDefault("Invoice amount", 10000);
        int fees = readIntOrDefault("Max fees", 1000);
        String msg = readLineOrDefault("Invoice message", "default");
        var strategy = readPathFinderStrategyOrDefault();

        applyPathFinderStrategy(sender, strategy, amount);

        var invoice = dest.generateInvoice(amount,msg,true);
        System.out.println("Generated Invoice: "+invoice);

        networkManager.submitInvoice(sender, invoice, fees, true);
    }

    /**
     *
     */
    private void findPathsCmd() {
        String start;
        UVNode startNode;
        if (networkManager.isImportedObserverView()) {
            start = networkManager.getImportedRootNodeGraph();
            System.out.println("Using imported observer root node " + displayNodeId(start) + " as starting point");
            startNode = networkManager.getUVNode(start);
            if (startNode == null) {
                System.out.println("Imported observer root not found: " + start);
                return;
            }
        } else {
            if (networkManager.isBootstrapCompleted()) {
                start = readLineOrDefault("Starting node pubkey or alias", nodeInputDefault("pk0"));
                startNode = searchNodeForInput(start);
                start = startNode.getPubKey();
            }
            else  {
                System.out.println("Bootstrap Non completed!");
                return;
            }
        }

        String destinationInput = readLineOrDefault("Destination node pubkey or alias", nodeInputDefault("pk99"));
        String destination = searchNodeForInput(destinationInput).getPubKey();
        int amount = readIntOrDefault("Payment amount", 10000);
        String choice = readLineOrDefault("Single[1] or All paths", "all");
        boolean stopfirst = choice.equals("1");
        int topk = stopfirst ? 1 : readIntOrDefault("Top K paths", 20);
        String strategyChoice = readPathFinderChoiceOrDefault(true);

        if (strategyChoice.equals("all")) {
            for (PathFinderFactory.Strategy strategy : PathFinderFactory.Strategy.values()) {
                applyPathFinderStrategy(startNode, strategy, amount);
                var searchResult = startNode.findPaths(start, destination, topk);
                System.out.println(" -- " + strategy.name().toLowerCase() + " --------------------------------------");
                if (!searchResult.paths().isEmpty()) {
                    for (var pathDetails : searchResult.paths()) {
                        System.out.println(formatPathDetails(pathDetails));
                    }
                } else {
                    System.out.println("NO PATH FOUND");
                }
                System.out.println(ui.hint("search stats: " + formatSearchStats(searchResult.stats())));
            }
            return;
        }

        var strategy = parsePathFinderStrategy(strategyChoice);
        applyPathFinderStrategy(startNode, strategy, amount);
        var searchResult = startNode.findPaths(start, destination, topk);
        System.out.println(" -- " + strategy.name().toLowerCase() + " --------------------------------------");
        if (!searchResult.paths().isEmpty()) {
            for (var pathDetails : searchResult.paths()) {
                System.out.println(formatPathDetails(pathDetails));
            }
        } else {
            System.out.println("NO PATH FOUND");
        }
        System.out.println(ui.hint("search stats: " + formatSearchStats(searchResult.stats())));
    }

    private String formatPathDetails(PathFinder.PathDetails pathDetails) {
        StringBuilder s = new StringBuilder();
        s.append(formatPath(pathDetails.path())).append(" COST: ").append(formatDouble(pathDetails.totalCost()));
        if (!pathDetails.components().isEmpty()) {
            s.append(" [");
            for (int i = 0; i < pathDetails.components().size(); i++) {
                if (i > 0) {
                    s.append(", ");
                }
                var component = pathDetails.components().get(i);
                s.append(component.label()).append('=').append(formatDouble(component.value()));
            }
            s.append(']');
        }
        return s.toString();
    }

    private String formatPath(topology.Path path) {
        if (path == null || path.edges().isEmpty()) {
            return "EMPTY_PATH";
        }

        Map<String, Integer> aliasCounts = buildAliasCounts();
        StringBuilder s = new StringBuilder("(");
        for (int i = path.edges().size(); i > 0; i--) {
            var edge = path.edges().get(i - 1);
            s.append(displayNodeId(edge.source(), aliasCounts)).append("->");
        }
        s.append(displayNodeId(path.edges().get(0).destination(), aliasCounts)).append(")");
        return s.toString();
    }

    private String formatSearchStats(PathFinder.SearchStats stats) {
        return "investigated=" + stats.investigatedStates()
                + ", expanded_edges=" + stats.expandedEdges()
                + ", excluded_capacity=" + stats.excludedByCapacity()
                + ", excluded_visited=" + stats.excludedByVisitedState()
                + ", excluded_cycle=" + stats.excludedByCycle()
                + ", excluded_max_hops=" + stats.excludedByMaxHops()
                + ", excluded_cost=" + stats.excludedByCost()
                + ", returned=" + stats.returnedPaths();
    }

    private String formatDouble(double value) {
        if (!Double.isFinite(value)) {
            return Double.toString(value);
        }
        return String.format(Locale.ROOT, "%.6f", value);
    }

    private void showGraphCommand(String node_id) {

        if (!networkManager.isBootstrapCompleted()) return;
        var n = searchNodeForInput(node_id);
        if (networkManager.isImportedObserverView() && !n.getPubKey().equals(networkManager.getImportedRootNodeGraph())) {
            System.out.println(ui.hint(
                    "Imported observer-view mode: only root node "
                            + displayNodeId(networkManager.getImportedRootNodeGraph())
                            + " has the imported routing graph."
            ));
        }
        printGraphTable(n);
    }

    private void showAvailableFiles(String extension) {
        File[] matches = new File(".").listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(extension));
        System.out.println("Available " + extension + " files:");
        if (matches == null || matches.length == 0) {
            System.out.println("  (none found in current directory)");
            return;
        }
        Arrays.sort(matches, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        for (File match : matches) {
            System.out.println("  " + match.getName());
        }
    }

    private void selectPropertiesConfig(Object x) {
        var availableConfigs = getAvailableConfigFiles();
        System.out.println("Available properties in " + CONFIG_DIRECTORY + ":");
        if (availableConfigs.isEmpty()) {
            System.out.println("  (none found)");
            return;
        }

        String currentConfigPath = getSelectedConfigPath();
        for (int i = 0; i < availableConfigs.size(); i++) {
            File configFile = availableConfigs.get(i);
            String marker = sameFile(configFile.getPath(), currentConfigPath) ? "*" : " ";
            System.out.println(" " + (i + 1) + ") " + marker + " " + configFile.getName());
        }
        System.out.println("* current selection");
        System.out.print("Select config by number or filename [ENTER to keep current]:");

        String selection = menuInputScanner.nextLine().trim();
        if (selection.isEmpty()) {
            System.out.println("Keeping " + formatConfigSelection(currentConfigPath));
            return;
        }

        String chosenConfigPath = resolveConfigSelection(selection, availableConfigs);
        if (chosenConfigPath == null) {
            System.out.println("Invalid selection: " + selection);
            return;
        }
        if (sameFile(chosenConfigPath, currentConfigPath)) {
            System.out.println("Already using " + formatConfigSelection(currentConfigPath));
            return;
        }

        if (hasLoadedNetworkState() && !confirmResetForConfigSwitch()) {
            System.out.println("Config switch cancelled");
            return;
        }

        UVConfig newConfig;
        try {
            newConfig = new UVConfig(chosenConfigPath);
        } catch (RuntimeException e) {
            String detail = e.getMessage();
            if (detail == null || detail.isBlank()) {
                detail = e.getClass().getSimpleName();
            }
            System.out.println("ERROR: cannot load " + formatConfigSelection(chosenConfigPath) + ": " + detail);
            return;
        }
        networkManager.shutdown();
        networkManager = new UVNetwork(newConfig);
        updateSelectedConfigPath(newConfig, chosenConfigPath);
        System.out.println("Selected " + formatConfigSelection(getSelectedConfigPath()));
    }

    private ArrayList<File> getAvailableConfigFiles() {
        File[] matches = new File(CONFIG_DIRECTORY)
                .listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".properties"));
        ArrayList<File> files = new ArrayList<>();
        if (matches == null) {
            return files;
        }
        files.addAll(Arrays.asList(matches));
        files.sort(Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        return files;
    }

    private String resolveConfigSelection(String selection, List<File> availableConfigs) {
        try {
            int index = Integer.parseInt(selection);
            if (index >= 1 && index <= availableConfigs.size()) {
                return availableConfigs.get(index - 1).getPath();
            }
        } catch (NumberFormatException ignored) {
        }

        for (File configFile : availableConfigs) {
            if (configFile.getName().equalsIgnoreCase(selection)) {
                return configFile.getPath();
            }
        }
        return null;
    }

    private boolean hasLoadedNetworkState() {
        return networkManager.isBootstrapStarted()
                || !networkManager.getUVNodeList().isEmpty()
                || networkManager.getTimechainStatus();
    }

    private boolean confirmResetForConfigSwitch() {
        System.out.print(ui.label("Changing config resets the current network") + " " + ui.hint("[y/N]:"));
        String answer = menuInputScanner.nextLine().trim();
        return answer.equalsIgnoreCase("y") || answer.equalsIgnoreCase("yes");
    }

    private UVNetwork createNetworkManager(String configPath) {
        UVConfig config = new UVConfig(configPath);
        updateSelectedConfigPath(config, configPath);
        return new UVNetwork(config);
    }

    private void updateSelectedConfigPath(UVConfig config, String fallbackPath) {
        if (config != null && config.getSourcePath() != null && !config.getSourcePath().isBlank()) {
            selectedConfigPath = config.getSourcePath();
        } else {
            selectedConfigPath = fallbackPath;
        }
    }

    private String getSelectedConfigPath() {
        return selectedConfigPath;
    }

    private String formatConfigSelection(String configPath) {
        if (configPath == null || configPath.isBlank()) {
            return "<unknown>";
        }
        File configFile = new File(configPath);
        String name = configFile.getName();
        if (name.equals(configPath)) {
            return name;
        }
        return name + " [" + configPath + "]";
    }

    private boolean sameFile(String firstPath, String secondPath) {
        if (firstPath == null || secondPath == null) {
            return false;
        }
        return new File(firstPath).getAbsoluteFile().equals(new File(secondPath).getAbsoluteFile());
    }

    private void printNodeAndChannels(UVNode node, int nodeAmountWidth) {
        Map<String, Integer> aliasCounts = buildAliasCounts();
        String nodeLabel = displayNodeId(node, aliasCounts);
        String nodeDetail = nodeSecondaryLabel(node);
        if (nodeDetail.equals(nodeLabel)) {
            nodeDetail = "";
        }
        System.out.println(ui.separator());
        System.out.println(
                ui.title(" Node " + nodeLabel + " ")
                        + (nodeDetail.isBlank() ? "" : " " + ui.accent(nodeDetail))
        );
        System.out.println(
                "  "
                        + ui.hint("Capacity: ") + ui.value(formatAmountWithUnit(node.getNodeCapacity(), nodeAmountWidth))
                        + "  "
                        + ui.hint("Channels: ") + ui.value(padLeft(Integer.toString(node.getChannels().size()), 3))
                        + "  "
                        + ui.hint("Profile: ") + ui.detail(node.getProfile().getName())
        );
        System.out.println(
                "  "
                        + ui.hint("On-chain: ") + ui.value(formatAmountWithUnit(node.getOnChainBalance(), nodeAmountWidth))
                        + "  "
                        + ui.hint("Pending: ") + ui.accent(formatAmountWithUnit(node.getOnchainPending(), nodeAmountWidth))
        );
        System.out.println(
                "  "
                        + ui.hint("Local: ") + ui.value(formatAmountWithUnit(node.getLocalBalance(), nodeAmountWidth))
                        + "  "
                        + ui.hint("Remote: ") + ui.accent(formatAmountWithUnit(node.getRemoteBalance(), nodeAmountWidth))
        );

        var rows = buildChannelDisplayRows(node, aliasCounts);
        if (rows.isEmpty()) {
            System.out.println("  " + ui.hint("(no channels)"));
            return;
        }

        int channelIdWidth = maxWidth("Channel ID", rows.stream().map(ChannelDisplayRow::channelId).toList());
        int peerWidth = maxWidth("Peer", rows.stream().map(ChannelDisplayRow::peerId).toList());
        int capacityWidth = maxWidth("Capacity", rows.stream().map(ChannelDisplayRow::capacity).toList());
        int outboundWidth = maxWidth("Outbound", rows.stream().map(ChannelDisplayRow::outbound).toList());
        int inboundWidth = maxWidth("Inbound", rows.stream().map(ChannelDisplayRow::inbound).toList());
        int selfFeeWidth = maxWidth("Self fee", rows.stream().map(ChannelDisplayRow::selfFees).toList());
        int peerFeeWidth = maxWidth("Peer fee", rows.stream().map(ChannelDisplayRow::peerFees).toList());

        System.out.println("  " + ui.section("Channels"));
        System.out.println(
                "  " + ui.hint(
                        padRight("Channel ID", channelIdWidth) + "  "
                                + padRight("Peer", peerWidth) + "  "
                                + padLeft("Capacity", capacityWidth) + "  "
                                + padLeft("Outbound", outboundWidth) + "  "
                                + padLeft("Inbound", inboundWidth) + "  "
                                + padLeft("Self fee", selfFeeWidth) + "  "
                                + padLeft("Peer fee", peerFeeWidth)
                )
        );
        for (ChannelDisplayRow row : rows) {
            System.out.println(
                    "  "
                            + ui.key(padRight(row.channelId(), channelIdWidth)) + "  "
                            + ui.section(padRight(row.peerId(), peerWidth)) + "  "
                            + ui.value(padLeft(row.capacity(), capacityWidth)) + "  "
                            + ui.value(padLeft(row.outbound(), outboundWidth)) + "  "
                            + ui.accent(padLeft(row.inbound(), inboundWidth)) + "  "
                            + ui.detail(padLeft(row.selfFees(), selfFeeWidth)) + "  "
                            + ui.detail(padLeft(row.peerFees(), peerFeeWidth))
            );
        }
    }

    private void printNodeOverviewTable(String title, List<UVNode> nodes) {
        System.out.println(ui.separator());
        System.out.println(ui.title(title));
        printNodeCollectionSummary(nodes);

        Map<String, Integer> aliasCounts = buildAliasCounts();
        String secondaryHeader = usesImportedDisplayLabels() ? "Key" : "Alias";
        var rows = buildNodeOverviewRows(nodes, aliasCounts);
        int pubkeyWidth = maxWidth("Node", rows.stream().map(NodeOverviewRow::pubkey).toList());
        int aliasWidth = maxWidth(secondaryHeader, rows.stream().map(NodeOverviewRow::alias).toList());
        int capacityWidth = maxWidth("Capacity", rows.stream().map(NodeOverviewRow::capacity).toList());
        int channelsWidth = maxWidth("Channels", rows.stream().map(NodeOverviewRow::channels).toList());
        int onChainWidth = maxWidth("On-chain", rows.stream().map(NodeOverviewRow::onChain).toList());
        int localWidth = maxWidth("Local", rows.stream().map(NodeOverviewRow::local).toList());
        int remoteWidth = maxWidth("Remote", rows.stream().map(NodeOverviewRow::remote).toList());
        int outboundWidth = maxWidth("Outbound", rows.stream().map(NodeOverviewRow::outbound).toList());
        int profileWidth = maxWidth("Profile", rows.stream().map(NodeOverviewRow::profile).toList());

        System.out.println(
                "  " + ui.hint(
                        padRight("Node", pubkeyWidth) + "  "
                                + padRight(secondaryHeader, aliasWidth) + "  "
                                + padLeft("Capacity", capacityWidth) + "  "
                                + padLeft("Channels", channelsWidth) + "  "
                                + padLeft("On-chain", onChainWidth) + "  "
                                + padLeft("Local", localWidth) + "  "
                                + padLeft("Remote", remoteWidth) + "  "
                                + padLeft("Outbound", outboundWidth) + "  "
                                + padRight("Profile", profileWidth)
                )
        );
        for (NodeOverviewRow row : rows) {
            System.out.println(
                    "  "
                            + ui.key(padRight(row.pubkey(), pubkeyWidth)) + "  "
                            + ui.accent(padRight(row.alias(), aliasWidth)) + "  "
                            + ui.value(padLeft(row.capacity(), capacityWidth)) + "  "
                            + ui.value(padLeft(row.channels(), channelsWidth)) + "  "
                            + ui.value(padLeft(row.onChain(), onChainWidth)) + "  "
                            + ui.value(padLeft(row.local(), localWidth)) + "  "
                            + ui.accent(padLeft(row.remote(), remoteWidth)) + "  "
                            + ui.detail(padLeft(row.outbound(), outboundWidth)) + "  "
                            + ui.detail(padRight(row.profile(), profileWidth))
            );
        }
        System.out.println(ui.separator());
    }

    private void printNodeCollectionSummary(List<UVNode> nodes) {
        Map<String, Integer> aliasCounts = buildAliasCounts();
        GlobalStats stats = networkManager.getStats();
        int uniqueChannels = countUniqueChannels(nodes);
        long totalCapacity = computeTotalNetworkCapacity(nodes);
        double averageOutbound = nodes.stream().mapToDouble(this::safeOverallOutboundFraction).average().orElse(0.0);
        UVNode maxGraphNode = stats.getMaxGraphSizeNode();
        UVNode minGraphNode = stats.getMinGraphSizeNode();

        System.out.println(
                "  "
                        + ui.hint("Topology: ") + ui.detail(formatTopologyModeForDisplay(aliasCounts))
        );
        System.out.println(
                "  "
                        + ui.hint("Nodes: ") + ui.value(padLeft(Integer.toString(nodes.size()), 4))
                        + "  "
                        + ui.hint("Channels: ") + ui.value(padLeft(Integer.toString(uniqueChannels), 4))
                        + "  "
                        + ui.hint("Capacity: ") + ui.value(formatAmountWithUnit(totalCapacity))
                        + "  "
                        + ui.hint("Avg outbound: ") + ui.detail(formatPercent(averageOutbound))
        );

        String largest = maxGraphNode == null
                ? "-"
                : displayNodeId(maxGraphNode, aliasCounts) + " (" + maxGraphNode.getChannelGraph().getNodeCount() + ")";
        String smallest = minGraphNode == null
                ? "-"
                : displayNodeId(minGraphNode, aliasCounts) + " (" + minGraphNode.getChannelGraph().getNodeCount() + ")";
        System.out.println(
                "  "
                        + ui.hint("Avg graph size: ") + ui.value(formatWhole(stats.getAverageGraphSize()))
                        + "  "
                        + ui.hint("Largest graph: ") + ui.section(largest)
                        + "  "
                        + ui.hint("Smallest graph: ") + ui.section(smallest)
        );
    }

    private ArrayList<NodeOverviewRow> buildNodeOverviewRows(List<UVNode> nodes, Map<String, Integer> aliasCounts) {
        ArrayList<NodeOverviewRow> rows = new ArrayList<>();
        for (UVNode node : nodes) {
            rows.add(new NodeOverviewRow(
                    displayNodeId(node, aliasCounts),
                    nodeSecondaryLabel(node),
                    formatAmountNumber(node.getNodeCapacity()),
                    Integer.toString(node.getChannels().size()),
                    formatAmountNumber(node.getOnChainBalance()),
                    formatAmountNumber(node.getLocalBalance()),
                    formatAmountNumber(node.getRemoteBalance()),
                    formatPercent(safeOverallOutboundFraction(node)),
                    node.getProfile().getName()
            ));
        }
        return rows;
    }

    private void printNodeGraphSummary(UVNode node) {
        ChannelGraph graph = node.getChannelGraph();
        System.out.println("  " + ui.section("Graph View"));
        System.out.println(
                "  "
                        + ui.hint("Visible nodes: ") + ui.value(Integer.toString(graph.getNodeCount()))
                        + "  "
                        + ui.hint("Directed edges: ") + ui.value(Integer.toString(graph.getChannelCount()))
                        + "  "
                        + ui.hint("Null policies: ") + ui.accent(Integer.toString(graph.countNullPolicies()))
                        + "  "
                        + ui.hint("Outbound share: ") + ui.detail(formatPercent(safeOverallOutboundFraction(node)))
        );
    }

    private void printNodeHtlcStats(UVNode node) {
        GlobalStats.NodeStats stats = node.getNodeStats();
        System.out.println("  " + ui.section("HTLC Stats"));
        System.out.println(
                "  "
                        + ui.hint("Invoice processing: ")
                        + ui.value(Integer.toString(stats.getInvoiceProcessingSuccesses())) + " ok  "
                        + ui.accent(Integer.toString(stats.getInvoiceProcessingFailures())) + " fail  "
                        + ui.hint("Volume: ") + ui.value(formatAmountWithUnit(stats.getInvoiceProcessingVolume()))
        );
        System.out.println(
                "  "
                        + ui.hint("Forwarding: ")
                        + ui.value(Integer.toString(stats.getForwarding_successes())) + " ok  "
                        + ui.accent(Integer.toString(stats.getForwarding_failures())) + " fail  "
                        + ui.hint("Volume: ") + ui.value(formatAmountWithUnit(stats.getForwarded_volume()))
        );
        System.out.println(
                "  "
                        + ui.hint("Failure reasons: ")
                        + ui.accent("expiry-too-soon=" + stats.getExpiryTooSoon())
                        + "  "
                        + ui.accent("temporary-channel-failure=" + stats.getTemporaryChannelFailures())
        );
    }

    private void printInvoiceReports(UVNode node) {
        System.out.println("  " + ui.section("Invoice Reports"));
        var reports = node.getInvoiceReports();
        if (reports.isEmpty()) {
            System.out.println("  " + ui.hint("(none)"));
            return;
        }

        var rows = buildInvoiceDisplayRows(reports, buildAliasCounts());
        int hashWidth = maxWidth("Hash", rows.stream().map(InvoiceDisplayRow::hash).toList());
        int senderWidth = maxWidth("From", rows.stream().map(InvoiceDisplayRow::sender).toList());
        int destWidth = maxWidth("To", rows.stream().map(InvoiceDisplayRow::dest).toList());
        int amountWidth = maxWidth("Amt", rows.stream().map(InvoiceDisplayRow::amount).toList());
        int returnedWidth = maxWidth("Ret", rows.stream().map(InvoiceDisplayRow::returnedPaths).toList());
        int candidatesWidth = maxWidth("Cand", rows.stream().map(InvoiceDisplayRow::candidates).toList());
        int attemptsWidth = maxWidth("Att", rows.stream().map(InvoiceDisplayRow::attempts).toList());
        int filteredPolicyWidth = maxWidth("Pol", rows.stream().map(InvoiceDisplayRow::filteredPolicy).toList());
        int searchCapacityWidth = maxWidth("SCap", rows.stream().map(InvoiceDisplayRow::searchCapacity).toList());
        int filteredCapacityWidth = maxWidth("FCap", rows.stream().map(InvoiceDisplayRow::filteredCapacity).toList());
        int filteredLiquidityWidth = maxWidth("Liq", rows.stream().map(InvoiceDisplayRow::filteredLiquidity).toList());
        int filteredFeesWidth = maxWidth("Fees", rows.stream().map(InvoiceDisplayRow::filteredFees).toList());
        int tempWidth = maxWidth("Tmp", rows.stream().map(InvoiceDisplayRow::temporaryFailures).toList());
        int expiryWidth = maxWidth("Exp", rows.stream().map(InvoiceDisplayRow::expirySoon).toList());
        int successWidth = maxWidth("OK", rows.stream().map(InvoiceDisplayRow::success).toList());

        System.out.println(
                "  " + ui.hint(
                        padRight("Hash", hashWidth) + "  "
                                + padRight("From", senderWidth) + "  "
                                + padRight("To", destWidth) + "  "
                                + padLeft("Amt", amountWidth) + "  "
                                + padLeft("Ret", returnedWidth) + "  "
                                + padLeft("Cand", candidatesWidth) + "  "
                                + padLeft("Att", attemptsWidth) + "  "
                                + padLeft("Pol", filteredPolicyWidth) + "  "
                                + padLeft("SCap", searchCapacityWidth) + "  "
                                + padLeft("FCap", filteredCapacityWidth) + "  "
                                + padLeft("Liq", filteredLiquidityWidth) + "  "
                                + padLeft("Fees", filteredFeesWidth) + "  "
                                + padLeft("Tmp", tempWidth) + "  "
                                + padLeft("Exp", expiryWidth) + "  "
                                + padLeft("OK", successWidth)
                )
        );
        for (InvoiceDisplayRow row : rows) {
            String successValue = padLeft(row.success(), successWidth);
            System.out.println(
                    "  "
                            + ui.detail(padRight(row.hash(), hashWidth)) + "  "
                            + ui.section(padRight(row.sender(), senderWidth)) + "  "
                            + ui.accent(padRight(row.dest(), destWidth)) + "  "
                            + ui.value(padLeft(row.amount(), amountWidth)) + "  "
                            + ui.value(padLeft(row.returnedPaths(), returnedWidth)) + "  "
                            + ui.value(padLeft(row.candidates(), candidatesWidth)) + "  "
                            + ui.value(padLeft(row.attempts(), attemptsWidth)) + "  "
                            + ui.accent(padLeft(row.filteredPolicy(), filteredPolicyWidth)) + "  "
                            + ui.accent(padLeft(row.searchCapacity(), searchCapacityWidth)) + "  "
                            + ui.accent(padLeft(row.filteredCapacity(), filteredCapacityWidth)) + "  "
                            + ui.accent(padLeft(row.filteredLiquidity(), filteredLiquidityWidth)) + "  "
                            + ui.accent(padLeft(row.filteredFees(), filteredFeesWidth)) + "  "
                            + ui.accent(padLeft(row.temporaryFailures(), tempWidth)) + "  "
                            + ui.accent(padLeft(row.expirySoon(), expiryWidth)) + "  "
                            + ("yes".equals(row.success()) ? ui.running(successValue) : ui.stopped(successValue))
            );
        }
    }

    private ArrayList<InvoiceDisplayRow> buildInvoiceDisplayRows(
            List<GlobalStats.NodeStats.InvoiceReport> reports,
            Map<String, Integer> aliasCounts
    ) {
        ArrayList<InvoiceDisplayRow> rows = new ArrayList<>();
        for (GlobalStats.NodeStats.InvoiceReport report : reports) {
            rows.add(new InvoiceDisplayRow(
                    abbreviateMiddle(report.hash(), 16),
                    displayNodeId(report.sender(), aliasCounts),
                    displayNodeId(report.dest(), aliasCounts),
                    formatAmountNumber(report.amt()),
                    Integer.toString(report.search_returned_paths()),
                    Integer.toString(report.candidate_paths()),
                    Integer.toString(report.attempted_paths()),
                    Integer.toString(report.filtered_policy()),
                    Integer.toString(report.search_excluded_capacity()),
                    Integer.toString(report.filtered_capacity()),
                    Integer.toString(report.filtered_local_liquidity()),
                    Integer.toString(report.filtered_max_fees()),
                    Integer.toString(report.attempt_failed_temporary_channel()),
                    Integer.toString(report.attempt_failed_expiry_too_soon()),
                    report.success() ? "yes" : "no"
            ));
        }
        return rows;
    }

    private void printGraphTable(UVNode node) {
        Map<String, Integer> aliasCounts = buildAliasCounts();
        String nodeLabel = displayNodeId(node, aliasCounts);
        String nodeDetail = nodeSecondaryLabel(node);
        if (nodeDetail.equals(nodeLabel)) {
            nodeDetail = "";
        }
        ChannelGraph graph = node.getChannelGraph();
        System.out.println(ui.separator());
        System.out.println(
                ui.title(" Graph " + nodeLabel + " ")
                        + (nodeDetail.isBlank() ? "" : " " + ui.accent(nodeDetail))
        );
        System.out.println(
                "  "
                        + ui.hint("Visible nodes: ") + ui.value(Integer.toString(graph.getNodeCount()))
                        + "  "
                        + ui.hint("Directed edges: ") + ui.value(Integer.toString(graph.getChannelCount()))
                        + "  "
                        + ui.hint("Null policies: ") + ui.accent(Integer.toString(graph.countNullPolicies()))
        );

        var rows = buildGraphDisplayRows(graph, aliasCounts);
        if (rows.isEmpty()) {
            System.out.println("  " + ui.hint("(graph is empty)"));
            System.out.println(ui.separator());
            return;
        }

        int sourceWidth = maxWidth("Source", rows.stream().map(GraphDisplayRow::source).toList());
        int destWidth = maxWidth("Destination", rows.stream().map(GraphDisplayRow::destination).toList());
        int channelWidth = maxWidth("Channel ID", rows.stream().map(GraphDisplayRow::channelId).toList());
        int capacityWidth = maxWidth("Capacity", rows.stream().map(GraphDisplayRow::capacity).toList());
        int policyWidth = maxWidth("Policy", rows.stream().map(GraphDisplayRow::policy).toList());

        System.out.println(
                "  " + ui.hint(
                        padRight("Source", sourceWidth) + "  "
                                + padRight("Destination", destWidth) + "  "
                                + padRight("Channel ID", channelWidth) + "  "
                                + padLeft("Capacity", capacityWidth) + "  "
                                + padLeft("Policy", policyWidth)
                )
        );
        for (GraphDisplayRow row : rows) {
            String source = row.source().equals(nodeLabel)
                    ? ui.accent(padRight(row.source(), sourceWidth))
                    : ui.section(padRight(row.source(), sourceWidth));
            System.out.println(
                    "  "
                            + source + "  "
                            + ui.key(padRight(row.destination(), destWidth)) + "  "
                            + ui.detail(padRight(row.channelId(), channelWidth)) + "  "
                            + ui.value(padLeft(row.capacity(), capacityWidth)) + "  "
                            + ui.detail(padLeft(row.policy(), policyWidth))
            );
        }
        System.out.println(ui.separator());
    }

    private ArrayList<GraphDisplayRow> buildGraphDisplayRows(ChannelGraph graph, Map<String, Integer> aliasCounts) {
        ArrayList<GraphDisplayRow> rows = new ArrayList<>();
        ArrayList<String> sources = new ArrayList<>(graph.getAdjMap().keySet());
        sources.sort(String::compareTo);
        for (String source : sources) {
            var edges = new ArrayList<>(graph.getAdjMap().getOrDefault(source, Set.of()));
            edges.sort(Comparator.comparing(ChannelGraph.Edge::destination).thenComparing(ChannelGraph.Edge::id));
            for (ChannelGraph.Edge edge : edges) {
                rows.add(new GraphDisplayRow(
                        displayNodeId(source, aliasCounts),
                        displayNodeId(edge.destination(), aliasCounts),
                        edge.id(),
                        formatAmountNumber(edge.capacity()),
                        formatPolicy(edge.policy())
                ));
            }
        }
        return rows;
    }

    private void printNetworkStatsDashboard() {
        var nodes = networkManager.getSortedNodeListByPubkey();
        System.out.println(ui.separator());
        System.out.println(ui.title(" Network Stats "));
        printNodeCollectionSummary(nodes);

        var rows = buildNetworkStatRows(nodes);
        int labelWidth = maxWidth("Metric", rows.stream().map(NetworkStatRow::label).toList());
        int minWidth = maxWidth("Min", rows.stream().map(NetworkStatRow::min).toList());
        int maxWidth = maxWidth("Max", rows.stream().map(NetworkStatRow::max).toList());
        int avgWidth = maxWidth("Average", rows.stream().map(NetworkStatRow::average).toList());
        int stdWidth = maxWidth("Std dev", rows.stream().map(NetworkStatRow::stdDev).toList());
        int q1Width = maxWidth("Q1", rows.stream().map(NetworkStatRow::firstQuartile).toList());
        int medianWidth = maxWidth("Median", rows.stream().map(NetworkStatRow::median).toList());
        int q3Width = maxWidth("Q3", rows.stream().map(NetworkStatRow::thirdQuartile).toList());

        System.out.println(
                "  " + ui.hint(
                        padRight("Metric", labelWidth) + "  "
                                + padLeft("Min", minWidth) + "  "
                                + padLeft("Max", maxWidth) + "  "
                                + padLeft("Average", avgWidth) + "  "
                                + padLeft("Std dev", stdWidth) + "  "
                                + padLeft("Q1", q1Width) + "  "
                                + padLeft("Median", medianWidth) + "  "
                                + padLeft("Q3", q3Width)
                )
        );
        for (NetworkStatRow row : rows) {
            System.out.println(
                    "  "
                            + ui.section(padRight(row.label(), labelWidth)) + "  "
                            + ui.value(padLeft(row.min(), minWidth)) + "  "
                            + ui.value(padLeft(row.max(), maxWidth)) + "  "
                            + ui.value(padLeft(row.average(), avgWidth)) + "  "
                            + ui.detail(padLeft(row.stdDev(), stdWidth)) + "  "
                            + ui.accent(padLeft(row.firstQuartile(), q1Width)) + "  "
                            + ui.accent(padLeft(row.median(), medianWidth)) + "  "
                            + ui.accent(padLeft(row.thirdQuartile(), q3Width))
            );
        }
        System.out.println(ui.separator());
    }

    private ArrayList<NetworkStatRow> buildNetworkStatRows(List<UVNode> nodes) {
        ArrayList<NetworkStatRow> rows = new ArrayList<>();
        rows.add(buildNetworkStatRow("Graph nodes", nodes.stream().mapToDouble(n -> n.getChannelGraph().getNodeCount()), this::formatWhole));
        rows.add(buildNetworkStatRow("Graph edges", nodes.stream().mapToDouble(n -> n.getChannelGraph().getChannelCount()), this::formatWhole));
        rows.add(buildNetworkStatRow("Node channels", nodes.stream().mapToDouble(n -> n.getChannels().size()), this::formatWhole));
        rows.add(buildNetworkStatRow("Node capacity", nodes.stream().mapToDouble(UVNode::getNodeCapacity), this::formatWhole));
        rows.add(buildNetworkStatRow("Local balance", nodes.stream().mapToDouble(UVNode::getLocalBalance), this::formatWhole));
        rows.add(buildNetworkStatRow("Invoices", nodes.stream().mapToDouble(n -> n.getGeneratedInvoices().size()), this::formatWhole));
        rows.add(buildNetworkStatRow("Outbound %", nodes.stream().mapToDouble(this::safeOverallOutboundFraction), this::formatPercent));
        return rows;
    }

    private NetworkStatRow buildNetworkStatRow(String label, DoubleStream stream, DoubleFunction<String> formatter) {
        GlobalStats.StatFunctions stats = new GlobalStats.StatFunctions(stream);
        return new NetworkStatRow(
                label,
                formatter.apply(stats.calculateMin()),
                formatter.apply(stats.calculateMax()),
                formatter.apply(stats.calculateAverage()),
                formatter.apply(stats.calculateStandardDeviation()),
                formatter.apply(stats.calculateFirstQuartile()),
                formatter.apply(stats.calculateMedian()),
                formatter.apply(stats.calculateThirdQuartile())
        );
    }

    private ArrayList<ChannelDisplayRow> buildChannelDisplayRows(UVNode node, Map<String, Integer> aliasCounts) {
        ArrayList<ChannelDisplayRow> rows = new ArrayList<>();
        var channels = node.getChannels().values().stream().sorted().toList();
        for (UVChannel channel : channels) {
            String localId = node.getPubKey();
            String peerId = channel.getNode1PubKey().equals(localId)
                    ? channel.getNode2PubKey()
                    : channel.getNode1PubKey();
            rows.add(new ChannelDisplayRow(
                    channel.getChannelId(),
                    displayNodeId(peerId, aliasCounts),
                    formatAmountNumber(channel.getCapacity()),
                    formatAmountNumber(Math.max(0, channel.getLiquidity(localId))),
                    formatAmountNumber(Math.max(0, channel.getLiquidity(peerId))),
                    formatPolicy(channel.getPolicy(localId)),
                    formatPolicy(channel.getPolicy(peerId))
            ));
        }
        return rows;
    }

    private int computeNodeAmountWidth(List<UVNode> nodes) {
        int width = 1;
        for (UVNode node : nodes) {
            width = Math.max(width, formatAmountNumber(node.getNodeCapacity()).length());
            width = Math.max(width, formatAmountNumber(node.getOnChainBalance()).length());
            width = Math.max(width, formatAmountNumber(node.getOnchainPending()).length());
            width = Math.max(width, formatAmountNumber(node.getLocalBalance()).length());
            width = Math.max(width, formatAmountNumber(node.getRemoteBalance()).length());
        }
        return width;
    }

    private int countUniqueChannels(List<UVNode> nodes) {
        return nodes.stream().mapToInt(node -> node.getChannels().size()).sum() / 2;
    }

    private long computeTotalNetworkCapacity(List<UVNode> nodes) {
        return nodes.stream().mapToLong(UVNode::getNodeCapacity).sum() / 2L;
    }

    private int maxWidth(String header, List<String> values) {
        int width = header.length();
        for (String value : values) {
            width = Math.max(width, value.length());
        }
        return width;
    }

    private String formatAmountWithUnit(long amount, int width) {
        return padLeft(formatAmountNumber(amount), width) + " sats";
    }

    private String formatAmountWithUnit(int amount) {
        return formatAmountWithUnit((long) amount);
    }

    private String formatAmountWithUnit(long amount) {
        return formatAmountNumber(amount) + " sats";
    }

    private String formatAmountNumber(int amount) {
        return formatAmountNumber((long) amount);
    }

    private String formatAmountNumber(long amount) {
        return String.format(Locale.ROOT, "%,d", amount);
    }

    private String formatWhole(double value) {
        if (!Double.isFinite(value)) {
            return "-";
        }
        return String.format(Locale.ROOT, "%,.0f", value);
    }

    private String formatPercent(double fraction) {
        if (!Double.isFinite(fraction)) {
            return "-";
        }
        return String.format(Locale.ROOT, "%.1f%%", fraction * 100.0);
    }

    private String formatPolicy(LNChannel.Policy policy) {
        if (policy == null) {
            return "-";
        }
        return String.format(Locale.ROOT, "%4d %4d", policy.getBaseFee(), policy.getFeePpm());
    }

    private double safeOverallOutboundFraction(UVNode node) {
        long capacity = node.getNodeCapacity();
        if (capacity == 0) {
            return 0.0;
        }
        return (double) node.getLocalBalance() / capacity;
    }

    private String abbreviateMiddle(String value, int maxWidth) {
        if (value == null || value.length() <= maxWidth || maxWidth < 5) {
            return value;
        }
        int prefix = (maxWidth - 3) / 2;
        int suffix = maxWidth - 3 - prefix;
        return value.substring(0, prefix) + "..." + value.substring(value.length() - suffix);
    }

    private String sanitizeFileStem(String value) {
        String sanitized = value == null ? "" : value.replaceAll("[^A-Za-z0-9._-]", "_");
        if (sanitized.isBlank()) {
            return "node";
        }
        if (sanitized.length() > 72) {
            return sanitized.substring(0, 72);
        }
        return sanitized;
    }

    private String formatBootstrapProgressLine(int totalNodes) {
        int completed = networkManager.getBootstrapsEnded();
        int running = networkManager.getBootstrapsRunning();
        double ratio = totalNodes == 0 ? 1.0 : (double) completed / totalNodes;
        ratio = Math.max(0.0, Math.min(1.0, ratio));
        double percent = 100.0 * ratio;
        return String.format(
                Locale.ROOT,
                "Bootstrapping [%s] %5.1f%% (Completed %d of %d, running:%d)",
                buildProgressBar(ratio, BOOTSTRAP_PROGRESS_BAR_WIDTH),
                percent,
                completed,
                totalNodes,
                running
        );
    }

    private String buildProgressBar(double ratio, int width) {
        int filled = (int) Math.round(ratio * width);
        filled = Math.max(0, Math.min(width, filled));
        StringBuilder bar = new StringBuilder(width);
        for (int i = 0; i < width; i++) {
            bar.append(i < filled
                    ? ui.bootstrapProgressFilled('#', i, width)
                    : ui.bootstrapProgressPending('.'));
        }
        return bar.toString();
    }

    private void resetBootstrapProgressOutput() {
        synchronized (consoleOutputLock) {
            lastBootstrapProgressLine = null;
            bootstrapProgressWidth = 0;
            bootstrapProgressVisible = false;
        }
    }

    private void renderBootstrapProgressLine(String progressLine) {
        synchronized (consoleOutputLock) {
            if (Objects.equals(lastBootstrapProgressLine, progressLine)) {
                return;
            }
            int visibleLength = visibleLength(progressLine);
            bootstrapProgressWidth = Math.max(bootstrapProgressWidth, visibleLength);
            System.out.print("\r" + progressLine);
            if (visibleLength < bootstrapProgressWidth) {
                System.out.print(padRight("", bootstrapProgressWidth - visibleLength));
            }
            System.out.flush();
            lastBootstrapProgressLine = progressLine;
            bootstrapProgressVisible = true;
        }
    }

    private void finishBootstrapProgressOutput() {
        synchronized (consoleOutputLock) {
            if (!bootstrapProgressVisible) {
                return;
            }
            System.out.println();
            bootstrapProgressVisible = false;
        }
    }

    private void printNetworkLogLine(String message) {
        synchronized (consoleOutputLock) {
            if (bootstrapProgressVisible) {
                if (networkManager.isBootstrapCompleted()) {
                    System.out.println();
                } else {
                    System.out.print("\r" + padRight("", bootstrapProgressWidth) + "\r");
                    System.out.flush();
                }
                bootstrapProgressVisible = false;
            }
            System.out.println(message);
        }
    }

    private int visibleLength(String value) {
        return ANSI_ESCAPE_PATTERN.matcher(value).replaceAll("").length();
    }

    private static String padRight(String value, int width) {
        StringBuilder s = new StringBuilder(value);
        while (s.length() < width) {
            s.append(' ');
        }
        return s.toString();
    }

    private static String padLeft(String value, int width) {
        StringBuilder s = new StringBuilder(value);
        while (s.length() < width) {
            s.insert(0, ' ');
        }
        return s.toString();
    }


}
