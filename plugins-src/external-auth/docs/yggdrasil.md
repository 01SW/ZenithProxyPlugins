# 外部认证接口对接

本插件对接的是 **Yggdrasil / authlib-injector 兼容**的认证服务器。
规范：[authlib-injector 启动器技术规范](https://yushijinhun.github.io/authlib-injector/zh/launcher-technical-specification.html)。

已核实实现：[unmojang/drasl](https://github.com/unmojang/drasl)，
基线提交 `cc61cfa`。本文标注的 Drasl 行号对应该提交。

---

## 1. 路由布局

认证服务器把自己挂在 authlib-injector 根下：

```
https://drasl.example.com/authlib-injector        ← apiBaseUrl（配置项）
  │
  ├─ GET  .../authlib-injector                     API 元数据
  │
  ├─ POST .../authlib-injector/authserver/authenticate
  ├─ POST .../authlib-injector/authserver/refresh
  ├─ POST .../authlib-injector/authserver/validate
  │
  ├─ POST .../authlib-injector/sessionserver/session/minecraft/join
  ├─ GET  .../authlib-injector/sessionserver/session/minecraft/hasJoined
  └─ GET  .../authlib-injector/sessionserver/session/minecraft/profile/<uuid>
```

> 若服务部署在子路径（如 `https://example.com/drasl`），子路径一并带上。

### 两个 base URL 的区别

| 用途 | 完整地址 | 谁用 |
|---|---|---|
| 认证（换 token） | `{apiBaseUrl}/authserver` | 本插件自己拼 |
| 会话（join / hasJoined） | `{apiBaseUrl}/sessionserver` | 本插件用 `join`；`hasJoined` 不使用（服务端侧不做） |

插件只用一个配置项 `apiBaseUrl`，两个前缀由代码拼接，避免配置漂移。

---

## 2. 三个必需接口

### 2.1 authenticate

```http
POST {apiBaseUrl}/authserver/authenticate
Content-Type: application/json

{
  "username": "Alice",
  "password": "...",
  "clientToken": "可选，固定复用",
  "agent": { "name": "Minecraft", "version": 1 },
  "requestUser": true
}
```

```json
{
  "accessToken": "...",
  "clientToken": "...",
  "selectedProfile": { "id": "<32位无横线>", "name": "Alice" },
  "availableProfiles": [ ... ]
}
```

> **`agent` 必须带。** Drasl 只有在 `req.Agent != nil` 时才填 `selectedProfile`
> （`auth.go:228-241`），不带就拿不到当前角色。

### 2.2 join

```http
POST {apiBaseUrl}/sessionserver/session/minecraft/join
Content-Type: application/json

{
  "accessToken": "...",
  "selectedProfile": "<uuid>",
  "serverId": "<hash>"
}
```

成功返回 `204 No Content`。

Drasl 侧：`BindSessionJoin` 用 `StalePolicyDeny` 校验 token（`session.go:55`），
然后把 `serverId` 写进该玩家的记录（`session.go:85-86`）。

> 注意 Drasl 的 join **不校验 `selectedProfile`**，身份由 token 本身决定。
> 但这不意味着可以乱填——写对它是跨实现兼容的基本要求。

### 2.3 hasJoined

```http
GET {apiBaseUrl}/sessionserver/session/minecraft/hasJoined?username=<name>&serverId=<hash>
```

命中返回 `200` + profile；不命中返回 `403`（Drasl `session.go:198`）。

> 插件只做**客户端侧**（bot 自己登录目标服），不调用 `hasJoined`。
> 服务端侧（让控制者也用外置账号）已明确不做，本节仅作为协议参考保留。
> 将来若要做，安全回退的状态码见 design.md §4.5（实测 Mojang 失配返回 204）。

### 2.4 refresh

```http
POST {apiBaseUrl}/authserver/refresh
Content-Type: application/json

{"accessToken": "...", "clientToken": "..."}
```

```json
{"accessToken": "...", "clientToken": "...", "selectedProfile": {"id": "...", "name": "..."}}
```

`selectedProfile` 和 `clientToken` 都**可能被省略**，此时沿用原值（插件在
`YggdrasilClient#refresh` 里处理）。插件只在 `join` 返回 401/403 时调用 refresh，
refresh 被拒则回退到完整 authenticate。

---

## 3. 兼容细节

### 3.1 UUID 带不带横线都行

ZenithProxy 的 `JoinServerRequest.selectedProfile` 是 `UUID` 类型，Gson 会序列化成 36 位带横线的形式。
Drasl 的 `ParseUUID`（`model.go:96`）32/36 位都接受。

插件同样发送带横线的 36 位形式；解析响应时 32/36 位都接受。

### 3.2 `serverId` 为空串是正常的

`ServerSession.getServerId()` 返回 `""`（`ServerSession.java:143`），与原生服务端一致。
真正用于比对的不是它，而是 `sha1(serverId + secret + publicKey)`。

### 3.3 hash 必须两端一致

**直接复用 `SessionServerApi.INSTANCE.getSharedSecret(...)`**，不要自己重算。

它复刻了原版服务端的算法（`new BigInteger(digest.digest()).toString(16)`），
其中 `BigInteger` 在首字节为负时会带 `-` 前缀。认证服务器只做字符串比对，
所以两端算法必须完全一致，否则 `hasJoined` 永远不命中。

### 3.4 `hasJoined` 失配返回 403

Drasl 返回 `403 Forbidden` 而不是 404。ZenithProxy 的 `hasJoined` 对非 200 一律
`Optional.empty()` → 验证失败踢人，符合预期。

### 3.5 `apiBaseUrl` 的常见误配

插件接受并自动纠正：

- 尾部斜杠：`https://host/authlib-injector/`
- 误把子路径一起填进来：`.../authlib-injector/authserver`、`.../authlib-injector/sessionserver`

不接受的：非 http(s) 协议、没有 host、空串。注意 `apiBaseUrl` **不要**带
`/authlib-injector` 之外的子路径（比如 `/api`），除非服务端确实部署在那里。

### 3.6 错误响应格式

authlib-injector 规范用 `{"error": "...", "errorMessage": "..."}`；
部分实现用 `message` 或 `cause`。插件依次尝试这三个字段，都拿不到时截断 body。
如果 body 是 HTML（限流页或打到了网站首页），会显式提示而不是打印整页 HTML。

---

## 4. Drasl 特有行为

| 行为 | 位置 | 说明 |
|---|---|---|
| `agent` 决定 `selectedProfile` | `auth.go:228` | 不带 `agent` 拿不到当前角色 |
| 先按**角色名**查，再按用户名查 | `auth.go:110` 起 | 多角色账户必须填角色名 |
| `TokenExpireSec` 默认 `0` | `model.go:330` | token 到 2038 年才过期；仍实现了 refresh 以兼容改过 `TokenStaleSec` 的部署 |
| join 用 `StalePolicyDeny` | `session.go:55` | token 被判 stale 直接 403 |
| 可用 `MinecraftToken` 当密码 | `auth.go:141` | 避免把明文密码写进配置的备选方案 |
| `hasJoined` 支持上游回退 | `session.go:170-190` | 配置了 `FallbackAPIServers` 时会去问别的服务器 |

---

## 5. curl 验证

联调前先手工打通三条链路，能排除 80% 的配置问题。

```bash
D=https://drasl.example.com/authlib-injector

# 0) 服务元数据（确认地址和子路径没写错）
curl -s "$D" | jq '{serverName, implementationName, signaturePublickey: (.signaturePublickey // "none")}'

# 1) 认证 → accessToken + selectedProfile
TOKEN=$(curl -s -X POST "$D/authserver/authenticate" \
  -H 'Content-Type: application/json' \
  -d '{
        "username": "Alice",
        "password": "'"$DRASL_PASSWORD"'",
        "agent": {"name": "Minecraft", "version": 1},
        "requestUser": true
      }')
echo "$TOKEN" | jq .
ACCESS=$(echo "$TOKEN" | jq -r .accessToken)
UUID=$(echo "$TOKEN" | jq -r .selectedProfile.id)
echo "access=${ACCESS:0:12}... uuid=$UUID"

# 2) join（serverId 随便填一个测试值）→ 期望 204
curl -s -o /dev/null -w 'join: %{http_code}\n' \
  -X POST "$D/sessionserver/session/minecraft/join" \
  -H 'Content-Type: application/json' \
  -d '{"accessToken":"'"$ACCESS"'","selectedProfile":"'"$UUID"'","serverId":"testserver123"}'

# 3) hasJoined（serverId 必须与上一步一致）→ 期望 200 + profile
curl -s -w '\nhasJoined: %{http_code}\n' \
  "$D/sessionserver/session/minecraft/hasJoined?username=Alice&serverId=testserver123"

# 4) refresh（可选）→ 期望 200 + 新的 accessToken
curl -s -X POST "$D/authserver/refresh" \
  -H 'Content-Type: application/json' \
  -d '{"accessToken":"'"$ACCESS"'","clientToken":"'"$(echo "$TOKEN" | jq -r .clientToken)"'"}' | jq '{accessToken: (.accessToken // "missing"), selectedProfile}'
```

三条都通，剩下的就只是把 ZenithProxy 接上去。
也可以直接用插件的 `extauth test` 做同样的事——它跑的就是这套请求。

---

## 6. 错误对照

| 现象 | 可能原因 |
|---|---|
| `authenticate` 返回 403 | 用户名/密码错；或用了账户用户名但该账户有多个角色 |
| `selectedProfile` 为 `null` | 请求少带了 `agent`；或多角色账户需要填角色名 |
| `join` 返回 403 | token 过期或 stale；`accessToken` 与 `clientToken` 不配对 |
| `hasJoined` 一直 403，但 join 成功了 | 两端 `serverId` hash 算法不一致（见 §3.3），或 hello 里的 username 不是角色名 |
| 404 + HTML | `apiBaseUrl` 填错（见 §3.5） |
| 代理报 `AUTH_REQUIRED` 断开 | 插件未加载 / 未配置 / `enabled=false`（`extauth status` 会给出原因） |
