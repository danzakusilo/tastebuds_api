import dev.danya.tastebuds.core.catalog.KnownWork;
import dev.danya.tastebuds.core.catalog.MediaKind;
import dev.danya.tastebuds.core.catalog.MediaSummary;
import dev.danya.tastebuds.core.vibes.VibeAxis;
import dev.danya.tastebuds.core.vibes.WordTable;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Has the service's own word table compute how works feel. words.py starts it, with one work per line: the kind, the title, the
 * description and the tags, separated by tabs. Prints the version of the table, and then a line of values for each work, which is
 * empty when the table knows too little.
 */
class WordFeels {
    public static void main(String[] arguments) throws Exception {
        var table = WordTable.Companion.load();
        var out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        out.println(table.getVersion());
        var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        for (var line = in.readLine(); line != null; line = in.readLine()) {
            var fields = List.of(line.split("\t", -1));
            var summary = new MediaSummary(new UUID(0, 0), MediaKind.valueOf(fields.get(0)), fields.get(1), null, List.of(), null);
            var tags = fields.subList(3, fields.size()).stream().filter(tag -> !tag.isEmpty()).toList();
            var feel = table.feelOf(new KnownWork(summary, fields.get(2).isEmpty() ? null : fields.get(2), tags, 0));
            var values = Arrays.stream(VibeAxis.values()).map(axis -> feel == null ? "" : String.valueOf(feel.get(axis)));
            out.println(values.collect(Collectors.joining(" ")).trim());
        }
    }
}
