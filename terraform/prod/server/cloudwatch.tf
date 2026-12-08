# 서버 로그. CloudWatch 에이전트가 journald 에서 읽어 올린다(에이전트 설정은 서버에서).
resource "aws_cloudwatch_log_group" "main" {
  for_each = local.log_groups

  name              = each.value
  retention_in_days = var.log_retention_days
}
