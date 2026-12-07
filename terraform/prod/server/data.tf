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

# 노드 역할: 앱 환경변수 읽기, 백업 올리기(지우기·읽기 없음), 로그·지표 쓰기.
data "aws_iam_policy_document" "node" {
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

  statement {
    sid       = "PutBackups"
    actions   = ["s3:PutObject"]
    resources = ["${local.app.backup_bucket_arn}/postgres/*"]
  }

  statement {
    sid = "WriteLogs"
    actions = [
      "logs:CreateLogStream",
      "logs:PutLogEvents",
      "logs:DescribeLogStreams",
    ]
    resources = flatten([
      for group in aws_cloudwatch_log_group.main : [group.arn, "${group.arn}:*"]
    ])
  }

  statement {
    sid       = "PutMetrics"
    actions   = ["cloudwatch:PutMetricData"]
    resources = ["*"]

    condition {
      test     = "StringEquals"
      variable = "cloudwatch:namespace"
      values   = ["CWAgent", "Checkout/Prod"]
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
