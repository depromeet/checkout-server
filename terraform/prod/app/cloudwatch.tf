# 작업 큐 경보. 서버가 죽어도 울리게 서버 밖(CloudWatch)에 두고 운영 경보 토픽(sns.tf)으로 보낸다.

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

  # 처음 apply 때 구독보다 먼저 ALARM 이 되면 그 알림은 사라지고, ALARM 인 동안 다시 보내지 않는다.
  depends_on = [aws_sns_topic_subscription.ops_alerts_discord, aws_lambda_permission.alarm_to_discord_sns]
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

  # 처음 apply 때 구독보다 먼저 ALARM 이 되면 그 알림은 사라지고, ALARM 인 동안 다시 보내지 않는다.
  depends_on = [aws_sns_topic_subscription.ops_alerts_discord, aws_lambda_permission.alarm_to_discord_sns]
}

resource "aws_cloudwatch_log_group" "alarm_to_discord" {
  name              = "/aws/lambda/${local.name_prefix}-alarm-to-discord"
  retention_in_days = 30
}
