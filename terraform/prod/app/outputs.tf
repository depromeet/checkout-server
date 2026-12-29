# prod/server 가 terraform_remote_state 로 읽는다.
output "jobs_queue_arn" {
  description = "작업 큐 ARN. 앱 IAM 정책에 쓴다"
  value       = aws_sqs_queue.jobs.arn
}

output "jobs_dlq_arn" {
  description = "DLQ ARN. 경보에 쓴다"
  value       = aws_sqs_queue.jobs_dlq.arn
}

output "env_path" {
  description = "앱 환경변수 파라미터 경로"
  value       = local.env_path
}

output "backup_bucket_arn" {
  description = "DB 덤프 버킷 ARN. 서버 노드 역할에 올리기 권한을 준다"
  value       = aws_s3_bucket.backup.arn
}

output "backup_bucket" {
  description = "DB 덤프 버킷 이름"
  value       = aws_s3_bucket.backup.bucket
}

output "images_bucket_arn" {
  description = "이미지 버킷 ARN. 앱 IAM 정책에 쓴다"
  value       = aws_s3_bucket.images.arn
}
