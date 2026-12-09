# 주간 수동 스냅샷. 자동 스냅샷(add_on, 최근 7개)은 인스턴스를 지우면 함께 지워지고, 수동 스냅샷은 남는다.
# 매주 월요일 04:10(KST, 자동 스냅샷 03:00·DB 백업 03:30 뒤)에 Scheduler 가 Step Functions 를 실행한다.
#   1. 한국 날짜 이름(checkout-prod-weekly-YYYY-MM-DD)으로 스냅샷을 찍는다.
#   2. 새 스냅샷이 available 이 될 때까지 기다린다. error 가 되거나 90분 안에 안 되면 아무것도 지우지 않고 알린다.
#   3. 그 뒤에만, available 이고 weekly 태그가 붙은 스냅샷 가운데 최신 4개를 남기고 지운다. error 상태 weekly 스냅샷도 지운다.
#      인스턴스가 없어 찍지 못하면 아무것도 지우지 않는다.
#   4. 어느 단계든 실패하면 보안 알림 메일(prod/account 의 SNS)로 알린다.
# 매일 04:30(KST)에는 같은 상태 머신을 점검으로 돌린다(mode=check).
#   - 만든 지 30일 넘은 weekly 스냅샷은 개수와 상관없이 지운다(백업 보관 30일).
#   - 최근 8일 안에 available 이 된 weekly 스냅샷이 없으면 알린다. 주간 실행이 아예 돌지 않은 경우도 여기서 잡힌다.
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
    # 새 스냅샷이 available 이 될 때까지 2분마다 확인한다. 90분(45번) 안에 안 되면 실패로 알린다.
    check_interval_seconds = 120
    max_checks             = 45
    # 매일 점검: 만든 지 30일 넘은 weekly 스냅샷은 개수와 상관없이 지우고(백업 보관 30일), 8일 안에 완성된 것이 없으면 알린다.
    retention_days  = 30
    stale_days      = 8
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
    input    = jsonencode({ mode = "take" })

    retry_policy {
      maximum_retry_attempts       = 3
      maximum_event_age_in_seconds = 3600
    }
  }
}

resource "aws_scheduler_schedule" "snapshot_check" {
  name                         = "${local.name_prefix}-snapshot-check"
  group_name                   = aws_scheduler_schedule_group.snapshots.name
  description                  = "Daily check: expire weekly snapshots older than 30 days, alert when none is recent"
  schedule_expression          = "cron(30 4 * * ? *)"
  schedule_expression_timezone = "Asia/Seoul"
  state                        = var.snapshot_check_enabled ? "ENABLED" : "DISABLED"

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = aws_sfn_state_machine.weekly_snapshot.arn
    role_arn = aws_iam_role.snapshot_scheduler.arn
    input    = jsonencode({ mode = "check" })

    retry_policy {
      maximum_retry_attempts       = 3
      maximum_event_age_in_seconds = 3600
    }
  }
}
