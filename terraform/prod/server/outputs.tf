output "instance_name" {
  description = "Lightsail 인스턴스 이름"
  value       = aws_lightsail_instance.main.name
}

output "static_ip" {
  description = "고정 IP. Porkbun A 레코드가 가리킬 값"
  value       = aws_lightsail_static_ip.main.ip_address
}

output "node_role_name" {
  description = "SSM 하이브리드 활성화에 쓸 역할 이름"
  value       = aws_iam_role.node.name
}

output "app_user_name" {
  description = "앱 SQS IAM 사용자. 액세스 키는 CLI 로 발급한다"
  value       = aws_iam_user.app.name
}

output "deploy_role_arn" {
  description = "deploy-prod 잡이 받는 역할. GitHub Environment production 의 Secret AWS_DEPLOY_ROLE_ARN 에 넣는다(계정 ID 가 들어 있어 Variable 이 아니다)"
  value       = aws_iam_role.deploy.arn
}

output "deploy_document_name" {
  description = "운영 배포 명령 문서"
  value       = aws_ssm_document.deploy.name
}
