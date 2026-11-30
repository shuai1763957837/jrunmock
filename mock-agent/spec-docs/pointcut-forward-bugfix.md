# Pointcut Forward 规则修复报告

> 分支: `feat/unify-oma-mock-protocol`
> 日期: 2026-06-15
> 涉及模块: `jruntime-ctl/mock-agent`

---

## 1 背景

JRC Mock Agent 支持两种 forward 规则路由方式：

| 路由方式 | 字段 | 匹配机制 |
|---------|------|---------|
| domain | `"domain": "osp-ptp-admin.vip.vip.com"` | 通过 `DomainMatcher` 解析 OSP Client 注解，精确匹配 domain |
| pointcut | `"pointcut": "execution(* com.x.Service.*(..))"` | 通过 AspectJ 风格表达式匹配类+方法 |

**domain 规则**完整且成熟：`shouldTransformForwardByClass()` 匹配成功后调用 `TYPE_MATCH_CACHE.put()` 缓存结果，热路径 `RuleRegistry.matchesForward()` 直接查缓存，O(1) 完成匹配。

**pointcut 规则**是新功能，存在多个缺陷导致正确性和性能问题。

---

## 2 问题清单

### Bug 1 — Pointcut 规则未写入 TypeMatchCache（高严重度）

**位置**: `JrunmockAgent.shouldTransformForwardByClass()` pointcut 分支

**现状**: domain 分支匹配成功后调用 `TYPE_MATCH_CACHE.put(className, ruleId, ospInterface, domain, null)`，pointcut 分支仅做 `return pc.matchesType(typeNames)`，**不缓存**。

**影响**:
- 热路径 `RuleRegistry.matchesForward()` 每次调用都发现 `cache.find() == null`
- 被迫走 fallback 路径（L93-104），每次重新解析 pointcut 表达式 + 重建 Pattern
- 对高频调用方法，造成不必要的 CPU 开销

**修复**: pointcut 匹配成功时调用 `TYPE_MATCH_CACHE.put(className, rule.getId(), null, null, pc)`，缓存预解析的 `Pointcut` 对象。

### Bug 2 — Fallback 用 singleton(className) 丢失接口匹配（高严重度）

**位置**: `RuleRegistry.matchesForward()` L98

**现状**:
```java
if (pc.matchesType(java.util.Collections.singleton(className))) {
```

`Pointcut.matchesType()` 设计接收 `Set<String> assignableTypeNames`（类 + 父类 + 所有接口的 binary name），但 fallback 只传入单个 className。

**影响**: pointcut 表达式匹配接口时，实现类在 fallback 路径无法命中：

```
execution(* com.vip.ptp.admin.service.PtpClientService.*(..))
                                            ↑ 接口名
实现类: com.vip.ptp.admin.service.PtpClientServiceImpl
         singleton("...Impl") 不匹配 "com.vip.ptp.admin.service.PtpClientService"
```

**修复**: Bug 1 修复后，缓存会被正确填充，fallback 路径仅在类加载晚于 agent attach 的极端场景触发。fallback 自身改用 `rule.getParsedPointcut()` 避免重复解析，并添加注释说明其局限性。

### Bug 3 — JsonBridge 无 Jackson fallback 导致 /invoke 完全不可用（中严重度）

**位置**: `JsonBridge.java`

**现状**: 代码注释写 "falls back to Jackson (bundled with the agent)"，但实际只有 fastjson 路径。当应用 classpath 无 fastjson（如 ptp-admin）时：
- `toJSONString()` 抛 `IllegalStateException("no JSON serializer available")`
- `parseJson()` 抛 `IllegalStateException("no JSON parser available")`
- `/invoke` 端点完全不可用

**附加问题**:
- `toJson(Object, ClassLoader)` 对 Boolean/Number/String 标量值做 round-trip（序列化→解析为 Map），反序列化失败
- `fromJson(Object, String, ClassLoader)` 对已经是目标类型的 raw 值做二次 JSON 解析，String 参数 `"test.key"` 被当 JSON 解析失败

**修复**:
1. 新增 Jackson fallback：`tryFastjson()` 返回 false 时走 `ObjectMapper`
2. `toJson()` 对 Boolean/Number/String 标量直接返回，不走 Map round-trip
3. `fromJson()` 先检查 `targetClass.isInstance(raw)`，已匹配直接返回

### Bug 4 — maxHits=0 校验矛盾（低严重度）

