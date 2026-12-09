# 주간 수동 스냅샷. 자동 스냅샷(add_on, 최근 7개)은 인스턴스를 지우면 함께 지워지고, 수동 스냅샷은 남는다.
# 매주 월요일 04:10(KST, 자동 스냅샷 03:00·DB 백업 03:30 뒤)에 Scheduler 가 Step Functions 를 실행한다.
#   1. 한국 날짜 이름(checkout-prod-weekly-YYYY-MM-DD)으로 스냅샷을 찍는다.
#   2. 찍기 요청이 성공했을 때만, weekly 스냅샷 가운데 최신 4개를 남기고 지운다. 인스턴스가 없어 찍지 못하면 아무것도 지우지 않는다.
#   3. 어느 단계든 실패하면 보안 알림 메일(prod/account 의 SNS)로 알린다.
# Lambda 코드 없이 Step Functions 가 Lightsail API 를 바로 부른다. 정의는 weekly-snapshot.asl.json.tftpl.
locals {
  weekly_snapshot_prefix = "${local.name_prefix}-weekly-"
  weekly_snapshot_keep   = 4
  # 지우기 권한은 이 태그가 붙은 스냅샷에만 쓴다. 자동 스냅샷·손으로 찍은 스냅샷은 지울 수 없다.
  weekly_snapshot_tag = { key = "checkout-snapshot", value = "weekly" }
}

resource "aws_sfn_state_machine" "weekly_snapshot" {
  name     = "${local.name_prefix}-weekly-snapshot"
  role_arn = aws_iam_role.weekly_snapshot.arn
  definition = templatefile("${path.module}/weekly-snapshot.asl.json.tftpl", {
    instance_name   = aws_lightsail_instance.main.name
    snapshot_prefix = local.weekly_snapshot_prefix
    prefix_length   = length(local.weekly_snapshot_prefix)
    keep_count      = local.weekly_snapshot_keep
    tag_key         = local.weekly_snapshot_tag.key
    tag_value       = local.weekly_snapshot_tag.value
    alert_topic_arn = local.alert_topic_arn
  })
}

resource "aws_scheduler_schedule_group" "snapshots" {
  name = "${local.name_prefix}-snapshots"
}

resource "aws_scheduler_schedule" "weekly_snapshot" {
  name                         = "${local.name_prefix}-weekly-snapshot"
  group_name                   = aws_scheduler_schedule_group.snapshots.name
  description                  = "Run the weekly Lightsail snapshot state machine"
  schedule_expression          = "cron(10 4 ? * MON *)"
  schedule_expression_timezone = "Asia/Seoul"

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = aws_sfn_state_machine.weekly_snapshot.arn
    role_arn = aws_iam_role.snapshot_scheduler.arn

    retry_policy {
      maximum_retry_attempts       = 3
      maximum_event_age_in_seconds = 3600
    }
  }
}

# Scheduler 가 상태 머신을 시작할 때 쓰는 역할.
resource "aws_iam_role" "snapshot_scheduler" {
  name               = "${local.name_prefix}-snapshot-scheduler"
  description        = "EventBridge Scheduler role that starts the weekly snapshot state machine"
  assume_role_policy = data.aws_iam_policy_document.snapshot_scheduler_assume_role.json
}

resource "aws_iam_role_policy" "snapshot_scheduler" {
  name   = "${local.name_prefix}-snapshot-scheduler"
  role   = aws_iam_role.snapshot_scheduler.id
  policy = data.aws_iam_policy_document.snapshot_scheduler.json
}

# 상태 머신이 Lightsail·SNS 를 부를 때 쓰는 역할.
resource "aws_iam_role" "weekly_snapshot" {
  name               = "${local.name_prefix}-weekly-snapshot"
  description        = "Step Functions role that takes and rotates weekly Lightsail snapshots"
  assume_role_policy = data.aws_iam_policy_document.weekly_snapshot_assume_role.json
}

resource "aws_iam_role_policy" "weekly_snapshot" {
  name   = "${local.name_prefix}-weekly-snapshot"
  role   = aws_iam_role.weekly_snapshot.id
  policy = data.aws_iam_policy_document.weekly_snapshot.json
}
