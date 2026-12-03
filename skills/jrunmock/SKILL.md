---
name: jrunmock
description: 用 jrunmock 给正在跑的 JVM 做运行态 mock 和端到端测试。当用户要挂或重载 .mock.json、改正在跑的进程的返回值或异常，或排查 mock 未生效（attach、规则未命中）时，一律走官方 CLI，不要自己拼 Agent 的 HTTP 控制面。
---

# jrunmock

命令细节以 `jrunmock {命令} --help` 为准，不要凭印象猜参数，也不要自己拼 Agent 的 HTTP 控制面。

## 安装与构建

这个包还没有发布到 npm，不能靠 `npm install -g jrunmock` 安装。需要从源码构建：

```bash
git clone https://github.com/shuai1763957837/jrunmock.git
cd jrunmock
npm install
npm run build
```

需要 Node.js 20 或更高、PATH 中带 `java` 和 `jps` 的 JDK，以及打包 Agent 的 Maven 3.x。没有放到 PATH 时，用 `node dist/cli.js` 代替 `jrunmock`。

给编码助手安装本 skill：

```bash
npx skills add https://github.com/shuai1763957837/jrunmock
```

## 工作时怎么取命令

- 先执行 `jrunmock list`（数据来自本机 `jps -l`），从输出里选定一个稳定的 pid，不要猜测 pid。
- 开源 CLI 没有 `--project`。`attach` 必须同时给出 `--pid` 与 `--script-dir`。
- 之后的 `reload`、`list`、`enable`、`disable`、`reset` 每次都要显式传入同一个 `--pid`。CLI 不会记住上一次的目标进程。
- 规则文件名必须以 `.mock.json` 结尾。改完磁盘上的文件之后，必须执行 `jrunmock mock reload --pid {pid}`，内存里的规则才会更新。
- `reload` 是全有或全无：输入不合法时控制面返回 HTTP 400，`code` 为 `invalid_rules`，并保留上一份规则。收到 400 时根据 `errors` 修正，再次 reload，不要假定部分规则已经生效。
- `className` 写实际执行的实现类，不要写成接口。`parameterTypes` 必须与运行时签名一致。
- 规则目录由用户指定。不要去猜路径，也不要把整个 `demo/java-demo` 当作 `--script-dir`（这个目录里同时有多份规则，会互相抢同一方法）。
- 进程已在跑就 `jrunmock mock attach`；还没启动可以在启动命令里加 `-javaagent`。两者用同一份 `jrunmock-agent.jar`。
- 只用于本机调试，或调用方能明确控制的测试进程，不要 attach 到生产 JVM。

## 仓库里可用来走通的 demo

- `demo/jdk-proxy-demo`：看循环是否从 `Hello, world!` / `true` 变成 `mocked-hello` / `false`，以及 proxy 与 direct 是否一起变。`className` 必须写 `HelloServiceImpl`。
- `demo/java-demo/VoidMockDemo`：看 `REAL-INVOKE` 是否在命中期间消失，失败场景是否打出 `CAUGHT-THROW void-mock-throws-test`。`maxHits` 用尽后原方法应自行恢复。要把当前场景的那一份 `.mock.json` 单独放到一个目录再 attach。

仓库地址：https://github.com/shuai1763957837/jrunmock
