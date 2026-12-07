output "security_alerts_topic_arn" {
  description = "보안 알림 SNS 토픽. 다른 스택의 경보도 여기로 보낼 수 있다"
  value       = aws_sns_topic.security_alerts.arn
}

output "cloudtrail_bucket" {
  description = "CloudTrail 로그 버킷"
  value       = aws_s3_bucket.cloudtrail.bucket
}
