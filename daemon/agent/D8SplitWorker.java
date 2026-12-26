import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.origin.Origin;
import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * Persistent warm JVM worker for Small Android Studio Apply Changes.
 * Keeps d8.jar loaded in memory so splitting a multi-class .dex into ART-compatible
 * 1-class .dex files takes ~15-25ms instead of ~650ms JVM cold boot.
 *
 * Protocol (stdin -> stdout):
 *   Input line : <input_dex_path>|<output_dir>
 *   Output line: OK  or  ERR:<message>
 */
public final class D8SplitWorker {
    public static void main(String[] args) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            int sep = line.indexOf('|');
            if (sep <= 0) {
                System.out.println("ERR:BAD_FORMAT");
                System.out.flush();
                continue;
            }
            String dexPath = line.substring(0, sep);
            String outDir = line.substring(sep + 1);
            try {
                String[] d8Args = new String[] {
                    "--debug",
                    "--file-per-class",
                    "--min-api",
                    "28",
                    "--output",
                    outDir,
                    dexPath
                };
                D8Command cmd = D8Command.parse(d8Args, Origin.unknown()).build();
                D8.run(cmd);
                System.out.println("OK");
            } catch (Throwable t) {
                System.out.println("ERR:" + t.getMessage());
            }
            System.out.flush();
        }
    }
}
