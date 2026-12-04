---
name: jrunmock
description: Use the official jrunmock CLI for runtime JVM mocks — attach or reload .mock.json rules, change a running process's return value or exception, or debug a mock that did not apply. If jrunmock is missing or `jrunmock --help` fails, install the CLI from GitHub source before use. `npx skills add https://github.com/shuai1763957837/jrunmock` installs this skill only, not the CLI.
---

# jrunmock

Drive mocks through the official `jrunmock` CLI, including operations the agent exposes over HTTP.

## Skill and CLI

| What | How | What you get |
| --- | --- | --- |
| This skill | `npx skills add https://github.com/shuai1763957837/jrunmock` | These instructions. The `jrunmock` command is still absent until the install reference runs. |
| The CLI | Build https://github.com/shuai1763957837/jrunmock from source | The `jrunmock` command on `PATH` |

Reading this file means the skill is already installed. The startup check below still decides whether the CLI is installed.

## When to use

Use this skill to mock a running JVM: attach or reload `.mock.json` rules, change a live return value or exception, or find out why a mock did not apply. Use it on the local machine, or on a test process the caller controls.

## Startup check

Run this before any mock command. A checkout of this repository on disk does not mean the CLI is installed.

```bash
jrunmock --help
```

- Exit code 0, and the output contains `jrunmock --help`: the CLI is usable. Go to the routing table. Leave the existing install in place.
- Command not found, or any non-zero exit: the CLI is missing or unusable, including a broken binary already on `PATH`. Send one short notice that you will clone https://github.com/shuai1763957837/jrunmock and install the CLI from that source, then follow [Install the jrunmock CLI](references/install-jrunmock-cli.md). When the acceptance command there exits 0, return here and continue the task. Installing is this skill's job.

`jrunmock help` was removed and exits non-zero. The help commands are `jrunmock --help` and `jrunmock <command> --help`.

## Routing

| Situation | Go to |
| --- | --- |
| `jrunmock` is missing, or `jrunmock --help` fails | [Install the jrunmock CLI](references/install-jrunmock-cli.md) |
| `jrunmock --help` exits 0, but list, attach, reload, or a rule fails | [Troubleshoot the jrunmock CLI](references/troubleshoot-jrunmock-cli.md) |
| Flags or subcommands | `jrunmock --help`, then `jrunmock <command> --help` |

Help topics: `list`, `mock`, `localcall`, `web`, `bridge`. The help text is written in Chinese.

## Usage invariants

Take flags from those help commands.

- The open-source CLI has no `--project` flag. `jrunmock mock attach` takes `--pid` and `--script-dir` together.
- The CLI does not remember the last process. Pass that same `--pid` again on `reload`, `list`, `enable`, `disable`, and `reset`.
- Take the pid from `jrunmock list` (it runs `jps -l`).
- Rule file names end with `.mock.json`. After a change on disk, run `jrunmock mock reload --pid <pid>`. A reload that returns HTTP 400 with `code` `invalid_rules` keeps the previous rules; fix `errors` and reload again.
- `className` is the class that actually runs. `parameterTypes` must match the runtime signature.
- Runtime state defaults to `~/.jrunmock` (`mock-agent-<pid>.json`). Rules stay in the script directory.
- Attach only a local or test JVM that you can restore.

Worked examples live under `demo/`. Pass `--script-dir` one scenario directory. `demo/java-demo` holds several `.mock.json` files, so it is a poor attach directory when those files target the same method.
