#!/usr/bin/env bash
# Fails when a Trivy JSON report holds a vulnerability scoring CVSS 7.0 or higher.
# The highest score from any source counts; an unscored HIGH or CRITICAL also fails.
set -euo pipefail

if [ "$#" -eq 0 ]; then
  echo "usage: $0 <trivy-report.json>..." >&2
  exit 2
fi

findings=$(jq -r '
  .Results[]? | .Vulnerabilities[]?
  | ([.CVSS[]? | .V40Score, .V3Score, .V2Score | numbers] | max) as $score
  | select(if $score == null then .Severity == "HIGH" or .Severity == "CRITICAL"
           else $score >= 7.0 end)
  | [.VulnerabilityID, ($score // .Severity | tostring), .PkgName, .InstalledVersion,
     (.FixedVersion // "no fix")]
  | @tsv' "$@" | sort -u)

if [ -n "$findings" ]; then
  printf 'ID\tCVSS\tPackage\tInstalled\tFixed in\n%s\n' "$findings"
  echo "FAIL: $(printf '%s\n' "$findings" | wc -l) findings at CVSS 7.0 or higher" >&2
  exit 1
fi
echo "OK: no findings at CVSS 7.0 or higher"
