# commandbox-lucee-coverage

A CommandBox module that starts your Lucee servers with the [lucee-coverage](https://github.com/xdecock/lucee-coverage) Java agent.
Opt-in: nothing changes for a server until you turn it on.

## Development and CI only: do not enable on a production server

This module and the agent it adds are a development and CI tool. The agent records every executed line of every page (memory and CPU cost), replaces
any execution log the server has, and exposes the recording to whatever can call `Coverage.cfc`. The module also rewrites the server's Lucee
configuration (the `/luceecoverage` mapping). Leave `luceecoverage.enable` off (the default) on a production server, and do not set it in `server.defaults` there.
When the module acts it prints a one-line warning to that effect, and it copies the server's config file to `<file>.bak-<UTC timestamp>` before writing it.

To undo what the module wrote: `box luceecoverage cleanup [server name]` (server stopped) removes the `/luceecoverage` mapping and the marker file
`.luceecoverage-mapping` that the module wrote, and only those: a `/luceecoverage` mapping of your own is never touched. The agent itself leaves nothing
behind: set `enable` to `false` (or remove it) and restart.

Install (a release zip, or one built with `gradle commandboxModule`):

```sh
box install --system commandbox-lucee-coverage-<version>.zip
```

Turn it on, for one server (`server.json`):

```json
{ "luceecoverage": { "enable": true } }
```

or for every server: `box config set server.defaults.luceecoverage.enable=true`.

| setting | default | |
|---|---|---|
| `enable` | `false` | add `-javaagent:` to the server's JVM arguments (yours are kept) |
| `expressions` | `true` | also count the branches inside expressions (agent option `expressions`) |
| `include`, `exclude` | empty | absolute folders, `;` separated: only these are instrumented / these are left out |
| `options` | empty | other agent options, appended as is (`pseudoconstructor=off`) |
| `cfmlMapping` | `true` | map `/luceecoverage` to the module's `cfml/` in the server's Lucee configuration |
| `installID` | empty | use another package (a ForgeBox id, a folder, a zip, a URL) for the jar and `cfml/`, installed into the server home |

Resolved from `server.json`, then `server.defaults`, then the module's settings. Only Lucee servers are touched.

With the mapping, `new luceecoverage.Coverage( root, mapping, source )` works with nothing in `Application.cfc`. A `/luceecoverage` mapping of your
own (in `.cfconfig.json`, or `this.mappings` in `Application.cfc`) is never replaced. The mapping needs CommandBox's `commandbox-cfconfig` module
(bundled); without it the module still adds the agent and says the mapping was skipped.

Lucee 8 needs Java 21 (`javaVersion=openjdk21`). The agent replaces an execution log the server has configured, for the whole JVM.
Full documentation: [docs/commandbox.md](https://github.com/xdecock/lucee-coverage/blob/main/docs/commandbox.md).
