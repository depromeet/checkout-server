# prod/app 의 큐·파라미터 경로·백업 버킷을 읽는다.
data "terraform_remote_state" "app" {
  backend = "s3"

  config = {
    bucket  = var.state_bucket
    key     = "prod/app/terraform.tfstate"
    region  = var.aws_region
    profile = var.aws_profile
  }
}

# prod/account 의 보안 알림 토픽. 주간 스냅샷 실패를 같은 메일로 알린다.
data "terraform_remote_state" "account" {
  backend = "s3"

  config = {
    bucket  = var.state_bucket
    key     = "prod/account/terraform.tfstate"
    region  = var.aws_region
    profile = var.aws_profile
  }
}
