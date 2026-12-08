provider "aws" {
  region              = var.aws_region
  profile             = var.aws_profile
  allowed_account_ids = [var.account_id]

  default_tags {
    tags = {
      Project     = "checkout"
      Environment = "prod"
      ManagedBy   = "terraform"
      Stack       = "bootstrap"
    }
  }
}
