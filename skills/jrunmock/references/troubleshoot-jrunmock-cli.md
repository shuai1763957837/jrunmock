# Troubleshoot the jrunmock CLI

Use this when `jrunmock --help` already exits 0 and a later command fails. When the command is missing or `--help` exits non-zero, go back to [Install the jrunmock CLI](install-jrunmock-cli.md) and install from the GitHub checkout again.

Help flags come from `jrunmock --help` and `jrunmock <command> --help`. `jrunmock help` prints `jrunmock help 已移除，请使用 jrunmock --help 或 jrunmock <命令> --help` and exits non-zero.

## `java` or `jps` missing

`jrunmock list` reports `缺少依赖: java`, `缺少依赖: jps`, or both, with exit code 2. Put a JDK's `java` and `jps` on `PATH`. `JRUNMOCK_JAVA_PATH` can point at `java`; `jps` still has to be on `PATH`. Exit code 3 with `jps 不可用` or `jps -l 执行失败` means `jps` ran and failed.

## Agent jar missing

Attach fails with:

```text
Mock agent jar not found. Set JRUNMOCK_AGENT_JAR or JM_MOCK_AGENT_JAR, or run npm run build:mock-agent.
```

From the checkout that `jrunmock` was linked from, run `npm run build` (or `npm run build:mock-agent`) so `mock-agent/target/jrunmock-agent.jar` exists. `npm link` keeps using that checkout; deleting it removes the jar and the CLI.

When `JRUNMOCK_AGENT_JAR` or `JM_MOCK_AGENT_JAR` is set and the file is missing, attach fails with `JRUNMOCK_AGENT_JAR / JM_MOCK_AGENT_JAR is set but not found:` and does not fall through to the built jar. Point the variable at `mock-agent/target/jrunmock-agent.jar` or unset it.

`Unable to resolve java executable for mock agent attach.` means attach could not find `java`. Same JDK fix as `jrunmock list`.

`Failed to launch mock agent` and `Timed out waiting for mock agent` mean the launcher started and the control port did not become healthy. The error names the launcher log. Check the pid, the jar, and the script directory. The suggested next action is `Check target pid, mock agent jar path, and mock script directory.`

Attach checks `--script-dir` and the pid before it launches. A path that is missing or not a directory is `script_dir_not_found` and does not write a status file. A pid that is not running is `pid_not_found`. When the target JVM is a pure JRE (no `tools.jar` and no `jdk.attach`), attach uses a JDK from `JAVA_HOME` or `PATH` unless `JRUNMOCK_JAVA_PATH` / `JM_JAVA_PATH` is set. A launcher log that names `ClassNotFoundException: com.sun.tools.attach.VirtualMachine` is `attach_java_unsupported`; point `JRUNMOCK_JAVA_PATH` at a full JDK.

## `jrunmock` built, but not on `PATH`

Inside the checkout, `node dist/cli.js --help` exiting 0 means the build is fine and the link is not. Run `npm link` again from that checkout. On `EACCES` or `EPERM`:

```bash
mkdir -p "$HOME/.local"
npm install -g --prefix "$HOME/.local" .
export PATH="$HOME/.local/bin:$PATH"
```

The `.` is the checkout. Then run `jrunmock --help` again.

## Attach arguments

`Missing required --pid` or `Missing required --script-dir` means that flag was omitted. `jrunmock mock attach` needs both. There is no `--project` flag; an unknown flag is a parse error.

`reload`, `list`, `enable`, `disable`, and `reset` also need `--pid`. They talk to the agent recorded for that pid. Attach that pid before those commands. `enable` and `disable` also need `--id`.

## Reload returns 400

`/reload` is all or nothing. Invalid rules return HTTP 400 with `code` `invalid_rules` and an `errors` array, and the previous rules stay loaded. Fix every reported error and run `jrunmock mock reload --pid <pid>` again.

Rule files must use the `.mock.json` suffix. `className` is the implementing class, not an interface. `parameterTypes` must match the runtime method, with `$` in binary names of inner classes (`com.example.Outer$Inner`). `script` is an object with an `mvel` field, not a bare string. The agent does not instrument JDK bootstrap classes (`java.*`, `javax.*`, and similar).

## State directory and port

Attach writes `~/.jrunmock/mock-agent-<pid>.json` (pid, port, script directory). That file is not the rule source. Rules are the `.mock.json` files in the script directory. `JRUNMOCK_STATE_DIR` overrides the directory. When `~/.jmock` exists and `~/.jrunmock` does not, the CLI uses `~/.jmock`.

With no `--port`, the control port is `18663 + pid % 1000`, or `18681` when that collides with the web console default `18680`. If the port is taken, the agent tries later ports and records the bound port in the status file.

`jrunmock mock enable`, `disable`, and the HTTP `/delete` route write `.jmock-rule-state.json` in the script directory. Reload reapplies that overlay. `jrunmock mock reset` clears rules inside the process and leaves the files on disk.

## `localcall`

Without a CLI plugin, `jrunmock localcall` reports that `--domain` / `--channel` need a plugin module. Core forwarding is a `forward` rule (`mode` `invoke` or `peer`) in `.mock.json`. See `docs/plugins.md` and `jrunmock localcall --help`.
