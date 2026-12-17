//JAVA 25
//DEPS org.junit.platform:junit-platform-console-standalone:1.14.1

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.console.ConsoleLauncher;

/** Run from the repository root with: jbang tests/BuildScriptTest.java */
public class BuildScriptTest {
  private static final Path BUILD = Path.of("build").toAbsolutePath();
  private static final String DEFAULT_IMAGE = "ghcr.io/datadog/dd-trace-java-docker-build";
  private static final String CI_IMAGE = "registry.ddbuild.io/ci/dd-trace-java";
  private static final String PREFIX = "a".repeat(64) + "-";
  private static final List<String> VARIANTS =
      List.of(
          "base",
          "latest",
          "8",
          "11",
          "17",
          "21",
          "25",
          "28",
          "tip",
          "7",
          "zulu8",
          "zulu11",
          "oracle8",
          "ibm8",
          "semeru8",
          "semeru11",
          "semeru17",
          "graalvm17",
          "graalvm21",
          "graalvm25");

  @TempDir Path work;

  public static void main(String[] args) throws Exception {
    if (args.length > 0 && args[0].equals("fixture")) {
      fixture(args[1], Arrays.copyOfRange(args, 2, args.length));
      return;
    }
    ConsoleLauncher.main(
        new String[] {
          "execute", "--select-class", BuildScriptTest.class.getName(), "--disable-banner"
        });
  }

