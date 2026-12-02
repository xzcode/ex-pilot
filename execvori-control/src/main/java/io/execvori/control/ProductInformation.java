package io.execvori.control;

import java.io.IOException;
import java.util.Properties;

/** Build-owned metadata only; no environment, provider discovery or filesystem inspection. */
public record ProductInformation(String product, String version, String releaseVersion,
                                 String milestone, String channel, String buildRevision) {
    private static final ProductInformation CURRENT = load();

    public static ProductInformation current() {
        return CURRENT;
    }

    private static ProductInformation load() {
        Properties properties = new Properties();
        try (var input = ProductInformation.class.getResourceAsStream("product.properties")) {
            if (input == null) throw new IllegalStateException("Product build metadata is missing");
            properties.load(input);
        } catch (IOException error) {
            throw new IllegalStateException("Product build metadata cannot be read", error);
        }
        String version = properties.getProperty("version", "");
        String revision = properties.getProperty("buildRevision", "");
        String milestone = properties.getProperty("milestone", "");
        String channel = properties.getProperty("channel", "");
        if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:-SNAPSHOT)?")
                || !("unknown".equals(revision) || revision.matches("[0-9a-f]{40}"))
                || !milestone.matches("M[0-9]+") || !"DEVELOPMENT".equals(channel)) {
            throw new IllegalStateException("Product build metadata is invalid");
        }
        return new ProductInformation("Execvori EX", version, version.replace("-SNAPSHOT", ""),
                milestone, channel, revision);
    }
}
