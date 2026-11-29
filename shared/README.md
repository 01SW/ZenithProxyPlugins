# shared/

多个插件共用的少量源码。**不是**独立 Gradle 工程，也没有自己的 jar；
每个插件的 `build.gradle.kts`（位于 `plugins-src/<id>/`）通过 `sourceSets` 把它编译进自己的 jar：

```kotlin
sourceSets {
    main { java.srcDir(file("../../shared/src/main/java")) }
    test { java.srcDir(file("../../shared/src/test/java")) }
}
```

## 当前内容

| 类 | 作用 |
|---|---|
| `suite.config.PluginPaths` | `config/<plugin-id>/` 路径约定，支持 `ZP_PLUGIN_CONFIG_DIR` |
| `suite.config.JsonConfigFile<T>` | JSON 默认值生成、原子保存、0600、`WatchService` 热重载 |
| `suite.task.TaskCoordinator` | 跨插件容器/寻路租约，处理优先级与抢占 |
| `suite.inventory.NativeInventoryModules` | 补给期间暂停 AutoEat/AutoOmen/AutoTotem/AutoArmor |
| `suite.raid.RaidBossBar` | 袭击 bossbar 判定（两个插件共用） |

## 约束

1. **不要放可变静态状态**（单例、缓存、计数器）。所有插件 jar 共享同一个类加载器，
   同名类只会加载一份；静态状态会让「哪份代码在生效」变得不可预测。
2. **改了 shared 必须重建所有插件**：`scripts/build-all.sh`。
3. 依赖只能来自 ZenithProxy 运行时已经提供的库（Gson、Adventure、SLF4J 等）；
   不要引入需要额外安装的依赖。
4. 新增共享类时同时补 `src/test/java` 下的单元测试（会被各插件测试任务一起执行）。

## 什么时候不该放这里

- 只被一个插件使用 → 放那个插件自己的 `src/main/java`；
- 需要独立版本/独立发布 → 拆成单独的插件（或独立库）。
