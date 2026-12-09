# 주 1회 수동 스냅샷. 자동 스냅샷(add_on, 최근 7개)은 인스턴스를 지우면 함께 지워지고, 수동 스냅샷은 남는다.
# Lambda 없이 EventBridge Scheduler 가 Lightsail API 를 바로 부른다.
# 칸 네 개(weekly-1~4)를 돌려 쓴다. 칸 n 은 매달 n번째 월요일 04:00(KST)에 같은 이름의 스냅샷을 지우고, 04:10에 다시 찍는다.
# 그래서 최근 4주치 4개가 남는다(다섯째 월요일은 건너뛴다). 자동 스냅샷(03:00)·DB 백업(03:30) 뒤에 돈다.
# 처음 한 달은 지울 스냅샷이 없어 지우기 호출이 실패로 남는다. 정상이다.
locals {
  weekly_snapshot_slots = toset(["1", "2", "3", "4"])
}

resource "aws_scheduler_schedule" "snapshot_delete" {
  for_each = local.weekly_snapshot_slots

  name                         = "${local.name_prefix}-snapshot-delete-${each.key}"
  description                  = "Delete weekly Lightsail snapshot slot ${each.key} before retaking it"
  schedule_expression          = "cron(0 4 ? * MON#${each.key} *)"
  schedule_expression_timezone = "Asia/Seoul"

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = "arn:aws:scheduler:::aws-sdk:lightsail:deleteInstanceSnapshot"
    role_arn = aws_iam_role.snapshot_scheduler.arn
    # Lightsail API 요청 본문의 이름(camelCase) 그대로 쓴다. Scheduler 는 만들 때 이 값을 검사하지 않는다.
    input = jsonencode({
      instanceSnapshotName = "${local.name_prefix}-weekly-${each.key}"
    })

    retry_policy {
      maximum_retry_attempts = 0
    }
  }
}

resource "aws_scheduler_schedule" "snapshot_create" {
  for_each = local.weekly_snapshot_slots

  name                         = "${local.name_prefix}-snapshot-create-${each.key}"
  description                  = "Take weekly Lightsail snapshot slot ${each.key}"
  schedule_expression          = "cron(10 4 ? * MON#${each.key} *)"
  schedule_expression_timezone = "Asia/Seoul"

  flexible_time_window {
    mode = "OFF"
  }

  target {
    arn      = "arn:aws:scheduler:::aws-sdk:lightsail:createInstanceSnapshot"
    role_arn = aws_iam_role.snapshot_scheduler.arn
    input = jsonencode({
      instanceName         = aws_lightsail_instance.main.name
      instanceSnapshotName = "${local.name_prefix}-weekly-${each.key}"
    })

    retry_policy {
      maximum_retry_attempts       = 3
      maximum_event_age_in_seconds = 3600
    }
  }
}

resource "aws_iam_role" "snapshot_scheduler" {
  name               = "${local.name_prefix}-snapshot-scheduler"
  description        = "EventBridge Scheduler role that rotates weekly Lightsail snapshots"
  assume_role_policy = data.aws_iam_policy_document.snapshot_scheduler_assume_role.json
}

resource "aws_iam_role_policy" "snapshot_scheduler" {
  name   = "${local.name_prefix}-snapshot-scheduler"
  role   = aws_iam_role.snapshot_scheduler.id
  policy = data.aws_iam_policy_document.snapshot_scheduler.json
}

data "aws_iam_policy_document" "snapshot_scheduler_assume_role" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["scheduler.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [var.account_id]
    }

    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = ["arn:aws:scheduler:${var.aws_region}:${var.account_id}:schedule/default/${local.name_prefix}-snapshot-*"]
    }
  }
}

# Lightsail 스냅샷 ARN 은 만든 뒤 붙는 ID 로 정해져 미리 좁힐 수 없다. 그래서 자원은 * 이고, 할 수 있는 일은 찍기·지우기 둘뿐이다.
data "aws_iam_policy_document" "snapshot_scheduler" {
  statement {
    sid       = "RotateWeeklySnapshots"
    actions   = ["lightsail:CreateInstanceSnapshot", "lightsail:DeleteInstanceSnapshot"]
    resources = ["*"]
  }
}
