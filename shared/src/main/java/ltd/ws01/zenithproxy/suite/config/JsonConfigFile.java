package ltd.ws01.zenithproxy.suite.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 插件自管的 JSON 配置文件：默认值生成、原子保存、{@link WatchService} 热重载。
 *
 * <p>设计要点：
 * <ul>
 *   <li><b>不替换实例</b>：{@link #loadOrCreate} 返回调用方持有的实例；热重载只把新内容作为
 *       参数交给回调，由调用方决定如何合并（通常逐字段 {@code copyInto}），避免其他代码
 *       还引用着旧对象。</li>
 *   <li><b>原子写</b>：临时文件 + {@code ATOMIC_MOVE}，避免半截 JSON。</li>
 *   <li><b>0600</b>：插件配置可能含密码；POSIX 文件系统上尽量收紧权限。</li>
 *   <li><b>忽略自己的写入</b>：保存后记录字节，监听到相同内容直接跳过。</li>
 *   <li><b>错误不致命</b>：非法 JSON、监听失败都通过 {@code onError} 上报，
 *       调用方保留上一份可用配置。</li>
 * </ul>
 *
 * <p>本类无静态可变状态，可以安全地被多个插件 jar 各带一份。
 */
public final class JsonConfigFile<T> {

    private static final Gson GSON = new GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create();

    /** 编辑器保存通常是「写临时文件 + rename」，等一拍再读，避免读到中间态。 */
    private static final long DEBOUNCE_MILLIS = 200L;

    private final Path file;
    private final Class<T> type;

    /** 最近一次由本类写入（或初始读取）的字节，用来忽略自己的写事件。 */
    private final AtomicReference<byte[]> lastKnownBytes = new AtomicReference<>();

    public JsonConfigFile(final Path file, final Class<T> type) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath().normalize();
        this.type = Objects.requireNonNull(type, "type");
    }

    public Path file() {
        return file;
    }

    /**
     * 文件存在则读取；不存在则用 {@code defaults} 生成并落盘。
     *
     * @throws IOException 文件不可读、JSON 非法、内容为空或写入失败
     */
    public synchronized T loadOrCreate(final Supplier<T> defaults) throws IOException {
        Objects.requireNonNull(defaults, "defaults");
        if (Files.isRegularFile(file)) {
            final byte[] bytes = Files.readAllBytes(file);
            final T parsed = parse(bytes);
            lastKnownBytes.set(bytes);
            return parsed;
        }
        final T value = Objects.requireNonNull(defaults.get(), "default config");
        save(value);
        return value;
    }

    /**
     * 原子保存，并设置 0600（POSIX）。
     *
     * @throws IOException 目录/文件不可写
     */
    public synchronized void save(final T value) throws IOException {
        Objects.requireNonNull(value, "value");
        final byte[] bytes = toBytes(value);
        final Path parent = file.getParent();
        if (parent == null) throw new IOException("config file has no parent: " + file);
        Files.createDirectories(parent);

        final Path temp = Files.createTempFile(parent, ".plugin-config-", ".tmp");
        try {
            Files.write(temp, bytes);
            restrictPermissions(temp);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (final AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            restrictPermissions(file);
            lastKnownBytes.set(bytes);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * 在后台守护线程里监听配置文件变化。
     *
     * <p>只监听 {@code config.json} 所在目录，不递归；编辑器的 rename 也能捕获。
     * 解析成功才回调 {@code onChange}；回调抛异常会被 {@code onError} 接收，
     * 不会杀掉监听线程。
     *
     * @param onChange 拿到新解析出的配置对象
     * @param onError  读取/解析/回调失败
     */
    public void watch(final Consumer<T> onChange, final Consumer<Exception> onError) {
        Objects.requireNonNull(onChange, "onChange");
        Objects.requireNonNull(onError, "onError");
        final Path dir = file.getParent();
        if (dir == null) {
            onError.accept(new IOException("config file has no parent: " + file));
            return;
        }
        final WatchService watchService;
        try {
            Files.createDirectories(dir);
            watchService = FileSystems.getDefault().newWatchService();
            dir.register(watchService,
                StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_MODIFY);
        } catch (final Exception e) {
            onError.accept(e);
            return;
        }
        // 注册在调用线程完成：watch() 返回后立刻写文件也不会漏事件。
        Thread.ofPlatform()
            .daemon(true)
            .name("plugin-config-watch:" + file.getFileName())
            .start(() -> watchLoop(watchService, onChange, onError));
    }

    private void watchLoop(final WatchService watchService,
                           final Consumer<T> onChange,
                           final Consumer<Exception> onError) {
        try (watchService) {
            while (!Thread.currentThread().isInterrupted()) {
                final WatchKey key = watchService.take();
                boolean relevant = false;
                for (final var event : key.pollEvents()) {
                    if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                        relevant = true;
                        continue;
                    }
                    final Object context = event.context();
                    if (context instanceof Path changed && changed.getFileName().equals(file.getFileName())) {
                        relevant = true;
                    }
                }
                key.reset();
                if (!relevant) continue;

                Thread.sleep(DEBOUNCE_MILLIS);
                drain(watchService);
                reload(onChange, onError);
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (final ClosedWatchServiceException e) {
            // 插件生命周期结束/服务关闭，正常退出
        } catch (final Exception e) {
            onError.accept(e);
        }
    }

    /** 丢掉去抖期间堆积的事件，避免一次保存触发多次重载。 */
    private static void drain(final WatchService watchService) {
        WatchKey key;
        while ((key = watchService.poll()) != null) {
            for (final var ignored : key.pollEvents()) {
                // 只清空队列；真正的读取由 reload 完成
            }
            key.reset();
        }
    }

    private void reload(final Consumer<T> onChange, final Consumer<Exception> onError) {
        final byte[] bytes;
        try {
            if (!Files.isRegularFile(file)) return; // 被删除：保留当前配置，等下一次 CREATE
            bytes = Files.readAllBytes(file);
        } catch (final IOException e) {
            onError.accept(e);
            return;
        }
        final byte[] known = lastKnownBytes.get();
        if (known != null && Arrays.equals(known, bytes)) return; // 自己刚写的，忽略

        final T parsed;
        try {
            parsed = parse(bytes);
        } catch (final IOException e) {
            onError.accept(e);
            return;
        }
        try {
            onChange.accept(parsed);
            lastKnownBytes.set(bytes);
        } catch (final Exception e) {
            onError.accept(e);
        }
    }

    private T parse(final byte[] bytes) throws IOException {
        final String json = new String(bytes, StandardCharsets.UTF_8);
        if (json.isBlank()) throw new IOException("config file is empty: " + file);
        try {
            final T parsed = GSON.fromJson(json, type);
            if (parsed == null) throw new IOException("config file is empty: " + file);
            return parsed;
        } catch (final JsonParseException e) {
            throw new IOException("invalid JSON in " + file + ": " + e.getMessage(), e);
        }
    }

    private byte[] toBytes(final T value) {
        return (GSON.toJson(value, type) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private void restrictPermissions(final Path target) {
        try {
            final Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rw-------");
            Files.setPosixFilePermissions(target, permissions);
        } catch (final UnsupportedOperationException | IOException ignored) {
            // Windows / 非 POSIX：只能依赖目录权限
        }
    }
}
