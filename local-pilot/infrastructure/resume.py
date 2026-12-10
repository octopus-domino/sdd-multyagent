"""Restart only the already accepted Podman cutover; never create or restore data."""
import json
from start import (PILOT_VOL, KANEO_VOL, PILOT_IMAGE, KANEO_DB_IMAGE, PILOT_DB,
                   KANEO_DB, KANEO_APP, NETWORK, PILOT_NETWORK, PGDATA, wait_db,
                   health, pod, output, require, sql, image_id)

KANEO_IMAGE = "sha256:cc142b4a416e6437851d25fe9dc81f953a6e79031858f148f2f00299f2a0b23f"
TARGETS = (
    (PILOT_DB, PILOT_IMAGE, PILOT_NETWORK, PILOT_VOL, {"5432/tcp": [("127.0.0.1", "55432")]}),
    (KANEO_DB, KANEO_DB_IMAGE, NETWORK, KANEO_VOL, {}),
    (KANEO_APP, KANEO_IMAGE, NETWORK, None, {"5173/tcp": [("127.0.0.1", "8095")]}),
)


def validate_container(state, name, image, network, volume, ports):
    require(state["Name"].lstrip("/") == name, "Unexpected container name")
    require("sha256:" + state["Image"].removeprefix("sha256:") == image,
            f"{name}: accepted image mismatch")
    host = state["HostConfig"]
    bindings = {key: sorted((item["HostIp"], str(item["HostPort"])) for item in (values or []))
                for key, values in (host.get("PortBindings") or {}).items() if values}
    require(bindings == ports, f"{name}: port binding mismatch")
    networks = (state.get("NetworkSettings") or {}).get("Networks") or {}
    require(host.get("NetworkMode") == network or set(networks) == {network},
            f"{name}: unexpected network")
    require(not networks or set(networks) == {network}, f"{name}: extra networks")
    if volume:
        mounts = state["Mounts"]
        require(len(mounts) == 1 and mounts[0]["Type"] == "volume"
                and mounts[0]["Name"] == volume and mounts[0]["Destination"] == PGDATA
                and mounts[0].get("RW") is True, f"{name}: restored volume mismatch")
        require(state["Config"]["User"] == "postgres", f"{name}: unexpected database user")
    require(not host.get("Privileged"), f"{name}: privileged container forbidden")


def main():
    require(output("info", "--format", "{{.Host.Security.Rootless}}") == "true",
            "Rootless Podman required")
    # Validate all existing objects before starting any. No image pulls, no create/rm.
    for name, image, network, volume, ports in TARGETS:
        require(image_id(image) == image, "Accepted image missing")
        require(pod("network", "exists", network, allowed=(0, 1)).returncode == 0,
                f"Missing accepted network {network}")
        state = json.loads(output("inspect", name))[0]
        validate_container(state, name, image, network, volume, ports)
        if volume:
            dest = output("volume", "inspect", "--format", "{{.Mountpoint}}", volume)
            require(dest.startswith("/home/sddinfra/") and dest.endswith("/_data"),
                    "Unexpected volume path")
            require(output("unshare", "/usr/bin/cat", dest + "/PG_VERSION") == "16",
                    "Restored PGDATA required")
            expected = "999:999" if name == PILOT_DB else "70:70"
            require(output("unshare", "/usr/bin/stat", "-c", "%u:%g", dest) == expected,
                    "Unexpected PGDATA ownership")
    for name, _, _, _, _ in TARGETS:
        state = output("inspect", "--format", "{{.State.Status}}", name)
        if state != "running":
            require(state in ("created", "configured", "exited", "stopped"),
                    f"{name}: uncertain state {state}; inspect manually")
            pod("start", name)
        else:
            print(f"REUSE: {name}", flush=True)
        if name == PILOT_DB:
            wait_db(name, "postgres", "sdd_knowledge_test")
            require(sql(name, "postgres", "sdd_knowledge_test",
                        "SELECT to_regclass('knowledge.document') IS NOT NULL;") == "t",
                    "Expected knowledge schema missing")
            flowable = sql(name, "postgres", "sdd_orchestrator_test",
                           "SELECT count(*) FROM pg_tables WHERE schemaname='flowable';")
            require(flowable.isdigit() and int(flowable) > 0,
                    "Expected Flowable schema missing")
        elif name == KANEO_DB:
            wait_db(name, "kaneo", "kaneo")
            require(sql(name, "kaneo", "kaneo",
                        "SELECT to_regclass('public.task') IS NOT NULL AND "
                        "to_regclass('public.workspace') IS NOT NULL;") == "t",
                    "Expected Kaneo schema missing")
        else:
            health()
    print("PASS: existing infrastructure resumed; no image pull or volume creation", flush=True)


if __name__ == "__main__":
    main()
