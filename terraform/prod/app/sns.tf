# 운영 경보 토픽. CloudWatch 경보(cloudwatch.tf)를 받아 디스코드 전송 Lambda(lambda.tf)로 넘긴다. 대응은 docs/deployment.md "운영 서버 관측".

# 경보 요약(경보 이름·지표 값)만 지나가 암호화하지 않는다. CloudWatch 는 AWS 관리 키(aws/sns)로 암호화한 토픽에 발행하지 못한다.
resource "aws_sns_topic" "ops_alerts" {
  name = "${local.name_prefix}-ops-alerts"
}

resource "aws_sns_topic_policy" "ops_alerts" {
  arn    = aws_sns_topic.ops_alerts.arn
  policy = data.aws_iam_policy_document.ops_alerts_topic.json
}

resource "aws_sns_topic_subscription" "ops_alerts_discord" {
  topic_arn = aws_sns_topic.ops_alerts.arn
  protocol  = "lambda"
  endpoint  = aws_lambda_function.alarm_to_discord.arn
}
