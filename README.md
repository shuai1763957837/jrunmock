# jrunmock

English | [中文](README.zh-CN.md)

Runtime JVM mock for local debugging and automation. The CLI is `jrunmock`; the agent is `jrunmock-agent.jar` (`io.jrunmock`, Byte Buddy). Load JSON `.mock.json` rules into a running process with attach or `-javaagent`, or use an existing JDWP debug port for short-lived remote mock and watch. The target JVM can be JDK 8 through 21. This repository is licensed under the MIT License.

Middleware-specific forwarding is not built into the core. Install a jrunmock plugin if you need extra rule kinds or control-plane routes; see [docs/plugins.md](docs/plugins.md).

## Requirements

- Node.js 20 or later (CLI)
- A JDK with `java` and `jps` on `PATH`
- `javac` is recommended; without it, the remote-mock / remote-watch helper cannot be compiled
- Maven 3.x, for building the agent jar
- Target JVM: JDK 8–21

## Build from source

The npm package name is `jrunmock` (currently `0.1.0`). It is not published to the npm registry yet, so `npm install -g jrunmock` will not work until a release is published. Build from a checkout:

```bash
npm install
npm run build
# optional: put `jrunmock` on your PATH
npm link
```

`npm run build` (and `npm install`, via the `prepare` script) packages `mock-agent/target/jrunmock-agent.jar` and compiles the CLI to `dist/cli.js`. You can also run the CLI as `node dist/cli.js`.

Build only the agent:

```bash
mvn -B -f mock-agent/pom.xml package
# or
npm run build:mock-agent
```

Tests:

```bash
npm test
mvn -B -f mock-agent/pom.xml verify   # unit tests, then process-level AgentLifecycleIT
```

## Quick start

List local JVMs, then attach to one pid. Later commands must pass the same `--pid`; jrunmock does not remember the last target.

```bash
jrunmock list
jrunmock mock attach --pid 12345 --script-dir ./scripts
jrunmock mock list --pid 12345
jrunmock mock reload --pid 12345
```

`--script-dir` is required on attach. Every rule file in that directory must use the `.mock.json` suffix.

Minimal rule (this example class is illustrative):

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

`returns`, `throws`, and `script` (MVEL) are mutually exclusive with each other and with `cli` / `forward`. Use `script` when the result has to be computed:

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

The last line of an MVEL script must return a decision map: `['action':'return', 'value': ...]`, `['action':'throw', 'className':'...', 'message':'...']`, or `['action':'continue']`. `script` must be an object with an `mvel` field, not a bare string. Inner classes in `className`, `parameterTypes`, and MVEL `new` expressions use the binary name with `$` (for example `com.example.Outer$Inner`).

You can also start the target with the agent already loaded:

```bash
java -javaagent:mock-agent/target/jrunmock-agent.jar=scriptDir=./scripts -jar app.jar
```

The agent is resolved, in order, from `JRUNMOCK_AGENT_JAR` (legacy alias `JM_MOCK_AGENT_JAR`; if set but missing, attach fails), then the built `mock-agent/target/jrunmock-agent.jar`, then a local untracked `vendor/jrunmock-agent/jrunmock-agent.jar` for development machines. That vendor path is not part of the npm package.

## Rule files

Attach records runtime state in `~/.jrunmock/mock-agent-<pid>.json` (pid, port, script directory). That file is not the source of truth for rules. Rules come from `.mock.json` files in the attached script directory.

`jrunmock mock enable`, `disable`, and the HTTP `/delete` endpoint write an overlay to `.jmock-rule-state.json` in the same directory. `/reload` reads the disk rules, then applies this overlay, so enable, disable, and delete survive reload. The overlay wins over the `enabled` field in the JSON file. `/delete` does not remove the `.mock.json` file. `jrunmock mock reset` clears loaded rules in the process; it is not a delete of files on disk.

There is no `--project` flag on the open-source CLI. Pass an explicit `--script-dir`. If you do not pass a port, the control port is `18663 + pid % 1000`, or `18681` when that would collide with the web console default `18680`. If the port is taken, the agent tries later ports and writes the bound port into the status file.

