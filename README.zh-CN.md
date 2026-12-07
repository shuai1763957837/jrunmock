# jrunmock

[English](README.md) | 中文

面向本地调试和自动化的运行时 JVM mock：对正在运行的 JDK 8–21 进程 attach，或用 `-javaagent` 启动，再加载 `.mock.json` 规则。

<p align="center">
  <img src="docs/demo.gif" alt="无声 11 秒宣传片：本地调试失败，然后是 jrunmock list、mock attach，以及在正在运行的 JVM 上 mock reload。" width="360">
</p>

命令行工具是 `jrunmock`，Agent 是 `jrunmock-agent.jar`（包名 `io.jrunmock`，基于 Byte Buddy）。本仓库使用 MIT 许可证。同一段无声宣传片的 16 秒版本在 [docs/demo.mp4](docs/demo.mp4)。

特定中间件的转发能力不在核心里。如果需要额外的规则类型或控制面接口，请安装 jrunmock 插件，详见 [docs/plugins.md](docs/plugins.md)。

## 环境要求

- 命令行需要 Node.js 20 或更高版本
- `PATH` 中要有带 `java` 和 `jps` 的 JDK
- 构建 Agent jar 需要 Maven 3.x
- 目标 JVM：JDK 8–21

## 从源码构建

npm 包名是 `jrunmock`（当前版本 `0.1.0`）。目前还没有发布到 npm 仓库，所以在正式发布之前，`npm install -g jrunmock` 无法使用。请从源码构建：

```bash
npm install
npm run build
# 可选：把 `jrunmock` 放到 PATH 里
npm link
```

`npm run build`（以及 `npm install` 触发的 `prepare` 脚本）会打包 `mock-agent/target/jrunmock-agent.jar`，并把命令行编译到 `dist/cli.js`。也可以用 `node dist/cli.js` 直接运行。`npm pack` 会通过 `prepack` 跑同一套构建并写出本地 tarball；这个包仍然没有发布到 npm。

只构建 Agent：

```bash
mvn -B -f mock-agent/pom.xml package
# 或
npm run build:mock-agent
```

测试：

```bash
npm test
mvn -B -f mock-agent/pom.xml verify   # 先跑单元测试，再跑进程级 AgentLifecycleIT
```

## 给编码助手使用

下面这条命令只安装官方 skill，不会安装 `jrunmock` 命令行：

```bash
npx skills add https://github.com/shuai1763957837/jrunmock
```

