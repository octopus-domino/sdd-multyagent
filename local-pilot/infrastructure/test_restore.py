"""Regression checks for WSL TAR path normalization; no Podman or real data."""
import io
from pathlib import Path
import tarfile
import tempfile
import unittest

from restore import PREFIX, normalize_archive


class RestoreArchiveTest(unittest.TestCase):
    def test_normalizes_both_prefix_forms_and_preserves_metadata(self):
        for leading in ("", "./"):
            with self.subTest(leading=leading), tempfile.TemporaryDirectory() as temp:
                volume = "synthetic"
                prefix = f"{leading}{PREFIX}/{volume}/_data"
                path = Path(temp) / "backup.tar.gz"
                with tarfile.open(path, "w:gz", format=tarfile.PAX_FORMAT) as archive:
                    directory = tarfile.TarInfo(prefix)
                    directory.type = tarfile.DIRTYPE
                    directory.uid = directory.gid = 999
                    directory.mode = 0o700
                    archive.addfile(directory)
                    entry = tarfile.TarInfo(prefix + "/PG_VERSION")
                    entry.uid = entry.gid = 999
                    entry.mode = 0o600
                    entry.size = 3
                    entry.pax_headers = {"path": entry.name}
                    archive.addfile(entry, io.BytesIO(b"16\n"))
                output = io.BytesIO()
                normalize_archive(path, volume, output)
                with tarfile.open(fileobj=output, mode="r:gz") as archive:
                    self.assertEqual(archive.getnames(), [".", "PG_VERSION"])
                    entry = archive.getmember("PG_VERSION")
                    self.assertEqual((entry.uid, entry.gid, entry.mode), (999, 999, 0o600))
                    self.assertEqual(archive.extractfile(entry).read(), b"16\n")

    def test_rejects_outside_volume(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "backup.tar.gz"
            with tarfile.open(path, "w:gz") as archive:
                archive.addfile(tarfile.TarInfo("outside"))
            with self.assertRaisesRegex(RuntimeError, "Unexpected archive member"):
                normalize_archive(path, "synthetic", io.BytesIO())


if __name__ == "__main__":
    unittest.main()
