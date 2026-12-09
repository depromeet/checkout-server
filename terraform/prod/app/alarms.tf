# 작업 큐 경보. 서버가 죽어도 울리게 서버 밖(CloudWatch)에 두고, SNS → Lambda 로 디스코드 운영 경보 채널에 보낸다.
# 대응은 docs/deployment.md "운영 서버 관측".
#
# 웹훅 주소는 Grafana 경보와 같은 SSM 파라미터(DISCORD_WEBHOOK_URL, put-param.sh 로 넣음)를 Lambda 가 부를 때마다 읽는다.
# Terraform 은 값을 읽지 않는다. 읽으면 plan·state 와 Lambda 설정에 주소가 남는다.

locals {
  discord_webhook_parameter = "${local.env_path}/DISCORD_WEBHOOK_URL"
}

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

# 워커가 멈추면 작업이 큐에 쌓인다. 앱은 작업을 받으면 바로 처리하므로 15분 넘게 기다린 메시지가 있으면 워커를 의심한다.
resource "aws_cloudwatch_metric_alarm" "jobs_oldest_age" {
  alarm_name        = "${local.name_prefix}-jobs-oldest-age"
  alarm_description = "작업 큐에서 15분 넘게 기다린 메시지가 있다. 워커가 멈췄을 수 있다"
  namespace         = "AWS/SQS"
  metric_name       = "ApproximateAgeOfOldestMessage"
  dimensions        = { QueueName = aws_sqs_queue.jobs.name }

  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 1
  comparison_operator = "GreaterThanThreshold"
  threshold           = 900
  # 큐가 오래 비어 있으면 SQS 가 지표를 보내지 않는다. 비어 있는 것은 정상이다.
  treat_missing_data = "notBreaching"

  alarm_actions = [aws_sns_topic.ops_alerts.arn]
  ok_actions    = [aws_sns_topic.ops_alerts.arn]
}

# 작업 큐에서 5번 받고도 지워지지 않은 메시지. 앱은 DB 시도 3번에서 작업을 끝내므로 정상이면 DLQ 에 오지 않는다.
resource "aws_cloudwatch_metric_alarm" "jobs_dlq_messages" {
  alarm_name        = "${local.name_prefix}-jobs-dlq-messages"
  alarm_description = "DLQ 에 메시지가 있다. 앱이 작업 메시지를 처리하다 죽거나 지우지 못했다"
  namespace         = "AWS/SQS"
  metric_name       = "ApproximateNumberOfMessagesVisible"
  dimensions        = { QueueName = aws_sqs_queue.jobs_dlq.name }

  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 1
  comparison_operator = "GreaterThanOrEqualToThreshold"
  threshold           = 1
  treat_missing_data  = "notBreaching"

  alarm_actions = [aws_sns_topic.ops_alerts.arn]
  ok_actions    = [aws_sns_topic.ops_alerts.arn]
}

# .terraform/ 는 커밋하지 않는다.
data "archive_file" "alarm_to_discord" {
  type        = "zip"
  source_file = "${path.module}/lambda/alarm_to_discord.py"
  output_path = "${path.module}/.terraform/build/alarm_to_discord.zip"
}

resource "aws_lambda_function" "alarm_to_discord" {
  function_name    = "${local.name_prefix}-alarm-to-discord"
  description      = "CloudWatch 경보를 디스코드 운영 경보 채널로 보낸다"
  role             = aws_iam_role.alarm_to_discord.arn
  runtime          = "python3.13"
  architectures    = ["arm64"]
  handler          = "alarm_to_discord.handler"
  filename         = data.archive_file.alarm_to_discord.output_path
  source_code_hash = data.archive_file.alarm_to_discord.output_base64sha256
  memory_size      = 128
  timeout          = 15

  environment {
    variables = {
      # 파라미터 이름만 둔다. 값(웹훅 주소)은 실행할 때 읽는다.
      WEBHOOK_PARAMETER = local.discord_webhook_parameter
    }
  }

  depends_on = [aws_cloudwatch_log_group.alarm_to_discord]
}

resource "aws_cloudwatch_log_group" "alarm_to_discord" {
  name              = "/aws/lambda/${local.name_prefix}-alarm-to-discord"
  retention_in_days = 30
}

resource "aws_lambda_permission" "alarm_to_discord_sns" {
  statement_id  = "AllowOpsAlertsTopic"
  action        = "lambda:InvokeFunction"
  function_name = aws_lambda_function.alarm_to_discord.function_name
  principal     = "sns.amazonaws.com"
  source_arn    = aws_sns_topic.ops_alerts.arn
}

resource "aws_iam_role" "alarm_to_discord" {
  name               = "${local.name_prefix}-alarm-to-discord"
  assume_role_policy = data.aws_iam_policy_document.alarm_to_discord_assume_role.json
}

resource "aws_iam_role_policy" "alarm_to_discord" {
  name   = "alarm-to-discord"
  role   = aws_iam_role.alarm_to_discord.id
  policy = data.aws_iam_policy_document.alarm_to_discord.json
}