**位置**: `RuleLoader.parseRule()` L92-94

**现状**:
```java
if (node.has("maxHits") && maxHits <= MockRule.UNLIMITED_MAX_HITS) {
    validation.add("maxHits must be a positive integer");
}
```

`UNLIMITED_MAX_HITS = 0`。不写 `maxHits` 时默认为 0（unlimited），但显式写 `"maxHits": 0` 却报错。

**修复**: 改为 `maxHits < UNLIMITED_MAX_HITS`（即负数才报错），0 = unlimited 合法。

### Bug 5 — Pointcut.parse() 无缓存，热路径重复解析（低严重度）

**位置**: `JrunmockAgent.shouldTransformForwardByClass()`, `RuleRegistry.matchesForward()`

**现状**: 每次调用 `Pointcut.parse(rule.getPointcut())` 都重新解析字符串、编译正则 Pattern。

**修复**: `MockRule` 新增 `parsedPointcut` 字段，构造时预解析并缓存。所有调用点改用 `rule.getParsedPointcut()`。

---

## 3 修复方案

### 3.1 Bug 1+2 — TypeMatchCache 缓存填充

```
shouldTransformForwardByClass() pointcut 分支（修复前）:
  Set<String> typeNames = DomainMatcher.assignableTypeNames(clazz);
  return rule.getPointcut().length() > 0 && Pointcut.parse(rule.getPointcut()).matchesType(typeNames);

shouldTransformForwardByClass() pointcut 分支（修复后）:
  Set<String> typeNames = DomainMatcher.assignableTypeNames(clazz);
  Pointcut pc = rule.getParsedPointcut();
  boolean matches = pc != null && pc.matchesType(typeNames);
  if (matches) {
      TYPE_MATCH_CACHE.put(className, rule.getId(), null, null, pc);
  }
  return matches;
```

关键变化：
- 使用 `rule.getParsedPointcut()` 而非 `Pointcut.parse()`，避免重复解析
- 匹配成功时 `put` 缓存，后续热路径直接查缓存
- 缓存中 `ospInterface=null, domain=null`，但 `pointcut=pc` — `matchesForward()` 可直接调用 `pc.matchesMethod()`

### 3.2 Bug 3 — JsonBridge Jackson fallback

```
toJson()     — fastjson 不可用 → Jackson writeValueAsString
parseJson()  — fastjson 不可用 → Jackson readValue
toJSONString — fastjson 失败  → jacksonSerialize()
fromJson()   — 先检查 targetClass.isInstance(raw)，命中直接返回
toJson()     — Boolean/Number/String 标量直接返回，不走 Map round-trip
```

### 3.3 Bug 4 — maxHits 校验

```java
// 修复前: maxHits <= 0 报错（0 = unlimited 被误拒）
if (node.has("maxHits") && maxHits <= MockRule.UNLIMITED_MAX_HITS)

// 修复后: 仅负数报错（0 = unlimited 合法）
if (node.has("maxHits") && maxHits < MockRule.UNLIMITED_MAX_HITS)
```

### 3.4 Bug 5 — Pointcut 预解析

```java
// MockRule 新增字段
private final Pointcut parsedPointcut;

// 构造函数中预解析
this.parsedPointcut = pointcut != null && !pointcut.trim().isEmpty()
    ? Pointcut.parse(pointcut) : null;

// 调用点统一使用
public Pointcut getParsedPointcut() { return parsedPointcut; }
```

---

## 4 变更文件清单

| 文件 | Bug | 变更摘要 |
|------|-----|---------|
| `JrunmockAgent.java` | 1+2+5 | pointcut 分支：缓存匹配结果 + 使用 `getParsedPointcut()` |
| `RuleRegistry.java` | 2+5 | fallback 使用 `rule.getParsedPointcut()` 替代 `Pointcut.parse()` |
| `JsonBridge.java` | 3 | 新增 Jackson fallback；`toJson()` 标量 shortcut；`fromJson()` isInstance shortcut |
| `RuleLoader.java` | 4 | `maxHits < 0` 才报错 |
| `MockRule.java` | 5 | 新增 `parsedPointcut` 字段 + `getParsedPointcut()` 方法 |
| `RuleLoaderTest.java` | 4 | 测试用例 `maxHits: 0` → `maxHits: -1` |

---

## 5 E2E 验证结果

### 第二轮（2026-06-15 进程重启后）

