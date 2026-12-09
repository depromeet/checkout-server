# 운영 배포 명령 문서. 서버의 deploy.sh 에 production 이력 태그@digest 하나만 넘긴다. 배포 순서(덤프 → 받기 → 띄우기 → 상태 확인)는
# 레포의 deploy/prod/deploy.sh 에 있고 install.sh 로 서버에 올린다. 그래서 순서를 바꿔도 이 문서는 바꾸지 않는다.
# 배포 역할이 기본 문서(AWS-RunShellScript)를 쓰면 서버에서 아무 명령이나 root 로 실행할 수 있다. 이 문서만 쓰게 해
# 넘길 수 있는 값을 이 형식 하나로 막는다(allowedPattern, deploy.sh 도 같은 형식을 다시 검사한다).
resource "aws_ssm_document" "deploy" {
  name            = "${local.name_prefix}-deploy"
  document_type   = "Command"
  document_format = "YAML"

  content = yamlencode({
    schemaVersion = "2.2"
    description   = "Deploy one production image (history tag@digest) to the prod server (/srv/checkout/deploy.sh). Also used to roll back."
    parameters = {
      ImageTag = {
        type           = "String"
        description    = "production history tag and digest: production-<UTC yyyymmdd-HHMMSS>-<sha7>@sha256:<64 hex>"
        allowedPattern = "^production-[0-9]{8}-[0-9]{6}-[0-9a-f]{7}@sha256:[0-9a-f]{64}$"
      }
    }
    mainSteps = [{
      action = "aws:runShellScript"
      name   = "deploy"
      inputs = {
        # 덤프(postgres 대기 최대 5분 포함) + 이미지 받기 + 상태 확인 3분. 넘으면 SSM 이 멈춘다.
        timeoutSeconds = "600"
        runCommand     = ["/srv/checkout/deploy.sh '{{ ImageTag }}'"]
      }
    }]
  })
}
