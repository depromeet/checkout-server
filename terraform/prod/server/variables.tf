variable "account_id" {
  description = "운영 AWS 계정 ID. 다른 계정에 잘못 적용하지 않도록 provider 가 확인한다"
  type        = string

  validation {
    condition     = can(regex("^[0-9]{12}$", var.account_id))
    error_message = "account_id 는 12자리 숫자다."
  }
}

variable "state_bucket" {
  description = "Terraform state 버킷(terraform/bootstrap 의 output state_bucket). prod/app 의 출력을 읽는 데 쓴다"
  type        = string
}

variable "deploy_node_id" {
  description = "배포 명령을 보낼 SSM 관리 노드 ID(mi-...). 서버를 SSM 에 다시 등록하면 바뀐다. 새 서버를 등록하기 전(노드 ID 가 없을 때)은 비워 두고, 그동안 배포 역할은 명령을 보낼 수 없다"
  type        = string
  default     = null

  validation {
    condition     = var.deploy_node_id == null || can(regex("^mi-[0-9a-f]{17}$", var.deploy_node_id))
    error_message = "deploy_node_id 는 mi- 로 시작하는 SSM 관리 노드 ID 다."
  }
}

variable "availability_zone" {
  description = "Lightsail 가용 영역. 바꾸면 인스턴스를 새로 만들어야 한다"
  type        = string
  default     = "ap-northeast-2a"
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

variable "browser_ssh_enabled" {
  description = "22번 포트를 Lightsail 콘솔의 브라우저 SSH(lightsail-connect)에만 연다. 서버를 새로 만들어 SSM 에 등록할 때만 true 로 잠깐 켠다(docs/deployment.md 7절)"
  type        = bool
  default     = false
}

variable "ssh_enabled" {
  description = "22번 포트를 모든 주소에 연다. 정식 런칭 전까지 DB 조회(SSH 터널)용으로만 켜고, 런칭 전에 끈다(docs/deployment.md 7절 \"DB 조회\")"
  type        = bool
  default     = false
}

variable "bundle_id" {
  description = "Lightsail 요금제. medium_3_0 = 4GB·2 vCPU·80GB, 월 $24. 바꾸면 인스턴스를 새로 만들어야 한다(런북: 스냅샷으로 옮기기)"
  type        = string
  default     = "medium_3_0"
}

variable "snapshot_time" {
  description = "자동 스냅샷 시각(UTC, HH:00). 18:00 UTC = 03:00 KST"
  type        = string
  default     = "18:00"
}

locals {
  name_prefix = "checkout-prod"

  app = data.terraform_remote_state.app.outputs

  env_path_arn = "arn:aws:ssm:${var.aws_region}:${var.account_id}:parameter${local.app.env_path}"

  alert_topic_arn = data.terraform_remote_state.account.outputs.security_alerts_topic_arn

  # 이 레포의 OIDC 토큰 sub 는 조직·레포 이름 뒤에 숫자 ID 가 붙는다(docs/ci.md 6장). environment 를 쓰는 잡은 ref 대신 environment 가 붙는다.
  deploy_oidc_sub = "repo:depromeet@18240792/checkout-server@1452686604:environment:production"
}

variable "snapshot_check_enabled" {
  description = "매일 스냅샷 점검(30일 만료·미실행 알림)을 켤지. 인스턴스를 잃어 새로 찍지 못할 때 false 로 두면 마지막 주간 스냅샷이 지워지지 않는다(deployment.md \"죽은 서버 조사\")"
  type        = bool
  default     = true
}
