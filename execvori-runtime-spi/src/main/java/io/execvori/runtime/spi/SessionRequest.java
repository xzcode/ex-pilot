package io.execvori.runtime.spi;

import io.execvori.domain.Project;
import java.util.Objects;

public record SessionRequest(Project project) {
    public SessionRequest {
        Objects.requireNonNull(project, "project");
    }
}
