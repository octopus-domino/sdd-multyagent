"""Authenticated host-side content cache. A miss is safe to refill, never a partial execution."""
import base64
import hashlib
from collections import OrderedDict
from protocol import Rejected, RESOURCES, MAX_JOB, canonical, decode, exact, execution, sha, uuid_text


class Snapshots:
    # Each listener is serial (HTTPServer). No filesystem paths or arbitrary fetch URLs.
    def __init__(self, capacity=128 << 20):
        self.cache = OrderedDict()
        self.capacity = capacity
        self.used = 0

    def stage(self, item):
        exact(item, ("runId", "profile", "sha256", "data"))
        key = (uuid_text(item["runId"]), item["profile"], sha(item["sha256"]))
        if item["profile"] not in ("artifact-verify", "maven-verify"):
            raise Rejected(400, "snapshot-profile")
        if item["data"] is not None:
            try:
                raw = base64.b64decode(item["data"], validate=True)
            except (TypeError, ValueError):
                raise Rejected(400, "snapshot-data") from None
            if len(raw) > 131072 or hashlib.sha256(raw).hexdigest() != key[2]:
                raise Rejected(400, "snapshot-digest")
            if key not in self.cache:
                self.cache[key] = raw
                self.used += len(raw)
                while self.used > self.capacity or len(self.cache) > 65536:
                    self.used -= len(self.cache.popitem(last=False)[1])
        if key in self.cache:
            self.cache.move_to_end(key)
        return {"sha256": key[2], "present": key in self.cache}

    def resolve(self, request):
        if "manifest" not in request:
            if "resource" in request:
                raise Rejected(400, "snapshot-required")
            return execution(request)
        exact(request, ("requestId", "runId", "snapshotSha256", "profile", "resource", "manifest"))
        resource = request["resource"]
        if not isinstance(resource,str) or resource not in RESOURCES or request["profile"] not in ("artifact-verify","maven-verify"):
            raise Rejected(400, "snapshot-profile")
        run = uuid_text(request["runId"])
        def read(keys, limit):
            if not isinstance(keys,list) or len(keys)>8192:
                raise Rejected(400, "snapshot-index")
            buf = bytearray()
            for digest in keys:
                blob = self.cache.get((run, request["profile"], sha(digest)))
                if blob is None:
                    raise Rejected(409, "snapshot-missing")
                if len(buf)+len(blob)>limit:
                    raise Rejected(413, "snapshot-capacity")
                buf.extend(blob)
            return bytes(buf)
        index = decode(read(request["manifest"], 4 << 20))
        if len(index)>8192:
            raise Rejected(413, "snapshot-capacity")
        job = dict(request)
        del job["manifest"]
        budget = RESOURCES[resource]
        files = job["files"] = {}
        for path, hashes in index.items():
            raw = read(hashes, budget)
            budget -= len(raw)
            try:
                files[path] = raw.decode("utf-8")
            except UnicodeError:
                raise Rejected(400, "snapshot-text") from None
        execution(job)
        if len(canonical(job)) > MAX_JOB:
            raise Rejected(413, "snapshot-encoding")
        return job
