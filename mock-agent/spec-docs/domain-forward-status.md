# Domain Forward 现状与遗留问题

> 分支: `feat/unify-oma-mock-protocol`
> 日期: 2026-06-15
> 涉及模块: `jruntime-ctl/mock-agent`
> **修复报告**: 见 `domain-forward-bugfix.md`

---

## 1 背景

JRC Mock Agent 通过 ByteBuddy bytecode 织入 + `MockRuntime.decide()` 实现 mock/forward 拦截。当前 forward 规则**仅支持 domain 路由**（pointcut 已删除）。

### 架构概览

```
┌──────────────────────────────────────────────────────────────────────┐
│ Agent 启动                                                          │
│                                                                      │
│  installTransformer() ── 注册 ByteBuddy Advice                       │
│  retransformActiveRules() ── 对已加载类做 retransform                  │
│  shouldTransformForwardByClass() ── DomainMatcher 解析 @processor     │
│       └─ TYPE_MATCH_CACHE.put(className, ruleId, ospInterface, domain)│
│                                                                      │
│  HTTP Server ── /health /rules /reload /invoke /enable /disable       │
└──────────────────────────────────────────────────────────────────────┘

┌──────────────────────────────────────────────────────────────────────┐
│ 方法调用拦截 (ByteBuddy Advice)                                     │
│                                                                      │
│  MockInterceptor.enter()                                             │
│    └─ MockRuntime.decide(className, method, paramTypes, args, ...)   │
│        └─ registry.candidates(normalizedClassName, method, ...)      │
│            └─ matchesForward(rule, className, method)                │
│                └─ TYPE_MATCH_CACHE.find(className, ruleId)           │
│                    ├─ entry != null → 命中 → decideForward()          │
│                    └─ entry == null → 未命中 → 返回 null              │
│                                                                      │
│  MockInterceptor.exit()                                              │
│    └─ decision != null → 替换返回值或抛出异常                         │
└──────────────────────────────────────────────────────────────────────┘
```

### 测试环境

| 进程 | JDK | 框架 | 端口 | 说明 |
|------|-----|------|------|------|
| PID 5660 | JDK 8 | Tomcat (WAR) | 8081 | ptp-admin，CAS 认证 |
| PID 47044 | JDK 21 | Spring Boot | 8080/8091 | osp-ptp-admin，无 CAS |

---

## 2 已验证通过

| # | 验证项 | 结果 | 证据 |
|---|--------|------|------|
| 1 | Agent attach JDK 8 | ✅ | PID 5660, port 29323 |
| 2 | Domain forward 规则加载 | ✅ | `osp-ptp-admin.vip.vip.com` 1 条规则 |
| 3 | TypeMatchCache 缓存填充 | ✅ | 13 个类缓存（含 CGLIB 代理），domain=osp-ptp-admin.vip.vip.com |
| 4 | JsonBridge Jackson fallback | ✅ | `CategoryService.isCategoryPathMapInitialized()` → Boolean 正常返回 |
| 5 | /reload 热更新 | ✅ | 规则变更后 reload 成功 |
| 6 | ByteBuddy advice 在正常 Java 调用路径有效 | ✅ | 历史验证：Spring @Scheduled 触发 forward 命中 7 次 |
| 7 | 单元测试 | ✅ | 全部通过 |

---

## 3 遗留问题

### 3.1 JDK 8 `/invoke` 端点不触发 ByteBuddy Advice — ✅ 已修复

**修复**: 在 `InvokeAction.handle()` 的 `targetMethod.invoke()` 前插入 `MockRuntime.decide()` 预检。详见 `domain-forward-bugfix.md` §2.1。

---

### 3.2 CGLIB 代理类名 normalize 后缓存 miss — ✅ 已修复

**修复**: `shouldTransformForwardByClass()` 中 `TYPE_MATCH_CACHE.put()` 后追加双写（CGLIB 原始名）。详见 `domain-forward-bugfix.md` §2.2。

---

