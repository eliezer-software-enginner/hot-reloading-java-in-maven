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

    private WatchService watchService;

    private final Map<WatchKey, Path> watchKeys = new HashMap<>();

    private CustomClassLoader currentLoader;

    private final String packageName = "org.example";

    public Main(String sourceDir, String classDir) {
        this.sourceDir = Paths.get(sourceDir).toAbsolutePath();
        this.classDir = Paths.get(classDir).toAbsolutePath();

        this.compiler = ToolProvider.getSystemJavaCompiler();
        this.fileManager = compiler.getStandardFileManager(null, null, null);
    }

    public void start() {
        try {
            watchService = FileSystems.getDefault().newWatchService();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        // Registra recursivamente tudo no início
        registerAll(sourceDir);

        Thread watchThread = new Thread(this::watchForChanges, "FileWatcherThread");
        watchThread.setDaemon(true);
        watchThread.start();

        System.out.println("Live reloader started. Watching directory (recursive): " + sourceDir);
    }

    private void registerAll(final Path start) {
        try {
            Files.walk(start).filter(Files::isDirectory).forEach(this::registerDir);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private void registerDir(Path dir) {
        try {
            WatchKey key = dir.register(
                    watchService,
                    StandardWatchEventKinds.ENTRY_MODIFY,
                    StandardWatchEventKinds.ENTRY_CREATE
            );

            watchKeys.put(key, dir);
            System.out.println("Watching: " + dir);

        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private void watchForChanges() {
        while (true) {
            WatchKey key;

            try {
                key = watchService.take();
            } catch (InterruptedException e) {
                return;
            }

            Path dir = watchKeys.get(key);
            if (dir == null) {
                key.reset();
                continue;
            }

            for (WatchEvent<?> event : key.pollEvents()) {

                WatchEvent.Kind<?> kind = event.kind();
                Path name = (Path) event.context();
                Path changed = dir.resolve(name);

                // Se for diretório criado, precisamos começar a observar ele também
                if (kind == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(changed)) {
                    registerAll(changed);
                }

                // Se for arquivo Java, compila e recarrega
                if (changed.toString().endsWith(".java")) {
                    try {
                        compileAndReloadFullPath(changed);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }
            }

            key.reset();
        }
    }

    private void compileAndReloadFullPath(Path fullPath) throws Exception {

        Path relative = sourceDir.relativize(fullPath);

        IO.println("relative: " + relative);

        String fqcn = packageName + "." + relative.toString()
                .replace("/", ".")
                .replace("\\", ".")
                .replace(".java", "");

        long lastMod = Files.getLastModifiedTime(fullPath).toMillis();

        if (lastModified.containsKey(fqcn) && lastModified.get(fqcn) >= lastMod) {
            return;
        }

        boolean success = compile(fullPath);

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
            currentLoader = new CustomClassLoader();

            Class<?> cls = currentLoader.loadClass(fqcn);

            Method main = cls.getMethod("main", String[].class);

            System.out.println("\nRunning " + fqcn + "...");
            main.invoke(null, (Object) new String[0]);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private class CustomClassLoader extends ClassLoader {

        @Override
        public Class<?> loadClass(String name) throws ClassNotFoundException {

            if (name.startsWith(packageName)) {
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
