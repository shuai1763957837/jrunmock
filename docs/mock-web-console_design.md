# JMock Mock 本地 Web 管理站点 — 技术方案

> 状态:已实施 · 日期:2026-06-08 · 范围:`jruntime-ctl`

## 1. Context(背景与目标)

当前 JMock 提供两套 mock 机制,但**均无管理与可观测能力**,用户无法感知"是否被 mock、是否运行、命中几次、传了什么参数",脚本资产(`*.mock.json`)也只能靠手工编辑文件:

| mock 机制 | 注入方式 | 决策载体 | 生命周期 | 现有可观测性 |
| --- | --- | --- | --- | --- |
| `jrunmock mock`(本地) | JVM Attach + ByteBuddy 字节码增强 | `*.mock.json` 静态规则 | 常驻(目标 JVM 内 HTTP 控制面) | 仅 `/health` + `/rules` 配置态,**无命中遥测** |
| `jrunmock remote-mock`(远程) | JDWP 断点 + `forceEarlyReturn` | 统一 `*.mock.json` 静态规则 / MVEL 决策 | 一次性会话(ttl 后退出) | `applied/timeout/failed` 仅存活于本次 stdout,**进程退出即无痕** |

**目标**:提供一个**本地 Web 站点**,在线完成 mock 运行态查看、规则控制、脚本资产编辑,取代零散的 CLI 子命令式管理。

**根因定位**:

- 本地:`MockRuntime.decide()` 命中后直接返回 `MockDecision`,决策点**无任何 side-effect 记录**(`mock-agent/.../MockRuntime.java:18`)。`/rules` 反映"配置态"而非"运行态"。
- 远程:`runRemoteMock` 收集的 `stats` 仅塞进单次 CLI 返回值,无持久化(`src/remote-mock.ts:427`)。

## 2. 关键决策记录

| 决策点 | 选定方案 | 否决项与理由 |
| --- | --- | --- |
| 演进策略 | **方案 B:完全重构 Web 管理面**(内部重塑 web/api/script/metrics/snapshot 边界,CLI 入口保持兼容) | 方案 A 兼容式修改:风险低但会把 Web 逻辑继续堆叠在零散 CLI 子命令上 |
| 命中遥测深度 | **计数 + 最近命中样本**(hitCount/first/lastHitAt + 环形缓冲最近 N 条:入参快照+线程+时间+outcome) | 纯计数:回答不了"传了什么参数" |
| 遥测管理面归属 | **Web 管理面统一聚合**(agent `/metrics` + remote 快照 + script-store + REST API) | daemon 统一中枢:会扩大 net socket 协议与 idle TTL 耦合 |
| 远程会话可观测 | **会话快照落地**(run 结束写 state-dir,Web 提供 list/show) | JDWP 常驻化:需把 JDI 连接收归 daemon,风险最高 |
| Web 前端技术栈 | **零依赖原生 HTML/JS**(单 `index.html` + `app.js` + `style.css`) | Vite+React/Vue:与纯 CLI、commonjs、tsup 单包调性冲突,引入数十 MB 依赖 |
| Web 后端承载 | **新增独立 `jrunmock web` 进程**(node:http) | daemon 内嵌 HTTP:破坏其纯 net socket 边界,与 idle TTL/鉴权耦合 |
| Web 访问控制 | **无登录,固定本机访问**(`127.0.0.1` 绑定 + Host 校验) | token 登录已删除;本机启动场景以本机网络边界保证安全 |
| 路径安全 | **realpath + path.relative** | 单纯 `resolve().startsWith()` 存在前缀与符号链接逃逸风险 |
| 规则校验 | **TS 侧对齐 Java RuleLoader 核心规则** | 直接调用 Java 校验链路过重;仅 JSON 校验会让非法规则落盘 |

> 工作区现状核实:`jruntime-ctl` 及兄弟项目均为 Node CLI,无任何前端框架(无 `.vue/.tsx/.jsx/.svelte`)。故"风格一致"无前端基线可依,新建轻量基线即可,避免引入重型构建链。

