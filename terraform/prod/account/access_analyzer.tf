# 외부(공개, 다른 계정)에 열린 자원을 찾는다. 외부 접근 분석(type ACCOUNT)은 무료다.
# 미사용 권한 분석(ACCOUNT_UNUSED_ACCESS, 역할·사용자당 월 $0.20)과 내부 접근 분석(자원당 월 $9)은 쓰지 않는다.
# IAM 역할은 전역 자원이라 한 리전의 분석기로 충분하다. 자원은 서울에만 만든다.
resource "aws_accessanalyzer_analyzer" "external" {
  analyzer_name = "${local.name_prefix}-external-access"
  type          = "ACCOUNT"
}
