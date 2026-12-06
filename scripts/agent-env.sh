#!/usr/bin/env bash
# Resolve the tools that live outside this sandbox.
#
# Inside the OpenCode Flatpak sandbox, podman and gh are host binaries reached
# through flatpak-spawn wrappers (~/.local/bin/podman, ~/.local/bin/gh). This
# file exports the same configuration scripts/test-all-dbs.sh expects, so a
# non-interactive shell does not have to rediscover it.
#
# Usage:  source scripts/agent-env.sh
#         ./scripts/test-all-dbs.sh
set -u

if [ -z "${CONTAINER_CMD:-}" ]; then
    for candidate in podman podman-host docker; do
        if command -v "$candidate" >/dev/null 2>&1 && "$candidate" info >/dev/null 2>&1; then
            CONTAINER_CMD="$candidate"
            break
        fi
    done
fi
export CONTAINER_CMD="${CONTAINER_CMD:-}"

if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
    GH_CMD=gh
else
    GH_CMD=""
fi
export GH_CMD

if [ -n "${CONTAINER_CMD}" ]; then
    echo "container runtime: ${CONTAINER_CMD}"
else
    echo "container runtime: none found (install podman, or create a flatpak-spawn wrapper)" >&2
fi
if [ -n "${GH_CMD}" ]; then
    echo "github cli: ${GH_CMD}"
else
    echo "github cli: not authenticated (create a flatpak-spawn gh wrapper, then gh auth login)" >&2
fi
