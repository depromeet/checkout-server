# 디스코드 전송 Lambda 의 실행 역할. 정책 문서는 data.tf.

resource "aws_iam_role" "alarm_to_discord" {
  name               = "${local.name_prefix}-alarm-to-discord"
  assume_role_policy = data.aws_iam_policy_document.alarm_to_discord_assume_role.json
}

resource "aws_iam_role_policy" "alarm_to_discord" {
  name   = "alarm-to-discord"
  role   = aws_iam_role.alarm_to_discord.id
  policy = data.aws_iam_policy_document.alarm_to_discord.json
}
