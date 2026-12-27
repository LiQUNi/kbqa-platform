#!/usr/bin/env python3
"""S7-C CI 回归门禁：检查 surefire 报告里必选测试类未缺失、未失败且未被静默跳过。

用法: python3 scripts/ci/check-required-tests.py [reports_dir] [required_file] [min_total_tests]
退出码: 0 通过，1 失败（供 GitHub Actions / 本地等价 runner 使用）。
"""
import pathlib
import sys
import xml.etree.ElementTree as ET


def main() -> int:
    reports_dir = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "target/surefire-reports")
    required_file = pathlib.Path(sys.argv[2] if len(sys.argv) > 2 else "scripts/ci/required-tests.txt")
    min_total = int(sys.argv[3]) if len(sys.argv) > 3 else 400

    required = [
        line.strip()
        for line in required_file.read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.strip().startswith("#")
    ]
    missing, failed = [], []
    total_tests = 0
    for xml_path in sorted(reports_dir.glob("TEST-*.xml")):
        root = ET.parse(xml_path).getroot()
        total_tests += int(root.attrib.get("tests", 0))

    for cls in required:
        xml_path = reports_dir / f"TEST-{cls}.xml"
        if not xml_path.exists():
            missing.append(cls)
            continue
        root = ET.parse(xml_path).getroot()
        tests = int(root.attrib.get("tests", 0))
        failures = int(root.attrib.get("failures", 0))
        errors = int(root.attrib.get("errors", 0))
        skipped = int(root.attrib.get("skipped", 0))
        if tests <= 0 or failures > 0 or errors > 0 or skipped > 0:
            failed.append((cls, tests, failures, errors, skipped))

    print(f"[CI-GATE] required={len(required)} total_tests_in_reports={total_tests} min_total={min_total}")
    if missing:
        print("[CI-GATE] MISSING required suites:")
        for cls in missing:
            print(f"  - {cls}")
    if failed:
        print("[CI-GATE] FAILED/SKIPPED required suites:")
        for cls, tests, failures, errors, skipped in failed:
            print(f"  - {cls} tests={tests} failures={failures} errors={errors} skipped={skipped}")
    if total_tests < min_total:
        print(f"[CI-GATE] total tests {total_tests} below minimum {min_total} (possible silent skip/trim)")
    ok = not missing and not failed and total_tests >= min_total
    print("[CI-GATE] RESULT=" + ("PASS" if ok else "FAIL"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
