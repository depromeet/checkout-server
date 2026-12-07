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
