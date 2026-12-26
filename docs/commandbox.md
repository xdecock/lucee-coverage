# The CommandBox module

`commandbox-lucee-coverage` starts a CommandBox Lucee server with the [agent](agent.md) when asked to. It saves writing the `jvmArgs`
(and the path of a jar) in every `server.json`, and maps `/luceecoverage` to `cfml/` so that `Coverage.cfc` can be used without configuration.
It is built from this repository; it is not published anywhere yet.

> **Development and CI only: do not enable on a production server.** The agent records every executed line of every page, replaces the server's execution log,
> and the module rewrites the server's Lucee configuration (the `/luceecoverage` mapping; the config file is copied to `<file>.bak-<UTC timestamp>` first;
> the file is then written anew, so its comments and formatting are not kept).
> The module prints a warning to that effect when it enables the agent or writes the mapping. `box luceecoverage cleanup [server name]` (server stopped) removes the mapping
> and the marker file `.luceecoverage-mapping` that the module wrote, and only those (a `/luceecoverage` mapping of your own is never touched; the marker is kept, with a message, when cleanup cannot remove the mapping or confirm that it is gone); to stop the agent set `enable` to `false`.

## Build

```sh
docker run --rm --user $(id -u):$(id -g) -e GRADLE_USER_HOME=/tmp/gradle -v "$PWD":/w -w /w \
  gradle:8.14.9-jdk17@sha256:0da1c6e88b4ecd8bb23aeb8969dff86067e20370e7a8c6cf8dcd1d005d077401 gradle --no-daemon commandboxModule -Pversion=0.0.0-local -PgitSha=$(git rev-parse --short=7 HEAD)
```

gives `build/commandbox/commandbox-lucee-coverage-<version>.zip` and `build/commandbox/SHA256SUMS`. The zip holds the module source
(`commandbox/`), the agent jar built by the same run (`lib/lucee-coverage-agent.jar`) and `cfml/` (`lib/cfml/`): the jar and `cfml/` are never committed under `commandbox/`.
The module version is the project version (`-Pversion=1.2.3` for a release); for anything with a `-` in it the git sha is added as build metadata
(`0.0.0-local+5424f0a`; `-PgitSha` because the gradle image may not be allowed to read `.git`). The zip is reproducible: two builds of the same sources give the same
`SHA256SUMS` (no timestamps, fixed order and permissions; the agent jar too).

## Install and enable

```sh
box install --system build/commandbox/commandbox-lucee-coverage-0.0.0-local+5424f0a.zip
```

then `"luceecoverage": { "enable": true }` in `server.json`, or `box config set server.defaults.luceecoverage.enable=true`. Settings and what they do:
the [module's README](../commandbox/README.md). On start the module appends `-javaagent:<module>/lib/lucee-coverage-agent.jar[=options]` to the JVM arguments
(`jvm.args` of the `server.json` are kept), and on the first start of a server it writes the `/luceecoverage` mapping into the server's Lucee configuration through
the cfconfig module.

Things to know:

- A clean CommandBox (the Docker image) is in `singleServerMode`: every `box server start` reuses the one server of the machine. `box config set server.singleServerMode=false` for one server per folder.
- Lucee 8 needs Java 21: `javaVersion=openjdk21`.
- `box install --system` does not run `postInstall` scripts non-interactively (CommandBox 6.3.5); the module does not use one.
- The mapping is written once per server. If the module moves (an upgrade into another folder), the next start updates the mapping this module wrote (a marker file in the server home
  says which one that is); a mapping of the user's, whatever its path, is never changed.
- `include`, `exclude` and `options` must not contain a double quote, a line break or a NUL character (they are put into one quoted JVM argument): the start fails with a message otherwise.
- Without the `commandbox-cfconfig` module the agent is still added and the start says that `/luceecoverage` was not mapped.
- A server that has an execution log configured (including the debugging one) has it replaced by the agent's, for the whole JVM: see [the agent](agent.md#limits-compared-to-the-bundle).
- On Windows nothing was tested. The module writes forward slashes for what it builds and escapes the backslashes of the jar path in the JVM argument; the places that compare paths as
  strings (the existing mapping against the one to write, the marker file) would take a path written with other separators or another case for the user's own, and leave the mapping alone.

## Tests

```sh
test/commandbox/run.sh build/commandbox/commandbox-lucee-coverage-*.zip [lucee@7.1 lucee@6.2 lucee@8.0]
```

Real CommandBox in Docker (containers `cbm-*`, removed at the end; the image is the one `test/docker.sh` pins). Per engine: no agent unless enabled; the user's JVM arguments kept; the mapping
resolves and `Coverage.cfc` runs through it (a recording of a fixture component); a mapping of the user's wins; `cfmlMapping=false`; a server that already has an execution log; `server.defaults`; a CommandBox without the cfconfig module.

## Publishing to ForgeBox

By hand, after a release; no automation. The release attaches `commandbox-lucee-coverage-<version>.zip`, whose `box.json` carries the version and asks ForgeBox to host the zip (`"location": "forgeboxStorage"`).

1. Once per machine, in CommandBox: `forgebox login` (or `forgebox register` for a new account).
2. Download the module zip and `SHA256SUMS` from the release, [verify it](../README.md#what-is-in-the-release), and unzip.
3. `cd commandbox-lucee-coverage`, then `publish`.
4. On a clean CommandBox, check `install commandbox-lucee-coverage`.

Treat a published version as final.