## 3. 架构总览

```
┌─────────────────────────────────────────────────────────────────────┐
│ 浏览器 (127.0.0.1:18680)  零依赖 SPA: index.html + app.js + style.css │
└───────────────┬─────────────────────────────────────────────────────┘
                │ fetch REST /api/*   (仅 127.0.0.1)
                ▼
┌─────────────────────────────────────────────────────────────────────┐
│ jrunmock web 进程 (web-server.ts, node:http)        ← 新增,独立生命周期   │
│  ├─ 静态资源: GET / , /app.js , /style.css   (从 dist/web 读)         │
│  ├─ /api/targets      列 JVM 进程         → listJavaProcesses()       │
│  ├─ /api/mock/:pid/*  本地运行态/控制     → mock-agent-client(复用)  │
│  ├─ /api/scripts/*    .mock.json CRUD     → mock-script-store(新增)  │
│  └─ /api/remote/*     远程会话历史        → remote-mock 快照(复用)  │
└───────┬──────────────────────────┬──────────────────────────────────┘
        │ HTTP 复用                │ 读写文件
        ▼                          ▼
  各目标 JVM 内 MockHttpServer   mock_script_dir / state-dir
  (/rules /metrics /enable...)   (*.mock.json , remote-mock/*.json)
```

### 复用关系(不重写已有逻辑)

| Web 后端调用 | 复用的既有模块 |
| --- | --- |
| 目标进程发现 | `java-utils.listJavaProcesses()`(`src/java-utils.ts:301`) |
| mock 运行态/控制 | `mock-agent-client.ts`(list/metrics/enable/disable/reload/reset/health) |
| mock 端点解析 | `mock-agent-attach.resolveMockAgentEndpoint()` |
| mock attach | `mock-agent-attach.attachMockAgent()` |
| remote 会话历史 | remote-mock 快照 list/show(阶段0 产出) |

## 4. 前置依赖(实施顺序硬约束)

```
⚠ Web 的"运行态查看"价值完全依赖遥测能力(agent /metrics + remote 快照)。
  否则页面只能显示"配置态",仍回答不了"是否被命中"。

  阶段0  = mock 遥测核心(Java) + remote 快照落地        ← Web 数据基础
  阶段1+ = 本 Web 站点

  若要先看到页面:可先做"控制 + 脚本编辑"(不依赖遥测),
  "命中查看"随阶段0 落地后接入。
```

### 阶段0:遥测能力(Web 的数据基础)

**命中遥测 metrics JSON 契约**(agent `GET /metrics` 响应):

```jsonc
{
  "count": 2,
  "metrics": [
    {
      "id": "pricing-return",
      "hitCount": 12,
      "firstHitAt": 1733560000123,
      "lastHitAt": 1733560050456,
      "recent": [
        { "at": 1733560050456, "thread": "http-nio-8080-exec-3",
          "args": ["1001", "\"SH\""], "outcome": "return" }
      ]
    }
  ]
}
```

`recent` = 每规则环形缓冲,默认保留最近 N=20 条;`outcome ∈ return|throw`。

**remote 会话快照契约**(`~/.jmock/<session>/remote-mock/<sid>.json`):

```jsonc
{
  "session_id": "<finishedAt36>-<rulesHash>",
  "host": "...", "port": 5005, "rule_count": 1,
  "started_at": 0, "finished_at": 0,
  "applied": [{ "rule_id": "", "action": "return", "hit": 1 }],
  "timeouts": [], "failures": [],
  "rules": [{ "id": "", "className": "", "method": "", "parameterTypes": [] }]
}
```

阶段0 Java 改动:

