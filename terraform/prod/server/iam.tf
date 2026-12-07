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

# 앱이 SQS 에 쓰는 IAM 사용자. Lightsail 에는 IAM 역할을 붙일 수 없어 액세스 키로 준다.
# 액세스 키는 state 에 남지 않게 CLI 로 발급해 바로 SSM 에 넣는다. 서버 고정 IP 에서 온 요청만 허용한다.
resource "aws_iam_user" "app" {
  name = "${local.name_prefix}-app"
  path = "/app/"
}

resource "aws_iam_user_policy" "app" {
  name   = "${local.name_prefix}-jobs-queue"
  user   = aws_iam_user.app.name
  policy = data.aws_iam_policy_document.app.json
}
