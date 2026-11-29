# config/

本仓库的插件配置根目录。**每个插件一个子目录**，目录名 = 插件的 `id`：

```text
config/
├── external-auth/
│   ├── config.json        # 运行时配置（含密码，已在 .gitignore 中排除）
│   └── token.json         # 可选：外置登录 token 缓存（0600，已排除）
├── raid-support/
│   └── config.json        # 运行时配置（含药水箱坐标）
└── food-restock/
    └── config.json        # 运行时配置（含食物箱坐标）
```

## 约定

1. **配置路径**：`config/<plugin-id>/config.json`，相对于 ZenithProxy 的工作目录
   （与 `plugins/`、`config.json` 同级）。
2. **开关**：每个插件的 `config.json` 顶层都有 `"enabled": true|false`。
   改文件即生效（插件会监听自己目录，见下），不需要重启。
3. **热重载**：插件对 `config/<plugin-id>/config.json` 注册 `WatchService`，
   文件保存后约 0.2–0.5 秒自动重载。非法 JSON 或不可用配置会被拒绝并保留上一份可用配置。
4. **命令**：每个插件提供自己的开关/重载命令。当前：
   - `extauth on` / `extauth off` / `extauth reload` / `extauth status`
   - `raidSupport on` / `raidSupport off` / `raidSupport reload` / `raidSupport status` / `raidSupport now`
   - `foodRestock on` / `foodRestock off` / `foodRestock reload` / `foodRestock status` / `foodRestock now`
5. **环境变量**：非空环境变量优先级高于 JSON（外置登录用 `ZP_EXT_AUTH_*`）。
   需要整体改配置根目录时设置 `ZP_PLUGIN_CONFIG_DIR`。

## 新增插件时

```bash
mkdir -p config/<plugin-id>
cp <plugin 提供的示例> config/<plugin-id>/config.example.json
```

- `config.example.json` **可以**入库，作为模板；
- `config.json` / `token.json` **不要**入库（根 `.gitignore` 已覆盖）；
- 插件必须自己创建目录、生成默认配置、原子写入并处理权限。

## 为什么不用 `plugins/config/`

ZenithProxy 的 `PluginAPI.registerConfig(...)` 把路径写死在 `plugins/config/<name>.json`，
没有提供目录参数（见 [`docs/plugin-loading.md`](../docs/plugin-loading.md)）。
本仓库为了「所有插件配置集中在一个 `config/` 下、每个插件一个文件夹」，
由插件自己读写配置，不使用 `registerConfig`。
