# 서버에 묶인 자원: Lightsail 인스턴스·고정 IP·공개 포트, SSM 노드 역할, 앱 SQS IAM 사용자, 로그 그룹,
# 운영 배포(GitHub OIDC 공급자, 배포 역할, 배포 명령 문서).
terraform {
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}