| 文件 | 动作 | 说明 |
| --- | --- | --- |
| `MockMetrics.java` | 新增 | ruleId→{LongAdder cnt, first/last, 环形样本缓冲};命中记录;snapshot 导出 |
| `MockRuntime.java` | 改 | decide 命中后 `metrics.record(id,args,outcome)`;args 经**安全 toString + 截断** |
| `MockHttpServer.java` | 改 | +`GET /metrics`;`/rules` 合并 hit 字段;`/reset` 同步 `metrics.clear()` |
| `RuleRegistry.java` | 改 | replace 按 id 保留存活计数、剔除已删;reset 清空 metrics |
| `JrunmockAgent.java` | 改 | 装配 `MockMetrics` 注入 runtime/server |

阶段0 TS 改动:`remote-mock.ts` 增快照写入、`listRemoteMockSessions`、`showRemoteMockSession`;`mock-agent-client.ts` 增 `getMockMetrics` 与结构化错误透传。

**遥测健壮性约束**(实施时 `karpathy-guidelines` + `refactor` 保障):

| 约束 | 说明 |
| --- | --- |
| 性能隔离 | decide 在目标业务线程高频执行:cnt 用 `LongAdder` 无锁,样本环形缓冲 O(1) |
| toString 安全 | 逐参数 `safeToString(arg)` 必 try-catch,异常降级 `<unprintable>`,单参截断 256,绝不破坏被 mock 的方法 |
| reload 语义 | replace 时同 id 计数延续(规则未变命中不丢),已删 id 清除;enable/disable 不动计数 |
| 访问边界 | 控制面绑定 `127.0.0.1` 无鉴权,`/metrics` 同其余端点仅本机可访问 |

## 5. 文件级改动清单(Web 站点)

### 后端 TS — 我负责(契约源头、安全、跨模块串联,核心不可拆)

| 文件 | 动作 | 说明 |
| --- | --- | --- |
| `src/web-server.ts` | 新增 | node:http 服务:静态资源 + `/api` 路由 + 仅绑 127.0.0.1 + Host 头校验 |
| `src/web-api.ts` | 新增 | 各 `/api/*` handler,复用既有 client 模块 |
| `src/mock-script-store.ts` | 新增 | `.mock.json` 安全 CRUD:列/读/写/删/TS 对齐校验 + realpath 路径穿越防御 |
| `src/cli.ts` | 改 | +`handleWeb`;`executeCli` 注册 `"web"` 分发(`src/cli.ts:1205` 一带) |
| `src/config.ts` | 改 | +`web_port` 解析 |
| `src/constants.ts` | 改 | +`DEFAULT_WEB_PORT=18680` 等 |
| `package.json` | 改 | build 增 web-server entry + 拷 web 静态资源;`files[]` 增 `dist/web` |

### 前端静态资源 — 内置 worker agent(REST 契约定死后,上下文无关)

| 文件 | 动作 | 说明 |
| --- | --- | --- |
| `src/web/index.html` | 新增 | 单页骨架:Targets / Rules / Metrics / Scripts / Remote 五区 |
| `src/web/app.js` | 新增 | 原生 ES module:fetch 封装 + 渲染 + 轮询 |
| `src/web/style.css` | 新增 | 终端风格配色(深色等宽,贴合 CLI 调性) |

### 测试 — 内置 worker agent 可拆

| 文件 | 说明 |
| --- | --- |
| `test/web-server.test.ts` | REST 路由 / 鉴权 / 路径穿越防御 |
| `test/mock-script-store.test.ts` | CRUD + 校验 + 越权路径拒绝 |

## 6. REST API 契约(前后端一致基线)

> 访问控制:站点固定绑定 `127.0.0.1`,所有 `/api/*` 与静态资源均不需要登录;Host 头仅允许 `localhost`/`127.0.0.1`。统一错误体 `{ ok:false, code, message, errors? }`,mock-agent 错误保留 `code/errors` 后透传。

