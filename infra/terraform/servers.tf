locals {
  # 사양은 docs/design.md 8.1을 따른다. s2-g3: 2 vCPU / 8 GB, s4-g3: 4 vCPU / 16 GB
  # 사설 IP를 고정해 두면 서버용 Compose 설정에서 주소를 그대로 쓸 수 있다.
  # 서브넷의 .0~.5는 NCP가 예약하므로 .11부터 쓴다.
  servers = {
    edge-1 = { subnet = "public", ip = "10.10.0.11", spec = { rehearsal = "s2-g3", main = "s2-g3" }, disk_gb = 30, load_test_only = false, kafka_only = false }
    app-1  = { subnet = "private", ip = "10.10.1.11", spec = { rehearsal = "s2-g3", main = "s2-g3" }, disk_gb = 20, load_test_only = false, kafka_only = false }
    app-2  = { subnet = "private", ip = "10.10.1.12", spec = { rehearsal = "s2-g3", main = "s2-g3" }, disk_gb = 20, load_test_only = true, kafka_only = false }
    app-3  = { subnet = "private", ip = "10.10.1.13", spec = { rehearsal = "s2-g3", main = "s2-g3" }, disk_gb = 20, load_test_only = true, kafka_only = false }
    db-1   = { subnet = "private", ip = "10.10.1.21", spec = { rehearsal = "s2-g3", main = "s4-g3" }, disk_gb = 50, load_test_only = false, kafka_only = false }
    db-2   = { subnet = "private", ip = "10.10.1.22", spec = { rehearsal = "s2-g3", main = "s4-g3" }, disk_gb = 50, load_test_only = false, kafka_only = false }
    mid-1  = { subnet = "private", ip = "10.10.1.31", spec = { rehearsal = "s2-g3", main = "s4-g3" }, disk_gb = 50, load_test_only = false, kafka_only = false }
    load-1 = { subnet = "private", ip = "10.10.1.41", spec = { rehearsal = "s2-g3", main = "s4-g3" }, disk_gb = 20, load_test_only = true, kafka_only = false }
    # 실험 G1: Kafka 브로커 3대. 하루만 켠다(kafka_cluster = true)
    # 본 가동에서는 High CPU(c2-g3, 2 vCPU / 4GB)다. Standard G3는 계정의 생성 한도(5대)를 이미 넘겨 만들 수 없었다(11/28)
    kafka-1 = { subnet = "private", ip = "10.10.1.51", spec = { rehearsal = "s2-g3", main = "c2-g3" }, disk_gb = 30, load_test_only = false, kafka_only = true }
    kafka-2 = { subnet = "private", ip = "10.10.1.52", spec = { rehearsal = "s2-g3", main = "c2-g3" }, disk_gb = 30, load_test_only = false, kafka_only = true }
    kafka-3 = { subnet = "private", ip = "10.10.1.53", spec = { rehearsal = "s2-g3", main = "c2-g3" }, disk_gb = 30, load_test_only = false, kafka_only = true }
  }

  active_servers = {
    for name, s in local.servers : name => s
    if(!s.load_test_only || var.load_test) && (!s.kafka_only || var.kafka_cluster)
  }

  # 서버별 사양. 본 가동 A0에서 load-1(s4-g3)이 7,400건/초에서 CPU 100%가 되어 서버의 한계를 잴 수 없었다.
  # load_spec으로 발생기만 키운다
  server_specs = {
    for name, s in local.active_servers :
    name => name == "load-1" && var.load_spec != null ? var.load_spec : s.spec[var.stage]
  }

  # 서버별 부팅 디스크. 본 가동 1일차에 db-1(50GB)이 3,000 IOPS 버스트를 다 쓰고 기준 150 IOPS에 묶여
  # 쓰기가 있는 측정이 모두 무너졌다. disk_gb로 디스크를 키워 기준 IOPS를 올린다
  server_disks = {
    for name, s in local.active_servers : name => lookup(var.disk_gb, name, s.disk_gb)
  }

  subnet_ids = {
    public  = ncloud_subnet.public.id
    private = ncloud_subnet.private.id
  }

  acg_ids = {
    public  = ncloud_access_control_group.edge.id
    private = ncloud_access_control_group.private.id
  }

  server_image_number = (
    var.server_image_number != null
    ? var.server_image_number
    : try(data.ncloud_server_image_numbers.ubuntu[0].image_number_list[0].server_image_number, null)
  )
}

