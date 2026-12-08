# 앱 환경변수. 서버가 배포 때 local.env_path 아래를 모두 읽어 /srv/checkout/.env 를 만든다.
#
# - 비밀이 아닌 설정: String, 값은 이 코드에 있다.
# - Terraform 이 만드는 비밀값(JWT_SECRET, DB_PASSWORD): 임시(ephemeral) 무작위 값을 쓰기 전용 인자(value_wo)로 넣는다.
#   값이 plan·state 에 남지 않고, 사람도 보지 않는다. value_wo_version 을 올릴 때만 새 값으로 바뀐다.
# - 사람이 넣는 비밀값(카카오·LLM 키, SQS 액세스 키 등): Terraform 이 만들지 않는다. terraform/scripts/put-param.sh 로 넣는다.

resource "aws_ssm_parameter" "plain" {
  for_each = local.plain_env

  name  = "${local.env_path}/${each.key}"
  type  = "String"
  value = each.value
}

resource "aws_ssm_parameter" "sqs_queue_url" {
  name  = "${local.env_path}/SQS_QUEUE_URL"
  type  = "String"
  value = aws_sqs_queue.jobs.url
}

# 액세스 토큰 서명 키. 앱은 Base64 로 32바이트 이상을 요구한다. 영숫자 64자는 Base64 로 48바이트다.
# 바꾸면 발급한 액세스 토큰이 모두 무효가 된다.
ephemeral "random_password" "jwt_secret" {
  length  = 64
  special = false
}

resource "aws_ssm_parameter" "jwt_secret" {
  name             = "${local.env_path}/JWT_SECRET"
  type             = "SecureString"
  value_wo         = ephemeral.random_password.jwt_secret.result
  value_wo_version = 1

  lifecycle {
    prevent_destroy = true
  }
}

# DB 비밀번호. PostgreSQL 컨테이너가 처음 뜰 때 이 값으로 계정을 만든다.
# 이후에 이 값만 바꾸면 앱이 DB 에 붙지 못한다. 바꿀 때는 DB 의 비밀번호도 함께 바꾼다.
# .env 에서 #, 공백, 따옴표를 Spring 과 Docker 가 다르게 해석하므로 영숫자만 쓴다.
ephemeral "random_password" "db_password" {
  length  = 40
  special = false
}

resource "aws_ssm_parameter" "db_password" {
  name             = "${local.env_path}/DB_PASSWORD"
  type             = "SecureString"
  value_wo         = ephemeral.random_password.db_password.result
  value_wo_version = 1

  lifecycle {
    prevent_destroy = true
  }
}