Common fields:

| Field | Meaning |
| --- | --- |
| `id` | Unique rule id, used by enable / disable / delete |
| `className` | Fully qualified target class |
| `method` | Method name |
| `parameterTypes` | Parameter type names; required to distinguish overloads |
| `when` | Optional condition: atoms such as `args[index] == literal` or `instance.field == literal`, combined with `&&`, `\|\|`, and parentheses |
| `whenAll` / `whenAny` | Optional string arrays; all or any must match, together with `when` |
| `returns` | Value to return |
| `throws` | `{ "className": "...", "message": "..." }` |
| `script` | `{ "mvel": "...", "timeoutMs": 5000, "onTimeout": "throw" }`. `onTimeout` is `throw` (default), `fallback`, or `return` |
| `enabled` | Defaults to true |
| `priority` | Integer match priority |
| `maxHits` | Optional positive integer; after the cap, the original method runs. Unset means no cap for local mock. `remote-mock` falls back to `--max-hits` (default 1) |

The agent does not instrument JDK bootstrap classes (`java.*`, `javax.*`, and similar). Void methods can be mocked: a `throws` rule still throws, and a `returns` rule skips the original body.

## HTTP control plane

The agent listens on `127.0.0.1` only, with no authentication. It is meant for the local machine.

| Method | Path | Role |
| --- | --- | --- |
| `GET` | `/health` | Liveness. Includes `spring_context` (whether an ApplicationContext has been found) and `plugins` |
| `GET` | `/rules` | Loaded rules and hit counts |
| `GET` | `/metrics` | Hit metrics |
| `POST` | `/reload` | Re-read the script directory and overlay, then retransform. All-or-nothing: invalid input leaves the previous rules in place and returns HTTP 400 `{ "ok": false, "code": "invalid_rules", "errors": [ ... ] }` with no `message` field |
| `POST` | `/enable`, `/disable`, `/delete` | Body `{ "id": "..." }` |
| `POST` | `/reset` | Drop all loaded rules in the process and restore original behavior |
| `POST` | `/shutdown` | Uninstrument and stop the control port |
| `POST` | `/invoke` | Call a Spring bean in the target JVM (see below) |

The CLI exposes attach, reload, list, enable, disable, and reset. Delete and shutdown are HTTP-only.

The CLI (and the web console, which uses the same client) wait up to 30 seconds for `/reload` and other mutating calls, including `/invoke`. `/health` uses a 2-second timeout.

## Generic peer forward

The core can intercept a method and POST the call to another agent's `/invoke`. Both processes need the mock agent. This uses `forward.mode` `invoke` or `peer` and a `className`; it does not require a plugin.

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

`channel` is `bean` (default) or `local`. `onError` is `throw` or `fallback`. A rule that sets `domain`, or a `forward.mode` that only a plugin implements, fails at `/reload` with a clear error; it is not ignored.

`jrunmock localcall` is a CLI extension point. Without a plugin, the command tells you that `--domain` / `--channel` need a plugin. For the core, write a forward rule as above.

## Spring `/invoke`

After a late attach, the agent looks for an existing Spring `ApplicationContext` (ContextLoader, shutdown hooks, JMX, and a bounded scan of static fields). `/health` reports this as `spring_context`.

`POST /invoke` takes a bean interface, method, parameter types, and arguments. If the context is not found yet (for example the process is still starting), the call waits briefly — 3 seconds by default, overridable with `JRUNMOCK_SPRING_LOCATE_WAIT_MS` — instead of failing immediately with HTTP 503 `no_context`. If nothing appears in that window, the 503 response explains the wait.

Starting the process with `-javaagent` also installs a capture so the context can be recorded during refresh.

## Web console, remote JDWP, and the CLI bridge

