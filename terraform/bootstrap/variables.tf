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
  description = "state 버킷 리전"
  type        = string
  default     = "ap-northeast-2"
}

locals {
  # 버킷 이름은 전역에서 유일해야 해서 계정 ID 를 붙인다. 계정 ID 는 tfvars 에만 둔다.
  state_bucket_name = "checkout-prod-tfstate-${var.account_id}"
}
