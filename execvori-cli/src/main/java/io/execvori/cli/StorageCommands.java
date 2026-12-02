package io.execvori.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.execvori.control.store.StoreException;
import io.execvori.storage.StorageMaintenance;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Explicit offline operations. Never open the database through the HTTP control client. */
final class StorageCommands {
    private StorageCommands() { }

    static int run(String[] arguments, PrintWriter out, PrintWriter err) {
        if (arguments.length < 2) throw new IllegalArgumentException("Use storage inspect|backup|restore");
        Set<String> allowed = switch (arguments[1]) {
            case "inspect" -> Set.of("--database");
            case "backup" -> Set.of("--database", "--output");
            case "restore" -> Set.of("--backup", "--sha256", "--output");
            default -> throw new IllegalArgumentException("Unknown storage operation");
        };
        Map<String, String> values = new LinkedHashMap<>();
        for (int index = 2; index < arguments.length; index += 2) {
            String key = arguments[index];
            if (!allowed.contains(key) || index + 1 >= arguments.length || arguments[index + 1].isBlank()
                    || values.putIfAbsent(key, arguments[index + 1]) != null) {
                throw new IllegalArgumentException("Storage options must be complete, unique and supported");
            }
        }
        if (!values.keySet().equals(allowed)) {
            throw new IllegalArgumentException("Storage operation requires " + String.join(", ", allowed));
        }
        try {
            Object result = switch (arguments[1]) {
                case "inspect" -> StorageMaintenance.inspect(Path.of(values.get("--database")));
                case "backup" -> StorageMaintenance.backup(Path.of(values.get("--database")), Path.of(values.get("--output")));
                case "restore" -> StorageMaintenance.restore(Path.of(values.get("--backup")),
                        values.get("--sha256"), Path.of(values.get("--output")));
                default -> throw new AssertionError("Validated storage operation");
            };
            out.println(new ObjectMapper().writeValueAsString(result));
            return 0;
        } catch (StoreException refused) {
            err.println("Storage operation did not complete: " + refused.getMessage());
            if (!"inspect".equals(arguments[1])) {
                err.println("An incomplete output or manifest may remain. Inspect the specified destination before choosing a new path.");
            }
            return 1;
        } catch (JsonProcessingException error) {
            err.println("Storage result could not be encoded; inspect the explicit destination before repeating.");
            return 1;
        }
    }
}
