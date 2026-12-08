#!/bin/bash
set -e
cd "$(dirname "$0")/.."
echo "=== Building KBQA Platform Docker image ==="
docker build --network=host -t kbqa-platform:local . 2>&1
echo "=== Build exit code: $? ==="
