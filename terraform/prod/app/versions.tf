# 앱이 쓰는 데이터 자원: 작업 큐(SQS)와 DLQ, 앱 설정·비밀값(SSM Parameter Store), DB 백업 버킷.
# 서버에 묶인 것(Lightsail, 노드 역할, 앱 IAM 사용자)은 prod/server 에 둔다.
terraform {
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
    archive = {
      source  = "hashicorp/archive"
      version = "~> 2.7"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.7"
    }
  }
}
