# jrunmock

面向 agent、脚本和人工调试的运行态 JVM mock 工具。命令是 `jrunmock`，提供本地 mock-agent 规则注入、JDWP remote-mock/remote-watch、通用本地调用转发（localcall）和中文 Web 管理台，适合把 mock 调试接入自动化流程。中间件特定的转发通过插件扩展，见 `docs/plugins.md`。本仓库以 Apache-2.0 授权。

## 能力边界

| 场景 | 推荐入口 | 说明 |
| --- | --- | --- |
| 找 JVM 目标 | `jrunmock list` | 先拿稳定 `pid`，后续命令显式传同一个 `--pid`。 |
| 本地/预发 mock | `jrunmock web` 或 `jrunmock mock` | `jrunmock web` 提供中文管理台；`jrunmock mock` 适合脚本化控制。 |
| 远程低频 mock | `jrunmock remote-mock` | 通过已有 JDWP debug 端口临时 mock，不 attach agent。 |
| 远程低频观测 | `jrunmock remote-watch` | 通过已有 JDWP debug 端口观测远程方法的入参和返回值。 |
| 本地调用转发 | `jrunmock localcall` | 按 domain/channel 把 caller 对 provider 的调用就地改道到本地 provider JVM。 |
| CLI 回调服务 | `jrunmock bridge` / `jrunmock web` | 供 mock-agent 内 cli 类规则与 IDEA 插件回调本机 CLI。 |

## 运行前提

- Node.js `>= 20`
- JDK，且 `java`、`jps` 在 `PATH` 中可用
- 建议安装 `javac`，否则 remote-mock helper 编译不可用
- Mock agent 兼容目标为 JDK 8-21

## 安装

全局安装：

```bash
npm install -g jrunmock
```

本地开发链接：

```bash
npm install
npm link
```

## 快速开始

先列 JVM，选择目标 `pid`：

```bash
jrunmock list
```

查看帮助：

```bash
jrunmock --help
jrunmock mock --help
jrunmock remote-mock --help
```

## Web 管理台

`jrunmock web` 启动本地中文管理台，用于在线扫描 JVM、挂载 mock-agent、编辑 `.mock.json`、启停规则、查看命中指标和 remote-mock 会话快照。

```bash
jrunmock web
jrunmock web --port 18680
```

启动成功后终端会输出本地地址：

```text
http://127.0.0.1:18680
```

使用方式：

1. 打开 `jrunmock web` 输出的 URL。
2. 点击「扫描」选择目标 JVM。
3. 填写脚本目录，例如 `/opt/jrunmock/scripts` 或 `D:\jmock\mock-scripts`。
4. 点击「挂载」把 mock-agent attach 到目标 JVM。
5. 在「Mock 脚本」中新建或编辑 `.mock.json`。
6. 点击「保存」校验脚本，再对目标点击「重载」生效。
7. 通过「规则」「指标」「远程会话」确认是否命中、失败或超时。

安全边界：

- Web 只监听 `127.0.0.1`。
- Host 只允许 `127.0.0.1` 和 `localhost`。

## Mock agent

Mock agent 面向本地、测试和预发验证。规则文件统一使用 `.mock.json` 后缀。

agent jar 解析顺序（单一优先规则，后者只在前者不存在时使用）：

1. 环境变量 `JRUNMOCK_MOCK_AGENT_JAR`（或 `JM_MOCK_AGENT_JAR`）（已设置但文件不存在时直接失败，不会静默回落）
2. 随 npm 包发布的 `mock-agent/target/jrunmock-agent.jar`（`package.json` 的 `files` 字段只收录这一份）
3. 本地未跟踪的 `vendor/jrunmock-agent/jrunmock-agent.jar`（仅作开发机回落，不随包发布）


脚本目录示例：

```text
/opt/jrunmock/scripts
D:\jmock\mock-scripts
```

示例 `.mock.json`：

```json
[
  {
    "id": "pricing-return",
    "className": "com.example.PricingService",
    "method": "resolvePrice",
    "parameterTypes": ["java.lang.String"],
    "when": "args[0] == 'vip'",
    "returns": {
      "skuId": 123456,
      "price": 19900,
      "currency": "CNY"
    },
    "enabled": true,
    "priority": 10
  },
  {
    "id": "pricing-timeout",
    "className": "com.example.PricingService",
    "method": "resolvePrice",
    "parameterTypes": ["java.lang.String"],
    "throws": {
      "className": "java.lang.RuntimeException",
      "message": "mock timeout"
    }
  }
]
```

