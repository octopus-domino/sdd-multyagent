"""Synthetic identity/port/mount regression tests; never contact WSL or Podman."""
import unittest

from resume import TARGETS, validate_container


def fixture(target):
    name, image, network, volume, ports = target
    return {
        "Name": name,
        "Image": image.removeprefix("sha256:"),
        "HostConfig": {
            "NetworkMode": network,
            "PortBindings": {k: [{"HostIp": host, "HostPort": port}
                                 for host, port in pairs] for k, pairs in ports.items()},
            "Privileged": False,
        },
        "NetworkSettings": {"Networks": {network: {}}},
        "Mounts": ([{"Type": "volume", "Name": volume,
                     "Destination": "/var/lib/postgresql/data", "RW": True}] if volume else []),
        "Config": {"User": "postgres" if volume else ""},
    }


class ResumeTest(unittest.TestCase):
    def test_accepts_exact_targets(self):
        for target in TARGETS:
            with self.subTest(target=target[0]):
                validate_container(fixture(target), *target)

    def test_rejects_modified_image(self):
        target = TARGETS[0]
        state = fixture(target)
        state["Image"] = "0" * 64
        with self.assertRaises(RuntimeError):
            validate_container(state, *target)

    def test_rejects_changed_volume(self):
        target = TARGETS[0]
        state = fixture(target)
        state["Mounts"][0]["Name"] = "other-project"
        with self.assertRaises(RuntimeError):
            validate_container(state, *target)

    def test_rejects_public_database_port(self):
        target = TARGETS[1]
        state = fixture(target)
        state["HostConfig"]["PortBindings"]["5432/tcp"] = [{"HostIp": "0.0.0.0", "HostPort": "5432"}]
        with self.assertRaises(RuntimeError):
            validate_container(state, *target)

    def test_rejects_extra_network_and_privileged(self):
        target = TARGETS[2]
        state = fixture(target)
        state["NetworkSettings"]["Networks"]["other"] = {}
        with self.assertRaises(RuntimeError):
            validate_container(state, *target)
        state = fixture(target)
        state["HostConfig"]["Privileged"] = True
        with self.assertRaises(RuntimeError):
            validate_container(state, *target)

    def test_accepts_stopped_network_metadata(self):
        target = TARGETS[0]
        state = fixture(target)
        state["NetworkSettings"]["Networks"] = {}
        validate_container(state, *target)


if __name__ == "__main__":
    unittest.main()
