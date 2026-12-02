package io.execvori.server;

import io.execvori.control.ProductInformation;
import io.execvori.control.store.ExecutionStore;
import io.execvori.storage.SqliteExecutionStore;
import java.util.Locale;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Local support summary. No provider probes, path disclosure, account state or maintenance actions. */
@RestController
@RequestMapping(value = "/api/v1/system/info", produces = MediaType.APPLICATION_JSON_VALUE)
class SystemInformationController {
    private final SqliteExecutionStore database;

    SystemInformationController(ExecutionStore store) {
        if (!(store instanceof SqliteExecutionStore sqlite)) {
            throw new IllegalArgumentException("System information requires the configured SQLite store");
        }
        database = sqlite;
    }

    @GetMapping
    Information information() {
        ProductInformation product = ProductInformation.current();
        return new Information(product.product(), product.releaseVersion(), product.milestone(),
                product.channel(), product.buildRevision(), Runtime.version().toString(),
                platform(), architecture(), new Database(database.schemaVersion(), "CURRENT", true),
                new Updates("MANUAL", false));
    }

    private static String platform() {
        String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (name.startsWith("windows")) return "Windows";
        if (name.contains("mac")) return "macOS";
        if (name.contains("linux")) return "Linux";
        return "Other";
    }

    private static String architecture() {
        return switch (System.getProperty("os.arch", "").toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64" -> "x86_64";
            case "arm64", "aarch64" -> "aarch64";
            case "x86", "i386", "i686" -> "x86";
            default -> "Other";
        };
    }

    record Information(String product, String version, String milestone, String channel,
                       String buildRevision, String javaVersion, String osName, String osArchitecture,
                       Database database, Updates updates) { }
    record Database(int schemaVersion, String compatibility, boolean automaticUpgradeBackup) { }
    record Updates(String mode, boolean signed) { }
}
