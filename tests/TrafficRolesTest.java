package tests;

import misc.UVConfig;
import network.*;
import stats.JournalCaptureExporter;
import stats.JournalTrafficExporter;
import topology.PathFinderFactory;

import java.nio.file.*;
import java.util.*;

/** Stage 0 checks for the traffic-role study producer: roles, fee laws, O branching, per-invoice fee cap, route log. */
public final class TrafficRolesTest {
    static int passed = 0;
    static void check(boolean b, String m) { if (!b) throw new AssertionError(m); passed++; }
    interface Action { void run() throws Exception; }
    static void rejects(String m, Action a) throws Exception {
        try { a.run(); } catch (IllegalStateException | IllegalArgumentException e) { passed++; return; }
        throw new AssertionError("Expected rejection: " + m);
    }

    static String fourRoles() throws Exception {
        return Files.readString(Path.of("uv_configs/four-roles.properties"))
                .replace("@include=structural.properties", "").replace("logfile=four-roles.log", "");
    }

    static UVConfig config(Path tmp, String name, String extra) throws Exception {
        Path p = tmp.resolve(name + ".properties");
        String values = "@include=" + Path.of("uv_configs/structural.properties").toAbsolutePath()
                + "\nseed=71\nbootstrap_nodes=12\nbootstrap_blocks=8\nmax_threads=16\nblocktime_ms=10\nnode_services_tick_ms=2\ngossip_flush_period_ms=2\nminimum_depth=1\nlogfile=" + tmp.resolve(name + ".log") + "\n";
        for (String profile : List.of("small", "medium", "hub"))
            values += "profile." + profile + ".min_channels=1\nprofile." + profile + ".max_channels=3\nprofile." + profile + ".min_funding=20000000\nprofile." + profile + ".max_funding=30000000\n";
        Files.writeString(p, values + extra);
        return new UVConfig(p.toString());
    }

