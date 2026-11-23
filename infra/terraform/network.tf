locals {
  vpc_cidr = "10.10.0.0/16"

  subnet_cidrs = {
    public  = "10.10.0.0/24" # edge-1
    private = "10.10.1.0/24" # app, db, mid, load
    natgw   = "10.10.2.0/24" # NAT Gateway 전용
  }
}

resource "ncloud_vpc" "main" {
  name            = "${var.name_prefix}-vpc"
  ipv4_cidr_block = local.vpc_cidr
}

resource "ncloud_subnet" "public" {
  name           = "${var.name_prefix}-public"
  vpc_no         = ncloud_vpc.main.id
  subnet         = local.subnet_cidrs.public
  zone           = var.zone
  network_acl_no = ncloud_vpc.main.default_network_acl_no
  subnet_type    = "PUBLIC"
  usage_type     = "GEN"
}

resource "ncloud_subnet" "private" {
  name           = "${var.name_prefix}-private"
  vpc_no         = ncloud_vpc.main.id
  subnet         = local.subnet_cidrs.private
  zone           = var.zone
  network_acl_no = ncloud_vpc.main.default_network_acl_no
  subnet_type    = "PRIVATE"
  usage_type     = "GEN"
}

resource "ncloud_subnet" "natgw" {
  name           = "${var.name_prefix}-natgw"
  vpc_no         = ncloud_vpc.main.id
  subnet         = local.subnet_cidrs.natgw
  zone           = var.zone
  network_acl_no = ncloud_vpc.main.default_network_acl_no
  subnet_type    = "PUBLIC"
  usage_type     = "NATGW"
}

resource "ncloud_nat_gateway" "main" {
  name      = "${var.name_prefix}-natgw"
  vpc_no    = ncloud_vpc.main.id
  subnet_no = ncloud_subnet.natgw.id
  zone      = var.zone
}

# 사설 서브넷은 VPC의 기본 사설 라우트 테이블에 자동으로 연결된다.
# 여기에 기본 경로를 추가해 바깥으로 나가는 요청이 NAT Gateway를 거치게 한다.
resource "ncloud_route" "private_default" {
  route_table_no         = ncloud_vpc.main.default_private_route_table_no
  destination_cidr_block = "0.0.0.0/0"
  target_type            = "NATGW"
  target_name            = ncloud_nat_gateway.main.name
  target_no              = ncloud_nat_gateway.main.id
}
