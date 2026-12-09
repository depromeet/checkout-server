data "aws_kms_alias" "ssm" {
  name = "alias/aws/ssm"
}

data "aws_iam_policy_document" "node_assume_role" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["ssm.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [var.account_id]
    }

    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = ["arn:aws:ssm:${var.aws_region}:${var.account_id}:*"]
    }
  }
}

# 노드 역할: 앱 환경변수 읽기, DB 덤프·로그 원본 올리기(지우기·읽기·덮어쓰기 없음).
data "aws_iam_policy_document" "node" {
  # AmazonSSMManagedInstanceCore 가 ssm:GetParameter(s) 를 리소스 * 로 허용한다.
  # 허용은 정책끼리 합쳐지므로, 앱 경로 밖의 파라미터 읽기는 명시적으로 거부한다.
  statement {
    sid           = "DenyParamsOutsideAppEnv"
    effect        = "Deny"
    actions       = ["ssm:GetParameter", "ssm:GetParameters", "ssm:GetParametersByPath", "ssm:GetParameterHistory"]
    not_resources = [local.env_path_arn, "${local.env_path_arn}/*"]
  }

  statement {
    sid     = "ReadAppEnv"
    actions = ["ssm:GetParametersByPath", "ssm:GetParameters", "ssm:GetParameter"]
    resources = [
      local.env_path_arn,
      "${local.env_path_arn}/*",
    ]
  }

  statement {
    sid       = "DecryptAppEnv"
    actions   = ["kms:Decrypt"]
    resources = [data.aws_kms_alias.ssm.target_key_arn]

    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["ssm.${var.aws_region}.amazonaws.com"]
    }
  }

  # 없는 이름으로만 올린다: If-None-Match 헤더가 없으면 거부, 같은 이름이 있으면 S3 가 412 로 막는다.
  # 서버가 털려도 이미 올린 DB 덤프(postgres/)와 로그 원본(logs/)을 덮어쓸 수 없다.
  # 파일은 한 번에 올린다(put-object --if-none-match '*').
  statement {
    sid     = "PutNewBackupsOnly"
    actions = ["s3:PutObject"]
    resources = [
      "${local.app.backup_bucket_arn}/postgres/*",
      "${local.app.backup_bucket_arn}/logs/*",
    ]

    condition {
      test     = "Null"
      variable = "s3:if-none-match"
      values   = ["false"]
    }
  }
}

# 앱: 작업 큐 하나에 발행·받기·삭제만, 서버 고정 IP 에서만.
data "aws_iam_policy_document" "app" {
  statement {
    sid = "JobsQueue"
    actions = [
      "sqs:SendMessage",
      "sqs:ReceiveMessage",
      "sqs:DeleteMessage",
    ]
    resources = [local.app.jobs_queue_arn]

    condition {
      test     = "IpAddress"
      variable = "aws:SourceIp"
      values   = ["${aws_lightsail_static_ip.main.ip_address}/32"]
    }
  }
}

# 주간 스냅샷(snapshots.tf). Scheduler 는 이 스케줄 그룹에서만 역할을 받는다(aws:SourceArn 은 스케줄 그룹 ARN이다).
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
      test     = "ArnEquals"
      variable = "aws:SourceArn"
      values   = [aws_scheduler_schedule_group.snapshots.arn]
    }
  }
}

data "aws_iam_policy_document" "snapshot_scheduler" {
  statement {
    sid       = "StartWeeklySnapshot"
    actions   = ["states:StartExecution"]
    resources = [aws_sfn_state_machine.weekly_snapshot.arn]
  }
}

data "aws_iam_policy_document" "weekly_snapshot_assume_role" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["states.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [var.account_id]
    }

    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = ["arn:aws:states:${var.aws_region}:${var.account_id}:stateMachine:${local.name_prefix}-weekly-snapshot"]
    }
  }
}

# 찍기는 운영 인스턴스에서만, 지우기는 weekly 태그가 붙은 스냅샷만. 스냅샷 보기는 자원을 좁힐 수 없어 * 이다.
data "aws_iam_policy_document" "weekly_snapshot" {
  statement {
    sid       = "TakeSnapshotOfProdInstance"
    actions   = ["lightsail:CreateInstanceSnapshot"]
    resources = [aws_lightsail_instance.main.arn]
  }

  statement {
    sid       = "TagNewWeeklySnapshot"
    actions   = ["lightsail:TagResource"]
    resources = ["arn:aws:lightsail:${var.aws_region}:${var.account_id}:InstanceSnapshot/*"]

    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/${local.weekly_snapshot_tag.key}"
      values   = [local.weekly_snapshot_tag.value]
    }
  }

  statement {
    sid       = "ReadSnapshots"
    actions   = ["lightsail:GetInstanceSnapshot", "lightsail:GetInstanceSnapshots"]
    resources = ["*"]
  }

  statement {
    sid       = "DeleteWeeklySnapshotsOnly"
    actions   = ["lightsail:DeleteInstanceSnapshot"]
    resources = ["arn:aws:lightsail:${var.aws_region}:${var.account_id}:InstanceSnapshot/*"]

    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/${local.weekly_snapshot_tag.key}"
      values   = [local.weekly_snapshot_tag.value]
    }
  }

  statement {
    sid       = "NotifyFailure"
    actions   = ["sns:Publish"]
    resources = [local.alert_topic_arn]
  }
}