    static void configuredRoles(Path tmp) throws Exception {
        // Rename the fourth role with no changes to the simulator or the scheduler.
        String scenario = fourRoles().replace("private_user", "collector");
        String fixture = scenario + """
                profile.small.prob=0
                profile.medium.prob=0
                profile.hub.prob=1
                profile.small.hubness=0
                profile.medium.hubness=0
                profile.hub.hubness=1
                profile.hub.role_probability.payer=0.25
                profile.hub.role_probability.merchant=0.25
                profile.hub.role_probability.router=0.25
                profile.hub.role_probability.collector=0.25
                role.payer.send_weight=0
                role.router.send_weight=0
                role.collector.send_weight=0
                role.merchant.send_weight=1
                demand.default_affinity=0
                demand.affinity.merchant.collector=1
                demand.rate_per_node_per_block=0.25
                role.merchant.fee_probability.low=1
                role.merchant.fee_probability.high=0
                role.router.fee_probability.low=0
                role.router.fee_probability.high=1
                """;
        rejects("unknown fee policy", () -> PaymentRoles.fromConfig(config(tmp, "unknown-fee", fixture + "role.merchant.fee_probability.typo=1\n")));
        rejects("invalid opening range", () -> PaymentRoles.fromConfig(config(tmp, "bad-range", fixture + "role.merchant.open.hub.max_channels=1\n")));
        rejects("invalid named-role probability", () -> PaymentRoles.fromConfig(config(tmp, "bad-row", fixture + "profile.hub.role_probability.collector=0.4\n")));
        var cfg = config(tmp, "named-roles", fixture);
        var solo = PaymentRoles.fromConfig(cfg);
        solo.assign("only", cfg.getNodeProfile("hub"));
        rejects("no eligible distinct pair", solo::demand);
        UVNetwork.Log = x -> {};
        var boot = new UVNetwork(cfg);
        var restored = new UVNetwork(cfg);
        try {
            boot.bootstrapNetwork();
            boot.pauseAndDrain(10000);
            var roles = boot.getPaymentRoles();
            var assignments = roles.assignments();
            check(new HashSet<>(assignments.values()).size() == 4, "four roles realized");
            var expected = Map.of("merchant", new RoleScenario.Range(8, 16), "router", new RoleScenario.Range(100, 150),
                    "collector", new RoleScenario.Range(2, 4), "payer", new RoleScenario.Range(4, 8));
            int directions = 0;
            for (var node : boot.getUVNodeList().values()) {
                var key = node.getPubKey();
                var role = roles.roleOf(key);
                var policy = roles.forwardingPolicy(key);
                check(roles.openings(node).equals(expected.get(role)), "hub uses role opening override");
                check(policy.getBaseFee() == 1000 && (role.equals("merchant") ? policy.getFeePpm() == 50
                        : !role.equals("router") || policy.getFeePpm() == 300), "role selects the fee law");
                for (var channel : node.getChannels().values()) {
                    var actual = channel.getPolicy(key);
                    check(actual.getFeePpm() == policy.getFeePpm() && actual.getBaseFee() == policy.getBaseFee(), "endpoint's announced fee");
                    directions++;
                }
            }
            check(directions > 0, "live opening policies exercised");
            var graph = JournalTrafficExporter.build(boot, "test", "opening", JournalCaptureExporter.object()).publicGraph();
            check(!graph.toString().contains("collector") && !graph.toString().contains("merchant"), "private roles absent from public graph");
            Path state = tmp.resolve("named-roles.dat");
            boot.saveInitialOBranch(state.toString(), SRC);
            check(restored.loadInitialOBranch(state.toString(), SRC), "restore named-role opening");
            check(restored.getPaymentRoles().assignments().equals(assignments), "restored roles match");
            // A pre-registry synthetic snapshot must fail before replacing a usable named-role network.
            Path old = tmp.resolve("old-config.dat");
            try (var out = new java.io.ObjectOutputStream(Files.newOutputStream(old))) {
                out.writeObject(config(tmp, "old-config", "journal.roles.enabled=true\n"));
                out.writeObject(boot.getTimechain());
                out.writeInt(0);
                out.writeObject(new Random(71));
            }
            check(!restored.loadStatus(old.toString()) && restored.getLastLoadStatusError().contains("journal.roles.enabled"),
                    "reject the retired settings in a saved synthetic network");
            check(restored.getPaymentRoles().assignments().equals(assignments), "failed restore preserves the active opening");
            var before = roles.demand();
            var after = restored.getPaymentRoles().demand();
            var first = new Random(77);
            var second = new Random(77);
            for (int i = 0; i < 100; i++) {
                var pair = before.sample(first, first);
                check(pair.equals(after.sample(second, second)), "repeatable role-weighted schedule");
                check(assignments.get(pair.sender()).equals("merchant") && assignments.get(pair.recipient()).equals("collector"), "affinity and self-exclusion");
            }
            restored.resume();
            restored.generateRoleInvoiceEvents(2, 1000);
            var requests = (List<?>) restored.getLastInvoiceBatch().snapshot().get("requests");
            check(requests.size() == 6, "native role scenario rate");
            for (var item : requests) {
                var row = (Map<?, ?>) item;
                check(assignments.get(row.get("sender")).equals("merchant") && assignments.get(row.get("destination")).equals("collector"), "native endpoint selection");
            }
        } finally { restored.shutdown(); boot.shutdown(); }
    }

