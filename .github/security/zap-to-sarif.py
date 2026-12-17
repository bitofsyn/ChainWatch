#!/usr/bin/env python3
"""ZAP JSON 보고서를 GitHub Code scanning 이 읽는 SARIF 로 바꾼다. 위험도 Medium 이상만 남긴다."""
import json
import re
import sys
from urllib.parse import urlsplit

# GitHub 의 security-severity 점수(Medium 4.0 이상, High 7.0 이상)
SEVERITY = {2: "5.0", 3: "8.0"}

# 받아들인 결과. (alertRef, 근거에 들어 있는 문자열): 이유
ACCEPTED = {
    ("90003", "fonts.googleapis.com"): "Google Fonts CSS 는 브라우저마다 내용이 달라 해시를 고정할 수 없다. "
                                      "CSP 로 스타일과 글꼴만 허용한다.",
}


def accepted(alert: dict, instance: dict) -> bool:
    return any(alert["alertRef"] == ref and part in instance.get("evidence", "") for ref, part in ACCEPTED)


def text(value: str) -> str:
    return re.sub(r"<[^>]+>", " ", value or "").strip() or "-"


def convert(reports: list[dict]) -> dict:
    rules, results = {}, []
    for report in reports:
        for site in report.get("site", []):
            for alert in site.get("alerts", []):
                risk = int(alert["riskcode"])
                if risk not in SEVERITY:
                    continue
                instances = [i for i in alert.get("instances", []) if not accepted(alert, i)]
                if not instances:
                    continue
                rule_id = f"zap-{alert['alertRef']}"
                rules[rule_id] = {
                    "id": rule_id,
                    "name": alert["name"],
                    "shortDescription": {"text": alert["name"]},
                    "fullDescription": {"text": text(alert.get("desc"))[:1000]},
                    "help": {"text": text(alert.get("solution"))},
                    "properties": {"tags": ["security"], "security-severity": SEVERITY[risk]},
                }
                # 같은 문제가 파라미터마다 반복되므로 메서드와 경로로 묶는다.
                places = {(i.get("method", ""), urlsplit(i["uri"]).path.strip("/")) for i in instances}
                for method, path in sorted(places):
                    results.append({
                        "ruleId": rule_id,
                        "level": "error" if risk == 3 else "warning",
                        "message": {"text": f"{alert['name']}: {method} /{path}"},
                        "locations": [{"physicalLocation": {
                            "artifactLocation": {"uri": f"zap/{path or 'index'}"},
                            "region": {"startLine": 1},
                        }}],
                    })
    return {
        "version": "2.1.0",
        "$schema": "https://json.schemastore.org/sarif-2.1.0.json",
        "runs": [{"tool": {"driver": {"name": "OWASP ZAP", "rules": list(rules.values())}}, "results": results}],
    }


if __name__ == "__main__":
    loaded = []
    for name in sys.argv[1:]:
        with open(name, encoding="utf-8") as file:
            loaded.append(json.load(file))
    json.dump(convert(loaded), sys.stdout, ensure_ascii=False)
