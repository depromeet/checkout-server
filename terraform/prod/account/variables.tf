variable "account_id" {
  description = "운영 AWS 계정 ID. 다른 계정에 잘못 적용하지 않도록 provider 가 확인한다"
  type        = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.account_id))
    error_message = "account_id 는 12자리 숫자다."
  }
}

variable "alert_emails" {
  description = "비용·보안 알림을 받을 메일 주소"
  type        = list(string)

  validation {
    condition     = length(var.alert_emails) > 0
    error_message = "알림 메일 주소가 하나 이상 있어야 한다."
  }
}

variable "aws_profile" {
  description = "운영 계정 자격 증명이 있는 로컬 AWS CLI 프로필"
  type        = string
  default     = "checkout-prod"
}

variable "aws_region" {
  description = "기본 리전. 보안 알림도 이 리전으로 모은다"
  type        = string
  default     = "ap-northeast-2"
}

variable "cloudtrail_lock_days" {
  description = "CloudTrail 로그를 누구도(관리자 포함) 지우거나 덮어쓸 수 없는 기간(일). S3 Object Lock COMPLIANCE"
  type        = number
  default     = 90
}

variable "cloudtrail_retention_days" {
  description = "CloudTrail 로그 보관 기간(일). 잠금 기간보다 길어야 한다"
  type        = number
  default     = 365
}

variable "guardduty_min_severity" {
  description = "메일로 받을 GuardDuty 탐지 결과의 최소 심각도. 4 이상이 중간, 7 이상이 높음"
  type        = number
  default     = 4
}

variable "monthly_budget_usd" {
  description = "월 비용 예산(USD)"
  type        = number
  default     = 35
}

locals {
  name_prefix = "checkout-prod"

  cloudtrail_bucket_name = "${local.name_prefix}-cloudtrail-${var.account_id}"
  cloudtrail_name        = local.name_prefix
  # 버킷 정책이 trail ARN 을 참조하므로, trail 자원을 참조하면 순환이 생긴다. 이름으로 만든다.
  cloudtrail_arn = "arn:aws:cloudtrail:${var.aws_region}:${var.account_id}:trail/${local.cloudtrail_name}"

  # 이 계정에서 쓸 수 있는 리전 전부. 유출된 키로 안 쓰는 리전에 자원을 만들어도 잡도록 GuardDuty 를 모두 켠다.
  enabled_regions = toset(data.aws_regions.enabled.names)
  other_regions   = setsubtract(local.enabled_regions, [var.aws_region])
}
