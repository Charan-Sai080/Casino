#!/usr/bin/env bash
set -euo pipefail

mvn -q test -Dtest=ContractIntrospectorTest
echo ""
echo "Generated deterministic contract files:"
echo "  - docs/api-contract.generated.json"
echo "  - docs/api-contract.generated.md"
