package io.execvori.server;

import io.execvori.control.engineering.EngineeringCatalog;
import io.execvori.control.engineering.EngineeringProtocol.Kind;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Operator-owned catalog. HTTP requests select a profile; they never supply commands or secrets. */
@ConfigurationProperties(prefix = "execvori.engineering")
public record EngineeringProperties(@DefaultValue("false") boolean enabled, Map<String, Profile> profiles) {
    public EngineeringProperties {
        profiles = profiles == null ? Map.of() : Map.copyOf(profiles);
    }

    EngineeringCatalog catalog() {
        Map<String, EngineeringCatalog.Profile> configured = new TreeMap<>();
        profiles.forEach((id, profile) -> configured.put(id, profile.configured()));
        return new EngineeringCatalog(enabled, configured);
    }

    public record Profile(String name, Kind kind, List<Command> steps, Git git, Http http) {
        public Profile { steps = steps == null ? List.of() : List.copyOf(steps); }
        EngineeringCatalog.Profile configured() {
            return new EngineeringCatalog.Profile(name, kind, steps.stream().map(Command::configured).toList(),
                    git == null ? null : git.configured(), http == null ? null : http.configured());
        }
    }

    public record Command(String stage, List<String> argv, Set<String> environment,
                          @DefaultValue("300") long timeoutSeconds, @DefaultValue("65536") int maxOutputBytes) {
        public Command {
            argv = argv == null ? List.of() : List.copyOf(argv);
            environment = environment == null ? Set.of() : Set.copyOf(environment);
        }
        EngineeringCatalog.Command configured() {
            return new EngineeringCatalog.Command(stage, argv, environment, timeoutSeconds, maxOutputBytes);
        }
    }

    public record Git(String executable, String message, String remote, String targetRef,
                      @DefaultValue("false") boolean allowLocalRemoteTest,
                      @DefaultValue("120") long timeoutSeconds, @DefaultValue("65536") int maxOutputBytes) {
        EngineeringCatalog.Git configured() {
            return new EngineeringCatalog.Git(executable, message, remote, targetRef,
                    allowLocalRemoteTest, timeoutSeconds, maxOutputBytes);
        }
    }

    public record Http(URI endpoint, String body, String tokenEnvironment,
                       @DefaultValue("false") boolean allowLoopbackHttpTest,
                       @DefaultValue("30") long timeoutSeconds, @DefaultValue("65536") int maxResponseBytes) {
        EngineeringCatalog.Http configured() {
            return new EngineeringCatalog.Http(endpoint, body, tokenEnvironment,
                    allowLoopbackHttpTest, timeoutSeconds, maxResponseBytes);
        }
    }
}
