# Install the jrunmock CLI

Install the `jrunmock` command by building https://github.com/shuai1763957837/jrunmock from source, then prove it runs. Come here from the startup check in [SKILL.md](../SKILL.md) when `jrunmock` is missing or `jrunmock --help` fails.

You run these commands. After acceptance passes, go back to the skill and do the task.

## Skill versus CLI

`npx skills add https://github.com/shuai1763957837/jrunmock` installs this skill. It does not build the CLI and does not put `jrunmock` on `PATH`.

The package name on disk is `jrunmock` (`package.json` version `0.1.0`). The public npm registry has no such package (`npm view jrunmock` returns 404). `npm install -g jrunmock` and `npx jrunmock` cannot install it. Build the GitHub checkout below. A global install is only valid when the last argument is this checkout (the `.` in the prefix fallback), never the bare registry name.

## Prerequisites

Check these before cloning or building. When one is missing, install it with the machine's package manager and continue. Maven and the CLI both need a JDK, not a bare JRE.

| Tool | Why |
| --- | --- |
| `git` | Clone the GitHub repository |
| Node.js 20 or newer, and `npm` | `package.json` `engines.node` is `>=20`. The CLI is `dist/cli.js` |
| A JDK, with `java` on `PATH` | Maven compiles the agent. Later, `jrunmock list` also needs `jps` on `PATH` |
| Maven 3.x, `mvn` on `PATH` | `npm run build` packages `mock-agent/target/jrunmock-agent.jar`. On Windows the build script runs `mvn.cmd` unless `MAVEN_CMD` is set |

`jps` is required before the first real job. The acceptance command below does not call it.

## Choose a checkout

The build writes `dist/cli.js` and `mock-agent/target/jrunmock-agent.jar` into the checkout. `npm link` points `PATH` at that same tree, so keep the checkout after install.

Runtime state defaults to `~/.jrunmock`. Clone somewhere else. If `~/.jmock` already exists and `~/.jrunmock` does not, the CLI uses `~/.jmock` instead (`JRUNMOCK_STATE_DIR` overrides either).

1. If the current directory, or a parent, contains `package.json` with `"name": "jrunmock"` and `mock-agent/pom.xml`, build there. Skip clone.
2. Otherwise, if `$HOME/src/jrunmock` is a git checkout whose `origin` URL is `https://github.com/shuai1763957837/jrunmock` or `git@github.com:shuai1763957837/jrunmock.git`, update it and build there:

   ```bash
   git -C "$HOME/src/jrunmock" pull --ff-only
   ```

3. Otherwise clone:

   ```bash
   mkdir -p "$HOME/src"
   git clone https://github.com/shuai1763957837/jrunmock.git "$HOME/src/jrunmock"
   ```

If `$HOME/src/jrunmock` exists and is not that repository, leave it alone and clone into a new empty directory. Say which path you used.

## Build and put `jrunmock` on `PATH`

From the checkout, this is the same sequence as the repository README:

```bash
npm install
npm run build
npm link
```

`npm install` runs the `prepare` script, which is `npm run build`. The explicit `npm run build` is the README step and is safe to repeat. `npm run build` runs `node scripts/build-cli.cjs all`. That invokes Maven as `mvn -q -f pom.xml -pl mock-agent -am package -DskipTests` when the checkout has no extra `jrunmock-plugin-*` modules, then tsup writes `dist/cli.js`. `package.json` `"bin"` maps `jrunmock` to `dist/cli.js`.

Confirm the link. If this shell already tried `jrunmock` and failed, clear the cached lookup first:

```bash
hash -r 2>/dev/null || true
command -v jrunmock
```

When `npm link` exits 0 and `command -v jrunmock` is still empty, npm's global bin directory is not on `PATH`:

```bash
export PATH="$(npm prefix -g)/bin:$PATH"
```

When `npm link` cannot write the global prefix (`EACCES` or `EPERM`), install this same checkout under a user prefix. The trailing `.` is the checkout, not the registry:

```bash
mkdir -p "$HOME/.local"
npm install -g --prefix "$HOME/.local" .
export PATH="$HOME/.local/bin:$PATH"
```

Keep that `PATH` entry for later commands in this session. `node dist/cli.js` can show that the build itself runs, but acceptance is the `jrunmock` command.

## Acceptance

From any directory:

```bash
jrunmock --help
```

Pass only when the exit code is 0 and the output contains `jrunmock --help`. The overview also points at `jrunmock <命令> --help`.

Then, from the checkout, confirm the agent jar the build just produced:

```bash
test -f mock-agent/target/jrunmock-agent.jar
```

When `--help` fails, fix this install and run it again. When `--help` passes and the jar is missing, run `npm run build` in the checkout again before any attach. A missing jar surfaces later as `Mock agent jar not found`.

## Before the first real job

Return to [SKILL.md](../SKILL.md) for the task. Immediately before the first attach:

1. Run `jrunmock list` and copy a pid from that output. The command uses `jps -l`. When `java` or `jps` is missing it fails with `缺少依赖:` and exit code 2. Install the JDK tools and run `jrunmock list` again. See [Troubleshoot the jrunmock CLI](troubleshoot-jrunmock-cli.md) if `--help` already passed.
2. Attach with an explicit script directory and that pid:

   ```bash
   jrunmock mock attach --pid <pid> --script-dir <dir>
   ```

   There is no `--project` flag. Later `reload`, `list`, `enable`, `disable`, and `reset` each take the same `--pid`.
3. `<dir>` contains the `.mock.json` files for this one scenario. For the repository demos, use a single scenario directory such as `demo/jdk-proxy-demo/mock` (`className` is `HelloServiceImpl`). Give `demo/java-demo` its own one-file directory per scenario (`void.mock.json` and `void-throw.mock.json` both target `VoidMockDemo`).
4. Attach a local or test JVM. Confirm the pid, the rule scope, and how you will restore behavior before touching any shared process.

Flag details stay in `jrunmock --help` and `jrunmock <command> --help` (`list`, `mock`, `localcall`, `web`, `bridge`).
