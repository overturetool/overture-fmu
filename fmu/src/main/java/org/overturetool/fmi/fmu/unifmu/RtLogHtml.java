package org.overturetool.fmi.fmu.unifmu;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

public final class RtLogHtml {
    private static final String TEMPLATE = "/rt-log-viewer.html";
    private static final String DATA_MARKER = "__VDM_RT_LOG_BASE64__";

    private RtLogHtml() {
    }

    public static Path generate(Path log) throws IOException {
        String template;
        try (var input = RtLogHtml.class.getResourceAsStream(TEMPLATE)) {
            if (input == null) {
                throw new IOException("Bundled RT log viewer is missing: " + TEMPLATE);
            }
            template = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (!template.contains(DATA_MARKER)) {
            throw new IOException("Bundled RT log viewer has no data marker");
        }
        String data = Base64.getEncoder().encodeToString(Files.readAllBytes(log));
        Path output = log.resolveSibling(log.getFileName() + ".html");
        Files.writeString(output, template.replace(DATA_MARKER, data), StandardCharsets.UTF_8);
        return output;
    }
}
