# JMock 本地调用增强 — 实现状态报告

**日期**: 2026-06-13
**分支**: `local-call-design`
**状态**: G5 冒烟测试 — 基础设施验证通过，ByteBuddy 拦截待实机确认

---

## 1. 目标

本地同时启动 `ptp-admin` (caller) 与 `osp-ptp-admin` (provider)，通过 forward 规则开启本地调用转发。
ptp-admin 调用 `PtpAdminServiceClient.createSingleTag()` 时，ByteBuddy 拦截 → ForwardClient HTTP 调 provider mock-agent `/invoke` → `PtpAdminServiceImpl` 在本地执行，绕过远程 OSP RPC。

## 2. 任务进度

| 组 | 状态 | 说明 |
| --- | --- | --- |
| G0 框架前置确认 | ✅ 完成 | OspServiceClient 可继承；@processor @Retention(RUNTIME)；无静态 ctx holder |
| G1 切点引擎与数据模型 | ✅ 完成 | Pointcut + DomainMatcher + ForwardSpec + TypeMatchCache + MockRule 扩展 + RuleLoader 扩展 |
| G2 transform/decide 接线 | ✅ 完成 | JrunmockAgent + RuleRegistry + MockRuntime 转发分支 |
| G3 跨 JVM 调用与 /invoke | ✅ 完成 | ForwardClient + JsonBridge + SpringContextBridge + SpringContextLocator + MockHttpServer /invoke 端点 |
| G4 CLI localcall | ✅ 完成 | localcall.ts enable/disable/status + cli.ts 注册 + invokeBean() |
| G5 冒烟测试 | 🔄 部分通过 | provider /invoke ✅；caller attach ✅；forward 规则加载 ✅；ByteBuddy 拦截待确认 |

## 3. 本次变更 (2026-06-13 v2)

| 文件 | 变更 |
| --- | --- |
| `ForwardException.java` | **新增** — 业务异常专用异常类，ForwardClient 抛出、decideForward 捕获 |
| `ForwardClient.java` | **改** — exceptionClass 分支改为抛出 ForwardException（原返回 MockDecision 对象） |
| `ForwardSpec.java` | **改** — 新增 channel 字段（"bean"/"arthas"/"local"，默认 "bean"） |
| `MockRuntime.java` | **改** — decideForward 新增 ForwardException catch 分支：重建业务异常并传播 |
| `RuleLoader.java` | **改** — 解析 forward.channel 字段，校验值域 |
| `RuleRegistry.java` | **改** — forwardSnapshot 输出 channel |
| `localcall.ts` | **改** — 修复 caller PID 自动发现、provider port 提取、injectSpringContext 健壮性 |
| `mock-script-store.ts` | **改** — validateRule 支持 kind=forward 规则校验（domain/pointcut + forward.channel） |

## 4. 核心数据模型

### Forward 规则 (`.mock.json`)

```json
{
  "id": "localcall-osp-ptp-admin-vip-vip-com",
  "kind": "forward",
  "domain": "osp-ptp-admin.vip.vip.com",
  "pointcut": null,
  "forward": {
    "host": "127.0.0.1",
    "port": 18900,
    "timeoutMs": 10000,
    "onError": "fallback",
    "channel": "bean"
  },
  "enabled": true,
  "priority": 100
}
```

### `/invoke` 请求/响应

```
POST /invoke
{ "interface": "com.vip.api.ptpadmin.service.PtpAdminService",
  "method": "healthCheck",
  "parameterTypes": [],
  "args": [] }

200 { "ok": true, "result": {...}, "resultType": "..." }
200 { "ok": false, "exceptionClass": "...", "message": "..." }
```

## 5. 端到端验证结果

### 验证环境
- **ptp-admin (caller)**: PID 39648, JDK 1.8.0_202, Tomcat 8.5.91, port 8081
- **osp-ptp-admin (provider)**: PID 32776, JDK 21, Spring Boot, mock-agent port 18900

### 验证项

| 步骤 | 命令 | 结果 |
| --- | --- | --- |
| 1. Provider mock-agent attach | `jm mock attach --pid 32776 --port 18900` | ✅ 成功 |
| 2. Provider /health | `curl :18900/health` | ✅ `{"ok":true,"status":"UP"}` |
| 3. Provider /invoke healthCheck | `curl -X POST :18900/invoke` | ✅ `{"ok":true,"result":{"status":{"code":"UP"}}}` |
| 4. Caller mock-agent attach | `jm mock attach --pid 39648` | ✅ 成功，port 19311 |
| 5. Forward 规则写入 + reload | `curl -X POST :19311/reload` | ✅ ruleCount:1 |
| 6. Caller /health | `curl :19311/health` | ✅ `{"ok":true,"status":"UP"}` |
| 7. Caller metrics | `curl :19311/metrics` | ⚠️ count:0（无拦截） |
| 8. Arthas attach to caller | `jm exec --pid 39648` | ❌ 超时（JDK 8 + Tomcat 兼容问题） |
| 9. 触发 ptp-admin 业务调用 | `curl :8081/api/*` | ⚠️ 302（需登录认证） |

### 待确认: ByteBuddy 拦截

caller 端 metrics = 0 的可能原因：
1. ByteBuddy transformer 降级到 REDEFINITION 模式（仅拦截 attach 后新加载的类），而 OSP client 类在 attach 前已加载
2. ByteBuddy transformer 完全降级到 HTTP-only 模式
3. OSP client 类尚未被任何业务调用触发加载

**确认方法**: 需要在 ptp-admin 的 IntelliJ IDEA console 中查看 `[jmock-agent]` 开头的 stderr 输出，确认 transformer 安装策略（RETRANSFORMATION / REDEFINITION / HTTP-only）。

**如确认 transformer 降级**: 需要重启 ptp-admin，在 JVM 启动参数中预加载 mock-agent（`-javaagent:` 方式），确保 ByteBuddy 以 RETRANSFORMATION 模式安装。

## 6. 构建验证

| 验证项 | 结果 |
| --- | --- |
| `mvn compile` | ✅ 30 source files compiled |
| `mvn test` (22 tests) | ✅ 全部通过 |
| `npm run build` | ✅ tsup + mock-agent package 成功 |

## 7. 已知问题

| 问题 | 影响 | 状态 |
| --- | --- | --- |
| JDK 8 + Tomcat 下 ByteBuddy transformer 可能降级 | forward 拦截不生效 | 待确认：需查看 ptp-admin stderr 日志 |
| Arthas attach to JDK 8 Tomcat 超时 | 无法通过 CLI 在 caller 端执行诊断命令 | 非阻塞（不影响运行时） |
| ptp-admin 所有 API 需登录认证 | 无法通过 curl 触发 OSP 调用 | 需浏览器登录后获取 cookie |
| Git Bash $HOME 路径转换导致 script-dir 错误 | `~` → `/d/Users/...` 被 Java 解析为 `d:\d\Users\...` | 使用 Windows 绝对路径规避 |

## 8. 下一步

1. **确认 ByteBuddy transformer 状态**: 在 IntelliJ IDEA console 查看 `[jmock-agent]` 输出
2. **如 transformer 降级到 REDEFINITION**: 重启 ptp-admin 并使用 `-javaagent` 参数预加载
3. **触发业务调用**: 通过浏览器登录 ptp-admin，手动触发任一 OSP 调用
4. **验证 forward**: 检查 caller metrics 和 provider 日志
