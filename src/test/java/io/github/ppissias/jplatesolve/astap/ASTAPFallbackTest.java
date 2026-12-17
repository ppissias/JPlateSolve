package io.github.ppissias.jplatesolve.astap;

import io.github.ppissias.jplatesolve.PlateSolveOperation;
import io.github.ppissias.jplatesolve.SolveHints;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** When automatic downsampling finds no solution the ASTAP command is retried with fixed downsampling factors. */
public class ASTAPFallbackTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private Path image(String filename) throws Exception {
        return Files.writeString(folder.getRoot().toPath().resolve(filename), "input");
    }

    private static String downsample(List<String> command) {
        return command.get(command.indexOf("-z") + 1);
    }

    /**
     * Runs the production ASTAP operation against the fixture, which solves only when ASTAP is given the z value
     * named by {@code mode} ({@code solve-only-z-<z>}), always rejects ({@code reject}) or always succeeds ({@code success}).
     */
    private List<List<String>> start(Path image, String mode, SolveHints hints, AtomicReference<PlateSolveOperation.Outcome> outcome)
            throws Exception {
        String classes = Path.of(AstapProcessFixture.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        List<List<String>> commands = Collections.synchronizedList(new ArrayList<>());
        var operation = ASTAPInterface.startSolve(new File("unused"), image.toString(), Duration.ofSeconds(10), null, hints, builder -> {
            List<String> command = List.copyOf(builder.command());
            commands.add(command);
            String source = command.get(command.indexOf("-f") + 1);
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            return new ProcessBuilder(java, "-cp", classes, AstapProcessFixture.class.getName(), source, mode, downsample(command))
                    .redirectErrorStream(true).start();
        });
        outcome.set(operation.completion().toCompletableFuture().get(10, TimeUnit.SECONDS));
        return List.copyOf(commands);
    }

    /** A solve with automatic downsampling succeeds on the first attempt and never runs another. */
    @Test public void automaticDownsamplingSuccessDoesNotRetry() throws Exception {
        var outcome = new AtomicReference<PlateSolveOperation.Outcome>();
        List<List<String>> commands = start(image("auto.fit"), "success", null, outcome);
        assertEquals(PlateSolveOperation.Status.SUCCEEDED, outcome.get().status());
        assertEquals(1, commands.size());
        assertEquals("0", downsample(commands.get(0)));
    }

    /** A rejection with automatic downsampling is retried at 2×2, which solves and leaves fresh outputs. */
    @Test public void rejectionWithAutomaticDownsamplingFallsBackToTwoByTwo() throws Exception {
        Path image = image("fallback2.fit");
        var outcome = new AtomicReference<PlateSolveOperation.Outcome>();
        List<List<String>> commands = start(image, "solve-only-z-2", null, outcome);
        assertEquals(String.valueOf(outcome.get().cause()), PlateSolveOperation.Status.SUCCEEDED, outcome.get().status());
        assertEquals(List.of("0", "2"), commands.stream().map(ASTAPFallbackTest::downsample).toList());
        assertEquals("new-wcs", Files.readString(folder.getRoot().toPath().resolve("fallback2.wcs")));
        assertTrue(Files.readString(folder.getRoot().toPath().resolve("fallback2.ini")).contains("PLTSOLVD=T"));
    }

    /** The fallback continues to 1×1 and then 3×3 with 500 stars, keeping the hints and stopping at the first solve. */
    @Test public void fallbackReachesOneToOneAndThreeByThreeWith500Stars() throws Exception {
        var oneToOne = new AtomicReference<PlateSolveOperation.Outcome>();
        List<List<String>> first = start(image("fallback1.fit"), "solve-only-z-1", null, oneToOne);
        assertEquals(PlateSolveOperation.Status.SUCCEEDED, oneToOne.get().status());
        assertEquals(List.of("0", "2", "1"), first.stream().map(ASTAPFallbackTest::downsample).toList());

        var threeByThree = new AtomicReference<PlateSolveOperation.Outcome>();
        List<List<String>> second = start(image("fallback3.fit"), "solve-only-z-3", null, threeByThree);
        assertEquals(PlateSolveOperation.Status.SUCCEEDED, threeByThree.get().status());
        assertEquals(List.of("0", "2", "1", "3"), second.stream().map(ASTAPFallbackTest::downsample).toList());
        List<String> last = second.get(3);
        assertEquals(List.of("-z", "3", "-s", "500"), last.subList(last.indexOf("-z"), last.indexOf("-s") + 2));
        assertTrue(Files.exists(folder.getRoot().toPath().resolve("fallback3.wcs")));
    }

    /** Hints are passed unchanged to every attempt of the fallback. */
    @Test public void hintsAreKeptOnFallbackAttempts() throws Exception {
        var outcome = new AtomicReference<PlateSolveOperation.Outcome>();
        List<List<String>> commands = start(image("hinted-fallback.fit"), "solve-only-z-2",
                new SolveHints(120, -20, 0.5, 1.2, 0.3), outcome);
        assertEquals(PlateSolveOperation.Status.SUCCEEDED, outcome.get().status());
        assertEquals(2, commands.size());
        for (List<String> command : commands) {
            assertEquals("8.0", command.get(command.indexOf("-ra") + 1));
            assertEquals("70.0", command.get(command.indexOf("-spd") + 1));
            assertEquals("0.5", command.get(command.indexOf("-r") + 1));
            assertEquals("0.3", command.get(command.indexOf("-fov") + 1));
        }
        assertEquals("2", downsample(commands.get(1)));
    }

    /** When every downsampling choice is rejected the last rejection is returned and earlier outputs are restored. */
    @Test public void allAttemptsRejectedReturnTheLastRejectionAndRestoreEarlierOutputs() throws Exception {
        Path image = image("allreject.fit");
        Path ini = folder.getRoot().toPath().resolve("allreject.ini");
        Path wcs = folder.getRoot().toPath().resolve("allreject.wcs");
        Files.writeString(ini, "old-ini");
        Files.writeString(wcs, "old-wcs");
        var outcome = new AtomicReference<PlateSolveOperation.Outcome>();
        List<List<String>> commands = start(image, "reject", null, outcome);
        assertEquals(PlateSolveOperation.Status.REJECTED, outcome.get().status());
        assertEquals("No solution", outcome.get().result().getFailureReason());
        assertEquals(List.of("0", "2", "1", "3"), commands.stream().map(ASTAPFallbackTest::downsample).toList());
        List<String> last = commands.get(3);
        assertEquals("500", last.get(last.indexOf("-s") + 1));
        assertEquals("old-ini", Files.readString(ini));
        assertEquals("old-wcs", Files.readString(wcs));
    }
}
