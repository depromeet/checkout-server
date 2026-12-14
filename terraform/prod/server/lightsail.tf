# 운영 서버 한 대. 앱·PostgreSQL·Caddy 를 Compose 로 올린다(deploy/compose.yaml).
# 이름·가용 영역·이미지·요금제·user_data 는 바꾸면 인스턴스를 새로 만든다(데이터 유실). 그래서 지우지 못하게 막고,
# user_data 는 처음 뜰 때만 쓰므로 이후 수정은 무시한다. 서버 설정을 바꿀 때는 SSM 으로 서버에서 직접 한다.
resource "aws_lightsail_instance" "main" {
  name              = local.name_prefix
  availability_zone = var.availability_zone
  blueprint_id      = "ubuntu_24_04"
  bundle_id         = var.bundle_id
  ip_address_type   = "dualstack"
  user_data         = file("${path.module}/user_data.sh")

  # 하루 한 번 자동 스냅샷. 최근 7개를 남긴다. 인스턴스를 지우면 자동 스냅샷도 함께 지워진다.
  add_on {
    type          = "AutoSnapshot"
    snapshot_time = var.snapshot_time
    status        = "Enabled"
  }

  lifecycle {
    prevent_destroy = true
    ignore_changes  = [user_data]
  }
}

resource "aws_lightsail_static_ip" "main" {
  name = "${local.name_prefix}-ip"
}

# 인스턴스를 새로 만들면 이름이 같아도 다시 붙인다(이름만 보면 Terraform 이 바뀐 걸 모른다).
resource "aws_lightsail_static_ip_attachment" "main" {
  static_ip_name = aws_lightsail_static_ip.main.name
  instance_name  = aws_lightsail_instance.main.name

  lifecycle {
    replace_triggered_by = [aws_lightsail_instance.main.arn]
  }
}

# 공개 포트는 HTTP·HTTPS 만. 접속은 SSM Session Manager 로 한다.
# SSM 등록 전에만 22번을 Lightsail 콘솔 브라우저 SSH 에 연다(var.browser_ssh_enabled).
# 정식 런칭 전까지는 DB 조회용으로 22번을 모든 주소에 연다(var.ssh_enabled). 키로만 로그인된다.
# 새 인스턴스는 Lightsail 기본 포트(22 포함)로 뜨므로 다시 적용해 80·443만 남긴다.
resource "aws_lightsail_instance_public_ports" "main" {
  instance_name = aws_lightsail_instance.main.name

  lifecycle {
    replace_triggered_by = [aws_lightsail_instance.main.arn]
  }

  port_info {
    protocol   = "tcp"
    from_port  = 80
    to_port    = 80
    cidrs      = ["0.0.0.0/0"]
    ipv6_cidrs = ["::/0"]
  }

  port_info {
    protocol   = "tcp"
    from_port  = 443
    to_port    = 443
    cidrs      = ["0.0.0.0/0"]
    ipv6_cidrs = ["::/0"]
  }

  # 22번 규칙은 하나만 둔다. 모든 주소에 열면 브라우저 SSH 도 그 안에 든다.
  dynamic "port_info" {
    for_each = var.browser_ssh_enabled || var.ssh_enabled ? [1] : []

    content {
      protocol          = "tcp"
      from_port         = 22
      to_port           = 22
      cidrs             = var.ssh_enabled ? ["0.0.0.0/0"] : null
      ipv6_cidrs        = var.ssh_enabled ? ["::/0"] : null
      cidr_list_aliases = var.ssh_enabled ? null : ["lightsail-connect"]
    }
  }
}
