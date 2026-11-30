# jrunmock-plugin-vip

Internal Vipshop plugin for [jrunmock](../README.md). It is not part of the open-source core.

This module provides:

- OSP domain matching and `forward.mode=osp` peer forwarding
- Saturn `forward.mode=saturn` / `saturn-direct` and `POST /invoke-saturn-job`
- CLI `localcall --domain` / `--channel` (including channel discovery)
- Control-plane `/register-provider` and `/providers`

The Java plugin is loaded by the agent through `ServiceLoader` (`META-INF/services/io.jrunmock.spi.JrunmockPlugin`).
See [docs/plugins.md](../docs/plugins.md) for discovery paths.

The on-disk directory of this repository is still named `jmock` for local path stability; the product name is jrunmock, and the internal edition is jrunmock-vip. The `jm` CLI command is kept as an alias of `jrunmock`.
