package capture;

import misc.CryptoKit;
import misc.json.Json;
import misc.json.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public final class CaptureFiles {
    private CaptureFiles() {}

    /** The launcher owns a fresh directory; the JVM operates only in its runtime child. */
    public static Path runDirectory(String argument) throws IOException {
        Path run = Path.of(argument).toAbsolutePath().normalize();
        Path runtime = run.resolve("runtime");
        if (!run.equals(run.toRealPath()) || !runtime.equals(Path.of("").toRealPath())
                || !Files.isRegularFile(run.resolve("request.json"), LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(run.resolve("source-manifest.json"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Invalid capture directory or runtime inputs: " + run);
        }
        return run;
    }

    public static JsonObject read(Path file) throws IOException {
        try (var reader = Files.newBufferedReader(file)) {
            return Json.parseObject(reader);
        }
    }

    public static String hash(Path file) throws IOException {
        return CryptoKit.sha256Hex(Files.readAllBytes(file));
    }

    public static String create(Path file, Object value) throws IOException {
        byte[] bytes = (Json.canonical(value) + "\n").getBytes(StandardCharsets.UTF_8);
        Files.write(file, bytes, StandardOpenOption.CREATE_NEW);
        return CryptoKit.sha256Hex(bytes);
    }

    public static void check(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
