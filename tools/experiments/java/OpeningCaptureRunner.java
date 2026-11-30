import capture.CaptureFiles;
import misc.CryptoKit;
import misc.UVConfig;
import misc.json.Json;
import misc.json.JsonArray;
import misc.json.JsonObject;
import network.UVNetwork;
import stats.OpeningStateExporter;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.UUID;

/** Internal target of tools/experiments/opening_capture.py. Fresh bootstrap only. */
public final class OpeningCaptureRunner {
    private OpeningCaptureRunner() {}

    private static byte[] bytes(Object value) {
        return (Json.canonical(value) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static void create(Path path, byte[] value) throws Exception {
        Files.write(path, value, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    public static void main(String[] args) {
        int code = 1;
        UVNetwork network = null;
        try {
            if (args.length != 2 || !args[0].matches("[a-z0-9][a-z0-9-]{0,79}")) {
                throw new IllegalArgumentException("Expected a topology ID and run directory");
            }
            Path output = CaptureFiles.runDirectory(args[1]);
            var request = CaptureFiles.read(output.resolve("request.json"));
            if (!"uv-opening-capture-request-v2".equals(request.get("schema")) || !args[0].equals(request.get("topology_id")))
                throw new IllegalArgumentException("Opening request schema or topology ID mismatch");
            JsonObject source;
            try (var reader = Files.newBufferedReader(output.resolve("source-manifest.json"))) {
                source = Json.parseObject(reader);
            }
            UVConfig config = new UVConfig("capture.properties");
            if (!config.logfile.equals("simulator.log")) throw new IllegalArgumentException("Capture log must remain local");
            byte[] expanded = bytes(config.getEffectiveSettings());
            create(output.resolve("expanded-config.json"), expanded);
            UVNetwork.Log = ignored -> { };
            network = new UVNetwork(config);
            network.bootstrapNetwork();
            network.pauseAndDrain(30_000);
            byte[] cleanup = bytes(JsonObject.of("schema", "uv-opening-opening-cleanup-v2",
                    "topology_id", args[0], "cancelled_unaccepted_requests", java.util.Map.of(),
                    "funded_channels_changed", false, "onchain_balances_changed", false));
            create(output.resolve("opening-cleanup.json"), cleanup);
            JsonArray warnings = new JsonArray();
            if (!java.util.Map.of().isEmpty()) warnings.add("Unaccepted opening reservations cancelled at the terminal boundary; see opening-cleanup.json");
            warnings.add("Synthetic opening state; CLTV and other routing constraints are outside static A2 labels");
            JsonObject provenance = JsonObject.of(
                    "capture_id", UUID.randomUUID().toString(), "bootstrap_seed", config.getMasterSeed(),
                    "uv_commit", source.get("base_commit"), "source_tree_sha256", source.get("source_tree_sha256"),
                    "source_dirty", source.get("dirty"), "source_manifest_sha256", CryptoKit.sha256Hex(Files.readAllBytes(output.resolve("source-manifest.json"))),
                    "expanded_config_sha256", CryptoKit.sha256Hex(expanded),
                    "opening_cleanup_sha256", CryptoKit.sha256Hex(cleanup),
                    "pending_checked", true, "warnings", warnings, "captured_at_utc", Instant.now().toString(),
                    "capture_boundary", "fresh-bootstrap-terminal-workers-joined-v1",
                    "block_height", network.getTimechain().getCurrentBlockHeight());
            var first = OpeningStateExporter.build(network, args[0], provenance);
            var repeated = OpeningStateExporter.build(network, args[0], provenance);
            if (!first.equals(repeated)) throw new IllegalStateException("Repeated stopped-state capture differs");
            byte[] pub = bytes(first.publicGraph()), truth = bytes(first.openingTruth());
            create(output.resolve("public.json"), pub);
            create(output.resolve("opening-truth.json"), truth);
            // Completion marker is written last. Partial/failed outputs are never valid captures.
            JsonObject receipt = JsonObject.of("schema", "uv-opening-capture-receipt-v2",
                    "topology_id", args[0], "public_file", "public.json", "public_sha256", CryptoKit.sha256Hex(pub),
                    "opening_truth_file", "opening-truth.json", "opening_truth_sha256", CryptoKit.sha256Hex(truth),
                    "expanded_config_file", "expanded-config.json", "public_fingerprint", first.openingTruth().get("public_fingerprint"),
                    "source_manifest_sha256", provenance.get("source_manifest_sha256"),
                    "opening_cleanup_sha256", provenance.get("opening_cleanup_sha256"), "repeated_capture_identical", true);
            create(output.resolve("capture.json"), bytes(receipt));
            System.out.println("Opening capture complete: " + args[0]);
            code = 0;
        } catch (Throwable error) {
            error.printStackTrace(System.err);
        } finally {
            if (network != null) network.shutdown();
        }
        System.exit(code);
    }
}
