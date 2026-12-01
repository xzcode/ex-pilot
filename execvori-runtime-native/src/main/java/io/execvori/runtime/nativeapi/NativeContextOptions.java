package io.execvori.runtime.nativeapi;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Operator-selected repository sources. A skill pin grants no tool or process authority. */
public record NativeContextOptions(boolean repositoryInstructions, Map<String, SkillPin> skills,
                                   int maxInstructionFiles, int maxSourceBytes, int maxTotalBytes,
                                   int maxDirectories, int maxEntries) {
    public NativeContextOptions {
        if (maxInstructionFiles < 1 || maxInstructionFiles > 128
                || maxSourceBytes < 1 || maxSourceBytes > 65_536
                || maxTotalBytes < maxSourceBytes || maxTotalBytes > 1_048_576
                || maxDirectories < 1 || maxDirectories > 16_384
                || maxEntries < 1 || maxEntries > 131_072) {
            throw new IllegalArgumentException("Repository context limits exceed the supported bounds");
        }
        TreeMap<String, SkillPin> copied = new TreeMap<>();
        if (skills != null) skills.forEach((name, pin) -> {
            if (!validSkillName(name)) throw new IllegalArgumentException("Invalid selected skill name");
            copied.put(name, Objects.requireNonNull(pin, "skill pin"));
        });
        if (copied.size() > 16) throw new IllegalArgumentException("At most 16 pinned skills may be selected");
        skills = Collections.unmodifiableMap(copied);
    }

    /** Both repository instruction loading and skill selection require explicit operator opt-in. */
    public static NativeContextOptions defaults() {
        return new NativeContextOptions(false, Map.of(), 32, 16_384, 65_536, 1024, 32_768);
    }

    public static NativeContextOptions disabled() { return defaults(); }

    public boolean enabled() { return repositoryInstructions || !skills.isEmpty(); }

    static boolean validSkillName(String value) {
        return value != null && value.length() <= 64 && value.matches("[a-z0-9]+(?:-[a-z0-9]+)*");
    }

    public record SkillPin(String version, String sha256) {
        public SkillPin {
            if (version == null || !version.matches("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}")
                    || sha256 == null || !sha256.matches("[a-f0-9]{64}")) {
                throw new IllegalArgumentException("A selected skill requires an exact version and lower-case SHA-256 pin");
            }
        }
    }
}
