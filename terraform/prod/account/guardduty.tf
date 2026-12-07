# 모든 리전에 GuardDuty 를 켠다. CloudTrail 관리 이벤트·S3 데이터 이벤트를 분석해 유출된 키 사용, 정찰, 악성 IP 호출을 찾는다.
# 기본 탐지와 S3 보호만 켠다. 런타임·EKS·RDS·Lambda·악성코드 검사는 쓰는 자원이 없어 끈다.
# Lightsail 서버의 네트워크·DNS 는 분석 대상이 아니다(EC2 기반 기능).
locals {
  guardduty_features = {
    S3_DATA_EVENTS         = "ENABLED"
    EKS_AUDIT_LOGS         = "DISABLED"
    EBS_MALWARE_PROTECTION = "DISABLED"
    RDS_LOGIN_EVENTS       = "DISABLED"
    LAMBDA_NETWORK_LOGS    = "DISABLED"
    RUNTIME_MONITORING     = "DISABLED"
  }

  guardduty_region_features = {
    for pair in setproduct(local.enabled_regions, keys(local.guardduty_features)) :
    "${pair[0]}/${pair[1]}" => { region = pair[0], name = pair[1], status = local.guardduty_features[pair[1]] }
  }
}

resource "aws_guardduty_detector" "main" {
  for_each = local.enabled_regions

  region                       = each.key
  enable                       = true
  finding_publishing_frequency = "FIFTEEN_MINUTES"
}

resource "aws_guardduty_detector_feature" "main" {
  for_each = local.guardduty_region_features

  region      = each.value.region
  detector_id = aws_guardduty_detector.main[each.value.region].id
  name        = each.value.name
  status      = each.value.status
}
