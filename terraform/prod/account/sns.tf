# 보안 알림(GuardDuty, Access Analyzer) 메일. 구독하면 확인 메일이 가고, 링크를 눌러야 알림이 온다.
# EventBridge 가 AWS 관리 키(aws/sns)로 암호화된 토픽에는 발행하지 못해 암호화하지 않는다. 내용은 탐지 결과 요약이다.
resource "aws_sns_topic" "security_alerts" {
  name = "${local.name_prefix}-security-alerts"
}

resource "aws_sns_topic_policy" "security_alerts" {
  arn    = aws_sns_topic.security_alerts.arn
  policy = data.aws_iam_policy_document.security_alerts_topic.json
}

resource "aws_sns_topic_subscription" "security_alerts_email" {
  for_each = toset(var.alert_emails)

  topic_arn = aws_sns_topic.security_alerts.arn
  protocol  = "email"
  endpoint  = each.value
}
