# CloudWatch 경보를 디스코드 운영 경보 채널로 보내는 Lambda. 코드는 lambda/alarm_to_discord.py.
#
# 웹훅 주소는 Grafana 경보와 같은 SSM 파라미터(DISCORD_WEBHOOK_URL, put-param.sh 로 넣음)를 Lambda 가 부를 때마다 읽는다.
# Terraform 은 값을 읽지 않는다. 읽으면 plan·state 와 Lambda 설정에 주소가 남는다.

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

resource "aws_lambda_permission" "alarm_to_discord_sns" {
  statement_id  = "AllowOpsAlertsTopic"
  action        = "lambda:InvokeFunction"
  function_name = aws_lambda_function.alarm_to_discord.function_name
  principal     = "sns.amazonaws.com"
  source_arn    = aws_sns_topic.ops_alerts.arn
}
