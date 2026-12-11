package com.x0xp.xdolf.update;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Tiny JDK-only helper extracted from the running mod before an update restart.
 * It waits for Minecraft to release the old JAR, swaps the files, then launches
 * the exact Java command that started the client.
 */
public final class UpdateBootstrap {
    private UpdateBootstrap() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected updater state file");
        Path stateFile = Path.of(args[0]).toAbsolutePath().normalize();
        List<String> lines = Files.readAllLines(stateFile, StandardCharsets.UTF_8);
        if (lines.size() < 8) throw new IOException("Incomplete Xdolf updater state");

        int cursor = 0;
        long parentPid = Long.parseLong(lines.get(cursor++));
        Path oldJar = Path.of(decode(lines.get(cursor++))).toAbsolutePath().normalize();
        Path downloadedJar = Path.of(decode(lines.get(cursor++))).toAbsolutePath().normalize();
        Path finalJar = Path.of(decode(lines.get(cursor++))).toAbsolutePath().normalize();
        Path workingDirectory = Path.of(decode(lines.get(cursor++))).toAbsolutePath().normalize();
        String command = decode(lines.get(cursor++));
        int argumentCount = Integer.parseInt(lines.get(cursor++));
        if (lines.size() < cursor + argumentCount)
            throw new IOException("Incomplete Xdolf restart command");

        List<String> restart = new ArrayList<>(argumentCount + 1);
        restart.add(command);
        for (int i = 0; i < argumentCount; i++) restart.add(decode(lines.get(cursor++)));

        waitForParent(parentPid);
        install(oldJar, downloadedJar, finalJar);

        new ProcessBuilder(restart)
            .directory(workingDirectory.toFile())
            .start();

        Files.deleteIfExists(stateFile);
    }

    private static void waitForParent(long pid) throws Exception {
        var process = ProcessHandle.of(pid);
        if (process.isEmpty()) return;
        try {
            process.get().onExit().get(120, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException timeout) {
            throw new IOException("Minecraft did not exit within two minutes", timeout);
        }
        Thread.sleep(450L);
    }

    static void validateJar(Path path) throws IOException {
        try (var jar = new java.util.jar.JarFile(path.toFile())) {
            for (String required : List.of("META-INF/mods.toml", "xdolf.mixins.json",
                    "com/x0xp/xdolf/core/Xdolf.class")) {
                var entry = jar.getJarEntry(required);
                if (entry == null || entry.getSize() <= 0)
                    throw new IOException("Invalid Xdolf archive, missing " + required);
            }
            var entries = jar.entries();
            byte[] buffer = new byte[65536];
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                var crc = new java.util.zip.CRC32();
                long count = 0;
                try (var input = jar.getInputStream(entry)) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        count += read;
                        crc.update(buffer, 0, read);
                    }
                }
                if (count != entry.getSize() || crc.getValue() != entry.getCrc())
                    throw new IOException("Corrupt Xdolf entry " + entry.getName());
            }
        }
    }

    static void install(Path oldJar, Path downloadedJar, Path finalJar) throws Exception {
        validateJar(downloadedJar);
        if (oldJar.equals(finalJar)) {
            Files.move(downloadedJar, finalJar, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return;
        }
        if (Files.exists(finalJar)) throw new java.nio.file.FileAlreadyExistsException(finalJar.toString());
        // All three files live in mods. Fail closed if atomic rename is unsupported.
        Files.move(downloadedJar, finalJar, StandardCopyOption.ATOMIC_MOVE);
        try {
            for (int attempt = 0; ; attempt++) {
                try {
                    Files.deleteIfExists(oldJar);
                    return;
                } catch (IOException locked) {
                    if (attempt >= 79 || !(locked instanceof java.nio.file.FileSystemException)) throw locked;
                    Thread.sleep(250L);
                }
            }
        } catch (Exception failure) {
            try {
                Files.move(finalJar, downloadedJar, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        }
    }

    private static String decode(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }
}