规则说明：

| 字段 | 说明 |
| --- | --- |
| `id` | 规则唯一 ID，可用于启停。 |
| `className` | 目标类全限定名。 |
| `method` | 目标方法名。 |
| `parameterTypes` | 参数类型列表；重载方法必须精确填写。 |
| `when` | 可选条件：原子式 `args[index] == literal`、`instance.field == literal`，可用 `&&` / `||` 与括号组合。 |
| `whenAll` | 可选字符串数组，全部命中才匹配；与 `when` 同时成立。 |
| `whenAny` | 可选字符串数组，命中其一即可；与 `when` / `whenAll` 同时成立。空数组忽略。 |
| `returns` | 命中后返回的 mock 值。 |
| `throws` | 命中后抛出的异常配置。 |
| `script` | 可选 MVEL 决策脚本，形如 `{ "mvel": "...", "timeoutMs": 5000, "onTimeout": "throw" }`。`onTimeout`：`throw`(默认，不回落原方法) / `fallback` / `return`。脚本在线程池执行（`scriptPoolSize` / `JRUNMOCK_SCRIPT_POOL_SIZE`）。 |
| `enabled` | 是否启用，默认启用。 |
| `priority` | 匹配优先级，整数。 |
| `maxHits` | 可选正整数，达到命中上限后放行原方法；本地未配置时不限次，remote 未配置时使用 `--max-hits` 默认值。 |

目标 JVM 启动时加载 agent：

```bash
java -javaagent:mock-agent/target/jrunmock-agent.jar=scriptDir=/opt/jrunmock/scripts -jar app.jar
```

运行中 attach 和管理：

```bash
jrunmock mock attach --pid 12345 --script-dir /opt/jrunmock/scripts
jrunmock mock attach --pid 12345 --script-dir /opt/jrunmock/scripts --port 18663
jrunmock mock reload --pid 12345
jrunmock mock list --pid 12345
jrunmock mock enable --pid 12345 --id pricing-return
jrunmock mock disable --pid 12345 --id pricing-timeout
# 按 id 从运行时移除，并记入脚本目录 .jmock-rule-state.json；磁盘 .mock.json 不会被删
# POST /delete  { "id": "pricing-timeout" }
jrunmock mock reset --pid 12345
```

补充说明：

- `attach` 会写入 `~/.jrunmock/mock-agent-<pid>.json`（仅 pid/port/script_dir 等运行状态，不是规则真源），后续 `list/reload/enable/disable/reset` 复用该状态。
- 规则定义以脚本目录中的 `.mock.json` 为准。`/enable`、`/disable`、`/delete` 写入同目录 `.jmock-rule-state.json`，`/reload` 先读磁盘规则再套用该覆盖层，因此启停和按 id 删除在 reload 后仍然生效。覆盖层优先于磁盘里的 `enabled` 字段。`/delete` 不删除 `.mock.json`。
- 正式脚本库约定为 `~/.jrunmock/projects/<project>/`。`~/.jrunmock/mock-scripts/pid-<pid>/` 只是 localcall 未指定 `--project` 时的临时工作区，不要当作归档目录。
- mock-agent HTTP 控制面只绑定 `127.0.0.1`，无鉴权，仅本机可访问。
- `reload` 会重新读取脚本目录并套用 `.jmock-rule-state.json`，再触发已激活规则的 retransform。
- `list` 返回规则与命中统计，Web 管理台还会调用 `/metrics` 展示指标。
- `/health` 返回 `spring_context` 字段，表示 agent 是否已在目标 JVM 内捕获 Spring ApplicationContext。

## Remote mock

Remote mock 面向短期、低频、远程调试。远程 JVM 已开放的 JDWP debug 端口是前提；`jrunmock remote-mock` 通过本地 JDI helper 连接该端口，注册短生命周期隐藏方法进入事件，命中精确 `className + method + parameterTypes` 后按统一 `.mock.json` 规则执行 `returns`、`throws` 或 `script.mvel` 决策。

特点：