data "ncloud_server_image_numbers" "ubuntu" {
  count = var.server_image_number == null ? 1 : 0

  server_image_name = var.server_image_name

  filter {
    name   = "hypervisor_type"
    values = ["KVM"]
  }
}

resource "ncloud_login_key" "main" {
  # NCP는 서버 생성 시 로그인 키를 요구한다. 실제 접속은 init script가 넣는 SSH 공개 키로 한다.
  # 이 키의 개인 키는 Terraform 상태 파일에 남는다. 상태 파일은 git에서 제외되어 있다.
  key_name = "${var.name_prefix}-key"
}

locals {
  ssh_public_key = trimspace(file(pathexpand(var.ssh_public_key_path)))
  # 키가 있는지만 본다. 키 값은 드러나지 않는다.
  tailscale_enabled = nonsensitive(var.tailscale_auth_key != null)
}

resource "ncloud_init_script" "bootstrap" {
  name = "${var.name_prefix}-bootstrap"
  content = templatefile("${path.module}/templates/bootstrap.sh.tftpl", {
    ssh_public_key     = local.ssh_public_key
    tailscale_auth_key = ""
    tailscale_hostname = ""
  })
}

# edge-1만 Tailscale 네트워크에 넣는다. 바깥으로 나가는 22를 막는 네트워크에서도 관리자 PC가 접속할 수 있다.
# 사설 서버는 지금처럼 edge-1을 거쳐(ProxyJump) 들어간다.
resource "ncloud_init_script" "edge" {
  count = local.tailscale_enabled ? 1 : 0

  name = "${var.name_prefix}-bootstrap-edge"
  content = templatefile("${path.module}/templates/bootstrap.sh.tftpl", {
    ssh_public_key     = local.ssh_public_key
    tailscale_auth_key = var.tailscale_auth_key
    tailscale_hostname = var.tailscale_hostname
  })
}

resource "ncloud_network_interface" "server" {
  for_each = local.active_servers

  name                  = "${var.name_prefix}-${each.key}-nic"
  subnet_no             = local.subnet_ids[each.value.subnet]
  private_ip            = each.value.ip
  access_control_groups = [local.acg_ids[each.value.subnet]]
}

resource "ncloud_server" "server" {
  for_each = local.active_servers

  name                    = "${var.name_prefix}-${each.key}"
  subnet_no               = local.subnet_ids[each.value.subnet]
  server_image_number     = local.server_image_number
  server_spec_code        = local.server_specs[each.key]
  base_block_storage_size = local.server_disks[each.key]
  login_key_name          = ncloud_login_key.main.key_name
  init_script_no          = each.key == "edge-1" && local.tailscale_enabled ? ncloud_init_script.edge[0].id : ncloud_init_script.bootstrap.id

  network_interface {
    network_interface_no = ncloud_network_interface.server[each.key].id
    order                = 0
  }

  lifecycle {
    precondition {
      condition     = local.server_image_number != null
      error_message = "서버 이미지 '${var.server_image_name}'(KVM)를 찾지 못했다. README의 '이미지 이름 확인' 절차로 이름을 확인한다."
    }
  }

  # 첫 부팅 때 init script가 apt로 패키지를 받으므로 NAT 경로가 먼저 있어야 한다.
  depends_on = [ncloud_route.private_default]
}

resource "ncloud_public_ip" "edge" {
  server_instance_no = ncloud_server.server["edge-1"].instance_no
  description        = "${var.name_prefix} edge"
}