| # | 验证项 | 结果 | 证据 |
|---|--------|------|------|
| 1 | Agent attach JDK 8 (Tomcat) | ✅ | PID 5660, port 19323 |
| 2 | Agent attach JDK 21 (Spring Boot) | ✅ | PID 47044, port 18707 |
| 3 | TypeMatchCache 缓存填充 — pointcut 规则 | ✅ | `PtpClientService` 缓存为 `forward-ptpclient-pointcut`，pointcut 字段非 null |
| 4 | TypeMatchCache 缓存填充 — domain 规则 | ✅ | 13 个类缓存，含 CGLIB 代理类，domain=`osp-ptp-admin.vip.vip.com` |
| 5 | Pointcut 预解析缓存 | ✅ | 缓存 Entry 中 `pointcut.execType`=预编译 Pattern，非字符串 |
| 6 | Jackson fallback — Boolean 返回 | ✅ | `CategoryService.isCategoryPathMapInitialized()` → `{"ok":true,"result":false,"resultType":"boolean"}` |
| 7 | Mock 规则加载 (3 条) | ✅ | forward-pointcut + mock-return + forward-domain 全部加载 |
| 8 | /reload 热更新 | ✅ | 规则变更后 reload 成功，ruleCount=3 |

### 第一轮（历史）

| # | 验证项 | 结果 | 证据 |
|---|--------|------|------|
| 1 | Agent attach JDK 8 (Tomcat) | ✅ | PID 43776, port 18663 |
| 2 | Agent attach JDK 11+ (Spring Boot) | ✅ | PID 43696, port 18900 |
| 3 | Jackson fallback — Boolean 返回 | ✅ | `/invoke` → `{"ok":true,"result":true,"resultType":"boolean"}` |
| 4 | Jackson fallback — scalar shortcut | ✅ | Boolean 不再尝试反序列化为 Map |
| 5 | maxHits=0 规则加载 | ✅ | `"maxHits": 0` 不再报错 |
| 6 | Pointcut 预解析 | ✅ | `getParsedPointcut()` 构造时即解析 |
| 7 | Pointcut forward 匹配（正常 Java 调用路径） | ✅ | Spring @Scheduled 任务触发 7 次命中 |
| 8 | Forward fallback 行为 | ✅ | 远端不可达时 fallback 返回原始值 |
| 9 | 单元测试 | ✅ | 35/35 通过 |

### 需正常流量验证

| # | 验证项 | 原因 |
|---|--------|------|
| 1 | Mock 规则拦截返回替换 | JDK 8 `Method.invoke()` 不触发 ByteBuddy advice；JDK 21 Arthas vmtool 超时未能注入 SpringContextBridge |

**说明**:
- Bug1+2 (TypeMatchCache 缓存) 已通过 OGNL 直接查询验证 — pointcut 规则匹配后正确写入缓存，预解析 Pointcut 对象已存储。
- Bug3 (JsonBridge Jackson fallback) 已通过 `/invoke` 端点验证 — Boolean 标量直接返回，无需 fastjson。
- Mock 拦截的代码逻辑正确性已通过单元测试覆盖。上一轮 E2E 中 Spring 定时任务通过正常 Java 调用路径命中 pointcut forward 7 次，证明 ByteBuddy advice 在正常代码路径中有效。远程调用方式（Arthas OGNL、`/invoke`、vmtool express）均使用 `Method.invoke()` 反射调用，JDK 8 的 ByteBuddy RETRANSFORMATION 模式下不触发 advice。
- CAS 登录需 RSA 加密（JSEncrypt 库），curl 无法完成；chrome-live-bridge auth-fetch 超时。需手动浏览器登录后获取 CLB cookie 触发正常 Spring MVC 流量。

---

## 6 遗留项

1. **JDK 8 反射调用不触发 advice**: 这是 ByteBuddy + JDK 8 的已知限制，非本修复范围。建议后续在 `/invoke` 端点中增加直接调用 mock 决策的路径（绕过 ByteBuddy，在 HTTP handler 层直接调用 `MockRuntime.decide()`），作为 JDK 8 的兼容方案。

2. **Fallback 路径接口匹配不完整**: Bug 1 修复后，fallback 仅在类加载晚于 agent attach 时触发。fallback 仍用 `singleton(className)`，接口匹配不可靠。可通过在 `retransformActiveRules()` 中补充延迟加载类的缓存填充来根治。
