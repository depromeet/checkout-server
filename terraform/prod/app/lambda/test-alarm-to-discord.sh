#!/usr/bin/env bash
# alarm_to_discord.py(CloudWatch 경보 → 디스코드 Lambda)를 검사한다. boto3 없이 표준 라이브러리만 쓴다.
# 실행: terraform/prod/app/lambda/test-alarm-to-discord.sh
set -euo pipefail

PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s "$(cd "$(dirname "$0")" && pwd)" -p 'test_*.py'
