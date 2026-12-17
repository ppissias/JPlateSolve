/*
 * SpacePixels
 *
 * Copyright (c)2020-2026, Petros Pissias.
 * See the LICENSE file included in this distribution.
 *
 * author: Petros Pissias <petrospis at gmail.com>
 *
 */
package io.github.ppissias.jplatesolve.astap;

import io.github.ppissias.jplatesolve.PlateSolveOperation;
import io.github.ppissias.jplatesolve.PlateSolveOperation.CleanupException;
import io.github.ppissias.jplatesolve.PlateSolveOperation.Phase;
import io.github.ppissias.jplatesolve.PlateSolveResult;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Runs ASTAP and owns its process and output files until solve completion. */
public class ASTAPInterface {
    private static final AtomicInteger WORKERS = new AtomicInteger();
    private static final Set<Path> ACTIVE_STEMS = ConcurrentHashMap.newKeySet();
    /**
     * Downsampling options tried in order while ASTAP finds no solution: automatic selection, then 2×2, 1×1, and 3×3
     * with the default 500 stars. Automatic selection can bin a large frame so coarsely that no solution is found.
     */
    private static final List<List<String>> DOWNSAMPLE_ATTEMPTS = List.of(
            List.of("-z", "0"), List.of("-z", "2"), List.of("-z", "1"), List.of("-z", "3", "-s", "500"));

    /** Starts the prepared production command; the solve retains ownership of the returned process. */
    @FunctionalInterface
    interface ProcessLauncher {
        /** Launches a configured process, with its source path kept as one argument. */
        Process start(ProcessBuilder builder) throws IOException;
    }

    /** Starts a whole-sky, automatic-scale solve from a fixed origin, without generating an annotated JPEG. */
    public static PlateSolveOperation startSolve(File executable, String image, Duration timeout,
                                                 Consumer<PlateSolveOperation.Progress> progress) {
        return startSolve(executable, image, timeout, progress, ProcessBuilder::start);
    }

    static PlateSolveOperation startSolve(File executable, String image, Duration timeout,
                                          Consumer<PlateSolveOperation.Progress> progress, ProcessLauncher launcher) {
        return startSolve(executable, image, timeout, progress, null, launcher);
    }

    /** Starts a fresh constrained solve when hints are supplied; null retains whole-sky automatic-scale behavior. */
    public static PlateSolveOperation startSolve(File executable, String image, Duration timeout,
            Consumer<PlateSolveOperation.Progress> progress, io.github.ppissias.jplatesolve.SolveHints hints) {
        return startSolve(executable, image, timeout, progress, hints, ProcessBuilder::start);
    }

    /** Uses the same process ownership and deadline for blind and hinted commands. */
    static PlateSolveOperation startSolve(File executable, String image, Duration timeout,
            Consumer<PlateSolveOperation.Progress> progress, io.github.ppissias.jplatesolve.SolveHints hints,
            ProcessLauncher launcher) {
        Duration budget = timeout == null || timeout.isNegative() || timeout.isZero()
                ? ASTAPSolveResultsReader.DEFAULT_RESULT_TIMEOUT : timeout;
        return PlateSolveOperation.start(budget, progress, action -> {
            Thread thread = new Thread(action, "jplatesolve-astap-" + WORKERS.incrementAndGet());
            thread.setDaemon(true);
            thread.start();
        }, context -> {
            context.report(Phase.PREPARING, "Preparing ASTAP outputs");
            Path source = Path.of(image).toAbsolutePath();
            Path canonicalSource = source.getParent().toRealPath().resolve(source.getFileName());
            Path stem = ASTAPSolveResultsReader.sidecarPath(canonicalSource.toString(), ".ini");
            if (canonicalSource.equals(stem) || canonicalSource.equals(ASTAPSolveResultsReader.sidecarPath(canonicalSource.toString(), ".wcs"))) {
                throw new IOException("ASTAP sidecars would overwrite the input: " + canonicalSource);
            }
            if (!ACTIVE_STEMS.add(stem)) throw new IOException("An ASTAP solve already owns output stem: " + stem);
            SolveFiles files = new SolveFiles(canonicalSource.toString(), stem);
            List<LocalProcess> processes = new ArrayList<>();
            context.onCleanup(outcome -> files.finish(outcome, processes));
            files.prepare();
            PlateSolveResult result = null;
            for (int attempt = 0; attempt < DOWNSAMPLE_ATTEMPTS.size(); attempt++) {
                List<String> downsample = DOWNSAMPLE_ATTEMPTS.get(attempt);
                if (attempt > 0) {
                    // No solution with the earlier choice: remove its result files so the next attempt starts clean.
                    Files.deleteIfExists(ASTAPSolveResultsReader.sidecarPath(canonicalSource.toString(), ".ini"));
                    Files.deleteIfExists(ASTAPSolveResultsReader.sidecarPath(canonicalSource.toString(), ".wcs"));
                }
                LocalProcess process = new LocalProcess();
                processes.add(process);
                context.onCleanup(outcome -> process.close());
                context.report(Phase.LAUNCHING, attempt == 0 ? "Starting ASTAP"
                        : "Starting ASTAP again (no solution with earlier downsampling; " + String.join(" ", downsample) + ")");
                List<String> command = new ArrayList<>(List.of(executable.getAbsolutePath(), "-f", source.toString(),
                        "-ra", hints == null ? "0" : Double.toString(hints.raDegrees() / 15),
                        "-spd", hints == null ? "90" : Double.toString(hints.decDegrees() + 90),
                        "-r", hints == null ? "180" : Double.toString(hints.radiusDegrees())));
                command.addAll(downsample);
                command.addAll(List.of("-fov", hints == null ? "0" : Double.toString(hints.imageHeightDegrees()), "-wcs"));
                process.process = launcher.start(new ProcessBuilder(command)
                        .directory(executable.getAbsoluteFile().getParentFile()).redirectErrorStream(true));
                process.startDrainer();
                context.report(Phase.SOLVING, "ASTAP is solving");
                while (!process.process.waitFor(Math.min(100, Math.max(1, context.remaining().toMillis())), TimeUnit.MILLISECONDS)) {
                    process.observeChildren();
                    context.checkCancelled();
                }
                context.report(Phase.READING_RESULT, "Reading ASTAP result");
                if (!Files.isRegularFile(ASTAPSolveResultsReader.sidecarPath(image, ".ini"))) {
                    throw new IOException("ASTAP exited with code " + process.process.exitValue()
                            + " without a result file. " + process.diagnostics());
                }
                result = new ASTAPSolveResultsReader(image, context.remaining()).getSolveResult();
                context.checkCancelled();
                if (result.isSuccess() && !Files.isRegularFile(ASTAPSolveResultsReader.sidecarPath(image, ".wcs"))) {
                    throw new IOException("ASTAP reported success without producing a WCS file.");
                }
                if (result.isSuccess()) return result;
            }
            return result;
        });
    }

