# Contributing

## Build and test

Install the library first when running a sample standalone:

```bash
./mvnw -f lib/pom.xml clean install -DskipTests
./mvnw -f lib/pom.xml clean test
./mvnw -f examples/key-vault-db-rest/pom.xml clean test
```

Each module also has its own README (library modules and the three examples).

## Database matrix

See [docs/TESTING.md](docs/TESTING.md) for the supported databases, the CI
jobs, and the local runners `scripts/test-all-dbs.sh` (REST example) and
`scripts/test-keyvaultdb-all-dbs.sh` (library and samples).

## Constrained environments (Flatpak sandbox)

Some agent or IDE setups run inside a sandbox where `podman` and `gh` are host
binaries that are not on `PATH` (the OpenCode setup used for this repository is
one). Nothing in the build depends on that, but two helpers avoid rediscovering
it:

- `scripts/agent-env.sh` exports the configuration the scripts expect:

  ```bash
  source scripts/agent-env.sh   # CONTAINER_CMD=podman|podman-host|docker, GH_CMD=gh
  ./scripts/test-all-dbs.sh
  ```

- If a tool is missing entirely, put a thin wrapper on `PATH` that delegates to
  the host binary:

  ```sh
  #!/bin/sh
  # ~/.local/bin/podman
  exec /usr/bin/flatpak-spawn --host /usr/bin/podman "$@"
  ```

  Use the host binary's absolute path. The host often sees the same
  `~/.local/bin`, so a bare command name would resolve back to the wrapper and
  recurse. The same shape works for `gh`, and for `docker` delegating to
  `podman`.

`scripts/test-all-dbs.sh` also accepts `CONTAINER_CMD=podman-host` when a
wrapper is preferred over the bare command name.

## License

By contributing you agree that your contribution is licensed under the MIT
license (see [LICENSE](LICENSE)).
