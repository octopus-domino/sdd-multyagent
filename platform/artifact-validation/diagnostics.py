"""Нормализация результатов фиксированных линтеров без сырого вывода и текста исходников."""
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET


def rule(value):
    """Только допустимый идентификатор правила, без произвольного сообщения."""
    return value[:80] if isinstance(value, str) and re.fullmatch(r"[A-Za-z0-9_.:/-]{1,160}", value) else "LINTER-FINDING"


def location(path, line, root):
    """Не раскрывает пути хоста; сохраняет относительный путь и положительный номер строки."""
    try:
        if not isinstance(path, str):
            raise ValueError()
        path = Path(path)
        relative = (root / path).resolve().relative_to(root.resolve()) if not path.is_absolute() else path.resolve().relative_to(root.resolve())
        text = relative.as_posix()
        if not re.fullmatch(r"[A-Za-z0-9_./-]{1,160}", text):
            raise ValueError()
        return text + (":" + str(line) if type(line) is int and 0 < line <= 1000000 else "")
    except (ValueError, OSError):
        return "bundle"


def spectral_rule(value):
    """Keep numeric diagnostic IDs without echoing arbitrary messages."""
    if type(value) is int and -1000000 <= value <= 1000000:
        return "SPECTRAL-CODE-" + str(value)
    return rule(value)


def findings(tool, raw, root):
    """Возвращает только идентификаторы правил и места нарушений. Ошибка формата блокирует проверку."""
    out = []
    if tool == "checkstyle":
        if b"<!DOCTYPE" in raw.upper():
            raise ValueError("DOCTYPE")
        doc = ET.fromstring(raw)
        if doc.tag != "checkstyle" or not doc.findall("file"):
            raise ValueError("Checkstyle report missing files")
        for file in doc.findall("file"):
            for error in file.findall("error"):
                out.append((rule(error.get("source")), location(file.get("name"), int(error.get("line", "0")), root), "FAIL"))
    elif tool == "pmd":
        doc = json.loads(raw)
        if not isinstance(doc["files"], list) or not isinstance(doc["processingErrors"], list) or not isinstance(doc["configurationErrors"], list):
            raise ValueError("PMD report invalid")
        for file in doc["files"]:
            for item in file["violations"]:
                out.append((rule(item["rule"]), location(file["filename"], item.get("beginline"), root), "FAIL"))
        if doc["processingErrors"] or doc["configurationErrors"]:
            out.append(("PMD-EXECUTION", "bundle", "ERROR"))
    elif tool == "spectral":
        doc = json.loads(raw)
        if not isinstance(doc, list):
            raise ValueError("Spectral report invalid")
        for item in doc:
            severity = item["severity"]
            if type(severity) is not int or severity not in (0, 1, 2, 3):
                raise ValueError("Spectral severity invalid")
            line = item.get("range", {}).get("start", {}).get("line")
            out.append((spectral_rule(item["code"]), location(item.get("source"), line+1 if type(line) is int else None, root),
                        "FAIL" if severity == 0 else "WARN"))
    elif tool == "shellcheck":
        doc = json.loads(raw)
        if not isinstance(doc, list):
            raise ValueError("ShellCheck report invalid")
        for item in doc:
            if type(item["code"]) is not int:
                raise ValueError("ShellCheck code invalid")
            out.append(("SC" + str(item["code"]), location(item["file"], item.get("line"), root), "FAIL"))
    else:
        raise ValueError("Unknown report format")
    return out