    static void roleModel(Path tmp) throws Exception {
        String rules = fourRoles();
        rejects("synthetic bootstrap needs declared roles", () -> PaymentRoles.fromConfig(config(tmp, "missing-registry", "")));
        rejects("legacy role file", () -> PaymentRoles.fromConfig(config(tmp, "legacy", "journal.roles.enabled=true\njournal.roles.open_weight.payer=1\n")));
        for (String retired : List.of("journal.roles.enabled=false", "journal.roles.open_weight.merchant=3",
                "journal.roles.names=payer", "journal.roles.seed=1", "profile.small.role_payer=0.60",
                "profile.hub.role_probability.typo=0", "base_fee_set=0,1000", "profile.hub.max_ppm_fee=300")) {
            rejects("mixed role schemas", () -> PaymentRoles.fromConfig(config(tmp, "mixed", rules + retired + "\n")));
        }
        rejects("missing seed", () -> PaymentRoles.fromConfig(config(tmp, "roles-noseed", rules.replace("role.seed=424242\n", ""))));
        rejects("missing profile row", () -> PaymentRoles.fromConfig(config(tmp, "missing-row", rules.replace("profile.default.role_probability.router=0.25\n", ""))));
        rejects("negative probability", () -> PaymentRoles.fromConfig(config(tmp, "negative", rules + "profile.hub.role_probability.router=-0.1\n")));
        var cfg = config(tmp, "roles-on", rules + "profile.hub.role_probability.payer=0\nprofile.hub.role_probability.router=0.60\n");
        var a = PaymentRoles.fromConfig(cfg); var b = PaymentRoles.fromConfig(cfg);
        var small = cfg.getNodeProfile("small"); var hub = cfg.getNodeProfile("hub");
        check(small.getDoubleAttribute("role_probability.payer") == 0.60
                && small.getDoubleAttribute("role_probability.private_user") == 0.20,
                "profile retains each role probability as a distinct attribute");
        Map<String, Integer> counts = new TreeMap<>();
        for (int i = 0; i < 40000; i++) {
            String ra = a.assign("s" + i, small), rb = b.assign("s" + i, small);
            check(ra.equals(rb), "same seed, same roles");
            counts.merge(ra, 1, Integer::sum);
        }
        check(Math.abs(counts.get("payer") / 40000.0 - 0.60) < 0.01 && Math.abs(counts.get("merchant") / 40000.0 - 0.15) < 0.01
                && Math.abs(counts.get("router") / 40000.0 - 0.05) < 0.006 && Math.abs(counts.get("private_user") / 40000.0 - 0.20) < 0.01, "role frequencies match the table: " + counts);
        for (int i = 0; i < 2000; i++) check(!a.assign("h" + i, hub).equals("payer"), "hub never payer (P=0)");
        rejects("double assignment", () -> a.assign("s0", small));
        check(a.retryMultiplier() == 3, "retry multiplier = max/min weight");
        String merchant = null, payer = null;
        for (var e : a.assignments().entrySet()) { if (e.getValue().equals("merchant")) merchant = e.getKey(); if (e.getValue().equals("payer")) payer = e.getKey(); }
        check(a.openAcceptance(merchant) == 1.0 && Math.abs(a.openAcceptance(payer) - 1.0 / 3) < 1e-12, "opening acceptance ∝ weight");
    }

    /** Every failure reason the producer emits has its own sender-side category (none silently becomes "unknown"). */
    static void failureCategories() throws Exception {
        var expected = new java.util.LinkedHashMap<String, String>();
        expected.put("expiry_too_soon", "expiry_too_soon");
        expected.put("temporary_channel_failure", "temporary_channel");
        expected.put("missing local liquidity", "local_liquidity");
        expected.put("attempt_timeout", "timeout");
        expected.put("fee_insufficient", "fee_insufficient");
        expected.put("incorrect_cltv_expiry", "incorrect_cltv_expiry");
        expected.put("incorrect_or_unknown_payment_details", "incorrect_payment_details");
        expected.forEach((reason, category) -> check(UVNode.attemptFailureCategory(reason).equals(category), "category of " + reason));
        check(UVNode.attemptFailureCategory(null).equals("unknown") && UVNode.attemptFailureCategory("something new").equals("unknown"), "unknown fallback");
        // Source scan: every literal reason passed to failHTLC / failure_reason / FAILED outcomes is mapped.
        var emitted = new TreeSet<String>();
        var pattern = java.util.regex.Pattern.compile("(?:failHTLC\\([^,]+,\\s*|failure_reason\\.put\\([^,]+,\\s*|State\\.FAILED,\\s*)\"([^\"]+)\"");
        for (String file : List.of("src/network/UVNode.java", "src/network/HTLCResolution.java")) {
            var m = pattern.matcher(Files.readString(Path.of(file)));
            while (m.find()) emitted.add(m.group(1));
        }
        check(!emitted.isEmpty() && emitted.stream().noneMatch(r -> UVNode.attemptFailureCategory(r).equals("unknown")), "emitted reasons all categorized: " + emitted);
        // Report fields reach the JSON export (record components) and the CSV (appended after success).
        var names = Arrays.stream(stats.GlobalStats.NodeStats.InvoiceReport.class.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName).toList();
        check(names.subList(names.size() - 4, names.size()).equals(List.of("success", "attempt_failed_fee_insufficient",
                "attempt_failed_incorrect_cltv_expiry", "attempt_failed_incorrect_payment_details")), "new counters appended after success");
        String header = stats.GlobalStats.NodeStats.InvoiceReport.generateInvoiceReportHeader();
        check(header.split(",").length == names.size() && header.endsWith("success,attempt_failed_fee_insufficient,attempt_failed_incorrect_cltv_expiry,attempt_failed_incorrect_payment_details"), "CSV header aligned");
    }

