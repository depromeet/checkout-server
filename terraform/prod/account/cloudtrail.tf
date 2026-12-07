# 모든 리전의 관리 이벤트를 남긴다. 리전마다 관리 이벤트 첫 사본은 무료다. 데이터 이벤트·Insights 는 켜지 않는다(유료).
# 로그 파일 무결성 검증으로 로그가 바뀌지 않았는지 확인할 수 있다(aws cloudtrail validate-logs).
resource "aws_cloudtrail" "main" {
  name                          = local.cloudtrail_name
  s3_bucket_name                = aws_s3_bucket.cloudtrail.id
  is_multi_region_trail         = true
  include_global_service_events = true
  enable_log_file_validation    = true

  depends_on = [
    aws_s3_bucket_policy.cloudtrail,
    aws_s3_bucket_object_lock_configuration.cloudtrail,
  ]
}