| 方法 | 路径 | 行为 |
| --- | --- | --- |
| GET | `/api/targets` | `{targets:[{pid, main_class, mock_attached, endpoint}]}` |
| POST | `/api/mock/:pid/attach` | `{scriptDir?}` → `attachMockAgent` |
| GET | `/api/mock/:pid/overview` | health + rules(含 hitCount) + metrics |
| POST | `/api/mock/:pid/reload` \| `/reset` | 控制 |
| POST | `/api/mock/:pid/rule/:id/enable` \| `/disable` | 单规则开关 |
| GET | `/api/scripts` | `[{file, ruleCount, size, mtime}]` |
| GET | `/api/scripts/*path` | 单文件原文 + 解析结果 |
| PUT | `/api/scripts/*path` | `{content}` → 校验后写,返回 validation |
| DELETE | `/api/scripts/*path` | 删除 |
| GET | `/api/remote/sessions` | 历史会话列表(`session_id`/host/port/rule_count/计数摘要) |
| GET | `/api/remote/sessions/:sid` | 单会话终态快照 |

## 7. 安全设计(本地站点 ≠ 无防护)

| # | 措施 |
| --- | --- |
| ① | 固定仅绑 `127.0.0.1`,不提供 `0.0.0.0` 对外暴露模式 |
| ② | 无登录:本机启动场景直接访问;不生成 token,不读取 URL Fragment,不校验 Bearer |
| ③ | Host 头校验:仅允许 `localhost`/`127.0.0.1`,挡 DNS-rebinding |
| ④ | `.mock.json` CRUD 路径穿越防御:`realpath + path.relative`,仅允许 `*.mock.json` 后缀,拒绝符号链接逃逸 |
| ⑤ | 写入前强制 TS 侧结构校验(对齐 Java `RuleLoader` 核心字段规则),拒绝非法落盘 |
| ⑥ | CORS 不开放(无 `Access-Control-Allow-Origin`),纯同源 |

## 8. 静态资源打包(tsup 无配置文件,现状 package.json 内联命令)

```
现状 build: build:mock-agent && tsup src/cli.ts src/daemon-server.ts ...
方案:
  ① tsup entry 增 src/web-server.ts → dist/web-server.js
  ② 新增 scripts/copy-web-assets.cjs(遵 MEMORY:辅助脚本用 cjs+Node)
     复制 src/web/* → dist/web/*
  ③ package.json files[] 增 "dist/web"
  ④ web-server 静态根 = path.join(__dirname, "web")(dist 内),
     dev 回退 src/web(参照 daemon-client.resolveDaemonEntry 的 dist/src 双路径模式)
```

## 9. 任务拆分(内置子 agent)

**主 agent 负责(契约源头 + 安全 + 跨模块串联 + 兜底,不可拆)**:

```
阶段0 遥测前置(Java 核心 + remote 快照)
→ REST 契约定义 → web-server / web-api / mock-script-store(安全核心)
→ cli / config / constants / package 接线 → 联调兜底
```

**内置 worker agent 可拆(REST 契约定死后并行)**:

| 子任务 | 内容 |
| --- | --- |
| T1 | 前端静态资源(`index.html`/`app.js`/`style.css`,按契约对接 mock REST) |
| T2 | remote-mock 会话快照落地 + list/show 测试 |
| T3 | 测试(web-server 路由/鉴权/穿越防御 + mock-script-store CRUD) |

## 10. 实施阶段与验证

| 阶段 | 内容 | 可独立交付 |
| --- | --- | --- |
| 0 | Java 遥测核心 + remote 快照落地 | 是(CLI 即可见命中数据) |
| 1 | `jrunmock web` 进程 + REST + 安全 + 脚本 CRUD | 是(控制 + 编辑可用) |
| 2 | 前端五区页面 + 运行态接入遥测 | 是(完整站点) |

**验证(写入模式编译协议)**:

```
后端 Java(阶段0)→ 读 spec-docs/build.md;若仓库缺失该文件,以 `npm run build:mock-agent` / `mvn -q -f mock-agent/pom.xml package` 为编译入口
TS 全量 → npm run build (tsup + copy-web-assets) + npm test (vitest)
Web 端到端 → 启 jrunmock web,浏览器实测五区(golden path + 越权/非法 JSON 边界)
全链路 → npm run ci
```

> 后端 Java 与 TS 写入将强制叠加 `karpathy-guidelines` + `refactor`。