  @BeforeEach
  void prepare() throws Exception {
    Files.createDirectories(work.resolve("bin"));
    for (var command : List.of("docker", "git")) {
      executable(
          work.resolve("bin").resolve(command),
          """
          #!/bin/sh
          exec "$FIXTURE_JAVA" -cp "$FIXTURE_CLASSPATH" BuildScriptTest fixture %s "$@"
          """
              .formatted(command));
    }
    for (var command : List.of("lsb_release", "datadog-ci", "vault")) {
      executable(work.resolve("bin").resolve(command), "#!/bin/sh\nprintf 'fixture\\n'\n");
    }
    Files.createDirectories(work.resolve("jdk/bin"));
    executable(work.resolve("jdk/bin/java"), "#!/bin/sh\nprintf 'JDK_CHECK\\n'\n");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "inherited-"})
  void ignoresInheritedNamingVariables(String value) throws Exception {
    var inherited = Map.of("IMAGE_NAME", value, "TAG_PREFIX", value, "GITHUB_REF_NAME", "42/Merge");
    var build = run(inherited, false);
    assertEquals(0, build.code(), build.output());
    assertTrue(calls().contains("--tag\t" + DEFAULT_IMAGE + ":42_merge-base"), calls());

    var tag = run(inherited, false, "--tag");
    assertEquals(0, tag.code(), tag.output());
    assertEquals(VARIANTS.size(), callLines().size());
    for (var variant : VARIANTS) {
      assertTrue(calls().contains("--tag\t" + DEFAULT_IMAGE + ":ci-" + variant), calls());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"linux/amd64", "linux/arm64"})
  void preservesCommandsAndImageNamesUsedByGitLab(String platform) throws Exception {
    var env =
        Map.of("PLATFORM", platform, "GITHUB_OUTPUT", work.resolve("github-output").toString());
    var expected =
        VARIANTS.stream()
            .filter(v -> platform.equals("linux/amd64") || !List.of("7", "ibm8").contains(v))
            .toList();

    var listed = ci(env, "--list-variants");
    assertEquals(0, listed.code(), listed.output());
    assertEquals(VARIANTS, listed.output().lines().toList());

    var build = ci(env);
    assertEquals(0, build.code(), build.output());
    assertTrue(calls().contains("--tag\t" + CI_IMAGE + ":" + PREFIX + "base"), calls());
    assertEquals(
        "LATEST_IMAGE_TAG=" + CI_IMAGE + ":" + PREFIX + "latest\n",
        Files.readString(work.resolve("github-output")));

    var test = ci(env, "--test");
    assertEquals(0, test.code(), test.output());
    assertEquals(
        expected.stream()
            .map(v -> "run\t" + CI_IMAGE + ":" + PREFIX + v + "\t--inner-test\t" + v)
            .toList(),
        callLines());
    assertEquals(
        16 + (expected.size() - 2) * 10, test.output().lines().filter("JDK_CHECK"::equals).count());

    var describe = ci(env, "--describe");
    assertEquals(0, describe.code(), describe.output());
    assertTrue(describe.output().contains("# Contents"), describe.output());
    assertEquals(
        List.of("run\t" + CI_IMAGE + ":" + PREFIX + "latest\t--inner-describe"), callLines());

    var push = ci(env, "--push");
    assertEquals(0, push.code(), push.output());
    assertTrue(
        calls()
            .contains(
                "type=image,name="
                    + CI_IMAGE
                    + ",push-by-digest=true,name-canonical=true,push=true"),
        calls());
    var arch = platform.substring("linux/".length());
    try (var files = Files.list(work.resolve("digests"))) {
      assertEquals(
          expected.stream().map(v -> arch + "-" + v + ".json").sorted().toList(),
          files.map(p -> p.getFileName().toString()).sorted().toList());
    }

    writeDigests();
    var merge = ci(env, "--merge");
    assertEquals(0, merge.code(), merge.output());
    assertEquals(VARIANTS.size(), callLines().size());
    for (var variant : VARIANTS) {
      var refs = CI_IMAGE + "@sha256:" + "a".repeat(64);
      if (!List.of("7", "ibm8").contains(variant))
        refs += "\t" + CI_IMAGE + "@sha256:" + "b".repeat(64);
      assertTrue(
          callLines()
              .contains(
                  "buildx\timagetools\tcreate\t--tag\t"
                      + CI_IMAGE
                      + ":"
                      + PREFIX
                      + variant
                      + "\t"
                      + refs),
          calls());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"--image-name", "--tag-prefix"})
  void rejectsExplicitlyEmptyNamingOptions(String option) throws Exception {
    for (var args : List.of(new String[] {option, ""}, new String[] {option + "="})) {
      var result = run(Map.of(), false, args);
      assertNotEquals(0, result.code(), result.output());
      assertTrue(result.output().contains(option + " must not be empty"), result.output());
      assertEquals("", calls());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "key-"})
  void rejectsTagWithAnExplicitPrefix(String prefix) throws Exception {
    var result = run(Map.of(), false, "--tag", "--tag-prefix", prefix);
    assertNotEquals(0, result.code(), result.output());
    assertTrue(result.output().contains("--tag-prefix"), result.output());
    assertEquals("", calls());
  }

  @ParameterizedTest
  @ValueSource(strings = {"missing", "malformed"})
  void validatesEveryDigestBeforePublishing(String failure) throws Exception {
    writeDigests();
    var last = work.resolve("digests/arm64-graalvm25.json");
    if (failure.equals("missing")) Files.delete(last);
    else Files.writeString(last, "{\"containerimage.digest\":\"invalid\"}");
    var result = ci(Map.of(), "--merge");
    assertNotEquals(0, result.code(), result.output());
    assertTrue(result.output().contains(last.toString()), result.output());
    assertEquals("", calls());
  }

  @ParameterizedTest
  @ValueSource(strings = {"--test", "--describe"})
  void failsExplicitlyWhenTheOuterScriptHasNoFilename(String command) throws Exception {
    var result = run(Map.of(), true, command);
    assertNotEquals(0, result.code(), result.output());
    assertTrue(result.output().contains("Cannot read the build script"), result.output());
    assertEquals("", calls());
  }

  private Result ci(Map<String, String> env, String... args) throws Exception {
    var flags = new ArrayList<>(List.of("--image-name", CI_IMAGE, "--tag-prefix", PREFIX));
    flags.addAll(List.of(args));
    return run(env, false, flags.toArray(String[]::new));
  }

  private Result run(Map<String, String> overrides, boolean fromStdin, String... args)
      throws Exception {
    Files.writeString(work.resolve("calls"), "");
    var command = new ArrayList<>(List.of("bash", fromStdin ? "-s" : BUILD.toString()));
    if (fromStdin) command.add("--");
    command.addAll(List.of(args));
    var log = work.resolve(UUID.randomUUID() + ".log");
    var builder =
        new ProcessBuilder(command)
            .directory(work.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile());
    var env = builder.environment();
    for (var name : List.of("IMAGE_NAME", "TAG_PREFIX", "GITHUB_OUTPUT", "BASH_ENV", "ENV"))
      env.remove(name);
    env.put("PATH", work.resolve("bin") + ":" + env.get("PATH"));
    env.put("GITHUB_REF_NAME", "master");
    env.put("PLATFORM", "linux/amd64");
    env.put("DIGESTS_DIR", work.resolve("digests").toString());
    env.put("FIXTURE_ROOT", work.toString());
    env.put("FIXTURE_JAVA", Path.of(System.getProperty("java.home"), "bin/java").toString());
    env.put("FIXTURE_CLASSPATH", System.getProperty("java.class.path"));
    env.put("JAVA_HOME", work.resolve("jdk").toString());
    env.put("JAVA_27_HOME", work.resolve("jdk").toString());
    for (var variant : VARIANTS) {
      env.put("JAVA_" + variant + "_HOME", work.resolve("jdk").toString());
      env.put("JAVA_" + variant.toUpperCase(Locale.ROOT) + "_HOME", work.resolve("jdk").toString());
    }
    env.putAll(overrides);
    var process = builder.start();
    try (var input = process.getOutputStream()) {
      if (fromStdin) input.write(Files.readAllBytes(BUILD));
    }
    if (!process.waitFor(Duration.ofSeconds(30))) {
      process.destroyForcibly();
      throw new AssertionError("Build command timed out: " + command);
    }
    return new Result(process.exitValue(), Files.readString(log));
  }

  private String calls() throws Exception {
    return Files.readString(work.resolve("calls"));
  }

  private List<String> callLines() throws Exception {
    return Files.readAllLines(work.resolve("calls"));
  }

  private void writeDigests() throws Exception {
    Files.createDirectories(work.resolve("digests"));
    for (var variant : VARIANTS) {
      for (var arch : List.of("amd64", "arm64")) {
        if (arch.equals("arm64") && List.of("7", "ibm8").contains(variant)) continue;
        Files.writeString(
            work.resolve("digests/" + arch + "-" + variant + ".json"), metadata(arch));
      }
    }
  }

  private static void executable(Path path, String content) throws Exception {
    Files.writeString(path, content);
    assertTrue(path.toFile().setExecutable(true));
  }

  private static String metadata(String arch) {
    return "{\"containerimage.digest\":\"sha256:"
        + (arch.equals("amd64") ? "a" : "b").repeat(64)
        + "\"}";
  }

  private record Result(int code, String output) {}

  private static void fixture(String command, String[] args) throws Exception {
    var root = Path.of(System.getenv("FIXTURE_ROOT"));
    var arguments = List.of(args);
    if (command.equals("git")) {
      System.out.println(args[0].equals("branch") ? "feature/test" : "a".repeat(40));
    } else if (args[0].equals("inspect")) {
      System.out.println("[{\"RootFS\":{\"Layers\":[\"sha256:shared\"]}}]");
    } else if (args[0].equals("--version") || args[0].equals("compose")) {
      System.out.println("Docker fixture");
    } else if (args[0].equals("run")) {
      assertFalse(arguments.contains("--interactive"), arguments.toString());
      assertFalse(arguments.contains("--volume"), arguments.toString());
      int bash = arguments.indexOf("bash");
      assertTrue(bash > 0, arguments.toString());
      assertEquals("-c", args[bash + 1]);
      assertEquals("build", args[bash + 3]);
      record(
          root,
          "run\t"
              + args[bash - 1]
              + "\t"
              + String.join("\t", arguments.subList(bash + 4, args.length)));
      var process = new ProcessBuilder(arguments.subList(bash, args.length)).inheritIO().start();
      System.exit(process.waitFor());
    } else {
      record(root, String.join("\t", args));
      int meta = arguments.indexOf("--metadata-file");
      if (meta >= 0) {
        var path = Path.of(args[meta + 1]);
        Files.writeString(
            path, metadata(path.getFileName().toString().startsWith("amd64-") ? "amd64" : "arm64"));
      }
    }
  }

  private static void record(Path root, String call) throws Exception {
    Files.writeString(root.resolve("calls"), call + "\n", StandardOpenOption.APPEND);
  }
}
