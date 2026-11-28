# plugins/

ZenithProxy **只从这个目录加载插件**，位置写死为「当前工作目录下的 `plugins/`」，
不能通过配置或环境变量改到别处（见 [`docs/plugin-loading.md`](../docs/plugin-loading.md)）。

- 只扫描本层 `*.jar`，**不会递归子目录**；
- 每个 jar 必须带 `zenithproxy.plugin.json`（由 Gradle 插件在构建时生成）；
- 同一个插件 id 出现多个 jar 时，ZenithProxy 选版本号更高的那个，并在日志里提示；
- 插件配置**不**放在这里（本仓库统一放在 `../config/<plugin-id>/`）。

本目录里的 jar 属于构建产物，已在根 `.gitignore` 中排除。
构建后安装：

```bash
scripts/install.sh /path/to/zenithproxy-workdir
```

或手动：

```bash
cp plugins-src/external-auth/build/libs/ZenithProxyExternalAuth-*.jar <工作目录>/plugins/
```