`jrunmock web` starts a Chinese-language UI on `http://127.0.0.1:18680` (override with `--port` or `JRUNMOCK_WEB_PORT`). It is bound to `127.0.0.1`; the Host header must be `127.0.0.1` or `localhost`. Starting the UI also starts the CLI bridge on `127.0.0.1:37042` if it is not already running. Use the UI to scan JVMs, attach, edit `.mock.json`, reload, and inspect rules, metrics, and remote-mock snapshots.

`jrunmock remote-mock` and `jrunmock remote-watch` connect to an existing JDWP debug port. They do not attach the mock agent. Use them for short, low-frequency sessions; do not share that JDWP port with an IDE at the same time.

```bash
jrunmock remote-mock --host 127.0.0.1 --port 5005 --rules ./remote.mock.json
jrunmock remote-watch com.example.UserService.queryName --host 127.0.0.1 --port 5005
```

Defaults: `--max-hits 1`, `--ttl-seconds 300`, `--timeout-ms 3000`. Session snapshots are written under `~/.jrunmock/remote-mock/`.

`jrunmock bridge` starts only the CLI bridge (default `127.0.0.1:37042`). `cli` rules in `.mock.json` can POST to `/cli-exec` to run a local command.

## Plugins

Implement `io.jrunmock.spi.JrunmockPlugin` and declare it in `META-INF/services/io.jrunmock.spi.JrunmockPlugin`. A plugin can register extra forward modes, type matchers, and HTTP routes. The agent loads jars from the `plugins` / `pluginDir` agent arguments, `JRUNMOCK_PLUGIN_DIR`, a `plugins/` directory or `jrunmock-plugin-*.jar` next to the agent jar, and `ServiceLoader` on the agent classpath.

The CLI also loads JavaScript modules from `JRUNMOCK_PLUGIN_DIR` and `dist/plugins/`. Details are in [docs/plugins.md](docs/plugins.md).

## Environment variables

`JRUNMOCK_*` is the canonical prefix. If a `JRUNMOCK_*` value is unset, the matching `JM_*` name is read where listed below.

| Variable | Meaning |
| --- | --- |
| `JRUNMOCK_AGENT_JAR` / `JM_MOCK_AGENT_JAR` | Explicit path to `jrunmock-agent.jar` |
| `JRUNMOCK_SCRIPT_DIR` / `JM_MOCK_SCRIPT_DIR` | Default script directory for settings; attach still requires `--script-dir`. Default: `<cwd>/mock-scripts` |
| `JRUNMOCK_PORT` / `JM_MOCK_PORT` | Requested control port; `0` or unset uses the pid-derived default |
| `JRUNMOCK_WEB_PORT` / `JM_WEB_PORT` | Web console port, default `18680` |
| `JRUNMOCK_STATE_DIR` / `JM_STATE_DIR` | State directory, default `~/.jrunmock`. If `~/.jmock` exists and `~/.jrunmock` does not, the legacy directory is used |
| `JRUNMOCK_JAVA_PATH` / `JM_JAVA_PATH` | Explicit `java` executable |
| `JRUNMOCK_ATTACH_TIMEOUT_SECONDS` / `JM_ATTACH_TIMEOUT_SECONDS` | Attach wait, default 120 seconds |
| `JRUNMOCK_PLUGIN_DIR` / `JM_PLUGIN_DIR` | Directory of plugin jars (agent) or `.js` modules (CLI) |
| `JRUNMOCK_PLUGIN_JAR` / `JM_PLUGIN_JAR` | Explicit plugin jar for CLI attach |
| `JRUNMOCK_SCRIPT_POOL_SIZE` / `JM_SCRIPT_POOL_SIZE` | MVEL script thread-pool size |
| `JRUNMOCK_SPRING_LOCATE_WAIT_MS` / `JM_SPRING_LOCATE_WAIT_MS` | `/invoke` wait for an ApplicationContext, default `3000` |

## Safety

The control plane and the web console are loopback-only and unauthenticated. Mock rules change return values or exceptions in the target JVM; remote-mock does the same over JDWP; peer forward redirects a call to another local process. Confirm the target pid, the rule scope, and how you will restore behavior before using this on a shared or production process.

## License

[MIT](LICENSE)
