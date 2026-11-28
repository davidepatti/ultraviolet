import misc.UVConfig;
import misc.json.JsonArray;
import misc.json.JsonObject;
import network.PaymentRoles;
import network.RoleScenario;
import stats.JournalCaptureExporter;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import static stats.JournalCaptureExporter.object;

/** Build a private, replayable workload from a completed named-role opening. */
public final class RoleSchedule {
    public static void main(String[] args) throws Exception {
        if (args.length < 4) throw new IllegalArgumentException("Usage: RoleSchedule COMMON OUTPUT SEED CHECKPOINT=BLOCKS ...");
        Path common = Path.of(args[0]);
        long seed = Long.parseLong(args[2]);
        var config = new UVConfig(common.resolve("opening.properties").toString());
        var complete = JournalRolesRunner.read(common.resolve("complete.json"));
        var provenance = (Map<?, ?>) complete.get("provenance");
        Path expanded = common.resolve("expanded-config.json");
        Path oracle = common.resolve("roles.json");
        String oracleHash = JournalRolesRunner.hash(oracle);
        JournalRolesRunner.check(oracleHash.equals(complete.get("roles_sha256"))
                && JournalRolesRunner.hash(expanded).equals(provenance.get("expanded_config_sha256"))
                && JournalCaptureExporter.canonical(JournalRolesRunner.read(expanded)).equals(
                        JournalCaptureExporter.canonical(config.getEffectiveSettings())), "Opening configuration or role oracle changed");
        var roles = PaymentRoles.fromConfig(config);
        var saved = JournalRolesRunner.read(oracle);
        JournalRolesRunner.check(roles != null && roles.scenario() != null
                && complete.get("topology_id").equals(saved.get("topology_id")), "Expected a named-role opening");
        var nodes = (Map<?, ?>) saved.get("nodes");
        for (var entry : nodes.entrySet()) {
            var node = (Map<?, ?>) entry.getValue();
            String assigned = roles.assign((String) entry.getKey(), config.getNodeProfile((String) node.get("profile")));
            JournalRolesRunner.check(assigned.equals(node.get("role")), "Role differs from opening oracle");
        }
        var blocks = new LinkedHashMap<String, Integer>();
        for (int i = 3; i < args.length; i++) {
            String[] parts = args[i].split("=", -1);
            if (parts.length != 2 || !parts[0].matches("[a-zA-Z0-9][a-zA-Z0-9_-]*") || parts[0].equals("start")
                    || blocks.put(parts[0], Integer.parseInt(parts[1])) != null)
                throw new IllegalArgumentException("Invalid or duplicate checkpoint " + args[i]);
        }
        var schedule = build(roles, seed, blocks);
        schedule.put("topology_id", complete.get("topology_id"));
        schedule.put("role_oracle_file_sha256", oracleHash);
        JournalRolesRunner.create(Path.of(args[1]), schedule);
    }

    static JsonObject build(PaymentRoles roles, long seed, Map<String, Integer> blockCounts) {
        var scenario = roles.scenario();
        var assignments = roles.assignments();
        double exposure = scenario.rate * assignments.size();
        if (seed <= 0 || blockCounts.isEmpty() || exposure < 1 || exposure >= Integer.MAX_VALUE || exposure != Math.rint(exposure))
            throw new IllegalArgumentException("Scheduled replay requires a positive seed and integral requests per block");
        int perBlock = (int) exposure;
        var demand = roles.demand();
        var send = PaymentRoles.stream(seed, "sender");
        var receive = PaymentRoles.stream(seed, "recipient");
        var amounts = PaymentRoles.stream(seed, "amount");
        var rows = new JsonArray();
        var segments = new JsonArray();
        var byRole = new TreeMap<String, JsonObject>();
        for (var name : roles.names()) byRole.put(name, object("nodes", 0, "sent", 0, "received", 0));
        for (var role : assignments.values()) increment(byRole.get(role), "nodes");
        for (var seg : blockCounts.entrySet()) {
            int blocks = seg.getValue();
            int start = rows.size();
            if (blocks <= 0) throw new IllegalArgumentException("Expected positive blocks for " + seg.getKey());
            int count = Math.multiplyExact(perBlock, blocks);
            int end = Math.addExact(start, count);
            for (int i = 0; i < count; i++) {
                RoleScenario.Endpoints ends = demand.sample(send, receive);
                int amount = scenario.amount(amounts);
                int cap = Math.max(1_000, (amount + 99) / 100);
                rows.add(object("position", start + i + 1, "segment", seg.getKey(), "segment_block", i / perBlock,
                        "sender", ends.sender(), "destination", ends.recipient(), "amount_sat", amount, "max_fee_sat", cap));
                increment(byRole.get(assignments.get(ends.sender())), "sent");
                increment(byRole.get(assignments.get(ends.recipient())), "received");
            }
            segments.add(object("name", seg.getKey(), "first_index", start, "count", count, "blocks", blocks,
                    "cumulative_requests", end, "exposure_requests_per_node", end / (double) assignments.size()));
        }
        return object("schema", JournalRolesRunner.SCHEDULE_SCHEMA, "generator", "uv-role-scenario-v2", "seed", seed,
                "rate_per_node_per_block", scenario.rate, "default_max_fee_sat", 1000,
                "access", "private generator record; never a model input", "by_role", byRole, "segments", segments, "requests", rows);
    }

    private static void increment(JsonObject row, String key) { row.put(key, (int) row.get(key) + 1); }
}
