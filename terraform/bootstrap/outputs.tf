output "state_bucket" {
  description = "prod 의 backend.hcl 에 넣을 버킷 이름"
  value       = aws_s3_bucket.state.bucket
}