    private static final class SolveFiles {
        private final Path stem;
        private final List<Path> outputs;
        private final List<Path> saved = new ArrayList<>();
        private Path backup;
        private boolean prepared;

        private SolveFiles(String image, Path stem) {
            this.stem = stem;
            this.outputs = List.of(ASTAPSolveResultsReader.sidecarPath(image, ".ini"),
                    ASTAPSolveResultsReader.sidecarPath(image, ".wcs"));
        }

        private void prepare() throws IOException {
            backup = Files.createTempDirectory(stem.getParent(), ".jplatesolve-astap-");
            for (Path output : outputs) {
                if (Files.exists(output, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    if (Files.isSymbolicLink(output) || !Files.isRegularFile(output)) {
                        throw new IOException("ASTAP output is not an ordinary file: " + output);
                    }
                    Files.move(output, backup.resolve(output.getFileName()));
                    saved.add(output);
                }
            }
            prepared = true;
        }

        private void finish(PlateSolveOperation.Outcome outcome, List<LocalProcess> processes) throws IOException {
            if (processes.stream().anyMatch(process -> !process.stopped())) {
                throw new CleanupException("ASTAP is still alive; output backups retained at " + backup);
            }
            try {
                if (outcome.status() != PlateSolveOperation.Status.SUCCEEDED) {
                    if (prepared) for (Path output : outputs) Files.deleteIfExists(output);
                    for (Path output : saved) Files.move(backup.resolve(output.getFileName()), output);
                } else {
                    for (Path output : saved) Files.deleteIfExists(backup.resolve(output.getFileName()));
                }
                if (backup != null) Files.deleteIfExists(backup);
            } catch (IOException failure) {
                throw new CleanupException("Cannot finalize ASTAP outputs; recovery files are at " + backup, failure);
            } finally {
                ACTIVE_STEMS.remove(stem);
            }
        }
    }

    private static final class LocalProcess {
        private Process process;
        private Thread drainer;
        private final Set<ProcessHandle> children = new LinkedHashSet<>();
        private String tail = "";

        private void startDrainer() {
            drainer = new Thread(() -> {
                try (InputStream input = process.getInputStream()) {
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        synchronized (this) {
                            tail += new String(buffer, 0, count, StandardCharsets.UTF_8);
                            if (tail.length() > 16384) tail = tail.substring(tail.length() - 16384);
                        }
                    }
                } catch (IOException ignored) {
                }
            }, "jplatesolve-astap-output-" + WORKERS.incrementAndGet());
            drainer.setDaemon(true);
            drainer.start();
        }

        private synchronized String diagnostics() { return tail; }

        private void observeChildren() {
            process.descendants().forEach(children::add);
        }

        private boolean stopped() {
            return (process == null || !process.isAlive()) && children.stream().noneMatch(ProcessHandle::isAlive);
        }

        private void close() throws Exception {
            if (process == null) return;
            observeChildren();
            if (!stopped()) {
                children.forEach(ProcessHandle::destroy);
                if (process.isAlive()) process.destroy();
                long grace = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(250);
                while (!stopped() && System.nanoTime() < grace) Thread.sleep(10);
                children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                if (process.isAlive()) process.destroyForcibly();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (!stopped() && System.nanoTime() < deadline) Thread.sleep(10);
            }
            process.getOutputStream().close();
            process.getInputStream().close();
            process.getErrorStream().close();
            if (drainer != null) drainer.join(1000);
            if (!stopped() || drainer != null && drainer.isAlive()) {
                throw new CleanupException("Cannot confirm ASTAP process and output reader termination.");
            }
        }
    }
}
