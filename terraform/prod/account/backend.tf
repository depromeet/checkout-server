# 버킷·프로필은 backend.hcl(커밋하지 않음)로 넘긴다: terraform init -backend-config=../backend.hcl
terraform {
  backend "s3" {
    key          = "prod/account/terraform.tfstate"
    region       = "ap-northeast-2"
    encrypt      = true
    use_lockfile = true
  }
}
