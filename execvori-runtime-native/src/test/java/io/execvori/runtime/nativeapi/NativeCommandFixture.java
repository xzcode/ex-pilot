package io.execvori.runtime.nativeapi;

import java.nio.file.Files;
import java.nio.file.Path;

/** A controlled local child. It has no network/model behavior and never reads caller credentials. */
public final class NativeCommandFixture {
    public static void main(String[] arguments) throws Exception {
        switch (arguments[0]) {
            case "normal" -> {
                Files.writeString(Path.of("command-result.txt"), "configured-only\n");
                System.out.println("verified-command-output");
                System.out.println("environment=" + String.join(",", System.getenv().keySet().stream().sorted().toList()));
            }
            case "wait" -> { System.out.println("waiting"); System.out.flush(); Thread.sleep(60000); }
            case "fail" -> { System.out.println("controlled-failure"); System.exit(7); }
            case "flood" -> { System.out.print("x".repeat(200000)); }
            case "child" -> {
                Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp", System.getProperty("java.class.path"), NativeCommandFixture.class.getName(), "wait")
                        .inheritIO().start();
                Files.writeString(Path.of("child.pid.pending"), Long.toString(child.pid()));
                Files.move(Path.of("child.pid.pending"), Path.of("child.pid"), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                Thread.sleep(60000);
            }
            default -> throw new IllegalArgumentException("Unknown synthetic scenario");
        }
    }
}
