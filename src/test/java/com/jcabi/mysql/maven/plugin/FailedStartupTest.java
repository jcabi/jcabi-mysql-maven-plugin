/*
 * SPDX-FileCopyrightText: Copyright (c) 2012-2026 Yegor Bugayenko
 * SPDX-License-Identifier: MIT
 */
package com.jcabi.mysql.maven.plugin;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Cleanup after failed startup of {@link Instances}.
 * @since 0.6
 */
@EnabledOnOs({OS.LINUX, OS.MAC})
final class FailedStartupTest {

    @Test
    void destroysTheProcessWhenReadinessIsInterrupted(@TempDir final Path dir) throws Exception {
        final Path target = dir.resolve("target");
        Files.createDirectories(target.resolve("data"));
        final Instances instances = new Instances();
        final Config config = FailedStartupTest.config();
        final Path dist = FailedStartupTest.distribution(dir, false);
        final FutureTask<Void> startup = new FutureTask<>(() -> {
            instances.start(config, dist.toFile(), target.toFile(), false, null);
            return null;
        });
        final Thread worker = new Thread(startup);
        worker.start();
        try {
            final ProcessHandle process = FailedStartupTest.process(target);
            try {
                worker.interrupt();
                final ExecutionException failure = Assertions.assertThrows(
                    ExecutionException.class, () -> startup.get(10L, TimeUnit.SECONDS)
                );
                Assertions.assertInstanceOf(
                    InterruptedException.class, failure.getCause().getCause()
                );
                process.onExit().get(5L, TimeUnit.SECONDS);
            } finally {
                process.destroyForcibly();
            }
        } finally {
            worker.interrupt();
            worker.join(TimeUnit.SECONDS.toMillis(10L));
            instances.stop(config.port());
        }
    }

    @Test
    void destroysTheProcessWhenConfigurationFails(@TempDir final Path dir) throws Exception {
        final Path target = dir.resolve("target");
        final Instances instances = new Instances();
        final Config config = FailedStartupTest.config();
        final Path dist = FailedStartupTest.distribution(dir, true);
        final FutureTask<Void> startup = new FutureTask<>(() -> {
            instances.start(config, dist.toFile(), target.toFile(), true, null);
            return null;
        });
        final Thread worker = new Thread(startup);
        worker.start();
        try {
            final ProcessHandle process = FailedStartupTest.process(target);
            try {
                Files.createFile(dist.resolve("release"));
                final ExecutionException failure = Assertions.assertThrows(
                    ExecutionException.class, () -> startup.get(10L, TimeUnit.SECONDS)
                );
                Assertions.assertInstanceOf(IllegalArgumentException.class, failure.getCause());
                process.onExit().get(5L, TimeUnit.SECONDS);
            } finally {
                process.destroyForcibly();
            }
        } finally {
            Files.writeString(dist.resolve("release"), "");
            worker.interrupt();
            worker.join(TimeUnit.SECONDS.toMillis(10L));
            instances.stop(config.port());
        }
    }

    /**
     * Configuration on a currently unused local port.
     * @return Configuration
     * @throws Exception If a port cannot be reserved
     */
    private static Config config() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return new Config(
                socket.getLocalPort(), "root", "root", "test", Collections.emptyList()
            );
        }
    }

    /**
     * A local executable fixture that can signal readiness.
     * @param dir Temporary directory
     * @param ready Whether the server creates its socket marker
     * @return Fixture distribution
     * @throws Exception If files cannot be prepared
     */
    private static Path distribution(final Path dir, final boolean ready) throws Exception {
        final Path dist = Files.createDirectory(dir.resolve("distribution"));
        final Path bin = Files.createDirectory(dist.resolve("bin"));
        Files.createDirectory(dist.resolve("share"));
        Files.writeString(
            bin.resolve("mysqld"),
            "#!/bin/sh\n"
                + "for arg in \"$@\"; do\n"
                + "  case \"$arg\" in\n"
                + "    --initialize-insecure) exit 0 ;;\n"
                + "    --pid-file=*) pid=${arg#*=} ;;\n"
                + "    --socket=*) socket=${arg#*=} ;;\n"
                + "  esac\n"
                + "done\n"
                + "echo $$ > \"$pid\"\n"
                + (ready ? "touch \"$socket\"\n" : "")
                + "exec sleep 120\n"
        );
        Files.writeString(
            bin.resolve("mysqladmin"),
            "#!/bin/sh\n"
                + "while [ ! -f release ]; do sleep 1; done\n"
                + "exit 2\n"
        );
        return dist;
    }

    /**
     * Wait for the server to publish its process ID.
     * @param target Data directory
     * @return The started process
     * @throws Exception If the process is not started
     */
    private static ProcessHandle process(final Path target) throws Exception {
        final Path pid = target.resolve("mysql.pid");
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L);
        while (System.nanoTime() < until) {
            if (Files.exists(pid)) {
                final String value = Files.readString(pid).trim();
                if (!value.isEmpty()) {
                    return ProcessHandle.of(Long.parseLong(value)).orElseThrow();
                }
            }
            TimeUnit.MILLISECONDS.sleep(25L);
        }
        throw new IllegalStateException("The server did not publish its PID");
    }
}
