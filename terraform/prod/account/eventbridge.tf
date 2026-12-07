# 보안 알림 흐름: 각 리전 GuardDuty → (서울이 아니면) 서울 기본 이벤트 버스 → 서울 규칙 → SNS 메일.
locals {
  guardduty_finding_pattern = jsonencode({
    source        = ["aws.guardduty"]
    "detail-type" = ["GuardDuty Finding"]
    detail = {
      severity = [{ numeric = [">=", var.guardduty_min_severity] }]
    }
  })
}

# 서울: 이 리전과 다른 리전에서 넘어온 GuardDuty 탐지 결과를 메일로 보낸다.
resource "aws_cloudwatch_event_rule" "guardduty_findings" {
  name          = "${local.name_prefix}-guardduty-findings"
  description   = "GuardDuty findings (all regions) to security alerts"
  event_pattern = local.guardduty_finding_pattern
}

resource "aws_cloudwatch_event_target" "guardduty_findings" {
  rule = aws_cloudwatch_event_rule.guardduty_findings.name
  arn  = aws_sns_topic.security_alerts.arn
}

# 서울: Access Analyzer 가 새로 찾은 외부 접근을 메일로 보낸다.
resource "aws_cloudwatch_event_rule" "access_analyzer_findings" {
  name        = "${local.name_prefix}-access-analyzer-findings"
  description = "Active IAM Access Analyzer findings to security alerts"
  event_pattern = jsonencode({
    source        = ["aws.access-analyzer"]
    "detail-type" = ["Access Analyzer Finding"]
    detail = {
      status = ["ACTIVE"]
    }
  })
}

resource "aws_cloudwatch_event_target" "access_analyzer_findings" {
  rule = aws_cloudwatch_event_rule.access_analyzer_findings.name
  arn  = aws_sns_topic.security_alerts.arn
}

# 서울 밖 리전: GuardDuty 탐지 결과를 서울 기본 이벤트 버스로 넘긴다.
resource "aws_cloudwatch_event_rule" "guardduty_forward" {
  for_each = local.other_regions

  region        = each.key
  name          = "${local.name_prefix}-guardduty-forward"
  description   = "Forward GuardDuty findings to ${var.aws_region}"
  event_pattern = local.guardduty_finding_pattern
}

resource "aws_cloudwatch_event_target" "guardduty_forward" {
  for_each = local.other_regions

  region   = each.key
  rule     = aws_cloudwatch_event_rule.guardduty_forward[each.key].name
  arn      = "arn:aws:events:${var.aws_region}:${var.account_id}:event-bus/default"
  role_arn = aws_iam_role.events_forward.arn
}
