# 계정 전체에서 S3 공개를 막는다. 버킷마다 설정을 잊어도 공개되지 않는다.
resource "aws_s3_account_public_access_block" "main" {
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# 서울에서 새로 만드는 EBS 볼륨을 기본으로 암호화한다(EC2 로 옮길 때 대비). 추가 비용이 없다.
resource "aws_ebs_encryption_by_default" "main" {
  enabled = true
}
