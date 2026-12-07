# prod state 를 두는 S3 버킷. 이 디렉터리만 state 를 로컬(terraform.tfstate, 커밋하지 않음)에 둔다.
terraform {
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}
