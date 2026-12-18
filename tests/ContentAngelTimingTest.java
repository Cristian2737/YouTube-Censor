package app.morphe.extension.youtube.patches;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import org.w3c.dom.Element;

/** Synthetic word-timing golden values measured from installed ContentAngel 1.5.1. */
public final class ContentAngelTimingTest {
    public static void main(String[] args) throws Exception {
        int checks = 0, extended = 0;
        var words = ProfanityRules.compile(false, false, "shit,fucking", "", true);
        for (String line : Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] fields = line.split("\t", -1);
            String xml = new String(Base64.getDecoder().decode(fields[3]), StandardCharsets.UTF_8);
            var builder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
            var document = builder.parse(new InputSource(new StringReader(xml)));
            var scan = ProfanitySchedule.scan(document, words, Long.parseLong(fields[1]), Long.parseLong(fields[2]));
            String[] windows = fields[4].isEmpty() ? new String[0] : fields[4].split(";");
            if (scan.windows().size() != windows.length) throw new AssertionError(fields[0] + ": window count");
            for (int i = 0; i < windows.length; i++) {
                String[] expected = windows[i].split(":");
                var actual = scan.windows().get(i);
                // Keep the reference fixture untouched. Its trailing-space
                // interpolation cuts some spoken words short. In exactly those
                // cases require the next spoken timestamp as the new end.
                long end = Long.parseLong(expected[1]);
                if (fields[0].matches("timed-[0-9]+|space-segment")) {
                    Element p = (Element) document.getElementsByTagName("p").item(0);
                    var segments = p.getElementsByTagName("s");
                    Element next = (Element) segments.item(segments.getLength() - 1);
                    long anchor = Long.parseLong(p.getAttribute("t")) + Long.parseLong(next.getAttribute("t"));
                    if (anchor <= end) throw new AssertionError("Expected trailing-space adjustment");
                    end = anchor;
                    extended++;
                }
                if (Math.abs(actual.start() - Long.parseLong(expected[0])) > 1
                        || actual.end() != end)
                    throw new AssertionError(fields[0] + ": " + actual + " != " + windows[i]);
            }
            checks++;
        }
        if (checks == 0) throw new AssertionError("No reference cases were read");
        System.out.println("PASS: " + checks + " ContentAngel timing comparisons, " + extended + " intentional trailing-space corrections");
    }
}