- 不 attach mock-agent。
- 不要求用户在 IDEA 手工下断点。
- 会在会话结束后清理 JDWP event requests。
- 会话结果会写入 `~/.jrunmock/remote-mock/<session_id>.json`，可在 Web 管理台查看。

规则文件模式：

```bash
jrunmock remote-mock --host 10.190.132.20 --port 10188 --rules ./remote.mock.json
```

默认值：

| 参数 | 默认值 | 说明 |
| --- | --- | --- |
| `--max-hits` | `1` | 规则未写 `maxHits` 时的默认命中上限。 |
| `--ttl-seconds` | `300` | 会话生命周期。 |
| `--timeout-ms` | `3000` | helper 与 MVEL 决策超时。 |

常见误用：

- 同一个 JDWP 端口同时连接 IDEA 和 `jrunmock remote-mock`。
- 省略 `parameterTypes` 导致重载方法无法精确区分。
- 把 remote-mock 用在高频入口或长期稳定 mock 场景。

## Localcall（本地调用转发）

`jrunmock localcall` 可以把 caller JVM 对另一进程的调用改道到本机 provider JVM。核心支持通用的 peer / `/invoke` 转发；`--domain` / `--channel` 等中间件发现能力需要安装 CLI 插件，未安装时会明确报错。

```bash
jrunmock localcall enable --domain example.service
jrunmock localcall status
jrunmock localcall disable --domain example.service --from-pid 111
```

注意：

- 两端 JVM 都需要先 attach mock-agent。
- 没有入口流量的后台 JVM，请用 `-javaagent:mock-agent/target/jrunmock-agent.jar` 方式启动目标。
- 未指定 `--project` 时，localcall 仍把生成规则写到临时目录 `~/.jrunmock/mock-scripts/pid-<pid>/`；正式脚本请放在 `~/.jrunmock/projects/<project>/`。
- 插件加载方式见 `docs/plugins.md`。

## Cli bridge

`jrunmock bridge` 单独启动 CLI 回调服务（默认 `127.0.0.1:37042`）；`jrunmock web` 启动时会顺带启动它。mock-agent 内 cli 类 mock 规则（`{"cli": {"command": "...", "bridgePort": 37042}}`）与 IDEA 插件通过 `POST /cli-exec` 回调本机命令。

```bash
jrunmock bridge
jrunmock bridge --port 37042
```

## 环境变量

环境变量以 `JRUNMOCK_*` 为准；为兼容旧习惯，未设置时也会读取对应的 `JM_*`。

| 变量 | 说明 |
| --- | --- |
| `JRUNMOCK_JAVA_PATH` | 显式指定 `java` 可执行文件。 |
| `JRUNMOCK_ATTACH_TIMEOUT_SECONDS` | mock-agent attach 超时秒数。 |
| `JRUNMOCK_STATE_DIR` | 状态目录，默认 `~/.jrunmock`。 |
| `JRUNMOCK_MOCK_AGENT_JAR`（或 `JM_MOCK_AGENT_JAR`） | 显式指定 mock-agent jar。 |
| `JRUNMOCK_MOCK_SCRIPT_DIR` | 默认 mock 脚本目录，默认 `<cwd>/mock-scripts`。 |
| `JRUNMOCK_MOCK_PORT` | mock-agent 控制端口；未设置时按 `18663 + pid % 1000` 推导，结果等于 Web 默认口 `18680` 时改用 `18681`；端口被占用时由 agent 顺延，并以状态文件中的实际端口为准。 |
| `JRUNMOCK_WEB_PORT` | Web 管理台端口，默认 `18680`。 |

## 开发

```bash
npm install
npm run build
npm test
npm pack
```

构建内容：

- `npm run build:mock-agent` 编译 `mock-agent/target/jrunmock-agent.jar`
- `tsup` 产出 `dist/cli.js`
- `scripts/copy-web-assets.cjs` 复制 `src/web/*` 到 `dist/web/*`

仓库自带 Java fixture 位于 `demo/java-demo/`。

## 安全边界

- `jrunmock mock` 会通过 mock-agent 改变命中调用的返回或异常。
- `jrunmock remote-mock` 会通过 JDWP 暂停命中线程并注入返回或异常，只适合短期低频调试。
- `jrunmock localcall` 会改道本机 JVM 间的服务调用。
- 在生产环境使用前，应先确认目标进程、mock 规则范围和回滚方式。
