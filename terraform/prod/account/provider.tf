# 다른 리전 자원은 provider 별칭 대신 자원의 region 인자로 만든다(AWS provider 6).
provider "aws" {
  region              = var.aws_region
  profile             = var.aws_profile
  allowed_account_ids = [var.account_id]

  default_tags {
    tags = {
      Project     = "checkout"
      Environment = "prod"
      ManagedBy   = "terraform"
      Stack       = "account"
    }
  }
}
