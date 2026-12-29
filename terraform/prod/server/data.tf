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

# 앱: 작업 큐 하나에 발행·받기·삭제·재시도 대기 바꾸기, 이미지 버킷에 올리기·지우기는 서버 고정 IP 에서만. 이미지 읽기는 IP 제한이 없다.
data "aws_iam_policy_document" "app" {
  statement {
    sid = "JobsQueue"
    actions = [
      "sqs:SendMessage",
      "sqs:ReceiveMessage",
      "sqs:DeleteMessage",
      "sqs:ChangeMessageVisibility",
    ]
    resources = [local.app.jobs_queue_arn]

    condition {
      test     = "IpAddress"
      variable = "aws:SourceIp"
      values   = ["${aws_lightsail_static_ip.main.ip_address}/32"]
    }
  }

  statement {
    sid = "WriteImages"
    actions = [
      "s3:PutObject",
      "s3:DeleteObject",
    ]
    resources = ["${local.app.images_bucket_arn}/*"]

    condition {
      test     = "IpAddress"
      variable = "aws:SourceIp"
      values   = ["${aws_lightsail_static_ip.main.ip_address}/32"]
    }
  }

  # 서명한 주소는 앱 사용자의 권한으로 열리고, 요청은 사용자 기기에서 온다. 그래서 읽기만 고정 IP 로 묶지 않는다.
  # 버킷 목록 보기(s3:ListBucket)는 주지 않는다. 키가 새도 무작위 파일 이름을 모르면 이미지를 읽을 수 없다.
  statement {
    sid       = "ReadImages"
    actions   = ["s3:GetObject"]
    resources = ["${local.app.images_bucket_arn}/*"]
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

# 배포 역할을 받을 수 있는 토큰: 이 레포의 GitHub Environment production 에서 도는 잡.
# production 환경은 production 브랜치에서만 쓸 수 있게 GitHub 에서 막는다(배포 브랜치 규칙).
data "aws_iam_policy_document" "deploy_assume_role" {
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]

    principals {
      type        = "Federated"
      identifiers = [aws_iam_openid_connect_provider.github.arn]
    }

    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = [local.deploy_oidc_sub]
    }
  }
}

# 배포 역할: 운영 노드 하나에 배포 문서 하나만 보낸다. SendCommand 는 문서와 대상 노드를 함께 검사한다.
# deploy_node_id 가 없으면(새 서버 등록 전) 노드 자원이 빠져 어디에도 보낼 수 없다.
data "aws_iam_policy_document" "deploy" {
  statement {
    sid     = "SendDeployCommand"
    actions = ["ssm:SendCommand"]
    resources = compact([
      aws_ssm_document.deploy.arn,
      var.deploy_node_id == null ? null : "arn:aws:ssm:${var.aws_region}:${var.account_id}:managed-instance/${var.deploy_node_id}",
    ])
  }

  # 명령 결과 읽기와 취소는 자원을 좁히지 않았다. 이 역할로 운영 계정의 다른 Run Command 결과도 읽거나 취소할 수 있다
  # (운영 계정의 다른 Run Command 는 사람이 쓰는 파일 올리기·조사뿐이다). 취소는 기다리다 끝났거나 잡이 실패·취소됐을 때
  # 아직 실행되지 않은 명령이 나중에 실행돼 옛 이미지로 바뀌지 않게 하는 데 쓴다.
  statement {
    sid       = "ReadOrCancelCommand"
    actions   = ["ssm:GetCommandInvocation", "ssm:CancelCommand"]
    resources = ["*"]
  }
}
