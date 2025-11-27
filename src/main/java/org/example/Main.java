package org.example;

import javax.tools.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class Main {

    private final Path sourceDir;
    private final Path classDir;
    private final Map<String, Long> lastModified = new ConcurrentHashMap<>();
    private final JavaCompiler compiler;
    private final StandardJavaFileManager fileManager;

    // 🔥 ClassLoader NÃO é mais final
    private CustomClassLoader currentLoader;

    public Main(String sourceDir, String classDir) {
        this.sourceDir = Paths.get(sourceDir).toAbsolutePath();
        this.classDir = Paths.get(classDir).toAbsolutePath();
        this.compiler = ToolProvider.getSystemJavaCompiler();
        this.fileManager = compiler.getStandardFileManager(null, null, null);
    }

    public void start() {
        Thread watchThread = new Thread(this::watchForChanges, "FileWatcherThread");
        watchThread.setDaemon(true);
        watchThread.start();

        System.out.println("Live reloader started. Watching directory: " + sourceDir);
    }

    private void watchForChanges() {
        try (WatchService watchService = FileSystems.getDefault().newWatchService()) {

            sourceDir.register(watchService, StandardWatchEventKinds.ENTRY_MODIFY);

            while (true) {
                WatchKey key = watchService.take();

                for (WatchEvent<?> event : key.pollEvents()) {
                    if (event.kind() == StandardWatchEventKinds.ENTRY_MODIFY) {

                        Path changedFile = (Path) event.context();

                        if (changedFile.toString().endsWith(".java")) {
                            compileAndReload(changedFile.getFileName().toString());
                        }
                    }
                }

                if (!key.reset()) break;
            }

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void compileAndReload(String fileName) throws Exception {

        String simpleName = fileName.replace(".java", "");
        String fqcn = "org.example." + simpleName;

        Path javaFile = sourceDir.resolve(fileName);

        long lastMod = Files.getLastModifiedTime(javaFile).toMillis();
        if (lastModified.containsKey(fqcn) && lastModified.get(fqcn) >= lastMod)
            return;

        boolean success = compile(javaFile);

        if (success) {
            lastModified.put(fqcn, lastMod);
            reloadClass(fqcn);
        }
    }

    private boolean compile(Path file) throws IOException {

        List<String> options = Arrays.asList("-d", classDir.toString());

        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();

        Iterable<? extends JavaFileObject> units =
                fileManager.getJavaFileObjectsFromFiles(Collections.singletonList(file.toFile()));

        JavaCompiler.CompilationTask task =
                compiler.getTask(null, fileManager, diagnostics, options, null, units);

        boolean success = task.call();

        if (!success) {
            diagnostics.getDiagnostics().forEach(d -> {
                System.err.println("Error on line " + d.getLineNumber() + ": " + d.getMessage(null));
            });
        }

        return success;
    }

    private void reloadClass(String fqcn) {

        try {
            // 🔥 Sempre criar um classloader novo
            currentLoader = new CustomClassLoader();

            Class<?> cls = currentLoader.loadClass(fqcn);

            Method main = cls.getMethod("main", String[].class);

            System.out.println("Running " + fqcn + "...");
            main.invoke(null, (Object) new String[0]);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // 🔥 CustomClassLoader novo por reload
    private class CustomClassLoader extends ClassLoader {

        @Override
        public Class<?> loadClass(String name) throws ClassNotFoundException {

            if (name.startsWith("org.example")) {
                try {
                    Path classFile = classDir.resolve(name.replace(".", "/") + ".class");

                    if (Files.exists(classFile)) {
                        byte[] bytes = Files.readAllBytes(classFile);
                        return defineClass(name, bytes, 0, bytes.length);
                    }

                } catch (Exception ignored) {}
            }

            return super.loadClass(name);
        }
    }

    public static void main(String[] args) {

        var reloader = new Main(
                "src/main/java/org/example",
                "target/classes"
        );

        reloader.start();

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in))) {
            System.out.println("Live reloader is running. Press Enter to exit.");
            reader.readLine();
        } catch (IOException ignored) {}

        System.out.println("Exiting live reloader.");
    }
}