### 3.3 Domain forward 无方法级过滤 — ✅ 已修复

**修复**: `matchesForward()` 增加 `method` 参数，前置 `isInfrastructureMethod()` 短路。详见 `domain-forward-bugfix.md` §2.3。

---

### 3.4 Domain 预过滤 `contains("Client")` 过于宽泛 — ✅ 已修复

**修复**: 改为 `com.vip.` 包前缀 + `endsWith("Client"/"Helper")` 后缀匹配。详见 `domain-forward-bugfix.md` §2.4。

---

### 3.5 Forward 每次 new HTTP 连接

**严重度**: 低（高频场景才有影响）

**现状**: `ForwardClient.invoke()` 每次 `new URL(url).openConnection()`，无连接池。

**修复方案**: 后续引入连接池或 HTTP client（如 JDK 11+ HttpClient）。

---

### 3.6 CAS 认证阻碍 Spring MVC 正常流量验证

**现状**: ptp-admin (JDK 8) 所有端点需 CAS 认证。CAS 登录用 JSEncrypt RSA 加密密码，curl 无法完成。agent-browser 被 `.vip.com` 域广告拦截扩展阻断。chrome-live-bridge auth-fetch 超时。

**绕行方案**:
1. 手动在 Chrome 浏览器登录 `http://ptp-admin.vip.vip.com`
2. 从 DevTools → Application → Cookies 复制 `JSESSIONID` + `rememberMe`
3. 用 curl 带 cookie 请求本地 `127.0.0.1:8081` 的 Spring MVC 端点
4. 触发 Service → OSP Client 正常调用链 → ByteBuddy advice 拦截 → forward 生效

---

## 4 JDK 21 osp-ptp-admin 现状

**问题**: `mock attach` 到 PID 47044 时报 `AgentInitializationException: Agent JAR loaded but agent failed to initialize`。

**可能原因**:
1. 旧 agent 残留：前次 attach 的 agent 线程/HTTP Server 仍占用端口
2. ByteBuddy retransform 冲突：旧 agent 的 transformer 已注册，新 agent 重复注册
3. `INSTALLED` AtomicBoolean 已被旧 agent 设为 true，新 agent 的 `compareAndSet(false, true)` 失败

**排查方向**:
1. 确认旧 agent 的 HTTP Server 是否已关闭（端口 18707 是否仍监听）
2. 检查 `INSTALLED` 标志位是否需要在新 attach 前 reset
3. 尝试重启 osp-ptp-admin 进程后再 attach

---

## 5 变更历史

### 2026-06-15 — 修复 3.1~3.4 + 新增 E2E 测试

详见 `domain-forward-bugfix.md`

### 2026-06-15 — 删除 pointcut，仅保留 domain forward

| 文件 | 变更 |
|------|------|
| `Pointcut.java` | **删除** |
| `PointcutTest.java` | **删除** |
| `JrunmockAgent.java` | 删除 pointcut 分支、`pointcutClassNameMatch()` 方法 |
| `MockRule.java` | 删除 `pointcut`/`parsedPointcut` 字段及 getter |
| `RuleLoader.java` | forward 规则校验改为 `requires domain` |
| `RuleRegistry.java` | `matchesForward` 删除 pointcut 分支及 fallback；`candidates` 简化 |
| `TypeMatchCache.java` | `Entry`/`put` 删除 pointcut 参数 |
| `MockRuntimeTest.java` | forward 测试从 pointcut 构造改为 domain 构造 |
| `localcall.ts` | `generateForwardRule` 删除 `pointcut: null` |
| `mock-script-store.ts` | forward 校验改为 `requires domain` |
| 4 个 `.mock.json` | 删除 pointcut 字段/规则 |

### 2026-06-15 — Bug3+4 修复（历史，已合并）

| 文件 | Bug | 变更 |
|------|-----|------|
| `JsonBridge.java` | 3 | Jackson fallback + 标量 shortcut + isInstance shortcut |
| `RuleLoader.java` | 4 | `maxHits < 0` 才报错 |
