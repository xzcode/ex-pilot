package io.execvori.control.engineering;

import io.execvori.runtime.spi.CancellationToken;
import java.net.URI;

/** Isolated-JVM HTTPS fixture: default trust is configured only in this test process. */
public final class EngineeringHttpsFixture {
    public static void main(String[] arguments) {
        try {
            var profile = new EngineeringCatalog.Http(URI.create(arguments[0]),
                    "{\"source\":\"${sourceCommit}\",\"evidence\":\"${evidenceSha256}\"}",
                    "EX_ENGINEERING_TLS_FIXTURE_TOKEN", false, 8, 4096);
            var response = EngineeringHttp.send(profile, "{\"source\":\"" + "a".repeat(40) + "\",\"evidence\":\"" + "b".repeat(64) + "\"}", CancellationToken.NONE);
            System.out.println("ACCEPTED " + response.status());
            if (response.status() != 202) System.exit(3);
        } catch (RuntimeException refused) {
            System.out.println("REFUSED"); System.exit(2);
        }
    }
}
