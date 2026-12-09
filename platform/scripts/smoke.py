#!/usr/bin/env python3
"""Сквозная проверка API на локальном стенде с отдельной тестовой БД.
Не заменяет испытания реальных моделей, нагрузки, IAM и безопасности.
"""
import json
import os
import uuid
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from urllib.error import HTTPError


class NoRedirect(HTTPRedirectHandler):
    """Запрещает следовать неожиданным перенаправлениям тестируемого сервиса."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        """Не создавать запрос по адресу, возвращённому сервером."""
        return None


OPENER = build_opener(ProxyHandler({}), NoRedirect())
K = "http://127.0.0.1:8087"
G = "http://127.0.0.1:8088"
READ = os.environ["SDD_KNOWLEDGE_READ_TOKEN"]
WRITE = os.environ["SDD_KNOWLEDGE_WRITE_TOKEN"]
APPROVE = os.environ["SDD_KNOWLEDGE_APPROVE_TOKEN"]
OTHER = os.environ["SDD_KNOWLEDGE_OTHER_TOKEN"]
CHAT = os.environ["SDD_GATEWAY_CHAT_TOKEN"]
EMBED = os.environ["SDD_GATEWAY_EMBED_TOKEN"]
COUNT = 0


def call(base, path, token, body=None, status=200):
    """Проверяет статус; не выводит переданные токены и тексты."""
    global COUNT
    headers = {"Authorization": "Bearer " + token, "Content-Type": "application/json"}
    data = None if body is None else json.dumps(body).encode("utf-8")
    request = Request(base + path, data=data, headers=headers)
    try:
        with OPENER.open(request, timeout=90) as response:
            actual = response.status
            result = json.load(response)
    except HTTPError as error:
        actual = error.code
        result = json.load(error)
    assert actual == status, (path, actual, status)
    COUNT += 1
    return result


def main():
    """Проверяет транспорт, границы доступа, версии и сохранение ссылок."""
    models = call(G, "/v1/models", CHAT)["data"]
    assert {m["id"] for m in models} == {"reasoning"}
    result = call(G, "/v1/chat/completions", CHAT, {
        "model": "reasoning", "messages": [{"role": "user", "content": "fixture"}]})
    assert result["choices"][0]["message"]["content"] == "fixture-only"
    call(G, "/v1/chat/completions", EMBED, {"model": "reasoning", "messages": []}, 403)
    call(G, "/v1/chat/completions", CHAT, {"model": "reasoning", "messages": [], "url": "http://invalid"}, 400)
    result = call(G, "/v1/embeddings", EMBED, {"model": "embedding", "input": ["test", "test2"]})
    assert len(result["data"]) == 2 and len(result["data"][0]["embedding"]) == 4

    doc = "DEMO-" + uuid.uuid4().hex
    path = "/v1/documents/" + doc
    unique = "marker" + uuid.uuid4().hex
    payload = {"revision": "1", "title": "Учебная политика", "source": "git:demo/policy.md",
               "sourceRevision": "demo-1", "service": "certificate-validation",
               "content": "# Правило\n" + unique + " недостаточно сведений"}
    query = {"query": unique, "service": "certificate-validation", "mode": "lexical"}
    call(K, path + "/revisions", READ, payload, 403)
    call(K, path + "/revisions", WRITE, payload, 201)
    call(K, path + "/revisions", WRITE, payload, 409)
    call(K, path, READ, status=404)
    assert call(K, "/v1/knowledge/search", READ, query)["results"] == []
    change = {"revision": "1", "expectedCurrentRevision": None, "approvalRef": "SYNTHETIC-APPROVAL"}
    call(K, path + "/activate", WRITE, change, 403)
    call(K, path + "/activate", APPROVE, change)
    assert call(K, path, READ)["revision"] == "1"
    call(K, path, OTHER, status=404)
    assert call(K, "/v1/knowledge/search", OTHER, query)["results"] == []
    assert call(K, "/v1/knowledge/search", READ, dict(query, service="signing"))["results"] == []
    assert call(K, "/v1/knowledge/search", READ, query)["results"][0]["documentId"] == doc
    hybrid = call(K, "/v1/knowledge/search", READ, dict(query, mode="hybrid"))
    assert any(hit["documentId"] == doc for hit in hybrid["results"])
    package = call(K, "/v1/context-packages", READ, dict(query, storyId="US-DEMO", maxChars=4000), 201)
    package_path = "/v1/context-packages/" + package["id"]
    assert call(K, package_path, READ)["items"][0]["revision"] == "1"
    call(K, package_path, OTHER, status=404)
    call(K, package_path, WRITE, status=404)
    call(K, path + "/revisions", WRITE, dict(payload, revision="2", sourceRevision="demo-2"), 201)
    call(K, path + "/activate", APPROVE, dict(change, revision="2"), 409)
    call(K, path + "/activate", APPROVE, dict(change, revision="2", expectedCurrentRevision="1"))
    call(K, package_path, READ, status=409)
    call(K, path + "/revoke", APPROVE, {"expectedCurrentRevision": "2", "reasonRef": "SYNTHETIC-REVOKE"})
    call(K, path, READ, status=404)
    call(K, path + "/activate", APPROVE, change)
    call(K, package_path, READ, status=409)
    assert len(call(K, path + "/revisions", WRITE)) == 2
    print(f"PASS: {COUNT} HTTP-проверок на синтетическом стенде")


if __name__ == "__main__":
    main()
