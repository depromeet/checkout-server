# 계정 단위 설정: 비용 알림, 감사 로그(CloudTrail), 외부 접근 분석(Access Analyzer), 위협 탐지(GuardDuty), 기본 보안 설정.
terraform {
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}
