# SSM 하이브리드 노드 역할. 서버를 SSM 에 등록하면 서버의 SSM 에이전트가 이 역할의 임시 자격 증명을 받는다.
# 활성화 코드는 state 에 남지 않게 Terraform 이 아니라 CLI 로 만든다(docs/deployment.md 7절).
resource "aws_iam_role" "node" {
  name               = "${local.name_prefix}-node"
  description        = "SSM hybrid node role for the prod Lightsail server"
  assume_role_policy = data.aws_iam_policy_document.node_assume_role.json
}

resource "aws_iam_role_policy_attachment" "node_ssm_core" {
  role       = aws_iam_role.node.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

resource "aws_iam_role_policy" "node" {
  name   = "${local.name_prefix}-node"
  role   = aws_iam_role.node.id
  policy = data.aws_iam_policy_document.node.json
}

# 앱이 SQS 와 이미지 버킷에 쓰는 IAM 사용자. Lightsail 에는 IAM 역할을 붙일 수 없어 액세스 키로 준다.
# 액세스 키는 state 에 남지 않게 CLI 로 발급해 바로 SSM 에 넣는다. 이미지 읽기 말고는 서버 고정 IP 에서 온 요청만 허용한다.
resource "aws_iam_user" "app" {
  name = "${local.name_prefix}-app"
  path = "/app/"
}

resource "aws_iam_user_policy" "app" {
  name   = "${local.name_prefix}-jobs-queue"
  user   = aws_iam_user.app.name
  policy = data.aws_iam_policy_document.app.json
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

# GitHub Actions OIDC 공급자. 계정에 하나만 둔다. 지금은 운영 배포 역할(deploy)만 이 공급자를 믿는다.
# GitHub 에는 AWS 키를 두지 않는다. 잡마다 GitHub 이 서명한 토큰으로 이 역할의 임시 자격 증명을 받는다.
resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

# 운영 배포 역할. ci.yml 의 deploy-prod 잡(GitHub Environment production)만 받는다.
# 할 수 있는 일은 운영 노드 하나에 배포 명령 문서 하나를 보내고, 그 결과를 읽거나 취소하는 것뿐이다(docs/deployment.md 7절 "운영 배포").
resource "aws_iam_role" "deploy" {
  name                 = "${local.name_prefix}-deploy"
  description          = "GitHub Actions deploy-prod job sends the deploy command to the prod server"
  assume_role_policy   = data.aws_iam_policy_document.deploy_assume_role.json
  max_session_duration = 3600
}

resource "aws_iam_role_policy" "deploy" {
  name   = "${local.name_prefix}-deploy"
  role   = aws_iam_role.deploy.id
  policy = data.aws_iam_policy_document.deploy.json
}