    static List<String> adjacencyOrder(UVNetwork n) {
        var out = new ArrayList<String>();
        for (var node : new TreeMap<>(n.getUVNodeList()).values())
            for (var e : new TreeMap<>(node.getChannelGraph().getAdjMap()).entrySet())
                for (var edge : e.getValue()) out.add(node.getPubKey() + ":" + e.getKey() + ":" + edge.id() + ":" + edge.destination());
        return out;
    }
    static Map<String, String> balances(UVNetwork n) {
        var out = new TreeMap<String, String>();
        for (var node : n.getUVNodeList().values()) for (var c : node.getChannels().values())
            out.put(c.getChannelId(), c.getBalance(c.getNode1PubKey()) + "/" + c.getBalance(c.getNode2PubKey()));
        return out;
    }

    static final String SRC = "a".repeat(64);
    static void liveBranching(Path tmp) throws Exception {
        UVNetwork.Log = x -> {};
        var cfg = config(tmp, "live", fourRoles());
        Path snap = tmp.resolve("initial-o.dat");
        Map<String, String> roles; String fingerprint; List<String> order;
        var boot = new UVNetwork(cfg);
        try {
            boot.bootstrapNetwork();
            boot.pauseAndDrain(5000);
            check(boot.isBootstrapCompleted() && boot.isPaused() && boot.unsettledState().isEmpty(), "bootstrap settled");
            roles = boot.getPaymentRoles().assignments();
            check(roles.keySet().equals(boot.getUVNodeList().keySet()), "every node has one role");
            for (var node : boot.getUVNodeList().values()) node.setPathFinder(PathFinderFactory.of(PathFinderFactory.Strategy.LND, cfg));
            JournalTrafficExporter.build(boot, "fixture", "o", JournalCaptureExporter.object("fixture", true));
            fingerprint = boot.initialOFingerprint();
            boot.saveInitialOBranch(snap.toString(), SRC);
            check(fingerprint.equals(boot.initialOFingerprint()), "save leaves O state unchanged");
            rejects("O snapshot is not an S50 branch", () -> boot.saveInitialS50Branch(tmp.resolve("x.dat").toString(), SRC));
        } finally { boot.shutdown(); }

        // Independent restores are identical; wrong source or contract is rejected.
        var o1 = new UVNetwork(cfg); var o2 = new UVNetwork(cfg); var s50 = new UVNetwork(cfg);
        try {
            check(o1.loadInitialOBranch(snap.toString(), SRC) && o2.loadInitialOBranch(snap.toString(), SRC) && s50.loadInitialOBranch(snap.toString(), SRC), "strict O restore");
            check(o1.initialOFingerprint().equals(fingerprint) && o2.initialOFingerprint().equals(fingerprint), "restored fingerprint equals saved");
            var wrong = new UVNetwork(cfg);
            try { check(!wrong.loadInitialOBranch(snap.toString(), "b".repeat(64)), "wrong producer hash rejected"); } finally { wrong.shutdown(); }
            var asS50 = new UVNetwork(cfg);
            try { check(!asS50.loadInitialS50Branch(snap.toString(), SRC), "O snapshot rejected by S50 contract"); } finally { asS50.shutdown(); }
            // Byte-level integrity is the runner's job (snapshot SHA-256 bound in complete.json); the loader
            // must still reject a structurally corrupt file rather than restore part of it.
            byte[] bytes = Files.readAllBytes(snap); Path bad = tmp.resolve("truncated.dat"); Files.write(bad, Arrays.copyOf(bytes, bytes.length * 2 / 3));
            var tampered = new UVNetwork(cfg);
            try { check(!tampered.loadInitialOBranch(bad.toString(), SRC), "truncated snapshot rejected"); } catch (RuntimeException e) { passed++; } finally { tampered.shutdown(); }

            order = adjacencyOrder(o1);
            var before = balances(o1);
            check(adjacencyOrder(o2).equals(order), "routing iteration order survives independent restores");
            check(balances(o2).equals(before), "restores have identical balances");
            JournalTrafficExporter.build(o2, "fixture", "start", JournalCaptureExporter.object("fixture", true));
            var receipt = s50.initializeExactS50(1234);
            check(receipt.get("invoice_requests").equals(0), "S50 from the O branch");
            Map<String, String> t2 = new TreeMap<>(), t3 = new TreeMap<>();
            for (var node : o2.getUVNodeList().values()) for (var c : node.getChannels().values()) t2.put(c.getChannelId() + node.getPubKey(), c.getPolicy(node.getPubKey()).getBaseFee() + ":" + c.getPolicy(node.getPubKey()).getFeePpm());
            for (var node : s50.getUVNodeList().values()) for (var c : node.getChannels().values()) t3.put(c.getChannelId() + node.getPubKey(), c.getPolicy(node.getPubKey()).getBaseFee() + ":" + c.getPolicy(node.getPubKey()).getFeePpm());
            check(t2.equals(t3), "O and S50 keep the opening policies");

            // Scheduled replay with per-invoice fee caps and the route log.
            o2.enableRouteLog();
            var nodes = new ArrayList<>(new TreeSet<>(o2.getUVNodeList().keySet()));
            var rows = new ArrayList<UVNetwork.ScheduledInvoice>();
            var rng = new Random(5);
            for (int i = 0; i < 12; i++) {
                String s = nodes.get(rng.nextInt(nodes.size())), d; do { d = nodes.get(rng.nextInt(nodes.size())); } while (d.equals(s));
                int amount = 1000 + rng.nextInt(20000);
                rows.add(new UVNetwork.ScheduledInvoice(i + 1, i / 3, s, d, amount, i == 0 ? 0 : Math.max(1000, amount / 100)));
            }
            var batch = o2.generateScheduledInvoiceBatch("seg1", 0.25, 4, rows, 1000, 20000).snapshot();
            var summary = (Map<?, ?>) batch.get("summary");
            int successes = ((Number) summary.get("successful")).intValue();
            var routes = o2.drainSettledRoutes();
            check(routes.size() == successes, "one route per success: " + routes.size() + " vs " + successes);
            for (var r : routes) {
                long fee = ((Number) r.get("planned_fee_sat")).longValue();
                int amount = ((Number) r.get("amount_sat")).intValue();
                check(fee <= Math.max(1000, amount / 100), "route respects its invoice fee cap");
                check(!((List<?>) r.get("hops")).isEmpty(), "route has hops");
            }
            var after = JournalTrafficExporter.build(o2, "fixture", "seg1", JournalCaptureExporter.object("fixture", true));
            check(after.publicGraph().equals(JournalTrafficExporter.build(o2, "fixture", "seg1b", JournalCaptureExporter.object("fixture", true)).publicGraph()), "settled public graph stable");
            rejects("bad fee cap", () -> o1.generateScheduledInvoiceBatch("bad", 0.25, 1,
                    List.of(new UVNetwork.ScheduledInvoice(1, 0, nodes.get(0), nodes.get(1), 1000, -2),
                            new UVNetwork.ScheduledInvoice(2, 0, nodes.get(1), nodes.get(2), 1000, -1),
                            new UVNetwork.ScheduledInvoice(3, 0, nodes.get(2), nodes.get(3), 1000, -1)), 1000, 20000));
            System.out.println("  live fixture: " + nodes.size() + " nodes, " + balances(o2).size() + " channels, " + successes + "/12 scheduled successes, roles " + new TreeMap<>(countRoles(roles)));
        } finally { o1.shutdown(); o2.shutdown(); s50.shutdown(); }
    }
    static Map<String, Integer> countRoles(Map<String, String> roles) { var m = new TreeMap<String, Integer>(); roles.values().forEach(r -> m.merge(r, 1, Integer::sum)); return m; }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("traffic-roles-tests");
        roleModel(tmp);
        failureCategories();
        configuredRoles(tmp);
        liveBranching(tmp);
        System.out.println("Traffic-role producer checks passed (" + passed + " assertions)");
    }
}
