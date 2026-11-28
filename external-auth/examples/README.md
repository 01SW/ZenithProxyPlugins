# 示例配置

- `external-auth.json`：插件初始配置模板，复制到运行目录的
  `config/external-auth/config.json` 即可。

```bash
mkdir -p config/external-auth
cp examples/external-auth.json config/external-auth/config.json
```

> 不要在这个目录里写真实账号密码。生产环境建议：
> - 密码使用环境变量 `ZP_EXT_AUTH_PASSWORD`（Docker / systemd 都支持）
> - token 缓存放在运行目录的 `config/external-auth/`，不要提交到仓库
