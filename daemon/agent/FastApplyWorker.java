import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.jetbrains.kotlin.cli.common.ExitCode;
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler;

public class FastApplyWorker {

    private static final K2JVMCompiler KOTLIN_COMPILER = new K2JVMCompiler();

    public static void main(String[] args) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.equals("QUIT")) break;
            try {
                if (line.startsWith("SPLIT|")) {
                    handleSplit(line);
                } else if (line.startsWith("DEX_CLASSES|")) {
                    handleDexClasses(line);
                } else if (line.startsWith("COMPILE_DEX|")) {
                    handleCompileDex(line);
                } else if (line.equals("PING")) {
                    System.out.println("PONG");
                    System.out.flush();
                } else {
                    System.out.println("ERR|UNKNOWN_CMD");
                    System.out.flush();
                }
            } catch (Throwable t) {
                String msg = (t.getClass().getSimpleName() + ": " + t.getMessage())
                        .replace('\n', ' ')
                        .replace('\r', ' ');
                System.out.println("ERR|" + msg);
                System.out.flush();
            }
        }
    }

    private static void handleSplit(String line) throws Exception {
        String[] parts = line.split("\\|", 3);
        if (parts.length != 3) {
            System.out.println("ERR|BAD_SPLIT_ARGS");
            System.out.flush();
            return;
        }
        Path inDex = Paths.get(parts[1]);
        Path outDir = Paths.get(parts[2]);
        Files.createDirectories(outDir);
        long t0 = System.nanoTime();
        D8Command cmd = D8Command.builder()
                .setMode(CompilationMode.DEBUG)
                .setMinApiLevel(28)
                .addProgramFiles(inDex)
                .setOutput(outDir, OutputMode.DexFilePerClass)
                .build();
        D8.run(cmd);
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        System.out.println("OK|" + ms);
        System.out.flush();
    }

    private static void handleDexClasses(String line) throws Exception {
        String[] parts = line.split("\\|", 3);
        if (parts.length != 3) {
            System.out.println("ERR|BAD_DEX_CLASSES_ARGS");
            System.out.flush();
            return;
        }
        Path outDir = Paths.get(parts[1]);
        Path listFile = Paths.get(parts[2]);
        Files.createDirectories(outDir);
        List<Path> classFiles = new ArrayList<>();
        for (String p : Files.readAllLines(listFile, StandardCharsets.UTF_8)) {
            String trimmed = p.trim();
            if (!trimmed.isEmpty()) {
                Path cf = Paths.get(trimmed);
                if (Files.isRegularFile(cf)) {
                    classFiles.add(cf);
                }
            }
        }
        if (classFiles.isEmpty()) {
            System.out.println("ERR|NO_CLASSES");
            System.out.flush();
            return;
        }
        long t0 = System.nanoTime();
        D8Command.Builder builder = D8Command.builder()
                .setMode(CompilationMode.DEBUG)
                .setMinApiLevel(28)
                .setOutput(outDir, OutputMode.DexFilePerClass);
        for (Path cf : classFiles) {
            builder.addProgramFiles(cf);
        }
        D8.run(builder.build());
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        System.out.println("OK|" + ms + "|" + classFiles.size());
        System.out.flush();
    }

    private static void handleCompileDex(String line) throws Exception {
        String[] parts = line.split("\\|", 3);
        if (parts.length != 3) {
            System.out.println("ERR|BAD_COMPILE_ARGS");
            System.out.flush();
            return;
        }
        Path outDexDir = Paths.get(parts[1]);
        Path argsFile = Paths.get(parts[2]);
        Path classesDir = outDexDir.resolve("_classes");
        Files.createDirectories(classesDir);

        List<String> rawLines = Files.readAllLines(argsFile, StandardCharsets.UTF_8);
        List<String> ktArgs = new ArrayList<>(rawLines.size() + 2);
        for (String l : rawLines) {
            if (!l.isEmpty()) {
                ktArgs.add(l);
            }
        }
        ktArgs.add("-d");
        ktArgs.add(classesDir.toAbsolutePath().toString());

        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        PrintStream errPs = new PrintStream(errBuf, true, StandardCharsets.UTF_8);

        long t0 = System.nanoTime();
        ExitCode code = KOTLIN_COMPILER.exec(errPs, ktArgs.toArray(new String[0]));
        long compileMs = (System.nanoTime() - t0) / 1_000_000L;

        if (code != ExitCode.OK) {
            String errText = errBuf.toString(StandardCharsets.UTF_8)
                    .replace('\n', ' ')
                    .replace('\r', ' ');
            if (errText.length() > 1600) {
                errText = errText.substring(0, 1600);
            }
            System.out.println("ERR|COMPILE_FAILED(" + code + "): " + errText);
            System.out.flush();
            return;
        }

        List<Path> classFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classesDir)) {
            walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".class"))
                    .forEach(classFiles::add);
        }
        if (classFiles.isEmpty()) {
            System.out.println("ERR|NO_CLASSES_EMITTED");
            System.out.flush();
            return;
        }

        long t1 = System.nanoTime();
        // Step A: Dex .class files in DexIndexed mode (EXACT same desugaring & method access flags as AGP/Gradle base APK!)
        Path indexedDir = outDexDir.resolve("_indexed");
        Files.createDirectories(indexedDir);
        D8Command.Builder idxBuilder = D8Command.builder()
                .setMode(CompilationMode.DEBUG)
                .setMinApiLevel(28)
                .setOutput(indexedDir, OutputMode.DexIndexed);
        for (Path cf : classFiles) {
            idxBuilder.addProgramFiles(cf);
        }
        D8.run(idxBuilder.build());

        // Step B: Split the tiny DexIndexed output into 1-class-per-dex files for ART RedefineClasses (zero re-desugaring!)
        List<Path> indexedDexes = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(indexedDir)) {
            walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".dex"))
                    .forEach(indexedDexes::add);
        }
        D8Command.Builder splitBuilder = D8Command.builder()
                .setMode(CompilationMode.DEBUG)
                .setMinApiLevel(28)
                .setOutput(outDexDir, OutputMode.DexFilePerClass);
        for (Path idex : indexedDexes) {
            splitBuilder.addProgramFiles(idex);
        }
        D8.run(splitBuilder.build());
        long d8Ms = (System.nanoTime() - t1) / 1_000_000L;

        System.out.println("OK|" + compileMs + "|" + d8Ms + "|" + classFiles.size());
        System.out.flush();
    }
}
