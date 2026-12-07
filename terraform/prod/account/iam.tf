resource "aws_iam_role" "events_forward" {
  name               = "${local.name_prefix}-events-forward"
  assume_role_policy = data.aws_iam_policy_document.events_forward_assume_role.json
}

resource "aws_iam_role_policy" "events_forward" {
  name   = "put-events-to-${var.aws_region}"
  role   = aws_iam_role.events_forward.id
  policy = data.aws_iam_policy_document.events_forward.json
}

# 콘솔 비밀번호 규칙. 사람 계정에만 적용된다.
resource "aws_iam_account_password_policy" "main" {
  minimum_password_length        = 14
  require_lowercase_characters   = true
  require_uppercase_characters   = true
  require_numbers                = true
  require_symbols                = true
  allow_users_to_change_password = true
  password_reuse_prevention      = 24
}
