//JAVA 25
//DEPS org.junit.platform:junit-platform-console-standalone:1.14.1

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.console.ConsoleLauncher;

/** Run from the repository root with: jbang tests/ImageCooldownTest.java */
public class ImageCooldownTest {
  private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
  private static final Path BUILD = Path.of("build").toAbsolutePath();

  @TempDir Path work;

  public static void main(String[] args) throws Exception {
    if (args.length > 0 && args[0].equals("fixture")) {
      fixture(args[1], Arrays.copyOfRange(args, 2, args.length));
      return;
    }
    ConsoleLauncher.main(
        new String[] {
          "execute", "--select-class", ImageCooldownTest.class.getName(), "--disable-banner"
        });
  }

  @BeforeEach
  void prepare() throws Exception {
    Files.createDirectories(work.resolve("bin"));
    Files.writeString(
        work.resolve("Dockerfile"),
        """
        FROM --platform=linux/amd64 example:base AS local-stage
        FROM scratch AS result
        COPY --from=local-stage /jdk /jdk
        COPY --from=example:copy /jdk /jdk
        COPY --from=example:${VERSION} /jdk /jdk
        """);
    for (var command : List.of("docker", "date")) {
      var file = work.resolve("bin").resolve(command);
      Files.writeString(
          file,
          """
          #!/bin/sh
          exec "$FIXTURE_JAVA" -cp "$FIXTURE_CLASSPATH" ImageCooldownTest fixture %s "$@"
          """
              .formatted(command));
      assertTrue(file.toFile().setExecutable(true));
    }
    config(172800);
  }

  @ParameterizedTest
  @ValueSource(longs = {172800, 172801, 604800})
  void acceptsImagesAtLeast48HoursOld(long age) throws Exception {
    config(age);
    var result = run();
    assertEquals(0, result.code(), result.output());
  }

  @ParameterizedTest
  @ValueSource(longs = {172799, 0, -3600})
  void rejectsImagesYoungerThan48Hours(long age) throws Exception {
    config(age);
    var result = run();
    assertNotEquals(0, result.code());
    assertTrue(result.output().contains("Try again"), result.output());
  }

  @Test
  void preservesDependencySelection() throws Exception {
    assertEquals(0, run().code());
    assertEquals(
        Set.of("example:base", "example:copy"),
        Set.copyOf(Files.readAllLines(work.resolve("lookups"))));
  }

  @Test
  void preservesAmd64SelectionForMultiPlatformImages() throws Exception {
    Files.writeString(
        work.resolve("config"),
        """
        {"linux/amd64":{"created":"%s"},"linux/arm64":{"created":"%s"}}
        """
            .formatted(NOW.minusSeconds(172800), NOW));
    var result = run();
    assertEquals(0, result.code(), result.output());
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"created\":\"invalid\"}", "not-json", "{\"linux/arm64\":{}}"})
  void rejectsMissingOrInvalidMetadata(String json) throws Exception {
    Files.writeString(work.resolve("config"), json);
    assertNotEquals(0, run().code());
  }

  @Test
  void registryErrorsFailTheCheck() throws Exception {
    Files.createFile(work.resolve("registry-error"));
    assertNotEquals(0, run().code());
  }

  @Test
  void acceptsNamingFlagsUsedByGitLab() throws Exception {
    var result =
        run("--image-name", "registry.ddbuild.io/ci/dd-trace-java", "--tag-prefix", "key-");
    assertEquals(0, result.code(), result.output());
  }

  private void config(long age) throws Exception {
    Files.writeString(work.resolve("config"), "{\"created\":\"" + NOW.minusSeconds(age) + "\"}");
  }

  private record Result(int code, String output) {}

  private Result run(String... args) throws Exception {
    var output = work.resolve(UUID.randomUUID() + ".log");
    var command = new ArrayList<>(List.of("bash", BUILD.toString(), "--check-cooldown"));
    command.addAll(List.of(args));
    var builder =
        new ProcessBuilder(command)
            .directory(work.toFile())
            .redirectErrorStream(true)
            .redirectOutput(output.toFile());
    var env = builder.environment();
    env.put("PATH", work.resolve("bin") + ":" + env.get("PATH"));
    env.put("FIXTURE_ROOT", work.toString());
    env.put("FIXTURE_JAVA", Path.of(System.getProperty("java.home"), "bin/java").toString());
    env.put("FIXTURE_CLASSPATH", System.getProperty("java.class.path"));
    var process = builder.start();
    if (!process.waitFor(Duration.ofSeconds(30))) {
      process.destroyForcibly();
      throw new AssertionError("Cooldown check timed out");
    }
    return new Result(process.exitValue(), Files.readString(output));
  }

  private static void fixture(String command, String[] args) throws Exception {
    var root = Path.of(System.getenv("FIXTURE_ROOT"));
    if (command.equals("date")) {
      System.out.println(
          args.length == 1 ? NOW.getEpochSecond() : Instant.parse(args[1]).getEpochSecond());
    } else {
      assertEquals(
          List.of("buildx", "imagetools", "inspect", "--format", "{{json .Image}}"),
          List.of(args).subList(0, 5));
      Files.writeString(
          root.resolve("lookups"),
          args[args.length - 1] + "\n",
          StandardOpenOption.CREATE,
          StandardOpenOption.APPEND);
      if (Files.exists(root.resolve("registry-error"))) System.exit(1);
      System.out.print(Files.readString(root.resolve("config")));
    }
  }
}
