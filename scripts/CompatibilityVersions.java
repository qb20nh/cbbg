import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.VersionRange;

/** Batch the local scanner's comparisons in a single VM, without loading any game or candidate code. */
final class CompatibilityVersions {
  public static void main(String[] args) throws Exception {
    Map<String, VersionPredicate> fabric = new HashMap<>();
    Map<String, VersionRange> maven = new HashMap<>();
    var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    var out = new PrintWriter(System.out);
    for (String line; (line = in.readLine()) != null; ) {
      String[] fields = line.split("\t", -1);
      if (fields.length != 3) {
        throw new IllegalArgumentException("Expected syntax, predicate and version");
      }
      String range = fields[1];
      String version = fields[2];
      boolean match;
      switch (fields[0]) {
        case "fabric" -> {
          if (!fabric.containsKey(range)) {
            fabric.put(range, VersionPredicate.parse(range));
          }
          match = fabric.get(range).test(Version.parse(version));
        }
        case "maven" -> {
          if (!maven.containsKey(range)) {
            maven.put(range, VersionRange.createFromVersionSpec(range));
          }
          match = maven.get(range).containsVersion(new DefaultArtifactVersion(version));
        }
        default -> throw new IllegalArgumentException("Unknown version syntax");
      }
      out.println(match ? 1 : 0);
    }
    out.flush();
  }
}