skill 会先检查本机有没有可用的 `jrunmock`。命令不存在或 `jrunmock --help` 失败时，它会从本 GitHub 仓库编译并安装命令行。步骤见 [skills/jrunmock/SKILL.md](skills/jrunmock/SKILL.md)。命令行还没有发布到 npm，请按 [从源码构建](#从源码构建) 编译。

## 快速开始

`jrunmock` 已经在 PATH 里之后，下面大约两分钟。命令行还没有发布到 npm，请先按 [从源码构建](#从源码构建) 编译。jrunmock 不会记住上一次的目标进程，选定进程之后的每条命令都要带同一个 `--pid`。

1. 检查命令行，再列出本机 JVM，抄下一个 pid。

```bash
jrunmock --version
jrunmock list
```

`jrunmock --version`、`-v`、`-V` 和 `version` 会打印本包 `package.json` 里的版本号。

2. 把规则放进一个目录。规则文件都必须以 `.mock.json` 结尾。把下面的示例存成 `scripts/echo.mock.json`，这个目录就是传给 `--script-dir` 的目录。类名只是示意，请改成目标进程真正运行的类。

最小规则示例：

```json
[
  {
    "id": "echo-return",
    "className": "com.example.EchoService",
    "method": "echo",
    "parameterTypes": ["java.lang.String"],
    "when": "args[0] == 'demo'",
    "returns": "mocked-echo",
    "enabled": true
  },
  {
    "id": "echo-throw",
    "className": "com.example.EchoService",
    "method": "echo",
    "parameterTypes": ["java.lang.String"],
    "throws": {
      "className": "java.lang.IllegalStateException",
      "message": "mocked failure"
    }
  }
]
```

3. attach 这个目录，再列出进程里已加载的规则。attach 时必须指定 `--script-dir`。

```bash
jrunmock mock attach --pid 12345 --script-dir ./scripts
jrunmock mock list --pid 12345
```

4. 在磁盘上改完规则后，对同一个 pid 执行 reload。目标 JVM 不用重启。

```bash
jrunmock mock reload --pid 12345
```

`returns`、`throws` 和 `script`（MVEL）彼此互斥，也和 `cli` / `forward` 互斥。需要计算返回值时用 `script`：

```json
{
  "id": "echo-script",
  "className": "com.example.EchoService",
  "method": "echo",
  "parameterTypes": ["java.lang.String"],
  "script": {
    "mvel": "['action':'return', 'value':('scripted:' + args[0])]",
    "timeoutMs": 5000,
    "onTimeout": "throw"
  }
}
```

MVEL 脚本的最后一行必须返回一个决策 Map：`['action':'return', 'value': ...]`、`['action':'throw', 'className':'...', 'message':'...']`，或 `['action':'continue']`。`script` 必须是带 `mvel` 字段的对象，不能写成裸字符串。`className`、`parameterTypes` 以及 MVEL `new` 表达式里的内部类，要用带 `$` 的二进制名（例如 `com.example.Outer$Inner`）。

也可以在启动目标进程时就加载 Agent：

```bash
java -javaagent:mock-agent/target/jrunmock-agent.jar=scriptDir=./scripts -jar app.jar
```

Agent jar 的查找顺序是：`JRUNMOCK_AGENT_JAR`（兼容别名 `JM_MOCK_AGENT_JAR`；如果设置了但文件不存在，attach 会失败），然后是构建产物 `mock-agent/target/jrunmock-agent.jar`，最后是开发机上未纳入版本库的 `vendor/jrunmock-agent/jrunmock-agent.jar`。这个 vendor 路径不会打进 npm 包。

## 规则文件

attach 会把运行时状态写到 `~/.jrunmock/mock-agent-<pid>.json`（pid、端口、规则目录）。这个文件不是规则的权威来源。规则来自已 attach 的脚本目录里的 `.mock.json` 文件。

`jrunmock mock enable`、`disable` 以及 HTTP `/delete` 接口，会在同一目录写入覆盖层 `.jmock-rule-state.json`。`/reload` 会先读磁盘上的规则，再应用这个覆盖层，因此启用、停用和删除在 reload 之后仍然有效。覆盖层优先于 JSON 文件里的 `enabled` 字段。`/delete` 不会删除 `.mock.json` 文件。`jrunmock mock reset` 只清除进程里已加载的规则，不会删除磁盘上的文件。

开源命令行没有 `--project` 参数，请显式传入 `--script-dir`。如果不指定端口，控制端口是 `18663 + pid % 1000`；如果结果和 Web 控制台默认端口 `18680` 冲突，则改用 `18681`。端口被占用时，Agent 会尝试后续端口，并把实际绑定的端口写入状态文件。

常用字段：

| 字段 | 含义 |
| --- | --- |
| `id` | 规则的唯一 id，供 enable / disable / delete 使用 |
| `className` | 目标类的全限定名 |
| `method` | 方法名 |
| `parameterTypes` | 参数类型名；用于区分重载，必须填写 |
| `when` | 可选条件：如 `args[index] == literal` 或 `instance.field == literal` 这样的原子条件，可用 `&&`、`\|\|` 和括号组合 |
| `whenAll` / `whenAny` | 可选字符串数组；需全部满足或任一满足，并与 `when` 一起生效 |
| `returns` | 要返回的值 |
| `throws` | `{ "className": "...", "message": "..." }` |
| `script` | `{ "mvel": "...", "timeoutMs": 5000, "onTimeout": "throw" }`。`onTimeout` 可以是 `throw`（默认）、`fallback` 或 `return` |
| `enabled` | 默认为 true |
| `priority` | 整数匹配优先级 |
| `maxHits` | 可选正整数；达到上限后走原方法。不设置即表示没有上限 |

Agent 不会插桩 JDK 引导类（`java.*`、`javax.*` 等）。void 方法也可以 mock：`throws` 规则仍然会抛异常，`returns` 规则会跳过原方法体。

## HTTP 控制面

Agent 只监听 `127.0.0.1`，没有鉴权，面向本机使用。`Host` 必须是 `127.0.0.1`、`localhost` 或 `[::1]`（缺少 Host 会被拒绝）。如果带了 `Origin`，它必须是回环地址。带 `Content-Type` 的 `POST` 必须是 `application/json`；不带 `Content-Type` 的客户端（包括 `jrunmock mock reset`）仍然可用。这些检查用来阻止浏览器页面通过 DNS 重绑定或跨站 POST 调用控制面。

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| `GET` | `/health` | 存活检查。包含 `spring_context`（是否已找到 ApplicationContext）和 `plugins` |
| `GET` | `/rules` | 已加载的规则和命中次数 |
| `GET` | `/metrics` | 命中指标 |
| `POST` | `/reload` | 重新读取脚本目录和覆盖层，然后 retransform。全有或全无：输入不合法时保留原规则，并返回 HTTP 400 `{ "ok": false, "code": "invalid_rules", "errors": [ ... ] }`，没有 `message` 字段 |
| `POST` | `/enable`、`/disable`、`/delete` | 请求体 `{ "id": "..." }` |
| `POST` | `/reset` | 清除进程里已加载的全部规则，恢复原行为 |
| `POST` | `/shutdown` | 取消插桩并关闭控制端口 |
| `POST` | `/invoke` | 在目标 JVM 中调用 Spring bean（见下文） |

命令行提供 attach、reload、list、enable、disable 和 reset。删除和 shutdown 只能走 HTTP。

命令行（以及使用同一套客户端的 Web 控制台）对 `/reload` 和其他变更类调用（包括 `/invoke`）最多等待 30 秒。`/health` 的超时是 2 秒。

## 通用进程间转发

核心可以把某个方法拦截下来，再 POST 到另一个 Agent 的 `/invoke`。两个进程都需要加载 mock Agent。使用 `forward.mode` 为 `invoke` 或 `peer`，并指定 `className`，不需要插件。

```json
{
  "id": "fwd-greet",
  "kind": "forward",
  "className": "com.example.Client",
  "method": "greet",
  "parameterTypes": ["java.lang.String"],
  "forward": {
    "host": "127.0.0.1",
    "port": 19663,
    "timeoutMs": 5000,
    "onError": "throw",
    "channel": "bean",
    "mode": "invoke",
    "interface": "com.example.GreetingService"
  }
}
```

`channel` 可以是 `bean`（默认）或 `local`。`onError` 可以是 `throw` 或 `fallback`。如果规则设置了 `domain`，或使用了只有插件才实现的 `forward.mode`，`/reload` 会返回明确错误，而不会被忽略。

`jrunmock localcall` 是命令行的扩展点。没有插件时，这条命令会提示 `--domain` / `--channel` 需要插件。核心能力请按上面的方式直接写 forward 规则。

## Spring `/invoke`

延迟 attach 之后，Agent 会主动查找已有的 Spring `ApplicationContext`（ContextLoader、关闭钩子、JMX，以及对静态字段的有限扫描）。`/health` 用 `spring_context` 报告这一点。

`POST /invoke` 需要传入 bean 接口、方法、参数类型和参数。如果当时还没找到上下文（例如进程仍在启动），这次调用会短暂等待——默认 3 秒，可用 `JRUNMOCK_SPRING_LOCATE_WAIT_MS` 覆盖——而不是立刻返回 HTTP 503 `no_context`。若在等待窗口内仍未出现，503 响应里会说明已经等待过。

用 `-javaagent` 启动进程时，还会安装捕获逻辑，以便在上下文刷新过程中记录它。

## Web 控制台和命令行桥

`jrunmock web` 会在 `http://127.0.0.1:18680` 启动中文界面（可用 `--port` 或 `JRUNMOCK_WEB_PORT` 覆盖）。它只绑定 `127.0.0.1`；Host 头必须是 `127.0.0.1` 或 `localhost`。启动界面时，如果命令行桥还没运行，也会一起在 `127.0.0.1:37042` 拉起。可以用这个界面扫描 JVM、attach、编辑 `.mock.json`、reload，以及查看规则和指标。

`jrunmock bridge` 只启动命令行桥（默认 `127.0.0.1:37042`）。`.mock.json` 里的 `cli` 规则可以通过 POST `/cli-exec` 执行本机命令。

命令行桥只绑定 `127.0.0.1`，并对 `POST /cli-exec` 做三项校验，避免浏览器通过 CSRF 或 DNS rebinding 在本机执行命令：

- `Host` 必须是 `127.0.0.1`、`localhost` 或 `[::1]`。缺失的 Host 也会被拒绝。
- `Origin` 必须缺失（Java 客户端不发送它）或是本机回环来源。其他来源返回 HTTP 403。
- `Content-Type` 必须是 `application/json`。`text/plain` 这类浏览器简单请求返回 HTTP 415。

在 Windows 上，只有目标命令是 `.cmd` 或 `.bat` 时才经 shell 执行。`.exe` 直接执行。

## 插件

实现 `io.jrunmock.spi.JrunmockPlugin`，并在 `META-INF/services/io.jrunmock.spi.JrunmockPlugin` 中声明。插件可以注册额外的转发模式、类型匹配器和 HTTP 路由。Agent 会从这些位置加载 jar：Agent 参数 `plugins` / `pluginDir`、`JRUNMOCK_PLUGIN_DIR`、Agent jar 旁边的 `plugins/` 目录或 `jrunmock-plugin-*.jar`，以及 Agent 类路径上的 `ServiceLoader`。

命令行还会从 `JRUNMOCK_PLUGIN_DIR` 和 `dist/plugins/` 加载 JavaScript 模块。细节见 [docs/plugins.md](docs/plugins.md)。

## 环境变量

规范前缀是 `JRUNMOCK_*`。如果对应的 `JRUNMOCK_*` 未设置，会读取下表中列出的 `JM_*` 别名。

| 变量 | 含义 |
| --- | --- |
| `JRUNMOCK_AGENT_JAR` / `JM_MOCK_AGENT_JAR` | `jrunmock-agent.jar` 的显式路径 |
| `JRUNMOCK_SCRIPT_DIR` / `JM_MOCK_SCRIPT_DIR` | 配置里的默认规则目录；attach 时仍然必须传 `--script-dir`。默认值：`<cwd>/mock-scripts` |
| `JRUNMOCK_PORT` / `JM_MOCK_PORT` | 请求的控制端口；`0` 或未设置时使用按 pid 计算的默认值 |
| `JRUNMOCK_WEB_PORT` / `JM_WEB_PORT` | Web 控制台端口，默认 `18680` |
| `JRUNMOCK_STATE_DIR` / `JM_STATE_DIR` | 状态目录，默认 `~/.jrunmock`。如果已经存在 `~/.jmock` 且还没有 `~/.jrunmock`，则沿用旧目录 |
| `JRUNMOCK_JAVA_PATH` / `JM_JAVA_PATH` | 显式指定的 `java` 可执行文件。设置后 attach 始终使用它。未设置时，如果目标进程是纯 JRE（没有 `tools.jar`，也没有 `jdk.attach`），则回退到 `JAVA_HOME` 或 `PATH` 中的 JDK |
| `JRUNMOCK_ATTACH_TIMEOUT_SECONDS` / `JM_ATTACH_TIMEOUT_SECONDS` | attach 等待时间，默认 120 秒 |
| `JRUNMOCK_PLUGIN_DIR` / `JM_PLUGIN_DIR` | 插件目录：Agent 用 jar，命令行用 `.js` 模块 |
| `JRUNMOCK_PLUGIN_JAR` / `JM_PLUGIN_JAR` | 命令行 attach 时显式指定的插件 jar |
| `JRUNMOCK_SCRIPT_POOL_SIZE` / `JM_SCRIPT_POOL_SIZE` | MVEL 脚本线程池大小 |
| `JRUNMOCK_SPRING_LOCATE_WAIT_MS` / `JM_SPRING_LOCATE_WAIT_MS` | `/invoke` 等待 ApplicationContext 的时间，默认 `3000` |

## 安全

控制面和 Web 控制台只监听本机回环地址，并且没有鉴权。Mock 规则会改变目标 JVM 中的返回值或异常；进程间转发会把调用转到另一个本地进程。在共享或生产进程上使用前，请确认目标 pid、规则范围，以及如何恢复原行为。

## 许可证

[MIT](LICENSE)
