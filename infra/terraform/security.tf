# ACG 하나에는 규칙 리소스를 하나만 둔다. 여러 개를 두면 서로의 규칙을 덮어쓴다.

locals {
  allow_all_outbound = [
    { protocol = "TCP", port_range = "1-65535" },
    { protocol = "UDP", port_range = "1-65535" },
    { protocol = "ICMP", port_range = null },
  ]

  # 사설 서브넷 서버가 VPC 안에서 받는 포트
  # ACG 설명은 콘솔에서 깨지지 않도록 영문으로 쓴다.
  private_service_ports = {
    "8080"      = "api and actuator"
    "3306"      = "mysql"
    "5432"      = "postgresql"
    "6379-6380" = "redis cache and counter"
    "5672"      = "rabbitmq (G5)"
    "9092"      = "kafka"
    "9093"      = "kafka controller (G1 cluster)"
    "9100-9400" = "prometheus exporters"
    "15692"     = "rabbitmq metrics (G5)"
  }
}

resource "ncloud_access_control_group" "edge" {
  name   = "${var.name_prefix}-edge"
  vpc_no = ncloud_vpc.main.id
}

resource "ncloud_access_control_group_rule" "edge" {
  access_control_group_no = ncloud_access_control_group.edge.id

  dynamic "inbound" {
    for_each = ["80", "443"]
    content {
      protocol    = "TCP"
      ip_block    = "0.0.0.0/0"
      port_range  = inbound.value
      description = "public http"
    }
  }

  dynamic "inbound" {
    for_each = var.admin_cidrs
    content {
      protocol    = "TCP"
      ip_block    = inbound.value
      port_range  = "22"
      description = "admin ssh"
    }
  }

  inbound {
    protocol    = "TCP"
    ip_block    = local.vpc_cidr
    port_range  = "3100"
    description = "loki push from vpc"
  }

  inbound {
    protocol    = "TCP"
    ip_block    = local.vpc_cidr
    port_range  = "9090"
    description = "prometheus remote write from vpc"
  }

  inbound {
    protocol    = "ICMP"
    ip_block    = local.vpc_cidr
    description = "ping from vpc"
  }

  dynamic "outbound" {
    for_each = local.allow_all_outbound
    content {
      protocol   = outbound.value.protocol
      ip_block   = "0.0.0.0/0"
      port_range = outbound.value.port_range
    }
  }
}

resource "ncloud_access_control_group" "private" {
  name   = "${var.name_prefix}-private"
  vpc_no = ncloud_vpc.main.id
}

resource "ncloud_access_control_group_rule" "private" {
  access_control_group_no = ncloud_access_control_group.private.id

  # SSH는 edge-1을 거쳐서만 들어온다.
  inbound {
    protocol                       = "TCP"
    source_access_control_group_no = ncloud_access_control_group.edge.id
    port_range                     = "22"
    description                    = "ssh via edge"
  }

  dynamic "inbound" {
    for_each = local.private_service_ports
    content {
      protocol    = "TCP"
      ip_block    = local.vpc_cidr
      port_range  = inbound.key
      description = inbound.value
    }
  }

  inbound {
    protocol    = "ICMP"
    ip_block    = local.vpc_cidr
    description = "ping from vpc"
  }

  dynamic "outbound" {
    for_each = local.allow_all_outbound
    content {
      protocol   = outbound.value.protocol
      ip_block   = "0.0.0.0/0"
      port_range = outbound.value.port_range
    }
  }
}
