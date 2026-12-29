variable "account_id" {
  description = "운영 AWS 계정 ID. 다른 계정에 잘못 적용하지 않도록 provider 가 확인한다"
  type        = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.account_id))
    error_message = "account_id 는 12자리 숫자다."
  }
}

variable "aws_profile" {
  description = "운영 계정 자격 증명이 있는 로컬 AWS CLI 프로필"
  type        = string
  default     = "checkout-prod"
}

variable "aws_region" {
  description = "리전"
  type        = string
  default     = "ap-northeast-2"
}

variable "backup_retention_days" {
  description = "DB 덤프(postgres/) 보관 기간(일). 만료 뒤 이전 버전으로 하루 더 남았다가 삭제 대상이 된다"
  type        = number
  default     = 30
}

variable "log_retention_days" {
  description = "로그 원본(logs/) 보관 기간(일). PRD COMMON-07 이용 기록 90일"
  type        = number
  default     = 90
}

variable "site_address" {
  description = "운영 API 호스트 이름. Caddy 가 이 이름으로 인증서를 받는다"
  type        = string
  default     = "api.check-out.dev"
}

locals {
  name_prefix = "checkout-prod"

  # 서버는 이 경로 아래 파라미터를 모두 읽어 .env 를 만든다. 파라미터 이름 = 환경변수 이름.
  env_path = "/checkout/prod/env"

  # 디스코드 웹훅 주소 파라미터. 디스코드 전송 Lambda 가 실행할 때 읽는다(lambda.tf).
  discord_webhook_parameter = "${local.env_path}/DISCORD_WEBHOOK_URL"

  backup_bucket_name = "${local.name_prefix}-backup-${var.account_id}"

  # 사용자 사진과 썸네일을 두는 버킷.
  images_bucket_name = "${local.name_prefix}-images-${var.account_id}"

  # 비밀이 아닌 설정. 값이 레포에 있어도 되는 것만 둔다.
  plain_env = {
    SPRING_PROFILES_ACTIVE = "prod"
    SITE_ADDRESS           = var.site_address
    DB_NAME                = "checkout"
    DB_USERNAME            = "checkout"
    SQS_REGION             = var.aws_region
    S3_REGION              = var.aws_region
  }
}
