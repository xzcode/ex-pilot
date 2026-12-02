package io.execvori.control.engineering;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Actual local child processes with controlled effects; never a provider or external service. */
public final class EngineeringCommandFixture {
    public static void main(String[] arguments) throws Exception {
        switch (arguments[0]) {
            case "write" -> {
                Files.writeString(Path.of(arguments[1]), arguments[2] + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                System.out.println("actual-stage=" + arguments[2]);
            }
            case "fail" -> { System.out.println("controlled-failure"); System.exit(7); }
            case "wait" -> { System.out.println("waiting"); System.out.flush(); Thread.sleep(60000); }
            case "flood" -> { System.out.print("x".repeat(200000)); }
            case "child" -> {
                String executable = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
                Process child = new ProcessBuilder(executable, "-cp", System.getProperty("java.class.path"),
                        EngineeringCommandFixture.class.getName(), "wait").inheritIO().start();
                Path pid = Path.of(arguments[1]), pending = pid.resolveSibling(pid.getFileName() + ".pending");
                Files.writeString(pending, Long.toString(child.pid()));
                try { Files.move(pending, pid, java.nio.file.StandardCopyOption.ATOMIC_MOVE); }
                catch (java.nio.file.AtomicMoveNotSupportedException unsupported) { Files.move(pending, pid); }
                // A separate readiness marker also protects the supported non-atomic-move fallback.
                Files.createFile(pid.resolveSibling(pid.getFileName() + ".ready"));
                Thread.sleep(60000);
            }
            default -> throw new IllegalArgumentException("Unknown controlled fixture mode");
        }
    }
}
